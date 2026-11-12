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
        val imageQs = questions.filter { it.stemImageBase64 != null && it.stem.isBlank() }
        val textQs = questions.filter { it.stemImageBase64 == null || it.stem.isNotBlank() }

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
     * **全部是图片题**：每题一个线程并发调视觉模型，按原题序拼结果。
     */
    private fun solveImages(
        client: LlmClient,
        cfg: LlmConfig,
        imageQs: List<SolveQuestion>,
        onUnitDone: () -> Unit = {},
    ): SolveOutcome {
        val drafts = java.util.concurrent.ConcurrentHashMap<String, AnswerDraft>()
        val errors = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val threads = imageQs.map { q ->
            Thread {
                val d = solveImageOne(client, cfg, q)
                drafts[q.qid] = d
                if (d.error != null) errors.add("${q.qid}: ${d.error}")
                onUnitDone()
            }.also { it.start() }
        }
        threads.forEach { it.join() }
        val ordered = imageQs.map { q -> drafts[q.qid] ?: AnswerDraft(q.qid, "", "manual", "unknown", error = "线程异常") }
        return SolveOutcome(
            drafts = ordered,
            complete = ordered.all { it.source == "ai" && it.answer.isNotBlank() },
            latencyMs = 0,
            error = errors.firstOrNull(),
        )
    }

    /** 单题视觉作答：把题干图（base64）+ 选项发给视觉模型，只拿这一题的答案。 */
    private fun solveImageOne(client: LlmClient, cfg: LlmConfig, q: SolveQuestion): AnswerDraft {
        val started = System.currentTimeMillis()
        val opts = if (q.options.isEmpty()) "" else "选项：" + q.options.joinToString("；") { "${it.value}=${it.label}" }
        val user = buildString {
            append("题型=").append(q.type).append('\n')
            if (q.stem.isNotBlank()) append("题干文字：").append(q.stem).append('\n')
            else append("题干在图片里。\n")
            if (opts.isNotEmpty()) append(opts).append('\n')
            append("请看图作答，只输出 JSON：{\"qid\":\"").append(q.qid)
                .append("\",\"answer\":\"…\",\"confidence\":\"high|medium|low\"}")
        }
        val msgs = listOf(
            ChatMessage.system(SYSTEM_PROMPT),
            ChatMessage("user", user, q.stemImageBase64, q.stemImageMime),
        )
        val r = client.chat(cfg, msgs, jsonMode = true, maxTokens = 300)
        val latency = System.currentTimeMillis() - started
        if (r is LlmResult.Err) {
            return AnswerDraft(q.qid, "", "manual", "unknown", model = cfg.model, error = r.message)
        }
        val ok = r as LlmResult.Ok
        val answer = try {
            val obj = JSONObject(ok.content.let { JsonExtract.extract(it) ?: it })
            obj.optString("answer").trim()
        } catch (_: Exception) {
            ""
        }
        if (answer.isEmpty()) {
            return AnswerDraft(q.qid, "", "manual", "unknown", model = cfg.model, tokens = ok.completionTokens, error = "视觉模型没给出答案")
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