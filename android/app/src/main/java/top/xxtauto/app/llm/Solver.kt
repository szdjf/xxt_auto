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
    /**
     * **双模型交叉校验的分歧说明**（2026-12-15 加）。
     *
     * 图片选择题会让第二个厂商的模型再答一遍：两个模型答案**不一致**时，
     * 这里写明「另一模型答 X（模型名）」，置信度同时降为 `low`，
     * 确认页默认**不勾选**这题 —— 让用户自己看一眼，而不是让 AI 硬猜一个。
     *
     * 为 null = 没做交叉校验，或两边答案一致（一致就不必打扰用户）。
     */
    val disputed: String? = null,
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
        /**
         * **视觉兜底链**（2026-11-27 加）：主视觉配置整条链失败后，
         * 依次再试这些配置（如百炼 omni 国内直连 → OVH 匿名）。
         * 修「图片题一直识别不了」：单一端点挂掉不再整份作废。
         */
        visionFallbacks: List<LlmConfig> = emptyList(),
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
            return solveImages(client, visionCfg ?: cfg, imageQs, ::markDone, visionFallbacks)
        }
        if (imageQs.isEmpty()) {
            return solveText(client, cfg, textQs, ::markDone)
        }
        // 混合：两边并发跑，最后按原题序拼草稿。
        // 图片题同样走有界池（IMAGE_CONCURRENCY），不再每题一个裸线程打爆端点触发限流。
        var textOutcome: SolveOutcome? = null
        val t1 = Thread {
            textOutcome = solveText(client, cfg, textQs, ::markDone)
        }
        t1.start()
        val imgDrafts = runImagePool(client, visionCfg ?: cfg, imageQs, visionFallbacks, ::markDone)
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
        fallbacks: List<LlmConfig> = emptyList(),
    ): SolveOutcome {
        val failures = java.util.concurrent.ConcurrentLinkedQueue<SolveFailure>()
        val drafts = runImagePool(
            client, cfg, imageQs, fallbacks, onUnitDone,
        ) { d ->
            if (d.error != null) {
                failures.add(
                    SolveFailure(
                        qid = d.qid,
                        kind = classifyFailure(d.error),
                        message = friendlyFailure(d.error),
                    ),
                )
            }
        }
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
     * 图片题有界并发池（2026-11-28 抽）：全图片路径与混合路径共用。
     *
     * 并发上限 [IMAGE_CONCURRENCY]，避免每题一个裸线程瞬间打爆同一端点触发 429/限流。
     * 等待上限按【轮数 × (单题超时 × 重试 + 余量)】算，超时的题补一条失败明细。
     */
    private fun runImagePool(
        client: LlmClient,
        cfg: LlmConfig,
        imageQs: List<SolveQuestion>,
        fallbacks: List<LlmConfig>,
        onUnitDone: () -> Unit,
        afterDraft: (AnswerDraft) -> Unit = {},
    ): java.util.concurrent.ConcurrentHashMap<String, AnswerDraft> {
        val imgCfg = cfg.copy(timeoutMs = cfg.imageTimeoutMs)
        val drafts = java.util.concurrent.ConcurrentHashMap<String, AnswerDraft>()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(
            IMAGE_CONCURRENCY.coerceAtMost(imageQs.size.coerceAtLeast(1)),
        )
        val futures = imageQs.map { q ->
            pool.submit {
                val d = solveImageOne(client, imgCfg, q, fallbacks)
                drafts[q.qid] = d
                afterDraft(d)
                onUnitDone()
            }
        }
        pool.shutdown()
        val rounds = (imageQs.size + IMAGE_CONCURRENCY - 1) / IMAGE_CONCURRENCY
        /**
         * 每题最坏要跑「主模型 + 交叉校验模型」两次，单题超时预算翻倍，
         * 否则交叉校验还没回来整池就被 awaitTermination 超时截断（2026-12-15）。
         */
        val waitSec = (rounds * (cfg.imageTimeoutMs / 1000 * 4 + 30)).toLong()
        pool.awaitTermination(waitSec, java.util.concurrent.TimeUnit.SECONDS)
        futures.forEach { runCatching { it.get() } }
        return drafts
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
            e.contains("额度") || e.contains("quota", true) || e.contains("AllocationQuota", true) ->
                "rateLimited"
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
    private fun solveImageOne(
        client: LlmClient,
        cfg: LlmConfig,
        q: SolveQuestion,
        fallbacks: List<LlmConfig> = emptyList(),
    ): AnswerDraft {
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
         * **多端点兜底**（2026-11-27 加）：主视觉配置整条链失败 → 依次试 fallbacks。
         * 每个配置内部仍按各自的模型链轮换（OVH / 百炼）。
         * 去重：同 baseUrl+model 的配置只试一次。
         */
        val candidates = ArrayList<LlmConfig>()
        (listOf(cfg) + fallbacks).forEach { c ->
            if (candidates.none { it.normalizedBase == c.normalizedBase && it.model == c.model }) {
                candidates.add(c)
            }
        }
        var r: LlmResult = LlmResult.Err(LlmErrorKind.Network, "未调用")
        var usedModel = cfg.model
        /** 出答案的那份配置 —— 交叉校验要据此挑一个**不同厂商**的配置来复核。 */
        var usedCand: LlmConfig? = null
        val diag = StringBuilder()
        for ((idx, cand) in candidates.withIndex()) {
            val (res, model, d) = attemptVisionChain(client, cand, msgs, q.type)
            usedModel = model
            if (idx > 0) diag.append(" || 兜底#$idx: ")
            diag.append(d)
            r = res
            if (res is LlmResult.Ok) {
                usedCand = cand
                break
            }
        }
        android.util.Log.d("XXT", "[llm] $diag")
        val latency = System.currentTimeMillis() - started
        if (r is LlmResult.Err) {
            return AnswerDraft(
                q.qid, "", "manual", "unknown", model = usedModel,
                error = r.message + "（" + diag.toString().take(160) + "）",
            )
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
        val parsed = parseAnswerEx(ok.content, q.type)
        val answer = parsed.answer
        if (answer.isEmpty()) {
            return AnswerDraft(
                q.qid, "", "manual", "unknown",
                model = usedModel, tokens = ok.completionTokens,
                error = "视觉模型没给出答案（原文：" +
                    ok.content.trim().take(60).replace("\n", " ") + "）",
            )
        }
        val bad = checkShape(q, answer)
        if (bad != null) {
            return AnswerDraft(q.qid, answer, "manual", "unknown", model = usedModel, tokens = ok.completionTokens, error = bad)
        }
        /**
         * **双模型交叉校验**（2026-12-15 加，用户确认要做）。
         *
         * 只在**图片选择题**上做（单选/多选/判断）：这三个题型「错」和「空」都是 0 分，
         * 但「两个模型答案不一致」说明这题本身就有歧义或图看不清 ——
         * 与其硬填一个，不如标出来让用户扫一眼。
         *
         * 填空题/简答不适用：同一道题有无数种合法写法，字符不同不代表答案不同。
         */
        val disputed = crossCheck(client, q, msgs, answer, candidates, usedCand, usedModel)
        /**
         * **「从正文里猜的字母」不当 AI 答案**（2026-12-16 加）。
         *
         * 选择题的答案若不是从 JSON 里取出来的、也不是短回复（如 `A`/`答案是A`），
         * 就说明是长正文里抓的一个字母 —— 实测思考型模型会把思考写进 content，
         * 里面随便一个 `A`/`B` 都能被抓成「答案」，填进去等于随机选。
         * 这种一律按不可靠处理：`disputed` 非空 → 预览页**默认不勾**、显示原因，
         * 用户扫一眼自己填，比拿垃圾选项去交卷好。
         */
        val proseGuess = if (disputed == null && !parsed.fromJson &&
            (q.type == "single" || q.type == "multiple" || q.type == "judge")
        ) {
            "答案是从模型正文里抓的字母（$usedModel 把思考写进了正文），不可靠"
        } else {
            null
        }
        val finalDisputed = disputed ?: proseGuess
        val conf = if (finalDisputed != null) "low" else "medium"
        if (finalDisputed != null) {
            android.util.Log.d("XXT", "[vision] ${q.qid} 答案不可靠：主=$answer；$finalDisputed")
        }
        return AnswerDraft(
            q.qid, answer, "ai", conf,
            model = usedModel, tokens = ok.completionTokens, disputed = finalDisputed,
        )
    }

    /**
     * **把模型返回的原文解析成答案**（2026-12-15 从 `solveImageOne` 抽出）。
     *
     * 抽出来是为了让「交叉校验的第二个模型」复用同一套解析口径 ——
     * 否则两个模型用不同规则解析，比出来的分歧是假的。
     *
     * 三级兜底：JSON `answer` → 裸选项字母（仅选择题）→ 首行文本（截断 120 字）。
     */
    private fun parseAnswer(raw: String, type: String): String =
        parseAnswerEx(raw, type).answer

    /**
     * **解析结果 + 来源**（2026-12-16 加，修「视觉兜底会给出垃圾选项」）。
     *
     * 只多带一个布尔：这个答案是**从 JSON 里正经取出来的**，还是
     * **从模型正文里瞎抓的一个字母**。后者完全不可靠 —— 实测
     * `glm-4.1v-thinking-flash` 会把思考过程写进 content（中文里夹着
     * "V1、A、B"这类字符），旧逻辑从正文里抓第一个 A~H 当答案，
     * 于是「答案」其实是思考过程里的随便一个字母，还被当成 AI 答案默认勾选。
     */
    data class ParsedAnswer(val answer: String, val fromJson: Boolean)

    internal fun parseAnswerEx(raw: String, type: String): ParsedAnswer {
        /** 先剥掉 `<think>…</think>` / `<reasoning>…</reasoning>`；整段都是没闭合的思考 → 没答案。 */
        val cleaned = stripThink(raw)
        if (cleaned.isBlank()) return ParsedAnswer("", false)
        val fromJson = try {
            val obj = JSONObject(JsonExtract.extract(cleaned) ?: cleaned)
            obj.optString("answer").trim()
        } catch (_: Exception) {
            ""
        }
        if (fromJson.isNotEmpty()) return ParsedAnswer(fromJson, true)

        val isChoice = type == "single" || type == "multiple" || type == "judge"
        if (isChoice) {
            Regex("(?:^|[^A-Za-z])([A-H])(?:[^A-Za-z]|$)").find(cleaned)?.let { m ->
                /**
                 * 只有「整段回复短得像一个答案」（≤ 12 字，如 `A`、`答案是 A`、`选B`）
                 * 才当可信；长正文里抓到的字母一律 fromJson=false，交给上层判不可靠。
                 */
                val short = cleaned.length <= 12
                return ParsedAnswer(m.groupValues[1], short)
            }
        }
        val first = cleaned.lineSequence().map { it.trim().trim('"', '\'', '。', '.', ',') }
            .firstOrNull { it.isNotBlank() && !it.startsWith("{") }
            ?.take(120) ?: ""
        return ParsedAnswer(first, false)
    }

    /**
     * 剥掉模型写进 content 的思考块。
     *
     * 三种情况：
     * 1. 正常 `…<think>思考</think>正文` → 取正文；
     * 2. 正文在思考前面 → 取思考之前那段；
     * 3. **只有一段没闭合的 `<think>`**（被 token 上限截断）→ 返回空串，
     *    让上层走「模型没给出答案」而不是拿被截断的思考去猜。
     */
    internal fun stripThink(raw: String): String {
        var s = raw
        s = Regex("(?s)<think>(.*?)</think>", RegexOption.IGNORE_CASE).replace(s, " ")
        s = Regex("(?s)<reasoning>(.*?)</reasoning>", RegexOption.IGNORE_CASE).replace(s, " ")
        if (Regex("<think>|<reasoning>", RegexOption.IGNORE_CASE).containsMatchIn(s)) {
            /** 还有没闭合的思考块：只保留它之前的内容（通常为空）。 */
            val at = Regex("<think>|<reasoning>", RegexOption.IGNORE_CASE).find(s)!!.range.first
            s = s.substring(0, at)
        }
        return s.trim()
    }

    /**
     * **让另一个厂商的模型再答一遍，只返回「分歧说明」**（2026-12-15 加）。
     *
     * 设计取舍：
     * - **只在选择题上做**：填空题/简答的合法写法太多，字符比对必然误报；
     * - **第二个模型失败就当一致**：它 429/超时不该反过来让题目变成「待人工」，
     *   否则网络抖一下整卷都变低置信度；
     * - **多选按字母集合比**：`AB` 与 `BA` 视为同一个答案。
     *
     * @return 不一致时的说明文案；一致 / 不适用 / 第二个模型没答出来 → null
     */
    private fun crossCheck(
        client: LlmClient,
        q: SolveQuestion,
        msgs: List<ChatMessage>,
        primary: String,
        candidates: List<LlmConfig>,
        usedCand: LlmConfig?,
        usedModel: String,
    ): String? {
        if (q.type != "single" && q.type != "multiple" && q.type != "judge") return null
        val used = usedCand ?: return null
        val base = used.normalizedBase
        /**
         * 挑复核模型：**优先换厂商**（不同厂商读同一张图的错误方式不雷同）；
         * 只配了一把 key 时退而求其次 —— 换同厂商的另一个视觉档，
         * 至少能挡住「单个模型偶发胡说」这一种失败。
         */
        val second = candidates.firstOrNull { it.normalizedBase != base }
            ?: run {
                val alt = when {
                    used.providerId == "sensenova" ||
                        used.baseUrl.contains("sensenova.cn", ignoreCase = true) ->
                        SENSENOVA_VISION_CHAIN
                    isZhipuEndpoint(used) -> ZHIPU_VISION_CHAIN
                    else -> emptyList()
                }.firstOrNull { it != usedModel } ?: return null
                used.copy(model = alt)
            }
        val (r2, model2, _) = attemptVisionChain(client, second, msgs, q.type)
        if (r2 !is LlmResult.Ok) return null
        val a2 = parseAnswer(r2.content, q.type)
        if (a2.isBlank()) return null
        if (choiceKey(a2) == choiceKey(primary)) return null
        return "另一模型（$model2）答 $a2"
    }

    /**
     * 选择题答案归一化：只取 A~H 字母、去重排序（`BA` = `AB`）。
     * 非字母答案（如判断题的「对/错」）退化为去空格小写比较。
     */
    private fun choiceKey(a: String): String {
        val letters = a.uppercase().filter { it in 'A'..'H' }.toSortedSet().joinToString("")
        return letters.ifEmpty { a.trim().lowercase() }
    }

    /**
     * **单配置视觉链尝试**（2026-11-27 从 solveImageOne 拆出）。
     *
     * 按端点类型选模型链：
     *  - OVH（含本机 8788 转发）→ OVH 匿名链（IP+模型分桶，429 换桶）
     *  - 百炼（含本机 8787 转发）→ omni 视觉链（账号×模型独立免费额度，
     *    403 Quota / 429 换下一个模型）
     *  - 其它 → 只试配置里那一个模型
     *
     * 返回 (结果, 实际用的模型, 诊断串)。
     */
    private fun attemptVisionChain(
        client: LlmClient,
        cfg: LlmConfig,
        msgs: List<ChatMessage>,
        /**
         * 题型（2026-12-16 加）：选择题时用来判断这次回复是不是**弱答案**
         * （内容全靠 `reasoning_content` 兜上来的散文，答案是从里面抓的字母）。
         * 弱答案不立刻定稿 —— 先记下来继续往下试，试完都没强答案才用它。
         */
        type: String = "",
    ): Triple<LlmResult, String, String> {
        val chain: List<String> = when {
            isOvhEndpoint(cfg.baseUrl) ->
                listOf(cfg.model) + OVH_VISION_CHAIN.filter { it != cfg.model }
            isDashscopeEndpoint(cfg) ->
                listOf(cfg.model) + DASHSCOPE_VISION_CHAIN.filter { it != cfg.model }
            /** 智谱（2026-12-15 加）：4V 免费档在前，4.6V 在后（当前 429，解除后自动顶上）。 */
            isZhipuEndpoint(cfg) ->
                listOf(cfg.model) + ZHIPU_VISION_CHAIN.filter { it != cfg.model }
            /** 商汤（2026-12-15 加）：按实测成功率排序，6.9-flash 成功率最高。 */
            isThinkingProneEndpoint(cfg) && (cfg.providerId == "sensenova" ||
                cfg.baseUrl.contains("sensenova.cn", ignoreCase = true)) ->
                listOf(cfg.model) + SENSENOVA_VISION_CHAIN.filter { it != cfg.model }
            else -> listOf(cfg.model)
        }
        val diag = StringBuilder()
        val keyHint = if (cfg.apiKey.isBlank()) "空" else "有"
        diag.append("视觉链: base=${cfg.baseUrl.take(70)} key=$keyHint 链长=${chain.size}")
        /** 把链上的模型名也打出来 —— 真机排查「到底试了哪个模型」不用再猜。 */
        diag.append(" models=${chain.joinToString("/")}")
        var r: LlmResult = LlmResult.Err(LlmErrorKind.Network, "未调用")
        var usedModel = cfg.model
        /** 弱答案备份（见 [type] 注释）：先记下来，继续试后面的模型。 */
        var weak: Pair<LlmResult.Ok, String>? = null
        val isChoice = type == "single" || type == "multiple" || type == "judge"
        for (model in chain) {
            val stepCfg = if (model == cfg.model) cfg else cfg.copy(model = model)
            usedModel = stepCfg.model
            /**
             * **token 预算按模型类型给**（2026-11-14 立，2026-12-07 修）。
             *
             * ## 2026-12-07 实测发现的漏洞
             *
             * 旧写法只有「OVH + Qwen3」拿到 4000，**其它一律 500**。
             * 但默认厂商是**商汤**（`LlmProviders.default = SenseNova`），
             * 而 `sensenova-6.8-flash` 是**带思考的模型** —— 实测：
             *
             * | max_tokens | finish_reason | content | reasoning |
             * |---|---|---|---|
             * | 500 | `length` | **空** | 1562 字符（全被思考吃掉） |
             * | 2048 | `stop` | 正常 | 142 字符 |
             *
             * 也就是说：默认配置下图片题长表格必然 `content` 为空 →
             * 上层当成「模型没答出来」→ 掉进 OCR 兜底瞎猜 → 这就是
             * 「图片选择题失分」的直接原因之一。
             *
             * 验证码这种短输出 500 够用（实测 content=pSXm, 121 字符思考），
             * 但题图转写/作答远超这个量，不能靠「多数情况够」来定预算。
             *
             * ## 现在
             *
             * 凡是**可能带思考**的端点和模型，都给足；只有确定直出的才给 500。
             * 智谱 GLM-4V 系列上限 1024（传超会 HTTP 400 码 1210），单独按上限给。
             */
            val budget = visionTokenBudget(stepCfg)
            r = client.chat(stepCfg, msgs, jsonMode = true, maxTokens = budget)
            if (r is LlmResult.Ok) {
                /**
                 * **弱答案不立刻收工**（2026-12-16 加，修「兜底给出垃圾选项」）。
                 *
                 * 商汤 6.8-flash 这类模型常常 `content` 为空、正文全在
                 * `reasoning_content` 里，`LlmClient` 会把 reasoning 当 content 返回。
                 * 选择题从这个散文里抓出来的字母基本等于随机 —— 先存着，
                 * 让链上下一个模型（如 6.9-flash / glm-4v-flash）有机会给正经 JSON。
                 */
                if (isChoice && !parseAnswerEx(r.content, type).fromJson) {
                    if (weak == null) weak = r to model
                    diag.append(" | $model 弱答案（非 JSON，继续试）")
                    continue
                }
                diag.append(" | $model OK")
                break
            }
            val err = r as LlmResult.Err
            diag.append(" | $model ${err.kind}(${err.message.take(50)})")
            /**
             * **换模型的判据**（2026-12-15 修：「视觉链偶发 BadRequest」）。
             *
             * 旧写法 `Unauthorized / BadRequest` 都 `break` —— 于是只要第一个模型
             * 报一次 400，整条链直接放弃，上层只能掉 OCR 兜底瞎猜。
             *
             * 但 400 大量是**模型级参数差异**，不是请求本身非法：
             * - 智谱 `max_tokens` 上限 1024（超了报码 1210），换到上限更宽的模型就能过；
             * - 有的模型不认 `json_object` / `enable_thinking`，换掉即可。
             *
             * 所以只有「鉴权/额度真错」才值得立刻停（同一个 key 换模型也救不回来）；
             * BadRequest 继续试链上下一个模型。
             */
            if (err.kind == LlmErrorKind.Unauthorized) break
        }
        /** 整条链都没强答案 → 用早先那个弱答案（上层会标「不可靠、默认不勾」）。 */
        if (r !is LlmResult.Ok) {
            weak?.let {
                r = it.first
                usedModel = it.second
            }
        }
        return Triple(r, usedModel, diag.toString())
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
    /**
     * **判断是不是走 OVH（含本机转发）**（2026-11-14 加）。
     *
     * ## 为什么不能只看域名
     *
     * 实际配置是 `http://127.0.0.1:8788/v1` —— 手机上跑的本机转发服务，
     * 它再转到 `oai.endpoints.kepler.ai.cloud.ovh.net`。
     * **URL 里没有 "ovh.net"**，老判断永远 false → 链式轮换从不触发。
     *
     * 现在识别两种：
     * 1. 域名含 `ovh.net`（直连 OVH）
     * 2. 主机是本机 + 端口 8788（本机转发到 OVH）
     */
    private fun isOvhEndpoint(baseUrl: String): Boolean {
        val b = baseUrl.trim()
        if (b.contains("ovh.net", ignoreCase = true)) return true
        return Regex("^(?:https?://)?(?:127\\.0\\.0\\.1|localhost|0\\.0\\.0\\.0)(?::(\\d+))?").find(b)
            ?.groupValues?.getOrNull(1) == "8788"
    }

    /**
     * **OVH 视觉链**（2026-11-14 实测校正）。
     *
     * ## 实测结果（同一张验证码图，OVH 匿名端点）
     *
     * | 模型 | max_tokens | 耗时 | 结果 |
     * |---|---|---|---|
     * | `Qwen2.5-VL-72B-Instruct` | 500 | 1.2s | ✅ `answer='A'`（非推理模型，直接输出） |
     * | `Qwen3.6-27B` | 4000 | 11.0s | ✅ `answer='A'`（推理型，要给足 token） |
     * | `Qwen3.5-9B` | 4000 | 104.3s | ❌ 推理烧光 token，`content` 空 |
     * | `Qwen3.5-397B-A17B` | 4000 | 58.7s | ❌ 同上 |
     *
     * ## 为什么移除两个
     *
     * Qwen3.5 系列是**推理模型**，OVH **不支持关思考**
     * （`enable_thinking=false` / `thinking.type=disabled` 都返回 400
     * 「extra arguments not currently supported」）。
     * 只能靠加大 `max_tokens` 让它推理完 —— 但 `Qwen3.5-9B` 要 104 秒还没完，
     * **慢到不可用**，而且空 `content` 会拖垮整份作业。
     *
     * ⇒ 链里只留两个真正能出答案的。
     */
    private val OVH_VISION_CHAIN = listOf(
        "Qwen2.5-VL-72B-Instruct",
        "Qwen3.6-27B",
    )

    /**
     * **百炼国内直连视觉链**（2026-11-27 加，修「图片题一直识别不了」）。
     *
     * ## 为什么加这条链
     *
     * OVH 匿名端点在海外 —— 手机走国内网络直连经常超时/连不上，
     * 图片题于是整份掉进 OCR 兜底甚至全空。dsh 插件在 PC 上一直在线
     * 是因为 PC 有代理，手机没有。
     *
     * ## 实测（2026-11-27，真 key + 真实截图转写全对）
     *
     * | 模型 | 视觉 | json_object | enable_thinking=false | 免费额度 |
     * |---|---|---|---|---|
     * | qwen3.8-omni-flash | ✅ | ✅ | ✅ | 有 |
     * | qwen3.5-omni-flash | ✅ | ✅ | ✅ | 有 |
     * | qwen3-omni-flash | ✅ | ✅ | ✅ | 有 |
     * | qwen3-vl-plus / qwen-vl-ocr / gui-plus | ✅ | — | — | 本账号已耗尽 |
     *
     * 百炼额度按「账号×模型」独立计 —— 一个 403 Quota 就换下一个。
     * 国内直连不需要任何代理，手机有网就能用。
     */
    val DASHSCOPE_VISION_CHAIN = listOf(
        "qwen3.8-omni-flash",
        "qwen3.5-omni-flash",
        "qwen3-omni-flash",
    )

    /**
     * **商汤视觉链**（2026-12-15 加，按实测成功率排序）。
     *
     * ## 实测（同一批 4 张真实题图：1 张验证码 + 3 张表格/长文本题图）
     *
     * | 模型 | 成功 | 平均分 | 平均耗时 | 备注 |
     * |---|---|---|---|---|
     * | **sensenova-6.9-flash** | **3/4** | 0.69 | 8.5s | 新档，成功率最高 |
     * | sensenova-6.8-flash（旧默认） | 2/4 | 0.79 | 10.3s | 分高但**一半答案塞进 reasoning**，取不到 |
     * | sensenova-6.8-flash-lite | 3/4 | 0.73 | 16.3s | 小图转写最好（0.88），慢 |
     *
     * 旧默认选 6.8-flash 是「看平均分」选出来的，但**成功率比平均分更该作为选链依据**：
     * 取不到内容就是整题掉 OCR 瞎猜，分数再高也没用。
     *
     * ⚠️ 这条链里三档都可能把正文写进 `reasoning`（见 [visionTokenBudget] 的 2048 预算），
     * 换模型只是提高「至少一个能吐 content」的概率，不是根治。
     */
    val SENSENOVA_VISION_CHAIN = listOf(
        "sensenova-6.9-flash",
        "sensenova-6.8-flash",
        "sensenova-6.8-flash-lite",
    )

    /**
     * **智谱视觉链**（2026-12-15 加，用户要求「换个免费的视觉模型」）。
     *
     * ## 为什么是智谱
     *
     * 官方定价页把 `GLM-4.6V-Flash` 列为「输入免费、输出免费、缓存免费」，
     * 端点在 `open.bigmodel.cn` —— **国内直连，手机不需要梯子**。
     *
     * ## 实测（2026-12-15，同一批 4 张题图，真 key）
     *
     * | 模型 | 结果 | 说明 |
     * |---|---|---|
     * | glm-4.6v-flash | **4/4 全 429** `code 1305 该模型当前访问量过大` | 免费档被挤爆，**当前不可用** |
     * | glm-4v-flash | 4/4 成功，0.61，5.3s | 稳定，但小模型读密表一般 |
     * | glm-4.7-flash | 4/4 HTTP 400 `content.type 取值 ['text']` | **纯文本模型，不能读图** |
     * | glm-5.3-flash | 429 `余额不足` | 付费档，不要用 |
     *
     * ⇒ 所以链序是 **4V 在前、4.6V 在后**：现在 4.6V 只会白等一次 429，
     * 等它不拥堵了会自动顶上来（429 属于 RateLimited，会继续换下一个模型）。
     *
     * ⚠️ token 预算受 [ZHIPU_VISION_MAX_TOKENS]（1024）限制，别为「多写点」调到 2048 ——
     * 4V 档会直接 HTTP 400 码 1210。
     */
    val ZHIPU_VISION_CHAIN = listOf(
        "glm-4v-flash",
        "glm-4.6v-flash",
        /**
         * 末位兜底：`glm-4.1v-thinking-flash`（免费，2026-12-16 实测可用、9.7s）。
         * ⚠️ 它**会把思考过程混在 content 里**（jsonMode 下也一样），
         *    所以答案只认严格 JSON；正文里抓出来的字母一律按「不可靠」处理
         *    （见 `solveImageOne` 的 `proseGuess` 分支），不会被默认勾选。
         */
        "glm-4.1v-thinking-flash",
    )

    /** 百炼端点判断（含 USB 桥本机 8787 转发）。 */
    fun isDashscopeEndpoint(cfg: LlmConfig): Boolean {
        if (cfg.providerId == "dashscope") return true
        val b = cfg.baseUrl.trim()
        if (b.contains("dashscope.aliyuncs.com", ignoreCase = true)) return true
        return Regex("^(?:https?://)?(?:127\\.0\\.0\\.1|localhost|0\\.0\\.0\\.0)(?::(\\d+))?").find(b)
            ?.groupValues?.getOrNull(1) == "8787"
    }

    /**
     * **百炼文本题额度兜底链**（2026-11-27 加）。
     * 主模型 403 Quota（如 qwen3.8-flash 额度耗尽）→ 换还有额度的模型重答，
     * 不再整块标人工。deepseek-v4.1-flash 实测仍有额度且准确率 89%。
     */
    private val DASHSCOPE_TEXT_FALLBACKS = listOf(
        "deepseek-v4.1-flash",
        "qwen3.8-omni-flash",
    )

    /**
     * **推理型模型需要的 token 预算**（2026-11-14 实测）。
     *
     * `Qwen3.6-27B` 用 500 tokens 时 `finish_reason=length`（推理没结束就被截断，
     * `content` 空）；给到 4000 就能正常输出 `{"answer":"A",...}`，耗时 11 秒。
     */
    private const val OVH_REASONING_MAX_TOKENS = 4000

    /**
     * **智谱 GLM-4V 的 token 上限**（2026-12-07 实测）。
     *
     * 厂商硬限制 `[1, 1024]`，传 2048 会直接：
     * ```
     * HTTP 400 {"error":{"code":"1210","message":"max_tokens参数非法：限制数值范围[1,1024]"}}
     * ```
     * 整条视觉链因此全灭。所以这里给到上限值，不多给。
     */
    private const val ZHIPU_VISION_MAX_TOKENS = 1024

    /** 智谱 thinking 视觉档的预算（2026-12-16 实测 3000 可 finish=stop 并吐 JSON）。 */
    private const val ZHIPU_THINKING_VISION_MAX_TOKENS = 3000

    /**
     * **思考型视觉模型的 token 预算**（2026-12-07 加）。
     *
     * ## 为什么必须给足
     *
     * 实测 `sensenova-6.8-flash` 转写 831×597 的表格题图：
     *
     * | max_tokens | finish_reason | content | reasoning |
     * |---|---|---|---|
     * | 500 | `length` | **空** | 1562 字符 |
     * | 2048 | `stop` | 正常转写 | 142 字符 |
     *
     * 思考链先把预算吃光，正文一个字都没吐出来，`finish_reason=length`。
     * 上层看到 `content` 空就当成「模型答不出」，于是掉进 OCR 兜底瞎猜 ——
     * 这正是「图片题莫名失分」的直接原因。
     *
     * 2048 是权衡值：够 800 字量级的题图转写 + 思考，又不至于拖太久。
     */
    private const val THINKING_VISION_MAX_TOKENS = 2048

    /**
     * **图片题的 token 预算决策**（2026-12-07 从 `attemptVisionChain` 抽出，纯函数）。
     *
     * 抽出来的原因：预算给错是**静默失败** —— 不报错，只是 `finish_reason=length`
     * 且 `content` 为空，上层当成「模型答不出」，悄悄掉进 OCR 兜底瞎猜。
     * 这种 bug 靠人工在真机上根本看不出来，必须能被单测钉住。
     *
     * 各厂商的约束（全部实测，见 [THINKING_VISION_MAX_TOKENS] 注释）：
     *
     * | 端点/模型 | 预算 | 依据 |
     * |---|---|---|
     * | OVH + Qwen3.x | 4000 | 推理型，500 会截断 |
     * | 百炼 omni | 1500 | 转写+作答较长 |
     * | 智谱 GLM-4V | 1024 | **厂商硬上限，超了 HTTP 400 码 1210** |
     * | 商汤 / 豆包 | 2048 | 带思考链，500 会全被思考吃光 |
     * | 其它 | 500 | 直出型够用 |
     */
    fun visionTokenBudget(cfg: LlmConfig): Int = when {
        isOvhEndpoint(cfg.baseUrl) && cfg.model.contains("Qwen3", ignoreCase = true) ->
            OVH_REASONING_MAX_TOKENS
        isDashscopeEndpoint(cfg) -> 1500
        /**
         * 智谱 glm-4.1v-thinking-flash（2026-12-16 实测）：思考**写在 content 里**，
         * 1024 只够思考（截断），给 3000 实测 finish=stop 且能吐出 JSON。
         * 所以先匹配它，再落到 GLM-4V 的 1024 硬上限。
         */
        isZhipuEndpoint(cfg) && cfg.model.contains("thinking", ignoreCase = true) ->
            ZHIPU_THINKING_VISION_MAX_TOKENS
        /** 智谱 GLM-4V：厂商硬上限 1024，超了直接 400。 */
        isZhipuEndpoint(cfg) -> ZHIPU_VISION_MAX_TOKENS
        /** 商汤/豆包等思考型：给足，避免被思考吃光 content。 */
        isThinkingProneEndpoint(cfg) -> THINKING_VISION_MAX_TOKENS
        else -> 500
    }

    /** 智谱端点判断（含 open.bigmodel.cn 与 providerId）。 */
    fun isZhipuEndpoint(cfg: LlmConfig): Boolean {
        if (cfg.providerId == "zhipu") return true
        return cfg.baseUrl.contains("bigmodel.cn", ignoreCase = true)
    }

    /**
     * 是否属于「可能带思考链」的端点 —— 这类必须给足 token。
     *
     * 目前确认会带思考的：商汤（sensenova-6.8-flash / -lite）、豆包方舟。
     * 百炼/OVH 已有各自的分支，不重复进来。
     */
    fun isThinkingProneEndpoint(cfg: LlmConfig): Boolean {
        val b = cfg.baseUrl
        if (b.contains("sensenova.cn", ignoreCase = true)) return true
        if (b.contains("ark.cn-beijing.volces.com", ignoreCase = true)) return true
        return cfg.providerId == "sensenova" || cfg.providerId == "ark"
    }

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
        val budget = questions.size * 150 + 200
        var usedCfg = cfg
        var r = client.chatJson(cfg, SYSTEM_PROMPT, user, maxTokens = budget)
        /**
         * **额度耗尽自动换模型**（2026-11-27 加）：百炼按模型独立计免费额度，
         * 主模型 403 Quota 时换还有额度的模型重答本块，不让整块题标人工。
         */
        if (r is LlmResult.Err && r.kind == LlmErrorKind.Quota && isDashscopeEndpoint(cfg)) {
            for (m in DASHSCOPE_TEXT_FALLBACKS.filter { it != cfg.model }) {
                usedCfg = cfg.copy(model = m)
                android.util.Log.d("XXT", "[llm] 文本块额度耗尽 → 换 $m 重试")
                r = client.chatJson(usedCfg, SYSTEM_PROMPT, user, maxTokens = budget)
                if (r is LlmResult.Ok || (r as LlmResult.Err).kind != LlmErrorKind.Quota) break
            }
        }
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

        val drafts = validate(questions, parsed, usedCfg.model, ok)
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
    internal fun checkShape(q: SolveQuestion, answer: String): String? {
        /**
         * **选项字母必须真的存在**（2026-12-16 加）。
         *
         * 之前只查「单选是否给了多个」「多选是否给了 ≥2 个」，从不查
         * 「这个字母是不是本题的选项」—— 模型给个 `E`、而本题只有 A~D 时，
         * 上层照样当 AI 答案默认勾选，填进去等于空填（甚至点不中选项）。
         * 选项集合能从采集到的题目里拿到（`value` 就是 A/B/C…），
         * 拿不到（题库没采到选项）就跳过这项校验，不误杀。
         */
        val avail = q.options
            .map { it.value.trim().uppercase() }
            .filter { it.matches(Regex("[A-H]")) }
            .toSet()
        fun letterProblem(a: String): String? {
            if (avail.isEmpty()) return null
            val letters = a.uppercase().filter { it in 'A'..'H' }.map { it.toString() }.toSet()
            if (letters.isEmpty()) return null
            val bad = letters - avail
            if (bad.isEmpty()) return null
            return "答案字母（${bad.joinToString("")}）不在本题选项里（只有 ${avail.sorted().joinToString("")}）"
        }
        return when (q.type) {
            "single" -> {
                // 单选只能一个选项
                val n = answer.split("、", ",", "，").count { it.isNotBlank() }
                when {
                    n > 1 -> "单选题却给了多个答案"
                    else -> letterProblem(answer)
                }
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
                when {
                    n < 2 -> "多选题只给了 $n 个答案"
                    else -> letterProblem(answer)
                }
            }

            else -> null
        }
    }
}