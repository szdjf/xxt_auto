package top.xxtauto.app.shuake

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 课程归档判定单测（2026-12-07）。
 *
 * ## 为什么重写
 *
 * 原本有一份 `tests/course-archive.spec.ts`，但它测的
 * `partitionCourses` / `shouldAutoArchive` 是**在测试文件里手抄的一份逻辑副本**
 * —— 源码里根本没有这两个函数（全仓 grep 零命中）。
 * 那种「测试」无论生产代码怎么改都不会红，是假覆盖。
 *
 * 现在测 [ShuakeArchive] 里的真实函数，生产代码（`ShuakeScreen.pendingCourses`、
 * `AppState.onShuakeChapters`）直接调用同一份实现。
 */
class CourseArchiveTest {

    private fun chapter(id: String, finished: Boolean) = ShuakeChapter(
        chapterId = id,
        title = "第 $id 章",
        index = id,
        unit = "1",
        finished = finished,
    )

    // ── 主线过滤 ─────────────────────────────────────────────

    @Test
    fun `三类都没标 全部在主线`() {
        assertTrue(ShuakeArchive.isPending("c1", emptySet(), emptySet()))
    }

    @Test
    fun `标了不用刷 不进主线`() {
        assertFalse(ShuakeArchive.isPending("c4", setOf("c4"), emptySet()))
    }

    @Test
    fun `已刷完 不进主线`() {
        assertFalse(ShuakeArchive.isPending("c3", emptySet(), setOf("c3")))
    }

    @Test
    fun `同时标了两类 仍不进主线`() {
        assertFalse(ShuakeArchive.isPending("c3", setOf("c3"), setOf("c3")))
    }

    @Test
    fun `别的课被标 不影响这门课`() {
        assertTrue(ShuakeArchive.isPending("c1", setOf("c4"), setOf("c3")))
    }

    @Test
    fun `课程 id 大小写敏感 不做模糊匹配`() {
        // 学习通 courseId 是纯数字，这里只保证不做归一化导致误判
        assertTrue(ShuakeArchive.isPending("C1", setOf("c1"), emptySet()))
    }

    // ── 自动归档判定 ─────────────────────────────────────────

    @Test
    fun `章节列表为空 不归档`() {
        // ⚠️ 这是最关键的一条：0 章节可能是解析失败，
        // 当成「刷完」会把课误归档，用户再也看不到它。
        assertFalse(ShuakeArchive.shouldAutoArchive(emptyList()))
    }

    @Test
    fun `有未完成章节 不归档`() {
        assertFalse(
            ShuakeArchive.shouldAutoArchive(
                listOf(chapter("1", true), chapter("2", false)),
            ),
        )
    }

    @Test
    fun `全部完成 归档`() {
        assertTrue(
            ShuakeArchive.shouldAutoArchive(
                listOf(chapter("1", true), chapter("2", true)),
            ),
        )
    }

    @Test
    fun `单章完成 归档`() {
        assertTrue(ShuakeArchive.shouldAutoArchive(listOf(chapter("1", true))))
    }

    @Test
    fun `单章未完成 不归档`() {
        assertFalse(ShuakeArchive.shouldAutoArchive(listOf(chapter("1", false))))
    }

    @Test
    fun `空列表与全未完成都返回 false 但原因不同`() {
        // 两条 false 路径不能合并成一条判断：
        // 空列表 → 什么都不做；全未完成 → 继续刷课。
        assertFalse(ShuakeArchive.shouldAutoArchive(emptyList()))
        assertFalse(ShuakeArchive.shouldAutoArchive(listOf(chapter("1", false))))
    }

    // ── 2026-12-22：并入「服务端剩余任务点 0」判据 ────────────

    @Test
    fun `服务端任务点已满 章节没全绿也归档`() {
        // 有非章节任务点 / 空节被过滤时，页头 109/109 但章节列表还有 false
        assertTrue(
            ShuakeArchive.shouldAutoArchive(
                listOf(chapter("1", true), chapter("2", false)),
                serverDone = 109,
                serverTotal = 109,
            ),
        )
    }

    @Test
    fun `服务端还剩任务点 章节全绿也不归档`() {
        assertFalse(
            ShuakeArchive.shouldAutoArchive(
                listOf(chapter("1", true), chapter("2", true)),
                serverDone = 87,
                serverTotal = 109,
            ),
        )
    }

    @Test
    fun `服务端没带字段 退回只看章节`() {
        assertTrue(
            ShuakeArchive.shouldAutoArchive(
                listOf(chapter("1", true)),
                serverDone = -1,
                serverTotal = -1,
            ),
        )
        assertFalse(
            ShuakeArchive.shouldAutoArchive(
                listOf(chapter("1", false)),
                serverDone = -1,
                serverTotal = -1,
            ),
        )
    }

    @Test
    fun `任务点 0 比 0 不算刷完 不归档`() {
        // 空课（0/0）走 emptyCourseIds 那条路，不能当成「已刷完」归档
        assertFalse(
            ShuakeArchive.shouldAutoArchive(
                listOf(chapter("1", false)),
                serverDone = 0,
                serverTotal = 0,
            ),
        )
    }

    @Test
    fun `章节列表为空 即使任务点满了也不归档`() {
        // 解析失败的保护优先于任务点判据
        assertFalse(
            ShuakeArchive.shouldAutoArchive(
                emptyList(),
                serverDone = 109,
                serverTotal = 109,
            ),
        )
    }

    @Test
    fun `服务端超额上报 也算已满`() {
        // pointsDone 偶尔会比 pointsTotal 大一位（服务端计数口径），不能因此不归档
        assertTrue(
            ShuakeArchive.shouldAutoArchive(
                listOf(chapter("1", false)),
                serverDone = 110,
                serverTotal = 109,
            ),
        )
    }
}
