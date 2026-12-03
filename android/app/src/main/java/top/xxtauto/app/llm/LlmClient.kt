package top.xxtauto.app.llm

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/**
 * 多厂商 OpenAI 兼容客户端（M2）。
 *
 * **不依赖 Android API** —— 可以在纯 JVM 单元测试里对着本地 mock 服务器跑，
 * 所以"能不能连通/出错怎么降级"这类逻辑不用真花 Key 就能自测。
 *
 * 能力与降级（《开发文档》§4.7）：
 *  1. `response_format: {"type":"json_object"}` 优先；厂商不支持（400）时**自动降级**为
 *     "提示词强约束 + 客户端抽 JSON"，不罢工。
 *  2. 超时 / 连接失败 / 5xx / 429 → 指数退避重试（默认 2 次）；4xx 不重试。
 *  3. 统计 token 与延迟，供上层做预算控制。
 */
class LlmClient(
    /** 注入 sleep 便于单测不真的等待。 */
    private val sleeper: (Long) -> Unit = { ms -> Thread.sleep(ms) },
) {

    companion object {
        /**
         * **只接受 temperature=1 的模型**（实测 2026-11-04：商汤的 `kimi-k3` 传 0.2 会 400，
         * 报 `field Temperature invalid, only 1 is allowed for this model`）。
         */
        private val FIXED_TEMP_MODELS = listOf("kimi-k3")

        /**
         * **思考型模型**（默认会把答案写进 `reasoning_content`，`content` 是空的）。
         * 实测：商汤 `glm-5.2` / `deepseek-flash` / `doubao-seed` 都属于这类。
         */
        private val THINKING_OFF_MODELS = listOf(
            "deepseek-v4", "deepseek-flash", "doubao-seed", "glm-5", "kimi-k3",
        )

        /** 这些主机的**全部**模型都要关思考（商汤实测）。 */
        private val THINKING_OFF_HOSTS = listOf("token.sensenova.cn")

        /** 这些厂商的**全部**模型都要关思考（按 providerId 判断，更稳）。 */
        private val THINKING_OFF_PROVIDERS = listOf("sensenova")

        /** 百炼用 `enable_thinking`（布尔），其它厂商用 `thinking: {type: disabled}`。 */
        private val ENABLE_THINKING_HOSTS = listOf("dashscope.aliyuncs.com", "maas.aliyuncs.com")
    }

    // ── 对外：一次对话 ────────────────────────────────────────────

    fun chat(
        cfg: LlmConfig,
        messages: List<ChatMessage>,
        jsonMode: Boolean = cfg.preferJsonMode,
        maxTokens: Int? = null,
    ): LlmResult {
        if (cfg.normalizedBase.isBlank()) {
            return LlmResult.Err(LlmErrorKind.BadRequest, "Base URL 还没填")
        }
        if (cfg.model.isBlank()) {
            return LlmResult.Err(LlmErrorKind.BadRequest, "模型名还没填")
        }

        var useJson = jsonMode
        var lastErr: LlmResult.Err? = null

        // 第一轮：按配置的 jsonMode 尝试；400 且用了 json 模式 → 立刻降级重试一次
        var attempt = 0
        while (attempt <= cfg.maxRetries) {
            val r = attemptOnce(cfg, messages, useJson, maxTokens)
            if (r is LlmResult.Ok) return r

            val err = r as LlmResult.Err
            lastErr = err

            if (err.kind == LlmErrorKind.BadRequest && useJson) {
                // 典型原因：该厂商不认 response_format。降级，不计入重试次数。
                useJson = false
                continue
            }
            if (!err.kind.isRetryable()) return err

            attempt++
            if (attempt > cfg.maxRetries) break
            sleeper(backoffMs(attempt))
        }
        return lastErr ?: LlmResult.Err(LlmErrorKind.Unknown, "未知错误")
    }

    /** 要求模型返回 JSON 并确保拿到可解析的 JSON 文本。 */
    fun chatJson(
        cfg: LlmConfig,
        system: String,
        user: String,
        /** 可选输出上限：按题数估好传进来，防长输出跑飞/被厂商提前截断（2026-11-12 加）。 */
        maxTokens: Int? = null,
    ): LlmResult {
        val raw = chat(cfg, listOf(ChatMessage.system(system), ChatMessage.user(user)), maxTokens = maxTokens)
        if (raw is LlmResult.Err) return raw
        val ok = raw as LlmResult.Ok
        val json = JsonExtract.extract(ok.content)
            ?: return LlmResult.Err(
                LlmErrorKind.Parse,
                "模型返回里找不到 JSON",
                latencyMs = ok.latencyMs,
                bodySnippet = ok.content.take(300),
            )
        return ok.copy(content = json)
    }

    /** 最小请求验证 Key 与连通性，返回延迟。 */
    fun testConnection(cfg: LlmConfig): LlmResult {
        val r = chat(
            cfg,
            listOf(ChatMessage.user("ping")),
            jsonMode = false,
            maxTokens = 8,
        )
        return r
    }

    /** 拉模型列表；不支持或失败返回 null（界面退化为手填）。 */
    fun listModels(cfg: LlmConfig): List<String>? {
        if (cfg.normalizedBase.isBlank()) return null
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(cfg.normalizedBase + "/models").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("Accept", "application/json")
                if (cfg.apiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer ${cfg.apiKey}")
                }
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use(BufferedReader::readText)
            val arr = JSONObject(body).optJSONArray("data") ?: return null
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() }
            }.ifEmpty { null }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    // ── 内部：单次请求 ───────────────────────────────────────────

    /**
     * 某些模型对参数有硬性要求（实测 2026-11-04）：
     *
     * | 模型 | 症状 | 处理 |
     * |---|---|---|
     * | `kimi-k3`（商汤） | `field Temperature invalid, only 1 is allowed` | **temperature 强制改成 1** |
     * | `glm-5*` / `doubao-seed` / `kimi-k3` | 思考型模型，会把内容放进 `reasoning_content` | 显式关思考 |
     * | 商汤 `token.sensenova.cn` 全部模型 | 同上 | 同上 |
     *
     * 不处理的话：要么直接 400，要么模型返回空内容。
     */
    private fun isFixedTempModel(model: String): Boolean =
        FIXED_TEMP_MODELS.any { model.contains(it, ignoreCase = true) }

    /**
     * 是不是思考型模型。
     *
     * ⚠️ **用 `providerId` 判断厂商，不要用 baseUrl** —— 因为单测里 baseUrl 会被改
     *    （改成 mock 之外的地址就收不到请求了），而 providerId 是稳定的语义标识。
     */
    /**
     * 是否该走 Cloudflare 的**原生视觉协议**（2026-11-13 加）。
     *
     * 条件：baseUrl 是 Cloudflare Workers AI **且**消息里带图片。
     * 纯文本请求仍走标准 OpenAI 协议（那个端点是好的）。
     */
    private fun isCloudflareVision(cfg: LlmConfig, messages: List<ChatMessage>): Boolean {
        if (!cfg.baseUrl.contains("cloudflare.com", ignoreCase = true)) return false
        return messages.any { it.imageBase64 != null }
    }

    /**
     * **Cloudflare Workers AI 原生视觉调用**（2026-11-13 加）。
     *
     * ## 为什么不能用 OpenAI 兼容端点
     *
     * 实测（真机 + 官方文档）：
     * - `/ai/v1/chat/completions` + data URL 图片 → `HTTP 400
     *   Unable to add image when there are no user-supplied nor system-supplied messages.`
     * - 原生 `/ai/run/<model>` + `image: [字节数组]` → **HTTP 200，2.1~2.3 秒**
     *
     * ## 端点推导
     *
     * 用户填的 baseUrl 形如
     * `https://api.cloudflare.com/client/v4/accounts/<acc>/ai/v1`
     * → 去掉末尾 `/v1`，拼 `/run/<model>`：
     * `https://api.cloudflare.com/client/v4/accounts/<acc>/ai/run/@cf/meta/llama-3.2-11b-vision-instruct`
     *
     * ## 响应格式
     *
     * `{"result": {"response": "...", "usage": {...}}, "success": true}`
     */
    private fun cloudflareVision(
        cfg: LlmConfig,
        messages: List<ChatMessage>,
        jsonMode: Boolean,
        maxTokens: Int?,
        started: Long,
    ): LlmResult {
        var conn: HttpURLConnection? = null
        try {
            /** 推导原生 run 端点。 */
            val base = cfg.normalizedBase.removeSuffix("/v1").removeSuffix("/")
            val url = "$base/run/${cfg.model}"

            /** 取第一条带图消息当 prompt + 图片。 */
            val msg = messages.firstOrNull { it.imageBase64 != null }
                ?: return LlmResult.Err(LlmErrorKind.BadRequest, "没有带图片的消息")
            val rawText = messages.joinToString("\n") { it.content }.ifBlank { msg.content }
            /**
             * ⚠️⚠️ **必须把 jsonMode 翻译成 prompt 指令**（2026-11-13 修）。
             *
             * ## 实证
             *
             * 用户在「确认答案」页看到 14 题全是「视觉模型没给出答案」。
             * 根因：`cloudflareVision` 只传 `prompt` + `image`，
             * **完全忽略 `jsonMode`** —— Cloudflare 原生端点没有 `response_format`
             * 字段，模型就按自然语言答（"The answer is A" / "The image shows..."），
             * 而 `Solver` 的 `JSONObject(content).optString("answer")` 取不到 → 空答案。
             *
             * ## 现在
             *
             * jsonMode=true 时在 prompt 末尾追加**硬性 JSON 约束** + 最小样例。
             */
            val text = if (jsonMode) {
                rawText + "\n\n" +
                    "CRITICAL: Output ONLY one JSON object, nothing else. " +
                    "No markdown, no code fence, no explanation, no leading text. " +
                    "Example format: {\"answer\":\"A\",\"confidence\":\"high\"}"
            } else rawText

            val bytes = android.util.Base64.decode(msg.imageBase64, android.util.Base64.DEFAULT)
            if (bytes.isEmpty()) {
                return LlmResult.Err(LlmErrorKind.BadRequest, "图片 base64 解码为空")
            }
            /** Cloudflare 要求 image 是**字节数字数组**（0~255）。 */
            val imgArr = JSONArray()
            bytes.forEach { imgArr.put(it.toInt() and 0xFF) }

            val payload = JSONObject().apply {
                put("prompt", text)
                put("image", imgArr)
                if (maxTokens != null) put("max_tokens", maxTokens)
                put("temperature", cfg.temperature)
            }

            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = cfg.timeoutMs.coerceAtMost(30_000)
                readTimeout = cfg.timeoutMs
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                if (cfg.apiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer ${cfg.apiKey}")
                }
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val latency = System.currentTimeMillis() - started
            val body = readBody(conn, code)

            if (code !in 200..299) {
                return LlmResult.Err(
                    kind = kindOf(code, body),
                    message = friendly(code, body),
                    httpCode = code,
                    latencyMs = latency,
                    bodySnippet = body.take(300),
                )
            }

            val root = runCatching { JSONObject(body) }.getOrNull()
                ?: return LlmResult.Err(
                    LlmErrorKind.Parse, "响应不是 JSON", code, latency, body.take(300),
                )
            val resultObj = root.optJSONObject("result")
            /**
             * ⚠️ **`response` 可能是字符串，也可能已经是 JSON 对象**（2026-11-13 修）。
             *
             * 实测同一模型同一请求：
             * ```json
             * // 有 JSON 约束时
             * {"response": {"answer":"A","confidence":"high"}}
             * // 无约束时
             * {"response": "The answer is A"}
             * ```
             *
             * `optString()` 遇到对象会返回**空字符串**，于是下游
             * `JSONObject("").optString("answer")` 取不到 → 报「视觉模型没给出答案」。
             * 这就是「15 题全部失败」的直接原因。
             *
             * 现在：字符串原样返回；对象则**序列化成 JSON 文本**返回，
             * 让 Solver 那边照常解析。
             */
            val respVal = resultObj?.opt("response")
            val content = when (respVal) {
                null -> null
                is JSONObject -> respVal.toString()
                is JSONArray -> respVal.toString()
                else -> respVal.toString().takeIf { it.isNotBlank() }
            } ?: return LlmResult.Err(
                LlmErrorKind.Parse,
                "响应里没有 result.response",
                    code, latency, body.take(300),
                )
            val usage = root.optJSONObject("result")?.optJSONObject("usage")
            return LlmResult.Ok(
                content = content,
                promptTokens = usage?.optInt("prompt_tokens") ?: 0,
                completionTokens = usage?.optInt("completion_tokens") ?: 0,
                latencyMs = latency,
            )
        } catch (e: SocketTimeoutException) {
            return LlmResult.Err(LlmErrorKind.Timeout, "Cloudflare 视觉请求超时（${cfg.timeoutMs}ms）", latencyMs = elapsed(started))
        } catch (e: Exception) {
            return LlmResult.Err(
                LlmErrorKind.Network,
                "Cloudflare 视觉请求失败：" + (e.message ?: e.javaClass.simpleName).take(150),
                latencyMs = elapsed(started),
            )
        } finally {
            conn?.disconnect()
        }
    }

    private fun isThinkingModel(model: String, cfg: LlmConfig): Boolean =
        THINKING_OFF_MODELS.any { model.contains(it, ignoreCase = true) } ||
            THINKING_OFF_PROVIDERS.contains(cfg.providerId) ||
            THINKING_OFF_HOSTS.any { cfg.baseUrl.contains(it, ignoreCase = true) }

    /** 百炼的关思考参数名不一样（`enable_thinking` 而不是 `thinking.type`）。 */
    private fun usesEnableThinking(cfg: LlmConfig): Boolean =
        cfg.providerId == "dashscope" ||
            ENABLE_THINKING_HOSTS.any { cfg.baseUrl.contains(it, ignoreCase = true) }

    private fun attemptOnce(
        cfg: LlmConfig,
        messages: List<ChatMessage>,
        jsonMode: Boolean,
        maxTokens: Int?,
    ): LlmResult {
        /**
         * ⚠️⚠️ **Cloudflare Workers AI 的图片请求必须走原生协议**（2026-11-13 加）。
         *
         * ## 实测（官方文档 + 真机验证）
         *
         * 它的 OpenAI 兼容端点 `/ai/v1/chat/completions` **不接受 data URL 图片**：
         * ```
         * HTTP 400  Unable to add image when there are no user-supplied
         *           nor system-supplied messages.
         * ```
         *
         * 必须用原生端点 `/ai/run/<model>`，payload 是
         * `{"prompt": "...", "image": [字节数组]}`，
         * 响应是 `{"result": {"response": "..."}}`。
         *
         * 官方文档原话：
         * > send an initial request with `"prompt": "agree"` to accept the license
         *
         * 协议已在本机用同一 token 同意过（返回 "Thank you for agreeing..."）。
         *
         * ## 何时走这里
         *
         * baseUrl 含 `cloudflare.com` **且**消息里带图片。
         * 纯文本请求仍走标准 OpenAI 协议。
         */
        if (isCloudflareVision(cfg, messages)) {
            return cloudflareVision(cfg, messages, jsonMode, maxTokens, started = System.currentTimeMillis())
        }
        val started = System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        try {
            val payload = JSONObject().apply {
                put("model", cfg.model)
                // 固定温度的模型（kimi-k3）只接受 1
                put("temperature", if (isFixedTempModel(cfg.model)) 1.0 else cfg.temperature)
                put("messages", JSONArray().apply {
                    messages.forEach { m ->
                        /**
                         * **多模态消息**（2026-11-06 加）。
                         *
                         * 有图片时按 OpenAI 兼容格式发 content 数组：
                         * ```json
                         * [{"type":"text","text":"…"},
                         *  {"type":"image_url","image_url":{"url":"data:image/png;base64,…"}}]
                         * ```
                         * 用于识别学习通图形验证码。
                         */
                        /**
                         * **多图列表优先**（2026-11-14 加）：图片题的题干+选项是
                         * 多张图，全部按序进 content 数组（OVH Qwen2.5-VL 实测通过）。
                         */
                        if (m.imageBase64List.isNotEmpty()) {
                            val contentArr = JSONArray()
                                .put(JSONObject().put("type", "text").put("text", m.content))
                            m.imageBase64List.forEach { b64 ->
                                contentArr.put(
                                    JSONObject().put(
                                        "type", "image_url",
                                    ).put(
                                        "image_url",
                                        JSONObject().put(
                                            "url",
                                            "data:${m.imageListMime};base64,$b64",
                                        ),
                                    ),
                                )
                            }
                            put(JSONObject().put("role", m.role).put("content", contentArr))
                        } else if (m.imageBase64 != null) {
                            put(
                                JSONObject().put("role", m.role).put(
                                    "content",
                                    JSONArray()
                                        .put(
                                            JSONObject()
                                                .put("type", "text")
                                                .put("text", m.content),
                                        )
                                        .put(
                                            JSONObject()
                                                .put("type", "image_url")
                                                .put(
                                                    "image_url",
                                                    JSONObject().put(
                                                        "url",
                                                        "data:${m.imageMime};base64,${m.imageBase64}",
                                                    ),
                                                ),
                                        ),
                                ),
                            )
                        } else {
                            put(JSONObject().put("role", m.role).put("content", m.content))
                        }
                    }
                })
                if (maxTokens != null) put("max_tokens", maxTokens)
                if (jsonMode) put("response_format", JSONObject().put("type", "json_object"))
                // 关思考：思考型模型默认会把内容写进 reasoning_content，content 就空了。
                // ⚠️ **不同厂商的参数名不一样**（实测 2026-11-04）：
                //   - 百炼（dashscope）：`enable_thinking: false`（顶层布尔）
                //   - 其它（商汤/智谱等）：`thinking: {type: "disabled"}`
                if (isThinkingModel(cfg.model, cfg)) {
                    if (usesEnableThinking(cfg)) {
                        put("enable_thinking", false)
                    } else {
                        put("thinking", JSONObject().put("type", "disabled"))
                    }
                }
            }

            conn = (URL(cfg.normalizedBase + "/chat/completions").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = cfg.timeoutMs.coerceAtMost(30_000)
                readTimeout = cfg.timeoutMs
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                if (cfg.apiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer ${cfg.apiKey}")
                }
            }

            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val latency = System.currentTimeMillis() - started
            val body = readBody(conn, code)

            if (code !in 200..299) {
                return LlmResult.Err(
                    kind = kindOf(code, body),
                    message = friendly(code, body),
                    httpCode = code,
                    latencyMs = latency,
                    bodySnippet = body.take(300),
                )
            }

            val root = runCatching { JSONObject(body) }.getOrNull()
                ?: return LlmResult.Err(
                    LlmErrorKind.Parse, "响应不是 JSON", code, latency, body.take(300),
                )

            val message = root.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
            val content = message?.optString("content")?.takeIf { it.isNotEmpty() }
                // 思考型模型：内容可能落在 reasoning_content（实测商汤的 glm-5.2 会这样）
                ?: message?.optString("reasoning_content")?.takeIf { it.isNotEmpty() }
                /**
                 * ⚠️ **OVH 用的字段名是 `reasoning`（没有 `_content` 后缀）**（2026-11-14 修）。
                 *
                 * 实测 OVH 匿名端点的 Qwen3.5 / 3.6 系列：
                 * ```
                 * message keys: ['role', 'reasoning']       ← 不是 reasoning_content
                 * reasoning = "The user wants me to identify the text in the image..."
                 * content   = （空）
                 * ```
                 * 老兜底只认 `reasoning_content` → 取不到 → 报「响应里没有 content」。
                 */
                ?: message?.optString("reasoning")?.takeIf { it.isNotEmpty() }
                ?: return LlmResult.Err(
                    LlmErrorKind.Parse, "响应里没有 choices[0].message.content", code, latency, body.take(300),
                )

            val usage = root.optJSONObject("usage")
            return LlmResult.Ok(
                content = content,
                promptTokens = usage?.optInt("prompt_tokens") ?: 0,
                completionTokens = usage?.optInt("completion_tokens") ?: 0,
                latencyMs = latency,
                usedJsonMode = jsonMode,
            )
        } catch (e: SocketTimeoutException) {
            return LlmResult.Err(LlmErrorKind.Timeout, "请求超时（${cfg.timeoutMs}ms）", latencyMs = elapsed(started))
        } catch (e: UnknownHostException) {
            return LlmResult.Err(LlmErrorKind.Network, "域名解析失败：${e.message}", latencyMs = elapsed(started))
        } catch (e: Exception) {
            return LlmResult.Err(
                LlmErrorKind.Network,
                (e.message ?: e.javaClass.simpleName).take(200),
                latencyMs = elapsed(started),
            )
        } finally {
            conn?.disconnect()
        }
    }

    private fun readBody(conn: HttpURLConnection, code: Int): String = try {
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        stream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
    } catch (_: Exception) {
        ""
    }

    private fun elapsed(started: Long) = System.currentTimeMillis() - started

    private fun backoffMs(attempt: Int): Long = (500L shl (attempt - 1)).coerceAtMost(8_000L)

    private fun kindOf(code: Int, body: String = ""): LlmErrorKind = when {
        /**
         * **额度耗尽优先于鉴权判断**（2026-11-27 加）。
         * 百炼免费额度用完也是 403，但 body 里是 Quota 类错误码 ——
         * 归到 Unauthorized 会让上层「换模型重试」直接放弃（实测整份作业全挂）。
         */
        code == 403 && isQuotaBody(body) -> LlmErrorKind.Quota
        code == 429 && isQuotaBody(body) -> LlmErrorKind.Quota
        code in listOf(401, 403) -> LlmErrorKind.Unauthorized
        code == 429 -> LlmErrorKind.RateLimited
        code in 400..499 -> LlmErrorKind.BadRequest
        code in 500..599 -> LlmErrorKind.ServerError
        else -> LlmErrorKind.Unknown
    }

    /** 响应体是否是「额度耗尽」类错误（百炼/通用 OpenAI 兼容口径）。 */
    private fun isQuotaBody(body: String): Boolean =
        body.contains("AllocationQuota", ignoreCase = true) ||
            body.contains("insufficient_quota", ignoreCase = true) ||
            body.contains("Free quota exhausted", ignoreCase = true) ||
            body.contains("exceeded your current quota", ignoreCase = true)

    private fun friendly(code: Int, body: String): String {
        // 尽量把厂商返回的 error.message 抠出来，方便用户看懂
        val detail = runCatching {
            JSONObject(body).optJSONObject("error")?.optString("message")
                ?: JSONObject(body).optString("message")
                ?: JSONObject(body).optString("msg")
        }.getOrNull()?.takeIf { it.isNotBlank() }

        val head = when {
            code in listOf(401, 403) && isQuotaBody(body) -> "该模型免费额度已用完（自动换模型继续）"
            code == 401 || code == 403 -> "Key 无效或没有权限"
            code == 429 -> "被限流了，歇一会儿再试"
            code in 400..499 -> "请求被拒绝"
            code in 500..599 -> "服务端错误"
            else -> "HTTP $code"
        }
        /**
         * ⚠️ **带上响应体片段**（2026-11-14 修「502 看不到原因」）。
         *
         * 之前 502 只显示「服务端错误（HTTP 502）」，看不到上游到底报了什么。
         * 现在把 body 前 120 字带上（脱敏：不含 key）。
         */
        val bodyHint = body.take(120).replace(Regex("\\s+"), " ").trim()
        return when {
            detail != null -> "$head：$detail"
            bodyHint.isNotEmpty() -> "$head（HTTP $code）：$bodyHint"
            else -> "$head（HTTP $code）"
        }
    }
}

/** 这些错误值得重试；4xx（除 429）重试没意义。 */
fun LlmErrorKind.isRetryable(): Boolean = when (this) {
    LlmErrorKind.Network, LlmErrorKind.Timeout, LlmErrorKind.ServerError, LlmErrorKind.RateLimited -> true
    else -> false
}