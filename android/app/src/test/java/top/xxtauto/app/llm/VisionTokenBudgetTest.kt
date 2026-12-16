package top.xxtauto.app.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 图片题 token 预算回归用例（2026-12-07）。
 *
 * ## 为什么这个要单独测
 *
 * 预算给错是**静默失败**：不抛异常、不返回错误，只是 `finish_reason=length`
 * 且 `content` 为空。上层拿到空内容会当成「模型答不出」，然后悄悄掉进 OCR 兜底
 * 瞎猜一个答案 —— 用户看到的是「AI 答了个错的」，完全看不出是 token 不够。
 *
 * 实测证据（`sensenova-6.8-flash` 转写 831×597 表格题图）：
 *
 * | max_tokens | finish_reason | content | reasoning |
 * |---|---|---|---|
 * | 500 | length | **空** | 1562 字符 |
 * | 2048 | stop | 正常 | 142 字符 |
 *
 * 而默认厂商正是商汤，旧代码走 `else -> 500` 分支。
 */
class VisionTokenBudgetTest {

    private fun cfg(
        providerId: String = "custom",
        baseUrl: String = "https://example.com/v1",
        model: String = "some-model",
    ) = LlmConfig(
        providerId = providerId,
        baseUrl = baseUrl,
        apiKey = "k",
        model = model,
    )

    @Test
    fun `商汤端点给足 2048 不能是 500`() {
        // 这是核心回归：旧代码对商汤走 else -> 500，导致长题图转写 content 为空。
        val b = Solver.visionTokenBudget(
            cfg(providerId = "sensenova", baseUrl = "https://token.sensenova.cn/v1", model = "sensenova-6.8-flash"),
        )
        assertEquals(2048, b)
        assertTrue("商汤预算绝不能小到被思考吃光", b > 500)
    }

    @Test
    fun `商汤 lite 同样给足`() {
        val b = Solver.visionTokenBudget(
            cfg(providerId = "sensenova", baseUrl = "https://token.sensenova.cn/v1", model = "sensenova-6.8-flash-lite"),
        )
        assertEquals(2048, b)
    }

    @Test
    fun `豆包方舟给足`() {
        val b = Solver.visionTokenBudget(
            cfg(providerId = "ark", baseUrl = "https://ark.cn-beijing.volces.com/api/v3", model = "doubao-seed-2-1-lite"),
        )
        assertEquals(2048, b)
    }

    @Test
    fun `智谱不得超过厂商硬上限 1024`() {
        // 实测传 2048 会 HTTP 400 {"code":"1210","message":"max_tokens参数非法：限制数值范围[1,1024]"}
        val b = Solver.visionTokenBudget(
            cfg(providerId = "zhipu", baseUrl = "https://open.bigmodel.cn/api/paas/v4", model = "glm-4v-flash"),
        )
        assertEquals(1024, b)
        assertTrue("超过 1024 会被厂商直接 400", b <= 1024)
    }

