package top.xxtauto.app.shuake

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 一门课程。 */
data class ShuakeCourse(
    val courseId: String,
    val clazzId: String,
    val cpi: String,
    val title: String,
    /**
     * 课程的真实入口 URL（2026-11-06 加）。
     *
     * 实测：只有这个 URL 里带齐了正确的 cpi + enc，
     * 用它请求才能拿到章节；自己拼参数会被服务端拒绝（「参数验证不通过」）。
     */
    val href: String = "",
    /**
     * **学期标签**（2026-11-12 加，课程按学期分组用）。
     * 来自课程卡片里的 `20XX-20XX-?` 文本；空串 = 未分学期（归到最后一组）。
     */
    val term: String = "",
)

/**
 * 本节一个未完成的章节测验任务点（FR-09c）。
 * 由注入脚本 `workTasksPending()` 从章节页 iframe 的 src 原文读出 —— **不自己拼 URL**，
 * 因为 enc 是一次性令牌，自拼必被服务端拒（R27 §5）。
 */
data class PendingWorkTask(
    val url: String,
    val title: String,
    val jobId: String,
)

/** 一个章节。 */
data class ShuakeChapter(
    val chapterId: String,
    val title: String,
    val index: String,
    val unit: String,
    /** 该章节是否已完成（2026-11-28 加；完成项默认隐藏，「查看全部」才展开）。 */
    val finished: Boolean = false,
)

/** 一个任务（视频 / 文档 / 作业）。 */
data class ShuakeTask(
    val jobId: String,
    val type: String,
    val title: String,
    val duration: Int?,
    val finished: Boolean,
    /** 能不能自动刷（Work 作业题不行）。 */
    val autoable: Boolean,
    val reason: String?,
) {
    /** 类型的中文短名。 */
    val typeLabel: String
        get() = when (type) {
            "VIDEO" -> "视频"
            "Audio" -> "音频"
            "Document" -> "文档"
            "Read" -> "图书阅读"
            "Work" -> "作业"
            else -> "其它"
        }
}

/**
 * 刷课状态（M4.5）。
 *
 * ⚠️ 铁律 5：只做页面级操作（设倍速、保持播放、点下一节），
 * **不伪造任何进度上报**。
 */
class ShuakeState {

    // ── 阶段 ────────────────────────────────────────────────
    /** 当前阶段：空闲 / 拉课程 / 拉章节 / 等验证码 / 刷课中 / 完成 / 出错。 */
    var phase by mutableStateOf("空闲")
    var statusText by mutableStateOf("")

    // ── 拉取进度（2026-11-05 需求3）────────────────────────────
    /**
     * 用户原话：「刷课拉取课程好慢好慢，能搞成多线程？或者给个进度条啥的，
     * 不然干等很难受，跳转页面也要能做到后台一直拉取」。
     *
     * 这里做成**可观察的进度状态**：
     *  - [loadBusy] 是否在拉取（UI 据此显示进度条，跟哪个 tab 无关）
     *  - [loadStep] 当前步骤文案（"正在切到课程域…" → "解析课程列表…"）
     *  - [loadedCount] 已解析到的课程数（边拉边涨，让用户看到动静）
     *  - [loadStartedAt] 开始时间（用来算耗时）
     */
    var loadBusy by mutableStateOf(false)
    var loadStep by mutableStateOf("")
    var loadedCount by mutableStateOf(0)
    var loadStartedAt by mutableStateOf(0L)

    /** 拉取耗时（秒）；没在拉时为 0。 */
    val loadSeconds: Int
        get() = if (loadStartedAt <= 0L) 0
        else ((System.currentTimeMillis() - loadStartedAt) / 1000L).toInt()

    fun loadBegin(step: String) {
        loadBusy = true
        loadStep = step
        loadedCount = 0
        loadStartedAt = System.currentTimeMillis()
    }

    fun loadProgress(step: String, count: Int = loadedCount) {
        loadStep = step
        loadedCount = count
    }

