package top.xxtauto.app.llm

import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress

/**
 * Solver 的单元测试（纯 JVM + 本地 mock 厂商）。
 *
 * 覆盖：正常作答、JSON 解析失败、模型漏题、答案形态校验（单选多个/判断非法/填空个数不对）。
 */
class SolverTest {

    private lateinit var server: HttpServer
    private var reply: String = """{"answers":[]}"""
    private lateinit var client: LlmClient

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val body = ex.requestBody.bufferedReader().readText()
            // 把请求里的题目也存下来，方便断言 prompt 构造
            lastRequestBody = body
            val out = JSONObject()
                .put(
                    "choices",
                    org.json.JSONArray().put(
                        JSONObject().put(
                            "message",
                            JSONObject().put("content", reply).put("role", "assistant"),
                        ),
                    ),
                )
                .put("usage", JSONObject().put("prompt_tokens", 20).put("completion_tokens", 9))
            val bytes = out.toString().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        client = LlmClient(sleeper = { })
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private var lastRequestBody: String = ""

    private fun cfg() = LlmConfig(
        providerId = "mock",
        baseUrl = "http://127.0.0.1:${server.address.port}/v1",
        apiKey = "sk-test",
        model = "mock-model",
        timeoutMs = 5000,
        maxRetries = 0,
    )

    private val singleQ = SolveQuestion(
        qid = "405691362",
        type = "single",
        stem = "以下( )协议用来将电子邮件下载到客户机。",
        options = listOf(
            SolveOption("A", "SMTP"),
            SolveOption("B", "IMAP4"),
            SolveOption("C", "POP3"),
            SolveOption("D", "MIME"),
        ),
        score = 11.1,
    )

    @Test
    fun `正常作答产出 ai 草稿`() {
        reply = """{"answers":[{"qid":"405691362","answer":"SMTP","reason":"SMTP 用于下载邮件","confidence":"high"}]}"""
        val r = Solver.solve(client, cfg(), listOf(singleQ))
        assertTrue("应当成功，实际=$r", r.complete)
        assertEquals(1, r.drafts.size)
        val d = r.drafts.first()
        assertEquals("ai", d.source)
        assertEquals("SMTP", d.answer)
        assertEquals("high", d.confidence)
        assertEquals("SMTP 用于下载邮件", d.reason)
        assertEquals(20, r.promptTokens)
        assertEquals(9, r.completionTokens)
    }

    @Test
    fun `prompt 里带上了题干与选项`() {
        reply = """{"answers":[{"qid":"405691362","answer":"SMTP","confidence":"high"}]}"""
        Solver.solve(client, cfg(), listOf(singleQ))
        val sent = JSONObject(lastRequestBody)
        val userMsg = sent.getJSONArray("messages").getJSONObject(1).getString("content")
        assertTrue("要含题干：$userMsg", userMsg.contains("电子邮件下载到客户机"))
        assertTrue("要含选项：$userMsg", userMsg.contains("A=SMTP"))
        assertTrue("要含 qid：$userMsg", userMsg.contains("405691362"))
    }

    @Test
    fun `模型漏掉的题标人工`() {
        reply = """{"answers":[]}"""
        val r = Solver.solve(client, cfg(), listOf(singleQ))
        assertFalse(r.complete)
        assertEquals("manual", r.drafts.first().source)
        assertEquals("模型没返回这题", r.drafts.first().error)
    }

    @Test
    fun `JSON 坏掉时全部标人工且不崩`() {
        reply = "这不是 JSON"
        val r = Solver.solve(client, cfg(), listOf(singleQ))
        assertFalse(r.complete)
        assertEquals("manual", r.drafts.first().source)
        assertTrue(r.error!!.contains("解析失败"))
    }

    @Test
    fun `单选给了多个答案 → 标人工`() {
        reply = """{"answers":[{"qid":"405691362","answer":"SMTP、POP3","confidence":"high"}]}"""
        val r = Solver.solve(client, cfg(), listOf(singleQ))
        assertFalse(r.complete)
        assertEquals("manual", r.drafts.first().source)
        assertEquals("单选题却给了多个答案", r.drafts.first().error)
    }

    @Test
    fun `判断题答案非法 → 标人工`() {
        val jq = SolveQuestion("406685407", "judge", "题干", listOf(SolveOption("true", "对"), SolveOption("false", "错")))
        reply = """{"answers":[{"qid":"406685407","answer":"也许","confidence":"high"}]}"""
        val r = Solver.solve(client, cfg(), listOf(jq))
        assertFalse(r.complete)
        assertTrue(r.drafts.first().error!!.contains("对"))
    }

