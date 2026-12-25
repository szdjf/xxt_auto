package top.xxtauto.app.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import top.xxtauto.app.llm.LlmProviders
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import top.xxtauto.app.llm.AnswerDraft

/** 顶层分页。 */
/**
 * 底部分页。
 *
 * 2026-11-04 删掉了「学习通」分页（用户要求）。
 *
 * 原因：那个分页是把学习通的原始网页直接展示出来，但对普通用户完全没用 ——
 * 用户的原话：「这个收件箱根本打不开呀，要不这个学习通这个从导航栏删掉？感觉没啥用啊，
 * 登录之后直接进入我们这个 app 的页面吧」。
 * 而且实测：有些页面（收件箱）在 WebView 里根本打不开（白屏）。
 *
 * 但 WebView 本身必须保留 —— 它是隐藏层：登录、采集整卷、提交、刷课全都靠它。
 * 删掉的只是"让用户看见它"的那个入口。见 AppRoot 里 AndroidView 的注释。
 */
/**
 * 应用分页（2026-11-05 精简）。
 *
 * ## 为什么把 Scan / Triage 从导航栏撤掉
 *
 * 用户原话：「题型检测不要放在导航栏了把，直接点击之后在总览中进入一个页面，
 * 然后扫描也是别再导航栏了，直接在如图这样把」——
 * 他指的是总览页筛选栏右侧那个「有空题」按钮。
 *
 * 理由：Scan（扫描）和 Triage（题型检测）都是**作业的附属视图**，
 * 不是独立的顶层功能。放在主导航里让 5 个 tab 挤成 7 个，
 * 每页只剩 75dp，还看不出它们和某份作业的关系。
 *
 * 现在：
 *  - 扫描 → 从总览筛选栏的「有空题」进入（`Scan` 仍在枚举里，只是不显示在 tab 栏）
 *  - 题型检测 → 从每份作业的「看题型 ›」进入（同上）
 *
 * ⚠️ 枚举值**保留**：内部 `state.tab = AppTab.Scan` 仍然可用，
 *    只是 `NAV_TABS` 里没有它 —— 用户从筛选栏/看题型进去，用返回键回总览。
 */
enum class AppTab(val label: String) {
    Overview("总览"),
    Scan("扫描"),
    Triage("题型检测"),
    Preview("确认"),
    Shuake("刷课"),
    Settings("设置"),
    Logs("日志"),
    ;

    companion object {
        /**
         * **导航栏实际显示的 tab**（2026-11-05）。
         *
         * Scan / Triage 不在里面 —— 它们从总览页的入口进入（见 [AppTab] 注释）。
         */
        val NAV_TABS: List<AppTab> = listOf(
            Overview,
            Preview,
            Shuake,
            Settings,
            Logs,
        )
    }
}

data class LogItem(
    val ts: Long,
    val source: String,
    val level: String,
    val msg: String,
)

/**
 * 一份作业（来自隐藏 WebView 里注入脚本对 `work/stu-work` 的解析，见 `src/adapters/chaoxing/worklist.ts`）。
 * 字段与真实页面一一对应，改页面时只改 TS 侧解析。
 */
data class HomeworkItem(
    val index: Int,
    val title: String,
    /** 原始状态文本：未提交 / 待批阅 / 待重做 / 已完成。 */
    val status: String,
    /** 归一化状态：todo / pending / **redo** / done / unknown。 */
    val statusKind: String,
    val course: String,
    /** 剩余时间原始文本，如「剩余630小时26分钟」。 */
    val left: String,
    /** 剩余分钟数；解析不出为 -1。 */
    val leftMinutes: Int,
    val taskrefId: String?,
    /** 32 位一次性令牌，进入作业必需。 */
    val encTask: String?,
    val url: String?,
    /** 打开这份作业需要的全套参数（从列表页的 li[data] 解析）。 */
    val ref: WorkRef? = null,
    /**
     * **交完还能不能改**（2026-11-04 新增）。
     *
     * 用户需求：「这个可不可以修改答案能不能也显示到每个作业上面，到时候我能知道
     * 要不要让ai全权负责，他写得不好就算我交了也有挽回的余地」。
     *
     * 取值：
     *  - edit = 有「修改答案」按钮 → **交完能补救**，可以放心让 AI 交
     *  - redo = 有「重做」按钮 → 能重做（但看 redoLeft 次数）
     *  - lock = 只能看详情 → **改不了**，AI 交错了就没辙
     *  - open = 还没交 → 随便做
     *  - null = 还没探测到
     */
    val modifiable: String? = null,
    /** 「重做」还能用几次（只有 modifiable == "redo" 时有意义）。 */
    val redoLeft: Int? = null,
    /** **上次成绩**（2026-11-14 加，详情页解析；null=还没探测到）。 */
    val score: Double? = null,
) {
    val isTodo: Boolean get() = statusKind == "todo"

    /**
     * 「待重做」—— 老师把作业打回了，可以重新作答。
     *
     * ⚠️ 这一档**必须单独显示**（实测 2026-11-04）：
     *    之前它落到 unknown，在总览页混在"已交"里 → 用户以为没机会了。
     */
    /**
     * 可重做（2026-11-14 二次收窄）。
     *
     * ## 现在的归属
     *
     * | 状态 | 归到哪 | 理由 |
     * |---|---|---|
     * | `statusKind == "redo"`（列表页就标重做） | **「重做」** | 列表页明说能重做 |
     * | `modifiable == "redo"`（老师打回） | **「低分」** | 打回就是要重做提分 |
     * | `modifiable == "edit"`（交后还能改） | **「低分」** | 能改分就值得再看 |
     *
     * ⚠️ 用户反馈：截图里「老师已打回，可以重新作答」的作业出现在「重做」，
     *    但应该进「低分」—— 打回本质是"分不够，重做提分"。
     */
    val isRedo: Boolean get() = statusKind == "redo"

    /** 24 小时内截止（已在倒计时文本上做过一次判定，这里再兜一层）。 */
    val isUrgent: Boolean get() = isTodo && leftMinutes in 1..(24 * 60)
}

/**
 * 全局可观察状态。
 *
 * 只放"界面需要看到的东西"，业务逻辑不在这里（对应《开发文档》§1.1：UI 层只订阅状态）。
 */
class AppState {
    var tab by mutableStateOf(AppTab.Overview)
    var currentUrl by mutableStateOf("")

    /**
     * **最近一次看到的 taskrefId**（2026-11-15 加）。
     *
     * ## 为什么需要单独记
     *
     * 采集是在**答题页**（`doHomeWork?courseId=...`）完成的，
     * 而那个 URL **没有 taskrefId**，只有 `courseId`。
     *
     * 详情页（`task-work?taskrefId=58252448&...`）才有。
     *
     * 所以：看到详情页时把这个 id 记下来，采集时用它当缓存 key。
     *
     * 不记的话日志就是：
     * ```
     * [paper] 拿不到 taskrefId，这份作业的题目没能缓存
     * ```
     * → 重启后题目数又归零，用户看到「0 题能自动做」。
     */
    var lastTaskrefId by mutableStateOf("")

    /**
     * **空课名单**（2026-11-06 新增）。
     *
     * 用户要求：「linux本来就没有章节任务，这种的可以拉取的时候直接排除掉了」。
     *
     * ## 为什么不是"拉取时批量探测"
     *
     * 实测批量探测三条路全堵死：
     *  1. 探测要访问每门课的 `stucoursemiddle` 中间页
     *     → 直接被重定向到反爬验证页 `antispiderShowVerify.ac`
     *     → **用户点课程全部进不去**（比不做更糟）
     *  2. `mooc1` / `mooc2-ans` 不同源 → `Failed to fetch`
     *  3. 框架页的 `enc` 值是错的 → 783 字节「参数验证不通过」
     *
     * ## 现在的做法：学习式记忆
     *
     * ```
     * 拉取 → 全部课程直接返回（零额外请求，秒回）
     * 点某门课 → 只探测这 1 门
     *   ├─ 有章节 → 正常进
     *   └─ 确认空课（0/0 任务点 / nodata）→ 记进本名单
     * 下次拉取 → 名单里的课自动隐藏
     * ```
     *
     * 由宿主在启动时注入（`settings.emptyCourseIds`），改动时回写。
     */
    var emptyCourseIds: Set<String> = emptySet()

    /**
     * **验证码图片到达**（2026-11-06 新增）。
     *
     * 参数：base64、MIME。宿主在这里调视觉模型识别 4 位字符。
     */
    var onVerifyCaptchaImage: ((String, String) -> Unit)? = null

    /** 宿主注入：把 courseId 持久化到 SettingsStore。 */
    var onMarkCourseEmpty: ((String) -> Unit)? = null

    /**
     * **刷课进度持久化**（2026-12-21 加，治「进度清零 / 被 0 覆盖」）。
     *
     * 由 `MainActivity` 在 onCreate 里注入；为空时所有合并逻辑退化为原行为。
     */
    var progressStore: top.xxtauto.app.shuake.ShuakeProgressStore? = null

    /** 当前登录 uid（宿主提供，用于按账号隔离进度，换号不串数据）。 */
    var uidProvider: (() -> String)? = null

    private fun uidNow(): String = uidProvider?.invoke() ?: ""

    /**
     * **章节拉到且全部完成 → 通知宿主自动归档**（2026-12-01 加，需求二）。
     *
     * 参数：`courseId`、章节数。
     *
     * ⚠️ 只在 `list.isNotEmpty() && list.all { it.finished }` 时触发。
     * 章节数 > 0 是硬条件：章节拉取失败 / 反爬页在上游就被拦掉了
     * （`text2.length > 2000` 才解析），不会产出「假的全完成」；
     * 但这里再守一道，空列表绝不归档。
     *
     * 记不记最终由宿主决定（用户已手动移回过的课不再自动归档）。
     */
    var onMarkCourseDone: ((String, Int) -> Unit)? = null

    /**
     * **已归档课程「复活」回调**（2026-12-22 加）。
     *
     * 归档判定只在「判定成立那一刻」触发一次；如果之后服务端进度回退
     * （2026-12-22 实测 87→71，十几节退回待完成），那门课会一直躺在「已刷完」区、
     * 主线里再也看不到 → 用户以为刷完了。
     *
     * 所以每次重新拉到章节、发现它并不满足归档条件时，让宿主把它从
     * `doneCourseIds` 摘掉放回主线。参数：课程 id、待完成章节数。
     */
    var onUnmarkCourseDone: ((String, Int) -> Unit)? = null

    /** WebView 能不能返回（顶栏「‹ 返回」按钮用）。 */
    var canGoBack by mutableStateOf(false)
    var pageTitle by mutableStateOf("")
    var progress by mutableStateOf(0)
    var injectStatus by mutableStateOf("尚未注入")
    var lastProbeJson by mutableStateOf<JSONObject?>(null)
    var pageKind by mutableStateOf("")

    // ── 登录态（v1.2 自绘登录）────────────────────────────────
    /**
     * 是否已登录。启动时为 false，由**页面探测**自动判定：
     * WebView 启动即加载学习通首页，若返回的是个人空间页（pageKind=home）说明 cookie 还在；
     * 若被重定向到登录页（pageKind=login）则判定未登录。这样重启 App 不会白让用户再登一次。
     */
    var loggedIn by mutableStateOf(false)

    /** 是否已完成一次登录状态判定（用于避免启动瞬间闪一下登录页）。 */
    var sessionChecked by mutableStateOf(false)

    /**
     * **会话刚失效过**（2026-11-05 加）。
     *
     * 用户要求：「一旦失效就直接退出（不是强制退出 app 而是退出 app 中的登录）让重新登陆」。
     *
     * 这个标记的唯一用途是：让界面弹一次「登录已失效」的提示。
     * 用户点确认后由 UI 置回 false —— 不然每次页面探测到 login 都会重新弹。
     */
    var sessionExpired by mutableStateOf(false)

    /**
     * 最近一次发起「拉课程/切课程域」的时间（2026-11-06）。
     * 用于把导航过程中的 login 探测排除出「会话失效」判定。
     */
    var lastShuakeNavAt: Long = 0L

    /** 会话失效时宿主要做的事（比如清掉页面上的旧数据）。 */
    var onSessionExpired: (() -> Unit)? = null

    /**
     * 宿主注入的钩子：会话被自动判定为已登录时调用。
     * 用途：冷启动时自动去拉一次作业列表（否则重启后总览页一直是空的）。
     */
    var onAutoSession: (() -> Unit)? = null

    /**
     * **列表持久化钩子**（2026-11-27 加，冷启动缓存优先）。
     * 宿主注入 ListCache 的写入；每次成功解析列表顺手存一份，
     * 下次启动立刻恢复显示，不用干等网络。
     */
    var onHomeworksPersist: ((List<HomeworkItem>) -> Unit)? = null
    var onCoursesPersist: ((List<top.xxtauto.app.shuake.ShuakeCourse>) -> Unit)? = null

    /**
     * **退出登录时清账号级数据**（2026-12-16 加）。
     *
     * 用户原话：「换完账号之前账号要刷的课程还在页面中，换账号不应该重新拉取课程吗」。
     * 退出登录那一下是最确定的「这个账号结束了」信号 —— 比事后比对 `_uid` 可靠得多。
     * 宿主注入：清 ListCache 的课程/作业/归档 + 清内存里的列表。
     */
    var onAccountReset: (() -> Unit)? = null

    /**
     * **宿主注入的钩子：课程列表拉完后触发后台预检**（2026-11-07 加）。
     *
     * 用途：逐门判断有没有章节，把空课塞进 `emptyCourseIds` 并立即隐藏。
     * 参数是「当前可见的课程列表」。
     */
    var onCoursesLoadedForProbe: ((List<top.xxtauto.app.shuake.ShuakeCourse>) -> Unit)? = null

    /**
     * **宿主注入的钩子：拿到任务清单后导航到任务卡页**（2026-11-07 加，刷课关键）。
     *
     * 为什么需要：`shuakeTasks` 只是 fetch HTML 拿数据，页面没渲染 →
     * `video` 数量恒为 0，倍速/播放/下一节全都无对象可作用。
     * 必须真导航过去，让学习通自己的 JS 渲染出播放器。
     */
    var onOpenTaskCards: (() -> Unit)? = null

    /**
     * **宿主注入的钩子：打开超星思政图书阅读器**（2026-12-18 加）。
     *
     * 图书阅读任务点（`type=read`）的「去阅读」是 `window.open`，WebView 没开
     * 多窗口 → 页面内点击无效。注入脚本拼好阅读器 URL 交这里导航。
     */
    var onOpenRead: ((String) -> Unit)? = null

    /** 阅读器本轮翻阅结束 → 回刷课页核对任务点（与「跳下一节」同一条返回路径）。 */
    var onBackToShuake: (() -> Unit)? = null

    /**
     * **宿主注入的钩子：发现空章节后自动跳下一节**（2026-11-08 加）。
     *
     * 空章节已从 `chapters` 里移除，这里让宿主点一次「下一节」，
     * 自动刷课就能连续跑，不用用户手动干预。
     */
    var onSkipEmptyChapter: (() -> Unit)? = null

    /**
     * **播完宿主切下一章**（2026-11-11 加）。
     *
     * NATIVE 注入页没有「下一节」按钮，页面脚本上报 `shuakeNeedNext`（自动播完）
     * 或 `shuakeNext ok=false`（手动按跳下一节）后，由宿主在自己维护的
     * 章节列表里选下一章、重新走打开流程。
     * （AppState 不该直接碰 WebView，具体打开逻辑挂在 MainActivity。）
     */
    var onShuakeAutoAdvance: ((top.xxtauto.app.shuake.ShuakeChapter) -> Unit)? = null

    /**
     * **随课做题：本节还有未完成测验**（FR-09c / R27）。
     * 注入脚本在视频/文档都过、但本节仍有 Work 任务点时上报；宿主据此：
     * 开关关 → 直接切下一章；开关开 → 打开测验、复用作业链作答、提交后回来继续刷。
     * 参数是本节待做测验清单（URL 为 iframe src 原文）。
     */
    var onShuakeNeedWork: ((List<top.xxtauto.app.shuake.PendingWorkTask>) -> Unit)? = null

    /**
     * **混淆字体认字请求**（2026-12-17 加）。
     *
     * 章节测验的题干被学习通的 `font-cxsecret` 字体替换成假字，注入脚本把
     * 这些假字用页面字体画成一张带编号的字形图发过来，宿主交给视觉模型认，
     * 认完通过命令 `shuakeOcrMap` 回给页面。
     *
     * 参数：`image` = PNG base64；`chars` = 这批假字（顺序与图里编号一致）。
     */
    var onShuakeOcr: ((image: String, chars: String) -> Unit)? = null

    /** 随课做题的开关变化钩子：宿主下发 `shuakeSetDoWork` 命令给注入脚本。 */
    var onDoWorkToggle: ((Boolean) -> Unit)? = null

    /** checkWorkState 的结构化结果（限次/限时），由注入脚本上报、随课做题 Runner 读取。 */
    var lastWorkState: top.xxtauto.app.shuake.ShuakeWorkRunner.WorkState? = null

    /** 用户主动选择"用学习通网页登录"时置位，绕过自绘登录页。 */
    var showWebLogin by mutableStateOf(false)

    /**
     * **「打开网页自己点」模式**（2026-11-06 新增）。
     *
     * ## 为什么需要
     *
     * 章节请求要的 `enc` 是**一次性会话令牌**，只在真人点击课程时由服务端生成，
     * 且只出现在那次 302 跳转的 URL 里。自己拼/猜/从别的页面取，一律被拒
     * （服务端返回 783 字节「参数验证不通过」）。
     *
     * ## 工作方式
     *
     * ```
     * 用户点「打开网页自己点」→ WebView 显示出来 → 停在课程列表页
     * 用户手点那门课 → 学习通 302 到 /mycourse/stu?…&enc=xxx
     *                → doUpdateVisitedHistory 捕获 enc → 缓存
     *                → 页面渲染出章节 → 自动读取并显示
     * ```
     *
     * 学会一次，之后同一门课就能自动进。
     */
    var showShuakeWeb by mutableStateOf(false)

    /**
     * **首次启动的使用说明/风险告知弹窗**（2026-11-04 加）。
     *
     * 由宿主在 `onCreate` 里按 `SettingsStore.agreedDisclaimer` 置位。
     * `true` 时 AppRoot 显示全屏不可跳过的说明弹窗，用户必须点「同意」才进。
     */
    var showDisclaimer by mutableStateOf(false)

    /** App 内更新检查结果（有新版时非空，驱动升级弹窗）。 */
    var updateInfo by mutableStateOf<UpdateInfo?>(null)
    /** 更新下载进度（0~1），-1 表示不在下载。 */
    var updateProgress by mutableStateOf(-1f)
    /** 更新下载失败提示。 */
    var updateError by mutableStateOf<String?>(null)

    var loginBusy by mutableStateOf(false)
    var loginError by mutableStateOf<String?>(null)

    /** 服务端要求验证码时置位。 */
    var needCaptcha by mutableStateOf(false)

    /** 验证码图片字节：只用于渲染，不落盘、不识别。 */
    var captchaBytes by mutableStateOf<ByteArray?>(null)

    /** 需要降级到网页登录时的原因说明。 */
    var webFallbackReason by mutableStateOf<String?>(null)

    // ── 作业列表（M1，来自注入脚本解析右侧上报）──────────────────
    var homeworks by mutableStateOf<List<HomeworkItem>>(emptyList())
    var worklistLoadedAt by mutableStateOf(0L)

    /**
     * 已失效作业的稳定身份集合（标题|课程），由宿主从 [ExpiredStore] 回填。
     * 失效作业在列表加载时直接过滤，不再出现在待办里。
     */
    private val expiredKeys = mutableSetOf<String>()

    /** 一份作业被判定失效后的落盘回调（宿主写进 ExpiredStore）。 */
    var onWorkExpired: ((HomeworkItem) -> Unit)? = null

    /** 宿主冷启动回填失效名单。 */
    fun loadExpired(keys: Set<String>) {
        expiredKeys.clear()
        expiredKeys.addAll(keys)
    }

    /**
     * 标记一份作业已失效：从当前列表移除，并记入持久化名单。
     * 刷新 / 重启后该作业不再出现。
     */
    fun markWorkExpired(hw: HomeworkItem) {
        val key = expiredKeyOf(hw.title, hw.course)
        if (expiredKeys.add(key)) {
            onWorkExpired?.invoke(hw)
        }
        homeworks = homeworks.filterNot { it.taskrefId == hw.taskrefId }
        addLog(
            "worklist", "warn",
            "《${hw.title}》[${hw.course.ifBlank { "无课程" }}] 已过期/不能操作，已从列表清除",
        )
    }

    /** 未提交的份数（总览页顶部那句结论）。 */
    val todoCount: Int get() = homeworks.count { it.isTodo }

    /** 其中 24 小时内截止的份数。 */
    val urgentCount: Int get() = homeworks.count { it.isUrgent }

    /** 最近一条待办作业的剩余分钟数；没有则 -1。 */
    val nearestLeftMinutes: Int
        get() = homeworks.filter { it.isTodo && it.leftMinutes >= 0 }
            .minOfOrNull { it.leftMinutes } ?: -1