    fun loadEnd() {
        loadBusy = false
        loadStep = ""
        loadStartedAt = 0L
    }
    // ── 数据 ────────────────────────────────────────────────
    var courses by mutableStateOf<List<ShuakeCourse>>(emptyList())
    var chapters by mutableStateOf<List<ShuakeChapter>>(emptyList())
    var tasks by mutableStateOf<List<ShuakeTask>>(emptyList())

    /**
     * 章节页页头「已完成任务点: X/Y」—— 服务端记账的真实进度（2026-12-16 加）。
     *
     * 只按「整章全过才算完成」的章节数算，刷了一半的章节不算，
     * 进度条会长时间停在 0%，用户以为没刷上。这里单独记任务点进度给 UI 用。
     */
    var pointsDone by mutableStateOf(0)
    var pointsTotal by mutableStateOf(0)

    /**
     * **平台确认的任务点进度**（服务端页头原值，2026-12-25 加）。
     *
     * `pointsDone/pointsTotal` 是 max(本地落盘, 服务端) 的合并值（防「进度清零」），
     * 实测出现「本地 87 / 平台 69」的假完成 —— 这里单独存一份服务端原值，
     * 界面把「平台确认」和「本地累计」分开显示，不再拿本地值冒充平台记账。
     */
    var pointsSrvDone by mutableStateOf(0)
    var pointsSrvTotal by mutableStateOf(0)

    var selectedCourse by mutableStateOf<ShuakeCourse?>(null)
    var selectedChapter by mutableStateOf<ShuakeChapter?>(null)

    /** 课程级 enc（章节树页面的 #enc，进章节学习页要用）。 */
    var courseEnc by mutableStateOf<String?>(null)

    // ── 章节验证码（人工输入）────────────────────────────────
    /** 章节验证码图片字节。 */
    var captchaBytes by mutableStateOf<ByteArray?>(null)
    /** 用户输入的章节验证码。 */
    var captchaInput by mutableStateOf("")

    /** 章节验证码图片（base64 解码后的字节，与提交验证码分开）。 */
    var chapterCaptchaBytes by mutableStateOf<ByteArray?>(null)

    /**
     * **是否真的弹出了验证码**（2026-11-09 加，用户要求）。
     *
     * ## 用户反馈
     *
     * 「这个验证码它网页没弹就被让我输入了」
     *
     * ## 原来的问题
     *
     * UI 里验证码输入区**无条件常驻**（只要 `tasks` 为空就显示），
     * 于是用户刚点进章节列表、网页根本没弹验证码，就被要求输码 —— 很困惑。
     *
     * ## 现在
     *
     * 只有**真收到验证码图/真进到验证码页**时才置 `true`，
     * UI 才显示输入区，并弹窗提醒。
     */
    var captchaPromptVisible by mutableStateOf(false)

    /**
     * **验证码弹窗触发器**（2026-11-09 加）。
     *
     * 每次收到新验证码图都自增，UI 用 `LaunchedEffect(seq)` 感知"来新验证码了"，
     * 从而弹出对话框 —— 比布尔值可靠（连续两次弹窗不会被去重）。
     */
    var captchaAlertSeq by mutableStateOf(0)
    /**
     * **验证码弹窗是否正在显示**（2026-11-10 加，修「看着很重复、很冗余」）。
     *
     * 用户反馈：弹窗里有验证码图和输入框，下面的章节页**又**有一份
     * 「章节验证码」输入区 —— 同一个码要两处显示，非常冗余。
     *
     * 现在弹窗打开时置 true，关闭时置 false；
     * `ShuakeScreen` 看到它为 true 就**不再渲染页面那份输入区**。
     */
    var captchaDialogShowing by mutableStateOf(false)

