package top.xxtauto.app.llm

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * **真模型**的集成测试（需要 `E:\jobfeed\.env` 里的 Key；没有就跳过）。
 *
 * 为什么要有这个：之前所有验证都对着 mock 厂商，而 mock 的返回格式是我们自己写的
 * —— 那是**循环验证**。真模型可能：
 *   - 用 ```json 围栏包裹；
 *   - 单选直接给**字母**（"C"）而不是选项文本；
 *   - 多选用**半角逗号**分隔（"A,B,D"）；
 *   - 判断给 true/false 或 对/错。
 *
 * 2026-11-04 用智谱 GLM-4-Flash 实测：4 种题型的编码全部成功。
 *
 * 跑法： cd E:\xxt_auto\android && .\gradlew.bat testDebugUnitTest --tests "*RealLlmIntegrationTest*"
 */
class RealLlmIntegrationTest {

    private fun envKey(name: String): String? {
        val f = File("E:/jobfeed/.env")
        if (!f.exists()) return null
        return f.readLines()
            .firstOrNull { it.trim().startsWith("$name=") }
            ?.substringAfter("=")
            ?.trim()
            ?.removeSurrounding("\"")
            ?.takeIf { it.isNotBlank() }
    }

    /** 真模型用的题目（来自学习通实测）。 */
    private val questions = listOf(
        SolveQuestion(
            "405691362", "single",
            "以下( )协议用来将电子邮件下载到客户机。",
            listOf(
                SolveOption("A", "SMTP"),
                SolveOption("B", "IMAP4"),
                SolveOption("C", "POP3"),
                SolveOption("D", "MIME"),
            ),
            score = 11.1,
        ),
        SolveQuestion(
            "405691368", "multiple",
            "Linux 下可用哪些 MTA 服务器( )",
            listOf(
                SolveOption("A", "Postfix"),
                SolveOption("B", "qmail"),
                SolveOption("C", "imap"),
                SolveOption("D", "sendmail"),
            ),
            score = 11.1,
        ),
        SolveQuestion(
            "406685407", "judge",
            "判断：TCP/IP 是 OSI 参考模型的第七层协议栈。",
            listOf(SolveOption("true", "对"), SolveOption("false", "错")),
            score = 20.0,
        ),
    )

    @Test
    fun `真模型能产出可编码的答案`() {
        // 优先测**商汤**（免费且准确率最高：sensenova-6.8-flash 实测 89%）
        val snKey = envKey("SENSENOVA_API_KEY")
        val glmKey = envKey("GLM_API_KEY")
        val (key, base, model) = when {
            snKey != null -> Triple(
                snKey, "https://token.sensenova.cn/v1", "sensenova-6.8-flash",
            )

            glmKey != null -> Triple(
                glmKey, "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash",
            )

            else -> {
                assumeTrue("没有 SENSENOVA_API_KEY / GLM_API_KEY，跳过真模型集成测试", false)
                return
            }
        }

        val cfg = LlmConfig(
            providerId = "real",
            baseUrl = base,
            apiKey = key,
            model = model,
            temperature = 0.2,
            timeoutMs = 90_000,
            maxRetries = 2,
        )

        val client = LlmClient()
        val outcome = Solver.solve(client, cfg, questions)

        assertTrue(
            "真模型调用失败：${outcome.error}",
            outcome.error == null,
        )
        assertEquals("应拿到 3 道题的草稿", 3, outcome.drafts.size)

        // 每题都应能编码成页面值
        val encoded = outcome.drafts.map { d ->
            val q = questions.first { it.qid == d.qid }
            encodeForPage(q, d.answer)
        }
        assertTrue("至少要有 2 题能编码成功，实际=$encoded", encoded.count { it != null } >= 2)

        println("=== 真模型结果 ===")
        outcome.drafts.forEach { d ->
            println("  ${d.qid}  答案=${d.answer}  置信度=${d.confidence}  编码=${encoded[outcome.drafts.indexOf(d)]}")
        }
        assertNotNull(encoded[0])
    }

    /** 复刻注入脚本 encodeAnswer 的规则（页面要字母，模型给文本/字母）。 */
    private fun encodeForPage(q: SolveQuestion, answer: String): String? {
        val a = answer.trim()
        if (a.isEmpty()) return null
        return when (q.type) {
            "single", "multiple" -> {
                val parts = a.split(Regex("[、,，\\s]+")).filter { it.isNotBlank() }
                val letters = mutableListOf<String>()
                for (p in parts) {
                    val t = p.trim()
                    val byText = q.options.firstOrNull { it.label.trim() == t }
                    if (byText != null) { letters.add(byText.value); continue }
                    val byValue = q.options.firstOrNull { it.value == t }
                    if (byValue != null) { letters.add(byValue.value); continue }
                    val byCi = q.options.firstOrNull { it.value.equals(t, ignoreCase = true) }
                    if (byCi != null) { letters.add(byCi.value); continue }
                    return null
                }
                if (letters.isEmpty()) null
                else if (q.type == "single") {
                    if (letters.size == 1) letters[0] else null
                } else {
                    if (letters.size < 2) null
                    else letters.distinct().sorted().joinToString("")
                }
            }

            "judge" -> when {
                a == "对" -> "true"
                a == "错" -> "false"
                a.equals("true", true) -> "true"
                a.equals("false", true) -> "false"
                else -> null
            }

            else -> a
        }
    }
}