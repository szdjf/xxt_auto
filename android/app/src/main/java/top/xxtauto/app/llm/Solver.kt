package top.xxtauto.app.llm

import org.json.JSONArray
import org.json.JSONObject

/**
 * 答案生成（M2.4）。
 *
 * 职责：`Question[] → AnswerDraft[]`。
 *
 * 流程（对应《开发文档》§4.4）：
 *  1. 把题目打包成一次 LLM 调用（整卷一次，省钱省时间）；
 *  2. 要求返回严格 JSON；
 *  3. **校验**：题数一致、qid 对齐、答案形态与题型匹配（单选只能一个选项值…）；
 *     校验不过的题标记为"需人工"，**绝不硬塞**；
 *  4. 图片题 / 未知题型直接标人工。
 *
 * 纯逻辑（不依赖 Android API）→ 可以在 JVM 里对着 mock 厂商自测。
 */

/** 一道待作答的题（来自注入脚本上报）。 */
data class SolveQuestion(
    val qid: String,
    /** 归一化题型。 */
    val type: String,
    val stem: String,
    /** 选项：value 是提交用的值（A / true），label 是给用户看的。 */
    val options: List<SolveOption>,
    /** 填空个数。 */
    val blanks: Int = 0,
    /** 分值。 */
    val score: Double? = null,
    /**
     * **题干图片 URL**（2026-11-12 加，扫描卷图片题用）。
     * 题干没文字只有图时非空；宿主下载成 base64 填进 stemImageBase64。
     */
    val stemImages: List<String> = emptyList(),
    /** 题干图（PNG/JPEG base64，不含 data: 前缀）——由宿主下载后填入。 */
    val stemImageBase64: String? = null,
    /** 题干图 MIME。 */
    val stemImageMime: String = "image/jpeg",
    /**
     * **第二张题干图**（2026-11-13 加）。
     *
     * 采集到 3 张图时，前 2 张一起给视觉模型 —— 只给 1 张会丢信息
     * （统计题常有多张图表），3 张全给又会让 token 翻倍变慢。
     */
    val stemImageBase64Extra: String? = null,
    /**
     * **全部题干图**（2026-11-14 加）：题干+选项是多张图（每张都可能带
     * 关键内容），全部发给视觉模型 —— 只发第一张会让模型看不到选项而瞎猜
     * （实测《非参数统计》整卷图片题错误率高的根因）。
     */
    val stemImageBase64List: List<String> = emptyList(),
)

data class SolveOption(val value: String, val label: String)

/** 一份答案草稿（还没写进页面）。 */
data class AnswerDraft(
    val qid: String,
    /** 归一化后的答案文本；写回时由 adapter 编码。 */
    val answer: String,
    /** 来源：ai / manual。 */
    val source: String,
    /** 置信度：high / medium / low / unknown。 */
    val confidence: String,
    /** 模型给的理由 / 依据。 */
    val reason: String? = null,
    val model: String? = null,
    val tokens: Int = 0,
    /** 校验失败时的原因（此时 source=manual）。 */
    val error: String? = null,
)

/** 一次作答的结果。 */
data class SolveOutcome(
    val drafts: List<AnswerDraft>,
    /** 整卷是否全部拿到可用答案。 */
    val complete: Boolean,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val latencyMs: Long = 0,
    val error: String? = null,
    /**
     * **失败明细**（2026-11-13 加）。
     *
     * 原来只汇总成一句 `error`（`errors.firstOrNull()`），
     * 用户根本不知道"哪几题失败、为什么失败"——到底是超时、被限流、
     * Key 错了、还是模型返回的东西解析不出来。
     *
     * 现在按题记录，UI 可以逐条显示（红字/弹窗，具体样式待定）。
     */
    val failures: List<SolveFailure> = emptyList(),
)