    // ── 倍速 ────────────────────────────────────────────────
    /**
     * **风控自适应：当前走哪条路**（2026-11-10 加）。
     *
     * ## 用户要求
     *
     * 「可以设置两条路，检测到风控不严的时候走没验证码的，严的话再换路呗」
     *
     * ## 两条路
     *
     * | 模式 | 做法 | 需要验证码 |
     * |---|---|---|
     * | `NATIVE`（原生注入） | 原生抓 `knowledge/cards` 的 HTML → `loadDataWithBaseURL` 注入渲染 | ❌ 不需要 |
     * | `NAVIGATE`（普通导航） | WebView 直接 `loadUrl` navigate | ✅ 会弹反爬验证码 |
     *
     * ## 自适应规则
     *
     * - 默认先走 `NATIVE`（最快的路）
     * - `NATIVE` 拿到反爬页 → **记一次失败**，立刻转 `NAVIGATE`
     * - `NAVIGATE` 也失败 → 继续留在 `NAVIGATE`
     * - **冷却期**：NATIVE 失败后 30 分钟内不再尝试 NATIVE，每次再被拦翻倍
     *   （封顶 2 小时；2026-11-10 改，原来固定 10 分钟——实测重试在续烧风控计数器）
     * - 冷却期一过，**自动重试 NATIVE**（风控可能已回落）
     */
    var shuakeMode by mutableStateOf(ShuakeMode.NATIVE)

    /** NATIVE 模式连续失败次数（成功一次就清零）。 */
    var nativeFailCount by mutableStateOf(0)

    /** 下次允许尝试 NATIVE 的时间戳（毫秒）。 */
    var nativeRetryAfter by mutableStateOf(0L)

    /** 目标倍速（2026-11-12 改默认 2x：媒体层实测上限，见 SpeedPanel 注释）。 */
    var speed by mutableStateOf(2)
    /** 当前页面的实际倍速。 */
    var currentRate by mutableStateOf(1.0)
    /** **实测有效倍速**（进度增量÷墙钟，EMA 平滑）—— 极速档跳秒也算进去。0 = 还没测到。 */
    var effRate by mutableStateOf(0.0)
    /** 是否有 video。 */
    var videoCount by mutableStateOf(0)
    /**
     * **文档是否卡在跨域隔离帧**（2026-11-28 加）。
     *
     * 图片 PDF 阅读器把页面图放在跨域/ origin-keyed 隔离的嵌套帧里，
     * 注入 JS 读不到、也滚不动；此时由主机层在阅读器区域派发上滑手势兜底。
     */
    var docBlocked by mutableStateOf(false)
    /** 是否在播放。 */
    var playing by mutableStateOf(false)
    /** 进度（秒）。 */
    var currentTime by mutableStateOf(0)
    var duration by mutableStateOf(0)
    /**
     * **文档类阅读进度 0–100**（2026-12-01）；-1 = 跨域/读不到，视频类恒 0。
     * UI 靠它给"文档类也没有进度提醒"的情况显示进度。
     */
    var docProgress by mutableStateOf(0)
    /** 本节是否已完成（视频播完 / 文档读完）—— UI 据此显示"本节已刷完"。 */
    var sectionDone by mutableStateOf(false)
    /** 最近一次自动动作文案（autoTick 的 action），UI 显示"在干嘛"。 */
    var autoActionText by mutableStateOf<String?>(null)
    /**
     * **本节是否已经被用户点过「开始刷课」**（2026-12-02 加，三态按钮用）。
     *
     * 用来区分按钮的两种"没在播"：
     *  - `false` → 还没开始过，显示「开始刷课」
     *  - `true` 且没在播 → 中途停下来了，显示「暂停刷课」（点它 = 继续）
     *
     * 不能只靠 `playing` 判断：`playing=false` 既可能是"从没点过"，
     * 也可能是"点过又停了"，两种状态的按钮文案必须不一样。
     * 进入新章节 / 点「跳下一节」时复位（新的一节重新从头算）。
     */
    var chapterStarted by mutableStateOf(false)

    // ── 自动推进（2026-11-04 加）─────────────────────────────
    /**
     * 自动刷课是否开着。
     *
     * 开了之后注入脚本每 3 秒跑一轮：保持播放 → 播完自动点下一节 → 文档自动下滚。
     * ⚠️ 只做页面级操作，不伪造进度上报（铁律 5）。
     */
    var autoRunning by mutableStateOf(false)

    /** 上一轮自动推进做了什么（显示给用户看）。 */
    var autoAction by mutableStateOf<String?>(null)

    /** 自动推进累计点了多少次下一节。 */
    var autoNextCount by mutableStateOf(0)

