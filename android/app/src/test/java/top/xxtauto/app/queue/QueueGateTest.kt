package top.xxtauto.app.queue

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * #21「AI 做完没让确认就交卷」的回归用例（2026-12-07）。
 *
 * ## 这个 bug 是什么
 *
 * 批量队列状态机里「作答中」分支注释写明：⛔ 停在「待确认」等用户在预览页确认。
 * 但紧接着的「待确认」分支**没有用户闸门** —— 任何一次 `step()` 回调
 * （`onPageProbed` / `onSubmitDone` / `runSolve` 末尾）都会直接下发提交。
 *
 * ## 为什么之前没测出来
 *
 * `AppState` 依赖 Compose `mutableStateOf` 与 `android.util.Log`，纯 JVM 单测
 * 无法实例化；判定逻辑埋在 `stepInner()` 里，只能靠真机手动复现。
 * 本用例测的是从 `stepInner()` 抽出的纯函数 [QueueRunner.decidePendingConfirm]，
 * 真机执行路径与它共用同一份判定，不会出现「测试通过但代码另一套」。
 */
class QueueGateTest {

    @Test
    fun `没确认时永远等待 绝不提交`() {
        // 四条触发源（onPageProbed / onSubmitDone / runSolve 末尾 ×2）都会调 step()，
        // 此刻 previewConfirmed=false —— 必须原地不动。
        assertEquals(
            ConfirmAction.WaitUser,
            QueueRunner.decidePendingConfirm(
                previewConfirmed = false,
                submitResultArrived = false,
                submitting = false,
            ),
        )
    }

    @Test
    fun `旧实现会在这里击穿 submitting 为 false 的探针回调`() {
        // 复现旧 bug 的输入组合：用户没确认，队列自己也没在提交。
        // 旧写法 `if (!state.submitting) submit()` 判定为 false → 直接 submit()。
        // 新实现必须返回 WaitUser。
        val action = QueueRunner.decidePendingConfirm(
            previewConfirmed = false,
            submitResultArrived = false,
            submitting = false,
        )
        assertEquals(ConfirmAction.WaitUser, action)
        // 反向断言：绝不能是 Submit（这就是当年的实际行为）
        assert(action != ConfirmAction.Submit) {
            "回归：未确认状态下不得下发提交"
        }
    }

    @Test
    fun `没确认时即使结果已到也不推进`() {
        // submitResultArrived 可能是上一份作业留下的 true，不能让它顶替用户确认。
        assertEquals(
            ConfirmAction.WaitUser,
            QueueRunner.decidePendingConfirm(
                previewConfirmed = false,
                submitResultArrived = true,
                submitting = false,
            ),
        )
    }

    @Test
    fun `没确认时即使正在提交也不推进`() {
        assertEquals(
            ConfirmAction.WaitUser,
            QueueRunner.decidePendingConfirm(
                previewConfirmed = false,
                submitResultArrived = false,
                submitting = true,
            ),
        )
    }

    @Test
    fun `用户确认后 结果已到 就地收尾`() {
        // 正常路径的真实时序：用户点按钮 → onSubmitImpl → 页面回报
        // → onSubmitted 置 submitResultArrived=true → onSubmitDone → step()
        // 进到「待确认」分支时结果已在，不能重复提交，应就地收尾。
        assertEquals(
            ConfirmAction.Settle,
            QueueRunner.decidePendingConfirm(
                previewConfirmed = true,
                submitResultArrived = true,
                submitting = false,
            ),
        )
    }

    @Test
    fun `用户确认后 正在提交 等回调不重复下发`() {
        assertEquals(
            ConfirmAction.InFlight,
            QueueRunner.decidePendingConfirm(
                previewConfirmed = true,
                submitResultArrived = false,
                submitting = true,
            ),
        )
    }

    @Test
    fun `用户确认后 还没提交过 正常下发`() {
        assertEquals(
            ConfirmAction.Submit,
            QueueRunner.decidePendingConfirm(
                previewConfirmed = true,
                submitResultArrived = false,
                submitting = false,
            ),
        )
    }

    @Test
    fun `确认标志的优先级高于结果标志`() {
        // 穷举 8 种组合，断言「previewConfirmed=false → 恒为 WaitUser」。
        // 这条不变量是 #21 的防线：任何探针回调都不得绕过用户确认。
        for (arrived in listOf(false, true)) {
            for (submitting in listOf(false, true)) {
                val action = QueueRunner.decidePendingConfirm(
                    previewConfirmed = false,
                    submitResultArrived = arrived,
                    submitting = submitting,
                )
                assertEquals(
                    "arrived=$arrived submitting=$submitting 时未确认却推进了",
                    ConfirmAction.WaitUser,
                    action,
                )
            }
        }
    }
}
