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
        label = "智谱 GLM（免费档）",
        baseUrl = "https://open.bigmodel.cn/api/paas/v4",
        /**
         * **2026-12-15 改成 4.7-Flash**：智谱现在免费的是
         * `GLM-4.7-Flash`（文本，200K 上下文）与 `GLM-4.6V-Flash`（视觉），
         * 老的 `glm-4-flash` 已不是最优。视觉模型名见 `Solver.ZHIPU_VISION_CHAIN`。
         */
        defaultModel = "glm-4.7-flash",
        cost = LlmProvider.Cost.FREE,
        consoleUrl = "https://bigmodel.cn/usercenter/proj-mgmt/apikeys",
        freeNote = "**实测能用的免费档**：\n" +
            "  • 文本 `glm-4.7-flash`（200K 上下文）\n" +
            "  • **视觉 `glm-4v-flash`（图片题用这个，实测稳定）**\n" +
            "两档都是输入/输出全免费，且 `open.bigmodel.cn` 国内直连、不用梯子。\n" +
            "⚠️ `glm-4.6v-flash` 官方虽标全免费，但实测长期 429「访问量过大」，**已在 4.2.10 从链里删掉**；\n" +
            "`glm-4.1v-thinking-flash` 能用但会吐思考过程，只作末位兜底。",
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
     * 阿里云百炼（国内直连，不需要梯子）。
     *
     * ## 免费额度规则（官方，2026-11）
     *
     * - **新用户每个模型送 100 万 tokens**，180 天有效
     * - **各模型独立计算**：一个用完不影响另一个
     * - 视觉模型（qwen-vl 系列）额度单独算
     *
     * ## 模型能力（2026-11-04 用真 key 在 9 道真题上实测）
     *
     * | 模型 | 准确率 | 耗时 | tokens |
     * |---|---|---|---|
     * | **deepseek-v4.1-flash** | **89%** | **2.4~3.1s** ⭐ | 887~957 |
     * | qwen3.8-flash | 89% | 10.1s | 1155 |
     * | kimi-k3 | 78% | 6.7s | 861 |
     *
     * ## ⚠️ 关于「Free quota exhausted」
     *
     * 如果某个模型报这个错，是**你账号下该模型的免费额度用完了**，
     * 不代表所有账号都不能用 —— 换个模型名或换账号即可。
     * 界面上「拉取模型」能看到你账号当前有哪些。
     *
     * ⚠️ 少数模型不认 `enable_thinking` 参数（如 glm-5.3），会直接 400。
     */
    val Bailian = LlmProvider(
        id = "dashscope",
        label = "阿里云百炼（免费额度·最快）",
        baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        /**
         * **默认 deepseek-v4.1-flash**（实测最快 2.4~3.1s、准确率 89%）。
         *
         * ⚠️ 如果这个模型在你账号下额度用完了（报 403 Free quota exhausted），
         * 改成 `qwen3.8-flash` 即可（同样 89%，但慢一些约 10s）。
         */
        defaultModel = "deepseek-v4.1-flash",
        cost = LlmProvider.Cost.FREE,
        consoleUrl = "https://bailian.console.aliyun.com/",
        /**
         * ⚠️ **这段说明必须写「通用规则」，不能写某个账号的实测结果**（2026-11-15 修）。
         *
         * 原来写的是：「这把 key 下 deepseek-v4.1-flash 免费额度已耗尽（403）」——
         * 那是**开发者自己账号**的状态（额度被用光了）。
         * 新用户刚注册、额度是满的，看到这句会以为这模型永远不能用，反而不去试。
         *
         * 用户明确指出：「别人刚装上配好 apikey 也显示 ds4.1flash 已耗尽？不能吧」
         *
         * ## 阿里云百炼免费额度的真实规则（官方）
         *
         * - **新用户每个模型送 100 万 tokens**，180 天有效
         * - 各模型**独立计算**：qwen3.8-flash 用完不影响 deepseek-v4.1-flash
         * - 视觉模型（qwen-vl 系列）另有自己的额度
         *
         * 所以正确说法是：「新账号一般都能用，用完了才报 Free quota exhausted」。
         */
        freeNote = "**国内直连，不需要梯子**。\n" +
            "阿里云百炼给新用户**每个模型 100 万 tokens**（180 天有效，各模型独立计算），\n" +
            "所以 deepseek-v4.1-flash / qwen3.8-flash 一般都能直接跑。\n" +
            "⚠️ 若看到「Free quota exhausted / 403」，是**该模型在你账号下额度用完了**，\n" +
            "换个模型名试试（点上方「拉取模型」看还有哪些），或换个账号。\n" +
            "⚠️ 视觉模型（qwen-vl 系列）额度单独计算；图片题也可用「CF-Vision」预设。",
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