/**
 * 一题作答失败的明细（2026-11-13 加）。
 *
 * @param qid 题号（页面上用来定位）
 * @param kind 失败类型 —— 决定用户该做什么：
 *   - `timeout` 超时 → 可重试
 *   - `rateLimited` 限流 → 等一会儿再试 / 减少并发
 *   - `unauthorized` Key 无效 → 去设置里检查
 *   - `parse` 模型返回格式不对 → 可重试
 *   - `noImage` 题干图没下载到 → 网络问题
 *   - `other` 其它
 * @param message 给用户看的一句话（中文、不含敏感信息）
 */
data class SolveFailure(
    val qid: String,
    val kind: String,
    val message: String,
)

object Solver {

    /** 系统提示词：只要 JSON，不要废话。 */
    val SYSTEM_PROMPT: String = """
你是考试答题助手。根据给出的题目直接给出答案，只输出 JSON，不要任何解释性文字。
输出格式（必须严格遵守）：
{"answers":[{"qid":"题目id","answer":"答案","confidence":"high|medium|low"}]}
规则：
- answer 必须只包含答案本身，不要复述题目；不要输出 reason 字段（省时间）。
- 单选题 answer 填选项的内容文本；多选题填多个选项内容，用"、"分隔；判断题填"对"或"错"；填空题按空位顺序用"|"分隔。
- **若题干/图片里的选项自带字母编号（如 A. xxx B. xxx），answer 直接填字母（如 "A"）** —— 字母就是提交用的选项值。
- 拿不准就把 confidence 填 low 或 medium，不要编造。
""".trimIndent()

    /**
     * 生成答案。
     *
     * @param questions 待作答的题（**只应包含能自动作答的题**；人工题由调用方排除）
     */
    fun solve(
        client: LlmClient,
        cfg: LlmConfig,
        questions: List<SolveQuestion>,
        /** 视觉模型配置（题干图题用）；空则回落到主模型（主模型得真是视觉模型才有效）。 */
        visionCfg: LlmConfig? = null,
        /** 进度回调（已完成块数 / 总块数）——UI 据此显示"模型 2/3 块完成"。 */
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
    ): SolveOutcome {
        if (questions.isEmpty()) {
            return SolveOutcome(drafts = emptyList(), complete = true, error = "没有需要作答的题目")
        }

        /**
         * **图片题分流**（2026-11-12 加，修「扫描卷 0 题能做」）。
         *
         * 题干没文字、只有一张图（扫描卷）：文本模型读不了 → 走**视觉模型**
         * （宿主已把题干图下载成 base64），每题一次调用、多线程并发。
         * 文本题走原来的并发分块路径。
         */
        /**
         * ⚠️ **"有文字 + 带图"也是图片题**（2026-11-13 改）。
         *
         * 原来 `imageQs = stemImageBase64 != null && stem.isBlank()` ——
         * 只把「纯图无字」当图片题。但用户那 15 道单选题是
         * **题干有文字 + 配统计图**，`hasImage=true` 却被规则排除，
         * 整份作业 0 题能做，用户问「不是视觉模型的问题吗」。
         *
         * 现在：**只要有题干图就走视觉模型**（文字一并带上，模型看图+看字更准）。
         */
        val imageQs = questions.filter { it.stemImageBase64 != null }
        val textQs = questions.filter { it.stemImageBase64 == null }

        // 进度计数：块数 + 图片题数 = 总单元数，每完成一个单元回调一次
        val totalUnits =
            if (textQs.isEmpty()) imageQs.size
            else if (imageQs.isEmpty()) ((textQs.size + CHUNK_SIZE - 1) / CHUNK_SIZE)
            else ((textQs.size + CHUNK_SIZE - 1) / CHUNK_SIZE) + imageQs.size
        val doneUnits = java.util.concurrent.atomic.AtomicInteger()
        fun markDone() {
            onProgress?.invoke(doneUnits.incrementAndGet(), totalUnits)
        }

        if (imageQs.isNotEmpty() && textQs.isEmpty()) {
            return solveImages(client, visionCfg ?: cfg, imageQs, ::markDone)
        }
        if (imageQs.isEmpty()) {
            return solveText(client, cfg, textQs, ::markDone)
        }
        // 混合：两边并发跑，最后按原题序拼草稿
        var textOutcome: SolveOutcome? = null
        val imgDrafts = java.util.concurrent.ConcurrentHashMap<String, AnswerDraft>()
        val t1 = Thread {
            textOutcome = solveText(client, cfg, textQs, ::markDone)
        }
        val imgThreads = imageQs.map { q ->
            Thread {
                imgDrafts[q.qid] = solveImageOne(client, visionCfg ?: cfg, q)
                markDone()
            }.also { it.start() }
        }
        t1.start()
        imgThreads.forEach { it.join() }
        t1.join()

        val byQid = HashMap<String, AnswerDraft>()
        textOutcome?.drafts?.forEach { byQid[it.qid] = it }
        imgDrafts.forEach { (qid, d) -> byQid[qid] = d }
        val drafts = questions.map { q ->
            byQid[q.qid] ?: AnswerDraft(q.qid, "", "manual", "unknown", error = "模型没返回这题")
        }
        val all = SolveOutcome(
            drafts = drafts,
            complete = drafts.all { it.source == "ai" && it.answer.isNotBlank() },
            promptTokens = textOutcome?.promptTokens ?: 0,
            completionTokens = textOutcome?.completionTokens ?: 0,
            latencyMs = textOutcome?.latencyMs ?: 0,
            error = textOutcome?.error,
        )
        return all
    }