    // ── 模型接入（M2）────────────────────────────────────────
    /** 正在发请求（测试连接 / 拉模型列表）。 */
    var llmBusy by mutableStateOf(false)

    /** 上一次操作的结果文本（成功或失败原因，已脱敏）。 */
    var llmStatus by mutableStateOf<String?>(null)

    /** 结果是否为成功（决定文字颜色）。 */
    var llmStatusOk by mutableStateOf(false)

    /** 从 `GET /models` 拉到的模型名，供下拉选择。 */
    var modelOptions by mutableStateOf<List<String>>(emptyList())

    // ── 真提交审计（2026-11-04 加）────────────────────────────
    //
    // ⚠️ **为什么需要这个**：开发期为了验证"真提交能不能交分"，走了几次正式提交，
    //    但**当时没记录对哪份作业做的** → 事后只能靠时间线猜，
    //    还猜错过（以为「上机作业3」是我交的，实际是用户自己交的附件题）。
    //
    //    从这以后：**每次正式提交都当场记账**，作业名 / 时间 / 题数 / 结果。
    //    这样「哪几份是我交的」永远是可查的事实，不是推断。

    /** 真提交审计记录。一条 = 一次正式提交（tempSave=false）。 */
    data class SubmitAudit(
        /** 毫秒时间戳。 */
        val ts: Long,
        /** 作业标题（采集时的页面标题，拿不到就写 "(未知作业)"）。 */
        val workTitle: String,
        /** 提交了几题。 */
        val count: Int,
        /** 服务端返回的 stuStatus：3 = 已交分。 */
        val stuStatus: Int,
        /** 服务端原话。 */
        val msg: String,
        /** 是不是真的交分了（stuStatus==3）。 */
        val graded: Boolean,
    )

    /** 真提交历史（最新的在前）。只记正式提交，暂存不记。 */
    val submitAudits = mutableStateListOf<SubmitAudit>()

    /**
     * 持久化用的 SettingsStore（2026-11-04）。宿主在 onCreate 里注入。
     * 为 null 时审计只记内存（老行为），不崩。
     */
    var auditStore: SettingsStore? = null

