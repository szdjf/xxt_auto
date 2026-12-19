package top.xxtauto.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.background
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import top.xxtauto.app.app.AppState
import top.xxtauto.app.app.AppTab
import top.xxtauto.app.app.SettingsStore
import top.xxtauto.app.app.WorkRef
import top.xxtauto.app.llm.AnswerDraft
import top.xxtauto.app.ui.theme.XxtDimens
import top.xxtauto.app.ui.theme.xxt
import top.xxtauto.app.web.WebShell
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale

/**
 * 应用根界面。
 *
 * 关键设计：**WebView 始终挂载**，切到其它 Tab 时用原生页面"盖住"它，
 * 而不是把它从组合里移除——否则 WebView 会被销毁重建，登录态和页面位置全丢。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(
    shell: WebShell,
    state: AppState,
    settings: SettingsStore,
    onLogin: (username: String, password: String, captcha: String?) -> Unit,
    onFetchCaptcha: () -> Unit,
    onUseWebLogin: () -> Unit,
    /** 首次启动说明弹窗：同意 / 不同意（不同意由宿主退出 App）。 */
    onAgreeDisclaimer: () -> Unit,
    onDisagreeDisclaimer: () -> Unit,
    onRefreshWorklist: () -> Unit,
    onOpenHomework: (WorkRef) -> Unit,
    onSolve: () -> Unit,
    onStartQueue: (Set<String>) -> Unit,
    onSubmitDrafts: (List<AnswerDraft>) -> Unit,
    onCaptchaSubmit: (String) -> Unit,
    onCaptchaRefresh: () -> Unit,
    onShuakeLoadCourses: () -> Unit,
    onShuakeSelectCourse: (top.xxtauto.app.shuake.ShuakeCourse) -> Unit,
    onShuakeSelectChapter: (top.xxtauto.app.shuake.ShuakeChapter) -> Unit,
    onShuakeFetchCaptcha: () -> Unit,
    onShuakeLoadTasks: (String) -> Unit,
    onShuakeSetSpeed: (Int) -> Unit,
    onShuakePlay: () -> Unit,
    onShuakePause: () -> Unit = {},
    onShuakeNext: () -> Unit,
    onShuakeToggleAuto: (Boolean) -> Unit,
    /** 随课做题开关（FR-09c）：有章节测验就顺手做完。 */
    onShuakeToggleDoWork: (Boolean) -> Unit,
    /** 打开网页让用户自己点课程（抓 enc）。 */
    onShuakeOpenWeb: () -> Unit,
    /**
     * **长按一门课 → 归档 / 取消归档**（2026-12-01 加，需求二 / 需求三）。
     *
     * 主列表和两个归档区里的课都走这同一个回调；
     * 改哪个集合、要不要回写持久化，由宿主决定。
     */
    onShuakeArchiveCourse: (top.xxtauto.app.shuake.ShuakeCourse, top.xxtauto.app.shuake.CourseArchiveAction) -> Unit,
    /** 长按提示条被用掉（首次长按触发 / 点「知道了」）。 */
    onShuakeHintDismissed: () -> Unit,
    onTestConnection: () -> Unit,
    onFetchModels: () -> Unit,
    /** 测试视觉（验证码/图片题）模型连接（2026-11-28 加）。 */
    onTestVision: () -> Unit = {},
) {
    /**
     * **首次启动的使用说明 / 风险告知**（2026-11-04 加）。
     *
     * ⚠️ **必须放在函数最前面**：下面未登录分支有 `return`（L77 起），
     *    如果放末尾，全新安装时 `!state.loggedIn` 会直接 return，
     *    弹窗根本走不到（实测踩坑：弹窗没出现，界面直接是登录页）。
     *
     * 盖住下面所有界面，`onDismissRequest` 为空（不可跳过）。
     * 只有 `state.showDisclaimer` 为 true 时出现；同意后宿主写持久化并置 false。
     */
    if (state.showDisclaimer) {
        DisclaimerDialog(
            onAgree = onAgreeDisclaimer,
            onDisagree = onDisagreeDisclaimer,
        )
        return
    }

    // 未登录时先给自绘登录页（或用户主动选择的网页登录）
    // ⚠️ **但 needsSetup 优先**：新用户还没配 Key 时，即使没登录也先进设置页
    //    （不然新用户看到登录页，不知道还要配 Key）
    //
    // ⚠️ **uiPreview 再优先**（2026-11-05 加）：`SettingsStore.uiPreview = true` 时
    //    跳过登录判定，直接进主界面。用途是纯 UI 视觉验收（agent 上机截图检查排版），
    //    不涉及任何网络/账号操作。默认 false，正常用户完全看不到这个路径。
    //
    // ⚠️ **needsSetup 现在只挡"真·新用户"**（2026-11-05 修）。
    //    用户反馈：「我这APP进去直接到设置页了，没让我登录，啥也拉取不了，也没地方让我登录」。
    //    根因：只要没登录 + 有 Key，就会进主界面；但**没登录时主界面什么都拉不到**。
    //    所以这里保持不变（有 Key 就进主界面），**但设置页顶部现在有登录状态卡片**
    //    （见 SettingsScreen 顶部），用户永远能在那找到登录入口。
    if (!state.loggedIn && !state.showWebLogin && !state.needsSetup && !settings.uiPreview) {
        if (!state.sessionChecked) {
            // 首次启动正在判定会话：给一个极简等待态，避免闪一下登录页
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("作业助手", style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(XxtDimens.spaceSm))
                    Text(
                        "正在检查登录状态…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            return
        }
        LoginScreen(
            state = state,
            onLogin = onLogin,
            onFetchCaptcha = onFetchCaptcha,
            onUseWebLogin = onUseWebLogin,
        )
        return
    }

    /**
     * **导航栏只显示 5 个 tab**（2026-11-05）。
     *
     * 用户原话：「题型检测不要放在导航栏了把…扫描也是别再导航栏了」。
     *
     * Scan / Triage 从总览页的入口进（筛选栏「有空题」/ 每份作业「看题型 ›」），
     * 它们不是顶层功能，不该占导航栏位。
     */
    val tabs = AppTab.NAV_TABS

    /**
     * 当前选中 tab 在导航栏里的下标。
     *
     * ⚠️ 不能直接用 `state.tab.ordinal` —— 因为 Scan/Triage 在枚举里但不在 tabs 里，
     *    ordinal 会和实际下标错位（比如停在 Scan 时导航栏会高亮错别的 tab）。
     *    找不到时回落到 0（总览），这样从扫描/题型页返回时导航栏不会乱跳。
     */
    val selectedTabIndex = tabs.indexOf(state.tab).takeIf { it >= 0 } ?: 0

    /**
     * 隐藏 WebView 的暂停策略。
     *
     * ⚠️ **2026-11-04 改成"永不暂停"**：删掉「学习通」分页后，用户**看不到** WebView 了，
     * 但它仍然是整个 App 的唯一执行层 —— 登录、采集整卷、提交、刷课全在里面。
     *
     * 之前的策略是「设置/日志页 → `setPaused(true)`」（加载 about:blank 省资源）。
     * 现在不能这么做了：
     *  - 用户在设置页改完 Key，回来点「让 AI 做」时 WebView 还在 about:blank → 采集失败；
     *  - 刷课的自动推进循环跑在页面里，暂停就等于把它掐了。
     *
     * 代价是 WebView 常驻内存（约 80~120MB）。但这是必要的 —— 它本来就是这个 App 的引擎。
     * （MIUI 杀进程的问题已在 `setPaused` 的注释里记录过；实测常驻比反复暂停/恢复更稳。）
     */
    LaunchedEffect(Unit) {
        shell.setPaused(false)
    }

    Scaffold(
        topBar = {
            // 网页登录模式下不显示顶栏和 tab 栏（把整屏让给网页）
            if (!state.showWebLogin) {
            Column {
                /**
                 * **删掉重复的大标题**（2026-11-05 按 Kimi 评审改）。
                 *
                 * Kimi 原话（总览页第 5 条）：
                 * 「顶部 28sp 大标题『总览』与 Tab 首项『总览』同名重复，
                 * 纵向浪费约 56dp -> 删掉大标题，TabRow 直接上提贴状态栏」。
                 *
                 * 确认页、刷课页、设置页同理 —— Tab 已经承担了「我在哪一页」的定位职责，
                 * 上面再写一遍纯属浪费首屏。
                 *
                 * ⚠️ 用 Spacer 占住状态栏高度而不是直接删掉整个 topBar：
                 *    否则 TabRow 会被系统状态栏（时间/电量）压住。
                 */
                Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
                /**
                 * ⚠️ **用 ScrollableTabRow，不用 TabRow**（2026-11-04 修）。
                 *
                 * 原来 6 个 tab（学习通/总览/确认/刷课/设置/日志）挤在固定宽度的 TabRow 里，
                 * 每个 tab 只分到约 75dp —— 「学习通」三个字放不下就折成两行，
                 * 导航栏高度被顶高、看着很丑（用户截图反馈）。
                 *
                 * ScrollableTabRow 让每个 tab 按内容自适应宽度，装不下就横向滚动。
                 * ⚠️ `edgePadding = 0.dp`：默认值会加 52dp 的左右留白，
                 *    6 个 tab 本来就不宽，加了更挤。
                 */
                ScrollableTabRow(
                    selectedTabIndex = selectedTabIndex,
                    containerColor = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.primary,
                    edgePadding = 0.dp,
                ) {
                    tabs.forEach { tab ->
                        val selected = state.tab == tab
                        Tab(
                            selected = selected,
                            onClick = { state.tab = tab },
                            text = {
                                Text(
                                    tab.label,
                                    // 永不换行：宁可稍微挤一点，也不要折成两行
                                    maxLines = 1,
                                    softWrap = false,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (selected) {
                                        FontWeight.SemiBold
                                    } else {
                                        FontWeight.Normal
                                    },
                                )
                            },
                            selectedContentColor = MaterialTheme.colorScheme.primary,
                            unselectedContentColor = MaterialTheme.xxt.tabInactive,
                        )
                    }
                }
                if (state.progress in 1..99) {
                    LinearProgressIndicator(
                        progress = { state.progress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                /**
                 * **后台任务置顶横幅**（2026-11-05 需求1）。
                 *
                 * 用户原话：「AI答题时点导航栏跳转页面后加一个置顶的一条提示
                 * 让我知道AI在后台自动答题或者其他形式」。
                 *
                 * 位置：tab 栏下方、内容区上方，无论切到哪个 tab 都常驻可见。
                 * 有 bgTaskLabel 才显示 → 任务结束后自动消失。
                 */
                state.bgTaskLabel?.let { label ->
                    BgTaskBanner(label = label, detail = state.bgTaskDetail)
                }
            }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            /**
             * **WebView 的可见性控制**（2026-11-04）。
             *
             * ⚠️ 血泪教训：Compose 的遮罩层（Surface）和 `Modifier.alpha(0f)` **都挡不住 WebView**。
             *    WebView 内部是**独立的 SurfaceView 层**，由系统合成器直接画到屏幕上，
             *    Compose 的绘制既不裁剪它、也不受 alpha 影响。
             *    实测：切到总览页后，屏幕底部 y=1928 处仍然露出学习通网页自己的底部导航栏。
             *
             * ⇒ 唯一可靠的做法是**改 View 的可见性**。
             *
             * ⚠️ 两种可见性的区别很关键：
             *  - `INVISIBLE`：不显示，但**JS 照跑**（仍在视图树、仍参与布局）→ 采集/提交/刷课靠它
             *  - `GONE`：完全不参与合成，**但 JS 也不跑** → 只能用于纯原生页
             *
             * 所以：需要网页干活的三页用 INVISIBLE，设置/日志用 GONE。
             */
            /**
             * **网页登录模式**（2026-11-04 修死按钮）。
             *
             * `showWebLogin=true` 时把隐藏 WebView **真的显示出来**，并且不盖遮罩：
             * 同学第一次装、自绘登录卡验证码时，这是唯一的退路 —— 得让他能看见网页、
             * 能自己点输入框、能过滑块。
             *
             * ⚠️ 正常状态下 WebView 是 INVISIBLE/GONE（见下面），用户看不到。
             *    只有这个开关打开时才 VISIBLE + 不盖遮罩。
             */
            if (state.showWebLogin || state.showShuakeWeb) {
                AndroidView(
                    factory = { shell.webView },
                    modifier = Modifier.fillMaxSize(),
                    update = { view -> view.visibility = android.view.View.VISIBLE },
                )
                // 顶部一条返回栏（不盖住网页内容，只在顶部）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            state.showWebLogin = false
                            state.showShuakeWeb = false
                        },
                    ) {
                        Text(
                            if (state.showShuakeWeb) "‹ 返回刷课" else "‹ 返回账号登录",
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (state.showShuakeWeb) {
                            "点一次那门课，进到章节页就算成功"
                        } else {
                            "在学习通网页里登录，成功后会自动回到这里"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                val needWebRunning = state.tab == AppTab.Overview ||
                    state.tab == AppTab.Preview ||
                    state.tab == AppTab.Shuake
                AndroidView(
                    factory = { shell.webView },
                    modifier = Modifier.fillMaxSize(),
                    update = { view ->
                        view.visibility = if (needWebRunning) {
                            android.view.View.INVISIBLE
                        } else {
                            android.view.View.GONE
                        }
                    },
                )

                // 兜底遮罩：压住隐藏的 WebView，显示原生页面
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    when (state.tab) {
                        AppTab.Overview -> OverviewScreen(
                            state = state,
                            onRefresh = onRefreshWorklist,
                            onOpenOnline = { /* 学习通分页已删除，按钮改为刷新列表 */ onRefreshWorklist() },
                            onOpenHomework = onOpenHomework,
                            onSolve = onSolve,
                            onStartQueue = onStartQueue,
                        )
                        AppTab.Settings -> SettingsScreen(
                            settings = settings,
                            state = state,
                            onTestConnection = onTestConnection,
                            onFetchModels = onFetchModels,
                            onTestVision = onTestVision,
                            onGoLogin = {
                                /**
                                 * 去登录（2026-11-05 加）。
                                 *
                                 * 用户反馈：「没地方让我登录」。
                                 *
                                 * 这里做三件事：
                                 *  1. 清掉「新用户」标记（否则登录页会被 needsSetup 挡掉）
                                 *  2. 标记会话已判定（跳过"正在检查登录状态"的等待态）
                                 *  3. 置 `showWebLogin = true` → **直接进网页登录页**
                                 *     （自绘登录页在部分账号上会失败，网页登录更稳）
                                 */
                                state.needsSetup = false
                                state.sessionChecked = true
                                state.showWebLogin = true
                            },
                            onLogout = {
                                // 退出登录：清 cookie → 回到未登录态（下次启动重新判定）
                                shell.clearSession()
                                // 同时清掉这个账号的课程/作业缓存与内存列表（2026-12-16）
                                state.onAccountReset?.invoke()
                                state.loggedIn = false
                                state.sessionChecked = true
                            },
                        )
                        AppTab.Scan -> ScanScreen(
                            state = state,
                            onStart = { state.scannerRunner?.start() },
                            onPause = { state.scannerRunner?.pause() },
                            onResume = { state.scannerRunner?.resume() },
                            onStop = { state.scannerRunner?.stop() },
                            onOpenWork = { r ->
                                /**
                                 * 点扫描结果 → **直接打开那份作业**（2026-11-05）。
                                 *
                                 * ⚠️ 必须同时切回总览页：
                                 * 扫描页是个列表，光调 `openHomework` 只会在**隐藏的 WebView** 里
                                 * 加载页面，用户看到的还是扫描列表 —— 会以为"点了没反应"。
                                 * 切到总览页后，那边会显示"这份作业：N 题能自动做"，
                                 * 并且有「让 AI 做」按钮，才是完整的"去补题"路径。
                                 */
                                r.ref?.let { ref ->
                                    onOpenHomework(ref)
                                    state.tab = AppTab.Overview
                                }
                            },
                        )
                        AppTab.Triage -> TriageScreen(
                            state = state,
                            onBack = { state.tab = AppTab.Overview },
                        )
                        AppTab.Preview -> PreviewScreen(
                            state = state,
                            drafts = state.drafts,
                            onSubmit = onSubmitDrafts,
                            onBack = { state.tab = AppTab.Overview },
                            onCaptchaSubmit = onCaptchaSubmit,
                            onCaptchaRefresh = onCaptchaRefresh,
                            /**
                             * ⚠️ **必须带上 `forceRealSubmit`**（2026-11-15 修）。
                             *
                             * 用户反馈：从「重做/低分」进去点保存，
                             * 按钮写「不占次数」但实际是**正式提交**（消耗一次重做机会）。
                             *
                             * 因为这里原来只读设置开关，不知道代码里还有
                             * 「已交/可重做作业强制转正式提交」这条逻辑。
                             */
                            submitForReal = settings.submitForReal || state.forceRealSubmit,
                        )
                        AppTab.Shuake -> ShuakeScreen(
                            state = state.shuake,
                            onLoadCourses = onShuakeLoadCourses,
                            onSelectCourse = onShuakeSelectCourse,
                            onSelectChapter = onShuakeSelectChapter,
                            onFetchCaptcha = onShuakeFetchCaptcha,
                            onLoadTasks = onShuakeLoadTasks,
                            onSetSpeed = onShuakeSetSpeed,
                            onPlay = onShuakePlay,
                            onPause = onShuakePause,
                            onNext = onShuakeNext,
                            onToggleAuto = onShuakeToggleAuto,
                            onToggleDoWork = onShuakeToggleDoWork,
                            /** 2026-12-19：档位解释小字跟随「隐藏说明小字」总开关。 */
                            hideHints = state.hideHints,
                            /** 2026-12-19：没配模型时「随课做题」置灰。 */
                            apiKeyConfigured = state.apiKeyConfigured,
                            onOpenWebToLearn = onShuakeOpenWeb,
                            onArchiveCourse = onShuakeArchiveCourse,
                            onDismissLongPressHint = onShuakeHintDismissed,
                            /**
                             * **返回课程列表**（2026-11-07，问题④）。
                             *
                             * 用户不想「大退重进」，这里只清掉"当前选中的课程/章节"，
                             * 回到已加载的课程列表 —— 课程数据不动，秒回。
                             */
                            onBackToChapters = {
                                state.shuake.selectedCourse = null
                                state.shuake.selectedChapter = null
                                state.shuake.chapters = emptyList()
                                state.shuake.tasks = emptyList()
                                state.shuake.inStudyPage = false
                                state.shuake.courseEnc = null
                                /**
                                 * ⚠️⚠️ **必须同时停掉注入脚本的自动刷课**（2026-11-13 修）。
                                 *
                                 * ## 修的 bug
                                 *
                                 * 用户反馈：「打开视频播放了，让他自动刷课，现在突然停了」，
                                 * 截图同时出现矛盾状态：
                                 * - 状态栏「共 24 门课，选一门开始」（课程列表态）
                                 * - 任务列表却还有 `1.2.mp4 视频`
                                 * - 控制台「本节没有视频播放器（文档类）」
                                 *
                                 * ## 根因
                                 *
                                 * 这里只清了**宿主**状态，没告诉**注入脚本**停下来。
                                 * 脚本里的 `autoTimer` 还在旧页面上每 3 秒跑一轮，
                                 * 继续上报 `shuakeTasks` / `shuakeSpeed` →
                                 * 宿主刚清空的 `tasks` 又被填回来 → 界面变成
                                 * "半列表半播放"的僵尸态。
                                 *
                                 * 页面已不是学习页，`video` 自然找不到 → `videoCount=0`
                                 * → autoTick 什么都不做 → 用户看到就是"停了"。
                                 *
                                 * ## 现在
                                 *
                                 * 回列表 = 彻底退出刷课：
                                 * `onShuakeToggleAuto(false)` 会下发 `shuakeAuto{on:false}`
                                 * 停掉脚本定时器，并清宿主侧的自动刷课状态。
                                 */
                                onShuakeToggleAuto(false)
                                /** 回列表时清掉"拉取中"标记，否则下次进来会误判失败。 */
                                state.shuake.chapterFetchStarted = false
                                state.shuake.phase = "选课程"
                                state.shuake.statusText = "共 ${state.shuake.courses.size} 门课，选一门开始"
                                state.addLog("shuake", "debug", "返回课程列表（不清课程数据）")
                            },
                        )
                        AppTab.Logs -> LogScreen(state)
                    }
                }
            }
        }

    /**
     * 验证码全局弹窗（2026-11-09 加）。
     *
     * 用户要求：弹了要提醒。
     *
     * 放在 ShuakeScreen 里实测不弹（那段代码在 Column 内、
     * 且只有刷课 tab 可见时才重组）。放这里无论用户在哪个 tab 都能弹。
     */
    GlobalCaptchaDialog(state, onShuakeLoadTasks)
    }

    /**
     * **后台任务完成弹窗**（2026-11-05 需求1）。
     *
     * 用户原话：「答完发弹窗，点弹窗一键跳转」。
     * 点「一键跳转」直接切到目标页（如预览页去确认答案）。
     */
    state.taskDoneDialog?.let { dlg ->
        AlertDialog(
            onDismissRequest = { state.taskDoneDialog = null },
            title = { Text(dlg.title) },
            text = { Text(dlg.body) },
            confirmButton = {
                Button(
                    onClick = {
                        state.taskDoneDialog = null
                        state.tab = dlg.target
                    },
                    shape = XxtDimens.pill,
                ) { Text("一键跳转") }
            },
            dismissButton = {
                TextButton(onClick = { state.taskDoneDialog = null }) { Text("稍后") }
            },
        )
    }

    /**
     * **会话失效提示弹窗**（2026-11-05 加）。
     *
     * 用户要求：「这个要显示提醒啊，一旦失效就直接退出
     * （不是强制退出 app 而是退出 app 中的登录）让重新登陆」。
     *
     * 行为：登录态失效时自动弹出，点「去登录」直接进网页登录页。
     * ⚠️ 这个弹窗**不可忽略**（onDismissRequest 也跳转到登录）——
     *    因为失效后留在主界面什么都拉不到，只会让用户困惑。
     */
    if (state.sessionExpired) {
        AlertDialog(
            onDismissRequest = { /* 必须点按钮，不能点外面消掉 */ },
            title = { Text("学习通登录已失效") },
            text = {
                Text(
                    "登录信息过期了（可能长时间未用，或在别处登录过）。\n" +
                        "App 内的登录已退出，重新登录后就能继续拉作业和刷课。",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        state.sessionExpired = false
                        state.showWebLogin = true
                    },
                    shape = XxtDimens.pill,
                ) { Text("去重新登录") }
            },
            dismissButton = {
                // 允许稍后自己点登录页，但先清掉标记避免重复弹窗
                TextButton(onClick = { state.sessionExpired = false }) { Text("稍后") }
            },
        )
    }

    // ── App 内更新弹窗（2026-12-11 加）──────────────────────────────
    // 启动时后台查 GitHub Release（MainActivity）；有新版非空 → 这里弹窗。
    // 「立即更新」→ 下载中显示进度 → 下载完调系统安装器覆盖安装（不用卸载）。
    // 没装应用权限时先跳系统设置授权，授权回来再点一次即可。
    val upd = state.updateInfo
    if (upd != null) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val downloading = state.updateProgress >= 0f
        /**
         * **界面重建后接上进行中的更新下载**（2026-12-16）。
         *
         * App 切后台再回来（Activity 重建 / 进程被杀），原来进度和回调全丢，
         * 对话框又变回「立即更新」，再点就重下。这里在对话框出现时重新接上。
         */
        val onProg: (Float) -> Unit = { state.updateProgress = it }
        val onDone: (java.io.File?) -> Unit = { file ->
            state.updateProgress = -1f
            if (file != null) {
                state.updateInfo = null
                top.xxtauto.app.app.AppUpdater.installApk(ctx, file)
            } else {
                state.updateError = "下载失败，请检查网络后重试（或去设置页手动下载）"
            }
        }
        androidx.compose.runtime.LaunchedEffect(upd.versionCode) {
            top.xxtauto.app.app.AppUpdater.reattach(ctx, upd, onProgress = onProg, onDone = onDone)
        }
        AlertDialog(
            onDismissRequest = {
                if (!downloading) {
                    top.xxtauto.app.app.AppUpdater.markSkipped(ctx, upd.versionCode)
                    state.updateInfo = null
                }
            },
            title = { Text("发现新版本 v${upd.versionName}") },
            text = {
                Column {
                    Text(
                        "不用卸载，直接在 App 里更新就行（登录和 Key 都保留）。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (upd.releaseNotes.isNotBlank()) {
                        Spacer(Modifier.height(XxtDimens.spaceSm))
                        Text(
                            upd.releaseNotes,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 8,
                        )
                    }
                    if (downloading) {
                        Spacer(Modifier.height(XxtDimens.spaceSm))
                        LinearProgressIndicator(
                            progress = { state.updateProgress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(XxtDimens.spaceXs))
                        Text(
                            "正在下载…${(state.updateProgress * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    state.updateError?.let { err ->
                        Spacer(Modifier.height(XxtDimens.spaceSm))
                        Text(
                            err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !downloading,
                    onClick = {
                        if (!top.xxtauto.app.app.AppUpdater.canInstall(ctx)) {
                            top.xxtauto.app.app.AppUpdater.requestInstallPermission(ctx)
                            state.updateError = "请在系统设置里允许「安装未知来源应用」，回来再点一次「立即更新」"
                            return@Button
                        }
                        state.updateError = null
                        state.updateProgress = 0f
                        top.xxtauto.app.app.AppUpdater.downloadApk(ctx, upd, onProgress = onProg, onDone = onDone)
                    },
                    shape = XxtDimens.pill,
                ) { Text(if (downloading) "下载中…" else "立即更新") }
            },
            dismissButton = {
                TextButton(
                    enabled = !downloading,
                    onClick = {
                        top.xxtauto.app.app.AppUpdater.markSkipped(ctx, upd.versionCode)
                        state.updateInfo = null
                    },
                ) { Text("稍后") }
            },
        )
    }
}

/**
 * 后台任务横幅（2026-11-05 需求1）。
 *
 * 一行粉底：转圈 + 「AI 正在自动答题」+ 细节进度。
 * 无交互（不可点），纯粹告知 —— 用户切到别的 tab 也知道后台在跑。
 */
@Composable
private fun BgTaskBanner(label: String, detail: String?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFFFFE4EC))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            color = MaterialTheme.colorScheme.primary,
            strokeWidth = 2.dp,
        )
        Spacer(Modifier.height(0.dp))
        Column(Modifier.padding(start = 10.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.xxt.brandDeep,
                maxLines = 1,
            )
            if (!detail.isNullOrBlank()) {
                Text(
                    detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.containerMuted,
                    maxLines = 1,
                )
            }
        }
    }
}


/**
 * **验证码全局弹窗**（2026-11-09 加）。
 *
 * ## 需求
 *
 * 用户原话：「这个验证码它网页没弹就被让我输入了，弹了你再在手机发消息提醒
 * 然后 app 中弹窗啥的」
 *
 * ## 为什么放 AppRoot 而不是 ShuakeScreen
 *
 * 先放在 `ShuakeScreen` 里实测**不弹** —— 那段代码在 `Column` 内，
 * 且只有刷课 tab 可见时才重组；而验证码常常是在页面导航过程中到达的。
 *
 * 放这里：只要 App 在前台，无论用户在哪个 tab 都会弹。
 *
 * ## 触发
 *
 * `state.shuake.captchaAlertSeq` 每次**收到新验证码图**就自增；
 * 用 `lastShownSeq` 记住"上次弹过的序号"，序号变大就弹一次。
 * 用序号而不是布尔值，是为了**连续两次验证码也能各弹一次**。
 */
@Composable
private fun GlobalCaptchaDialog(
    state: AppState,
    onLoadTasks: (String) -> Unit,
) {
    val sk = state.shuake
    var lastShownSeq by remember { mutableStateOf(0) }
    var show by remember { mutableStateOf(false) }

    if (sk.captchaAlertSeq > lastShownSeq) {
        lastShownSeq = sk.captchaAlertSeq
        show = true
    }
    /** 只在状态真的变化时打日志（避免每帧刷屏）。 */
    LaunchedEffect(show, sk.captchaAlertSeq) {
        android.util.Log.d(
            "XXT",
            "[captchaDlg] show=$show seq=${sk.captchaAlertSeq} last=$lastShownSeq " +
                "input=${sk.captchaInput} bytes=${sk.chapterCaptchaBytes?.size ?: -1}",
        )
    }

    /** 同步给 ShuakeState，让章节页的验证码输入区在弹窗打开时隐藏。 */
    LaunchedEffect(show) {
        sk.captchaDialogShowing = show
    }

    if (!show) return

    val bmp = remember(sk.chapterCaptchaBytes) {
        sk.chapterCaptchaBytes?.let {
            runCatching {
                android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size)
            }.getOrNull()?.asImageBitmap()
        }
    }

    AlertDialog(
        onDismissRequest = { show = false },
        title = { Text("学习通要验证码") },
        text = {
            Column {
                Text(
                    "刷课被要求输入验证码，照着下图输入后提交即可。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(XxtDimens.spaceSm))
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = "验证码",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp),
                    )
                } else {
                    Text(
                        "（验证码图还没到，等一秒或回刷课页点「点我获取验证码图」）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.xxt.textSecondary,
                    )
                }
                Spacer(Modifier.height(XxtDimens.spaceSm))
                OutlinedTextField(
                    value = sk.captchaInput,
                    onValueChange = {
                        sk.captchaInput = it.filter { c -> c.isLetterOrDigit() }.take(8)
                    },
                    label = { Text("验证码（注意大小写）") },
                    singleLine = true,
                    shape = XxtDimens.shapeMd,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (sk.captchaInput.isNotBlank()) {
                    Spacer(Modifier.height(XxtDimens.spaceXs))
                    Text(
                        "已自动识别填好（" + sk.captchaInput + "），核对无误直接点「提交」。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                show = false
                onLoadTasks(sk.captchaInput.trim())
            }) { Text("提交") }
        },
        dismissButton = {
            TextButton(onClick = { show = false }) { Text("稍后") }
        },
    )
}
