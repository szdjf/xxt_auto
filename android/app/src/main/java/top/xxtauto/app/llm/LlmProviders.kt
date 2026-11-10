package top.xxtauto.app.llm

/**
 * 预置厂商表。
 *
 * 全部走 OpenAI 兼容协议；`custom` 允许手填任意 Base URL（含本地 Ollama）。
 * 注意：这里**只放地址与默认值**，不放任何 Key。
 *
 * ## 免费口径（2026-11-04 实测）
 *
 * | 厂商 | 能不能白嫖 | 实测 |
 * |---|---|---|
 * | 商汤日日新 | ✅ 有 key 就能用 | `sensenova-6.8-flash` **89%** |
 * | 豆包（方舟） | ✅ 有 key + 开通模型 | `doubao-seed-2-1-lite-260915` **89%** |
 * | 智谱 GLM | ✅ 有 key（flash 档免费） | `glm-4-flash` 67% |
 * | 硅基流动 | ✅ 注册送额度 | 未实测 |
 * | 阿里云百炼 | ✅ 新用户免费额度（需开通） | 未实测 |
 * | OpenRouter | ✅ 有 `:free` 后缀模型 | 未实测 |
 * | 本地 Ollama | ✅ 完全本地，不花钱 | 未实测 |
 * | DeepSeek | ❌ 需充值 | — |
 * | Moonshot / Kimi | ❌ 需充值 | — |
 */
data class LlmProvider(
    val id: String,
    val label: String,
    val baseUrl: String,
    val defaultModel: String,
    /** 是否提供 `GET {baseURL}/models`（用于"拉取模型列表"按钮）。 */
    val supportsModelList: Boolean = true,
    /** 本地部署（不需要 Key，可以留空）。 */
    val keyOptional: Boolean = false,
    /**
     * 这个厂商**要花钱吗**。
     *
     * `FREE` = 有免费额度/免费模型，能白嫖；
     * `PAID` = 必须充值才能用（App 里会标红提示，不引导用户去开）。
     */
    val cost: Cost = Cost.FREE,
    /** 拿 Key / 开通服务的页面（设置页的「去拿 Key」按钮打开这个）。 */
    val consoleUrl: String = "",
    /** 免费档说明（一句话，直接显示给用户）。 */
    val freeNote: String = "",
    /** 需要先去控制台**开通模型**才能用（方舟/百炼这种）。 */
    val needsActivation: Boolean = false,
) {
    /** 费用档。 */
    enum class Cost { FREE, PAID }
}

object LlmProviders {

    /** 商汤日日新：实测免费且准确率最高。 */
    val SenseNova = LlmProvider(
        id = "sensenova",
        label = "商汤日日新（免费·最推荐）",
        baseUrl = "https://token.sensenova.cn/v1",
        defaultModel = "sensenova-6.8-flash",
        cost = LlmProvider.Cost.FREE,
        consoleUrl = "https://platform.sensenova.cn/",
        freeNote = "**实测可用的免费模型**（9 道真题）：\n" +
            "  • sensenova-6.8-flash —— 89%，3.5 秒，最推荐\n" +
            "  • sensenova-6.8-flash-lite —— 89%，更小更快\n" +
            "  • deepseek-v4-flash —— 89%，但 16.7 秒、费 2.8 倍 token（不划算）\n" +
            "注册后在「API Key」页面拿 key 直接填，**不需要开通任何服务**。",
    )

    /** 豆包（火山方舟官方）：免费额度，但要先开通模型。 */
    val Ark = LlmProvider(
        id = "ark",
        label = "豆包（火山方舟·免费额度）",
        baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
        defaultModel = "doubao-seed-2-1-lite-260915",
        cost = LlmProvider.Cost.FREE,
        consoleUrl = "https://console.volcengine.com/ark/region:ark+cn-beijing/apiKey",
        freeNote = "**实测可用**：doubao-seed-2-1-lite-260915 —— 89%，约 3 秒。\n" +
            "⚠️ 同一个 key 下别的模型（turbo / flash / pro）全都报 ModelNotOpen，" +
            "要用得先去控制台「开通管理」里开。\n" +
            "⚠️ 火山有「安全体验模式」用量上限，超了报 SetLimitExceeded。",
        needsActivation = true,
    )

    /** 智谱 GLM：flash 档免费，更强档要钱。 */
    val Zhipu = LlmProvider(
        id = "zhipu",
        label = "智谱 GLM（免费·准确率一般）",
        baseUrl = "https://open.bigmodel.cn/api/paas/v4",
        defaultModel = "glm-4-flash",
        cost = LlmProvider.Cost.FREE,
        consoleUrl = "https://bigmodel.cn/usercenter/proj-mgmt/apikeys",
        freeNote = "免费只有 glm-4-flash（**67%**，不太够）。glm-4.5 / 5.x 要充值。",
    )

    /** 硅基流动：注册送额度，模型多。 */
    val SiliconFlow = LlmProvider(
        id = "siliconflow",
        label = "硅基流动（注册送额度）",
        baseUrl = "https://api.siliconflow.cn/v1",
        defaultModel = "Qwen/Qwen2.5-7B-Instruct",
        cost = LlmProvider.Cost.FREE,
        consoleUrl = "https://cloud.siliconflow.cn/account/ak",
        freeNote = "注册送额度，能跑 Qwen 系列开源模型。**准确率未实测**（没测过这套题）。",
    )

