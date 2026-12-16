package top.xxtauto.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import top.xxtauto.app.R
import top.xxtauto.app.app.AppState
import top.xxtauto.app.app.SettingsStore
import top.xxtauto.app.llm.LlmProvider
import top.xxtauto.app.llm.LlmProviders
import top.xxtauto.app.ui.theme.XxtDimens
import top.xxtauto.app.ui.theme.xxt
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle

/**
 * 视图：设置（M2.2 接上多厂商模型）。
 *
 * 分工：本页只改值 + 发起动作；**真正发请求在 MainActivity 的 Kotlin 侧**，
 * API Key 只存 App 私有 SharedPreferences，永不进网页上下文。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: SettingsStore,
    state: AppState,
    onTestConnection: () -> Unit,
    onFetchModels: () -> Unit,
    /** 测试视觉（验证码/图片题）模型连接（2026-11-28 加）。 */
    onTestVision: () -> Unit = {},
    /** 去登录（2026-11-05 加：用户反馈「设置页没地方让我登录」）。 */
    onGoLogin: () -> Unit = {},
    /** 退出登录（清 cookie，回到登录页）。 */
    onLogout: () -> Unit = {},
) {
    var providerId by remember { mutableStateOf(settings.providerId) }
    var baseUrl by remember { mutableStateOf(settings.baseUrl) }
    var apiKey by remember { mutableStateOf(settings.apiKey) }
    var model by remember { mutableStateOf(settings.model) }
    var interval by remember { mutableStateOf(settings.minIntervalMs.toString()) }
    var timeout by remember { mutableStateOf(settings.timeoutSeconds.toString()) }
    var retries by remember { mutableStateOf(settings.retries.toString()) }
    var budget by remember { mutableStateOf(settings.tokenBudgetPerWork.toString()) }
    var useBank by remember { mutableStateOf(settings.useBankFirst) }
    var submitForReal by remember { mutableStateOf(settings.submitForReal) }
    var showDebug by remember { mutableStateOf(settings.showDebugLogs) }
    var scanOnStart by remember { mutableStateOf(settings.scanOnStart) }
    var keyVisible by remember { mutableStateOf(false) }
    /** 验证码专用配置（2026-11-07 加）。 */
    var captchaModel by remember { mutableStateOf(settings.captchaModel) }
    var captchaApiKey by remember { mutableStateOf(settings.captchaApiKey) }
    var captchaBaseUrl by remember { mutableStateOf(settings.captchaBaseUrl) }
    var captchaKeyVisible by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    /** 恢复被隐藏空课的二次确认（2026-11-07 加）。 */
    var confirmRestoreEmpty by remember { mutableStateOf(false) }

    /** 「清除题目缓存」的确认弹窗（2026-11-13 加）。 */
    var confirmClearPaperCache by remember { mutableStateOf(false) }
    var providerMenu by remember { mutableStateOf(false) }
    var modelMenu by remember { mutableStateOf(false) }

    val provider = remember(providerId) { LlmProviders.byId(providerId) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(XxtDimens.spaceMd),
        verticalArrangement = Arrangement.spacedBy(XxtDimens.spaceSm),
    ) {
        /**
         * **登录状态卡片**（2026-11-05 加，同日按 Kimi 评审改配色）。
         *
         * Kimi 原话：「绿色登录卡（浅绿底+绿字）是首屏最大色块，却完全脱离粉色主题；
         * 卡内『退出登录』还用粉色描边，破坏色+主色混在一张卡上 ->
         * 卡改白底，标题左侧放 Icon(CheckCircle, tint=绿色)，正文用 onSurface；
         * 『退出登录』改成 TextButton，contentColor = error」。
         *
         * 改成：白底卡片 + 图标点缀（绿色只出现在那个小对勾上，不再是整块色）。
         */
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = XxtDimens.shapeMd,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface,
            ),
        ) {
            Column(Modifier.padding(XxtDimens.spaceMd)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (state.loggedIn) "✓" else "!",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (state.loggedIn) Color(0xFF43A047) else Color(0xFFE8547C),
                    )
                    Spacer(Modifier.width(XxtDimens.spaceXs))
                    Text(
                        if (state.loggedIn) "学习通已登录" else "学习通未登录",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Text(
                    if (state.loggedIn) {
                        "登录态有效，可以拉取作业列表、扫描作业、刷课。"
                    } else {
                        "没登录就拉不到作业。点下面的按钮登录学习通账号。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(XxtDimens.spaceSm))
                if (state.loggedIn) {
                    TextButton(
                        onClick = onLogout,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "退出登录（换账号）",
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                } else {
                    Button(
                        onClick = onGoLogin,
                        shape = XxtDimens.pill,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                    ) { Text("去登录学习通") }
                }
            }
        }

        /**
         * **新用户引导横幅**（2026-11-04 加）。
         *
         * 这个 App 会分发给同学用（用户要求）。他们的手机上**没有 Key** ——
         * Key 存在每台设备自己的 SharedPreferences（`MODE_PRIVATE`），
         * **不随 APK 分发**。所以第一次打开必须明确告诉他们：
         * "你得自己去注册一个免费 Key"。
         */
        if (state.needsSetup) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = XxtDimens.shapeMd,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                ),
            ) {
                Column(Modifier.padding(XxtDimens.spaceMd)) {
                    Text(
                        "第一次使用，从这里开始",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Spacer(Modifier.height(XxtDimens.spaceXs))
                    /**
                     * ⚠️ **2026-11-04 加**：先分清「配 Key」和「刷课」两件事。
                     *
                     * 用户问「本来是必须配 AI 才能刷课吗？」—— **不是**。
                     * 刷课是纯 WebView 页面操作（倍速/播放/下一节/滚动），
                     * 代码里 ShuakeScreen / ShuakeState / shuakeDriver.ts 一处
                     * `apiKey`/`LlmClient`/`Solver` 都没有。
                     *
                     * 但原来这段引导只说「你需要一个自己的 Key」，只刷课的同学
                     * 会误以为不配就不能用 → 卡在注册这一步。
                     */
                    Text(
                        "先看你用哪块功能：\n" +
                            "• **只想刷课** → 不用配 Key，直接点底部「刷课」页就行，跳过这里\n" +
                            "• **想让 AI 写作业** → 才需要下面这个 Key（别人填的不通用，每台手机各存各的）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Spacer(Modifier.height(XxtDimens.spaceXs))
                    Text(
                        "① 下面选一个厂商（推荐「商汤日日新」或「阿里云百炼」，都有免费额度）\n" +
                            "② 点「去拿 Key ↗」注册并复制你的 Key\n" +
                            "③ 粘贴到「API Key」框里\n" +
                            "④ 点「测试连接」，显示成功就能用了",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }

        SectionTitle("模型")

        // ── 厂商选择 ────────────────────────────────────────────
        Box {
            OutlinedButton(
                onClick = { providerMenu = true },
                shape = XxtDimens.shapeMd,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("厂商：${provider.label}")
                    Text("▾", color = MaterialTheme.xxt.textSecondary)
                }
            }
            DropdownMenu(expanded = providerMenu, onDismissRequest = { providerMenu = false }) {
                LlmProviders.all.forEach { p ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(p.label)
                                    Spacer(Modifier.width(6.dp))
                                    // 「免费 / 要花钱」一眼能看出来
                                    Text(
                                        if (p.cost == LlmProvider.Cost.FREE) "免费" else "花钱",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (p.cost == LlmProvider.Cost.FREE) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.xxt.urgentFg
                                        },
                                    )
                                }
                                if (p.baseUrl.isNotBlank()) {
                                    Text(
                                        p.baseUrl,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.xxt.textSecondary,
                                    )
                                }
                            }
                        },
                        onClick = {
                            providerMenu = false
                            // ⚠️ 先把**当前厂商**的输入存进它的专属槽位，再切
                            settings.setApiKeyFor(provider.id, apiKey)
                            settings.setModelFor(provider.id, model)
                            settings.setBaseUrlFor(provider.id, baseUrl)

                            providerId = p.id
                            settings.providerId = p.id
                            // 载入新厂商上次的配置（没有就用预置默认值）
                            val savedBase = settings.baseUrlFor(p.id)
                            baseUrl = savedBase.ifBlank { p.baseUrl }
                            settings.baseUrl = baseUrl
                            val savedModel = settings.modelFor(p.id)
                            model = savedModel.ifBlank { p.defaultModel }
                            settings.model = model
                            val savedKey = settings.apiKeyFor(p.id)
                            if (savedKey.isNotBlank()) {
                                apiKey = savedKey
                                settings.apiKey = savedKey
                            }
                            state.llmStatus = null
                            state.modelOptions = emptyList()
                        },
                    )
                }
            }
        }

        // ── 操作按钮（放在**厂商选择之后**）────────────────────────
        // ⚠️ 之前放在页面底部 → 用户一进设置页，「测试连接」在屏幕外
        //    （uiautomator 读到坐标 (0,0)），看着像坏了。
        Row(horizontalArrangement = Arrangement.spacedBy(XxtDimens.spaceSm)) {
            Button(
                onClick = onTestConnection,
                enabled = !state.llmBusy,
                shape = XxtDimens.pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.weight(1f),
            ) {
                if (state.llmBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(XxtDimens.spaceXs))
                }
                Text("测试连接")
            }
            OutlinedButton(
                onClick = onFetchModels,
                enabled = !state.llmBusy,
                shape = XxtDimens.pill,
            ) { Text("拉取模型") }
        }

        state.llmStatus?.let { msg ->
            StatusBanner(msg, state.llmStatusOk)
        }

        // ── 模型名（可下拉选）────────────────────────────────────
        /**
         * ⚠️ **模型列表改成「输入框下方的展开列表」**（2026-11-15 修）。
         *
         * ## 原来的问题
         *
         * `trailingIcon` 里放「选择」按钮 + `Box` 里挂 `DropdownMenu` ——
         * 实测点「拉取模型」后日志显示「拉到 182 个模型」，
         * 但界面上**「选择」按钮不出现**（dump 里搜不到这两个字），
         * 用户根本没法选。
         *
         * 猜测是 `OutlinedTextField` 的 `trailingIcon` 在某些状态下不渲染，
         * 或者 `Box` + `DropdownMenu` 的锚点定位有问题。
         *
         * ## 现在
         *
         * 拉到模型后，**在输入框正下方直接列出来**（可滚动，最多 200dp 高），
         * 点哪一行就填哪个。不依赖 DropdownMenu，也不依赖 trailingIcon。
         */
        OutlinedTextField(
            value = model,
            onValueChange = { model = it; settings.setModelFor(provider.id, it); state.llmStatus = null },
            label = { Text("模型名") },
            singleLine = true,
            shape = XxtDimens.shapeMd,
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.modelOptions.isNotEmpty()) {
            /**
             * ⚠️ **列表容器用 Box + height（固定），不用 Column + heightIn**（2026-11-15 修）。
             *
             * 实测：`Column(Modifier.heightIn(max=200.dp).verticalScroll(...))`
             * 嵌在外层 Column 里时**被算成 0 高度** —— 截图里整块列表没显示，
             * 连「模型名」输入框都被挤没了。
             *
             * 改成 `Box(Modifier.height(180.dp))` 包一个 `Column(verticalScroll)`，
             * 高度确定，滚动正常。
             */
            Spacer(Modifier.height(XxtDimens.spaceXs))
            Text(
                "共 ${state.modelOptions.size} 个模型，点一行填入",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .clip(XxtDimens.shapeMd)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                    .border(
                        XxtDimens.hairline,
                        MaterialTheme.xxt.outlinePink,
                        XxtDimens.shapeMd,
                    ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(androidx.compose.foundation.rememberScrollState())
                        .padding(4.dp),
                ) {
                    state.modelOptions.forEach { m ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(XxtDimens.shapeSm)
                                .clickable {
                                    model = m
                                    settings.setModelFor(provider.id, m)
                                    state.llmStatus = null
                                }
                                .background(
                                    if (m == model) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        androidx.compose.ui.graphics.Color.Transparent
                                    },
                                )
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                m,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (m == model) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.weight(1f),
                            )
                            if (m == model) {
                                Text(
                                    "✓",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }

        OutlinedTextField(
            value = baseUrl,
            onValueChange = {
                baseUrl = it
                settings.setBaseUrlFor(provider.id, it)
                state.llmStatus = null
            },
            label = { Text("Base URL") },
            supportingText = { Text(baseUrlHint(provider.id)) },
            singleLine = true,
            shape = XxtDimens.shapeMd,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = apiKey,
            onValueChange = {
                apiKey = it
                settings.setApiKeyFor(provider.id, it)
                state.llmStatus = null
            },
            label = { Text("API Key") },
            singleLine = true,
            shape = XxtDimens.shapeMd,
            visualTransformation =
                if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { keyVisible = !keyVisible }) {
                    Text(if (keyVisible) "隐藏" else "显示")
                }
            },
            supportingText = {
                Text(
                    if (provider.keyOptional) {
                        "本机代理不用填（走你手机上的豆包 App）"
                    } else {
                        "只存本机 App 私有目录，不随任何请求外传。商汤日日新有免费额度，可直接用。"
                    },
                )
            },
            modifier = Modifier.fillMaxWidth(),
        )

        /**
         * 「去拿 Key」一键跳转（2026-11-04 加）。
         *
         * 用户的原话：「需要配置或者开通的给我设置个一键跳转的按钮吧，
         * 我打开页面弄好之后直接使用」。
         *
         * ⚠️ **实测限制（2026-11-04）**：这些控制台（商汤/智谱/方舟/百炼）都是 **Next.js 单页应用**，
         *    用了较新的 JS 特性；而测试机的系统 WebView 只有 **83.0.4103.101**（2020 年）+
         *    小米自带浏览器 12.x → 打开会白屏并报
         *    `Application error: a client-side exception has occurred`。
         *
         *    所以这里**不只提供打开，还提供「复制链接」** —— 用户可以把链接发到电脑上打开，
         *    控制台本来就是给 PC 用的。
         */
        if (provider.consoleUrl.isNotBlank()) {
            val ctx = LocalContext.current
            Row(horizontalArrangement = Arrangement.spacedBy(XxtDimens.spaceSm)) {
                OutlinedButton(
                    onClick = {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(provider.consoleUrl))
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { ctx.startActivity(intent) }
                            .onFailure {
                                state.llmStatus = "打不开浏览器：${it.message}"
                                state.llmStatusOk = false
                            }
                    },
                    shape = XxtDimens.pill,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        if (provider.needsActivation) "去开通 + 拿 Key ↗" else "去拿 Key ↗",
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                OutlinedButton(
                    onClick = {
                        // 用 Android 原生剪贴板（Compose 的 LocalClipboardManager 在新版已废弃）
                        val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                            as android.content.ClipboardManager
                        cm.setPrimaryClip(
                            android.content.ClipData.newPlainText("console", provider.consoleUrl),
                        )
                        state.llmStatus =
                            "链接已复制：${provider.consoleUrl}\n发到电脑上打开（手机浏览器可能打不开这个控制台）"
                        state.llmStatusOk = true
                    },
                    shape = XxtDimens.pill,
                ) { Text("复制链接") }
            }
            Text(
                "这些控制台是 PC 端页面，手机浏览器（尤其老机型）可能白屏。" +
                    "打不开就点「复制链接」发到电脑上弄。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.xxt.textSecondary,
            )
        }

        /**
         * **Key 跨卸载备份**（2026-11-05 新增）。
         *
         * 用户需求：「这个 key 每次都要重新输入吗？能保存到本地，
         * 就算删掉下载新版本也能读取到可以吗？」
         *
         * 实现：每次填 Key 都会双写 `Download/xxt_auto/keys.json`（公共目录，卸载不删）。
         * 重装后启动自动读回来。但写公共目录需要「所有文件访问权限」。
         */
        KeyStorageCard(settings = settings, state = state)

        // ── 免费说明 / 开通步骤（直接用 provider 自带的字段）────────
        if (provider.freeNote.isNotBlank() || provider.needsActivation) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = XxtDimens.shapeMd,
                colors = CardDefaults.cardColors(
                    containerColor = if (provider.cost == LlmProvider.Cost.FREE) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.xxt.urgentBg
                    },
                ),
            ) {
                Column(Modifier.padding(XxtDimens.spaceMd)) {
                    Text(
                        if (provider.cost == LlmProvider.Cost.FREE) "✓ 免费，能白嫖" else "✕ 要花钱",
                        style = MaterialTheme.typography.titleSmall,
                        color = if (provider.cost == LlmProvider.Cost.FREE) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.xxt.urgentFg
                        },
                    )
                    if (provider.freeNote.isNotBlank()) {
                        Spacer(Modifier.height(XxtDimens.spaceXs))
                        /**
                         * ⚠️ **简单解析 `**粗体**`**（2026-11-15 加）。
                         *
                         * 说明文本里到处用 `**xxx**` 标重点，但 Compose 的 `Text`
                         * 不认 Markdown —— 截图里那些 `**` 星号**原样显示**出来了，很难看。
                         *
                         * 这里只处理 `**` 一种语法，不引入完整 Markdown 库。
                         */
                        MarkdownLiteText(
                            provider.freeNote,
                            style = MaterialTheme.typography.bodySmall,
                            baseColor = MaterialTheme.xxt.textSecondary,
                            boldColor = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (provider.needsActivation) {
                        Spacer(Modifier.height(XxtDimens.spaceXs))
                        Text(
                            "还需要**开通模型服务**：点上面的按钮 → 控制台「开通管理」里把模型开通，" +
                                "然后回来填 Key。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.xxt.urgentFg,
                        )
                    }
                }
            }
        }

        // ── 厂商专属引导（尤其是豆包，两种接入方式差别很大）────────
        val extraHint = providerHint(provider.id)
        if (extraHint != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = XxtDimens.shapeMd,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.xxt.inputFill),
            ) {
                Column(Modifier.padding(XxtDimens.spaceMd)) {
                    Text(
                        extraHint.first,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(XxtDimens.spaceXs))
                    Text(
                        extraHint.second,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.xxt.textSecondary,
                    )
                }
            }
        }

        /**
         * **分厂商的配置图文说明**（2026-11-04 加，用户要求）。
         *
         * 用户原话：「弄一个配置 ai 的文字说明吧，附在每个 ai 配置的下面
         *（从打开网站到注册最后拿到 api 填进来，然后再加一行说看不懂可自行上网搜索教程）」。
         *
         * 每个厂商一段：① 打开网站 → ② 注册/登录 → ③ 找到 API Key 页面 → ④ 复制 Key → ⑤ 填进上面的框。
         * ⚠️ 末尾统一加「看不懂可自行上网搜索教程」。
         */
        val guideText = configGuide(provider.id)
        if (guideText != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = XxtDimens.shapeMd,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
            ) {
                Column(Modifier.padding(XxtDimens.spaceMd)) {
                    Text(
                        "怎么拿到 API Key（按步骤来）",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(XxtDimens.spaceXs))
                    Text(
                        guideText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(XxtDimens.spaceXs))
                    Text(
                        "看不懂可自行上网搜索教程，搜「厂商名 + API Key 注册」一般都有图文。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }


        HorizontalDivider(color = MaterialTheme.xxt.outlinePink)

        /**
         * ── **视觉模型（验证码 + 图片题共用）**（2026-11-07 加，2026-11-13 改说明）
         *
         * ## 为什么这里是两件事共用
         *
         * `captchaConfig()` 同时被用在：
         * 1. 刷课章节验证码识别（4 位图形码）
         * 2. **作业里的图片题**（题干是图、题目在图片里）
         *
         * 两条路都需要「能看图的模型」，所以共用这一组配置。
         * 之前文案只写"验证码识别"，用户配好了却不知道图片题也走它。
         *
         * ## 实测状态（2026-11-13，用真实验证码 `cQaK` 测）
         *
         * | 候选 | 结果 |
         * |---|---|
         * | 混元 hy-vision（tokenhub） | Key 已失效 |
         * | NVIDIA llama-3.2-90b-vision | 请求超时（国内不通） |
         * | Gemini 3.6 Flash | 能连通但不稳定，4 次里 3 次 SSL 断/超时，成功那次只输出 1 个字符 |
         * | Cloudflare llama-3.2-11b-vision | 403，需先去控制台同意社区协议 |
         *
         * 留空 = 复用作答模型（多半不是视觉模型，识别率很低）。
         */
        SectionTitle("视觉模型（验证码 + 图片题）")
        if (!state.hideHints) {
            Text(
                "刷课验证码识别、作业图片题作答**都用这一组配置**。\n" +
                    "留空会用作答模型 —— 但作答模型多半不是视觉模型（如 deepseek-flash），" +
                    "看图只能瞎猜。\n" +
                    "✅ 混元视觉（tokenhub）2026-11-28 实测直连可用（约 1.7s）；" +
                    "Gemini / Cloudflare 需梯子且 SSL 不稳，CF-Vision 需先去控制台同意社区协议。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.xxt.textSecondary,
            )
        }
        Spacer(Modifier.height(XxtDimens.spaceSm))
        /**
         * **一点即用预设**（2026-11-07 加）。
         *
         * 用户提示「dsh 有个免费视觉插件挺好用」。查证后确认它走的是
         * OpenAI 兼容多模态，模型清单里有 `hy-vision-2.0-instruct` / `glm-5v-turbo`。
         *
         * 已用**真实验证码样本**测过 `hy-vision-2.0-instruct`：
         * 4 张全部正确输出（R9W8X / CWJ4P / PLAXFIV / RQ2XK）。
         *
         * 所以这里直接给预设，用户点一下就行，不用去别处抄模型名和端点。
         */
        /**
         * ## 预设分组（2026-11-14 重排）
         *
         * 用户要求：「别的用户可能没有梯子，也能用这些视觉模型吗？加一些不用梯子就能用的。」
         *
         * 所以预设按**是否需要梯子**分组，国内直连的排前面。
         *
         * | 预设 | 需要梯子 | 实测 |
         * |---|---|---|
         * | 混元视觉（tokenhub） | ❌ 不用 | ✅ 2.1s 返回，`ePaK` |
         * | 智谱 GLM-4V | ❌ 不用 | 需 key |
         * | 通义 qwen-vl | ❌ 不用 | 需 key |
         * | Gemini | ✅ 要 | SSL 不稳 |
         * | CF-Vision | ✅ 要 | 准确率约 50% |
         */
        Row(horizontalArrangement = Arrangement.spacedBy(XxtDimens.spaceXs)) {
            listOf(
                /** 国内直连，不需要梯子。 */
                Triple("混元视觉", "hy-vision-2.0-instruct", "https://tokenhub.tencentmaas.com/v1"),
                Triple(
                    "通义-VL",
                    "qwen-vl-plus",
                    "https://dashscope.aliyuncs.com/compatible-mode/v1",
                ),
                Triple(
                    /**
                     * **2026-12-16 改**：这里原本是 `glm-4.6v-flash`（官方标「全免费」），
                     * 但实测**长期 429「该模型当前访问量过大」**，一次都没成功过 ——
                     * 留着只会让验证码永远识别失败。换成实测稳定的 `glm-4v-flash`
                     * （付费档 `glm-4v-plus` 不要用）。
                     */
                    "智谱-4V免费",
                    "glm-4v-flash",
                    "https://open.bigmodel.cn/api/paas/v4",
                ),
                Triple(
                    "硅基-VL",
                    "Qwen/Qwen2.5-VL-72B-Instruct",
                    "https://api.siliconflow.cn/v1",
                ),
            ).forEach { (label, m, u) ->
                OutlinedButton(
                    onClick = {
                        captchaModel = m
                        settings.captchaModel = m
                        captchaBaseUrl = u
                        settings.captchaBaseUrl = u
                    },
                    shape = XxtDimens.pill,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 10.dp,
                        vertical = 4.dp,
                    ),
                ) { Text(label, style = MaterialTheme.typography.labelSmall) }
            }
        }
        Spacer(Modifier.height(XxtDimens.spaceXs))
        /** 需要梯子的一组，单独一行 + 明确标注。 */
        Row(horizontalArrangement = Arrangement.spacedBy(XxtDimens.spaceXs)) {
            listOf(
                Triple("Gemini（需梯子）", "gemini-3.6-flash", "https://generativelanguage.googleapis.com/v1beta/openai"),
                Triple(
                    "CF-Vision（需梯子）",
                    "@cf/meta/llama-3.2-11b-vision-instruct",
                    "https://api.cloudflare.com/client/v4/accounts/***REMOVED_CF_ACCOUNT_ID***/ai/v1",
                ),
            ).forEach { (label, m, u) ->
                OutlinedButton(
                    onClick = {
                        captchaModel = m
                        settings.captchaModel = m
                        captchaBaseUrl = u
                        settings.captchaBaseUrl = u
                    },
                    shape = XxtDimens.pill,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 10.dp,
                        vertical = 4.dp,
                    ),
                ) { Text(label, style = MaterialTheme.typography.labelSmall) }
            }
        }
        Spacer(Modifier.height(XxtDimens.spaceSm))
        OutlinedTextField(
            value = captchaModel,
            onValueChange = {
                captchaModel = it
                settings.captchaModel = it
            },
            label = { Text("验证码模型名（可留空）") },
            singleLine = true,
            shape = XxtDimens.shapeMd,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(XxtDimens.spaceSm))
        OutlinedTextField(
            value = captchaBaseUrl,
            onValueChange = {
                captchaBaseUrl = it
                settings.captchaBaseUrl = it
            },
            label = { Text("验证码 Base URL（留空复用上面）") },
            singleLine = true,
            shape = XxtDimens.shapeMd,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(XxtDimens.spaceSm))
        OutlinedTextField(
            value = captchaApiKey,
            onValueChange = {
                captchaApiKey = it
                settings.captchaApiKey = it
            },
            label = { Text("验证码 API Key（留空复用上面）") },
            singleLine = true,
            visualTransformation = if (captchaKeyVisible) {
                androidx.compose.ui.text.input.VisualTransformation.None
            } else {
                androidx.compose.ui.text.input.PasswordVisualTransformation()
            },
            trailingIcon = {
                TextButton(onClick = { captchaKeyVisible = !captchaKeyVisible }) {
                    Text(if (captchaKeyVisible) "隐藏" else "显示")
                }
            },
            shape = XxtDimens.shapeMd,
            modifier = Modifier.fillMaxWidth(),
        )

        /**
         * 视觉模型：测试连接 + 拿 Key 入口（2026-11-28 加）。
         *
         * 之前视觉区只有预设按钮和三个手填框，没有「测试连接」「去拿 Key」，
         * 配好不知道通不通、也不知道去哪拿 Key —— 与主模型区对齐补上。
         */
        Spacer(Modifier.height(XxtDimens.spaceSm))
        val visionConsole = when {
            captchaBaseUrl.contains("tencentmaas", true) ->
                "https://console.cloud.tencent.com/tokenhub/api-key"
            captchaBaseUrl.contains("dashscope", true) ->
                "https://bailian.console.aliyun.com/"
            captchaBaseUrl.contains("bigmodel", true) ->
                "https://bigmodel.cn/usercenter/proj-mgmt/apikeys"
            captchaBaseUrl.contains("siliconflow", true) ->
                "https://cloud.siliconflow.cn/account/ak"
            captchaBaseUrl.contains("generativelanguage", true) ->
                "https://aistudio.google.com/apikey"
            else -> ""
        }
        val visionCtx = LocalContext.current
        Row(horizontalArrangement = Arrangement.spacedBy(XxtDimens.spaceSm)) {
            Button(
                onClick = onTestVision,
                enabled = !state.llmBusy,
                shape = XxtDimens.pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.weight(1f),
            ) {
                if (state.llmBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(XxtDimens.spaceXs))
                }
                Text("测试视觉连接")
            }
            if (visionConsole.isNotBlank()) {
                OutlinedButton(
                    onClick = {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(visionConsole))
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { visionCtx.startActivity(intent) }
                            .onFailure {
                                state.llmStatus = "打不开浏览器：${it.message}"
                                state.llmStatusOk = false
                            }
                    },
                    shape = XxtDimens.pill,
                ) { Text("拿 Key ↗", color = MaterialTheme.colorScheme.primary) }
                OutlinedButton(
                    onClick = {
                        val cm = visionCtx.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                            as android.content.ClipboardManager
                        cm.setPrimaryClip(
                            android.content.ClipData.newPlainText("console", visionConsole),
                        )
                        state.llmStatus = "链接已复制：$visionConsole\n发到电脑上打开"
                        state.llmStatusOk = true
                    },
                    shape = XxtDimens.pill,
                ) { Text("复制链接") }
            }
        }
        state.llmStatus?.let { msg ->
            StatusBanner(msg, state.llmStatusOk)
        }

        /** ── 网络不通怎么办（2026-11-14 加）────────────────────────── */
        Spacer(Modifier.height(XxtDimens.spaceSm))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(XxtDimens.shapeMd)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                .padding(XxtDimens.spaceSm),
        ) {
            Text(
                "上面这些都连不上？",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "部分模型（Gemini / Cloudflare）在国内直连不通，需要梯子。" +
                    "如果你没有，可先用上面「混元视觉」「通义-VL」「智谱-GLM4V」这些国内直连的。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            /**
             * ⚠️ 邀请链接由用户提供（带 returnId），点击复制到剪贴板 + 打开浏览器。
             *    这里只是展示，不做任何自动跳转。
             */
            val ctx = androidx.compose.ui.platform.LocalContext.current
            TextButton(
                onClick = {
                    val cm = ctx.getSystemService(
                        android.content.Context.CLIPBOARD_SERVICE,
                    ) as android.content.ClipboardManager
                    cm.setPrimaryClip(
                        android.content.ClipData.newPlainText("invite", INVITE_URL),
                    )
                    android.widget.Toast.makeText(ctx, "链接已复制", android.widget.Toast.LENGTH_SHORT).show()
                    runCatching {
                        ctx.startActivity(
                            android.content.Intent(
                                android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse(INVITE_URL),
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    horizontal = 4.dp, vertical = 0.dp,
                ),
            ) {
                Text(
                    "买一个梯子（点这里，邀请码已带）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                INVITE_URL,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }

        HorizontalDivider(color = MaterialTheme.xxt.outlinePink)

        SectionTitle("请求与限速")
        NumberField("最小请求间隔（毫秒）", interval) {
            interval = it
            it.toIntOrNull()?.let { v -> settings.minIntervalMs = v }
        }
        NumberField("超时（秒）", timeout) {
            timeout = it
            it.toIntOrNull()?.let { v -> settings.timeoutSeconds = v }
        }
        NumberField("失败重试次数", retries) {
            retries = it
            it.toIntOrNull()?.let { v -> settings.retries = v }
        }
        NumberField("单份作业 token 上限", budget) {
            budget = it
            it.toIntOrNull()?.let { v -> settings.tokenBudgetPerWork = v }
        }

        HorizontalDivider(color = MaterialTheme.xxt.outlinePink)
        SectionTitle("提交")
        SwitchRow("正式提交（会真的交分）", submitForReal) {
            submitForReal = it
            settings.submitForReal = it
        }
        if (!state.hideHints) {
            Text(
                if (submitForReal) {
                    "现在点「确认提交」会正式提交给老师，且占用一次提交机会。关掉它则只暂存（不交分、不占次数）。"
                } else {
                    "当前是暂存模式：答案会存到学习通，但不会交分、不占提交次数。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (submitForReal) MaterialTheme.xxt.urgentFg else MaterialTheme.xxt.textSecondary,
            )
        }

        HorizontalDivider(color = MaterialTheme.xxt.outlinePink)
        SectionTitle("功能开关")
        SwitchRow("启动即扫（打开 App 自动扫描作业）", scanOnStart) {
            scanOnStart = it
            settings.scanOnStart = it
        }
        if (!state.hideHints) {
            Text(
                "开了之后每次冷启动会自动逐份检查作业、找出还有空题的。" +
                    "扫描是串行的（并发会触发学习通风控），10 份约 2~3 分钟。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.xxt.textSecondary,
            )
        }
        SwitchRow("题库命中优先（命中则不调模型）", useBank) {
            useBank = it
            settings.useBankFirst = it
        }
        SwitchRow("显示调试日志", showDebug) {
            showDebug = it
            settings.showDebugLogs = it
        }
        /**
         * **隐藏说明小字**（2026-11-28 用户要求）。
         * 上手后收起各页引导/勾选规则/图片题提醒等帮助文案，减少视觉噪音。
         * 只影响帮助小字，不隐藏按钮、题目、答案与正式提交风险确认。
         */
        SwitchRow("隐藏说明小字（熟练后收起引导）", state.hideHints) {
            state.hideHints = it
            settings.hideHints = it
        }

        HorizontalDivider(color = MaterialTheme.xxt.outlinePink)
        SectionTitle("数据")
        OutlinedButton(
            onClick = { confirmClear = true },
            shape = XxtDimens.pill,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("清空日志") }
        Spacer(Modifier.height(XxtDimens.spaceSm))
        /**
         * **恢复被隐藏的空课**（2026-11-07 加）。
         *
         * ## 为什么必须有这个
         *
         * 刷课页拉课程时会自动预检：判定"没章节"的课写进 `emptyCourseIds`，
         * **之后再也不显示**。
         *
         * 但预检有可能误判 —— 比如那一刻网络抖了、cookie 半失效、
         * 学习通临时返回空页面。一旦误判，**用户在界面上再也看不到那门课，
         * 而且没有任何入口能把它救回来**（`clearEmptyCourses()` 写了却没人调，
         * 实测代码里搜不到任何调用点）。
         *
         * 这等于"一次误判 = 永久丢课"，必须给用户一个撤销按钮。
         */
        OutlinedButton(
            onClick = { confirmRestoreEmpty = true },
            shape = XxtDimens.pill,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("恢复被隐藏的空课") }
        Text(
            "刷课时判定「没有章节」的课会被自动隐藏。如果某门课其实有内容、" +
                "只是当时网络或登录态出问题被误判，点上面的按钮把它们全部放回来。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.xxt.textSecondary,
        )
        Spacer(Modifier.height(XxtDimens.spaceSm))
        /**
         * **清除题目缓存**（2026-11-13 加）。
         *
         * 采集到的整卷题目会缓存 24 小时（用户要求「题目一般不变，别重复爬」）。
         * 但作业一旦被老师**重置/换题**，缓存里的旧题干、旧选项就全错 ——
         * 提交时 qid 对不上，或答案按旧题目写回。
         * 所以必须给一个手动作废入口。
         */
        OutlinedButton(
            onClick = { confirmClearPaperCache = true },
            shape = XxtDimens.pill,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("清除题目缓存") }
        Text(
            "题目采集后缓存 24 小时，重复扫描不再重新爬取（省时间、少触发风控）。" +
                "如果作业被老师重置或换过题，点上面清掉，下次会重新采集。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.xxt.textSecondary,
        )
        Spacer(Modifier.height(XxtDimens.spaceSm))
        Text(
            "作答结果默认只填不交：提交前必然弹预览，只有你确认才发请求。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.xxt.textSecondary,
        )
        Spacer(Modifier.height(XxtDimens.spaceLg))
        /**
         * 图 6（2026-11-05 Kimi 方案）：设置页底部空白处放萝莉头像，居中偏下。
         * 小尺寸 + 透明度 0.6，不干扰表单。
         */
        LoliImage(
            drawable = R.drawable.loli_6,
            size = 80.dp,
            alpha = 0.6f,
            shape = LoliCircle,
            contentDescription = "设置完成",
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空日志？") },
            text = { Text("只清掉本地日志，不影响学习通上的任何数据。") },
            confirmButton = {
                Button(onClick = {
                    state.clearLogs()
                    confirmClear = false
                }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }

    /**
     * **恢复被隐藏空课 —— 二次确认**（2026-11-07 加）。
     *
     * 恢复后需要重新去刷课页点「拉取我的课程」才会重新预检，
     * 这里把话说清楚，避免用户以为按钮没生效。
     */
    if (confirmRestoreEmpty) {
        AlertDialog(
            onDismissRequest = { confirmRestoreEmpty = false },
            title = { Text("恢复被隐藏的空课？") },
            text = {
                Text(
                    "会把「判定为没章节」而隐藏的课程全部放回列表。\n" +
                        "恢复后请回刷课页点一次「拉取我的课程」，让它们重新出现。\n\n" +
                        "（如果那些课确实没有章节，下次预检会把它们再隐藏一次）」",
                )
            },
            confirmButton = {
                Button(onClick = {
                    settings.clearEmptyCourses()
                    state.emptyCourseIds = emptySet()
                    state.addLog("shuake", "info", "已恢复被隐藏的空课（下次拉课程生效）")
                    confirmRestoreEmpty = false
                }) { Text("恢复") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRestoreEmpty = false }) { Text("取消") }
            },
        )
    }

    /**
     * **清除题目缓存确认**（2026-11-13 加）。
     *
     * 作业被老师重置 / 换过题时必须能作废旧缓存，
     * 否则会按旧题干作答、qid 对不上。
     */
    val ctx = androidx.compose.ui.platform.LocalContext.current
    if (confirmClearPaperCache) {
        AlertDialog(
            onDismissRequest = { confirmClearPaperCache = false },
            title = { Text("清除题目缓存？") },
            text = {
                Text(
                    "会删掉已缓存的整卷题目，下次扫描/作答时重新从学习通采集。\n\n" +
                        "什么时候该清：作业被老师重置、换过题、或题型/题数对不上时。\n" +
                        "平时不用清，缓存只保留 24 小时。",
                )
            },
            confirmButton = {
                Button(onClick = {
                    top.xxtauto.app.scan.PaperCache(ctx).clear()
                    state.paperQuestions = emptyList()
                    state.triageAuto = 0
                    state.triageManual = 0
                    state.triageByType = emptyMap()
                    state.addLog("scan", "info", "已清除题目缓存，下次会重新采集")
                    confirmClearPaperCache = false
                }) { Text("清除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearPaperCache = false }) { Text("取消") }
            },
        )
    }
}

/**
 * **Key 跨卸载备份卡片**（2026-11-05 新增）。
 *
 * 用户需求：「key 每次都要重新输入吗？能保存到本地，卸载重装也能读取」。
 *
 * 三种状态：
 *  1. 没存储权限 → 显示「开启权限」按钮，点了跳系统设置
 *  2. 有权限、已备份 → 显示备份路径 + 「立即备份」/「从备份恢复」
 *  3. 有权限、还没备份 → 显示「立即备份」按钮
 */
@Composable
private fun KeyStorageCard(
    settings: top.xxtauto.app.app.SettingsStore,
    state: AppState,
) {
    val ctx = LocalContext.current
    // 每次重组都重新查（用户可能在系统设置里刚授权回来）
    var granted by remember { mutableStateOf(top.xxtauto.app.app.KeyBackup.hasPermission(ctx)) }
    var backupMsg by remember { mutableStateOf<String?>(null) }
    var passphrase by remember { mutableStateOf(settings.backupPassphrase) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = XxtDimens.shapeMd,
        colors = CardDefaults.cardColors(
            containerColor = if (granted) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.xxt.urgentBg
            },
        ),
    ) {
        Column(Modifier.padding(XxtDimens.spaceMd)) {
            Text(
                if (granted) "Key 已能跨卸载保存" else "Key 卸载后会丢（未开权限）",
                style = MaterialTheme.typography.titleSmall,
                color = if (granted) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.xxt.urgentFg
                },
            )
            Spacer(Modifier.height(XxtDimens.spaceXs))
            Text(
                if (granted) {
                    "Key 会额外存到公共目录，卸载 App 也不会删。重装后自动读回来，不用重打。"
                } else {
                    "现在 Key 只在 App 私有目录里，一卸载就被系统删掉，重装要重新手打。" +
                        "开下面这个权限就能存到公共目录，卸载也保留。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (granted) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.xxt.urgentFg
                },
            )

            if (granted) {
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Text(
                    "备份位置：" + top.xxtauto.app.app.KeyBackup.describePath(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.textSecondary,
                )
                Spacer(Modifier.height(XxtDimens.spaceSm))
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("备份口令（换手机恢复用，可留空）") },
                    placeholder = { Text("留空 = 只在本机自动恢复；填了 = 换手机输同一口令也能恢复") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Text(
                    "⚠️ 口令只在备份/恢复那一刻用，不写进备份文件；请自己记牢，App 里看不回。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.textSecondary,
                )
            }

            backupMsg?.let {
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Spacer(Modifier.height(XxtDimens.spaceSm))
            if (granted) {
                Row(horizontalArrangement = Arrangement.spacedBy(XxtDimens.spaceSm)) {
                    OutlinedButton(
                        onClick = {
                            settings.backupPassphrase = passphrase
                            val pass = passphrase.ifBlank { null }
                            // 把当前所有厂商的 key 都刷一遍备份
                            var n = 0
                            top.xxtauto.app.llm.LlmProviders.all.forEach { p ->
                                val k = settings.apiKeyFor(p.id)
                                if (k.isNotBlank()) {
                                    top.xxtauto.app.app.KeyBackup.save(ctx, p.id, k, pass)
                                    n++
                                }
                            }
                            // 视觉（验证码）专用 Key 也一并备份
                            val captchaKey = settings.captchaApiKey
                            if (captchaKey.isNotBlank()) {
                                top.xxtauto.app.app.KeyBackup.save(
                                    ctx,
                                    top.xxtauto.app.app.SettingsStore.CAPTCHA_BACKUP_ID,
                                    captchaKey,
                                    pass,
                                )
                                n++
                            }
                            backupMsg = if (n > 0) "已备份 $n 份 Key（含视觉模型）" else "还没有可备份的 Key（先在上面填）"
                        },
                        shape = XxtDimens.pill,
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                    ) { Text("立即备份") }

                    OutlinedButton(
                        onClick = {
                            settings.backupPassphrase = passphrase
                            val n = settings.restoreKeysFromBackup(passphrase.ifBlank { null })
                            backupMsg = if (n > 0) {
                                "从备份恢复了 $n 个厂商的 Key，回上面看看"
                            } else {
                                "没找到可恢复的备份（或已是最新）"
                            }
                        },
                        shape = XxtDimens.pill,
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                    ) { Text("从备份恢复") }
                }
            } else {
                Button(
                    onClick = {
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                            // 跳系统的「所有文件访问权限」页
                            try {
                                val intent = Intent(
                                    android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:${ctx.packageName}"),
                                )
                                ctx.startActivity(intent)
                            } catch (_: Exception) {
                                // 有些 ROM 没有这个 action → 退到「应用详情页」
                                try {
                                    val i2 = Intent(
                                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:${ctx.packageName}"),
                                    )
                                    ctx.startActivity(i2)
                                } catch (_: Exception) {
                                    state.llmStatus = "打不开系统设置，请手动去「设置→应用→小嫂嫂助手→权限」开启"
                                    state.llmStatusOk = false
                                }
                            }
                        }
                    },
                    shape = XxtDimens.pill,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                ) { Text("开启「所有文件访问」权限") }
                Spacer(Modifier.height(XxtDimens.spaceXs))
                TextButton(
                    onClick = {
                        granted = top.xxtauto.app.app.KeyBackup.hasPermission(ctx)
                        if (!granted) backupMsg = "还是没权限，去系统设置里找「所有文件访问」或「存储」开一下"
                    },
                ) { Text("我开好了，重新检查") }
            }
        }
    }
}

@Composable
private fun StatusBanner(msg: String, ok: Boolean) {
    val bg = if (ok) MaterialTheme.xxt.doneBg else MaterialTheme.xxt.urgentBg
    val fg = if (ok) MaterialTheme.xxt.doneFg else MaterialTheme.xxt.urgentFg
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(XxtDimens.shapeSm)
            .background(bg)
            .border(XxtDimens.hairline, fg, XxtDimens.shapeSm)
            .padding(horizontal = XxtDimens.spaceSm, vertical = 6.dp),
    ) {
        Text(msg, style = MaterialTheme.typography.bodySmall, color = fg)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= 8) onChange(it.filter { c -> c.isDigit() }) },
        label = { Text(label) },
        singleLine = true,
        shape = XxtDimens.shapeMd,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/**
 * Base URL 的针对性提示。
 */
private fun baseUrlHint(providerId: String): String = when (providerId) {
    "ark" -> "火山方舟控制台的 OpenAI 兼容端点（这个就是官方地址，别改）"
    "doubao-local" -> "本机豆包代理的地址，默认 http://127.0.0.1:8811/v1"
    "sensenova" -> "商汤日日新的 OpenAI 兼容端点（实测可达）"
    "dashscope" -> "百炼兼容端点；新版要把 dashscope 换成 {WorkspaceId}.cn-beijing.maas.aliyuncs.com"
    else -> "OpenAI 兼容端点，例如 https://api.deepseek.com/v1"
}

/**
 * **分厂商的配置图文说明**（2026-11-04 加）。
 *
 * 用户要求：从打开网站 → 注册 → 拿到 API Key → 填进来，每个厂商一段。
 * 返回 null 表示该厂商不需要说明（比如 Ollama 是本地的、自定义是用户自己填）。
 */
private fun configGuide(providerId: String): String? = when (providerId) {
    "sensenova" ->
        "① 点上面的「去拿 Key ↗」打开商汤平台（或在电脑浏览器访问 platform.sensenova.cn）\n" +
        "② 用手机号注册一个账号（或直接登录）\n" +
        "③ 进入控制台后，找「API Key 管理」或「密钥管理」页面\n" +
        "④ 点「创建 API Key」（或「新建密钥」），复制生成的那串字符\n" +
        "⑤ 回到 App，粘到上面的「API Key」框里\n" +
        "⑥ 点「测试连接」，显示成功就能用了\n" +
        "手机浏览器可能打不开控制台（白屏），点「复制链接」发到电脑上弄"

    "dashscope" ->
        "① 点上面的「去拿 Key ↗」打开百炼控制台（或在电脑浏览器访问 bailian.console.aliyun.com）\n" +
        "② 用支付宝/阿里云账号登录（没账号就注册一个，免费）\n" +
        "③ 首次进入会提示「开通百炼服务」→ 点开通（免费，不扣费）\n" +
        "④ 在左侧菜单找「API Key 管理」→ 点「创建 API Key」\n" +
        "⑤ 复制生成的 Key（以 sk- 开头）\n" +
        "⑥ 回到 App，粘到上面的「API Key」框里\n" +
        "⑦ 点「测试连接」，显示成功就能用了\n" +
        "手机浏览器可能打不开控制台，点「复制链接」发到电脑上弄"

    "ark" ->
        "① 点上面的「去开通 + 拿 Key ↗」打开火山方舟控制台（或在电脑浏览器访问 console.volcengine.com）\n" +
        "② 用手机号注册火山引擎账号（或用已有账号登录）\n" +
        "③ 实名认证（必须，否则不能用）\n" +
        "④ 进入「方舟控制台」→ 左侧「开通管理」→ 找到 doubao-seed-2-1-lite → 点「开通」（免费额度）\n" +
        "⑤ 开通后，左侧「API Key 管理」→ 点「创建 API Key」→ 复制\n" +
        "⑥ 回到 App，粘到上面的「API Key」框里\n" +
        "⑦ 点「测试连接」，显示成功就能用了\n" +
        "这家要实名认证 + 开通模型，步骤比商汤多几步"

    "zhipu" ->
        "① 点上面的「去拿 Key ↗」打开智谱开放平台（或在电脑浏览器访问 bigmodel.cn）\n" +
        "② 用手机号注册一个账号（或直接登录）\n" +
        "③ 进入「用户中心」→「API Keys」页面\n" +
        "④ 点「添加新 API Key」→ 复制生成的 Key\n" +
        "⑤ 回到 App，粘到上面的「API Key」框里\n" +
        "⑥ 点「测试连接」，显示成功就能用了\n" +
        "免费档：文本 glm-4.7-flash、视觉 glm-4v-flash；\n" +
        "图片题请把「视觉模型」填 glm-4v-flash（国内直连，不用梯子）。\n" +
        "⚠️ glm-4.6v-flash 官方虽标「全免费」，但实测长期 429「访问量过大」，别用。"

    "siliconflow" ->
        "① 点上面的「去拿 Key ↗」打开硅基流动（或在电脑浏览器访问 cloud.siliconflow.cn）\n" +
        "② 用手机号/GitHub/Google 注册（注册就送额度）\n" +
        "③ 进入「账户管理」→「API 密钥」页面\n" +
        "④ 点「新建 API 密钥」→ 复制\n" +
        "⑤ 回到 App，粘到上面的「API Key」框里\n" +
        "⑥ 点「测试连接」，显示成功就能用了"

    "openrouter" ->
        "① 点上面的「去拿 Key ↗」打开 OpenRouter（或在电脑浏览器访问 openrouter.ai）\n" +
        "② 用 Google / GitHub 账号注册登录\n" +
        "③ 进入「Keys」页面 → 点「Create Key」\n" +
        "④ 复制生成的 Key（以 sk-or- 开头）\n" +
        "⑤ 回到 App，粘到上面的「API Key」框里\n" +
        "⑥ 模型名记得加 :free 后缀（如 deepseek/deepseek-chat:free）才是免费档"

    "ollama" ->
        "① 在电脑上安装 Ollama（ollama.com/download）\n" +
        "② 命令行运行 ollama pull qwen2.5:7b 拉一个模型\n" +
        "③ 确保 ollama serve 在运行（默认端口 11434）\n" +
        "④ Base URL 填 http://你电脑的IP:11434/v1（手机和电脑要在同一局域网）\n" +
        "⑤ API Key 随便填（Ollama 不校验，填 ollama 即可）\n" +
        "⑥ 模型名填你 pull 的那个（如 qwen2.5:7b）\n" +
        "这条只适合会装软件的同学，不会的话用上面那些免费厂商更简单"

    "custom" ->
        "你自己填一个 OpenAI 兼容的端点地址 + Key。\n" +
        "确保模型名和端点是对应的。"

    else -> null
}

/**
 * 厂商专属引导（标题 + 说明）。
 *
 * 豆包有两种接法，差别很大，必须讲清楚：
 *  - **官方（推荐）**：火山方舟 OpenAI 兼容端点，稳定、无封号风险，但要在控制台开通、
 *    模型名填接入点 ID（ep-xxxx）。
 *  - **本机代理**：自己手机上跑一个转发服务，把豆包 App 的请求转成 OpenAI 格式，
 *    App 直连 127.0.0.1。**不碰签名、不改包**，所以封号风险最低。
 */
private fun providerHint(providerId: String): Pair<String, String>? = when (providerId) {
    "dashscope" -> "阿里云百炼" to
        "① 控制台「API-KEY 管理」拿 Key（**新用户每个模型送 100 万 tokens**）\n" +
            "② Base URL 一般保持默认即可：\n" +
            "    https://dashscope.aliyuncs.com/compatible-mode/v1\n" +
            "③ 模型名：**deepseek-v4.1-flash 最快**（实测 2.4~3.1 秒、89% 准确率），\n" +
            "    qwen3.8-flash 也行（89% 但慢些）。点上方「拉取模型」能看到你账号可用的全部。\n" +
            "④ ⚠️ **Key 与地域绑定**，用错地域会报 invalid_api_key。"

    "ark" -> "豆包·官方（火山方舟）" to
        "① 打开火山方舟控制台 → 开通「豆包」服务 → 拿到 API Key\n" +
            "② 在「开通管理」里建一个**接入点**，拿到形如 ep-20240xxxx 的**接入点 ID**\n" +
            "③ 把它填到下面的「模型名」里（不是 doubao-pro 这种通用名，是你的 ep-xxx）\n" +
            "④ Base URL 保持默认即可"

    "doubao-local" -> "豆包·本机代理" to
        "在自己手机上跑一个「豆包 → OpenAI 兼容」的转发服务（端口 8811），\n" +
            "然后 App 直连 http://127.0.0.1:8811/v1 就能用豆包 App 里的额度。\n" +
            "这种方式**不修改 App、不伪造签名**，只是把请求转发一下，封号风险最低。"

    "sensenova" -> "商汤日日新（免费）" to
        "免费额度实测够用：sensenova-6.8-flash 在 9 道真实作业题上**准确率 89%**。\n" +
            "注意 kimi-k3 只能传 temperature=1，App 已自动处理。"

    else -> null
}

/**
 * **梯子注册链接**（2026-11-14 加）。
 *
 * 用户要求：给没有梯子的用户一个可买的地方，并带上自己的邀请码。
 * 展示在「视觉模型」配置区末尾，点击复制 + 打开浏览器。
 *
 * ⚠️ 只在**用户主动点击**时打开，不做任何后台自动跳转。
 */
private const val INVITE_URL = "https://miyaip.com/?invitecode=3579572"

/**
 * **极简 Markdown 渲染：只处理 `**粗体**`**（2026-11-15 加）。
 *
 * ## 为什么需要
 *
 * 设置页的说明文案里大量用 `**重点**` 标关键信息，
 * 但 Compose 的 `Text` 不解析 Markdown —— 那些 `**` 星号会**原样显示**出来：
 * ```
 * ⚠️ 若看到「Free quota exhausted / 403」，是**该模型
 * 在你账号下额度用完了**，
 * ```
 * 既难看又难读。
 *
 * ## 只支持 `**`
 *
 * 不需要完整 Markdown（没有链接/列表/代码块需求），
 * 用 `buildAnnotatedString` 按 `**` 切分即可，几十行搞定，不引第三方库。
 *
 * 规则：`**` 成对出现才加粗；落单的 `**` 原样保留（不会吃掉用户的字）。
 */
@Composable
private fun MarkdownLiteText(
    text: String,
    style: androidx.compose.ui.text.TextStyle,
    baseColor: androidx.compose.ui.graphics.Color,
    boldColor: androidx.compose.ui.graphics.Color,
) {
    val annotated = remember(text, baseColor, boldColor) {
        androidx.compose.ui.text.buildAnnotatedString {
            var i = 0
            var bold = false
            while (i < text.length) {
                val open = text.indexOf("**", i)
                if (open < 0) {
                    /** 剩余部分：按当前 bold 状态追加。 */
                    val rest = text.substring(i)
                    if (rest.isNotEmpty()) {
                        withStyle(
                            androidx.compose.ui.text.SpanStyle(
                                fontWeight = if (bold) {
                                    androidx.compose.ui.text.font.FontWeight.Bold
                                } else {
                                    null
                                },
                                color = if (bold) boldColor else baseColor,
                            ),
                        ) { append(rest) }
                    }
                    break
                }
                val seg = text.substring(i, open)
                if (seg.isNotEmpty()) {
                    withStyle(
                        androidx.compose.ui.text.SpanStyle(
                            fontWeight = if (bold) {
                                androidx.compose.ui.text.font.FontWeight.Bold
                            } else {
                                null
                            },
                            color = if (bold) boldColor else baseColor,
                        ),
                    ) { append(seg) }
                }
                /** 切换 bold，并跳过 `**` 本身。 */
                bold = !bold
                i = open + 2
            }
        }
    }
    Text(annotated, style = style, color = baseColor)
}