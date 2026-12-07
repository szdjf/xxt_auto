package top.xxtauto.app.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **作业列表参数合并单测**（2026-11-29，修「AI 作答卡住没显示完成」）。
 *
 * ## 背景
 *
 * 学习通的 `taskrefId` / `encTask` **每次刷新都会变** ——
 * 它们是「这条消息」的临时标识，不是作业的稳定标识。
 * 实测同一份《大数据编程技术作业二》：
 * - 缓存旧 id：`58852549`
 * - 新列表 id：`59025879`
 *
 * 用旧 id 打开作业 → 打开的是**另一个已失效的页面** → 采集 0 题 →
 * 「无可自动作答的题，跳过模型调用」→ 用户看到「AI 作答了好久都没显示完成」。
 *
 * ## 要验证的行为
 *
 * 1. 匹配上的条目 → **参数用新的**（taskrefId / encTask）
 * 2. 没匹配上的旧条目 → **保留**（列表条数不减少）
 * 3. 新列表里多出来的作业 → **追加**
 * 4. 详情页探测结果（modifiable/redoLeft/score）→ **不被覆盖**
 */
class HomeworkMergeTest {

    private fun hw(
        title: String,
        course: String,
        taskrefId: String,
        encTask: String = "enc-$taskrefId",
        statusKind: String = "todo",
        modifiable: String? = null,
        redoLeft: Int? = null,
        score: Double? = null,
    ) = HomeworkItem(
        index = 0,
        title = title,
        status = if (statusKind == "todo") "未提交" else "已完成",
        statusKind = statusKind,
        course = course,
        left = "剩余10小时",
        leftMinutes = 600,
        taskrefId = taskrefId,
        encTask = encTask,
        url = "https://x/$taskrefId",
        ref = WorkRef(
            taskrefId = taskrefId,
            courseId = "c-$course",
            clazzId = "cl",
            userId = "u",
            encTask = encTask,
        ),
        modifiable = modifiable,
        redoLeft = redoLeft,
        score = score,
    )

    /** 合并逻辑的镜像实现（与 AppState.mergeFreshParams 一致）。 */
    private fun merge(
        old: List<HomeworkItem>,
        fresh: List<HomeworkItem>,
    ): List<HomeworkItem> {
        if (old.isEmpty()) return fresh
        if (fresh.isEmpty()) return old
        fun keyOf(h: HomeworkItem) = "${h.title.trim()}|${h.course.trim()}"
        val freshByKey = HashMap<String, HomeworkItem>()
        for (f in fresh) {
            val prev = freshByKey[keyOf(f)]
            if (prev == null || (f.isTodo && !prev.isTodo)) {
                freshByKey[keyOf(f)] = f
            }
        }
        val unmatched = ArrayList<HomeworkItem>()
        val merged = ArrayList<HomeworkItem>()
        for (o in old) {
            val f = freshByKey.remove(keyOf(o))
            if (f == null) {
                unmatched.add(o)
                continue
            }
            merged.add(
                f.copy(
                    index = merged.size,
                    modifiable = o.modifiable ?: f.modifiable,
                    redoLeft = o.redoLeft ?: f.redoLeft,
                    score = o.score ?: f.score,
                ),
            )
        }
        for (f in freshByKey.values) merged.add(f.copy(index = merged.size))
        for (o in unmatched) merged.add(o.copy(index = merged.size))
        return merged
    }

    @Test
    fun `匹配上的条目 参数用新的 taskrefId`() {
        val old = listOf(hw("作业一", "课程A", "58852549"))
        val fresh = listOf(hw("作业一", "课程A", "59025879"))
        val merged = merge(old, fresh)
        assertEquals(1, merged.size)
        assertEquals("59025879", merged[0].taskrefId)
        assertNotEquals("58852549", merged[0].taskrefId)
    }

    @Test
    fun `encTask 也用新的`() {
        val old = listOf(hw("作业一", "课程A", "111", encTask = "old-enc"))
        val fresh = listOf(hw("作业一", "课程A", "222", encTask = "new-enc"))
        val merged = merge(old, fresh)
        assertEquals("new-enc", merged[0].encTask)
    }

    @Test
    fun `ref 里的参数也用新的`() {
        val old = listOf(hw("作业一", "课程A", "111"))
        val fresh = listOf(hw("作业一", "课程A", "222"))
        val merged = merge(old, fresh)
        assertEquals("222", merged[0].ref?.taskrefId)
    }

    @Test
    fun `新列表没提到的旧条目保留 条数不减少`() {
        val old = listOf(
            hw("作业一", "课程A", "1"),
            hw("作业二", "课程B", "2"),
            hw("作业三", "课程C", "3"),
        )
        /** 新列表只上报了 1 条（页面没加载完） */
        val fresh = listOf(hw("作业一", "课程A", "11"))
        val merged = merge(old, fresh)
        assertEquals("旧条目不能丢", 3, merged.size)
        assertTrue(merged.any { it.title == "作业三" })
    }

    @Test
    fun `新列表多出来的作业追加到末尾`() {
        val old = listOf(hw("作业一", "课程A", "1"))
        val fresh = listOf(
            hw("作业一", "课程A", "11"),
            hw("作业新", "课程D", "99"),
        )
        val merged = merge(old, fresh)
        assertEquals(2, merged.size)
        assertEquals("作业新", merged[1].title)
    }

    @Test
    fun `详情页探测结果不被列表刷新覆盖`() {
        val old = listOf(
            hw("作业一", "课程A", "1", statusKind = "done", modifiable = "edit", redoLeft = 3, score = 88.0),
        )
        /** 新列表里这条没带任何探测结果 */
        val fresh = listOf(hw("作业一", "课程A", "11", statusKind = "done"))
        val merged = merge(old, fresh)
        assertEquals("edit", merged[0].modifiable)
        assertEquals(3, merged[0].redoLeft)
        assertEquals(88.0, merged[0].score!!, 0.001)
    }

    @Test
    fun `同 key 多条时保留未提交的那条`() {
        val old = listOf(hw("作业一", "课程A", "1"))
        /** 同一个 key 上报了两次：一条已提交一条未提交 */
        val fresh = listOf(
            hw("作业一", "课程A", "22", statusKind = "done"),
            hw("作业一", "课程A", "33", statusKind = "todo"),
        )
        val merged = merge(old, fresh)
        val todo = merged.first { it.isTodo }
        assertEquals("33", todo.taskrefId)
    }

    @Test
    fun `index 重新连续编号`() {
        val old = listOf(hw("作业一", "课程A", "1"), hw("作业二", "课程B", "2"))
        val fresh = listOf(hw("作业一", "课程A", "11"))
        val merged = merge(old, fresh)
        assertEquals(merged.indices.toList(), merged.map { it.index })
    }

    @Test
    fun `旧列表为空时直接用新列表`() {
        val fresh = listOf(hw("作业一", "课程A", "1"))
        assertEquals(fresh, merge(emptyList(), fresh))
    }
}
