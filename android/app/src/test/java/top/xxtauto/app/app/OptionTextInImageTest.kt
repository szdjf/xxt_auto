package top.xxtauto.app.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **「选项内容在图里」判定单测**（2026-11-29）。
 *
 * ## 用户反馈
 *
 * 「手机现在这个页面还有个问题，选择题选项没有显示，只显示 AB... 字母，没有内容」
 *
 * ## 根因（真机证据）
 *
 * 采集诊断（logcat）：
 * ```
 * [paper] [collectOpts] index=0 qid=215435174 选项数=2 {值=A 文本=""} {值=B 文本="B"}
 * [paper] [collect] index=0 qid=215435174 type=0 stemLen=0 imgs=3 hasImage=true
 * ```
 *
 * 活 DOM（WebView CDP 取）：
 * ```
 * { "v": "A", "cls": "choose check", "aria": "选项A.",
 *   "own": "A", "centerSpan": "", "p": "" }
 * ```
 *
 * ⇒ 题干和选项内容**全在图片里**，DOM 只有 `<label>A.</label>` 占位。
 * 不是解析失败，是页面本来就没有文字。
 */
class OptionTextInImageTest {

    @Test
    fun `空文本 判定为在图里`() {
        // 实测：index=0 的 {值=A 文本=""}
        assertTrue(optionTextLivesInImage("", "A"))
        assertTrue(optionTextLivesInImage("   ", "A"))
    }

    @Test
    fun `裸字母 判定为在图里`() {
        // 实测：{值=A 文本="A"}
        assertTrue(optionTextLivesInImage("A", "A"))
        assertTrue(optionTextLivesInImage("b", "B"))
        assertTrue(optionTextLivesInImage(" A ", "A"))
    }

    @Test
    fun `真实选项文本 判定为不在图里`() {
        assertFalse(optionTextLivesInImage("SMTP", "A"))
        assertFalse(optionTextLivesInImage("正确", "A"))
        // 长度 ≤2 但不等于 value → 也是真实文本
        assertFalse(optionTextLivesInImage("对", "A"))
        // 长文本但首尾有空格
        assertFalse(optionTextLivesInImage("  yes  ", "A"))
    }

    @Test
    fun `判断题 true false 也走同一套规则`() {
        // 判断题 value 是 true/false
        assertTrue(optionTextLivesInImage("", "true"))
        assertFalse(optionTextLivesInImage("正确", "true"))
        // ⚠️ "true" 是 4 个字符，**不满足**「长度 ≤ 2」→
        //    不会被判成裸字母。这是对的：判断题的选项文本就是「正确/错误」，
        //    长度普遍 > 2，靠「≤2 且等于 value」这条不会误伤。
        assertFalse(optionTextLivesInImage("true", "true"))
        // 短选项值（如某些题用 A/B 表示判断）仍按同一规则走
        assertTrue(optionTextLivesInImage("A", "A"))
    }

    @Test
    fun `全部选项都在图里 才算这道题在图里`() {
        // 实测形态 1：A 空、B 裸字母
        assertTrue(allOptionsLiveInImage(listOf("" to "A", "B" to "B")))
        // 实测形态 2：全是裸字母
        assertTrue(
            allOptionsLiveInImage(
                listOf("A" to "A", "B" to "B", "C" to "C", "D" to "D"),
            ),
        )
    }

    @Test
    fun `只要有一个真实文本 就不算在图里`() {
        // 混合情况：有一个选项有文字 → 页面是有文字的，不该提示
        assertFalse(allOptionsLiveInImage(listOf("" to "A", "SMTP" to "B")))
    }

    @Test
    fun `没有选项 不算在图里`() {
        assertFalse(allOptionsLiveInImage(emptyList()))
    }
}