    /**
     * **全部是图片题**：限并发调视觉模型，按原题序拼结果。
     *
     * ⚠️⚠️ **限制并发数（2026-11-13 修「AI 作答很慢」）**。
     *
     * ## 原来为什么慢
     *
     * 旧实现是 `imageQs.map { Thread { solveImageOne(...) }.also { it.start() } }`
     * —— **每题一个线程、全部同时发**。
     *
     * 15 道图片题 = 瞬间 15 个并发请求打到同一个 API 端点。
     * 服务端通常按 QPS 限流，超出的请求会被排队 / 返回 429 /
     * 触发 `LlmClient` 的重试退避 → **总耗时反而比串行还长**。
     *
     * ## 现在
     *
     * 用固定大小线程池（[IMAGE_CONCURRENCY] = 4 路并行）：
     * - 既保留并发收益（4 路 ≫ 1 路）
     * - 又不会把服务端打爆触发限流
     * - 15 题 ÷ 4 ≈ 4 轮，每轮 ~3-8s ⇒ 约 15~30s 完成（原来可能几分钟）
     */
    private fun solveImages(
        client: LlmClient,
        cfg: LlmConfig,
        imageQs: List<SolveQuestion>,
        onUnitDone: () -> Unit = {},
    ): SolveOutcome {
        /** **图片题用更短的超时**（2026-11-13 加）：快速失败 + 明确原因，比死等 180s 好。 */
        val imgCfg = cfg.copy(timeoutMs = cfg.imageTimeoutMs)
        val drafts = java.util.concurrent.ConcurrentHashMap<String, AnswerDraft>()
        val failures = java.util.concurrent.ConcurrentLinkedQueue<SolveFailure>()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(
            IMAGE_CONCURRENCY.coerceAtMost(imageQs.size.coerceAtLeast(1)),
        )
        val futures = imageQs.map { q ->
            pool.submit {
                val d = solveImageOne(client, imgCfg, q)
                drafts[q.qid] = d
                if (d.error != null) {
                    failures.add(
                        SolveFailure(
                            qid = q.qid,
                            kind = classifyFailure(d.error),
                            message = friendlyFailure(d.error),
                        ),
                    )
                }
                onUnitDone()
            }
        }
        pool.shutdown()
        /**
         * 等待上限：按【轮数 × (单题超时 + 余量)】算。
         *
         * 原来写死 90s/轮，而单题超时现在 35s、`maxRetries=2` ⇒ 最坏 105s/题，
         * 一轮 4 题并行 ⇒ 一轮最坏 105s。所以取 `轮数 × (imageTimeout*3 + 30)`。
         */
        val rounds = (imageQs.size + IMAGE_CONCURRENCY - 1) / IMAGE_CONCURRENCY
        val waitSec = (rounds * (cfg.imageTimeoutMs / 1000 * 3 + 30)).toLong()
        pool.awaitTermination(waitSec, java.util.concurrent.TimeUnit.SECONDS)
        futures.forEach { runCatching { it.get() } }
        val ordered = imageQs.map { q ->
            drafts[q.qid] ?: AnswerDraft(q.qid, "", "manual", "unknown", error = "超时未返回")
        }
        /** 兜底：没进线程（`awaitTermination` 超时）的题也要有明细。 */
        val covered = failures.map { it.qid }.toSet()
        ordered.filter { it.source != "ai" && it.qid !in covered }.forEach { d ->
            failures.add(
                SolveFailure(
                    qid = d.qid,
                    kind = "timeout",
                    message = "超过 ${cfg.imageTimeoutMs / 1000} 秒未返回，可能网络慢或被限流",
                ),
            )
        }
        return SolveOutcome(
            drafts = ordered,
            complete = ordered.all { it.source == "ai" && it.answer.isNotBlank() },
            latencyMs = 0,
            error = failures.firstOrNull()?.message,
            failures = failures.toList(),
        )
    }