    /**
     * **自动刷课是否被打开过**（2026-12-03 加）。
     *
     * 用来区分开关标题的两种"没开"：
     *  - `false` → 从没开过，写「开始自动刷课」
     *  - `true` 且没开 → 开了又关，写「自动刷课已暂停」
     *
     * ⚠️ 不能复用 `chapterStarted`（那个是**主按钮**「开始刷课」的标记）：
     * 文档类章节点「开始刷课」后不会 `playing`，如果共用标记，
     * 用户还没碰过自动刷课开关就会看到「自动刷课已暂停」—— 文案说谎。
     */
    var autoStartedOnce by mutableStateOf(false)

    // ── 预检 / 导航 / 控制台（2026-11-07 加）────────────────────
    /**
     * **课程预检进度**（问题①：空课自动踢掉）。
     *
     * 拉完课程列表后，后台逐门打 `studentcourse` 判断有没有章节：
     *  - 有章节 → 留在列表
     *  - 没章节（`nodata` / `0/0 任务点`）→ 记进空课名单并**立即隐藏**
     *
     * 这样用户**点进去之前**就看不到空课，不用一门门试。
     */
    var probeBusy by mutableStateOf(false)
    var probeDone by mutableStateOf(0)
    var probeTotal by mutableStateOf(0)
    var probeCurrentTitle by mutableStateOf("")
    /** 已经确认有章节的课程 id（预检通过）。 */
    var probePassedIds by mutableStateOf<Set<String>>(emptySet())

    /**
     * **是否已经进入章节学习页**（问题④：需要返回按钮）。
     *
     * true = 用户已点了某个章节，正在学习页；
     * 此时 UI 顶部显示「‹ 返回章节列表」。
     */
    var inStudyPage by mutableStateOf(false)

    /**
     * **是否显示控制台**（问题⑤：课程内倍速控制台）。
     *
     * 独立于 SpeedPanel —— 那个只在 `tasks.isNotEmpty()` 时出现，
     * 而用户进学习页后 tasks 可能还没拉到。这个浮层任何时候都能开。
     */
    var consoleVisible by mutableStateOf(false)

    /** 控制台显示的最新动作（点下一节 / 设倍速等）。 */
    var consoleLastAction by mutableStateOf<String?>(null)

    /**
     * **空章节黑名单**（2026-11-08 加，用户要求「是空的就删掉」）。
     *
     * ## 为什么需要
     *
     * 只有进了 `knowledge/cards` 才知道某章 `attachments` 是否为空，
     * 列章节时无法预知（52 章要发 52 次请求，不现实）。
     *
     * 所以做法是**运行时剔除**：
     *  1. 发现空章节 → 从 `chapters` 里移除
     *  2. 记进这个集合（跨章节保留，避免回列表重进又冒出来）
     *  3. 自动跳下一节，刷课连续跑不卡住
     *
     * key = `chapterId`（同一门课内唯一；跨课程 chapterId 也基本唯一）。
     */
    var emptyChapterIds by mutableStateOf<Set<String>>(emptySet())

    /**
     * **本次是否真的为某门课拉过章节**（2026-11-07 加，修"小红字误标"）。
     *
     * ## 为什么要这个
     *
     * 用户截图：课程列表里**每门课**都挂着红字「没拉到章节（可能是通知类课程）」，
     * 可他才刚拉完课程、一门都还没点。
     *
     * ## 根因
     *
     * 判定是 `state.selectedCourse?.takeIf { state.chapters.isEmpty() }` ——
     * 课程列表阶段 `chapters` **本来就是空的**（还没选课），
     * 于是**每一门**都被判成"没拉到章节"。
     *
     * ## 修法
     *
     * 加这个标记：只有**用户点过某门课、并且那次拉取已经结束、结果仍是 0 章节**
     * 才算真失败。点课开始时分设为 true、拿到结果后置 false。
     */
    var chapterFetchStarted by mutableStateOf(false)