    @Test
    fun `判断题答对错都接受`() {
        val jq = SolveQuestion("406685407", "judge", "题干", listOf(SolveOption("true", "对"), SolveOption("false", "错")))
        reply = """{"answers":[{"qid":"406685407","answer":"对","confidence":"high"}]}"""
        val r = Solver.solve(client, cfg(), listOf(jq))
        assertTrue(r.complete)
        assertEquals("ai", r.drafts.first().source)
    }

    @Test
    fun `填空题空数不够 → 仍然通过（有多少填多少）`() {
        // ⚠️ 2026-11-04 改：之前"空数不够"会**整题标人工** → 填空题全空。
        //    现在放宽：缺的那个空留空，其余照样提交。
        val bq = SolveQuestion("405690105", "blank", "ftp 命令的格式如下:____。", emptyList(), blanks = 3)
        reply = """{"answers":[{"qid":"405690105","answer":"a|b","confidence":"high"}]}"""
        val r = Solver.solve(client, cfg(), listOf(bq))
        assertTrue("空数不够不该判死：${r.drafts.first().error}", r.complete)
        assertEquals("a|b", r.drafts.first().answer)
    }

    @Test
    fun `填空题一个都没填 → 标人工`() {
        val bq = SolveQuestion("405690105", "blank", "ftp 命令的格式如下:____。", emptyList(), blanks = 2)
        reply = """{"answers":[{"qid":"405690105","answer":"","confidence":"high"}]}"""
        val r = Solver.solve(client, cfg(), listOf(bq))
        assertFalse(r.complete)
    }

    @Test
    fun `填空题空数正确 → 通过`() {
        val bq = SolveQuestion("405690105", "blank", "ftp 命令的格式如下:____。", emptyList(), blanks = 2)
        reply = """{"answers":[{"qid":"405690105","answer":"a|b","confidence":"medium"}]}"""
        val r = Solver.solve(client, cfg(), listOf(bq))
        assertTrue(r.complete)
        assertEquals("medium", r.drafts.first().confidence)
    }

    @Test
    fun `填空题 prompt 里写清了要填几个空`() {
        val bq = SolveQuestion("405690105", "blank", "ftp 命令的格式如下:____。", emptyList(), blanks = 2)
        val p = Solver.buildUserPrompt(listOf(bq))
        assertTrue("prompt 要写明空数：$p", p.contains("2 空"))
        assertTrue("prompt 要说明用 | 分隔：$p", p.contains("|"))
    }

    @Test
    fun `多选只给一个 → 标人工`() {
        val mq = SolveQuestion(
            "q2", "multiple", "题干",
            listOf(SolveOption("A", "x"), SolveOption("B", "y"), SolveOption("C", "z")),
        )
        reply = """{"answers":[{"qid":"q2","answer":"A","confidence":"high"}]}"""
        val r = Solver.solve(client, cfg(), listOf(mq))
        assertFalse(r.complete)
        assertTrue(r.drafts.first().error!!.contains("多选题"))
    }

    @Test
    fun `置信度非法值降级为 medium`() {
        reply = """{"answers":[{"qid":"405691362","answer":"SMTP","confidence":"very-high"}]}"""
        val r = Solver.solve(client, cfg(), listOf(singleQ))
        assertEquals("medium", r.drafts.first().confidence)
    }

    @Test
    fun `中文置信度能归一化`() {
        // ⚠️ 实测商汤 `sensenova-6.8-flash` 返回的是中文
        assertEquals("high", Solver.normalizeConfidence("很有把握"))
        assertEquals("high", Solver.normalizeConfidence("HIGH"))
        assertEquals("medium", Solver.normalizeConfidence("不太确定"))
        assertEquals("medium", Solver.normalizeConfidence("一般"))
        assertEquals("low", Solver.normalizeConfidence("很不确定"))
        assertEquals("medium", Solver.normalizeConfidence(""))
        assertEquals("medium", Solver.normalizeConfidence("胡说八道"))
    }

    @Test
    fun `中文置信度 high 的题会被勾上`() {
        reply = """{"answers":[{"qid":"405691362","answer":"SMTP","confidence":"很有把握"}]}"""
        val r = Solver.solve(client, cfg(), listOf(singleQ))
        assertEquals("high", r.drafts.first().confidence)
    }

    @Test
    fun `支持顶层数组形式`() {
        reply = """[{"qid":"405691362","answer":"SMTP","confidence":"high"}]"""
        val r = Solver.solve(client, cfg(), listOf(singleQ))
        assertTrue(r.complete)
        assertEquals("SMTP", r.drafts.first().answer)
    }

    @Test
    fun `空题目列表直接返回`() {
        val r = Solver.solve(client, cfg(), emptyList())
        assertTrue(r.complete)
        assertEquals(0, r.drafts.size)
    }
}