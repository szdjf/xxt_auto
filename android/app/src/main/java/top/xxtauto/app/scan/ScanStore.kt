package top.xxtauto.app.scan

import android.content.Context
import org.json.JSONObject

/**
 * 扫描结果的持久化（2026-11-05 新增）。
 *
 * ## 为什么要落盘
 *
 * 用户要「一进 App 就扫描」，而一次扫描 10 份作业就要 2~3 分钟。
 * 这期间用户很可能切走、或者被 MIUI 杀进程。
 * 如果不落盘，下次启动要从头扫 —— 前面白扫了，用户会疯。
 *
 * ## 存储设计
 *
 * - 一个作业一行 JSON，换行拼接（跟审计/空题记录同一套思路：
 *   单行便于 grep、坏一条不毁全表）
 * - 每扫完一份**立即写入**（不是扫完才批量写）
 * - 最多保留 [MAX_RESULTS] 条，超了丢最旧的
 *
 * ## 断点怎么算
 *
 * 不做显式的"断点指针"，而是**用结果本身当断点**：
 * 扫描时先读出现有结果 → 已经扫过的 workKey 直接跳过 → 从第一个没扫过的开始。
 * 这样天然支持续扫，不用额外维护游标。
 */
class ScanStore(context: Context) {
    private val sp = context.getSharedPreferences("xxt_auto", Context.MODE_PRIVATE)

    companion object {
        const val KEY = "scan_results"
        const val MAX_RESULTS = 200
        /** 扫描结果超过这个小时数就视为过期（作业可能已变），重新扫。 */
        const val STALE_HOURS = 12
    }

    /** 读出全部扫描结果（最新的在前）。坏行跳过。 */
    fun load(): List<ScanResult> {
        val raw = sp.getString(KEY, "") ?: ""
        return raw.split("\n")
            .filter { it.isNotBlank() && it.startsWith("{") }
            .mapNotNull { line ->
                try {
                    val o = JSONObject(line)
                    val byType = mutableMapOf<String, Int>()
                    o.optJSONObject("byType")?.let { m ->
                        m.keys().forEach { k -> byType[k] = m.optInt(k, 0) }
                    }
                    ScanResult(
                        workKey = o.optString("k"),
                        title = o.optString("t", "(未知作业)"),
                        course = o.optString("c", ""),
                        status = o.optString("s", ""),
                        total = o.optInt("n", 0),
                        answered = o.optInt("a", 0),
                        autoable = o.optInt("au", 0),
                        byType = byType,
                        at = o.optLong("at", 0L),
                        error = o.optString("e").takeIf { it.isNotBlank() },
                    )
                } catch (_: Exception) {
                    null
                }
            }
            .filter { it.workKey.isNotBlank() }
    }

    /** 写入一份结果（同 key 覆盖），并裁到 MAX_RESULTS。 */
    fun put(r: ScanResult) {
        val line = JSONObject()
            .put("k", r.workKey)
            .put("t", r.title)
            .put("c", r.course)
            .put("s", r.status)
            .put("n", r.total)
            .put("a", r.answered)
            .put("au", r.autoable)
            .put("at", r.at)
            .put("e", r.error ?: "")
            .put(
                "byType",
                JSONObject().also { jo ->
                    r.byType.forEach { (k, v) -> jo.put(k, v) }
                },
            )
            .toString()

        val rest = load().filterNot { it.workKey == r.workKey }
        val merged = (rest + r).sortedByDescending { it.at }.take(MAX_RESULTS)
        // 重新序列化（因为 load 出来的是对象，要统一成行）
        val text = merged.joinToString("\n") { serialize(it) }
        sp.edit().putString(KEY, text).apply()
    }

    private fun serialize(r: ScanResult): String = JSONObject()
        .put("k", r.workKey)
        .put("t", r.title)
        .put("c", r.course)
        .put("s", r.status)
        .put("n", r.total)
        .put("a", r.answered)
        .put("au", r.autoable)
        .put("at", r.at)
        .put("e", r.error ?: "")
        .put(
            "byType",
            JSONObject().also { jo ->
                r.byType.forEach { (k, v) -> jo.put(k, v) }
            },
        )
        .toString()

    /**
     * 取"还不该跳过"的结果集合。
     *
     * 断点续扫用：返回那些扫描时间还在 [STALE_HOURS] 内的结果 ——
     * 它们对应的作业不用重扫。超时的会被忽略（作业状态可能变了）。
     */
    fun freshResults(): Map<String, ScanResult> {
        val cutoff = System.currentTimeMillis() - STALE_HOURS * 3600_000L
        return load()
            .filter { it.at >= cutoff }
            .associateBy { it.workKey }
    }

    /** 清空扫描结果。 */
    fun clear() {
        sp.edit().remove(KEY).apply()
    }
}