    /** 把持久化的审计记录读回内存（App 启动时调一次）。 */
    fun restoreSubmitAudits() {
        val store = auditStore ?: return
        submitAudits.clear()
        store.loadSubmitAudits().forEach { line ->
            try {
                val o = org.json.JSONObject(line)
                submitAudits.add(
                    SubmitAudit(
                        ts = o.optLong("ts", 0L),
                        workTitle = o.optString("workTitle", "(未知作业)"),
                        count = o.optInt("count", 0),
                        stuStatus = o.optInt("stuStatus", -1),
                        msg = o.optString("msg", ""),
                        graded = o.optBoolean("graded", false),
                    ),
                )
            } catch (_: Exception) {
                // 坏行跳过，不让一条脏数据毁掉整表
            }
        }
        if (submitAudits.isNotEmpty()) {
            addLog("audit", "info", "已从本机恢复 ${submitAudits.size} 条真提交记录")
            /**
             * ⚠️ **恢复时重新打一遍 AUDIT| 行**（2026-11-04）。
             *    用户说「不想翻的话可以让你读日志找到目标」—— 而 logcat 重启后会被清，
             *    光靠当时提交那一刻的日志，agent 事后就 grep 不到了。
             *    所以每次启动都把持久化里的记录重新 emit 一遍，
             *    保证 `adb logcat -s XXT | grep AUDIT` 永远能拿到完整历史。
             */
            val iso = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA)
            submitAudits.forEach { a ->
                addLog(
                    "audit", "warn",
                    SettingsStore.AUDIT_TAG + iso.format(java.util.Date(a.ts)) + " | 《" + a.workTitle + "》 | " +
                        a.count + " 题 | stuStatus=" + a.stuStatus +
                        " | " + (if (a.graded) "已交分" else "未交分"),
                )
            }
        }
    }

    /**
     * 记一笔真提交。
     *
     * 调用点：`onSubmitted` 里 `tempSave == false` 且成功时。
     */
    fun recordSubmitAudit(workTitle: String, count: Int, stuStatus: Int, msg: String) {
        val a = SubmitAudit(
            ts = System.currentTimeMillis(),
            workTitle = workTitle.ifBlank { "(未知作业)" },
            count = count,
            stuStatus = stuStatus,
            msg = msg,
            graded = stuStatus == 3,
        )
        submitAudits.add(0, a)
        while (submitAudits.size > SettingsStore.AUDIT_MAX) {
            submitAudits.removeAt(submitAudits.size - 1)
        }

        // ① 写本机持久化（重启 / 杀进程都不丢）
        try {
            val line = org.json.JSONObject()
                .put("ts", a.ts)
                .put("workTitle", a.workTitle)
                .put("count", a.count)
                .put("stuStatus", a.stuStatus)
                .put("msg", a.msg)
                .put("graded", a.graded)
                .toString()
            auditStore?.appendSubmitAudit(line)
        } catch (_: Exception) {
            // 存不进去也不影响本次提交结果
        }

        // ② 固定检索标签：用户「复制全部日志」粘给 agent、或 agent 直接 adb logcat grep 都能定位
        //    格式： AUDIT|<ISO时间>|<作业名>|<题数>|stuStatus=3|已交分
        val iso = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA)
            .format(java.util.Date(a.ts))
        addLog(
            "audit", "warn",
            SettingsStore.AUDIT_TAG + iso + " | 《" + a.workTitle + "》 | " + a.count + " 题 | " +
                "stuStatus=" + a.stuStatus + " | " + (if (a.graded) "已交分" else "未交分"),
        )
        // ③ 日志页里那条给人看的（保留原有中文表述）
        addLog(
            "submit",
            if (a.graded) "warn" else "info",
            "【真提交】《${a.workTitle}》${a.count} 题 · " +
                (if (a.graded) "已交分（stuStatus=3）" else "stuStatus=$stuStatus · ${msg.take(40)}"),
        )
    }

    /**
     * 当前正在处理哪份作业（采集整卷时从页面标题记下来）。
     *
     * 真提交审计要用它 —— 没有它就没法把"提交"和"作业名"对上。
     */
    var currentWorkTitle by mutableStateOf("")

    /**
     * **还没配过模型 Key**（新用户）。
     *
     * 场景：把 APK 发给同学 —— 他们的设备上没有任何 Key（key 存 `MODE_PRIVATE`
     * 的 SharedPreferences，不随 APK 分发），所以第一次打开必须引导去注册。
     *
     * `true` 时设置页顶部会显示一条醒目的「新用户从这里开始」横幅。
     */
    var needsSetup by mutableStateOf(false)

    /** 是否已配好模型 Key（= !needsSetup 的语义别名，给扫描器判断用）。 */
    val apiKeyConfigured: Boolean get() = !needsSetup

    // ── 题型分流（M2.3）──────────────────────────────────────
    /**
     * 当前作业的题型分流结果。
     * `auto` = 能自动作答的题数，`manual` = 需要人工的题数。
     */
    var triageAuto by mutableStateOf(0)
    var triageManual by mutableStateOf(0)
    var triageByType by mutableStateOf<Map<String, Int>>(emptyMap())
    /**
     * **横幅这份作业的跳转参数**（2026-11-12 加）。
     *
     * 扫描器每扫完一份（或估算时），把那份作业的 WorkRef 存进来 ——
     * 总览页「让 AI 做」按钮靠它把这份作业真正打开→采集→作答。
     * 之前按钮只看 `paperQuestions`（全局残留，可能是上一份扫过的简答题），
     * 用户点按钮就报"没有能自动作答的题目"，实际是要做的那份根本没打开。
     */
    var triageWorkRef by mutableStateOf<WorkRef?>(null)
    /** `paperQuestions` 对应哪份作业（采集时写入，用于判断是否需要重新打开）。 */
    var paperWorkRef by mutableStateOf<WorkRef?>(null)
    /** 当前解析的题目（详情页/答题页抓到的）。 */
    var currentQuestion by mutableStateOf<QuestionInfo?>(null)

    /**
     * **题型结论的来源**（2026-11-05 需求4 新增）。
     *
     *  - `"estimate"`：详情页按题型构成估的（单选/多选/判断→自动，填空→保守算人工）
     *  - `"paper"`：整卷真解析了每一题 → **最准**
     *  - `"single"`：只解析到当前这一题（不能代表整卷）
     *
     * 为什么要暴露给 UI：用户「多点几次数字会变」的困惑，本质是**不知道这个数字有多可信**。
     * 在题型检测页把来源标出来，用户一眼就知道「这是估算，进作业后会更准」。
     */
    var triageSource by mutableStateOf("")

    /**
     * 结论是否已稳定（整卷解析过 = true）。
     *
     * UI 可以据此显示「估算中…」或「已确认」。
     */
    var triageStable by mutableStateOf(false)

    /** 作业详情页上的题型构成原文，如「共包含9道题目，其中单选题6道，多选题3道。」 */
    var typeSummaryText by mutableStateOf<String?>(null)

    /**
     * 扫描器状态（2026-11-05 新增）。
     *
     * 用户需求：「一进 App 就扫描学习通，看哪些作业有空题」。
     * 放在 AppState 里是为了让 UI 直接订阅（Scanner 本体由宿主创建并持有）。
     */
    val scanner = top.xxtauto.app.scan.ScannerState()

    /**
     * 扫描器实例（宿主在 onCreate 里注入）。
     *
     * 为什么用 lateinit 可变引用而不是构造注入：Scanner 需要 `state` 本身，
     * 而 state 又在这个类里 —— 循环依赖，只能先建 state 再回填。
     */
    var scannerRunner: top.xxtauto.app.scan.Scanner? = null

    /** 扫描完成的钩子（宿主可以据此刷新总览页）。 */
    var onScanDone: (() -> Unit)? = null

    /** 题型分流是否有结论（false = 还没进过作业）。 */
    val triageKnown: Boolean get() = triageAuto > 0 || triageManual > 0

    /**
     * **纯 UI 预览用的假题型数据**（2026-11-05）。
     *
     * 只在 `SettingsStore.uiPreview == true` 时由宿主调用，用来验收「题型检测页」排版。
     * 正常使用路径永远不会调它 —— 真实数据只从页面探针来。
     */
    fun loadPreviewFixture() {
        triageAuto = 9
        triageManual = 5
        triageSource = "paper"
        triageStable = true
        triageByType = mapOf(
            "single" to 4,
            "multiple" to 3,
            "judge" to 2,
            "blank" to 3,
            "short" to 2,
        )
        typeSummaryText = "共包含14道题目，其中单选题4道，多选题3道，判断题2道，填空题3道，简答题2道。"
        addLog("triage", "info", "【预览模式】已载入假题型数据")
    }

    // ── 答案草稿与预览闸门（M2.4）──────────────────────────────
    /** AI 产出的答案草稿（还没写进页面、也没提交）。 */
    var drafts by mutableStateOf<List<AnswerDraft>>(emptyList())

    /**
     * **隐藏说明小字（响应式镜像）**（2026-11-28）。
     *
     * 真值在 SettingsStore.hideHints；这里存一份 Compose 可观察的镜像，
     * 设置页切换时同步写两边，各页据此收起帮助文案。启动时从 store 回填。
     */
    var hideHints by mutableStateOf(false)

    /** 正在生成答案。 */
    var solving by mutableStateOf(false)

    /**
     * **作答开始时间戳**（2026-11-13 加，修「一上午都显示作答中」）。
     *
     * 用于：
     *  - 看门狗判断是不是卡死了（超过阈值就复位）
     *  - UI 显示"已用时 X"，让用户知道到底慢在哪、卡了多久
     */
    var solvingStartedAt by mutableStateOf(0L)

    /** 当前作答卡在哪一步（采集 / 调模型 / 写回），给用户看。 */
    var solvingStage by mutableStateOf("")

    /**
     * 用户是否点了「让 AI 做」（没点就不自动调模型 —— 省 token 也避免意外）。
     *
     * 采集整卷和调模型是**两件事**：打开作业会自动采集（为了显示题型分流），
     * 但只有用户明确点了才调模型。
     */
    var solveRequested by mutableStateOf(false)

    /** 生成结果摘要（成功/失败原因）。 */
    var solveStatus by mutableStateOf<String?>(null)

    /** 生成失败时的原因。 */
    var solveError by mutableStateOf<String?>(null)

    /**
     * **逐题失败明细**（2026-11-13 加）。
     *
     * 原来只有一句 `solveError`，用户不知道哪几题失败、为什么。
     * 现在存 `qid → 中文原因`，UI 可以列出来（红字/弹窗，样式待定）。
     */
    var solveFailures by mutableStateOf<List<Pair<String, String>>>(emptyList())

    /** 本次生成消耗的 token。 */
    var solveTokens by mutableStateOf(0)

    /** 是否已有草稿可预览。 */
    val hasDrafts: Boolean get() = drafts.isNotEmpty()

    /**
     * **本次提交会不会真的交分**（2026-11-15 加）。
     *
     * ## 用户反馈
     * 「这个重做和低分的保存是直接提交了吧，你要写对按钮上的字呀，
     *   还有点完保存的弹窗也要写明白呀，怎么还是复用的总览里未交中保存的弹窗？
     *   保存但不消耗提交次数」
     *
     * ## 根因
     *
     * UI 只读 `settings.submitForReal`（设置页那个开关），
     * **完全不知道**代码里还有一条「已交/可重做的作业强制转正式提交」的逻辑
     * （`MainActivity.onSubmitImpl` 里的 `alreadySubmitted`）。
     *
     * 于是出现矛盾：
     * - 按钮写「保存答案（不占次数）」
     * - 实际执行的是正式提交（**会消耗一次重做机会**）
     *
     * ## 现在
     *
     * 把「这份作业已交过 → 会强制转正式提交」暴露给 UI，
     * 让按钮和弹窗都能说真话。
     */
    val forceRealSubmit: Boolean
        get() {
            val cur = homeworks.firstOrNull { h ->
                pageTitle?.contains(h.title) == true || h.title == pageTitle
            } ?: return false
            return cur.modifiable == "edit" || cur.modifiable == "redo" || cur.isRedo
        }

    // ── 整卷采集（M2.4 的输入）──────────────────────────────
    /** 采集到的整卷题目。 */
    var paperQuestions by mutableStateOf<List<QuestionInfo>>(emptyList())

    /**
     * **按作业缓存采集结果**（2026-11-13 加，修「扫描器误报没采到题目」）。
     *
     * ## 问题
     *
     * 扫描是串行的：打开作业A → 采集A → harvest A → 打开B → 采集B → …
     * 但采集是**异步**的。实测日志时序：
     *
     * ```
     * [inject] 整卷采集完成：2 题        ← A 的数据刚回来
     * [scan] 《第二次作业20261012》扫描失败：没采到题目   ← 但 A 已被判失败
     * ```
     *
     * 采集回调慢 ~200ms，扫描器已推进到下一份，`harvest` 读到的
     * `paperQuestions` 是空的（或已串成 B 的）→ 误报「没采到题目」。
     *
     * ## 修法
     *
     * 采集完成时按 `workRef.key` 把题目存进这个表；
     * `harvest` 先按自己那份作业的 key 查表，查不到才退回全局 `paperQuestions`。
     */
    val paperByWork = mutableMapOf<String, List<QuestionInfo>>()

    /** 期望题数（详情页给的总数）；null = 未知。 */
    var paperExpected by mutableStateOf<Int?>(null)

    /** 作业级令牌 encWork（提交时必需）。 */
    var paperTokens by mutableStateOf("")

    /** 这份作业的总题数（详情页题型构成给的）。 */
    var paperTotal by mutableStateOf(0)

    /** 服务端允许的提交次数上限（paper 上报，随课做题判限次用；<=0 视为未知）。 */
    var limitSubmitTimes by mutableStateOf(0)

    /** 正在采集整卷。 */
    var collecting by mutableStateOf(false)

    // ── 提交（M3）─────────────────────────────────────────────
    /** 正在提交。 */
    var submitting by mutableStateOf(false)

    /**
     * **用户已在预览页确认提交**（2026-12-07 加，修 #21「AI 做完没让确认就交卷」）。
     *
     * ## 为什么不能复用 [submitting] 当闸门
     *
     * 批量队列的 `submit()` → `submitCurrentDrafts()` → `onSubmitImpl()` 内部
     * **自己就会把 `submitting` 置 true**。用它当「用户点过按钮」的判据是循环论证：
     * 队列第一次击穿闸门后，`submitting=true` 反而会让判断看起来「用户确认过了」。
     *
     * ## 谁才能置 true
     *
     * **只有**预览页按钮那两条路径（`PreviewScreen` → `onSubmit` → `onSubmitImpl`），
     * 在用户点下按钮 / 二次确认弹窗点「确认」之后、调 `onSubmitImpl` 之前置位。
     * 队列自动推进、页面探针回调、`onSubmitDone` 一律不碰它。
     *
     * ## 谁负责清 false
     *
     * - 队列推进到下一份作业时（[QueueItem] 换项）；
     * - 一份作业提交结束（成功/失败）后；
     * - 用户离开预览页重新采集时。
     *
     * 否则上一份的确认会漏到下一份，等于又没闸门。
     */
    var previewConfirmed by mutableStateOf(false)

    /** 上次提交的结果摘要。 */
    var submitStatus by mutableStateOf<String?>(null)

    /** 上次提交是否全部成功。 */
    var submitOk by mutableStateOf(false)

    /** 最近一次提交服务端返回的 stuStatus（随课做题收尾审计用；3 = 已交分）。 */
    var lastStuStatus by mutableStateOf(-1)

    /**
     * **本次提交的结果是否已到达**（2026-11-27 加，修「批量队列做完一份就停」）。
     *
     * 提交会触发页面跳转/重载 → 探针回调随时可能触发 queueRunner.step()。
     * 若结果还没回来，step() 在「暂存中」阶段读到的是**上一次的** submitOk，
     * 会把正在提交的作业误判失败、整个队列停掉（用户看到第一份保存成功，
     * 后面选中的作业却再也不动）。
     *
     * 现在：发起提交时置 false，onSubmitted 里置 true；
     * 队列在「暂存中」阶段必须等本标志为 true 才评估结果。
     */
    var submitResultArrived by mutableStateOf(false)

    /**
     * **一次性「直接提交」**（2026-11-27 加，用户需求）。
     *
     * 用户在预览页点「直接提交」按钮时置 true —— 本次提交走正式交分
     * （适合有多次重写机会的作业），用完即清，不影响设置里的全局开关。
     */
    var oneShotRealSubmit by mutableStateOf(false)

    /** 失败明细。 */
    var submitDetails by mutableStateOf<List<String>>(emptyList())

    /** 提交完成的钩子（宿主注册）。 */
    var onSubmitDone: (() -> Unit)? = null

    // ── 提交验证码（铁律 4：人工输入，不自动识别）──────────────
    /** 服务端要求验证码（提交返回 !status 且提示含验证码）。 */
    var needSubmitCaptcha by mutableStateOf(false)

    /** 验证码提示原文（已脱敏）。 */
    var submitCaptchaMsg by mutableStateOf("")

    /** 验证码图片字节。 */
    var submitCaptchaBytes by mutableStateOf<ByteArray?>(null)

    /** 正在校验验证码。 */
    var verifyingCaptcha by mutableStateOf(false)

    /** 待重试的提交内容（JSON 数组文本）。 */
    var pendingSubmitItems by mutableStateOf("")

    /** 待重试是否为暂存。 */
    var pendingSubmitTempSave by mutableStateOf(true)

    /** 服务端要求验证码时的钩子（宿主去拉图片）。 */
    var onCaptchaNeeded: (() -> Unit)? = null

    // ── 批量队列（M4）─────────────────────────────────────────
    /** 队列里的作业（已勾选待处理）。 */
    var queue by mutableStateOf<List<QueueItem>>(emptyList())

    /** 队列当前处理到第几项（-1 = 没在跑）。 */
    var queueIndex by mutableStateOf(-1)

    /** 队列是否在运行。 */
    var queueRunning by mutableStateOf(false)

    /** 队列完成 / 出错的汇总。 */
    var queueSummary by mutableStateOf<String?>(null)

    /** 页面探测后的钩子（宿主用它在页面变化时推进队列）。 */
    var onPageProbed: (() -> Unit)? = null

    /** 队列项完成后的回调（宿主用来到下一项）。 */
    var onQueueNext: (() -> Unit)? = null

    /**
     * AI 作答完成（草稿已进 state.drafts）时触发，随课做题据此决定提交/暂存/回刷课。
     * 正常用户流程不设这个钩子（停在预览页等用户）；只有随课做题 Runner 接管时才用。
     */
    var onSolveFinished: (() -> Unit)? = null

    val queueTotal: Int get() = queue.size
    val queueDone: Int get() = if (queueIndex < 0) 0 else queueIndex

    // ── 后台任务横幅（2026-11-05 需求1）────────────────────────
    /**
     * **后台正在跑的 AI 任务**（答题 / 刷课拉取）。
     *
     * 用户原话：「AI答题时点导航栏跳转页面后加一个置顶的一条提示让我知道AI在后台自动答题」。
     *
     * 为什么不用 `solving` 直接判断：solving 只在答题用，刷课拉取不走它。
     * 这里做成一个统一的"后台任务"概念，将来加更多任务只需往这里塞。
     */
    var bgTaskLabel by mutableStateOf<String?>(null)

    /** 后台任务的细节进度（如「第 3/9 题」）。 */
    var bgTaskDetail by mutableStateOf<String?>(null)

    /** 后台任务完成后要跳回的 tab（弹窗「一键跳转」用）。 */
    var bgTaskReturnTab by mutableStateOf<AppTab?>(null)

    /**
     * **任务的「发起页」快照**（2026-11-29 需求 R4-1 加）。
     *
     * ## 用户原话
     *
     * 「我的意思是任务完成后我在哪儿，在总览刷新之后拉取作业，我去别的页面了，
     * 然后过一会儿回来刚好干完刷新拉取作业，这时候就不要弹了」
     *
     * ## 为什么要有这个
     *
     * 老逻辑判断的是「**跳转目标页** != 当前页」：
     * ```kotlin
     * if (target != null && tab != target) { taskDoneDialog = ... }
     * ```
     * 扫描设的是 `bgTaskStart("正在扫描作业", AppTab.Scan)`，
     * 用户在**总览页**（tab=Overview）→ `Overview != Scan` → **弹窗**。
     *
     * 但用户要的语义是：「**任务在我所在的这个页面上完成的，就别弹**」。
     *
     * ## 语义
     *
     * 快照**任务开始那一刻**用户所在的 tab。
     * 任务干完时：
     * - 用户还在这个页 → **不弹**（他就在这儿看着呢）
     * - 用户跑到别的页 → **弹**（告诉他有个东西好了）
     */
    var bgTaskOriginTab by mutableStateOf<AppTab?>(null)

    /**
     * 任务完成的弹窗（2026-11-05 需求1）。
     *
     * 用户原话：「答完发弹窗，点弹窗一键跳转」。
     * 结构：标题 + 正文 + 目标 tab。
     */
    var taskDoneDialog by mutableStateOf<TaskDoneDialog?>(null)

    /**
     * 标记后台任务开始。
     * @param label 顶部横幅显示的任务名，如「AI 正在自动答题」
     * @param returnTab 完成后「一键跳转」的目标页；null = 不跳
     */
    fun bgTaskStart(label: String, returnTab: AppTab?) {
        bgTaskLabel = label
        bgTaskDetail = null
        bgTaskReturnTab = returnTab
        /** 快照发起页（R4-1）：任务完成时用户若还在这个页，就不弹窗。 */
        bgTaskOriginTab = tab
    }

    /** 更新后台任务细节进度。 */
    fun bgTaskProgress(detail: String) {
        bgTaskDetail = detail
    }

    /** 任务结束（正常完成）。 */
    fun bgTaskFinish(dialogTitle: String, dialogBody: String) {
        val target = bgTaskReturnTab
        /** 发起页快照（R4-1）：任务开始时用户在哪。 */
        val origin = bgTaskOriginTab
        bgTaskLabel = null
        bgTaskDetail = null
        bgTaskReturnTab = null
        bgTaskOriginTab = null
        /**
         * ⚠️⚠️ **判据改成「发起页」而不是「跳转目标页」**（2026-11-29 需求 R4-1 修）。
         *
         * ## 老逻辑的问题
         *
         * ```kotlin
         * if (target != null && tab != target) { ... }   // target = 跳转目标页
         * ```
         *
         * 扫描设 `bgTaskStart("正在扫描作业", AppTab.Scan)`，
         * 用户在**总览页** → `Overview != Scan` → 弹窗。
         * 用户原话：「我现在在总览页面，扫描完作业怎么还有跳转弹窗」。
         *
         * ## 现在的语义
         *
         * 用户原话：「任务完成后我在哪儿……去别的页面了，然后过一会儿回来
         * 刚好干完刷新拉取作业，这时候就不要弹了」
         *
         * ⇒ **任务在用户所在的这个页面上完成的，就不弹**。
         *
         * 规则集中在 [shouldShowTaskDoneDialogFor]（纯函数，有单测）。
         */
        if (target != null && shouldShowTaskDoneDialogFor(tab, origin, target)) {
            taskDoneDialog = TaskDoneDialog(dialogTitle, dialogBody, target)
        }
    }

    /** 任务失败（清掉横幅，不弹窗，只在日志留痕）。 */
    fun bgTaskAbort() {
        bgTaskLabel = null
        bgTaskDetail = null
        bgTaskReturnTab = null
        bgTaskOriginTab = null
    }

    // ── 已作答记录（2026-11-05 需求2）──────────────────────────
    /**
     * **AI 已经做过（保存过答案）的作业**，key = taskrefId（没有则 index 字符串）。
     *
     * 用户原话：「AI做完一半的作业要在出个存放位置，不然弄多了就不知道哪些有空的题，
     * 或者直接抓取检测有空题的作业列出来」。
     *
     * 用途：
     *  1. 总览页分组显示「AI 做过、还有空题」的作业，提醒用户去补；
     *  2. 避免队列重复做同一份作业。
     *
     * 值是最后一次操作的摘要（时间 + 空题数），仅显示用。
     */
    var solvedWorkMarks by mutableStateOf<Map<String, SolvedMark>>(emptyMap())

    /** 标记一份作业「AI 做过了」。 */
    fun markSolved(workKey: String, mark: SolvedMark) {
        solvedWorkMarks = solvedWorkMarks + (workKey to mark)
    }

    /** 这份作业是否 AI 做过。 */
    fun isSolved(workKey: String): Boolean = solvedWorkMarks.containsKey(workKey)

    /**
     * **有空题的作业**（2026-11-05 需求2）。
     *
     * 判断依据：这次生成里有多少题 AI 没给出答案（`AnswerDraft.answer` 为空）。
     * 用户在总览页就能看到「这些作业 AI 做了一半，还有空题要你自己补」。
     */
    var worksWithBlanks by mutableStateOf<List<BlankWork>>(emptyList())

    /**
     * 记录一份作业的空题情况，并**写盘**（2026-11-05）。
     *
     * blankCount <= 0 时从列表移除（这份作业已补齐），同时删掉磁盘记录。
     */
    fun recordBlankWork(item: BlankWork) {
        val rest = worksWithBlanks.filterNot { it.workKey == item.workKey }
        worksWithBlanks = if (item.blankCount > 0) rest + item else rest
        // 写盘：重启后还在
        try {
            val line = org.json.JSONObject()
                .put("k", item.workKey)
                .put("t", item.title)
                .put("c", item.course)
                .put("b", item.blankCount)
                .put("n", item.total)
                .put("at", item.at)
                .toString()
            auditStore?.upsertBlankWork(line, item.workKey, item.blankCount)
        } catch (_: Exception) {
            // 存不进去也不影响本次结果
        }
    }

    /**
     * **从题目缓存恢复某份作业的 triage 状态**（2026-11-15 加）。
     *
     * ## 为什么需要
     *
     * 用户反馈：「这个也还是有问题」—— App 重启后，
     * 明明采集过 16 题的作业又显示「0 题能自动做 · 1 题要你自己做」。
     *
     * ## 根因
     *
     * `triageAuto` / `triageManual` / `paperQuestions` 全是**内存状态**，
     * App 一退出就归零。而 `paper_cache` 里其实**存着完整题目**，
     * 只是启动时没人去读它。
     *
     * ## 现在
     *
     * 启动时（以及切换筛选时）调用本方法：命中缓存 → 直接把
     * `paperQuestions` + `triageAuto/Manual` 填回来，UI 立刻显示正确数字。
     */
    fun restoreTriageFromCache(workKey: String, cacheEntry: Any?) {
        if (workKey.isBlank() || cacheEntry == null) return
        try {
            /** cacheEntry 是 PaperCache.Entry，用反射取字段避免跨包依赖。 */
            val cls = cacheEntry.javaClass
            val qsField = cls.getDeclaredField("questions").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val qs = qsField.get(cacheEntry) as? List<QuestionInfo> ?: return
            if (qs.isEmpty()) return
            paperQuestions = qs
            val auto = qs.count { it.auto }
            triageAuto = auto
            triageManual = qs.size - auto
            triageByType = qs.groupingBy { it.type }.eachCount()
            triageSource = "paper"
            triageStable = true
            paperTotal = qs.size
            addLog("triage", "info", "从缓存恢复：${qs.size} 题（可自动 $auto）")
        } catch (e: Exception) {
            addLog("triage", "warn", "缓存恢复失败：${e.message?.take(60)}")
        }
    }

    /** 把持久化的「空题作业」记录读回内存（App 启动时调一次）。 */    fun restoreBlankWorks() {
        val store = auditStore ?: return
        worksWithBlanks = emptyList()
        store.loadBlankWorks().forEach { line ->
            try {
                val o = org.json.JSONObject(line)
                val key = o.optString("k")
                val blank = o.optInt("b", 0)
                if (key.isBlank() || blank <= 0) return@forEach
                worksWithBlanks = worksWithBlanks + BlankWork(
                    workKey = key,
                    title = o.optString("t", "(未知作业)"),
                    course = o.optString("c", ""),
                    blankCount = blank,
                    total = o.optInt("n", 0),
                    at = o.optLong("at", 0L),
                )
            } catch (_: Exception) {
                // 坏行跳过
            }
        }
        if (worksWithBlanks.isNotEmpty()) {
            addLog("llm", "info", "已从本机恢复 ${worksWithBlanks.size} 份「还有空题」的作业记录")
        }
    }

    /**
     * 整卷采集完成的钩子（宿主注册）。
     *
     * 用途：采集完成后宿主要接着调模型生成答案 —— 那是 Kotlin 侧的事，
     * 不该塞进状态类里。
     */
    var onPaperReady: (() -> Unit)? = null

    /**
     * **采集完成后写题目缓存**（2026-11-13 加）。
     *
     * 参数：(workKey, 标题, 题目列表)。
     * 宿主绑到 `PaperCache.save(...)` —— 下次同一份作业直接读缓存，不再爬。
     */
    var onPaperCollected: ((String, String, List<QuestionInfo>) -> Unit)? = null

    val logs = mutableStateListOf<LogItem>()

    fun addLog(source: String, level: String, msg: String) {
        val text = msg.trim()
        if (text.isEmpty()) return
        /**
         * **写日志必须回主线程**（2026-12-21 修 `ConcurrentModificationException`）。
         *
         * 真机实测 12:23 崩过一次：`java.util.ConcurrentModificationException at
         * SnapshotStateList.kt:341`，进程直接死、刷课中断。
         *
         * 原因：`logs` 是 Compose 的 `SnapshotStateList`，**不是线程安全的**。
         * 而这里会被三方同时写：UI 线程（用户操作）、刷课轮询线程（每 2 秒）、
         * bridge 线程（注入脚本上报）。UI 正在遍历渲染时另一个线程 `add/removeAt`，
         * 就会踩崩。
         *
         * 现在：非主线程一律 `post` 到主线程再改，UI 遍历与写入都在同一线程，冲突消失。
         */
        appendLog(source, level, text)
        // 同时打到 logcat：MIUI 上 adb 截图被限制，logcat 是唯一可靠的自动化验证通道
        when (level.lowercase()) {
            "error" -> Log.e(TAG, "[$source] $text")
            "warn" -> Log.w(TAG, "[$source] $text")
            "debug" -> Log.d(TAG, "[$source] $text")
            else -> Log.i(TAG, "[$source] $text")
        }
    }

    private val logPoster = Handler(Looper.getMainLooper())

    /** 真正改列表的地方（只在主线程执行）。 */
    private fun appendLog(source: String, level: String, text: String) {
        val item = LogItem(System.currentTimeMillis(), source, level, text)
        val doIt = {
            logs.add(item)
            while (logs.size > MAX_LOGS) logs.removeAt(0)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) doIt() else logPoster.post(doIt)
    }

    fun clearLogs() {
        val doIt = { logs.clear() }
        if (Looper.myLooper() == Looper.getMainLooper()) doIt() else logPoster.post(doIt)
    }

    /**
     * **把题目缓存里的选项打出来**（2026-11-29 诊断「选项只显示 A. B. 没内容」）。
     *
     * 目的：判断 label 为空是**采集时就空**（页面 DOM 里就没选项文字，
     * 题干+选项都在图片里）还是**后来丢的**。
     *
     * 缓存存的是采集时的原样，所以这里最权威。
     */
    fun dumpCachedOptions(paperCache: top.xxtauto.app.scan.PaperCache) {
        try {
            val all = paperCache.listAll()
            if (all.isEmpty()) {
                addLog("diag", "warn", "题目缓存为空，没有可查的选项")
                return
            }
            for (e in all.take(8)) {
                addLog("diag", "warn", "缓存《${e.title.take(20)}》：${e.questions.size} 题")
                for (q in e.questions.take(4)) {
                    val opts = q.options.joinToString(" ") {
                        "{值=${it.value} 文本=[${it.label.take(40)}]}"
                    }
                    addLog(
                        "diag", "warn",
                        "  题${q.qid} 型=${q.typeText.take(16)} 题干长=${q.stem.length} " +
                            "图=${q.stemImages.size} 选项数=${q.options.size} :: $opts",
                    )
                }
            }
        } catch (e: Exception) {
            addLog("diag", "warn", "查缓存选项失败：${e.message}")
        }
    }

    /**
     * 把探针结果整份打到 logcat（分段，Log 单条有长度上限）。
     * 用途：MIUI 上 adb 截图被限制，这条日志是自动化取证的唯一通道——
     * 用 `adb logcat -s XXT` 就能把 M0 需要的页面事实抓回电脑。
     */
    private fun state_dump(obj: JSONObject) {
        val pretty = try {
            obj.toString(1)
        } catch (e: Exception) {
            obj.toString()
        }
        val chunk = 3000
        var i = 0
        while (i < pretty.length) {
            val end = minOf(i + chunk, pretty.length)
            addLog("probe", "debug", "PROBE[${i / chunk}] " + pretty.substring(i, end))
            i = end
        }
        addLog(
            "probe",
            "info",
            "页面类型=${obj.optString("pageKind", "?")} 骨架=${obj.optString("skeleton", "?")} " +
                "题目数=${obj.optInt("itemCount", 0)} " +
                "混淆字体=${obj.optJSONObject("flags")?.optBoolean("cxsecretFont", false) ?: false} " +
                "URL=${obj.optString("url", "")}",
        )
    }

    /** 注入脚本通过 JS 桥上报的结构化数据。 */
    fun onBridgeReport(json: String) {
        val obj = try {
            JSONObject(json)
        } catch (e: Exception) {
            addLog("bridge", "error", "上报不是合法 JSON：${json.take(200)}")
            return
        }
        when (obj.optString("kind")) {
            "loaded" -> {
                injectStatus = "已注入 v${obj.optString("version")}"
                addLog("inject", "info", "注入脚本已加载 v${obj.optString("version")}")
            }

            "probe" -> {
                lastProbeJson = obj
                val kind = obj.optString("pageKind", "unknown")
                pageKind = kind
                injectStatus = "已探针：$kind"
                /**
                 * **用页面类型自动判定登录态**（cookie 仍在时学习通给的是个人空间页）。
                 *
                 * ⚠️ **2026-11-05 修一个严重 bug**：
                 *    原条件是 `if (!loggedIn && !sessionChecked)` ——
                 *    一旦 `sessionChecked=true` 就**再也不重判了**。
                 *
                 *    后果（用户实测）：
                 *      「进软件点登录的时候跳转的是网站学习通的登陆页，登陆完又让我在软件登录页又登录一遍」
                 *    —— 网页登录成功、页面已变成 home，但这个分支进不去 →
                 *    `loggedIn` 永远是 false、`showWebLogin` 永远是 true →
                 *    回到 App 后还是登录页，用户得再登一遍。
                 *
                 *    修法：**网页登录模式下每次都重判**。
                 *    另外只要页面是 home，就说明有有效会话 → 直接置 loggedIn=true。
                 */
                when (kind) {
                    "home" -> {
                        val wasLoggedIn = loggedIn
                        loggedIn = true
                        sessionChecked = true
                        // 网页登录模式下，检测到会话就自动收起网页、回到原生界面
                        if (showWebLogin) {
                            showWebLogin = false
                            addLog("login", "info", "网页登录成功，已自动回到 App 界面")
                            /**
                             * ⚠️ **延迟再拉列表**（2026-11-07 修「跳学习通页面几秒」）。
                             *
                             * 原来 `showWebLogin = false` 后**立刻** `openWorklist()`。
                             * 但 Compose 的重组是下一帧的事 —— 这一瞬间 WebView 还 VISIBLE，
                             * 用户看到它去加载作业页，几秒后才被原生界面盖住。
                             *
                             * 延迟 150ms 让重组先完成（WebView 变 INVISIBLE 但 JS 仍在跑），
                             * 页面加载就完全在后台发生。
                             */
                            android.os.Handler(android.os.Looper.getMainLooper())
                                .postDelayed({ onAutoSession?.invoke() }, 150L)
                        } else if (!wasLoggedIn) {
                            addLog("login", "info", "检测到已有会话，跳过登录页")
                            onAutoSession?.invoke()
                        }
                    }

                    /**
                     * **检测到登录页 = 会话失效**（2026-11-05 修「失效不提示」）。
                     *
                     * 用户要求：「这个要显示提醒啊，一旦失效就直接退出
                     * （不是强制退出 app 而是退出 app 中的登录）让重新登陆」。
                     *
                     * ## 原来的 bug
                     *
                     * ```kotlin
                     * "login" -> {
                     *     if (showWebLogin || !sessionChecked) {
                     *         if (!loggedIn) sessionChecked = true   // ← 只在未登录时设
                     *     }
                     * }
                     * ```
                     *
                     * `loggedIn` **从来不会被改回 false**。所以：
                     *  - 你登录过 → `loggedIn = true`
                     *  - 过几天 cookie 失效，学习通把你重定向到登录页
                     *  - 页面探测拿到 `kind = "login"`，但 `loggedIn` 还是 true
                     *  - App 一直以为你登录着 → 拉列表/刷课全部失败，却**不告诉你原因**
                     *
                     * ## 现在的行为
                     *
                     * 只要探测到登录页、且自己认为"已登录"，就判定为**会话失效**：
                     *  1. `loggedIn = false`（退出 App 内的登录态，不是关 App）
                     *  2. 弹一个提示（用户能看到，而不是静默失败）
                     *  3. 自动切到登录页，让用户重新登
                     */
                    "login" -> {
                        /**
                         * ⚠️ **排除「导航中间态」**（2026-11-06 修登录死循环）。
                         *
                         * ## 用户实测的死循环
                         *
                         * 「我一拉取课程就让我登录，登录好几遍还是这样」。
                         *
                         * 日志链条：
                         * ```
                         * [shell] 切到桌面 UA
                         * [shell] 切到课程域（mooc2-ans/visit/interaction）
                         * [probe] pageKind=login  ← 服务端 302 到登录页
                         * [login] 检测到会话失效 → loggedIn=false → 踢回登录
                         * ```
                         *
                         * 这个 login **不是 cookie 真失效**，而是：
                         *  - 那个课程页 URL 会主动重定向到登录页
                         *  - 或者是网页登录流程中本来就停在登录页
                         *
                         * 我们却把它当成「会话过期」，把 `loggedIn` 置 false，
                         * 用户登完再点又来一遍 —— 无限循环。
                         *
                         * ## 现在的策略
                         *
                         * 以下情况**不判失效**（只记日志）：
                         *  1. `showWebLogin == true`  → 用户正在网页登录，本来就在登录页
                         *  2. `shuake.phase` 是拉课程/拉章节 → 导航中间态
                         *  3. 距离上次「拉课程」发起不到 15 秒 → 导航尚未稳定
                         *
                         * 只有**用户在正常浏览时**突然掉到登录页，才判真失效。
                         */
                        val navigating = showWebLogin ||
                            shuake.phase in listOf("拉课程", "拉章节", "解析课程", "过反爬验证") ||
                            (System.currentTimeMillis() - lastShuakeNavAt) < 15_000L
                        if (loggedIn && !navigating) {
                            // 之前是登录状态，且不在导航中间 → 才是真会话过期
                            loggedIn = false
                            sessionChecked = true
                            sessionExpired = true
                            loginError = "学习通登录已失效（长时间未用或已在别处登录），请重新登录"
                            addLog("login", "warn", "检测到会话失效：页面已跳回登录页")
                            // 切到登录页（自绘登录），不强制关 App
                            showWebLogin = false
                            tab = AppTab.Overview
                            // 刷课/扫描的进行中任务也一并中止（没有会话它们必然失败）
                            shuake.loadEnd()
                            shuake.phase = "空闲"
                            shuake.statusText = ""
                            if (scanner.running) {
                                scanner.running = false
                                scanner.phase = "出错"
                                scanner.statusText = "登录失效，扫描已中止"
                            }
                            bgTaskAbort()
                            onSessionExpired?.invoke()
                        } else {
                            // 导航中间态 / 本来就没登录 —— 只记日志，不动登录态
                            sessionChecked = true
                            addLog(
                                "login", "debug",
                                if (navigating) "登录页（导航中间态，不判失效）"
                                else "页面仍在学习通登录页",
                            )
                        }
                    }

                    else -> {
                        // 其它页面（作业列表/详情/答题）说明一定有会话
                        if (!loggedIn) {
                            loggedIn = true
                            sessionChecked = true
                            addLog("login", "info", "检测到业务页面（$kind），判定为已登录")
                            /**
                             * **直达列表页也要走启动流程**（2026-11-27 加）。
                             * 冷启动现在跳过 home 直达作业列表页（省一次整页加载），
                             * 登录判定落在 homework-list 上 —— 这里同样触发
                             * onAutoSession（切总览 / 启动即扫），否则启动流程断链。
                             */
                            onAutoSession?.invoke()
                        }
                    }
                }

                state_dump(obj)
                // 列表页会附带解析好的作业数组 → 直接喂给原生总览页
                obj.optJSONArray("worklist")?.let { arr -> onWorklist(arr) }
                // 答题页/详情页的题型分流结果
                onTriage(obj)
                // 页面变了 → 通知宿主（队列要靠这个推进）
                onPageProbed?.invoke()
            }

            "log" -> addLog("inject", obj.optString("level", "info"), obj.optString("msg"))

            // 整卷采集结果（宿主下发 collectPaper 后，注入脚本上报）
            "paper" -> onPaper(obj)

            // 提交结果（宿主下发 submitAnswers 后，注入脚本上报）
            "submitted" -> onSubmitted(obj)

            // 验证码图片（宿主下发 fetchCaptcha / shuakeCaptcha 后，注入脚本上报）
            "captcha" -> {
                if (obj.optBoolean("ok", false)) {
                    val b64 = obj.optString("base64")
                    val bytes = runCatching {
                        android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                    }.getOrNull()
                    if (obj.optBoolean("forShuake", false)) {
                        // 章节验证码（刷课用）
                        shuake.chapterCaptchaBytes = bytes
                        if (bytes == null) {
                            addLog("shuake", "error", "章节验证码图片解码失败")
                        } else {
                            addLog("shuake", "info", "章节验证码图片已就绪")
                        }
                    } else {
                        submitCaptchaBytes = bytes
                        if (bytes == null) {
                            addLog("submit", "error", "验证码图片解码失败")
                        }
                    }
                } else {
                    addLog("submit", "warn", obj.optString("msg", "验证码获取失败"))
                }
            }

            // 「交完能否修改」的探测结果（2026-11-04）
            "modifiable" -> onModifiable(obj)

            /**
             * **学习通反爬验证码**（2026-11-06）。
             *
             * 注入脚本取到图后上报，交给宿主调视觉模型识别。
             */
            "verifyCaptchaImage" -> {
                onVerifyCaptchaImage?.invoke(
                    obj.optString("imageBase64"),
                    obj.optString("mime").ifBlank { "image/png" },
                )
            }
            "verifyCaptchaSubmitted" -> {
                addLog("shuake", "info", "验证码已提交，等待页面跳转…")
            }

            // 刷课相关上报（M4.5）
            "shuakeCourses" -> onShuakeCourses(obj)
            "shuakeChapters" -> onShuakeChapters(obj)
            "shuakeTasks" -> onShuakeTasks(obj)
            "shuakeSpeed" -> onShuakeSpeed(obj)
            /**
             * **进度底回执**（2026-12-21 加）：把页面里的 `objectId → 已播秒数`
             * 合并落盘（只抬不降）。下次进章节/重启 App 靠它回灌防线。
             */
            "shuakeFloors" -> {
                try {
                    val uid = uidNow()
                    val f = obj.optJSONObject("floors")
                    if (uid.isNotBlank() && f != null) {
                        val m = mutableMapOf<String, Int>()
                        for (k in f.keys()) {
                            val v = f.optInt(k, 0)
                            if (v > 0) m[k] = v
                        }
                        if (m.isNotEmpty()) progressStore?.mergeFloors(uid, m)
                    }
                } catch (_: Exception) {
                }
            }
            "shuakeNext" -> {
                val ok = obj.optBoolean("ok", false)
                addLog("shuake", "info", if (ok) "已点下一节" else "没找到下一节按钮")
                /**
                 * **页面点不到「下一节」→ 宿主接管**（2026-11-11 加）。
                 *
                 * NATIVE 注入页只有任务卡本体、没有章节导航，手动按「跳下一节」
                 * 在那种页面上原本是静默无效的。宿主直接切下一章（3s 防抖）。
                 */
                if (!ok) onShuakeNeedNext(source = "manual", debounceMs = 3_000L)
            }
            /**
             * **播完了但页面没有「下一节」按钮**（2026-11-11 加）。
             *
             * NATIVE 路线注入页没有外层章节导航，自动推进播完后
             * `clickNext()` 必然失败 —— 宿主接管切章。20s 防抖：
             * 切章本身要过 RateGate（最多 ~14s），旧页面的 8 秒重试可能追上来。
             */
            "shuakeNeedNext" -> onShuakeNeedNext(source = "auto", debounceMs = 20_000L)
            /**
             * **图书阅读任务点：打开阅读器**（2026-12-18 加）。
             *
             * 页面里的「去阅读」是 `window.open`，WebView 没开多窗口 → 点了没反应。
             * 注入脚本拼好 `/mooc-ans/course/<bookId>.html?_from_=…` 交宿主导航，
             * 等价于用户亲手点「去阅读」；阅读器页里脚本自己往下翻（真实阅读时长）。
             */
            "shuakeOpenRead" -> {
                val url = obj.optString("url", "")
                if (url.isBlank()) return
                addLog("shuake", "info", "图书阅读：打开阅读器")
                onOpenRead?.invoke(url)
            }
            /**
             * **阅读器本轮翻阅结束**（满 10 分钟）→ 回刷课页核对任务点。
             */
            "shuakeReadRoundDone" -> {
                addLog("shuake", "info", "图书阅读：本轮结束，回刷课页核对任务点")
                onBackToShuake?.invoke()
            }
            /**
             * **随课做题：本节还有未完成章节测验**（FR-09c）。
             * 解析注入脚本给的 tasks（url/title/jobId），交给宿主 Runner 处理。
             */
            "shuakeNeedWork" -> {
                val arr = obj.optJSONArray("tasks")
                val tasks = mutableListOf<top.xxtauto.app.shuake.PendingWorkTask>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val t = arr.optJSONObject(i) ?: continue
                        val url = t.optString("url", "")
                        if (url.isBlank()) continue
                        tasks.add(
                            top.xxtauto.app.shuake.PendingWorkTask(
                                url = url,
                                title = t.optString("title", ""),
                                jobId = t.optString("jobId", ""),
                            ),
                        )
                    }
                }
                if (tasks.isEmpty()) return
                shuake.workTotal = tasks.size
                addLog("shuake", "info", "本节检测到 ${tasks.size} 个待做章节测验")
                onShuakeNeedWork?.invoke(tasks)
            }
            /** 随课做题：宿主复查本节剩余 Work 任务点时注入脚本的回执。 */
            "shuakeWorkTasks" -> {
                val arr = obj.optJSONArray("tasks")
                val n = arr?.length() ?: 0
                addLog("shuake", "debug", "本节剩余测验任务点：$n 个")
            }
            /** 随课做题：checkWorkState 的限次/限时结构上报。 */
            "workState" -> {
                val ws = top.xxtauto.app.shuake.ShuakeWorkRunner.WorkState(
                    limitWorkSubmitTimes = obj.optInt("limitWorkSubmitTimes", -1),
                    addTimes = obj.optInt("addTimes", -1),
                    isWorkEnd = obj.optBoolean("isWorkEnd", false),
                )
                lastWorkState = ws
                addLog("shuake", "debug", "测验状态：限次=${ws.limitWorkSubmitTimes} 已加=${ws.addTimes} 截止=${ws.isWorkEnd}")
            }
            "shuakeScroll" -> Unit
            /**
             * **混淆字体认字**（2026-12-17 加）：交给宿主视觉模型识别字形图，
             * 结果通过命令 `shuakeOcrMap` 回给页面。
             */
            "shuakeOcr" -> {
                val img = obj.optString("image", "")
                val chars = obj.optString("chars", "")
                if (img.isBlank() || chars.isBlank()) {
                    addLog("shuake", "warn", "混淆字体识别：收到空请求，忽略")
                } else {
                    addLog("shuake", "info", "混淆字体识别：${chars.length} 个假字，交给视觉模型…")
                    onShuakeOcr?.invoke(img, chars)
                }
            }

            /**
             * **注入脚本报错时，同时更新界面状态**（2026-11-05 修「无限转圈」）。
             *
             * 用户反馈：「刷课拉不下来」——实测界面永远停在「正在解析课程列表…」。
             *
             * 根因：脚本失败时 `kind: "error"` 只 `addLog`，**不碰 `statusText`**。
             * 界面上那条状态是 Kotlin 侧设的，脚本这边失败了它也不知道，
             * 于是用户看到的是"永远在解析"（实际早就失败了）。
             *
             * 现在：如果刷课正在「拉课程/拉章节/解析」阶段，失败就直接把原因显示到界面上，
             * 并结束 loading 状态（让用户能重试，而不是干等）。
             */
            "error" -> {
                val msg = obj.optString("msg")
                addLog("inject", "error", msg)
                val sk = shuake
                if (sk.phase in listOf("拉课程", "拉章节", "解析课程", "解析章节", "过验证码", "拉任务")) {
                    /**
                     * **拉课程失败给明确引导**（2026-11-06）。
                     *
                     * 实测：`mooc2-ans` 域的 cookie 可能没同步（尤其网页登录后），
                     * 任何 POST/GET 都会被 302 到 passport2 登录页。
                     *
                     * 这时候不该只显示「Failed to fetch」让用户干瞪眼 ——
                     * 直接告诉用户：去点「打开网页自己点」，在可见网页里登一次，
                     * 把 mooc2-ans 域的会话补齐，回来就能拉了。
                     */
                    val isCourseFetchFail = sk.phase == "拉课程" &&
                        (msg.contains("Failed to fetch", true) ||
                            msg.contains("拉课程列表", true) ||
                            msg.contains("HTTP", true))
                    sk.statusText = if (isCourseFetchFail) {
                        "课程域会话没同步 —— 点「打开网页自己点」，在网页里登录学习通一次，回来再拉"
                    } else {
                        "❌ $msg"
                    }
                    sk.phase = "出错"
                    sk.loadEnd()
                    bgTaskAbort()
                    if (isCourseFetchFail) {
                        addLog("shuake", "warn", "课程域 cookie 未同步：需要用户在可见网页里登录一次 mooc2-ans")
                    }
                }
            }

            else -> addLog("inject", "debug", json.take(400))
        }
    }

    /**
     * 接收整卷采集结果。
     *
     * 上报结构见 `src/main.ts` 的 `kind: "paper"`。
     */
    /**
     * **学习通「提示页」的文字**（2026-11-29 加）。
     *
     * 采集 0 题时，如果服务端返回的是提示页（而不是题目页），
     * 这里存着提示文字（如「已过时效，不能操作!」），UI 用它告诉用户真相。
     */
    var paperTip by mutableStateOf<String?>(null)

    private fun onPaper(obj: JSONObject) {
        val count = obj.optInt("count", 0)
        val expected = if (obj.isNull("expected")) null else obj.optInt("expected", 0)

        // ⚠️ 采集到 0 题 = 没采到东西（页面不是答题页 / 参数不对 / 作业已失效）→ 当失败处理
        if (count == 0) {
            collecting = false
            /**
             * ⚠️⚠️ **把学习通「提示页」的文字带出来**（2026-11-29 修「AI 作答好久没显示完成」）。
             *
             * ## 实测
             *
             * 《大数据编程技术作业二》的答题页不是题目页，是学习通的提示页：
             * **「信息提示 已过时效，不能操作!」**
             *
             * 列表页还显示「未提交 · 剩余20小时8分钟」，但**服务端已经不让答了**
             * （老师关了提交入口 / 过了有效期）—— 列表状态和实际状态不一致。
             *
             * 不把这个提示带出来的话，用户看到的就是「AI 作答了好久都没显示完成」，
             * 以为是 App 卡住了，反复点、反复等。
             */
            val warns = mutableListOf<String>()
            obj.optJSONArray("warnings")?.let { w ->
                for (i in 0 until w.length()) warns.add(w.optString(i))
            }
            val tip = warns.firstOrNull { it.startsWith("学习通提示页：") }
                ?.removePrefix("学习通提示页：")
                ?.trim()
            if (!tip.isNullOrBlank()) {
                paperTip = tip
                addLog("paper", "warn", "学习通提示：$tip")
            } else {
                addLog("paper", "warn", "整卷采集到 0 题（页面可能不是答题页）")
            }
            onPaperReady?.invoke()
            return
        }
        paperTip = null

        val questions = mutableListOf<QuestionInfo>()
        obj.optJSONArray("questions")?.let { arr ->
            for (i in 0 until arr.length()) {
                val q = arr.optJSONObject(i) ?: continue
                val options = mutableListOf<OptionInfo>()
                q.optJSONArray("options")?.let { oa ->
                    for (j in 0 until oa.length()) {
                        val o = oa.optJSONObject(j) ?: continue
                        options.add(OptionInfo(o.optString("value"), o.optString("label")))
                    }
                }
                // 分流结论与题目同序
                val tr = obj.optJSONArray("triage")?.optJSONObject(i)
                questions.add(
                    QuestionInfo(
                        qid = q.optString("qid"),
                        type = tr?.optString("type") ?: "unknown",
                        typeText = q.optString("typeText"),
                        stem = q.optString("stem"),
                        options = options,
                        blanks = q.optInt("blanks", 0),
                        auto = tr?.optString("verdict") == "auto",
                        reason = tr?.optString("reason")?.takeIf { it.isNotBlank() },
                        score = if (q.isNull("score")) null else q.optDouble("score", 0.0),
                        answered = q.optBoolean("answered", false),
                        answerFields = q.optJSONArray("answerFields")?.let { arr ->
                            (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { s -> s.isNotBlank() } }
                        } ?: q.optString("answerField").takeIf { it.isNotBlank() }?.let { listOf(it) } ?: emptyList(),
                        stemImageBase64 = q.optString("stemImageBase64").takeIf { it.isNotBlank() },
        stemImageMime = q.optString("stemImageMime").takeIf { it.isNotBlank() },
        stemImages = q.optJSONArray("stemImages")?.let { arr ->
                            (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { s -> s.isNotBlank() } }
                        } ?: emptyList(),
                    ),
                )
            }
        }
        paperQuestions = questions
        paperExpected = expected
        // 记下这份整卷属于哪个作业（2026-11-12）——「让 AI 做」按钮据此判断要不要重新打开
        paperWorkRef = triageWorkRef
        /**
         * **按作业缓存采集结果**（2026-11-13 加，修「扫描器误报没采到题目」）。
         *
         * ⚠️ 必须放在 `paperWorkRef = triageWorkRef` **之后** ——
         * 之前放在前面，那一刻 `paperWorkRef` 还是 null，缓存根本没写进去。
         * 扫描器那边按 `hw.ref.taskrefId` 查这张表。
         *
         * ⚠️⚠️ **2026-11-15 修：三级兜底拿 taskrefId**。
         *
         * 实测日志：`[paper] 拿不到 taskrefId，这份作业的题目没能缓存`
         * —— 用户**直接点作业**（不经过「看题型」/扫描）时，
         * `triageWorkRef` 和 `paperWorkRef` **都是 null**，
         * 老代码 `?.let` 直接跳过 → 缓存根本没写 → 重启后题目数又归零。
         *
         * 现在三级兜底：
         * 1. `triageWorkRef.taskrefId`
         * 2. `paperWorkRef.taskrefId`
         * 3. **从 `currentUrl` 的 query 里抠 `taskrefId=`**（最可靠，页面就在那儿）
         */
        val cacheKey = triageWorkRef?.taskrefId?.takeIf { it.isNotBlank() }
            ?: paperWorkRef?.taskrefId?.takeIf { it.isNotBlank() }
            ?: lastTaskrefId.takeIf { it.isNotBlank() }
            ?: Regex("[?&]taskrefId=(\\d+)").find(currentUrl)?.groupValues?.getOrNull(1)
        cacheKey?.let { key ->
            paperByWork[key] = questions
            /**
             * **落盘题目缓存**（2026-11-13 加）：下次同一份作业直接读，不再爬。
             * 标题用 `pageTitle`（页面标题，最接近作业名）。
             */
            onPaperCollected?.invoke(key, pageTitle, questions)
            addLog("paper", "info", "已缓存这份作业的 ${questions.size} 题（key=$key）")
        } ?: run {
            addLog(
                "paper", "warn",
                "拿不到 taskrefId，这份作业的题目没能缓存（url=${currentUrl.take(80)}）",
            )
        }
        /**
         * 记下"当前在做哪份作业" —— 真提交审计要用。
         * 页面标题（state.pageTitle 由 WebShell 从 WebView 取）最接近作业名。
         */
        if (pageTitle.isNotBlank() && pageTitle != "学习通") currentWorkTitle = pageTitle
        paperTokens = obj.optString("encWork") ?: ""
        limitSubmitTimes = obj.optInt("limitSubmitTimes", 0)
        if (expected != null && expected > 0) paperTotal = expected
        /**
         * ⚠️ **采集到的实际题数也要写进 paperTotal**（2026-11-15 加）。
         *
         * 之前只在 `expected > 0`（详情页报的题数）时赋值。
         * 但很多时候详情页没给 `expected`，`paperTotal` 一直是 0，
         * 于是下面「排除单题探测」的判断（`paperTotal > 1`）失效，
         * 单题结果又能把整卷结论覆盖成「0 可自动 / 1 需人工」。
         *
         * 采到 N 题就是 N 题，这是最硬的事实。
         */
        if (questions.isNotEmpty()) paperTotal = questions.size

        val auto = questions.count { it.auto }
        triageAuto = auto
        triageManual = questions.size - auto
        triageByType = questions.groupingBy { it.type }.eachCount()
        /**
         * ⚠️ **标记为「整卷级结果」**（2026-11-15 加）。
         *
         * 有了这个标记，`onTriage` 里的**详情页估算就不会再覆盖**它
         * （见 `hasPaperResult` 判断）。
         *
         * 之前这里没设，导致：
         * 整卷采到 16 题 → 详情页估算「1 题需人工」→ 覆盖成 0 可自动 → 按钮消失。
         */
        triageSource = "paper"
        triageStable = true

        obj.optJSONArray("warnings")?.let { w ->
            for (i in 0 until w.length()) {
                val msg = w.optString(i)
                if (msg.isNotBlank()) addLog("paper", "warn", msg)
            }
        }
        addLog("paper", "info", "整卷已采集：${questions.size} 题（可自动 $auto / 需人工 ${questions.size - auto}）")
        collecting = false
        onPaperReady?.invoke()
    }

    /** 刷课状态（M4.5）。 */
    var shuake by mutableStateOf(top.xxtauto.app.shuake.ShuakeState())

    /** 刷课的完整流程推进（宿主注册）。 */
    var onShuakeFlow: (() -> Unit)? = null

    // ── 刷课上报处理（M4.5）──────────────────────────────────

    private fun onShuakeCourses(obj: JSONObject) {
        val list = mutableListOf<top.xxtauto.app.shuake.ShuakeCourse>()
        obj.optJSONArray("courses")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                list.add(
                    top.xxtauto.app.shuake.ShuakeCourse(
                        courseId = c.optString("courseId"),
                        clazzId = c.optString("clazzId"),
                        cpi = c.optString("cpi"),
                        title = c.optString("title"),
                        href = c.optString("href"),
                        term = c.optString("term"),
                    ),
                )
            }
        }
        /**
         * **过滤掉「空课名单」里已知没章节的课**（2026-11-06）。
         *
         * 这就是用户要的「拉取的时候直接排除掉」——
         * 只是判定时机从「拉取时批量探测」改成「点过一次后记住」。
         *
         * 原因：批量探测会触发学习通反爬
         * （`antispiderShowVerify.ac` 验证页），导致点课程都进不去。
         * 详见 `SettingsStore.emptyCourseIds` 的注释。
         */
        val hidden = emptyCourseIds
        val visible = if (hidden.isEmpty()) list else list.filter { it.courseId !in hidden }
        val removed = list.size - visible.size

        shuake.courses = visible
        onCoursesPersist?.invoke(visible)
        shuake.phase = "选课程"
        shuake.statusText = buildString {
            append("共 ${visible.size} 门课，选一门开始")
            if (removed > 0) append("（已隐藏 $removed 门没章节的）")
        }
        shuake.loadProgress("已完成：${visible.size} 门课", visible.size)
        shuake.loadEnd()
        /**
         * ⚠️ **弹窗延后到预检完成后再说**（2026-11-07 修）。
         *
         * 第一版在这里直接 `bgTaskFinish`，弹窗写的是"共 52 门"；
         * 而预检 55 秒后才把空课剔掉、列表变成 24 门 ——
         * 用户看到弹窗说 52、背后列表只有 24，自相矛盾。
         *
         * 现在：**只在没有预检可做时**（列表已被历史黑名单过滤干净）才立刻弹窗；
         * 否则交给预检结束时的回调去弹（那时数字才是最终值）。
         */
        val needProbe = visible.isNotEmpty()
        if (!needProbe) {
            bgTaskFinish(
                "课程拉取完成",
                "共 0 门课程（全部被判定为没有章节）。",
            )
        }
        addLog(
            "shuake",
            "info",
            "拉到 ${visible.size} 门课程" + if (removed > 0) "（隐藏 $removed 门空课）" else "",
        )
        /**
         * **拉完课程立即触发后台预检**（2026-11-07 加，问题①）。
         *
         * 用户原话：「没有课程的给个判断给踢掉，有的留下」。
         *
         * ## 为什么之前不敢做
         *
         * 旧注释写着「批量探测会触发反爬」。但那说的是**用 WebView 导航**去探测
         * （`loadUrl(stucoursemiddle)` → 0.2 秒内被重定向到 `antispiderShowVerify.ac`）。
         *
         * 现在改为**原生侧纯 HTTP GET `studentcourse`**：
         *  - 不是导航，不触发 `antispiderShowVerify`
         *  - 带 WebView 的 cookie，服务端当作正常请求
         *  - Python 直连实测连发多门全部 200（见《开发文档》§21.35）
         *
         * ## 限速
         *
         * 串行 + 每门间隔 ≥1000ms。结果进黑名单后永久生效，只需跑一次。
         * 宁可慢一点，也不给风控留把柄。
         */
        onCoursesLoadedForProbe?.invoke(visible)
    }

    private fun onShuakeChapters(obj: JSONObject) {
        val list = mutableListOf<top.xxtauto.app.shuake.ShuakeChapter>()
        obj.optJSONArray("chapters")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                list.add(
                    top.xxtauto.app.shuake.ShuakeChapter(
                        chapterId = c.optString("chapterId"),
                        title = c.optString("title"),
                        index = c.optString("index"),
                        unit = c.optString("unit"),
                        finished = c.optBoolean("finished", false),
                    ),
                )
            }
        }
        /**
         * **拉章节时过滤掉已判定的空章节**（2026-11-08 加）。
         *
         * `emptyChapterIds` 是运行时累积的：某章进过 `knowledge/cards`
         * 且 `attachments` 为空 → 记进去。这里重新拉章节时直接过滤，
         * 回课程列表再进来也不会让空章节复活。
         */
        shuake.chapters = list.filter { it.chapterId !in shuake.emptyChapterIds }
        /**
         * **拉取已结束**（2026-11-07 加）—— 此时才知道是真失败还是还没拉。
         * 配合 `failedCourse` 的判定条件，避免课程列表阶段全标红。
         */
        shuake.chapterFetchStarted = false
        shuake.courseEnc = obj.optString("enc").takeIf { it.isNotBlank() }
        // 页头「已完成任务点: X/Y」总进度（2026-12-16 加，章节没整章过时也能量出真实进度）
        /**
         * **只增不减**（2026-12-21 改，治「APP 进度清零」）。
         *
         * 原来是 `pointsDone = optInt("pointsDone", 0)`：只要这次响应没带字段、
         * 或课程空/解析失败，进度立刻掉成 0，界面看着像被清零了。
         * 现在：服务端没给 → 保留旧值；服务端给了 → 与本地落盘值取 max。
         */
        /** 本次服务端响应的任务点真值（-1 = 没带字段）；归档判据只认这个，不认合并后的本地值。 */
        var srvDone = -1
        var srvTotal = -1
        run {
            val cid = shuake.selectedCourse?.courseId ?: ""
            val uid = uidNow()
            val sDone = obj.optInt("pointsDone", -1)
            val sTotal = obj.optInt("pointsTotal", -1)
            srvDone = sDone
            srvTotal = sTotal
            /** 平台原值单独存一份，界面和合并值（本地累计）分开显示（2026-12-25 加）。 */
            if (sDone >= 0) shuake.pointsSrvDone = sDone
            if (sTotal > 0) shuake.pointsSrvTotal = sTotal
            val stored = if (cid.isNotBlank() && uid.isNotBlank()) progressStore?.points(uid, cid) else null
            val mergedDone = maxOf(
                if (sDone >= 0) sDone else shuake.pointsDone,
                stored?.first ?: 0,
            )
            val mergedTotal = maxOf(
                if (sTotal > 0) sTotal else shuake.pointsTotal,
                stored?.second ?: 0,
            )
            shuake.pointsDone = mergedDone
            shuake.pointsTotal = mergedTotal
            if (cid.isNotBlank() && uid.isNotBlank()) {
                progressStore?.savePoints(uid, cid, mergedDone, mergedTotal)
            }
        }
        shuake.phase = "选章节"
        /**
         * **区分「确实没内容」和「拉取失败」**（2026-11-05 修）。
         *
         * 实测：新版学习通对纯作业课/通知课返回 `<h2>已完成任务点: 0/0</h2>` + `nodata`，
         * 完全没有章节 DOM。这不是失败，是**这门课本来就没东西可刷**。
         *
         * 之前一律显示"N 个章节"（N=0）+ 红色"没拉到章节"，用户以为是 bug，
         * 反复换课试。现在按 `empty` 标记给准确文案。
         */
        val isEmptyCourse = obj.optBoolean("empty", false)
        /**
         * **确认空课 → 记进名单，下次拉取自动隐藏**（2026-11-06）。
         *
         * 这就是用户要的「拉取的时候直接排除掉」的实现方式：
         * 点一次发现真的没内容，以后它就不出现在列表里。
         *
         * ⚠️ 只在 `isEmptyCourse == true`（响应里有 `0/0 任务点` 或 `nodata`）时记录，
         *    **解析失败不算**（那是我们的问题，不能因此把课隐藏掉）。
         */
        if (list.isEmpty() && isEmptyCourse) {
            val cid = shuake.selectedCourse?.courseId ?: ""
            val ctitle = shuake.selectedCourse?.title ?: ""
            if (cid.isNotBlank()) {
                emptyCourseIds = emptyCourseIds + cid
                onMarkCourseEmpty?.invoke(cid)
                addLog("shuake", "info", "《$ctitle》确认没章节，已记入空课名单（下次拉取不再显示）")
            }
        }
        val openCount = list.count { !it.finished }
        val doneCount = list.size - openCount
        /**
         * **全完成 → 交给宿主自动归档**（2026-12-01 加，需求二）。
         *
         * 硬条件「章节列表非空」由 [top.xxtauto.app.shuake.ShuakeArchive.shouldAutoArchive]
         * 保证：章节数为 0 的课永远不归档，只可能进空课名单（上面那一段）。
         *
         * 其余「不要归档」的闸门（不用刷 / 手动移回过 / 已在名单里）
         * 在宿主 `MainActivity.state.onMarkCourseDone` 里统一判，不在这里重复。
         */
        val curCid = shuake.selectedCourse?.courseId?.takeIf { it.isNotBlank() }
        if (top.xxtauto.app.shuake.ShuakeArchive.shouldAutoArchive(list, srvDone, srvTotal)) {
            curCid?.let { cid -> onMarkCourseDone?.invoke(cid, list.size) }
        } else if (curCid != null && curCid in shuake.doneCourseIds && list.isNotEmpty()) {
            /** 归档后服务端回退 / 仍有待完成 → 摘掉「已刷完」，放回主线（自愈）。 */
            onUnmarkCourseDone?.invoke(curCid, openCount)
        }
        shuake.statusText = when {
            list.isNotEmpty() ->
                "${list.size} 个章节 · 未完成 $openCount" + if (doneCount > 0) " · 已完成 $doneCount" else ""
            isEmptyCourse -> "这门课没有可刷章节 —— 已记住，下次拉取不再显示它"
            else -> "拉到 0 章节（可能是解析问题，请把日志反馈）"
        }
        addLog(
            "shuake",
            if (list.isEmpty() && !isEmptyCourse) "warn" else "info",
            if (isEmptyCourse) "这门课没有可刷章节（0/0）" else "拉到 ${list.size} 个章节",
        )
    }

    private fun onShuakeTasks(obj: JSONObject) {
        val list = mutableListOf<top.xxtauto.app.shuake.ShuakeTask>()
        obj.optJSONArray("tasks")?.let { arr ->
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i) ?: continue
                val type = t.optString("type")
                val finished = t.optBoolean("finished", false)
                val autoable = when {
                    finished -> false
                    type == "VIDEO" || type == "Audio" || type == "Document" || type == "Read" -> true
                    else -> false
                }
                list.add(
                    top.xxtauto.app.shuake.ShuakeTask(
                        jobId = t.optString("jobId"),
                        type = type,
                        title = t.optString("title"),
                        duration = if (t.isNull("duration")) null else t.optInt("duration", 0),
                        finished = finished,
                        autoable = autoable,
                        reason = if (autoable) null else if (finished) "已完成" else "要人工处理",
                    ),
                )
            }
        }
        shuake.tasks = list
        shuake.phase = "刷课中"
        /**
         * **区分「这章真的没任务」和「解析失败」**（2026-11-07 加）。
         *
         * 实测：`attachments` 可能是**空数组** ——
         * ```json
         * mArg = {"attachments":[],"coursename":"九型人格之职场心理",…}
         * ```
         * 这是**服务端明确告诉你这一章没有任务点**（纯讲义章节），
         * 不是我们解析错了。
         *
         * 之前一律显示「0 个任务」，用户会以为是 bug。
         * 现在按 `empty` 标记给准确文案（该标记由注入脚本传上来）。
         */
        val isEmptyChapter = obj.optBoolean("empty", false)
        val doneCount = list.count { it.finished }
        val activeCount = list.size - doneCount
        shuake.statusText = when {
            list.isNotEmpty() ->
                "${list.size} 个任务 · 未完成 $activeCount · 已完成 $doneCount"
            isEmptyChapter ->
                "这一章没有任务点（纯讲义/无视频）—— 已自动跳过"
            else ->
                "拉到 0 个任务（可能解析失败，请把日志反馈）"
        }
        addLog(
            "shuake",
            "info",
            "拉到 ${list.size} 个任务（未完成 $activeCount / 已完成 $doneCount）" +
                if (isEmptyChapter) "，本章 attachments 为空" else "",
        )

        /**
         * **空章节就地删掉 + 自动跳下一节**（2026-11-08 加，用户要求「是空的就删掉」）。
         *
         * ## 为什么要这么做
         *
         * "空章节"只有进了 `knowledge/cards` 才知道（列章节时无法预知）。
         * 如果用户开着自动刷课，撞上空章节就会卡在那里，得手动点下一节 ——
         * 刷课体验直接断掉。
         *
         * ## 三步
         *
         * 1. 从 `chapters` 里移除该章（UI 立刻不再显示）
         * 2. 记进 `emptyChapterIds`（回列表重进也不会再冒出来）
         * 3. 调 `onSkipEmptyChapter` → 宿主点「下一节」，自动继续
         *
         * ⚠️ 只在 `empty == true` 时删 —— 那是服务端明确说没任务点。
         *    解析失败（empty=false 但 0 任务）**不能删**，否则会误杀有内容的章节。
         */
        if (isEmptyChapter) {
            val cid = shuake.selectedChapter?.chapterId ?: ""
            if (cid.isNotBlank()) {
                shuake.emptyChapterIds = shuake.emptyChapterIds + cid
                val before = shuake.chapters.size
                shuake.chapters = shuake.chapters.filter { it.chapterId != cid }
                shuake.selectedChapter = null
                addLog(
                    "shuake", "info",
                    "《${shuake.selectedCourse?.title ?: ""}》空章节 $cid 已剔除" +
                        "（$before → ${shuake.chapters.size}），自动跳下一节",
                )
                onSkipEmptyChapter?.invoke()
                /** 空章节不需要导航到 cards 页（那里也没视频），直接返回。 */
                return
            }
        }

        /**
         * **拿到任务后，必须让 WebView 真正导航到任务卡页**（2026-11-07 加，刷课关键）。
         *
         * ## 为什么
         *
         * 我们现在只是 fetch 了 `knowledge/cards` 的 HTML 字符串、从中解析出任务清单，
         * **页面本身并没有被渲染** —— 所以：
         * - `video` 数量永远是 0
         * - 调 `playbackRate` 无处可调
         * - 「继续播放 / 下一节」点了没反应
         *
         * ⇒ 必须导航过去，让学习通自己的 JS 渲染出 `<video>` 播放器，
         * 之后倍速/播放/下一节才真正有作用对象。
         *
         * 交给宿主执行（`onOpenTaskCards` 钩子），因为 AppState 不该直接碰 WebView。
         */
        onOpenTaskCards?.invoke()
    }

    /** 上次宿主切章的时间戳（防抖用，auto / manual 分开计）。 */
    private var lastAutoNextAt = 0L
    private var lastManualNextAt = 0L
    /** 防抖窗口内被挡下的「切下一章」补偿任务时间戳（0 = 没有待补）。 */
    private var pendingNextRetryAt = 0L

    /**
     * **宿主切下一章**（2026-11-11 加）。
     *
     * 在自己维护的章节列表里选当前章节的下一章，交给 [onShuakeAutoAdvance]。
     * 最后一章 → 自动刷课收尾完成。防抖防旧页面 8 秒重试导致跳章。
     */
    private fun onShuakeNeedNext(source: String, debounceMs: Long) {
        /**
         * **随课做题期间一律不许切章**（2026-12-17 修，真机抓到的断链点）。
         *
         * 测验页里没有 video，注入脚本会判「本节已完成」→ 上报 `shuakeNeedNext`，
         * 宿主照办就把正在采集/作答的测验页顶掉（日志里 20:37:39 开采集、
         * 20:37:44 宿主切下一章、20:37:45 回执回来页面已经没了）。
         * 注入侧已加同口径拦截，这里是二道闸：测验没结算完，谁报都不切。
         */
        if (source == "auto" && (!shuake.workNow.isNullOrBlank() || shuake.phase == "随课做题")) {
            addLog("shuake", "debug", "随课做题进行中，忽略自动切章请求（$source）")
            return
        }
        val now = System.currentTimeMillis()
        if (source == "auto") {
            /**
             * ⚠️ **防抖窗口内不能直接丢弃**（2026-12-17 修「已完成章节连跳卡死」）。
             *
             * 注入脚本对**同一个页面只上报一次** `shuakeNeedNext`
             * （`xxt_needNext_sent` 去重，目的是防止每 3 秒刷屏）。
             *
             * 但「随课做题」开启后要顺序扫过已完成章节：
             * 上一章切过来才 10 秒，新页面的上报就落在 20 秒防抖窗口里被丢掉，
             * 而这一页**再也不会重发** → 自动刷课就永远停在这一章（实测 m原 导论2 卡死）。
             *
             * 现在：窗口内先记下「待切」，到点自动补一刀（章节没变才补）。
             */
            val since = now - lastAutoNextAt
            if (since < debounceMs) {
                if (pendingNextRetryAt == 0L) {
                    pendingNextRetryAt = now + (debounceMs - since) + 300L
                    val chapterAtSchedule = shuake.selectedChapter?.chapterId
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        pendingNextRetryAt = 0L
                        if (!shuake.autoRunning) return@postDelayed
                        if (shuake.selectedChapter?.chapterId != chapterAtSchedule) return@postDelayed
                        if (System.currentTimeMillis() - lastAutoNextAt >= debounceMs - 100L) {
                            onShuakeNeedNext("auto", 0L)
                        }
                    }, debounceMs - since + 300L)
                }
                return
            }
            lastAutoNextAt = now
        } else {
            if (now - lastManualNextAt < debounceMs) return
            lastManualNextAt = now
        }
        val chapters = shuake.chapters
        val curId = shuake.selectedChapter?.chapterId
        val idx = chapters.indexOfFirst { it.chapterId == curId }
        /**
         * ⚠️ **找不到当前章节就别切**（2026-12-16 修）：`drop(idx + 1)` 在 idx = -1 时
         * 变成 `drop(0)` → 会从课程**第一章**重新开刷，死循环。
         */
        if (idx < 0) {
            addLog("shuake", "warn", "当前章节不在章节列表里，无法自动切下一章（请手动选章节）")
            return
        }
        /** 下一章：向后找第一个未完成章节，已完成章节直接跳过（2026-11-28 加）。 */
        val next = if (shuake.doWorkEnabled) {
            /**
             * **随课做题开着 → 不跳过已完成章节**（2026-12-17 修，与 MainActivity.advanceChapter 同步）。
             *
             * 已刷完的章节里可能还挂着没做的章节测验，跳过它们等于永久漏做。
             * 已完成章节进去后注入脚本会立刻判「任务已完成」，
             * 有测验就交给随课做题，没有就直接切下一章，不重播视频。
             */
            chapters.drop(idx + 1).firstOrNull()
        } else {
            chapters.drop(idx + 1).firstOrNull { !it.finished }
        }
        if (next == null) {
            /**
             * **「本地章节全绿」≠「平台已记账」**（2026-12-25 加）。
             *
             * 实测：章节列表全标 finished、界面写「本课程章节全部刷完」，
             * 但服务端页头只认 69/109（本地合并值 87/109）—— 差 18 个任务点。
             * 现在按平台原值区分：没刷满就明确说「平台还差 N 个」，别报「刷完」。
             */
            val srvTotal = shuake.pointsSrvTotal
            val srvDone = shuake.pointsSrvDone
            if (srvTotal > 0 && srvDone < srvTotal) {
                addLog(
                    "shuake", "warn",
                    "本地章节都走完了，但平台只确认 $srvDone/$srvTotal —— 还差 ${srvTotal - srvDone} 个任务点，已暂停",
                )
                shuake.autoRunning = false
                shuake.phase = "完成"
                shuake.statusText =
                    "平台确认 $srvDone/$srvTotal 任务点（差 ${srvTotal - srvDone} 个）—— 本地显示完成不算数"
            } else {
                addLog("shuake", "info", "已是最后一章 —— 自动刷课完成 ✅")
                shuake.autoRunning = false
                shuake.phase = "完成"
                shuake.statusText = "本课程章节全部刷完"
            }
            return
        }
        addLog("shuake", "info", "宿主切下一章（$source）：${next.index} ${next.title}")
        if (source == "auto") shuake.autoNextCount += 1
        onShuakeAutoAdvance?.invoke(next)
    }

    /** 用户切换「随课做题」开关（FR-09c）。宿主收到后下发命令给注入脚本。 */
    fun setDoWork(enabled: Boolean) {
        shuake.doWorkEnabled = enabled
        addLog("shuake", "info", if (enabled) "随课做题：开" else "随课做题：关")
        onDoWorkToggle?.invoke(enabled)
    }

    private fun onShuakeSpeed(obj: JSONObject) {
        shuake.currentRate = obj.optDouble("rate", 1.0)
        // 实测有效倍速（进度增量÷墙钟，EMA 平滑）—— 极速档跳秒也算进去
        shuake.effRate = obj.optDouble("effRate", 0.0)
        shuake.videoCount = obj.optInt("videoCount", 0)
        shuake.docBlocked = obj.optBoolean("docBlocked", false)
        shuake.playing = obj.optBoolean("playing", false)
        shuake.currentTime = obj.optInt("currentTime", 0)
        shuake.duration = obj.optInt("duration", 0)
        shuake.docProgress = obj.optInt("docProgress", 0)
        shuake.sectionDone = obj.optBoolean("sectionDone", false)
        checkArchiveAfterSectionDone()
        obj.optString("autoAction", "").takeIf { it.isNotBlank() }?.let {
            shuake.autoActionText = it
        }
        watchShuakeStall()
    }

    /**
     * **刷课中「整课刷完」即时判定**（2026-12-22 加）。
     *
     * 原来只有 `onShuakeChapters`（进课时拉一次章节）会判 `shouldAutoArchive`。
     * 刷课中途自动推进把最后一节刷完，宿主手里还是进课那刻的旧快照 →
     * 课程继续挂在主线，必须退出重进才会归档（实测 2026-12-22）。
     *
     * 这里在每节上报 `sectionDone=true` 时即时重算：把**当前节**视作已完成
     * （不改写列表，避免误标 `finished` 影响后续跳章），其余章节全绿 → 归档。
     */
    private fun checkArchiveAfterSectionDone() {
        if (!shuake.sectionDone) return
        val list = shuake.chapters
        if (list.isEmpty()) return
        val curId = shuake.selectedChapter?.chapterId ?: return
        if (curId.isBlank()) return
        val allDone = list.all { it.finished || it.chapterId == curId }
        if (!allDone) return
        val cid = shuake.selectedCourse?.courseId?.takeIf { it.isNotBlank() } ?: return
        if (cid in shuake.doneCourseIds || cid in shuake.noBrushCourseIds || cid in shuake.doneReturnCourseIds) return
        onMarkCourseDone?.invoke(cid, list.size)
    }

    /**
     * **卡节看门狗**（2026-12-17 加）。
     *
     * 用户实测反馈：「有时候自己不会自动跳到下一节，得我手动点」。
     *
     * 已知两个根因都已修（跳过已完成章节 / 防抖丢弃 needNext），但注入脚本对同一页面
     * **只上报一次** needNext，只要宿主那一次打开章节失败（网络抖、WebView 重建、
     * 播放器报错导致 sectionDone 一直为假），后面就再没有人来推 —— 页面永远停在原地。
     *
     * 这里用宿主自己收到的实时进度做兜底：同一个章节、进度 3 分钟没动、
     * 也不是「刚好播完在等切章」的状态 → 主动切下一章。
     */
    private fun watchShuakeStall() {
        if (!shuake.autoRunning) {
            stallChapterId = null
            stallSinceAt = 0L
            stallLastTime = -1
            return
        }
        /** 随课做题进行中：页面是作业页，进度本来就不动，不能算卡住。 */
        if (!shuake.workNow.isNullOrBlank() || shuake.phase == "随课做题") {
            stallSinceAt = System.currentTimeMillis()
            stallLastTime = shuake.currentTime
            stallChapterId = shuake.selectedChapter?.chapterId
            return
        }
        val now = System.currentTimeMillis()
        val chId = shuake.selectedChapter?.chapterId
        val t = shuake.currentTime
        val dur = shuake.duration
        /** 播完了在等切章：不算卡，交给 needNext / 补偿切章处理。 */
        val justFinished = dur > 0 && t >= dur - 2
        if (chId != stallChapterId || t != stallLastTime || justFinished) {
            stallChapterId = chId
            stallLastTime = t
            stallSinceAt = now
            return
        }
        if (stallSinceAt == 0L) {
            stallSinceAt = now
            return
        }
        val stuckMs = now - stallSinceAt
        if (stuckMs >= 180_000L) {
            addLog(
                "shuake",
                "warn",
                "看门狗：本章 ${stuckMs / 1000}s 没有任何进展（t=${t}/${dur}s）—— 主动切下一章",
            )
            stallSinceAt = now
            onShuakeNeedNext("auto", 0L)
        }
    }

    private var stallChapterId: String? = null
    private var stallSinceAt = 0L
    private var stallLastTime = -1

    /** 接收提交结果。
     *
     * 上报结构见 `src/main.ts` 的 `kind: "submitted"`。
     */    private fun onSubmitted(obj: JSONObject) {
        val total = obj.optInt("total", 0)
        val ok = obj.optInt("ok", 0)
        val tempSave = obj.optBoolean("tempSave", true)
        submitting = false
        submitResultArrived = true

        val details = mutableListOf<String>()
        var needCaptcha = false
        var skipped = 0
        var stuStatus = -1
        obj.optJSONArray("results")?.let { arr ->
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                if (r.optBoolean("needCaptcha", false)) needCaptcha = true
                if (r.has("stuStatus") && !r.isNull("stuStatus")) {
                    stuStatus = r.optInt("stuStatus", stuStatus)
                }
                if (r.optBoolean("skipped", false)) {
                    skipped++
                    details.add("第 ${i + 1} 题：${r.optString("msg", "已跳过")}")
                } else if (!r.optBoolean("ok", false)) {
                    details.add("第 ${i + 1} 题：${r.optString("msg", "失败")}")
                }
            }
        }

        submitOk = ok == total && total > 0
        lastStuStatus = stuStatus
        // stuStatus 是交分的判据（实测）：1 = 已保存（答案存进去了但没交），3 = 已正式提交
        submitStatus = when {
            submitOk && stuStatus == 3 -> "已提交 $ok 题（已交分）"
            // ⚠️ 文案按用户要求改：不说"暂存"，直接说"已保存到学习通"，并告诉他去哪看
            submitOk && stuStatus == 1 ->
                "已保存 $ok 题到学习通（没交分）—— 可以回学习通打开这份作业查看"
            submitOk -> "已处理 $ok 题"
            skipped > 0 -> "已处理 $ok 题，$skipped 题留给你自己做"
            else -> "提交中断：$ok/$total 题成功"
        }
        submitDetails = details
        addLog("submit", if (submitOk) "info" else "error", submitStatus ?: "")
        details.forEach { addLog("submit", "error", it) }

        /**
         * **真提交当场记账**（2026-11-04 加）。
         *
         * 只记 `tempSave=false` 的正式提交 —— 暂存不影响成绩，不需要审计。
         *
         * ⚠️ 这是为了避免开发期那种"事后靠时间线猜是哪份作业"的问题：
         *    当时猜错了（以为「上机作业3」是 AI 交的，实际是用户自己交的附件题）。
         */
        if (!tempSave && ok > 0) {
            /**
             * ⚠️ **stuStatus 兜底**（2026-11-04）：正常路径从每题 results[] 读。
             *    若 results 缺失/全空，stuStatus 停在 -1 → 审计会误记成「未交分」，
             *    而实际可能已经交分了。这时回退读顶层 obj 的 stuStatus。
             */
            val auditStuStatus = if (stuStatus == -1) obj.optInt("stuStatus", -1) else stuStatus
            recordSubmitAudit(
                workTitle = currentWorkTitle,
                count = ok,
                stuStatus = auditStuStatus,
                msg = submitStatus ?: "",
            )
        }

        // 需要验证码 → 通知宿主去拉验证码图片
        if (needCaptcha) {
            needSubmitCaptcha = true
            submitCaptchaMsg = details.firstOrNull() ?: "学习通要求输入验证码"
            addLog("submit", "warn", "服务端要求验证码")
            onCaptchaNeeded?.invoke()
        }

        /**
         * **提交成功 → 清掉这份作业的空题记录**（2026-11-05 需求2）。
         *
         * 用户「全部保存成功」就意味着这份作业已经没有空题了，
         * 总览页那张「📌 AI 做过、还有空题的作业」卡片应该让它消失 ——
         * 否则用户会以为自己没交，反复去补。
         *
         * 条件：全部成功且没有跳过（有跳过说明还有题没填）。
         */
        if (submitOk && skipped == 0) {
            val key = currentBlankKey()
            if (key.isNotBlank()) {
                recordBlankWork(
                    BlankWork(
                        workKey = key,
                        title = currentWorkTitle,
                        course = "",
                        blankCount = 0,
                        total = total,
                        at = System.currentTimeMillis(),
                    ),
                )
                addLog("llm", "info", "这份作业已无空题，从「待补作业」列表移除")
            }
        }

        onSubmitDone?.invoke()
    }

    /**
     * 当前作业的 key（用来定位「空题记录」里的那一份）。
     *
     * 跟 `MainActivity.recordBlankState` 的取法保持一致：
     * 优先从作业列表按标题/URL 匹配拿 taskrefId，退化到标题。
     */
    private fun currentBlankKey(): String {
        val cur = homeworks.firstOrNull {
            it.title == currentWorkTitle || it.url == currentUrl
        }
        return cur?.taskrefId ?: cur?.index?.toString() ?: currentWorkTitle
    }

    /** 接收题型分流结果。
     *
     * 上报结构（与 `src/core/triage.ts` 的 `TriageSummary` 一致）：
     * ```
     * triage: { total, auto, manual, byType: {single: 6, ...}, results: [{qid,type,verdict,reason}] }
     * question: { qid, typeCode, typeText, stem, options:[{value,label}], blanks, hasImage, score, answered, answerField }
     * ```
     */
    private fun onTriage(obj: JSONObject) {
        obj.optString("typeSummaryText").takeIf { it.isNotBlank() }?.let {
            if (it != typeSummaryText) {
                typeSummaryText = it
                addLog("triage", "info", "题型构成：$it")
            }
            // 「共包含9道题目，其中…」→ 总题数
            Regex("共包含\\s*(\\d+)\\s*道题目").find(it)?.let { m ->
                m.groupValues[1].toIntOrNull()?.let { n -> if (n > 0) paperTotal = n }
            }
        }

        // 详情页阶段的估算分流（还没进答题页，只知道题型构成）
        obj.optJSONObject("triageEstimate")?.let { est ->
            val auto = est.optInt("auto", 0)
            val manual = est.optInt("manual", 0)
            /**
             * ⚠️⚠️ **已有整卷结果时，估算不许覆盖**（2026-11-15 修）。
             *
             * ## 用户看到的 bug
             * 截图「这份作业：**0 题能自动做 · 1 题要你自己做**」，
             * 而日志明确有 `整卷已采集：16 题（可自动 16 / 需人工 0）`。
             *
             * ## 根因
             * 原来的判断只看 `auto > 0 || manual > 0` → 无条件覆盖。
             *
             * 而这份作业是**纯图片题**：详情页只解析到「简答题 1 道」这类
             * 不完整信息（或解析到 0 题），于是把整卷的 16 题覆盖成「1 题需人工」。
             *
             * ## 现在
             * `triageSource == "paper"`（已经有了整卷级结果）→ **估算一律不覆盖**。
             * 整卷解析永远比详情页估算准。
             */
            val hasPaperResult = triageSource == "paper" && triageStable
            if ((auto > 0 || manual > 0) && !hasPaperResult) {
                triageAuto = auto
                triageManual = manual
                // ⚠️ 详情页只有题型构成，没有 byType 明细 —— 保留已有的 byType，
                //    不要清空（清空会让「题型检测」页闪一下变空）
                triageSource = "estimate"
                triageStable = true
                addLog("triage", "info", "估算分流：可自动 $auto 题 / 需人工 $manual 题")
            }
            return
        }

        val triage = obj.optJSONObject("triage") ?: return
        val pageAuto = triage.optInt("auto", 0)
        val pageManual = triage.optInt("manual", 0)
        val pageTotal = pageAuto + pageManual

        /**
         * **只有「整卷级」结果才允许覆盖已有结论**（2026-11-05 需求4 修复）。
         *
         * 用户原话：「检测题型有时候不准确呀，多点几次之后发现检测出来AI可做的数字会变化」。
         *
         * 真正的原因：
         *  1. 详情页只给到**估算**（按题型构成推：单选/多选/判断→能自动，填空→保守算人工）；
         *  2. 进答题页后，探针只解析**当前这一道题**，`summarize([triageOne(q)])`
         *     给出的 total 永远是 1；
         *  3. 老代码 `triageAuto = triage.optInt("auto")` 无条件赋值 →
         *     「9 题可自动」被「1 题」覆盖 → 用户看到数字从 9 变成 1（多点几次还来回跳）。
         *
         * 修复策略：
         *  - pageTotal > 1 → 整卷真解析结果，**永远覆盖**（这是最准的）
         *  - pageTotal == 1 且还没有结论 → 可以采纳（至少有个起点）
         *  - pageTotal == 1 但已有结论 → **忽略**，单题不改整卷
         */
        /**
         * ⚠️⚠️ **单题探测绝不能被当成整卷结论**（2026-11-15 二次修）。
         *
         * ## 用户反馈
         * 截图：「这份作业：**0 题能自动做 · 1 题要你自己做**」
         * 但这份卷子实际有 **15~16 题**，而且刚采集成功过
         * （`整卷已采集：15 题（可自动 15 / 需人工 0）`）。
         *
         * ## 根因
         *
         * 老逻辑 `!triageKnown -> true` 意味着：**只要还没有结论，
         * 第一道单题探测就被采纳**，于是 `triageAuto=0, triageManual=1`。
         *
         * 之后整卷结果想覆盖它 —— 但 UI 上「让 AI 做」按钮的条件是
         * `triageKnown && triageAuto > 0`，`triageAuto=0` 直接**不显示按钮**，
         * 用户看到的就是「0 题能自动做」，无从下手。
         *
         * ## 现在
         *
         * 1. **`paperTotal > 1`（详情页已知总题数）时，单题结果一律不采纳**
         *    —— 等整卷解析结果。
         * 2. 只有「确实不知道这份卷子有几题」时才用单题兜底。
         */
        val accept = when {
            pageTotal > 1 -> true
            /** 已知这份卷子不止 1 题 → 单题结果没资格当整卷结论。 */
            paperTotal > 1 -> false
            !triageKnown -> true
            else -> false
        }
        if (!accept) {
            // 单题探测：只更新「当前题」，不动整卷结论
            triageSource = triageSource.ifBlank { "estimate" }
        } else {
            triageAuto = pageAuto
            triageManual = pageManual
            triageSource = if (pageTotal > 1) "paper" else "single"
            triageStable = pageTotal > 1
        }
        val byType = mutableMapOf<String, Int>()
        triage.optJSONObject("byType")?.let { m ->
            m.keys().forEach { k -> byType[k] = m.optInt(k, 0) }
        }
        // ⚠️ 只有**整卷**结果（多于 1 题）才覆盖详情页的估算；
        //    答题页的单题探测不能把「9 题可自动」覆盖成「1 题」。
        if (pageTotal > 1 || !triageKnown) {
            triageByType = byType
        }

        // 单题详情（答题页才有）
        obj.optJSONObject("question")?.let { q ->
            val options = mutableListOf<OptionInfo>()
            q.optJSONArray("options")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    options.add(
                        OptionInfo(
                            value = o.optString("value"),
                            label = o.optString("label"),
                        ),
                    )
                }
            }
            val result = triage.optJSONArray("results")?.optJSONObject(0)
            val type = result?.optString("type") ?: "unknown"
            val verdict = result?.optString("verdict") ?: "manual"
            currentQuestion = QuestionInfo(
                qid = q.optString("qid"),
                type = type,
                typeText = q.optString("typeText"),
                stem = q.optString("stem"),
                options = options,
                blanks = if (q.isNull("blanks")) 0 else q.optInt("blanks", 0),
                auto = verdict == "auto",
                reason = result?.optString("reason")?.takeIf { it.isNotBlank() },
                score = if (q.isNull("score")) null else q.optDouble("score", 0.0),
                answered = q.optBoolean("answered", false),
                answerFields = q.optJSONArray("answerFields")?.let { arr ->
                    (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { s -> s.isNotBlank() } }
                } ?: q.optString("answerField").takeIf { it.isNotBlank() }?.let { listOf(it) } ?: emptyList(),
            )
        }

        if (triageAuto > 0 || triageManual > 0) {
            addLog(
                "triage",
                "info",
                "题型分流：可自动 ${triageAuto} 题 / 需人工 ${triageManual} 题" +
                    if (byType.isNotEmpty()) "（${byType.entries.joinToString("，") { "${it.key}×${it.value}" }}）" else "",
            )
        }
    }

    /**
     * **把新列表里的「最新参数」合并进旧列表**（2026-11-29 加，修「AI 作答卡住」）。
     *
     * ## 背景
     *
     * 学习通的 `taskrefId` / `encTask` **每次刷新都会变** ——
     * 它们是「这条消息」的临时标识，不是作业的稳定标识。实测同一份作业：
     * - 缓存旧 id：`58852549`
     * - 新列表 id：`59025879`
     *
     * 用旧 id 打开作业 → 打开的是**另一个已失效的页面** → 采集 0 题 →
     * 「无可自动作答的题，跳过模型调用」→ 用户看到「AI 作答了好久都没显示完成」。
     *
     * ## 为什么以前会拿到旧 id
     *
     * 「防止作业变少」的保护（[onWorklist] 里的 `suspiciousShrink`）
     * 在页面只加载了一半时会**整个丢弃新列表** ——
     * 连同已经刷新的参数一起丢了。
     *
     * ## 现在的策略
     *
     * **按「标题 + 课程」匹配**（这两项是稳定的，id 不是）：
     * - 匹配上 → 用**新**的 taskrefId/encTask/url/ref/status 覆盖旧的
     * - 没匹配上 → 保留旧条目（它可能只是这次没拉到，不代表已删除）
     *
     * ⇒ 列表条数不会因为这次上报不完整而减少，
     * 但**每条的参数始终是最新的**。
     *
     * @param old 旧列表
     * @param fresh 新解析出的列表
     */
    private fun mergeFreshParams(
        old: List<HomeworkItem>,
        fresh: List<HomeworkItem>,
    ): List<HomeworkItem> {
        if (old.isEmpty()) return fresh
        if (fresh.isEmpty()) return old

        /**
         * key = 标题 + 课程（稳定的身份；taskrefId 不是）。
         *
         * ⚠️ **必须带分隔符**（2026-12-07 修）：原写法 `"${title}${course}"` 直接拼接，
         * 「AB」+「C」与「A」+「BC」会撞成同一个 key，把两条不同作业合并成一条。
         * 分隔符必须与 [expiredKeyOf] 保持一致，否则失效名单匹配不上。
         */
        fun keyOf(h: HomeworkItem): String = expiredKeyOf(h.title, h.course)

        val freshByKey = HashMap<String, HomeworkItem>()
        for (f in fresh) {
            // 同 key 有多条时，保留**没交过的**那条（待做的那份才是用户关心的）
            val prev = freshByKey[keyOf(f)]
            if (prev == null || (f.isTodo && !prev.isTodo)) {
                freshByKey[keyOf(f)] = f
            }
        }

        /** 旧列表里没匹配上的 → 原样保留（附在末尾）。 */
        val unmatched = ArrayList<HomeworkItem>()
        val merged = ArrayList<HomeworkItem>(maxOf(old.size, fresh.size))
        var refreshed = 0

        for (o in old) {
            val f = freshByKey.remove(keyOf(o))
            if (f == null) {
                unmatched.add(o)
                continue
            }
            refreshed++
            /**
             * **只覆盖「参数」，不覆盖「探测结果」**。
             *
             * `modifiable` / `redoLeft` / `score` 是**详情页探测**出来的，
             * 列表页刷新不会带来新值 —— 覆盖会把已探测的信息清空
             * （用户会看到「交后可改」标签突然消失）。
             */
            merged.add(
                f.copy(
                    index = merged.size,
                    modifiable = o.modifiable ?: f.modifiable,
                    redoLeft = o.redoLeft ?: f.redoLeft,
                    score = o.score ?: f.score,
                ),
            )
        }
        /** 新列表里多出来的（新作业）→ 接在后面。 */
        for (f in freshByKey.values) {
            merged.add(f.copy(index = merged.size))
        }
        /** 旧列表里没匹配上的 → 追加到末尾。 */
        for (o in unmatched) {
            merged.add(o.copy(index = merged.size))
        }

        if (refreshed > 0 && old.any { it.taskrefId != null }) {
            addLog(
                "worklist",
                "info",
                "刷新了 $refreshed 份作业的打开参数（taskrefId 每次都会变，必须用新的）",
            )
        }
        return merged
    }

    /** 把注入脚本解析好的作业数组收进状态（只读，不改页面）。 */
    private fun onWorklist(arr: org.json.JSONArray) {
        val list = ArrayList<HomeworkItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                HomeworkItem(
                    index = i,
                    title = o.optString("title"),
                    status = o.optString("status"),
                    statusKind = o.optString("statusKind", "unknown"),
                    course = o.optString("course"),
                    left = o.optString("left"),
                    leftMinutes = if (o.isNull("leftMinutes")) -1 else o.optInt("leftMinutes", -1),
                    taskrefId = o.stringOrNull("taskrefId"),
                    encTask = o.stringOrNull("encTask"),
                    url = o.stringOrNull("url"),
                    ref = parseRef(o.optJSONObject("ref")),
                ),
            )
        }

        // 已确认失效（已过时效/不能操作）的作业不进列表（2026-12-07 #23）
        val hiddenExpired = list.count { expiredKeys.contains(expiredKeyOf(it.title, it.course)) }
        list.removeAll { expiredKeys.contains(expiredKeyOf(it.title, it.course)) }
        if (hiddenExpired > 0) {
            addLog("worklist", "info", "已隐藏 $hiddenExpired 份已失效作业")
        }

        /**
         * ⚠️ **防止「作业变少」**（2026-11-05 修）。
         *
         * 用户反馈「为啥我作业变少了？未做的不显示了」。
         *
         * 场景：扫描器逐份打开作业、或用户中途点了别的页面时，
         * 列表页可能只加载了一半（滚动懒加载 / 采集时页面被抢占）就上报，
         * 这时如果**无条件覆盖** `homeworks`，用户会发现"作业少了"。
         *
         * 保护策略：新列表比旧的**明显少**（少于旧的 60%）且不是第一次加载，
         * 就认为这次上报不完整 → **保留旧的**、只打日志提醒。
         * 用户主动点「拉取作业列表」时若真的变少（比如老师删了作业），
         * 连续两次上报都少于 60% 才接受（见下面 lastShrinkAt）。
         */
        val old = homeworks
        val suspiciousShrink = old.size >= 5 && list.size < old.size * 0.6
        if (suspiciousShrink) {
            val now = System.currentTimeMillis()
            // 只有在短时间内连续两次都少才接受（防止页面半加载）
            if (now - lastShrinkAt < 20_000L) {
                addLog(
                    "worklist", "warn",
                    "列表从 ${old.size} 项缩到 ${list.size} 项，但连续两次如此 —— 接受新列表",
                )
            } else {
                lastShrinkAt = now
                addLog(
                    "worklist", "warn",
                    "列表从 ${old.size} 项缩到 ${list.size} 项，疑似页面未加载完 —— " +
                        "保留旧列表。再点一次「拉取作业列表」可强制刷新",
                )
                /**
                 * ⚠️⚠️⚠️ **但仍然要更新「匹配到的那几条」的参数**（2026-11-29 修「AI 作答卡住」）。
                 *
                 * ## 为什么不能直接 return
                 *
                 * 学习通的 `taskrefId` **每次刷新都会变** —— 它是「这条消息」的 id，
                 * 不是作业的稳定标识。实测：
                 * - 缓存里的旧 id：`58852549`
                 * - 同一份《大数据编程技术作业二》的新 id：`59025879`
                 *
                 * 用旧 id 打开作业 → 打开的是**另一个（已失效的）页面** →
                 * 采集 0 题 → 「无可自动作答的题，跳过模型调用」→
                 * **用户看到「AI 作答了好久都没显示完成」**。
                 *
                 * 所以「保留旧列表」不能是「原封不动地保留」——
                 * 必须把**新列表里已经刷新的参数**（taskrefId/encTask/url）灌回旧条目。
                 */
                mergeFreshParams(old, list)
                return
            }
        } else {
            lastShrinkAt = 0L
        }

        /**
         * ⚠️ **新列表也可能不完整**（滚动懒加载 / 页面被抢占），
         * 但**参数必须用新的** —— 见 [mergeFreshParams] 的说明。
         *
         * 先合并参数，再决定用哪份列表。
         */
        val merged = mergeFreshParams(old, list)
        homeworks = merged
        worklistLoadedAt = System.currentTimeMillis()
        onHomeworksPersist?.invoke(merged)
        val todo = merged.count { it.isTodo }
        val urgent = merged.count { it.isUrgent }
        addLog(
            "worklist",
            "info",
            "作业列表已解析：共 ${merged.size} 项，未提交 ${todo} 项（其中 24h 内截止 ${urgent} 项）",
        )

        /**
         * **同步清理"有空题 / AI 做过"的过期记录**（2026-11-05 修「显示不更新」）。
         *
         * 用户反馈：「为什么做过你这个显示不更新？」
         *
         * 根因：`worksWithBlanks`（AI 记的）和 `scanner.results`（扫描记的）都是
         * **历史快照**，不会因为作业状态变化而自动过期。于是：
         *  - 你把作业交了 → 学习通状态变"待批阅" → 但它还挂在「有空题」列表里
         *  - 用户看着就以为"没生效"
         *
         * 处理规则：每次拿到新列表后，**丢掉那些状态已经不再是"未提交/待重做"的记录**。
         * 因为这些作业已经不需要补题了（已交 / 已完成）。
         *
         * ⚠️ 只丢弃**确认已交**的（statusKind 不是 todo/redo）；列表里查不到的保留
         *    （可能是别的学期/已归档的作业，不能因为一次没拉到就当它做完了）。
         */
        run {
            val activeKeys = list
                .filter { it.isTodo || it.isRedo }
                .mapNotNull { it.taskrefId ?: it.index.toString() }
                .toSet()

            // 1. AI 记录：只保留仍在待办中的
            val keptBlank = worksWithBlanks.filter { w ->
                // 列表里能查到、且已不再待办 → 丢弃；查不到 → 保留
                val inList = list.firstOrNull { (it.taskrefId ?: it.index.toString()) == w.workKey }
                if (inList != null) inList.isTodo || inList.isRedo else true
            }
            if (keptBlank.size != worksWithBlanks.size) {
                val dropped = worksWithBlanks.size - keptBlank.size
                worksWithBlanks = keptBlank
                addLog("worklist", "info", "清理 $dropped 条已完成的「有空题」记录")
            }

            // 2. 扫描结果：同理（把已交的从"有空题"里剔掉，但历史结果本身保留在扫描页）
            val keptScan = scanner.results.filter { r ->
                val inList = list.firstOrNull { (it.taskrefId ?: it.index.toString()) == r.workKey }
                if (inList != null) inList.isTodo || inList.isRedo else true
            }
            if (keptScan.size != scanner.results.size) {
                val dropped = scanner.results.size - keptScan.size
                scanner.results = keptScan
                addLog("worklist", "info", "清理 $dropped 条已完成的扫描结果")
            }

            // 3. 已扫过但这次列表里已不见的（无所谓，保留不动）
            if (activeKeys.isEmpty()) {
                addLog("worklist", "info", "当前没有待办作业，空题记录已全部清理")
            }
        }

        // 通知宿主：可以开始探测「交完能否修改」了
        onWorklistLoaded?.invoke()
    }

    /** 上次「列表疑似被截断」的时间（用于连续两次判定）。 */
    private var lastShrinkAt = 0L

    /**
     * 接收「能否修改」的探测结果（2026-11-04）。
     *
     * 注入脚本逐份查详情页、每查完一份就报一条 → 这里**就地更新**那一项，
     * 所以界面上是一件件亮起来的，不用等 38 份全查完。
     */
    private fun onModifiable(obj: JSONObject) {
        val items = obj.optJSONArray("items") ?: return
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            val taskrefId = it.stringOrNull("taskrefId") ?: continue
            var level = it.optString("level", "unknown")
            val redoLeft = if (it.isNull("redoLeft")) null else it.optInt("redoLeft", 0)
            val idx = homeworks.indexOfFirst { h -> h.taskrefId == taskrefId }
            if (idx < 0) continue
            /**
             * ⚠️ **兜底**：未提交的作业，详情页**一个 onclick 按钮都没有**（实测 6 份全是这样）
             *    → 探测判成 unknown。这时按**列表状态**兜底：
             *    未提交 → open（交完能改）；其他 → lock（交完改不了）。
             */
            if (level == "unknown") {
                level = if (homeworks[idx].statusKind == "todo") "open" else "lock"
            }
            // homeworks 是不可变 List → 整体替换（不能 homeworks[idx] = ...）
            val score = if (it.isNull("score")) null else it.optDouble("score", 0.0)
            homeworks = homeworks.toMutableList().also {
                it[idx] = it[idx].copy(
                    modifiable = level,
                    redoLeft = redoLeft,
                    score = score,
                )
            }
        }
        if (obj.optBoolean("done", false)) {
            val edit = homeworks.count { it.modifiable == "edit" }
            val redo = homeworks.count { it.modifiable == "redo" }
            val lock = homeworks.count { it.modifiable == "lock" }
            addLog(
                "worklist", "info",
                "「交完能否修改」探测完成：可改 $edit 份 / 可重做 $redo 份 / 已锁死 $lock 份",
            )
        }
    }

    /**
     * 作业列表解析完成的回调（2026-11-04 新增）。
     *
     * 宿主用它触发「交完能否修改」的探测 —— 那个探测必须在列表页拿到
     * 每份作业的 taskrefId 之后才能跑。
     */
    var onWorklistLoaded: (() -> Unit)? = null

    /** org.json 在值为 null 时会返回字符串 "null"，这里统一收敛成 Kotlin null。 */
    private fun JSONObject.stringOrNull(key: String): String? {
        if (isNull(key)) return null
        val v = optString(key)
        return v.takeIf { it.isNotBlank() && it != "null" }
    }

    /** 解析注入脚本上报的跳转参数（四要素齐全才算有效）。 */
    private fun parseRef(o: JSONObject?): WorkRef? {
        if (o == null) return null
        val taskrefId = o.stringOrNull("taskrefId") ?: return null
        val courseId = o.stringOrNull("courseId") ?: return null
        val clazzId = o.stringOrNull("clazzId") ?: return null
        val userId = o.stringOrNull("userId") ?: return null
        val encTask = o.stringOrNull("encTask") ?: return null
        return WorkRef(
            taskrefId = taskrefId,
            courseId = courseId,
            clazzId = clazzId,
            userId = userId,
            encTask = encTask,
            vx = o.stringOrNull("vx") ?: "0",
            cpi = o.stringOrNull("cpi") ?: "",
        )
    }

    companion object {
        const val MAX_LOGS = 400
        /** logcat tag，用 `adb logcat -s XXT` 过滤。 */
        const val TAG = "XXT"

        /** 失效名单的稳定身份键：标题+课程（taskrefId 每次刷新会变，不能当键）。 */
        fun expiredKeyOf(title: String, course: String): String = "${title.trim()}|${course.trim()}"
    }
}