    /**
     * 把底层错误串归类成给用户看的原因（2026-11-13 加）。
     *
     * 分类依据是 `LlmClient` 里 `friendly(code, body)` 产出的中文文案，
     * 以及异常信息里的关键字 —— 不依赖具体厂商。
     */
    private fun classifyFailure(err: String?): String {
        val e = err ?: return "other"
        return when {
            e.contains("超时") || e.contains("timeout", true) || e.contains("timed out", true) ->
                "timeout"
            e.contains("限流") || e.contains("429") || e.contains("频率") || e.contains("过多") ->
                "rateLimited"
            e.contains("Key") || e.contains("401") || e.contains("403") ||
                e.contains("鉴权") || e.contains("未授权") -> "unauthorized"
            e.contains("解析") || e.contains("JSON") || e.contains("格式") -> "parse"
            e.contains("图片") || e.contains("image") -> "noImage"
            e.contains("网络") || e.contains("连接") || e.contains("DNS") -> "network"
            else -> "other"
        }
    }

    /** 把失败原因压缩成一句人话（不带 qid，UI 自己拼）。 */
    private fun friendlyFailure(err: String?): String {
        val e = err ?: return "未知原因"
        return when (classifyFailure(e)) {
            "timeout" -> "请求超时（网络慢或模型排队）"
            "rateLimited" -> "被接口限流，稍后重试或减少题量"
            "unauthorized" -> "API Key 无效或无权限，去设置里检查"
            "parse" -> "模型返回格式不对，可重试"
            "noImage" -> "题干图片没下载到，检查网络"
            "network" -> "网络连接失败"
            else -> e.take(60)
        }
    }

