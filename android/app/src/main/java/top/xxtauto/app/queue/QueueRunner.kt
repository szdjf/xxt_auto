package top.xxtauto.app.queue

import top.xxtauto.app.app.AppState
import top.xxtauto.app.app.QueueItem
import top.xxtauto.app.app.WorkRef
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 批量队列（M4）。
 *
 * 设计要点（对应《开发文档》铁律 3）：
 *  - **每份作业单独过预览闸门** —— 队列跑到某份作业时会停下来等用户确认，
 *    不会把上一份的答案套到下一份上；
 *  - **限速**：每份作业之间至少间隔 `minIntervalMs`（默认 1200ms），避免高频请求；
 *  - **失败即停**：某份出错就停下并报告，不继续刷后面的（避免连环触发风控）。
 *
 * 状态机：
 *   待处理 → 采集中 → 作答中 → 待确认 →（用户确认）→ 暂存中 → 完成
 *                                                        ↘ 失败
 */
class QueueRunner(
    private val state: AppState,
    /** 每份作业之间的最小间隔（毫秒），来自设置页。 */
    private val minIntervalMs: () -> Int,
    /** 打开某份作业的详情页。 */
    private val openHomework: (WorkRef) -> Unit,
    /** 请求采集整卷（宿主下发命令给注入脚本）。 */
    private val collectPaper: (expected: Int) -> Unit,
    /** 请求 AI 作答。 */
    private val solve: () -> Unit,
    /** 提交勾选后的答案（宿主下发命令）。 */
    private val submit: () -> Unit,
) {

    /**
     * 推进互斥锁。
     *
     * ⚠️ `step()` 可能被**多个来源**同时触发：
     * 页面探测（`onPageProbed`）、采集完成（`onPaperReady`）、提交完成（`onSubmitDone`）。
     * 不加锁会重复推进 `queueIndex` → 队列提前"结束"（实测「成功 0 · 失败 0」）。
     */
    private val stepping = AtomicBoolean(false)

    /**
     * 队列推进的钩子：宿主在每个阶段完成后调用，告诉队列"这一步好了，往下走"。
     */
    fun step() {
        if (!stepping.compareAndSet(false, true)) return
        try {
            stepInner()
        } finally {
            stepping.set(false)
        }
    }

    private fun stepInner() {
        val items = state.queue
        val idx = state.queueIndex
        if (idx < 0 || idx >= items.size) {
            // 越界 → 只有在队列真的跑完时才收尾
            if (items.isNotEmpty() && items.all { it.stage == "完成" || it.stage == "失败" }) {
                finish()
            }
            return
        }
        val cur = items[idx]
        when (cur.stage) {
            "待处理" -> {
                update(idx) { it.copy(stage = "进作业") }
                val ref = cur.homework.ref
                if (ref == null) {
                    update(idx) { it.copy(stage = "失败", error = "缺少跳转参数") }
                    fail("《${cur.homework.title}》缺少跳转参数，已停下")
                    return
                }
                // ⚠️ **先打开详情页，别急着下发采集**：
                //    当前页面可能还是上一份作业的答题页（URL 也含 doHomeWork），
                //    那样采集命令会立刻执行、采到上一份的题。
                //    等页面变成详情页（pageKind=homework-detail）再下发采集请求，
                //    注入脚本会记下请求、等跳到答题页时自动执行。
                openHomework(ref)
            }

            "进作业" -> {
                // 等页面到详情页 → 下发采集请求（脚本会等跳到答题页再执行）
                if (state.pageKind != "homework-detail") return
                update(idx) { it.copy(stage = "采集中") }
                collectPaper(0)
            }

            "已采集" -> {
                // 整卷已采集 → 交给模型作答
                if (state.paperQuestions.isEmpty()) {
                    // 还没采集到，等宿主再次触发
                    return
                }
                update(idx) { it.copy(stage = "作答中") }
                // ⚠️ solve() 是**异步**的（模型调用要几秒），这里**不**继续往下走。
                //    模型返回后宿主会再调 step()（见 MainActivity.runSolve 末尾）。
                solve()
            }
            "作答中" -> {
                val auto = state.triageAuto
                val total = state.paperQuestions.size
                if (auto <= 0) {
                    update(idx) {
                        it.copy(
                            stage = "完成",
                            questionCount = total,
                            autoCount = 0,
                            error = "没有能自动作答的题（已跳过）",
                        )
                    }
                    state.addLog("queue", "info", "《${cur.homework.title}》没有可自动的题，已跳过")
                    waitAndNext()
                    return
                }
                update(idx) { it.copy(stage = "待确认", questionCount = total, autoCount = auto) }
                /**
                 * ⚠️ **每份作业进「待确认」都把确认标志清零**（2026-12-07 加）。
                 * 否则上一份用户的确认会漏到这一份上，等于闸门形同虚设。
                 */
                state.previewConfirmed = false
                state.tab = top.xxtauto.app.app.AppTab.Preview
                state.addLog(
                    "queue", "info",
                    "《${cur.homework.title}》已生成答案，等你确认后提交",
                )
                // ⛔ 停在这里，等用户在预览页点「确认提交」
            }

            "待确认" -> {
                /**
                 * ⛔ **用户确认闸门**（2026-12-07 修 #21）。
                 *
                 * ## 修的是什么
                 *
                 * 旧写法无条件 `submit()`：
                 * ```kotlin
                 * update(idx) { it.copy(stage = "暂存中") }
                 * if (!state.submitting) submit()
                 * ```
                 * `state.submitting` 在队列自己 `submit()` 之后才为 true，
                 * 第一次击穿时它还是 false → 直接交卷。
                 * 触发源有四条，AI 一答完任一条回调都能击穿：
                 *  - `MainActivity.onPageProbed`（`else if (state.queueRunning) step()`）
                 *  - `state.onSubmitDone`
                 *  - `runSolve` 末尾的 `queueRunner.step()`（两处）
                 *  - `state.onQueueNext`
                 * 用户看到的就是「AI 刚答完，还没核对就显示提交中」。
                 *
                 * ## 现在
                 *
                 * 只有用户在预览页**亲手点过**提交按钮（`state.previewConfirmed`）
                 * 才往下走；否则原地返回、状态保持「待确认」，
                 * 任何探针回调都只是空转，不会再自动交卷。
                 */
                if (!state.previewConfirmed) return
                update(idx) { it.copy(stage = "暂存中") }
                /**
                 * ⚠️ **用户那次提交的结果可能已经到了**（2026-12-07 加）。
                 *
                 * 时序（正常路径）：
                 * ```
                 * 用户点「确认提交」
                 *   → onSubmitDrafts: previewConfirmed = true
                 *   → onSubmitImpl:    submitting = true, submitResultArrived = false
                 *   → 页面交卷 → 注入脚本回报
                 *   → AppState.onSubmitted: submitting = false, submitResultArrived = true
                 *   → onSubmitDone → step()   ← 此刻才第一次进到本分支
                 * ```
                 * 所以进来时结果大概率**已经在了**，不能再 `submit()` 一次。
                 * 直接就地重入一次状态机，让「暂存中」分支立刻收尾 ——
                 * 否则要等下一次探针回调才推进，用户会看到队列干等着不动。
                 *
                 * `stepInner()` 是同一线程内重入（`stepping` 锁已被本层持有），
                 * 用 `step()` 会被互斥锁挡掉、静默不推进。
                 */
                when (decidePendingConfirm(state.previewConfirmed, state.submitResultArrived, state.submitting)) {
                    ConfirmAction.Settle -> stepInner()
                    ConfirmAction.Submit -> submit()
                    // 提交中 / 等用户：什么都不做
                    else -> Unit
                }            }

            "暂存中" -> {
                /**
                 * ⚠️ **必须等本次提交结果真正到达**（2026-11-27 修）。
                 * 提交引发的页面跳转会让探针提前触发 step()，那时 submitOk
                 * 还是上一次的值 → 误判失败、队列停摆。结果没到就什么都不做。
                 */
                if (!state.submitResultArrived) return
                val ok = state.submitOk
                update(idx) {
                    it.copy(
                        stage = if (ok) "完成" else "失败",
                        error = if (ok) null else (state.submitDetails.firstOrNull() ?: "提交失败"),
                    )
                }
                /**
                 * 本份作业的「用户确认」已消费 → 立刻清掉（2026-12-07 加）。
                 * 不清的话下一份进「待确认」时若发生竞态，上一份的 true
                 * 会让下一份直接跳过闸门。
                 */
                state.previewConfirmed = false
                if (ok) {
                    state.addLog("queue", "info", "《${cur.homework.title}》已暂存")
                    waitAndNext()
                } else {
                    fail("《${cur.homework.title}》提交失败，已停下")
                }
            }

            "完成", "失败" -> waitAndNext()

            else -> waitAndNext()
        }
    }

    /**
     * 标记"整卷已采集"并推进到作答。
     *
     * 由宿主在 `onPaperReady`（整卷采集完成）时调用。
     */
    fun markCollected() {
        val idx = state.queueIndex
        if (idx < 0 || idx >= state.queue.size) return
        val items = state.queue.toMutableList()
        items[idx] = items[idx].copy(stage = "已采集")
        state.queue = items
        step()
    }

    /**
     * **把当前队列项标失败并推进**（2026-11-13 加）。
     *
     * 用途：作答看门狗超时时调用。
     * 之前队列项停在「作答中」，`waitAndNext()` 见它不是完成/失败就**拒绝推进**
     * （第 180 行的防重复保护），于是整个批量处理永远停在 0/1。
     *
     * 这个方法绕过那个保护：明确标成「失败」，再走正常推进。
     */
    fun failCurrent(reason: String) {
        val idx = state.queueIndex
        if (idx < 0 || idx >= state.queue.size) return
        val items = state.queue.toMutableList()
        items[idx] = items[idx].copy(stage = "失败", error = reason)
        state.queue = items
        state.addLog("queue", "warn", "《${items[idx].homework.title}》$reason")
        waitAndNext()
    }

    /**
     * 限速等待后进入下一份。
     *
     * ⚠️ **只有当前项真正结束（完成/失败）才推进 `queueIndex`** ——
     *    之前无条件 +1，导致页面探测的重复回调把队列推过头、提前"结束"。
     */
    private fun waitAndNext() {
        val delay = minIntervalMs().toLong().coerceAtLeast(0)
        Thread {
            if (delay > 0) Thread.sleep(delay)
            if (!state.queueRunning) return@Thread
            val cur = state.queue.getOrNull(state.queueIndex)
            if (cur != null && cur.stage != "完成" && cur.stage != "失败") {
                // 当前项还没结束（可能是重复回调）→ 不推进
                return@Thread
            }
            state.queueIndex = state.queueIndex + 1
            state.onQueueNext?.invoke()
        }.start()
    }

    /** 队列结束回调：宿主取消作答看门狗（2026-11-13 加）。 */
    var onFinished: (() -> Unit)? = null

    private fun finish() {
        // ⚠️ 幂等：多个线程可能同时走到这里（页面探测 + 提交完成都会调 step）
        if (!state.queueRunning) return
        state.queueRunning = false
        state.queueIndex = -1
        onFinished?.invoke()
        val ok = state.queue.count { it.stage == "完成" }
        val fail = state.queue.count { it.stage == "失败" }
        val skip = state.queue.count { it.error != null && it.stage == "完成" }
        state.queueSummary = "队列结束：成功 $ok · 失败 $fail" +
            (if (skip > 0) " · 跳过 $skip" else "")
        state.addLog("queue", "info", state.queueSummary ?: "")
    }

    private fun fail(reason: String) {
        if (!state.queueRunning) return
        state.queueRunning = false
        onFinished?.invoke()
        state.queueSummary = reason
        state.addLog("queue", "error", reason)
    }

    private fun update(idx: Int, block: (QueueItem) -> QueueItem) {
        val items = state.queue.toMutableList()
        if (idx in items.indices) {
            items[idx] = block(items[idx])
            state.queue = items
        }
    }

    companion object {

        /**
         * **「待确认」阶段的推进决策**（2026-12-07 抽成纯函数，修 #21）。
         *
         * 抽出来的原因：`AppState` 依赖 Compose `mutableStateOf` + `android.util.Log`，
         * 纯 JVM 单测跑不起来；判定逻辑留在 `stepInner()` 里就只能靠人工在真机复现，
         * 而这正是这个 bug 藏了 8 天没被发现的原因。抽成纯函数后单测直接覆盖。
         *
         * @param previewConfirmed 用户是否已在预览页亲手点过提交（唯一闸门）
         * @param submitResultArrived 本次提交结果是否已到达（`AppState.onSubmitted` 置位）
         * @param submitting 是否正在提交
         */
        fun decidePendingConfirm(
            previewConfirmed: Boolean,
            submitResultArrived: Boolean,
            submitting: Boolean,
        ): ConfirmAction = when {
            /**
             * ⛔ 闸门：没确认就永远等。
             * 这是 #21 的核心 —— 旧实现 `if (!submitting) submit()` 在这里直接击穿。
             */
            !previewConfirmed -> ConfirmAction.WaitUser
            submitResultArrived -> ConfirmAction.Settle
            submitting -> ConfirmAction.InFlight
            else -> ConfirmAction.Submit
        }
    }
}

/** 「待确认」阶段该做什么。 */
enum class ConfirmAction {
    /** 用户还没点确认 → 原地等，绝不下发提交。 */
    WaitUser,

    /** 用户已确认、提交结果已到 → 就地收尾（进「暂存中」判成败）。 */
    Settle,

    /** 用户已确认、提交正在进行 → 等回调，别重复下发。 */
    InFlight,

    /** 用户已确认、还没提交过 → 正常下发提交。 */
    Submit,
}