    /**
     * 阿里云百炼：2026-11-04 用真 key 实测。
     *
     * ⚠️ **账号差异极大**：同一个 key 下，很多模型报
     *    `Free quota exhausted`（免费额度用完）或 `FreeTierOnly`（只允许免费档）。
     *    实测**能用的**只有：
     *    | 模型 | 准确率 | 耗时 | tokens |
     *    |---|---|---|---|
     *    | **deepseek-v4.1-flash** | **89%** | **2.4~3.1s** | 887~957 |
     *    | qwen3.8-flash | 89% | 10.1s | 1155 |
     *    | kimi-k3 | 78% | 6.7s | 861 |
     *    ❌ 用不了的：qwen3.7-flash / qwen3.6-flash / qwen-flash / qwen3.8-max / qwen-plus
     *    （全报 `Free quota exhausted`）；glm-5.3（不认 `enable_thinking` 参数）
     */
    val Bailian = LlmProvider(
        id = "dashscope",
        label = "阿里云百炼（免费额度·最快）",
        baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        defaultModel = "deepseek-v4.1-flash",
        cost = LlmProvider.Cost.FREE,
        consoleUrl = "https://bailian.console.aliyun.com/",
        freeNote = "**实测能用的免费模型**（9 道真题，各测 3 次）：\n" +
            "  • deepseek-v4.1-flash —— 89%，**2.4~3.1 秒，最快** ⭐\n" +
            "  • qwen3.8-flash —— 89%，但要 10 秒\n" +
            "  • kimi-k3 —— 78%，6.7 秒\n" +
            "⚠️ 同一个 key 下，qwen3.7-flash / qwen3.8-max / qwen-plus 等**免费额度已用完**，\n" +
            "会报 `Free quota exhausted`。⚠️ Key 与地域绑定，用错地域报 401。",
    )

    /** OpenRouter：有 `:free` 后缀的免费模型。 */
    val OpenRouter = LlmProvider(
        id = "openrouter",
        label = "OpenRouter（有免费模型）",
        baseUrl = "https://openrouter.ai/api/v1",
        defaultModel = "deepseek/deepseek-chat:free",
        cost = LlmProvider.Cost.FREE,
        consoleUrl = "https://openrouter.ai/keys",
        freeNote = "模型名**加 `:free` 后缀**就是免费档（如 `deepseek/deepseek-chat:free`）。" +
            "免费档有速率限制。**准确率未实测**。",
    )

    /** 本地 Ollama：完全本地，一分钱不花。 */
    val Ollama = LlmProvider(
        id = "ollama",
        label = "本地 Ollama（不花钱·要自己装）",
        baseUrl = "http://127.0.0.1:11434/v1",
        defaultModel = "qwen2.5:7b",
        supportsModelList = true,
        keyOptional = true,
        cost = LlmProvider.Cost.FREE,
        consoleUrl = "https://ollama.com/download",
        freeNote = "完全本地推理，不花任何钱。但**要在电脑上装 Ollama 并拉模型**，" +
            "手机 App 连不到你电脑的 127.0.0.1（除非同一局域网改地址）。",
    )

    /**
     * 顺序：**只留能白嫖的**。
     *
     * ⚠️ 2026-11-04 按用户要求**删掉了要花钱的厂商**：
     *    DeepSeek（无免费额度）、Moonshot / Kimi（只有少量赠送）。
     *    用户的原话：「要花钱的直接删掉就行，我不花钱的羊毛有很多」。
     *
     *    同时删掉了「豆包（本机代理·未实现）」—— 那个转发服务根本没做，
     *    留着一个点了没用的入口只会误导。
     *
     *    想接其它免费渠道 → 用最后那个「自定义」，手填 Base URL 即可。
     */
    val all: List<LlmProvider> = listOf(
        // ── 实测有准确率数据的（按推荐度排）─────────────────────
        Bailian,
        SenseNova,
        Ark,
        Zhipu,
        // ── 有免费额度，但没测过准确率 ──────────────────────────
        SiliconFlow,
        OpenRouter,
        Ollama,
        // ── 兜底：任何 OpenAI 兼容的免费渠道都能填 ───────────────
        LlmProvider(
            id = "custom",
            label = "自定义（任意 OpenAI 兼容端点）",
            baseUrl = "",
            defaultModel = "",
            supportsModelList = false,
            freeNote = "手填任意 OpenAI 兼容的 Base URL —— 中转站、自建服务、其它免费渠道都行。",
        ),
    )

    /** 只列免费的（给设置页做「只看免费」过滤用）。 */
    val freeOnly: List<LlmProvider> = all.filter { it.cost == LlmProvider.Cost.FREE }

    fun byId(id: String): LlmProvider = all.firstOrNull { it.id == id } ?: default

    /**
     * 默认预置：**商汤日日新**。
     *
     * 为什么不用百炼：这个 App 会分发给同学（用户要求），而**百炼是我自己用的 Key 所在的厂商** ——
     * 默认落在百炼容易让人误以为要用我的额度。商汤同样是免费 + 89% 准确率，
     * 且注册流程最简单（注册 → 拿 Key → 填，**不用开通任何服务**）。
     *
     * 2026-11-04 实测同一套 9 道真题（各测 3 次）：
     * | 厂商 | 模型 | 准确率 | 耗时 |
     * |---|---|---|---|
     * | 商汤 | sensenova-6.8-flash | **89%** | 3.5s |
     * | 百炼 | deepseek-v4.1-flash | 89% | 2.4~3.1s（更快，但要开通） |
     * | 豆包 | doubao-seed-2-1-lite | 89% | 3s（要开通） |
     * | 智谱 | glm-4-flash | 67% | 快 |
     */
    val default: LlmProvider = SenseNova
}
