package top.xxtauto.app.shuake

import org.junit.Assert.*
import org.junit.Test

/**
 * 随课做题 Runner 决策单测（FR-09c / R27）。
 *
 * 只测**决策与去重**这一层（不碰 WebView / Compose）——这正是 R27 §5 的硬约束所在：
 * 限时跳过、限次只暂存、开关关不接管、并发防重、同一节不重试超过一次。
 */
class ShuakeWorkRunnerTest {

    /** 记录 Actions 调用的假实现。 */
    private class FakeActions : ShuakeWorkRunner.Actions {
        var enabled = true
        var submitReal = false
        var ws = ShuakeWorkRunner.WorkState()
        val logs = mutableListOf<String>()
        var opened: String? = null
        var advanced = 0
        var settled = 0
        var settledSkipped = false
        var audits = mutableListOf<String>()

        override fun doWorkEnabled() = enabled
        override fun advanceChapter() { advanced++ }
        override fun openWork(url: String, title: String) { opened = url }
        override fun checkWorkState() = ws
        override fun collectAndSolve() {}
        override fun submit(isReal: Boolean) {}
        override fun submitForReal() = submitReal
        override fun backToShuake(sectionKey: String, skipped: Boolean) {
            settled++
            if (skipped) settledSkipped = true
        }
        override fun audit(title: String, count: Int, stuStatus: Int, real: Boolean) {
            audits += "audit:$real"
        }
        override fun log(tag: String, level: String, msg: String) { logs += msg }
    }

    private fun task(url: String) = PendingWorkTask(url, "小测验", "123")

    @Test
    fun `开关关闭时不接管、直接切章节`() {
        val a = FakeActions().apply { enabled = false }
        val r = ShuakeWorkRunner(a)
        val took = r.onNeedWork(listOf(task("http://x/work/1")))
        assertFalse("开关关 → 不接管", took)
        assertEquals("应直接切下一章", 1, a.advanced)
        assertNull("不应打开测验", a.opened)
        assertFalse("未接管 → busy 应复位", r.isBusy)
    }

    @Test
    fun `开关打开时打开测验并保持busy`() {
        val a = FakeActions().apply { enabled = true }
        val r = ShuakeWorkRunner(a)
        val took = r.onNeedWork(listOf(task("http://x/work/1")))
        assertTrue("应接管", took)
        assertEquals("应打开第一个测验", "http://x/work/1", a.opened)
        assertTrue("做题期间 busy", r.isBusy)
    }

    @Test
    fun `busy时第二个needWork被忽略(不并发)`() {
        val a = FakeActions()
        val r = ShuakeWorkRunner(a)
        r.onNeedWork(listOf(task("http://x/work/1")))
        val took2 = r.onNeedWork(listOf(task("http://x/work/2")))
        assertFalse("忙时不能再接管", took2)
        assertEquals("URL 不应被覆盖", "http://x/work/1", a.opened)
    }

    @Test
    fun `限时测验跳过并回刷课`() {
        val a = FakeActions().apply { ws = ShuakeWorkRunner.WorkState(isWorkEnd = true) }
        val r = ShuakeWorkRunner(a)
        r.onNeedWork(listOf(task("http://x/work/1")))
        val d = r.onWorkPageReady()
        assertEquals("限时 → SKIP", ShuakeWorkRunner.Decision.SKIP, d)
        assertEquals("跳过也回刷课", 1, a.settled)
        assertTrue("跳过标记", a.settledSkipped)
        assertFalse("收尾后解锁", r.isBusy)
    }

    @Test
    fun `只剩1次机会仍作答但提交按暂存`() {
        val a = FakeActions().apply {
            ws = ShuakeWorkRunner.WorkState(limitWorkSubmitTimes = 1)
            submitReal = true // 即使全局开了正式提交，限次也应压成暂存
        }
        val r = ShuakeWorkRunner(a)
        r.onNeedWork(listOf(task("http://x/work/1")))
        val d = r.onWorkPageReady()
        assertEquals("限次 → 仍作答", ShuakeWorkRunner.Decision.PROCEED, d)
        val real = r.decideSubmit(a.ws)
        assertFalse("只剩1次 → 只暂存、不交分", real)
    }

    @Test
    fun `不限次且开正式提交→正式交`() {
        val a = FakeActions().apply {
            ws = ShuakeWorkRunner.WorkState(limitWorkSubmitTimes = 3, addTimes = 3)
            submitReal = true
        }
        val r = ShuakeWorkRunner(a)
        r.onNeedWork(listOf(task("http://x/work/1")))
        assertTrue("开正式提交 → 交分", r.decideSubmit(a.ws))
    }

    @Test
    fun `提交模式关→暂存`() {
        val a = FakeActions().apply {
            ws = ShuakeWorkRunner.WorkState(limitWorkSubmitTimes = 3)
            submitReal = false
        }
        val r = ShuakeWorkRunner(a)
        r.onNeedWork(listOf(task("http://x/work/1")))
        assertFalse("提交模式关 → 暂存", r.decideSubmit(a.ws))
    }

    @Test
    fun `同一节测验不超过试一次(防封)`() {
        val a = FakeActions()
        val r = ShuakeWorkRunner(a)
        val t = task("http://x/work/1")
        assertTrue(r.onNeedWork(listOf(t)))
        r.settle(skipped = true) // 第一次失败后收尾
        // 第二次同一节：应直接切章，不再打开
        val took2 = r.onNeedWork(listOf(t))
        assertFalse("同一节不再重试", took2)
        assertEquals("应放行继续刷", 1, a.advanced)
    }

    @Test
    fun `settle真提交记审计、暂存不记`() {
        val a = FakeActions()
        val r = ShuakeWorkRunner(a)
        r.onNeedWork(listOf(task("http://x/work/1")))
        r.settle(title = "小测验", count = 10, stuStatus = 3, real = true)
        assertEquals("真提交记审计", listOf("audit:true"), a.audits)

        val r2 = ShuakeWorkRunner(a)
        r2.onNeedWork(listOf(task("http://x/work/2")))
        r2.settle(title = "小测验", count = 10, stuStatus = 1, real = false)
        assertEquals("暂存不记审计", 1, a.audits.size)
    }

    @Test
    fun `reset清空去重与busy`() {
        val a = FakeActions()
        val r = ShuakeWorkRunner(a)
        val t = task("http://x/work/1")
        r.onNeedWork(listOf(t))
        r.reset()
        assertFalse("reset 解锁", r.isBusy)
        // reset 后同一节可再次接管（换课/重进场景）
        assertTrue(r.onNeedWork(listOf(t)))
    }
}