/**
 * 一道题的信息（从隐藏 WebView 的注入脚本上报）。
 *
 * 字段与 `src/adapters/chaoxing/answer.ts` 一一对应，页面改版时只改 TS 侧。
 */
data class QuestionInfo(
    val qid: String,
    /** 归一化题型：single/multiple/judge/blank/short/calc/unknown */
    val type: String,
    /** 题型标题原文，如「1. 单选题」。 */
    val typeText: String,
    val stem: String,
    /** 选项：value 是提交用的值（A / true），label 是给用户看的文本。 */
    val options: List<OptionInfo>,
    val blanks: Int,
    /** 是否自动可答。 */
    val auto: Boolean,
    /** 需要人工的原因。 */
    val reason: String?,
    val score: Double?,
    /** 页面上该题是否已作答。 */
    val answered: Boolean,
    /**
     * 该题的答案字段名（写回时用）。
     *
     * ⚠️ **可能不止一个**（实测 2026-11-04）：填空题是 `answer{qid}1` … `answer{qid}n`，
     * 每个空一个字段。`answer{qid}`（无后缀）**根本不存在** —— 之前只传单个字段，
     * 导致填空题提交后**全是空**。
     */
    val answerFields: List<String>,
    /**
     * **题干图片 URL**（2026-11-12 加）。
     * 题干没文字只有图（扫描卷）时非空 —— 宿主下载后交给视觉模型作答。
     */
    val stemImages: List<String> = emptyList(),
    /**
     * **题干图 base64（预览页显示用）**（2026-11-13 加）。
     *
     * ## 为什么需要
     *
     * 图片题的题干和选项内容**全在图片里**，页面 DOM 里没有文字。
     * 如果确认答案页只显示 `A. A / B. B` 和一个字母答案，
     * **用户根本无法判断这个答案对不对** —— 只能盲点「保存答案」。
     *
     * 现在把宿主下载并增强过的图带回来，预览页直接显示 → 用户能看着题核对答案。
     *
     * 只存**第一张**（模型也主要看第一张），避免内存暴涨。
     */
    val stemImageBase64: String? = null,
    /** 题干图 MIME。 */
    val stemImageMime: String? = null,
) {
    /** 题型的中文短名，UI 用。 */
    val typeLabel: String
        get() = when (type) {
            "single" -> "单选"
            "multiple" -> "多选"
            "judge" -> "判断"
            "blank" -> "填空"
            "short" -> "简答"
            "calc" -> "计算"
            else -> "未知"
        }
}

