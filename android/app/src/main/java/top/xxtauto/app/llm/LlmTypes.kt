package top.xxtauto.app.llm

/**
 * 模型接入的公共类型。
 *
 * 设计原则（见《开发文档》§2.3 / §4.7）：
 *  1. 只依赖 OpenAI 兼容协议（`POST {baseURL}/chat/completions`），一个客户端覆盖所有厂商；
 *  2. **不依赖 Android API** —— 这样能在纯 JVM 单元测试里跑（本地 mock 服务器），
 *     不用真花用户的 Key 就能自测；
 *  3. 请求全部在 Kotlin 侧发出 → **API Key 永不进入网页上下文**。
 */

/** 一次调用的配置。`apiKey` 只存在于内存，不落盘、不写日志。 */
data class LlmConfig(
    val providerId: String,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val temperature: Double = 0.3,
    val timeoutMs: Int = 60_000,
    /**
     * **图片题的单独超时**（2026-11-13 加）。
     *
     * ## 为什么要单独设
     *
     * 图片题是「每题一次独立视觉调用」，15 题就是 15 次请求；
     * 而 `timeoutMs = 60s` + `maxRetries = 2` ⇒ **单题最坏 180 秒**。
     * 4 路并发下，一道卡死的题能把整份拖到几分钟，用户只觉得"卡住了"。
     *
     * ## 35 秒的依据
     *
     * 视觉模型正常响应 3~15 秒；超过 35 秒基本是限流排队或网络异常，
     * **快速失败比死等更有价值** —— 失败会给明确原因，用户能决定重试还是手填。
     */
    val imageTimeoutMs: Int = 35_000,
    val maxRetries: Int = 2,
    /** 是否尝试 `response_format: json_object`（不支持会自动降级）。 */
    val preferJsonMode: Boolean = true,
) {
    /** 规整后的 base URL（去掉末尾斜杠，避免拼出 `//chat/completions`）。 */
    val normalizedBase: String get() = baseUrl.trim().trimEnd('/')
}

/**
 * 一条对话消息。
 *
 * ## 多模态支持（2026-11-06 加）
 *
 * `imageBase64` 非空时，会按 OpenAI 兼容的多模态格式发送：
 * ```json
 * {"role":"user","content":[
 *   {"type":"text","text":"..."},
 *   {"type":"image_url","image_url":{"url":"data:image/png;base64,..."}}
 * ]}
 * ```
 *
 * 用途：识别学习通的 4 位图形验证码（`/processVerifyPng.ac`）。
 * 那个验证码是白底蓝字、无干扰线，视觉模型识别准确率很高。
 */
data class ChatMessage(
    val role: String,
    val content: String,
    /** PNG/JPEG 的 base64（不含 `data:` 前缀）。非空则按多模态发送。 */
    val imageBase64: String? = null,
    /** 图片 MIME，默认 png。 */
    val imageMime: String = "image/png",
    /**
     * **多图列表**（2026-11-14 加）：图片题的题干+选项是**多张图**，
     * 全部按顺序发进 content 数组（OpenAI 兼容）。
     * 非空时以此为准，忽略单图字段。
     */
    val imageBase64List: List<String> = emptyList(),
    /** 多图公共 MIME。 */
    val imageListMime: String = "image/jpeg",
) {
    companion object {
        fun system(content: String) = ChatMessage("system", content)
        fun user(content: String) = ChatMessage("user", content)

        /** 带图片的用户消息（多模态）。 */
        fun userWithImage(content: String, imageBase64: String, mime: String = "image/png") =
            ChatMessage("user", content, imageBase64, mime)
    }
}

enum class LlmErrorKind {
    /** DNS/连接失败 */
    Network,
    Timeout,
    /** 401/403：Key 错或没权限 */
    Unauthorized,
    /**
     * **免费额度耗尽**（2026-11-27 加）。
     *
     * 百炼等厂商按「账号 × 模型」独立计免费额度，用完返回
     * 403 `AllocationQuota.FreeTierOnly` / `insufficient_quota`。
     * 这不是 Key 坏了 —— **换同厂商另一个模型就能继续**。
     * 必须与 Unauthorized 区分：后者换模型也没用，前者换模型立刻恢复。
     */
    Quota,
    /** 429：限流 */
    RateLimited,
    /** 4xx：请求本身有问题（模型名错、参数不合法） */
    BadRequest,
    /** 5xx */
    ServerError,
    /** 响应不是预期结构 */
    Parse,
    Unknown,
}

sealed interface LlmResult {
    data class Ok(
        val content: String,
        val promptTokens: Int = 0,
        val completionTokens: Int = 0,
        val latencyMs: Long = 0,
        /** 实际是否用了 json_object 模式（降级时为 false）。 */
        val usedJsonMode: Boolean = false,
    ) : LlmResult

    data class Err(
        val kind: LlmErrorKind,
        val message: String,
        val httpCode: Int? = null,
        val latencyMs: Long = 0,
        /** 原始响应体片段（脱敏后），用于排查；不含 Key。 */
        val bodySnippet: String = "",
    ) : LlmResult
}

/** 从模型返回里抽出 JSON（处理 ```json 围栏、前后废话、嵌套括号与字符串转义）。 */
object JsonExtract {
    fun extract(text: String): String? {
        val t = text.trim()
            .removePrefix("```json").removePrefix("```JSON").removePrefix("```")
            .removeSuffix("```")
            .trim()
        if (t.isEmpty()) return null

        val start = t.indexOfFirst { it == '{' || it == '[' }
        if (start < 0) return null
        val open = t[start]
        val close = if (open == '{') '}' else ']'

        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until t.length) {
            val c = t[i]
            if (inStr) {
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> inStr = false
                }
            } else {
                when (c) {
                    '"' -> inStr = true
                    open -> depth++
                    close -> {
                        depth--
                        if (depth == 0) return t.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }
}