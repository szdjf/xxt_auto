package top.xxtauto.app.shuake

import java.util.concurrent.atomic.AtomicBoolean

/**
 * 随课做题协调器（FR-09c / R27，目标 4.3.0）。
 *
 * ## 职责边界
 *
 * 只做**决策与去重**，真正的导航 / 采集 / 作答 / 提交由宿主（MainActivity）通过
 * [Actions] 回调完成 —— 那些能力已经存在（`jumpToAnswerPage` / `collectPaper` /
 * `runSolve` / `submitAnswers`），不在这里重写。这样本类脱离 Android 环境也能单测。
 *
 * ## 流程（R27 §4.2）
 *
 * ```
 * 收到 needWork(tasks)
 *   → 开关关？记 pending，直接切下一章（回调 advance）
 *   → 开关开？取 tasks[0]：
 *       打开 url（等同用户手点，回调 openWork）
 *       到答题页 → 查限次/限时（回调 checkState）
 *         限次只剩 1 次 / 限时 → onlySave + 标 skipped，回来继续刷（回调 backToShuake）
 *         否则 → collect → solve → 按提交模式提交 → 记 AUDIT → backToShuake
 *       任一步失败 → 标 skipped（不重试超过 1 次），backToShuake
 * ```
 *
 * ## 硬约束（R27 §5，勿改）
 *
 * - 限时测验必跳过；只剩 1 次提交机会只暂存、不正式交；
 * - 同一时刻只允许一个测验在跑（不并发）；
 * - 提交仍走既有闸门：本协调器**不**新增绕过预览的路径；是否自动提交由宿主的提交模式决定；
 * - 不碰 `multimedia/log`（铁律 5）。
 */