data class OptionInfo(
    val value: String,
    val label: String,
)

/**
 * 打开某份作业需要的参数（来自列表页的 `li[data]`）。
 *
 * 跳转链（实测四跳）：列表 → mtaskmsgspecial（**必须带 &vx=**）→ task-work（详情）→ doHomeWork（答题）。
 */
data class WorkRef(
    val taskrefId: String,
    val courseId: String,
    val clazzId: String,
    val userId: String,
    val encTask: String,
    /** 页面上算出的 vx 值（实测为 "0"）。 */
    val vx: String = "0",
    /** cpi（课程进度 id），实测固定值但不该硬编码，从列表页带出来更稳。 */
    val cpi: String = "",
)

/**
 * 队列里的一项（M4）。
 *
 * 每份作业**单独走完整流程**：采集 → AI 作答 → **用户确认** → 暂存。
 * 绝不在用户没看过答案的情况下提交（铁律 3）。
 */
data class QueueItem(
    val homework: HomeworkItem,
    /** 阶段：待处理 / 采集中 / 作答中 / 待确认 / 暂存中 / 完成 / 失败。 */
    val stage: String = "待处理",
    /** 采集到的题数。 */
    val questionCount: Int = 0,
    /** 可自动作答的题数。 */
    val autoCount: Int = 0,
    /** 出错原因。 */
    val error: String? = null,
)

