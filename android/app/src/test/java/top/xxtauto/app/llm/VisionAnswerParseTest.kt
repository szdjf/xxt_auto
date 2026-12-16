package top.xxtauto.app.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 图片题「答案解析 / 选项范围」的回归测试（2026-12-16 建）。
 *
 * ## 为什么要有这组测试
 *
 * 用户反馈「图片题视觉链偶发 BadRequest，兜底出来的答案可能是垃圾选项」。
 * 排查发现是**静默失败**：模型把正文写进 `reasoning_content`，或者
 * 把思考过程混进 `content`，旧逻辑从一长段散文里抓第一个 A~H 当答案，
 * 于是「答案」其实是随便一个字母，还被当成 AI 答案默认勾选、直接交卷。
 *
 * 这类 bug 在真机上肉眼看不出（界面上就是一个正常的选项字母），
 * 只能靠单测把口径钉住。
 */
class VisionAnswerParseTest {

    private fun q(type: String, vararg opts: String) = SolveQuestion(
        qid = "q1",
        type = type,
        stem = "题干",
        options = opts.map { SolveOption(it, "选项$it") },
        score = 10.0,
    )

    // ── parseAnswerEx：JSON 才算「正经答案」 ─────────────────────

    @Test
    fun `标准 JSON 答案算可信`() {
        val p = Solver.parseAnswerEx("""{"qid":"q1","answer":"B","confidence":"high"}""", "single")
        assertEquals("B", p.answer)
        assertTrue("JSON 里取的答案应当 fromJson=true", p.fromJson)
    }

    @Test
    fun `短回复里的字母算可信`() {
        assertEquals("A", Solver.parseAnswerEx("A", "single").answer)
        assertTrue(Solver.parseAnswerEx("答案是 A", "single").fromJson)
        assertTrue(Solver.parseAnswerEx("选B", "single").fromJson)
    }

    @Test
    fun `长散文里抓到的字母必须标成不可靠`() {
        /**
         * 这就是商汤 6.8-flash / glm-4.1v-thinking-flash 的真实形态：
         * 整段思考过程当正文返回，里面夹着 A、V1、X2 这类字符。
         */
        val prose = "用户需要把图中的表格逐字转写出来。首先看表格结构，" +
            "列标题是 V1、V2、V3，行标题是 X1、X2、X3，A 选项看起来是…（此处省略一堆分析）"
        val p = Solver.parseAnswerEx(prose, "single")
        assertFalse("长正文里抓的字母不能当成可靠答案", p.fromJson)
    }

    @Test
    fun `剥掉 think 标签后再取答案`() {
        val raw = """<think>这题选项 A 和 B 都像，再想想…</think>{"answer":"C"}"""
        val p = Solver.parseAnswerEx(raw, "single")
        assertEquals("C", p.answer)
        assertTrue(p.fromJson)
    }

    @Test
    fun `只有一段没闭合的思考时视为没答案`() {
        val raw = "<think>用户需要转写图中的表格，首先看表头是 V1 V2 V3，然后"
        assertEquals("", Solver.stripThink(raw))
        assertEquals("", Solver.parseAnswerEx(raw, "single").answer)
    }

    // ── checkShape：字母必须真的在选项里 ─────────────────────────

    @Test
    fun `字母超出选项范围要判死`() {
        val bad = Solver.checkShape(q("single", "A", "B", "C", "D"), "E")
        assertNotNull("E 不在 A~D 里，必须判为形状错误", bad)
        assertTrue(bad!!.contains("不在本题选项里"))
    }

    @Test
    fun `字母在选项范围内放行`() {
        assertNull(Solver.checkShape(q("single", "A", "B", "C", "D"), "C"))
    }

    @Test
    fun `多选里混进不存在的字母要判死`() {
        val bad = Solver.checkShape(q("multiple", "A", "B", "C"), "ABF")
        assertNotNull(bad)
    }

    @Test
    fun `没采到选项时不误杀`() {
        assertNull(Solver.checkShape(q("single"), "E"))
    }
}