    /** 单题视觉作答：把**全部**题干图（题干+选项）发给视觉模型，先转写再作答。 */
    private fun solveImageOne(client: LlmClient, cfg: LlmConfig, q: SolveQuestion): AnswerDraft {
        val started = System.currentTimeMillis()
        val images = if (q.stemImageBase64List.isNotEmpty()) {
            q.stemImageBase64List
        } else {
            listOfNotNull(q.stemImageBase64, q.stemImageBase64Extra)
        }
        val opts = if (q.options.isEmpty()) "" else "选项：" + q.options.joinToString("；") { "${it.value}=${it.label}" }
        val user = buildString {
            append("题型=").append(q.type).append('\n')
            append("这是**同一道题目的多张图片**（按顺序分别是题干、选项，全部阅读）。\n")
            if (q.stem.isNotBlank()) append("已知文字：").append(q.stem.take(200)).append('\n')
            if (opts.isNotEmpty()) append(opts).append('\n')
            append("请：① 先逐字转写图片里的题干与每个选项（选项标注字母 A/B/…）；")
            append("② 再作答。只输出 JSON：{\"qid\":\"").append(q.qid)
                .append("\",\"transcription\":\"…\",\"answer\":\"…\",\"confidence\":\"high|medium|low\"}。")
            append("answer 填选项字母（选项带字母编号时）。")
        }
        val msgs = listOf(
            ChatMessage.system(SYSTEM_PROMPT),
            ChatMessage(
                "user", user,
                imageBase64 = images.firstOrNull(),
                imageMime = q.stemImageMime,
                imageBase64List = images,
                imageListMime = q.stemImageMime,
            ),
        )
        /**
         * **OVH 链式轮换**（2026-11-14 加）：当前模型 429/失败 → 换链里下一个
         * （匿名配额按 IP+模型分桶）。只在 baseUrl 是 OVH 时启用。
         */
        val chain: List<String> = if (cfg.baseUrl.contains("ovh.net", ignoreCase = true)) {
            listOf(cfg.model) + OVH_VISION_CHAIN.filter { it != cfg.model }
        } else {
            listOf(cfg.model)
        }
        var r: LlmResult = LlmResult.Err(LlmErrorKind.Network, "未调用")
        var usedModel = cfg.model
        for (model in chain) {
            val stepCfg = if (model == cfg.model) cfg else cfg.copy(model = model)
            usedModel = stepCfg.model
            r = client.chat(stepCfg, msgs, jsonMode = true, maxTokens = 500)
            if (r is LlmResult.Ok) break
            val msg = (r as LlmResult.Err).message
            /** 只有配额/限流/服务端/网络类错误才换模型；鉴权/参数错误换了也没用。 */
            if (r is LlmResult.Err && r.kind in listOf(LlmErrorKind.Unauthorized, LlmErrorKind.BadRequest)) break
        }
        val latency = System.currentTimeMillis() - started
        if (r is LlmResult.Err) {
            return AnswerDraft(q.qid, "", "manual", "unknown", model = usedModel, error = r.message)
        }
        val ok = r as LlmResult.Ok
        /**
         * **解析答案：JSON → 裸答案 → 文本兜底**（2026-11-13 强化）。
         *
         * ## 为什么不能只认 JSON
         *
         * 用户在「确认答案」页看到 14 题全是「视觉模型没给出答案」。
         * 除了 `cloudflareVision` 忽略 jsonMode 那个 bug 之外，
         * 小模型即使收到 JSON 指令，也常返回：
         * - `A`（裸选项）
         * - `The answer is A`
         * - `"A"`
         * 这些都不是合法 JSON，`optString("answer")` 一律取空。
         *
         * ## 现在
         *
         * 1. 先按 JSON 取 `answer`
         * 2. 失败 → 抓第一个独立的大写选项字母（A~H）
         * 3. 再失败 → 取首行非空文本（截断 120 字）
         */
        val answer = run {
            /** ① JSON 路径。 */
            val fromJson = try {
                val obj = JSONObject(ok.content.let { JsonExtract.extract(it) ?: it })
                obj.optString("answer").trim()
            } catch (_: Exception) {
                ""
            }
            if (fromJson.isNotEmpty()) return@run fromJson

            val txt = ok.content.trim()
            /** ② 裸选项字母：单独出现的 A~H（避免从单词里误抓）。 */
            Regex("(?:^|[^A-Za-z])([A-H])(?:[^A-Za-z]|$)").find(txt)?.let { m ->
                val letter = m.groupValues[1]
                /** 只有题目确实是选择题时才认字母。 */
                if (q.type == "single" || q.type == "multiple" || q.type == "judge") {
                    return@run letter
                }
            }
            /** ③ 文本兜底：首行非空、去引号、截断。 */
            txt.lineSequence().map { it.trim().trim('"', '\'', '。', '.', ',') }
                .firstOrNull { it.isNotBlank() && !it.startsWith("{") }
                ?.take(120) ?: ""
        }
        if (answer.isEmpty()) {
            return AnswerDraft(
                q.qid, "", "manual", "unknown",
                model = cfg.model, tokens = ok.completionTokens,
                error = "视觉模型没给出答案（原文：" +
                    ok.content.trim().take(60).replace("\n", " ") + "）",
            )
        }
        val bad = checkShape(q, answer)
        if (bad != null) {
            return AnswerDraft(q.qid, answer, "manual", "unknown", model = cfg.model, tokens = ok.completionTokens, error = bad)
        }
        return AnswerDraft(q.qid, answer, "ai", "medium", model = cfg.model, tokens = ok.completionTokens)
    }