    @Test
    fun `百炼 omni 保持 1500`() {
        val b = Solver.visionTokenBudget(
            cfg(providerId = "dashscope", baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1", model = "qwen3.8-omni-flash"),
        )
        assertEquals(1500, b)
    }

    @Test
    fun `OVH 的 Qwen3 推理型给 4000`() {
        val b = Solver.visionTokenBudget(
            cfg(providerId = "custom", baseUrl = "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1", model = "Qwen3.6-27B"),
        )
        assertEquals(4000, b)
    }

    @Test
    fun `OVH 的非 Qwen3 模型不套用 4000`() {
        val b = Solver.visionTokenBudget(
            cfg(providerId = "custom", baseUrl = "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1", model = "Qwen2.5-VL-72B-Instruct"),
        )
        assertEquals("非 Qwen3 走默认 500", 500, b)
    }

    @Test
    fun `未知端点走保守默认 500`() {
        val b = Solver.visionTokenBudget(cfg(baseUrl = "https://unknown.example/v1", model = "m"))
        assertEquals(500, b)
    }

    @Test
    fun `思考型端点判定覆盖 providerId 与 baseUrl 两种来源`() {
        // 只配了 providerId 没写域名 → 仍要认出来
        assertTrue(
            Solver.isThinkingProneEndpoint(
                cfg(providerId = "sensenova", baseUrl = "", model = "m"),
            ),
        )
        // 只写了域名 → 也要认出来
        assertTrue(
            Solver.isThinkingProneEndpoint(
                cfg(providerId = "custom", baseUrl = "https://token.sensenova.cn/v1", model = "m"),
            ),
        )
        // 都不是 → 不认
        assertTrue(
            !Solver.isThinkingProneEndpoint(
                cfg(providerId = "custom", baseUrl = "https://api.other.com/v1", model = "m"),
            ),
        )
    }

    @Test
    fun `智谱端点判定覆盖 providerId 与 baseUrl 两种来源`() {
        assertTrue(
            Solver.isZhipuEndpoint(
                LlmConfig(providerId = "zhipu", baseUrl = "", apiKey = "k", model = "m"),
            ),
        )
        assertTrue(
            Solver.isZhipuEndpoint(
                LlmConfig(providerId = "custom", baseUrl = "https://open.bigmodel.cn/api/paas/v4", apiKey = "k", model = "m"),
            ),
        )
        assertTrue(
            !Solver.isZhipuEndpoint(
                LlmConfig(providerId = "custom", baseUrl = "https://api.other.com/v1", apiKey = "k", model = "m"),
            ),
        )
    }

    /**
     * **视觉模型链顺序**（2026-12-15 按实测钉住）。
     *
     * 这些顺序不是拍脑袋，是同一批 4 张真实题图（1 验证码 + 3 表格/长文本）跑出来的：
     *
     * | 模型 | 成功 | 平均分 | 结论 |
     * |---|---|---|---|
     * | sensenova-6.9-flash | 3/4 | 0.69 | 商汤链首位 |
     * | sensenova-6.8-flash | 2/4 | 0.79 | 分高但半数答案在 reasoning，退第二 |
     * | glm-4v-flash | 4/4 | 0.61 | 智谱链首位（唯一的稳定免费视觉档） |
     * | glm-4.6v-flash | 0/4（全 429） | — | 官方标免费但实测一直挤爆，**已从链里删掉** |
     *
     * 谁要把 6.8-flash 挪回商汤链首位，等于把成功率从 75% 降回 50%。
     * 至于「用不了的模型」—— 用户明确要求直接删掉，不要再留着白等 429。
     */
    @Test
    fun `视觉链首位必须是实测成功率最高的模型`() {
        assertEquals("sensenova-6.9-flash", Solver.SENSENOVA_VISION_CHAIN.first())
        assertEquals("glm-4v-flash", Solver.ZHIPU_VISION_CHAIN.first())
    }

    @Test
    fun `用不了的模型不许留在视觉链里`() {
        // 4.6V 长期 429、4.5V 余额不足、u1.6-lite 服务池不可用（均 2026-12-16 实测）
        assertFalse(
            "glm-4.6v-flash 实测一直 429，不应再留在链里",
            Solver.ZHIPU_VISION_CHAIN.contains("glm-4.6v-flash"),
        )
        assertFalse(Solver.ZHIPU_VISION_CHAIN.contains("glm-4.5v"))
        assertFalse(Solver.SENSENOVA_VISION_CHAIN.contains("sensenova-u1.6-lite"))
    }

    @Test
    fun `智谱视觉预算必须卡在 1024 以内`() {
        // 4V 档硬上限：传 2048 直接 HTTP 400 码 1210，整条链全灭
        val b = Solver.visionTokenBudget(
            cfg(providerId = "zhipu", baseUrl = "https://open.bigmodel.cn/api/paas/v4", model = "glm-4v-flash"),
        )
        assertTrue("智谱预算必须 <= 1024，实际 $b", b <= 1024)
    }
}