    // ── 课程级归档（2026-12-01 加：需求二 / 需求三）────────────
    /**
     * **用户标记「不用刷」的课程 id**（需求三：自己挑哪些课不刷）。
     *
     * ⚠️ 这里只放状态，**不碰 Context / SharedPreferences** ——
     * 持久化在宿主侧 `ListCache`（冷启动回填 + 每次改动回写），
     * 保持 ShuakeState 脱离 Android 环境仍可单测。
     */
    var noBrushCourseIds by mutableStateOf<Set<String>>(emptySet())

    /**
     * **系统判定「章节全完成」的课程 id**（需求二：刷完的课默认隐藏）。
     *
     * 触发点：`AppState.onShuakeChapters` 拿到章节列表且**全部 finished** 时，
     * 宿主回调把这个 id 记进来。
     *
     * 为什么可信：这个 App 只做页面级操作、**不伪造进度**（铁律 5），
     * 所以服务端返回的 `finished` 就是真实学习进度；
     * 拉取失败 / 反爬页在上游已被拦掉（`text2.length > 2000` 才解析），
     * 不会产出假的全完成列表。
     */
    var doneCourseIds by mutableStateOf<Set<String>>(emptySet())

    /**
     * **用户手动移回过的主线课程 id**（2026-12-01 加）。
     *
     * 「已刷完」是**可反复重算的事实**（每次拉章节都成立）。
     * 若每次判定都自动归档，用户刚把一门课移回待刷列表、再点进去看一眼，
     * 它就被又塞回归档区 —— 用户会觉得「我说过要留着，App 不听」。
     *
     * 所以：自动归档**只触发一次**；一旦用户手动移回就记进这里，
     * 之后即使章节仍全完成也不再自动归档（用户明确表态优先）。
     */
    var doneReturnCourseIds by mutableStateOf<Set<String>>(emptySet())

    /** 长按提示条是否已用掉（首次长按触发 / 点「知道了」，持久化）。 */
    var longPressHintSeen by mutableStateOf(false)

    // ── FR-09c 随课做题（章节测验自动完成，2026-12-16）──────────────
    /**
     * 「随课做题」开关。默认关 —— 只开自动刷课时行为与 4.2.19 完全一致。
     * 两个都开 = 刷课 + 顺手做章节测验；只开本题 = 只做题不刷视频（边界场景）。
     */
    var doWorkEnabled by mutableStateOf(false)

    /** 本课章节测验任务点总数（顶部双进度第二行）。 */
    var workTotal by mutableStateOf(0)

    /** 已交（服务端/页面确认）的测验数。 */
    var workDone by mutableStateOf(0)

    /** 正在做的测验标题。 */
    var workNow by mutableStateOf<String?>(null)

    /** 做题进度文案，如「3/10 · AI 作答中」。 */
    var workProgress by mutableStateOf<String?>(null)

    /** 跳过的测验 → 原因（限时 / 限次 / 抓题失败 / 题型不支持）。 */
    var workSkipped by mutableStateOf<Set<String>>(emptySet())

    val hasChapterTasks: Boolean get() = tasks.isNotEmpty()
    val autoableCount: Int get() = tasks.count { it.autoable && !it.finished }

    /** 进度百分比（0–100）：视频按 currentTime/duration，文档按 docProgress。 */
    val progressPercent: Int
        get() = if (duration > 0) {
            ((currentTime * 100) / duration).coerceIn(0, 100)
        } else if (videoCount == 0 && docProgress >= 0) {
            docProgress.coerceIn(0, 100)
        } else 0

    fun reset() {
        phase = "空闲"
        statusText = ""
        chapters = emptyList()
        tasks = emptyList()
        selectedChapter = null
        captchaBytes = null
        captchaInput = ""
        currentRate = 1.0
        videoCount = 0
        docBlocked = false
        playing = false
        currentTime = 0
        duration = 0
        docProgress = 0
        sectionDone = false
        autoActionText = null
        autoRunning = false
        autoAction = null
        autoNextCount = 0
        // FR-09c 随课做题（开关不随 reset 清 —— 那是用户设置，跨章节保留；其余进度归零）
        workTotal = 0
        workDone = 0
        workNow = null
        workProgress = null
        workSkipped = emptySet()
    }
}

