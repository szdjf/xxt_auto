package top.xxtauto.app.scan

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 一份作业的扫描结果（2026-11-05 新增）。
 *
 * 用户原话：「或者直接抓取检测有空题的作业列出来」。
 * 这个数据类就是"扫出来的那一行"。
 */
data class ScanResult(
    /** 作业唯一键（taskrefId，拿不到时用 index 字符串）。 */
    val workKey: String,
    val title: String,
    val course: String,
    val status: String,
    /** 总题数。 */
    val total: Int,
    /** 服务端认为"已作答"的题数。 */
    val answered: Int,
    /** AI 能自动做的题数。 */
    val autoable: Int,
    /** 题型分布。 */
    val byType: Map<String, Int>,
    /** 扫描时间（毫秒）。 */
    val at: Long,
    /** 扫描失败原因（成功为 null）。 */
    val error: String? = null,
    /** 作业 ref（点结果能直接去补题）。 */
    val ref: top.xxtauto.app.app.WorkRef? = null,
) {
    /**
     * **空题数** —— 用户最关心的数字。
     *
     * "空题" = 服务端还没记录答案的题。`total - answered`。
     * 注意这跟"AI 没给出答案"是两回事：这里只看服务端状态。
     */
    val blankCount: Int get() = (total - answered).coerceAtLeast(0)

    /**
     * ⚠️ **"有空的题"要区分两种完全不同的情况**（2026-11-13 修）。
     *
     * ## 用户原话
     *
     * > 「我意思我要未交干啥，这里面是动都没动的肯定有空题呀，
     * >   空题的意思是做了但是没做完，懂我意思吗？」
     *
     * ## 之前错在哪
     *
     * 旧逻辑 `hasBlank = blankCount > 0` —— 只要 `total > answered` 就算。
     * 于是**一题没动过**的作业（`answered = 0`）也全被列进"有空题"，
     * 9 份未交作业全部命中，这个列表毫无信息量。
     *
     * ## 现在
     *
     * 「做了但没做完」= **答过一部分，还剩一部分**（`0 < answered < total`）。
     *
     * - `answered == 0` → **完全没动**：整份都是空的，不是一个"缺口"，
     *   该走「未交」入口去整份做，不该混进"补空题"列表。
     * - `answered == total` → 已答完，没有空题。
     * - `0 < answered < total` → **真·有空题**，这才是要补的。
     */
    val hasBlank: Boolean get() = total > 0 && answered > 0 && answered < total

    /**
     * 是否完全没动过（`answered == 0` 且有题）。
     *
     * UI 用它把这类作业从"补空题"列表里排除，或单独标注「整份未做」。
     */
    val untouched: Boolean get() = total > 0 && answered == 0
}

/**
 * 扫描器状态（2026-11-05 新增）。
 *
 * 用户需求：「一进 App 就扫描学习通，看哪些作业有空题」。
 *
 * ## 设计约束（重要）
 *
 * 1. **不能并发**：学习通同一账号并发打开多个作业会触发风控，甚至踢下线。
 *    所以整个扫描是**严格串行**的，一份做完才做下一份。
 * 2. **一份约 8~15 秒**（页面加载 + 逐题 fetch），这个时间不可压缩。
 * 3. **必须可中断**：用户随时可能切走 / App 被杀。
 *    所以每扫完一份就落盘（见 [ScanStore]），下次从断点继续。
 */
class ScannerState {

    /** 扫描阶段：闲置 / 拉列表 / 扫描中 / 暂停 / 完成 / 出错。 */
    var phase by mutableStateOf("闲置")

    /** 是否在扫描（UI 用它决定要不要显示进度条）。 */
    var running by mutableStateOf(false)

    /** 用户主动暂停。 */
    var paused by mutableStateOf(false)

    // ── 进度 ────────────────────────────────────────────────
    /** 待扫描的作业总数。 */
    var totalCount by mutableStateOf(0)

    /** 已完成第几份（0 基 = 还没开始）。 */
    var doneCount by mutableStateOf(0)

    /** 正在扫哪一份（标题，给用户看）。 */
    var currentTitle by mutableStateOf("")

    /** 开始时间（算 ETA 用）。 */
    var startedAt by mutableStateOf(0L)

    /** 本次是否从断点续扫。 */
    var resumedFrom by mutableStateOf(0)

    /** 最近一次状态文案。 */
    var statusText by mutableStateOf("")

    // ── 结果 ────────────────────────────────────────────────
    /** 扫出来的全部结果（含无空题的）。 */
    var results by mutableStateOf<List<ScanResult>>(emptyList())

    /** 扫描中累积的错误。 */
    var errors by mutableStateOf<List<String>>(emptyList())

    // ── 派生 ────────────────────────────────────────────────
    /** 进度百分比 0~100。 */
    val percent: Int
        get() = if (totalCount <= 0) 0 else (doneCount * 100 / totalCount).coerceIn(0, 100)

    /** **有空题的作业**（按空题数降序 —— 空得多的排前面，先处理）。 */
    val withBlanks: List<ScanResult>
        get() = results.filter { it.hasBlank && it.error == null }
            .sortedByDescending { it.blankCount }

    /** 扫完但没空题的（供用户确认"这些确实做完了"）。 */
    val withoutBlanks: List<ScanResult>
        get() = results.filter { !it.hasBlank && it.error == null }

    /** 扫描失败的份数。 */
    val failedCount: Int get() = results.count { it.error != null }

    /** 预估剩余秒数（基于已完成部分的平均耗时）。 */
    val etaSeconds: Int
        get() {
            if (!running || doneCount <= 0 || startedAt <= 0L) return 0
            val elapsed = (System.currentTimeMillis() - startedAt) / 1000L
            val perWork = elapsed.toDouble() / doneCount
            val remain = totalCount - doneCount
            return (perWork * remain).toInt().coerceAtLeast(0)
        }

    /** 平均每份耗时（秒）。 */
    val secondsPerWork: Int
        get() {
            if (doneCount <= 0 || startedAt <= 0L) return 0
            return ((System.currentTimeMillis() - startedAt) / 1000L / doneCount).toInt()
        }

    fun reset() {
        phase = "闲置"
        running = false
        paused = false
        totalCount = 0
        doneCount = 0
        currentTitle = ""
        startedAt = 0L
        resumedFrom = 0
        statusText = ""
        results = emptyList()
        errors = emptyList()
    }

    /** 加一条结果（同 key 覆盖旧值，不重复堆）。 */
    fun putResult(r: ScanResult) {
        val rest = results.filterNot { it.workKey == r.workKey }
        results = rest + r
    }
}
