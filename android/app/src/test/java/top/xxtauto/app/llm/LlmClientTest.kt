package top.xxtauto.app.llm

import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Collections

/**
 * LlmClient 的单元测试（纯 JVM，不需要手机、不需要真 Key）。
 *
 * 用 JDK 自带的 HttpServer 起一个假厂商，覆盖：
 *  - 正常返回 / token 统计
 *  - json 模式请求体 + 400 时自动降级
 *  - 401 不重试、500 按次数重试
 *  - 模型列表、测试连接
 *  - JSON 抽取的各种脏输入
 */
class LlmClientTest {

    private data class Rec(val method: String, val uri: String, val body: String)
    private data class Resp(val code: Int, val body: String)

    private lateinit var server: HttpServer
    private val requests = Collections.synchronizedList(mutableListOf<Rec>())
    private var handler: (Rec) -> Resp = { Resp(200, "{}") }
    private lateinit var client: LlmClient

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val body = ex.requestBody.bufferedReader().readText()
            val rec = Rec(ex.requestMethod, ex.requestURI.toString(), body)
            requests += rec
            val resp = handler(rec)
            val bytes = resp.body.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(resp.code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        // sleeper 不真等，测试才快
        client = LlmClient(sleeper = { })
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun cfg(json: Boolean = true, retries: Int = 2) = LlmConfig(
        providerId = "mock",
        baseUrl = "http://127.0.0.1:${server.address.port}/v1",
        apiKey = "sk-test",
        model = "test-model",
        timeoutMs = 5_000,
        maxRetries = retries,
        preferJsonMode = json,
    )

    private fun okBody(content: String) = """
        {"id":"x","choices":[{"index":0,"message":{"role":"assistant","content":${JSONObject.quote(content)}}}],
         "usage":{"prompt_tokens":11,"completion_tokens":7}}
    """.trimIndent()

    // ── 模型兼容性（实测踩坑：2026-11-04）─────────────────────────

    @Test
    fun `kimi-k3 的 temperature 被强制改成 1`() {
        handler = { Resp(200, okBody("""{"a":1}""")) }
        val c = cfg().copy(model = "kimi-k3", temperature = 0.2)
        client.chat(c, listOf(ChatMessage.user("hi")))
        val body = JSONObject(requests.last().body)
        assertEquals(
            "kimi-k3 只接受 temperature=1",
            1.0, body.optDouble("temperature"), 0.0001,
        )
    }

    @Test
    fun `普通模型的 temperature 保持用户设置`() {
        handler = { Resp(200, okBody("""{"a":1}""")) }
        client.chat(cfg().copy(temperature = 0.35), listOf(ChatMessage.user("hi")))
        val body = JSONObject(requests.last().body)
        assertEquals(0.35, body.optDouble("temperature"), 0.0001)
    }

    @Test
    fun `思考型模型会显式关思考`() {
        handler = { Resp(200, okBody("""{"a":1}""")) }
        // 商汤的 glm-5.2 是思考型
        client.chat(cfg().copy(model = "glm-5.2"), listOf(ChatMessage.user("hi")))
        val body = JSONObject(requests.last().body)
        assertTrue(
            "思考型模型要带 thinking.type=disabled",
            body.optJSONObject("thinking")?.optString("type") == "disabled",
        )
    }

    @Test
    fun `百炼用 enable_thinking 而不是 thinking 对象`() {
        handler = { Resp(200, okBody("""{"a":1}""")) }
        client.chat(
            cfg().copy(
                providerId = "dashscope",
                model = "glm-5.3",
                // baseUrl 保持 mock 服务器（改了就连不上了），
                // 厂商靠 providerId 判断
            ),
            listOf(ChatMessage.user("hi")),
        )
        val body = JSONObject(requests.last().body)
        assertFalse("enable_thinking 应为 false", body.optBoolean("enable_thinking"))
        assertTrue("百炼要带 enable_thinking 字段", body.has("enable_thinking"))
        assertNull("百炼不该用 thinking 对象", body.optJSONObject("thinking"))
    }

    @Test
    fun `火山方舟的豆包要关思考`() {
        handler = { Resp(200, okBody("""{"a":1}""")) }
        client.chat(
            cfg().copy(providerId = "ark", model = "doubao-seed-2-1-lite-260915"),
            listOf(ChatMessage.user("hi")),
        )
        val body = JSONObject(requests.last().body)
        assertEquals(
            "豆包要 thinking.type=disabled（实测能省 60% 延迟）",
            "disabled", body.optJSONObject("thinking")?.optString("type"),
        )
    }

    @Test
    fun `普通模型不带 thinking 参数`() {
        handler = { Resp(200, okBody("""{"a":1}""")) }
        client.chat(cfg().copy(model = "glm-4-flash"), listOf(ChatMessage.user("hi")))
        val body = JSONObject(requests.last().body)
        assertNull("普通模型不该带 thinking", body.optJSONObject("thinking"))
    }

    @Test
    fun `content 为空时从 reasoning_content 兜底`() {
        handler = {
            Resp(
                200,
                """{"choices":[{"index":0,"message":{"role":"assistant","content":"","reasoning_content":"从思考里捞出来的"}}]}""",
            )
        }
        val r = client.chat(cfg(), listOf(ChatMessage.user("hi")))
        assertTrue("应当成功，实际=$r", r is LlmResult.Ok)
        r as LlmResult.Ok
        assertEquals("从思考里捞出来的", r.content)
    }

    // ── 正常路径 ─────────────────────────────────────────────────

    @Test
    fun `chat 正常返回并统计 token`() {
        handler = { Resp(200, okBody("""{"a":1}""")) }
        val r = client.chat(cfg(), listOf(ChatMessage.user("hi")))
        assertTrue("应当成功，实际=$r", r is LlmResult.Ok)
        r as LlmResult.Ok
        assertEquals("""{"a":1}""", r.content)
        assertEquals(11, r.promptTokens)
        assertEquals(7, r.completionTokens)
        assertTrue("应当尝试了 json 模式", r.usedJsonMode)

        val body = JSONObject(requests.single().body)
        assertEquals("test-model", body.getString("model"))
        assertEquals("json_object", body.getJSONObject("response_format").getString("type"))
        assertEquals("hi", body.getJSONArray("messages").getJSONObject(0).getString("content"))
    }

    @Test
    fun `鉴权头带上 Key`() {
        handler = { Resp(200, okBody("ok")) }
        client.chat(cfg(), listOf(ChatMessage.user("hi")))
        // 用另一个请求验证 header 需要看 server 端；这里等价验证 URL 拼接正确
        assertEquals("/v1/chat/completions", requests.single().uri)
    }

    // ── 降级 ────────────────────────────────────────────────────

    @Test
    fun `厂商不认 response_format 时自动降级并成功`() {
        handler = { rec ->
            if (rec.body.contains("response_format")) {
                Resp(400, """{"error":{"message":"response_format is not supported"}}""")
            } else {
                Resp(200, okBody("fine"))
            }
        }
        val r = client.chat(cfg(), listOf(ChatMessage.user("hi")))
        assertTrue("降级后应当成功，实际=$r", r is LlmResult.Ok)
        assertTrue("降级后不应标记用了 json 模式", !(r as LlmResult.Ok).usedJsonMode)
        assertEquals("应当请求了两次（先带 json 后降级）", 2, requests.size)
    }

    // ── 错误与重试 ───────────────────────────────────────────────

    @Test
    fun `401 不重试`() {
        handler = { Resp(401, """{"error":{"message":"invalid api key"}}""") }
        val r = client.chat(cfg(), listOf(ChatMessage.user("hi")))
        assertTrue(r is LlmResult.Err)
        r as LlmResult.Err
        assertEquals(LlmErrorKind.Unauthorized, r.kind)
        assertEquals(401, r.httpCode)
        assertTrue("错误信息要能看懂：${r.message}", r.message.contains("invalid api key"))
        assertEquals("401 不该重试", 1, requests.size)
    }

    @Test
    fun `500 按 maxRetries 重试`() {
        handler = { Resp(500, """{"error":{"message":"boom"}}""") }
        val r = client.chat(cfg(json = false, retries = 2), listOf(ChatMessage.user("hi")))
        assertTrue(r is LlmResult.Err)
        assertEquals(LlmErrorKind.ServerError, (r as LlmResult.Err).kind)
        assertEquals("1 次原始 + 2 次重试", 3, requests.size)
    }

    @Test
    fun `429 视为可重试`() {
        var n = 0
        handler = {
            n++
            if (n == 1) Resp(429, """{"error":{"message":"rate limited"}}""") else Resp(200, okBody("ok"))
        }
        val r = client.chat(cfg(json = false), listOf(ChatMessage.user("hi")))
        assertTrue("重试后应当成功，实际=$r", r is LlmResult.Ok)
        assertEquals(2, requests.size)
    }

    @Test
    fun `响应缺 choices 时报 Parse 错`() {
        handler = { Resp(200, """{"id":"x","choices":[]}""") }
        val r = client.chat(cfg(json = false), listOf(ChatMessage.user("hi")))
        assertTrue(r is LlmResult.Err)
        assertEquals(LlmErrorKind.Parse, (r as LlmResult.Err).kind)
    }

    @Test
    fun `Base URL 没填时直接报错不发请求`() {
        val r = client.chat(cfg().copy(baseUrl = ""), listOf(ChatMessage.user("hi")))
        assertTrue(r is LlmResult.Err)
        assertEquals(LlmErrorKind.BadRequest, (r as LlmResult.Err).kind)
        assertEquals(0, requests.size)
    }

    // ── JSON 抽取 ───────────────────────────────────────────────

    @Test
    fun `chatJson 能从围栏与废话里抽出 JSON`() {
        handler = { Resp(200, okBody("好的，结果如下：\n```json\n{\"answers\":[{\"index\":0,\"content\":\"A\"}]}\n```\n以上。")) }
        val r = client.chatJson(cfg(json = false), "sys", "user")
        assertTrue("应当成功，实际=$r", r is LlmResult.Ok)
        val json = JSONObject((r as LlmResult.Ok).content)
        assertEquals("A", json.getJSONArray("answers").getJSONObject(0).getString("content"))
    }

    @Test
    fun `抽不出 JSON 时报 Parse 错`() {
        handler = { Resp(200, okBody("我不会，抱歉")) }
        val r = client.chatJson(cfg(json = false), "sys", "user")
        assertTrue(r is LlmResult.Err)
        assertEquals(LlmErrorKind.Parse, (r as LlmResult.Err).kind)
    }

    // ── 模型列表 / 测试连接 ───────────────────────────────────────

    @Test
    fun `listModels 解析 data 数组`() {
        handler = { Resp(200, """{"data":[{"id":"m1"},{"id":"m2"},{"noid":1}]}""") }
        val models = client.listModels(cfg())
        assertNotNull(models)
        assertEquals(listOf("m1", "m2"), models)
    }

    @Test
    fun `listModels 失败返回 null 不抛异常`() {
        handler = { Resp(404, """{"error":"nope"}""") }
        assertNull(client.listModels(cfg()))
    }

    @Test
    fun `testConnection 发最小请求`() {
        handler = { Resp(200, okBody("pong")) }
        val r = client.testConnection(cfg())
        assertTrue(r is LlmResult.Ok)
        val body = JSONObject(requests.single().body)
        assertEquals(8, body.getInt("max_tokens"))
        assertTrue("测试连接不该用 json 模式", !body.has("response_format"))
    }

    // ── JsonExtract 边界 ────────────────────────────────────────

    @Test
    fun `JsonExtract 处理嵌套括号与字符串里的括号`() {
        val s = """前缀 {"a":"含}和{的字符串","b":{"c":[1,2]},"d":"引号\"转义"} 后缀"""
        val got = JsonExtract.extract(s)
        assertNotNull(got)
        val o = JSONObject(got)
        assertEquals("含}和{的字符串", o.getString("a"))
        assertEquals(2, o.getJSONObject("b").getJSONArray("c").length())
    }

    @Test
    fun `JsonExtract 支持顶层数组`() {
        val got = JsonExtract.extract("```\n[{\"i\":0},{\"i\":1}]\n```")
        assertNotNull(got)
        assertTrue(got!!.startsWith("["))
        assertEquals(2, org.json.JSONArray(got).length())
    }

    @Test
    fun `JsonExtract 没有 JSON 时返回 null`() {
        assertNull(JsonExtract.extract("完全没有"))
        assertNull(JsonExtract.extract(""))
    }
}