/**
 * 课程级归档动作（2026-12-01 加）。
 *
 * 主列表 / 两个归档区里的课**都支持长按**，按当前状态给不同动作：
 *  - `PENDING`（待刷）→ 可标记「不用刷」
 *  - `DONE`（已刷完）→ 可移回待刷列表
 *  - `NO_BRUSH`（不用刷）→ 可取消不用刷
 *
 * 这样改回来的路径不依赖用户记得自己当初标的是什么。
 */
enum class CourseArchiveAction {
    /** 待刷课 → 不用刷区。 */
    MARK_NO_BRUSH,

    /** 不用刷课 → 待刷列表。 */
    UNMARK_NO_BRUSH,

    /** 已刷完课 → 待刷列表（并且记进 `doneReturnCourseIds`，不再自动归档）。 */
    MOVE_BACK,
}

/**
 * 刷课走哪条路（占位流程见 [ShuakeState.shuakeMode] 的说明）。
 */
enum class ShuakeMode {
    /** 原生抓 HTML + 注入渲染：不需要验证码，但风控严时拿不到 HTML。 */
    NATIVE,

    /** WebView 直接导航：能渲染，但会弹反爬验证码。 */
    NAVIGATE,
}

/**
 * **刷课列表的归档判定**（2026-12-07 抽出，纯函数）。
 *
 * 抽出来的原因：这三条判定一处埋在 Compose 组合函数里（`ShuakeScreen` 的
 * `pendingCourses` 局部变量）、一处埋在 `AppState.onShuakeChapters` 里，
 * 都拿不到纯 JVM 单测。
 *
 * 而 `tests/course-archive.spec.ts` 里那份「测试」其实是**手抄了一遍逻辑的副本**
 * （`partitionCourses` / `shouldAutoArchive` 在源码里根本不存在，
 * 全仓 grep 零命中），代码改了它也不会红 —— 已删除，换成这里 + 真单测。
 */
object ShuakeArchive {

    /**
     * 一门课该不该出现在「待刷」主线里。
     *
     * 标了「不用刷」或已归档「已刷完」的课都不进主线。
     * 对应 `ShuakeScreen.pendingCourses` 的 filter。
     */
    fun isPending(
        courseId: String,
        noBrush: Set<String>,
        done: Set<String>,
    ): Boolean = courseId !in noBrush && courseId !in done

    /**
     * 章节列表是否算「整课刷完」→ 可自动归档。
     *
     * ⚠️ **空列表绝不归档**：0 章节有两种可能 —— 解析失败，或这门课本来没章节。
     * 把它当「刷完」会把解析失败的课误归档，用户再也看不到它。
     *
     * 对应 `AppState.onShuakeChapters` 里的 `list.isNotEmpty() && openCount == 0`。
     */
    fun shouldAutoArchive(chapters: List<ShuakeChapter>): Boolean =
        chapters.isNotEmpty() && chapters.all { it.finished }

    /**
     * **2026-12-22：并入「剩余任务点 0」这条判据。**
     *
     * 只靠章节 `finished` 会漏两种情况：某门课有非章节任务点、或空节被过滤后
     * 章节看着全绿而页头仍有待完成；反过来 `pointsDone==pointsTotal` 时章节也可能没全绿。
     *
     * ⚠️ `serverDone / serverTotal` 必须是**本次服务端响应里的原值**，不能传本地
     * 合并后的 `shuake.pointsDone`（那份是 max(本地, 服务端) 抬过的，
     * 2026-12-22 实测本地 87 / 服务端 71，拿它归档会把没刷完的课误归档）。
     * 传 -1 表示「这次没拿到服务端真值」→ 退回只看章节。
     */
    fun shouldAutoArchive(
        chapters: List<ShuakeChapter>,
        serverDone: Int,
        serverTotal: Int,
    ): Boolean {
        if (chapters.isEmpty()) return false
        /** 服务端给了页头真值 → 以它为准（它说没刷完就是没刷完，章节绿了也不算）。 */
        if (serverTotal > 0) return serverDone >= serverTotal
        /** 没带页头字段 → 退回章节判定。 */
        return chapters.all { it.finished }
    }
}
