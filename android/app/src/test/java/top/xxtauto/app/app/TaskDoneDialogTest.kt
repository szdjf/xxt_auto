package top.xxtauto.app.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **「任务完成弹窗」判定单测**（需求 R4-1）。
 *
 * ## 用户反馈
 *
 * 「我现在在总览页面，扫描完作业怎么还有跳转弹窗，
 *   之前让你改了：每个页面任务完成时，用户在那个页面就不要弹了」
 *
 * 后来又澄清：
 *
 * 「我的意思是任务完成后我在哪儿，在总览刷新之后拉取作业，我去别的页面了，
 *   然后过一会儿回来刚好干完刷新拉取作业，这时候就不要弹了」
 *
 * ⇒ 判据是「**发起页**」（任务开始时用户在哪），不是「跳转目标页」。
 */
class TaskDoneDialogTest {

    /** 场景 1：扫描任务在总览页发起，用户一直在总览页 → 不弹。 */
    @Test
    fun `任务在发起页完成 不弹窗`() {
        assertFalse(
            shouldShowTaskDoneDialogFor(
                currentTab = AppTab.Overview,
                originTab = AppTab.Overview,
                targetTab = AppTab.Scan,
            ),
        )
    }

    /** 场景 2：任务在总览页发起，用户跑去刷课页，干完时不在总览 → 弹。 */
    @Test
    fun `用户跑去别的页 任务完成 弹窗`() {
        assertTrue(
            shouldShowTaskDoneDialogFor(
                currentTab = AppTab.Shuake,
                originTab = AppTab.Overview,
                targetTab = AppTab.Scan,
            ),
        )
    }

    /** 场景 3：用户在目标页亲眼看到完成 → 不弹（老逻辑保留）。 */
    @Test
    fun `用户已在目标页 不弹窗`() {
        assertFalse(
            shouldShowTaskDoneDialogFor(
                currentTab = AppTab.Scan,
                originTab = AppTab.Overview,
                targetTab = AppTab.Scan,
            ),
        )
    }

    /** 场景 4：没有跳转目标 → 不弹。 */
    @Test
    fun `没有跳转目标 不弹窗`() {
        assertFalse(
            shouldShowTaskDoneDialogFor(
                currentTab = AppTab.Shuake,
                originTab = AppTab.Overview,
                targetTab = null,
            ),
        )
    }

    /** 场景 5：AI 作答 —— 在总览发起、切到刷课页、答完弹窗（这是需要的）。 */
    @Test
    fun `AI作答 跑别的页 完成时弹窗`() {
        assertTrue(
            shouldShowTaskDoneDialogFor(
                currentTab = AppTab.Shuake,
                originTab = AppTab.Overview,
                targetTab = AppTab.Preview,
            ),
        )
    }

    /**
     * 回归测试：**老逻辑会弹、现在不弹**的那个 case。
     *
     * 老逻辑：`if (target != null && tab != target) 弹窗`
     * → 总览页 + 目标是扫描页 → 老逻辑**弹**（这就是用户遇到的 bug）。
     */
    @Test
    fun `回归 老逻辑会弹的case 现在不弹`() {
        val current = AppTab.Overview
        val origin = AppTab.Overview
        val target = AppTab.Scan

        // 老逻辑
        val oldWouldShow = target != null && current != target
        assertTrue("老逻辑在这里确实会弹（复现用户遇到的 bug）", oldWouldShow)

        // 新逻辑
        assertFalse(
            "新逻辑不应弹（用户在发起页）",
            shouldShowTaskDoneDialogFor(current, origin, target),
        )
    }
}