    /** 文本题求解（并发分块）。 */
    private fun solveText(
        client: LlmClient,
        cfg: LlmConfig,
        questions: List<SolveQuestion>,
        onUnitDone: () -> Unit = {},
    ): SolveOutcome {
        if (questions.isEmpty()) {
            return SolveOutcome(drafts = emptyList(), complete = true)
        }

        /**
         * **并发分块**（2026-11-12 加，修「答题慢」）。
         *
         * 原来整卷一次 LLM 调用：N 题串行生成，题越多越慢（单次延迟 ≈ 每题延迟 × N）。
         * 现在按 CHUNK_SIZE 分块、每块一个线程**并发**调模型：
         *   9 题 → 2 块并发 → 墙钟时间约减半；20+ 题 → 3~4 块 → 3~4 倍提速。
         * 每块独立解析/校验，一块失败只作废那一块，不再整卷作废。
         */
        val chunks = questions.chunked(CHUNK_SIZE)
        if (chunks.size == 1) {
            val o = solveSingle(client, cfg, chunks[0])
            onUnitDone()
            return o
        }

        val outcomes = arrayOfNulls<SolveOutcome>(chunks.size)
        val threads = chunks.mapIndexed { idx, chunk ->
            Thread {
                outcomes[idx] = solveSingle(client, cfg, chunk)
                onUnitDone()
            }.also { it.start() }
        }
        threads.forEach { it.join() }

        val drafts = ArrayList<AnswerDraft>(questions.size)
        var complete = true
        var promptTokens = 0
        var completionTokens = 0
        var latency = 0L
        var firstError: String? = null
        for (o in outcomes) {
            val oc = o ?: SolveOutcome(
                drafts = emptyList(), complete = false, error = "分块调用失败（线程异常）",
            )
            drafts.addAll(oc.drafts)
            if (!oc.complete) complete = false
            promptTokens += oc.promptTokens
            completionTokens += oc.completionTokens
            latency = maxOf(latency, oc.latencyMs)
            if (firstError == null && oc.error != null) firstError = oc.error
        }
        return SolveOutcome(
            drafts = drafts,
            complete = complete,
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            latencyMs = latency,
            error = firstError,
        )
    }

    /** 每块题数：8 题/块 —— 单块不至于太大（JSON 长输出超时），并发收益又明显。 */
    private const val CHUNK_SIZE = 8

    /**
     * **OVH 匿名视觉模型链**（2026-11-14 加，移植 dsh-vision-router 的核心设计）。
     * 匿名配额按 IP+模型各算一份 —— 一个模型 429 就换下一个（独立桶），
     * 不再让整题掉进低质量的 OCR 兜底。
     */
    private val OVH_VISION_CHAIN = listOf(
        "Qwen2.5-VL-72B-Instruct",
        "Qwen3.5-397B-A17B",
        "Qwen3.6-27B",
        "Qwen3.5-9B",
    )

    /**
     * **图片题并发上限**（2026-11-13 加）。
     *
     * 图片题是「每题一次独立调用」，不像文字题能 8 题打包成一次。
     * 15 题全并发会打爆服务端 QPS 限制 → 429 / 排队 / 重试退避，
     * 总耗时反而比串行更久。
     *
     * 4 路的取舍：并发收益明显（4x），又不至于触发限流。
     */
    private const val IMAGE_CONCURRENCY = 4

