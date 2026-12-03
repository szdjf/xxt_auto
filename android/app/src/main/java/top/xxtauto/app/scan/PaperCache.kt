package top.xxtauto.app.scan

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import top.xxtauto.app.app.OptionInfo
import top.xxtauto.app.app.QuestionInfo

/**
 * **整卷题目缓存**（2026-11-13 加）。
 *
 * ## 用户需求
 *
 * > 「作业的题目一般是不变的，可以存起来，下次就不用爬取了」
 *
 * ## 为什么值得做
 *
 * 采一份卷子要逐题发请求（`index=0..N`），15 题 ≈ 15 次请求 + 每张题干图下载。
 * 实测一份 15 题作业采集要 20~60 秒。而**同一份作业的题目内容基本不变**，
 * 重复爬取纯属浪费时间和风控额度。
 *
 * ## 设计
 *
 * - 一个作业一行 JSON（跟 `ScanStore` 同一套思路：单行便于 grep、坏一行不毁全表）
 * - 按 `workKey`（taskrefId）索引
 * - 默认 **24 小时**内视为有效
 * - 命中后用缓存**直接填充 `paperQuestions` + `triage`**，跳过网络采集
 * - 用户可随时「强制重新采集」（作业被重置/换题时用）
 *
 * ## 注意
 *
 * 缓存里也存了 `answered`（已答/未答）快照 —— 这个**会过期**
 * （用户自己做了题，缓存还显示没做）。所以：
 * - 有效期设 24 小时，别用太久
 * - UI 上要明确「这是缓存数据，可强制刷新」
 */
class PaperCache(context: Context) {

    private val sp = context.getSharedPreferences("xxt_auto", Context.MODE_PRIVATE)

    companion object {
        const val KEY = "paper_cache"

        /** 超过这个小时数视为过期，必须重新采集。 */
        const val FRESH_HOURS = 24

        /** 最多缓存多少份作业，超了丢最旧的。 */
        const val MAX_WORKS = 60
    }

    /** 一份缓存。 */
    data class Entry(
        val workKey: String,
        val title: String,
        val at: Long,
        val questions: List<QuestionInfo>,
        /** 采样时页面的总题数（用于校验是否同一份卷子）。 */
        val total: Int,
    ) {
        val ageHours: Long get() = (System.currentTimeMillis() - at) / 3_600_000L
        val fresh: Boolean get() = ageHours < FRESH_HOURS
    }

