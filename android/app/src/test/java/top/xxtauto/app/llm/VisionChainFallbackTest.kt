package top.xxtauto.app.llm

import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress

/**
 * **视觉链的端到端回归**（2026-12-16 建）。
 *
 * 用户反馈：图片题视觉链偶发 BadRequest，兜底出来的答案是垃圾选项
 * （实证过视觉兜底给出不存在的选项）。根因不是「模型挂了」，而是
 * **模型「答了」但答的是思考散文** —— 旧逻辑一拿到 `Ok` 就收工，
 * 再从散文里抓个字母当答案。
 *
 * 这里用本地 mock 厂商模拟三种真实形态，钉住三条口径：
 * 1. 首个模型只吐散文 → 必须**继续试链上下一个模型**，用正经 JSON 的答案；
 * 2. 整条链都只吐散文 → 标 `disputed`（预览页默认不勾），不许当成可靠答案；
 * 3. 答案字母不在选项范围内 → 判形状错误，不写进页面。
 */
class VisionChainFallbackTest {

    private lateinit var server: HttpServer
    private lateinit var client: LlmClient

    /** model → 该模型返回的 content。 */
    private val replies = mutableMapOf<String, String>()
    private val asked = mutableListOf<String>()

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val body = ex.requestBody.bufferedReader().readText()
            val model = try {
                JSONObject(body).optString("model")
            } catch (_: Exception) {
                ""
            }
            synchronized(asked) { asked.add(model) }
            val content = replies[model] ?: replies["*"] ?: ""
            val out = JSONObject()
                .put(
                    "choices",
                    JSONArray().put(
                        JSONObject().put(
                            "message",
                            JSONObject().put("content", content).put("role", "assistant"),
                        ),
                    ),
                )
                .put("usage", JSONObject().put("prompt_tokens", 10).put("completion_tokens", 5))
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

    /** 走智谱分支：`isZhipuEndpoint` 认 providerId，链上现在是 4v-flash → 4.1v-thinking（4.6v 因长期 429 已删）。 */
    private fun cfg() = LlmConfig(
        providerId = "zhipu",
        baseUrl = "http://127.0.0.1:${server.address.port}/v1",
        apiKey = "sk-test",
        model = "glm-4v-flash",
        timeoutMs = 5000,
        maxRetries = 0,
    )

    private fun imageQ() = SolveQuestion(
        qid = "1",
        type = "single",
        stem = "",
        options = listOf(
            SolveOption("A", "甲"),
            SolveOption("B", "乙"),
            SolveOption("C", "丙"),
            SolveOption("D", "丁"),
        ),
        score = 5.0,
        stemImageBase64 = "aGVsbG8=",
        stemImageMime = "image/png",
        stemImageBase64List = listOf("aGVsbG8="),
    )

    /** 思考散文：真实形态是一大段中文分析，中间夹着字母。 */
    private val prose = "用户需要转写图中的表格并选择答案。首先看列标题 V1、V2、V3，" +
        "行标题 X1、X2、X3。A 看起来像是对的，但 B 也说不好，再想想……（后面还有一大段推理）"

    @Test
    fun `首个模型只吐散文时继续试下一个模型`() {
        replies["glm-4v-flash"] = prose
        replies["glm-4.1v-thinking-flash"] = """{"transcription":"表格","answer":"B","confidence":"high"}"""
        val r = Solver.solve(client, cfg(), listOf(imageQ()))
        val d = r.drafts.first()
        assertEquals("实际 source=" + d.source + " answer=" + d.answer + " error=" + d.error + " asked=" + asked, "ai", d.source)
        assertEquals("实际 asked=" + asked + " error=" + d.error, "B", d.answer)
        assertNull("拿到正经 JSON 后不应被判为不可靠", d.disputed)
        assertTrue("应当问过第二个模型，实际=${asked}", asked.contains("glm-4.1v-thinking-flash"))
    }

    @Test
    fun `整条链都只吐散文时标成不可靠而不是当答案`() {
        replies["*"] = prose
        val r = Solver.solve(client, cfg(), listOf(imageQ()))
        val d = r.drafts.first()
        assertNotNull("散文里抓的字母必须标 disputed，实际 error=" + d.error + " source=" + d.source, d.disputed)
        assertEquals("low", d.confidence)
        assertTrue("提示里要说明是正文里抓的字母，实际=" + d.disputed + "", d.disputed!!.contains("正文"))
    }

    @Test
    fun `答案字母不在选项范围内要判死`() {
        replies["*"] = """{"transcription":"表格","answer":"E","confidence":"high"}"""
        val r = Solver.solve(client, cfg(), listOf(imageQ()))
        val d = r.drafts.first()
        assertEquals("实际 source=" + d.source + " error=" + d.error, "manual", d.source)
        assertTrue("应当报选项范围错误，实际=" + d.error + "", d.error!!.contains("不在本题选项里"))
    }
}