    /** 单块求解（原来 solve 的主体）。 */
    private fun solveSingle(
        client: LlmClient,
        cfg: LlmConfig,
        questions: List<SolveQuestion>,
    ): SolveOutcome {
        val user = buildUserPrompt(questions)
        // 输出上限按题数估：每题答案+理由 ~150 tokens，留 200 余量 —— 防止模型跑飞
        val r = client.chatJson(cfg, SYSTEM_PROMPT, user, maxTokens = questions.size * 150 + 200)
        if (r is LlmResult.Err) {
            // 解析失败要说人话：用户看到的是"解析失败"而不是"找不到 JSON"
            val msg = if (r.kind == LlmErrorKind.Parse) {
                "模型返回的 JSON 解析失败（它可能没按格式输出）"
            } else {
                r.message
            }
            return SolveOutcome(
                drafts = questions.map {
                    AnswerDraft(it.qid, "", "manual", "unknown", error = msg)
                },
                complete = false,
                latencyMs = r.latencyMs,
                error = msg,
            )
        }
        val ok = r as LlmResult.Ok
        val parsed = parseAnswers(ok.content)
        if (parsed == null) {
            return SolveOutcome(
                drafts = questions.map {
                    AnswerDraft(it.qid, "", "manual", "unknown", error = "模型返回的 JSON 解析失败")
                },
                complete = false,
                promptTokens = ok.promptTokens,
                completionTokens = ok.completionTokens,
                latencyMs = ok.latencyMs,
                error = "模型返回的 JSON 解析失败",
            )
        }

        val drafts = validate(questions, parsed, cfg.model, ok)
        return SolveOutcome(
            drafts = drafts,
            complete = drafts.all { it.source == "ai" && it.answer.isNotBlank() },
            promptTokens = ok.promptTokens,
            completionTokens = ok.completionTokens,
            latencyMs = ok.latencyMs,
        )
    }

    /** 把题目打包成 prompt 的 user 部分。 */
    fun buildUserPrompt(questions: List<SolveQuestion>): String {
        val sb = StringBuilder()
        sb.append("共 ").append(questions.size).append(" 道题，请逐题作答：\n")
        questions.forEachIndexed { i, q ->
            sb.append("\n[").append(i + 1).append("] qid=").append(q.qid)
            sb.append("  题型=").append(q.type)
            if (q.blanks > 0) sb.append("（").append(q.blanks).append(" 空）")
            // ⚠️ 题干截断到 500 字（2026-11-12 提速）：超长题干拖慢生成且答案用不到全文
            sb.append("\n题干：").append(q.stem.ifBlank { "（无文字，图片题）" }.take(500))
            if (q.options.isNotEmpty()) {
                sb.append("\n选项：")
                sb.append(q.options.joinToString("；") { "${it.value}=${it.label}" })
            }
            sb.append("\n")
        }
        sb.append("\n请输出 JSON，answers 数组长度必须是 ").append(questions.size).append("，qid 必须与上面一致。")
        sb.append("\n")
        // ⚠️ 填空题的格式必须**说清楚**（实测 2026-11-04）：
        //    模型不知道「（2 空）」意味着要给两个值，就只给一个 → 整题作废。
        sb.append(
            "\n填空题（题干后标了「N 空」）的 answer 规则：" +
                "**按空的先后顺序给出 N 个答案，用半角竖线 | 分隔**。\n" +
                "例如「（2 空）」→ answer 写成 `第一个答案|第二个答案`。\n" +
                "确实只填得出一个空时，也按 `答案|` 这样留一个空位，不要只写一个值。\n",
        )
        sb.append(
            "单选/多选/判断题只给一个答案值；多选多个选项用「、」分隔。\n",
        )
        return sb.toString()
    }

    /** 从模型返回里解析出 answers 数组。 */
    fun parseAnswers(content: String): Map<String, JSONObject>? {
        val arr = try {
            JSONArray(content)
        } catch (_: Exception) {
            // 也接受 {"answers":[...]} 这种包装
            return try {
                val obj = JSONObject(content)
                val inner = obj.optJSONArray("answers") ?: return null
                toMap(inner)
            } catch (_: Exception) {
                null
            }
        }
        return toMap(arr)
    }