/**
 * 后台任务完成弹窗（2026-11-05 需求1）。
 *
 * 用户原话：「答完发弹窗，点弹窗一键跳转」。
 */
data class TaskDoneDialog(
    val title: String,
    val body: String,
    /** 点「一键跳转」去的页面。 */
    val target: AppTab,
)

/**
 * 「AI 做过的作业」标记（2026-11-05 需求2）。
 *
 * 用户原话：「AI做完一半的作业要在出个存放位置，不然弄多了就不知道哪些有空的题」。
 */
data class SolvedMark(
    /** 作业标题（列表页给人看的那种）。 */
    val title: String,
    /** 完成时间（毫秒）。 */
    val at: Long,
    /** 总题数。 */
    val total: Int,
    /** AI 给出答案的题数。 */
    val answered: Int,
    /** 空着的题数 = total - answered。 */
    val blankCount: Int,
)

/**
 * 一份「还有空题」的作业（2026-11-05 需求2 的列表项）。
 */
data class BlankWork(
    val workKey: String,
    val title: String,
    val course: String,
    /** 空题数。 */
    val blankCount: Int,
    /** 总题数。 */
    val total: Int,
    /** 记录时间（毫秒）。 */
    val at: Long,
)

/**
 * **App 内更新信息**（GitHub Release 检查）。
 *
 * 检查源：`https://api.github.com/repos/szdjf/xxt_auto/releases/latest`（公开仓库，免 token）。
 * 有新版时填这里，AppRoot 弹窗提示，点「立即更新」下载 APK 并调系统安装器覆盖安装。
 */