class ShuakeWorkRunner(
    private val actions: Actions,
) {
    interface Actions {
        /** 开关状态（宿主实时读设置，避免协调器缓存过期）。 */
        fun doWorkEnabled(): Boolean
        /** 本节还有测验但开关没开 → 直接切下一章继续刷。 */
        fun advanceChapter()
        /** 用主 WebView 打开测验 URL（等价用户手点）。 */
        fun openWork(url: String, title: String)
        /** 查当前答题页的限次/限时状态。 */
        fun checkWorkState(): WorkState
        /** 请求采集整卷 / AI 作答 / 提交（isReal=false 表示暂存）。 */
        fun collectAndSolve()
        fun submit(isReal: Boolean)
        /** 提交模式是否为「正式提交」（设置项；关则停暂存/预览，不自动交分）。 */
        fun submitForReal(): Boolean
        /** 做题结束（成功/跳过/失败）后回章节页、恢复 2x 自动刷课。skipped=true 表示本节测验被跳过。 */
        fun backToShuake(sectionKey: String, skipped: Boolean)
        /** 记一条审计日志（沿用 FR-11）。 */
        fun audit(title: String, count: Int, stuStatus: Int, real: Boolean)
        /** 写日志。 */
        fun log(tag: String, level: String, msg: String)
    }

    /** 答题页读到的提交约束。 */
    data class WorkState(
        val limitWorkSubmitTimes: Int = -1,
        val addTimes: Int = -1,
        val isWorkEnd: Boolean = false,
    ) {
        /** 限时：无人值守场景一律跳过（R27 §5）。 */
        val isTimed: Boolean get() = isWorkEnd
        /**
         * 只剩 1 次机会：只暂存、不正式交（R27 §5）。
         *
         * ⚠️ **2026-12-17 修正判据**（真机踩到）：原来是
         * `limit in 0..1 || addTimes in 0..1` —— 但**没加过次数时 `addTimes` 就是 0**，
         * 于是「限次=100 已加=0」这种最常见的卷子也被判成"只剩一次"→ 一律暂存不交分，
         * 学习通里任务点永远点不亮（日志：`测验状态：限次=100 已加=0` → `暂存（不交分）`）。
         *
         * 现在只有**明确只允许交 1 次**（且没给补交次数）才降级为暂存；
         * `limitWorkSubmitTimes = 0 / -1`（没这个字段或表示不限）按"不限"处理。
         */
        val onlyOneShotLeft: Boolean
            get() = limitWorkSubmitTimes == 1 && addTimes <= 0
    }

    /** 协调器是否正在处理某个测验（防并发 + 防重入）。 */
    private val busy = AtomicBoolean(false)

    /** 当前正在处理的节（用 url 做 key，回来对账用）。 */
    @Volatile
    private var currentKey: String? = null

    /** 本次已跳过/失败过的 key → 避免同一节重试超过 1 次（R27 §5）。 */
    private val attemptedOnce = mutableSetOf<String>()

    /** 已经下发过采集的测验 key（防同一份卷子被重复采集）。 */
    private var collectIssuedFor: String? = null

    /**
     * 打开测验的时刻（`checkStale` 用）。0 表示没在等测验页。
     * 4.3.12 加：修「测验页打不开 → busy 永远不清 → 整条刷课链停死」。
     */
    @Volatile
    private var openedAt: Long = 0L

    /**
     * 取「同一份测验」的稳定 key（2026-12-17 加，修「交完又重做一遍」）。
     *
     * ## 真机症状
     *
     * 马原 1.1 章测交分成功（`正式提交：success!`、章节页「测验 1/1 已交」）后，
     * 宿主回章节页重启刷课，**又把同一份测验打开一遍**：
     * `分流明细 … 3 题 → auto` → 再答一遍 → 再提交。反复空转。
     *
     * ## 根因
     *
     * `attemptedOnce` 原来拿**整条 URL** 当 key，而测验入口 URL 带
     * `ktoken` / `enc` / `t` 这类每次刷新都变的参数 —— 同一份测验每次都是新 key，
     * 防重复完全失效。`workId` 才是这份测验的稳定身份。
     */
    private fun workKey(url: String): String =
        Regex("[?&]workId=([^&]+)").find(url)?.groupValues?.getOrNull(1) ?: url

    /**
     * 收到注入脚本的 `shuakeNeedWork`。
     *
     * @return 是否真正接管了本次测验（true = 已打开 / 已切章；false = 忙或已试过，忽略）。
     */
    fun onNeedWork(tasks: List<PendingWorkTask>): Boolean {
        if (!busy.compareAndSet(false, true)) {
            actions.log("shuake", "debug", "随课做题忙，忽略本次 needWork")
            return false
        }
        var taken = false
        try {
            if (tasks.isEmpty()) return false
            val first = tasks.first()
            if (first.url.isBlank()) {
                actions.log("shuake", "warn", "测验 URL 为空，跳过")
                return false
            }
            /** 同一份测验已经处理过一次 → 不再重做，直接切下一章（防重复交分 / 防封）。 */
            if (workKey(first.url) in attemptedOnce) {
                actions.log("shuake", "warn", "本节测验已处理过（workId=${workKey(first.url)}），切下一章")
                actions.advanceChapter()
                return false
            }
            if (!actions.doWorkEnabled()) {
                actions.log("shuake", "info", "随课做题未开 → 只刷视频，切下一节")
                actions.advanceChapter()
                return false
            }
            currentKey = first.url
            openedAt = System.currentTimeMillis()
            attemptedOnce.add(workKey(first.url))
            actions.log("shuake", "info", "随课做题：打开测验「${first.title}」")
            actions.openWork(first.url, first.title)
            taken = true
            return true
        } finally {
            // busy 在 settle() 里才清 —— 整个做题期间都不能重入。
            // 但若上面没真正接管（开关关 / 空清单 / 已试过），这里必须清掉，否则永久卡死。
            if (!taken) busy.set(false)
        }
    }

    /**
     * 答题页就绪后调用：读限次/限时决定怎么处理。
     *
     * @return 处理决定（SKIP / PROCEED），供宿主决定下一步。
     */
    enum class Decision { SKIP, PROCEED }

    fun onWorkPageReady(): Decision {
        val key = currentKey ?: return Decision.SKIP
        /**
         * **同一份测验只下发一次采集**（2026-12-17 加，修「一份卷子采四遍」）。
         *
         * 真机日志（1.3 联系和发展的普遍性）：
         * ```
         * 23:26:12 开始采集整卷
         * 23:26:16 开始采集整卷
         * 23:26:20 开始采集整卷
         * 23:26:23 开始采集整卷
         * 23:26:47 正式提交：success!
         * ```
         * 答题页每次 `onPageFinished` / 补注入都会回到这里，宿主又发一次 `collectPaper`。
         * 采集本身要跑混淆字 OCR（两次视觉模型调用），重复跑纯属浪费额度、拖慢做题。
         * 一份卷子采一次就够，后面的就绪回调直接忽略。
         */
        if (collectIssuedFor == key) {
            actions.log("shuake", "debug", "本节测验已下发过采集，忽略重复就绪回调")
            return Decision.SKIP
        }
        collectIssuedFor = key
        val st = actions.checkWorkState()
        return when {
            st.isTimed -> {
                actions.log("shuake", "warn", "限时测验，留给你自己做")
                settle(skipped = true)
                Decision.SKIP
            }
            st.onlyOneShotLeft -> {
                actions.log("shuake", "warn", "只剩 1 次提交机会 → 只暂存、不交分")
                // 暂存路径：仍走 collect→solve，但提交时强制 isReal=false。
                Decision.PROCEED
            }
            else -> Decision.PROCEED
        }.also { if (it == Decision.PROCEED) actions.log("shuake", "info", "测验开始作答：$key") }
    }

    /** 作答完成、准备提交：根据限次 + 提交模式决定暂存还是正式交。 */
    fun decideSubmit(st: WorkState): Boolean {
        /**
         * **章节测验一律正式交分**（2026-12-17 改，用户要求「边刷课边无感做题」）。
         *
         * 原来 `onlyOneShotLeft` 会把「限次=1」降级成暂存，但新版测验页
         * （`doHomeWorkNew`）**连暂存入口都没有**（真机 dump：`tempSave` 无此元素），
         * 暂存等于白做一遍、任务点永远不亮。所以除限时测验外都直接交。
         */
        val canReal = actions.submitForReal() && !st.isTimed
        actions.log("shuake", "info", if (canReal) "随课做题：正式提交" else "随课做题：暂存（不交分）")
        return canReal
    }

    /**
     * 测验收尾（提交成功 / 跳过 / 失败都走这里）：解锁、回章节页恢复刷课。
     */
    fun settle(skipped: Boolean = false, title: String = "", count: Int = 0, stuStatus: Int = -1, real: Boolean = false) {
        val key = currentKey
        if (key == null) {
            busy.set(false)
            return
        }
        if (skipped) {
            actions.log("shuake", "warn", "测验已跳过，继续刷课")
        } else if (real) {
            // 审计只记真提交（FR-11）：暂存不记。
            actions.audit(title, count, stuStatus, real)
        }
        currentKey = null
        openedAt = 0L
        busy.set(false)
        actions.backToShuake(key, skipped)
    }

    /** 强制复位（退出登录 / 换课 / 停止自动刷课时调用）。 */
    fun reset() {
        currentKey = null
        collectIssuedFor = null
        openedAt = 0L
        attemptedOnce.clear()
        busy.set(false)
    }

    val isBusy: Boolean get() = busy.get()

    /**
     * **打开测验超时兜底**（4.3.12 加，修「刷课停了、UI 永远停在『打开测验中…』」）。
     *
     * ## 真机现场（2026-12-18 21:22）
     *
     * UI：`正在做：4.10 工资与剩余价值的分配 / 打开测验中…`、`测验 0 / 1 已交`，
     * 宿主每 3 秒照常下发 `shuakeTick`，但页面一直是
     * `探测完成：other / 骨架=none / 题目数=0`（firstQuestionHtml=null）——
     * 测验 URL 打开后根本没渲染成答题页，`onWorkPageReady()` 永不触发。
     *
     * ## 为什么这一停就是十小时
     *
     * `busy` 在 `onNeedWork()` 里置 true，只在 `settle()` / `reset()` 里清。
     * 测验页永远不就绪 → `busy` 永远 true → 之后每一次 `shuakeNeedWork`
     * 都走「随课做题忙，忽略本次 needWork」直接丢掉，整条刷课链停在原地。
     *
     * ## 修法
     *
     * 宿主每 3 秒 tick 调一次本方法：打开测验超过 [timeoutMs] 还没就绪，
     * 判卡死 → `settle(skipped = true)` → `backToShuake` 切下一章继续刷。
     * 一份测验被判定卡死只发生一次（`attemptedOnce` 已记 workId，不会回头重试）。
     */
    fun checkStale(timeoutMs: Long = DEFAULT_OPEN_TIMEOUT_MS): Boolean {
        if (!busy.get()) {
            openedAt = 0L
            return false
        }
        if (openedAt == 0L) {
            // 兼容：非 onNeedWork 路径进来的忙态（例如作业链复用），从发现时开始计时
            openedAt = System.currentTimeMillis()
            return false
        }
        val waited = System.currentTimeMillis() - openedAt
        if (waited < timeoutMs) return false
        actions.log("shuake", "warn", "测验打开 ${waited / 1000}s 仍未就绪（页面没渲染成答题页）→ 判卡死，跳过本节测验回去刷课")
        openedAt = 0L
        settle(skipped = true)
        return true
    }

    private companion object {
        /** 40 秒仍未就绪就判卡死：正常测验页 3~8 秒就能渲染出题目骨架。 */
        const val DEFAULT_OPEN_TIMEOUT_MS = 40_000L
    }
}