    private fun toMap(arr: JSONArray): Map<String, JSONObject> {
        val out = HashMap<String, JSONObject>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val qid = o.optString("qid").trim()
            if (qid.isNotEmpty()) out[qid] = o
        }
        return out
    }

    /**
     * 校验并产出草稿。
     *
     * 规则：
     *  - 模型没给这题 → 人工
     *  - 答案空 → 人工
     *  - 置信度非法 → 降级成 medium
     *  - **答案形态与题型不符 → 人工**（比如单选给了三个选项）
     */
    fun validate(
        questions: List<SolveQuestion>,
        parsed: Map<String, JSONObject>,
        model: String?,
        usage: LlmResult.Ok,
    ): List<AnswerDraft> {
        val out = ArrayList<AnswerDraft>(questions.size)
        for (q in questions) {
            val o = parsed[q.qid]
            if (o == null) {
                out.add(
                    AnswerDraft(q.qid, "", "manual", "unknown", model = model, error = "模型没返回这题"),
                )
                continue
            }
            val answer = o.optString("answer").trim()
            // normalizeConfidence 保证只返回 high/medium/low
            val conf = normalizeConfidence(o.optString("confidence").trim())
            val reason = o.optString("reason").trim().takeIf { it.isNotEmpty() }

            val tokens = if (usage.completionTokens > 0) usage.completionTokens else 0

            if (answer.isEmpty()) {
                out.add(
                    AnswerDraft(q.qid, "", "manual", "unknown", reason, model, tokens, "答案是空的"),
                )
                continue
            }
            val bad = checkShape(q, answer)
            if (bad != null) {
                out.add(
                    AnswerDraft(q.qid, answer, "manual", "unknown", reason, model, tokens, bad),
                )
                continue
            }
            out.add(AnswerDraft(q.qid, answer, "ai", conf, reason, model, tokens))
        }
        return out
    }

    /**
     * 置信度归一化到 `high` / `medium` / `low`。
     *
     * ⚠️ **模型可能返回中文**（实测商汤 `sensenova-6.8-flash` 会返回「很有把握」/「不太确定」）。
     *    之前只认英文 → 全部落到 `medium` → 预览页的"低置信度默认不勾选"变成**全部不勾**，
     *    用户得手动勾每一题。
     */
    fun normalizeConfidence(raw: String): String {
        val s = raw.trim().lowercase()
        if (s.isEmpty()) return "medium"
        if (s in setOf("high", "medium", "low")) return s
        // ⚠️ 顺序很重要：**先判否定式**（"很不确定" 里也含"确定"）
        return when {
            s.contains("不确定") || s.contains("不太") || s.contains("把握不大") -> {
                if (s.contains("很") || s.contains("极") || s.contains("非常")) "low" else "medium"
            }

            s.contains("把握") && !s.contains("不") -> "high"
            s.contains("确信") || s.contains("肯定") || s.contains("确定") -> "high"
            s.contains("高") -> "high"
            s.contains("一般") || s.contains("中等") || s.contains("中") -> "medium"
            s.contains("低") -> "low"
            else -> "medium"
        }
    }

    /** 答案形态检查。返回 null 表示通过，否则返回问题描述。 */
    fun checkShape(q: SolveQuestion, answer: String): String? {
        return when (q.type) {
            "single" -> {
                // 单选只能一个选项
                val n = answer.split("、", ",", "，").count { it.isNotBlank() }
                if (n > 1) "单选题却给了多个答案" else null
            }

            "judge" -> {
                val a = answer.trim()
                if (a != "对" && a != "错" && a.lowercase() != "true" && a.lowercase() != "false") {
                    "判断题答案不是「对」或「错」"
                } else {
                    null
                }
            }

            "blank" -> {
                val n = answer.split("|").count { it.isNotBlank() }
                /**
                 * ⚠️ **空数不够不再判死**（2026-11-04 改）。
                 *    之前「应填 N 个空，模型给了 1 个」→ 整题标人工 → **填空题全空**。
                 *    现在：**有多少填多少**（缺的空留空），比全空好。
                 *    但一个都没填（n == 0）仍然是问题 → 交给上面的空答案分支处理。
                 */
                null
            }

            "multiple" -> {
                val n = answer.split("、", ",", "，").count { it.isNotBlank() }
                if (n < 2) "多选题只给了 $n 个答案" else null
            }

            else -> null
        }
    }
}