data class UpdateInfo(
    val versionName: String,
    val versionCode: Int,
    val apkUrl: String,
    val releaseNotes: String,
    val htmlUrl: String,
)

/**
 * 设置存储（SharedPreferences 封装）。
 *
 * ⚠️ 2026-07-07 修：这里原来缺了 `class SettingsStore(context: Context) {` 的类头，
 *    是我删重复 companion 时误删的，编译直接报 `Unresolved reference 'SettingsStore'`。
 */
class SettingsStore(context: Context) {
    private val sp = context.getSharedPreferences("xxt_auto", Context.MODE_PRIVATE)

    /**
     * 用 applicationContext 来访问外部存储备份（避免持有 Activity 引用）。
     */
    private val appContext: Context = context.applicationContext

    /**
     * **启动时从公共目录恢复 key**（2026-11-05 新增）。
     *
     * 用户需求：「就算删掉下载新版本也能读取到」。
     *
     * 场景：用户卸载 App（私有目录被系统删了）→ 重装 →
     * SharedPreferences 里 key 是空的 → 这里从 `Download/xxt_auto/keys.json` 读回来。
     *
     * ⚠️ **只在 SP 里没有该厂商的 key 时才回填**（不覆盖用户新填的值）。
     * 没权限 / 没备份文件时静默跳过，不影响任何功能。
     *
     * 返回恢复成功的厂商数（给 MainActivity 打日志用）。
     */
    fun restoreKeysFromBackup(passphrase: String? = null): Int {
        if (!KeyBackup.hasPermission(appContext)) return 0
        val saved = KeyBackup.load(appContext, passphrase)
        if (saved.isEmpty()) return 0
        var restored = 0
        saved.forEach { (pid, key) ->
            // 视觉专用 Key 走单独槽位，不进主厂商 apiKey_<pid>
            if (pid == CAPTCHA_BACKUP_ID) return@forEach
            // 只在 SP 里没有时才回填，绝不覆盖用户刚填的
            if (apiKeyFor(pid).isBlank()) {
                sp.edit().putString("apiKey_$pid", key).apply()
                restored++
            }
        }
        // 视觉（验证码）Key：SP 为空才回填，不覆盖新值
        saved[CAPTCHA_BACKUP_ID]?.let { v ->
            if (v.isNotBlank() && captchaApiKey.isBlank()) {
                sp.edit().putString("captchaApiKey", v).apply()
                restored++
            }
        }
        // 当前厂商如果还是空，用恢复到的第一份（排除合成视觉槽位）
        val realKeys = saved.filterKeys { it != CAPTCHA_BACKUP_ID }
        if (apiKey.isBlank() && realKeys.isNotEmpty()) {
            val pid = providerId
            val k = realKeys[pid] ?: realKeys.values.first()
            if (k.isNotBlank()) {
                sp.edit().putString("apiKey", k).apply()
            }
        }
        return restored
    }

    /**
     * 选中的厂商 id（见 `llm/LlmProviders.kt`）。
     *
     * ⚠️ **默认值必须跟 `LlmProviders.default` 一致**（2026-11-04 修）。
     *    之前这里硬编码 `"deepseek"`，而 DeepSeek 已从厂商表里删掉（用户不要付费的）→
     *    新用户第一次打开会看到"厂商=商汤"但 Base URL 是 `api.deepseek.com`，对不上。
     *    现在统一从 `LlmProviders.default` 取，避免两处各写一份。
     */
    var providerId: String
        get() = sp.getString("providerId", LlmProviders.default.id) ?: LlmProviders.default.id
        set(v) = sp.edit().putString("providerId", v).apply()

    var baseUrl: String
        get() = sp.getString("baseUrl", LlmProviders.default.baseUrl) ?: ""
        set(v) = sp.edit().putString("baseUrl", v).apply()

    /**
     * 模型 API Key。
     * 只存在 App 私有 SharedPreferences（铁律：请求只在 Kotlin 侧发，Key 永不进网页上下文）。
     *
     * ⚠️ **这张 APK 可以分发给别人**：`MODE_PRIVATE` 的 SharedPreferences 是**按设备隔离**的，
     *    Key 不随 APK 走。别人装上看到的是空 Key，必须自己注册填自己的。
     *
     * ⚠️ **同时双写公共目录备份**（2026-11-05）：SP 在 App 私有目录，卸载会被系统删掉。
     *    所以每次写 key 都往 `Download/xxt_auto/keys.json` 也写一份 →
     *    卸载重装后 `restoreKeysFromBackup()` 能读回来，用户不用重打。
     *    没存储权限时 `KeyBackup.save` 内部静默跳过，不影响功能。
     */
    /**
     * **备份口令**（B 方案：用户可能会换手机）。
     *
     * 填了口令 → `keys.json` 用 PBKDF2(口令) 加密，换手机输同一口令即可恢复；
     * 留空 → 设备模式（ANDROID_ID 派生），同机自动恢复、换机解不开。
     * 口令只存 App 私有 SP（卸载即丢，换机靠用户记忆重新输入）。
     */
    var backupPassphrase: String
        get() = sp.getString("backupPassphrase", "") ?: ""
        set(v) = sp.edit().putString("backupPassphrase", v).apply()

    var apiKey: String
        get() = sp.getString("apiKey", "") ?: ""
        set(v) {
            sp.edit().putString("apiKey", v).apply()
            // 双写外部备份（按当前厂商记）
            if (v.isNotBlank()) {
                KeyBackup.save(appContext, providerId, v, backupPassphrase.ifBlank { null })
            }
        }

    var model: String
        get() = sp.getString("model", LlmProviders.default.defaultModel) ?: ""
        set(v) = sp.edit().putString("model", v).apply()

    // ── 按厂商分别保存配置（2026-11-04 加）───────────────────────
    //
    // 为什么需要：用户会同时用好几家（商汤免费、豆包免费额度、百炼、DeepSeek）。
    // 如果只有一个 `apiKey`，从商汤切到豆包时**Key 还留着商汤的** → 401，
    // 而用户得手动重新填一遍（实测踩到：切厂商后「测试连接」直接 401）。
    //
    // 现在按厂商各存一份，切换时自动载入该厂商上次的值。

    /** 取某个厂商上次用的 API Key。 */
    fun apiKeyFor(providerId: String): String =
        sp.getString("apiKey_$providerId", "") ?: ""

    /** 存某个厂商的 API Key（同时更新当前值 + 外部备份）。 */
    fun setApiKeyFor(providerId: String, key: String) {
        sp.edit().putString("apiKey_$providerId", key).apply()
        apiKey = key
        // 外部备份按厂商记（apiKey 的 setter 已按当前厂商写了一份，
        // 这里再显式写一遍，保证切厂商时也不会记错）
        if (key.isNotBlank()) {
            KeyBackup.save(appContext, providerId, key, backupPassphrase.ifBlank { null })
        }
    }

    /** 取某个厂商上次用的模型名。 */
    fun modelFor(providerId: String): String =
        sp.getString("model_$providerId", "") ?: ""

    /**
     * **验证码专用视觉模型**（2026-11-07 加）。
     *
     * ## 为什么必须单独配
     *
     * 用户实测「验证码识别正确率太低」。查配置发现：
     * 作答模型是 `deepseek-v4.1-flash` —— **它不是视觉模型**，
     * 根本没有图像理解能力，把验证码图丢给它等于白问。
     *
     * 章节验证码只占几十个字符的上下文，用大模型是浪费；
     * 专门配一个小视觉模型，既准又便宜。
     *
     * ## 默认值（2026-11-07 实测选定）
     *
     * `hy-vision-2.0-instruct`（腾讯混元视觉）+ tokenhub 端点。
     * 用 4 张真实验证码样本实测全部正确输出，见《开发文档》§21.39。
     *
     * 用户没配过（读到空）时回落到这个默认值，**开箱即用**；
     * 想换别的（qwen-vl-max / glm-5v-turbo）在设置页改即可。
     *
     * 空字符串仍然表示"用户显式清空"，此时回落到作答模型。
     */
    var captchaModel: String
        get() = sp.getString("captchaModel", CAPTCHA_DEFAULT_MODEL) ?: CAPTCHA_DEFAULT_MODEL
        set(v) = sp.edit().putString("captchaModel", v).apply()

    /**
     * 验证码专用 Key（留空则复用作答模型的 Key）。
     *
     * 跟主模型 Key 一样双写公共目录备份（2026-11-28 补）：
     * 之前只写私有 SP，卸载/清数据就丢；现在写 `__captcha__` 槽位，
     * 重装后 `restoreKeysFromBackup()` 自动回填。
     */
    var captchaApiKey: String
        get() = sp.getString("captchaApiKey", "") ?: ""
        set(v) {
            sp.edit().putString("captchaApiKey", v).apply()
            if (v.isNotBlank()) {
                KeyBackup.save(appContext, CAPTCHA_BACKUP_ID, v, backupPassphrase.ifBlank { null })
            } else {
                // 显式清空 → 备份里也删掉这一项
                KeyBackup.save(appContext, CAPTCHA_BACKUP_ID, "", backupPassphrase.ifBlank { null })
            }
        }