    /** 读全部缓存（坏行跳过）。 */
    private fun loadAll(): List<Entry> {
        val raw = sp.getString(KEY, "") ?: ""
        if (raw.isBlank()) return emptyList()
        return raw.split("\n")
            .filter { it.isNotBlank() && it.startsWith("{") }
            .mapNotNull { line ->
                try {
                    val o = JSONObject(line)
                    val arr = o.optJSONArray("qs") ?: return@mapNotNull null
                    val qs = ArrayList<QuestionInfo>(arr.length())
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { qs.add(decodeQuestion(it)) }
                    }
                    Entry(
                        workKey = o.optString("k"),
                        title = o.optString("t", ""),
                        at = o.optLong("at", 0L),
                        questions = qs,
                        total = o.optInt("n", qs.size),
                    )
                } catch (_: Exception) {
                    null
                }
            }
            .filter { it.workKey.isNotBlank() && it.questions.isNotEmpty() }
    }

    /** 写回全部（保留 [MAX_WORKS] 条，丢最旧）。 */
    private fun saveAll(list: List<Entry>) {
        val kept = list.sortedByDescending { it.at }.take(MAX_WORKS)
        val sb = StringBuilder()
        kept.forEach { e ->
            sb.append(encodeEntry(e)).append('\n')
        }
        sp.edit().putString(KEY, sb.toString()).apply()
    }

    /**
     * 取某份作业的缓存。
     *
     * @param expectedTotal 已知题数（来自详情页「共包含N道题目」）。传 0 表示不限。
     * @return 命中且新鲜返回题目列表，否则 null
     */
    fun load(workKey: String, expectedTotal: Int = 0): Entry? {
        if (workKey.isBlank()) return null
        val e = loadAll().firstOrNull { it.workKey == workKey } ?: return null
        if (!e.fresh) return null
        /**
         * 题数校验：详情页说 15 题、缓存也是 15 题才算同一份卷子。
         * 不一致说明作业被重置/换题了 → 缓存作废。
         */
        if (expectedTotal > 0 && e.total > 0 && e.total != expectedTotal) return null
        return e
    }

    /** 保存一份采集结果（覆盖旧的）。 */
    fun save(workKey: String, title: String, questions: List<QuestionInfo>) {
        if (workKey.isBlank() || questions.isEmpty()) return
        val rest = loadAll().filterNot { it.workKey == workKey }
        saveAll(
            rest + Entry(
                workKey = workKey,
                title = title,
                at = System.currentTimeMillis(),
                questions = questions,
                total = questions.size,
            ),
        )
    }

    /** 作废某份（强制重新采集时调）。 */
    fun invalidate(workKey: String) {
        if (workKey.isBlank()) return
        saveAll(loadAll().filterNot { it.workKey == workKey })
    }

    /** 全部清空。 */
    /**
     * 列出缓存里的所有作业（诊断用）。
     *
     * ⚠️ 缓存在 **SharedPreferences** 里（不是文件目录）——
     * 一行一条 JSON，所以要按 `\n` 拆。
     */
    fun listAll(): List<Entry> = loadAll()

    fun clear() {
        sp.edit().putString(KEY, "").apply()
    }

    /** 缓存的份数（UI 显示用）。 */
    fun count(): Int = loadAll().count { it.fresh }

    // ── 序列化 ──────────────────────────────────────────────

    private fun encodeEntry(e: Entry): String {
        val o = JSONObject()
        o.put("k", e.workKey)
        o.put("t", e.title)
        o.put("at", e.at)
        o.put("n", e.total)
        val arr = JSONArray()
        e.questions.forEach { arr.put(encodeQuestion(it)) }
        o.put("qs", arr)
        return o.toString()
    }

    private fun encodeQuestion(q: QuestionInfo): JSONObject {
        val o = JSONObject()
        o.put("id", q.qid)
        o.put("ty", q.type)
        o.put("tx", q.typeText)
        o.put("st", q.stem)
        o.put("bl", q.blanks)
        o.put("au", q.auto)
        o.put("rs", q.reason ?: "")
        o.put("sc", q.score ?: -1.0)
        o.put("an", q.answered)
        val opts = JSONArray()
        q.options.forEach { op ->
            opts.put(JSONObject().put("v", op.value).put("l", op.label))
        }
        o.put("op", opts)
        o.put("af", JSONArray(q.answerFields))
        o.put("im", JSONArray(q.stemImages))
        return o
    }

    private fun decodeQuestion(o: JSONObject): QuestionInfo {
        val opts = ArrayList<OptionInfo>()
        o.optJSONArray("op")?.let { a ->
            for (i in 0 until a.length()) {
                a.optJSONObject(i)?.let { op ->
                    opts.add(OptionInfo(op.optString("v"), op.optString("l")))
                }
            }
        }
        fun strList(key: String): List<String> {
            val a = o.optJSONArray(key) ?: return emptyList()
            val out = ArrayList<String>(a.length())
            for (i in 0 until a.length()) {
                val v = a.optString(i)
                if (v.isNotBlank()) out.add(v)
            }
            return out
        }
        val score = o.optDouble("sc", -1.0)
        return QuestionInfo(
            qid = o.optString("id"),
            type = o.optString("ty", "unknown"),
            typeText = o.optString("tx", ""),
            stem = o.optString("st", ""),
            options = opts,
            blanks = o.optInt("bl", 0),
            auto = o.optBoolean("au", false),
            reason = o.optString("rs").takeIf { it.isNotBlank() },
            score = if (score >= 0) score else null,
            answered = o.optBoolean("an", false),
            answerFields = strList("af"),
            stemImages = strList("im"),
        )
    }
}