    /** 验证码专用 Base URL（留空则复用作答模型的 Base）。 */
    var captchaBaseUrl: String
        get() = sp.getString("captchaBaseUrl", CAPTCHA_DEFAULT_BASE) ?: CAPTCHA_DEFAULT_BASE
        set(v) = sp.edit().putString("captchaBaseUrl", v).apply()

    /** 存某个厂商的模型名（同时更新当前值）。 */
    fun setModelFor(providerId: String, m: String) {
        sp.edit().putString("model_$providerId", m).apply()
        model = m
    }

    /** 取某个厂商上次用的 Base URL。 */
    fun baseUrlFor(providerId: String): String =
        sp.getString("baseUrl_$providerId", "") ?: ""

    /** 存某个厂商的 Base URL（同时更新当前值）。 */
    fun setBaseUrlFor(providerId: String, u: String) {
        sp.edit().putString("baseUrl_$providerId", u).apply()
        baseUrl = u
    }

    /**
     * **类型安全的取值**（2026-11-05 加固）。
     *
     * ⚠️ 血泪教训：`SharedPreferences.getInt()` 遇到同名 key 存的却是 String，
     *    会直接抛 `ClassCastException: java.lang.String cannot be cast to java.lang.Integer`
     *    → **整个 App 启动就崩**（实测：手写 prefs 文件测试时踩到，堆栈指向 getTimeoutSeconds）。
     *
     * 正常使用路径不该出现这种类型错乱，但**升级 / 手改 / 老版本遗留**都可能造成。
     * 所以这里统一改成"读出来是什么类型就转成想要的类型，转不了就用默认值"。
     */
    private fun safeInt(key: String, def: Int): Int {
        return try {
            when (val v = sp.all[key]) {
                null -> def
                is Int -> v
                is Long -> v.toInt()
                is String -> v.trim().toIntOrNull() ?: def
                is Float -> v.toInt()
                is Boolean -> if (v) 1 else 0
                else -> def
            }
        } catch (_: Exception) {
            def
        }
    }

    private fun safeBool(key: String, def: Boolean): Boolean {
        return try {
            when (val v = sp.all[key]) {
                null -> def
                is Boolean -> v
                is String -> v.trim().lowercase().let { it == "true" || it == "1" }
                is Int -> v != 0
                else -> def
            }
        } catch (_: Exception) {
            def
        }
    }


    /**
     * **空课名单**（2026-11-06 新增）。
     *
     * ## 解决什么问题
     *
     * 用户要求：「linux本来就没有章节任务，这种的可以拉取的时候直接排除掉了」。
     *
     * 但**批量预探测走不通**（实测）：
     *  - 探测要访问每门课的中间页 → 直接触发反爬
     *    `antispiderShowVerify.ac` 验证页 → 用户点课程进不去
     *  - 跨域 `Failed to fetch`
     *  - `enc` 拿不对 → 783 字节「参数验证不通过」
     *
     * ## 现在的做法：学习式记忆
     *
     * ```
     * 拉取时：全部课程直接返回（零额外请求，秒回）
     * 用户点某门课：只探测这 1 门
     *   ├─ 有章节 → 正常进
     *   └─ 确认空课（0/0 任务点 / nodata）→ 记进本名单
     * 下次拉取：名单里的课自动隐藏
     * ```
     *
     * 用户点过一次「Linux操作系统」发现没内容，下次它就不在列表里了 ——
     * **等效于"拉取时排除"，但零风控、零误杀**。
     */
    var emptyCourseIds: Set<String>
        get() {
            val raw = sp.getString("emptyCourseIds", "") ?: ""
            return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }
        set(value) {
            sp.edit().putString("emptyCourseIds", value.take(300).joinToString(",")).apply()
        }

    /** 把一门确认空课加进名单。 */
    fun markCourseEmpty(courseId: String) {
        if (courseId.isBlank()) return
        emptyCourseIds = emptyCourseIds + courseId
    }

    /**
     * **课程 enc 缓存**（2026-11-06 新增）。
     *
     * ## 为什么需要缓存
     *
     * 实测结论：`enc` **只在真人点击课程时由学习通动态生成**，任何自己拼的、
     * 从框架页取的、从列表页取的都不对（服务端一律返回「参数验证不通过」783 字节）。
     *
     * ## 怎么拿
     *
     * 用户在 App 内「显示网页」里自己点一次课程 → 页面跳到
     * `/mycourse/stu?courseid=…&enc=xxx` → WebView 捕获这个 enc → 存这里。
     *
     * ## 之后
     *
     * 下次点同一门课，直接用缓存里的 enc 请求，不用再让用户手动点。
     * 格式：`courseId → enc`，存成 `cid:enc|cid:enc`。
     */
    fun setCourseEnc(courseId: String, enc: String) {
        if (courseId.isBlank() || enc.isBlank()) return
        val cur = getCourseEncMap().toMutableMap()
        cur[courseId] = enc
        // 上限 100 门，防止无限增长
        val trimmed = cur.entries.toList().takeLast(100).associate { it.key to it.value }
        sp.edit()
            .putString("courseEncMap", trimmed.entries.joinToString("|") { "${it.key}:${it.value}" })
            .apply()
    }

    /** 取某门课缓存的 enc（没有返回空串）。 */
    fun getCourseEnc(courseId: String): String = getCourseEncMap()[courseId] ?: ""

    private fun getCourseEncMap(): Map<String, String> {
        val raw = sp.getString("courseEncMap", "") ?: ""
        if (raw.isBlank()) return emptyMap()
        return raw.split("|").mapNotNull { item ->
            val idx = item.indexOf(':')
            if (idx <= 0) null else item.substring(0, idx) to item.substring(idx + 1)
        }.toMap()
    }

    /** 清空空课名单（让隐藏的课重新出现）。 */
    fun clearEmptyCourses() {
        sp.edit().remove("emptyCourseIds").apply()
    }
    /**
     * 两份作业之间的最小间隔（毫秒）。
     * 默认 2026-11-28 从 1200 降到 800（用户反馈扫描慢）：
     * 扫描/队列本来就是串行开页，页面加载自身就有秒级间隔，
     * 800ms 额外缓冲足够；用户手动设过的值不受影响。
     */
    var minIntervalMs: Int
        get() = safeInt("minIntervalMs", 800)
        set(v) = sp.edit().putInt("minIntervalMs", v).apply()

    var timeoutSeconds: Int
        get() = safeInt("timeoutSeconds", 60)
        set(v) = sp.edit().putInt("timeoutSeconds", v).apply()

    var retries: Int
        get() = safeInt("retries", 2)
        set(v) = sp.edit().putInt("retries", v).apply()

    var tokenBudgetPerWork: Int
        get() = safeInt("tokenBudgetPerWork", 20000)
        set(v) = sp.edit().putInt("tokenBudgetPerWork", v).apply()

    var useBankFirst: Boolean
        get() = safeBool("useBankFirst", true)
        set(v) = sp.edit().putBoolean("useBankFirst", v).apply()

    /**
     * 提交模式：false = 暂存（默认，不交分、不占提交次数）；true = 正式提交（会交分）。
     *
     * 默认必须是**暂存** —— 正式提交一旦发出去就收不回来了。
     */
    var submitForReal: Boolean
        get() = safeBool("submitForReal", false)
        set(v) = sp.edit().putBoolean("submitForReal", v).apply()

    var showDebugLogs: Boolean
        get() = safeBool("showDebugLogs", false)
        set(v) = sp.edit().putBoolean("showDebugLogs", v).apply()

    /**
     * **隐藏各页说明性小字**（2026-11-28 加）。
     *
     * 用户上手后觉得顶部引导、勾选规则、图片题提醒等小字碍眼，
     * 给一个总开关一键收起；默认显示（false），关掉才隐藏。
     * 只影响帮助文案，不隐藏按钮/题目/答案/正式提交等关键风险确认。
     */
    var hideHints: Boolean
        get() = safeBool("hideHints", false)
        set(v) = sp.edit().putBoolean("hideHints", v).apply()

    /**
     * **是否已同意首次启动的使用说明/风险告知**（2026-11-04 加）。
     *
     * 用户要求：「所有东西在启动进入之后弄个弹窗吧，同意讲解一下」。
     *
     * ⚠️ 默认 `false` —— 每台设备、每次全新安装都要弹一次，且**必须同意才能进 App**。
     *    这是分发给同学用的，得把工具边界和风险在第一次打开时讲清楚。
     *    老用户升级不受影响（已存过 true 就不再弹）。
     */
    var agreedDisclaimer: Boolean
        get() = safeBool("agreedDisclaimer", false)
        set(v) = sp.edit().putBoolean("agreedDisclaimer", v).apply()

    // ── 真提交审计持久化（2026-11-04）────────────────────────
    //
    // 用户需求：「加吧，到时候我不想翻的话可以让你读日志找到我要的目标」。
    // ⇒ 三处可检索：
    //   ① App 内日志页（界面）
    //   ② 复制全部日志 → 粘给 agent（带固定标签 AUDIT|）
    //   ③ adb logcat -s XXT | grep AUDIT → agent 直接读（无需用户操作）
    //
    // 存储：一条 JSON 一行，用换行拼接。最多 50 条（新的在前）。
    // 为什么不用 JSONArray 字符串：单条 JSON 便于 grep / 便于人工看 / 坏一条不毁全表。

    companion object {
        const val AUDIT_KEY = "submit_audits"
        const val AUDIT_MAX = 50
        /** 固定检索标签，agent 用它 grep。 */
        const val AUDIT_TAG = "AUDIT|"

        /**
         * **验证码视觉模型默认值**（2026-11-07 实测选定）。
         *
         * 用 4 张真实验证码样本验证过 `hy-vision-2.0-instruct`（腾讯混元视觉）：
         * 全部正确输出（R9W8X / CWJ4P / PLAXFIV / RQ2XK）。
         *
         * 端点走腾讯 tokenhub（OpenAI 兼容），App 的 `LlmClient` 直接可用。
         *
         * ⚠️ 只给**模型名和端点**做默认，**Key 必须用户自己填** ——
         * 绝不能把任何人的 Key 编进分发包。
         */
        const val CAPTCHA_DEFAULT_MODEL = "hy-vision-2.0-instruct"
        const val CAPTCHA_DEFAULT_BASE = "https://tokenhub.tencentmaas.com/v1"

        /**
         * 视觉（验证码）专用 Key 在 KeyBackup `keys` 映射里用的合成厂商 id。
         * 不能跟真实厂商 id 重名；备份/回填都用它这一个槽位。
         */
        const val CAPTCHA_BACKUP_ID = "__captcha__"

        /** 「有空题的作业」记录（2026-11-05 需求2）。 */
        const val BLANK_KEY = "blank_works"
        const val BLANK_MAX = 100
    }

    /** 读出全部审计记录（最新的在前）。解析不了的单行跳过，不让坏数据毁掉整表。 */
    fun loadSubmitAudits(): List<String> =
        (sp.getString(AUDIT_KEY, "") ?: "")
            .split("\n")
            .filter { it.isNotBlank() && it.startsWith("{") }

    /** 追加一条审计记录（JSON 单行），并裁到 AUDIT_MAX 条。 */
    fun appendSubmitAudit(jsonLine: String) {
        val merged = (listOf(jsonLine) + loadSubmitAudits())
            .take(AUDIT_MAX)
            .joinToString("\n")
        sp.edit().putString(AUDIT_KEY, merged).apply()
    }

    /** 清空审计（用户主动要求时才调，普通「清空日志」不动它）。 */
    fun clearSubmitAudits() {
        sp.edit().remove(AUDIT_KEY).apply()
    }

    // ── 空题记录持久化（2026-11-05 需求2 补）────────────────────
    //
    // ⚠️ **为什么必须持久化**：用户原话「AI做完一半的作业要在出个存放位置，
    //    不然弄多了就不知道哪些有空的题」。
    //    如果只放内存，App 一重启（或被杀进程）记录全丢 —— 那这个功能等于没做。
    //
    // 存储格式：一条 JSON 一行，换行拼接，最多 BLANK_MAX 条（新的在前）。
    // 跟审计一样的理由：单行 JSON 便于 grep、坏一条不毁全表。

    /** 读出全部「有空题的作业」记录（最新的在前）。 */
    fun loadBlankWorks(): List<String> =
        (sp.getString(BLANK_KEY, "") ?: "")
            .split("\n")
            .filter { it.isNotBlank() && it.startsWith("{") }

    /**
     * 写入一份「有空题的作业」记录。
     *
     * 同一个 workKey 只保留最新一条（用户重做同一份作业时覆盖旧记录，不堆垃圾）。
     * blankCount <= 0 时**删除**这条记录（表示这份作业已经补完了）。
     */
    fun upsertBlankWork(jsonLine: String, workKey: String, blankCount: Int) {
        val old = loadBlankWorks()
        // 先去掉同 key 的旧行（新行里带 workKey，用简单字符串匹配即可）
        val rest = old.filterNot { it.contains("\"k\":\"$workKey\"") }
        val merged = if (blankCount > 0) {
            (listOf(jsonLine) + rest)
        } else {
            rest
        }.take(BLANK_MAX).joinToString("\n")
        sp.edit().putString(BLANK_KEY, merged).apply()
    }

    /** 清空空题记录。 */
    fun clearBlankWorks() {
        sp.edit().remove(BLANK_KEY).apply()
    }

    // ── 答案草稿持久化（2026-11-28，修「重启后确认页 0/0」）──────────
    //
    // 草稿原来只存内存，App 重启/切后台被杀就丢，确认页回到 0/0、
    // 用户没法保存提交。这里按 workKey 各存一行 JSON，打开作业时回填。

    private val DRAFT_KEY = "draft_cache"
    private val DRAFT_MAX = 40

    /** 读某份作业的草稿（没有则 null）。 */
    fun loadDrafts(workKey: String): List<top.xxtauto.app.llm.AnswerDraft>? {
        if (workKey.isBlank()) return null
        val raw = sp.getString(DRAFT_KEY, "") ?: ""
        val line = raw.split("\n").firstOrNull {
            it.isNotBlank() && it.startsWith("{") && it.contains("\"k\":\"$workKey\"")
        } ?: return null
        return try {
            val o = org.json.JSONObject(line)
            val arr = o.optJSONArray("ds") ?: return null
            val out = ArrayList<top.xxtauto.app.llm.AnswerDraft>(arr.length())
            for (i in 0 until arr.length()) {
                val d = arr.optJSONObject(i) ?: continue
                out.add(
                    top.xxtauto.app.llm.AnswerDraft(
                        qid = d.optString("q"),
                        answer = d.optString("a"),
                        source = d.optString("s", "manual"),
                        confidence = d.optString("c", "unknown"),
                        reason = d.optString("r").takeIf { it.isNotBlank() },
                        model = d.optString("m").takeIf { it.isNotBlank() },
                        tokens = d.optInt("t", 0),
                        error = d.optString("e").takeIf { it.isNotBlank() },
                        /** 分歧标记必须一起存：丢了它重进页面就会「默认勾上」。 */
                        disputed = d.optString("dp").takeIf { it.isNotBlank() },
                    ),
                )
            }
            out.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    /** 存某份作业的草稿（覆盖旧的）。 */
    fun saveDrafts(workKey: String, drafts: List<top.xxtauto.app.llm.AnswerDraft>) {
        if (workKey.isBlank()) return
        val old = (sp.getString(DRAFT_KEY, "") ?: "")
            .split("\n")
            .filter { it.isNotBlank() && it.startsWith("{") }
            .filterNot { it.contains("\"k\":\"$workKey\"") }
        val o = org.json.JSONObject()
        o.put("k", workKey)
        o.put("at", System.currentTimeMillis())
        val arr = org.json.JSONArray()
        drafts.forEach { d ->
            arr.put(
                org.json.JSONObject()
                    .put("q", d.qid)
                    .put("a", d.answer)
                    .put("s", d.source)
                    .put("c", d.confidence)
                    .put("r", d.reason ?: "")
                    .put("m", d.model ?: "")
                    .put("t", d.tokens)
                    .put("e", d.error ?: "")
                    .put("dp", d.disputed ?: ""),
            )
        }
        o.put("ds", arr)
        val merged = (listOf(o.toString()) + old).take(DRAFT_MAX).joinToString("\n")
        sp.edit().putString(DRAFT_KEY, merged).apply()
    }

    /** 清空本地数据（不含设置）。 */
    fun clearLogsAndBank() {
        sp.edit().remove("bankDummy").apply()
    }

    /**
     * **纯 UI 预览模式**（2026-11-05 加）。
     *
     * 置 true 时 AppRoot 跳过登录判定直接进主界面 —— 只用于**视觉验收**
     * （agent 上机截图检查排版），不触发任何网络请求。
     *
     * 默认 false。要开就 adb 写 prefs：`uiPreview=true`。
     * 分发版用户完全不会碰到这个路径（他们没理由去改 prefs）。
     */
    var uiPreview: Boolean
        get() = safeBool("uiPreview", false)
        set(v) = sp.edit().putBoolean("uiPreview", v).apply()

    /**
     * **启动即扫**（2026-11-05 新增）。
     *
     * 用户原话：「那这个能不能提前跑呢？」
     * 开 = 冷启动检测到已登录后，自动开始扫描全部作业。
     * 默认 **true**（这是用户明确要的行为），可在设置页关掉。
     */
    var scanOnStart: Boolean
        get() = safeBool("scanOnStart", true)
        set(v) = sp.edit().putBoolean("scanOnStart", v).apply()
}

/**
 * **是否要弹「任务完成」弹窗**（2026-11-29 需求 R4-1，纯函数便于单测）。
 *
 * @param currentTab 用户当前所在 tab
 * @param originTab 任务**开始那一刻**用户所在的 tab（发起页）
 * @param targetTab 完成后「一键跳转」的目标 tab；null = 不跳
 *
 * ## 规则
 *
 * - `targetTab == null` → **不弹**（没有跳转目标，弹了也没意义）
 * - `currentTab == originTab` → **不弹**（用户就在任务发起的这个页面上看着）
 * - `currentTab == targetTab` → **不弹**（用户已经在目标页亲眼看到完成）
 * - 其余 → **弹**
 *
 * ## 用户原话
 *
 * 「我的意思是任务完成后我在哪儿，在总览刷新之后拉取作业，我去别的页面了，
 * 然后过一会儿回来刚好干完刷新拉取作业，这时候就不要弹了」
 *
 * ## 为什么是顶层函数
 *
 * 放顶层才能在 JVM 单测里直接调（AppState 依赖 Compose，无法在纯 JVM 测）。
 */
/**
 * **选项内容是不是在图片里**（2026-11-29 加，纯函数，有单测）。
 *
 * ## 为什么需要
 *
 * 用户反馈「确认答案页的选择题只显示 A. B.，没有选项内容」。
 *
 * ## 根因（真机 logcat + CDP 取的活 DOM）
 *
 * ```
 * [paper] [collectOpts] index=0 qid=215435174 选项数=2 {值=A 文本=""} {值=B 文本="B"}
 * [paper] [collect] index=0 qid=215435174 type=0 stemLen=0 imgs=3 hasImage=true
 *
 * 活 DOM：
 * { "v": "A", "cls": "choose check", "aria": "选项A.",
 *   "own": "A", "centerSpan": "", "p": "" }
 * ```
 *
 * `aria` 就到「选项A.」为止，后面**没有内容**；
 * 选项文本容器 `div.centerSpan` 是**空的**；
 * 同时该题 `stemLen=0`（题干没文字）、`imgs=3`（有 3 张图）。
 *
 * ⇒ **题干和选项内容全在图片里**，DOM 只有 `<label>A.</label>` 占位。
 * 这**不是解析失败**，是页面本来就没有文字。
 *
 * ## 判据
 *
 * 页面没有选项文字时，`parseChoiceOptions` 会回退：
 * - 找不到 `div.centerSpan`、aria 里也没内容 → `label = ""`
 * - 或者直接回退到选项字母 → `label = "A"`（和 `value` 一样）
 *
 * 两种都算「选项内容在图里」：
 * - `label` 去空白后**为空**
 * - `label` 去空白后**长度 ≤ 2 且等于 value**（忽略大小写）
 *
 * 正常选项文本不可能这么短，所以这个判据是安全的。
 *
 * @param label 选项文本（采集到的）
 * @param value 选项字母（A / B / true）
 */
fun optionTextLivesInImage(label: String, value: String): Boolean {
    val l = label.trim()
    if (l.isEmpty()) return true
    return l.length <= 2 && l.equals(value.trim(), ignoreCase = true)
}

/**
 * 这道题的**全部选项**是不是都在图里。
 *
 * 只要有**一个**选项有真实文本，就说明页面有文字（混合情况），
 * 这时提示就不该出现 —— 所以这里用 `every`。
 */
fun allOptionsLiveInImage(options: List<Pair<String, String>>): Boolean {
    if (options.isEmpty()) return false
    return options.all { (label, value) -> optionTextLivesInImage(label, value) }
}

fun shouldShowTaskDoneDialogFor(
    currentTab: AppTab?,
    originTab: AppTab?,
    targetTab: AppTab?,
): Boolean {
    if (targetTab == null) return false
    if (currentTab == originTab) return false
    if (currentTab == targetTab) return false
    return true
}
