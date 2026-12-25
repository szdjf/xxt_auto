package top.xxtauto.app

import android.os.Bundle
import java.util.Timer
import java.util.TimerTask
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import org.json.JSONObject
import top.xxtauto.app.app.AppState
import top.xxtauto.app.app.AppTab
import top.xxtauto.app.app.KeyBackup
import top.xxtauto.app.app.CourseArchivePrefs
import top.xxtauto.app.app.ExpiredStore
import top.xxtauto.app.app.ListCache
import top.xxtauto.app.app.SettingsStore
import top.xxtauto.app.login.LoginClient
import top.xxtauto.app.login.LoginResult
import top.xxtauto.app.login.Redact
import top.xxtauto.app.llm.LlmClient
import top.xxtauto.app.llm.AnswerDraft
import top.xxtauto.app.llm.LlmProviders
import top.xxtauto.app.llm.LlmConfig
import top.xxtauto.app.llm.LlmErrorKind
import top.xxtauto.app.llm.LlmResult
import top.xxtauto.app.llm.SolveOption
import top.xxtauto.app.llm.SolveOutcome
import top.xxtauto.app.llm.SolveQuestion
import top.xxtauto.app.llm.Solver
import top.xxtauto.app.queue.QueueRunner
import top.xxtauto.app.scan.PaperCache
import top.xxtauto.app.scan.Scanner
import top.xxtauto.app.scan.ScanStore
import top.xxtauto.app.ui.AppRoot
import top.xxtauto.app.ui.theme.XxtTheme
import top.xxtauto.app.web.WebShell
import top.xxtauto.app.shuake.CourseArchiveAction
import top.xxtauto.app.shuake.ShuakeMode

class MainActivity : ComponentActivity() {

    /**
     * **申请存储权限**（2026-11-06 · Android 10 兼容）。
     *
     * 只有 API 29（Android 10）需要弹窗申请 —— 它虽然有 `requestLegacyExternalStorage`，
     * 但 WRITE_EXTERNAL_STORAGE 在 Android 6.0+ 已经是运行时权限，必须真实授予。
     *
     * API 30+ 要「所有文件访问」，不能弹窗申请，设置页有引导按钮。
     * API < 29 安装即授予，不用管。
     *
     * 拿不到权限不影响主流程（只是 Key 卸载后不保留）。
     */
    private fun requestStoragePermissionIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT != android.os.Build.VERSION_CODES.Q) return
        val perms = arrayOf(
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
            android.Manifest.permission.READ_EXTERNAL_STORAGE,
        )
        val missing = perms.filter {
            checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) return
        try {
            androidx.core.app.ActivityCompat.requestPermissions(this, missing.toTypedArray(), 1001)
            state.addLog("shell", "info", "申请存储权限（用于 Key 跨卸载备份）")
        } catch (e: Exception) {
            state.addLog("shell", "warn", "申请存储权限失败：${e.message}")
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001) {
            val ok = grantResults.isNotEmpty() &&
                grantResults.all { it == android.content.pm.PackageManager.PERMISSION_GRANTED }
            state.addLog(
                "shell",
                if (ok) "info" else "warn",
                if (ok) "存储权限已授予（Key 可跨卸载备份）"
                else "没拿到存储权限，Key 备份功能不可用（其他功能不受影响）",
            )
        }
    }

    private lateinit var shell: WebShell
    private lateinit var state: AppState
    private lateinit var settings: SettingsStore
    private lateinit var loginClient: LoginClient
    private val llmClient = LlmClient()
    private lateinit var queueRunner: QueueRunner
    /** 随课做题协调器（FR-09c / R27）。 */
    private lateinit var workRunner: top.xxtauto.app.shuake.ShuakeWorkRunner

    /** 随课做题：本轮提交最终是否正式交分（onSubmitDone 收尾审计用）。 */
    @Volatile
    private var workSubmitWasReal = false

    /**
     * 是否正在等待章节页面加载（2026-11-06）。
     *
     * 点了课程后先导航到中间页，页面到位时再发 
eadChaptersFromDom 读活的 DOM。
     */
    private var awaitingChapters = false

    /**
     * **拉章节的超时守卫**（2026-12-16 加 · 修「卡在正在拉《…》的章节…」）。
     *
     * ## 修的问题
     *
     * 用户反馈：自动刷课开着时点「‹ 返回课程列表」，再点课程，界面一直停在
     * 「正在拉《…》的章节…」，永远不动。
     *
     * ## 根因
     *
     * 拉章节靠「原生抓 HTML → 下发给注入脚本 `shuakeParseChapters` → 脚本回 `shuakeChapters`」。
     * 自动刷课推进时会导航到新的任务卡页，WebView 文档被换掉的瞬间下发命令，
     * 命令落进旧文档 / 新文档还没加载脚本 → **没有任何回包**。
     * 而拉章节这条路径原来**没有超时兜底**（只有拉课程有 25 秒超时），
     * 于是 phase 永远停在「拉章节」。
     *
     * ## 现在的处理
     *
     * 每次开始拉章节都挂一个 20 秒守卫：到点还没拉到就**自动重拉一次**，
     * 仍失败才把界面切到「出错」并给明确提示（让用户能重试，而不是干等）。
     * 同理，抓到的 HTML 如果当前页面不是学习通域（脚本不在），先存起来，
     * 等页面就绪再下发，避免命令丢在空白页上。
     */
    private val chapterGuard = android.os.Handler(android.os.Looper.getMainLooper())
    private var chapterGuardRun: Runnable? = null
    /** 正在拉章节的课程 id（守卫用它判断"这条还该不该管"）。 */
    private var chapterFetchCourseId = ""

    /** 当前验证码识别到第几次（2026-11-06）。 */
    private var pendingCaptchaAttempt = 0

    /** 上次提交验证码的时间戳（防 3 秒内重复提交，2026-11-10 加）。 */
    private var lastCaptchaSubmitAt = 0L

    /**
     * **是否还需要预取章节验证码**（2026-11-08 加）。
     *
     * 改成「原生抓 HTML + loadDataWithBaseURL 注入」后，`knowledge/cards`
     * 本身就是完整的任务页，**不需要再过章节验证码**。
     *
     * 留成常量而不是直接删代码：
     *  - 万一注入方案行不通，改回 `true` 就能恢复原来的验证码流程
     *  - 避免以后看不懂为什么这段代码"没被调用"
     */
    private val NEED_CAPTCHA_PREFETCH = false

    /**
     * **最近一次拿到的验证码图（base64）**（2026-11-08 加）。
     *
     * ## 为什么必须缓存
     *
     * 实测：学习通对取图端点**限流** ——
     *  - 第 1 次请求 → 200，正常给图（`img 单次加载 140x50`）
     *  - 第 2 次请求 → **回 HTML 反爬页**（`canvas 读图失败（0x0）`）
     *
     * 所以"识别不可信 → 换一张图重试"这条路**根本走不通**：
     * 服务端不会再给新图，而会话里的码还是首张那个。
     *
     * ⇒ 重试必须**复用首张图重新识别**（加大投票数），而不是重新取图。
     */
    /** 自动提交验证码的次数与时间窗（无人值守重试用）。 */
    private var autoCaptchaTries = 0
    private var autoCaptchaLastAt = 0L
    private var lastVerifyCaptchaB64: String = ""
    private var lastVerifyCaptchaMime: String = "image/png"

    /** 作业扫描器（2026-11-05 新增）。 */
    private var scanner: Scanner? = null

    /** 整卷题目缓存（2026-11-13 加）：同一份作业 24 小时内不重复爬取。 */
    private val paperCache by lazy { PaperCache(applicationContext) }

    /**
     * **验证码自动换图的轮数**（2026-11-07 加）。
     *
     * 每次「点章节」都重置为 0；识别不可信就 +1，超过 3 轮停手让用户手输。
     * ⚠️ 必须是成员变量而不是局部变量 —— 递归调用 `autoRetryCaptcha`
     * 靠它计数，写死常量会死循环（实测踩过）。
     */
    private var captchaRetryRound = 0

    /**
     * **验证码通知去重时间戳**（2026-12-25 加）。
     *
     * 验证页每次 onPageReady 都会再进来一次；没 Key（或自动识别失败）时
     * 不能每次都弹通知，60 秒内只弹一次。
     */
    private var lastCaptchaNotifyAt = 0L

    /**
     * **后台刷课驱动**（2026-11-27 加，修「退出软件刷课就停」）。
     *
     * Activity 退后台后 Chromium 节流隐藏 WebView 的 JS 定时器，
     * 页面里的 autoTick setInterval 不再按时跑。这里由宿主每 3 秒
     * 直接下发 `shuakeTick` 命令驱动一轮 —— evaluateJavascript 是
     * 宿主→渲染器的直接调用，不受定时器节流影响。
     * 注入脚本侧有 2 秒最小间隔守卫，前台时页面定时器与宿主驱动
     * 谁先到谁跑，不会一轮跑两次。
     */
    private val shuakeTickHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val shuakeTickRunnable = object : Runnable {
        override fun run() {
            if (!state.shuake.autoRunning) {
                // 任何路径把自动刷课关了（含「已是最后一章」）→ 这里兜底收掉服务
                // 2026-12-16 加：顺手给页面补一条 shuakeAuto{on:false}，
                // 清掉注入脚本 sessionStorage 里的自动开关。以前只有手动关开关才发这条，
                // 宿主自己（「已是最后一章」）关掉时页面里还留着开关 → 下次打开章节
                // loadAuto() 又把 autoTick 拉起来，界面显示关了却还在自动滚/报要下一章。
                shell.sendCommand("shuakeAuto", "{\"on\":false}")
                top.xxtauto.app.shuake.ShuakeKeepAliveService.stop(this@MainActivity)
                return
            }
            /**
             * **4.3.19：每轮把「激进档」重新下发一遍。**
             *
             * 学习通切章会重建任务卡页面，而注入脚本里的 `sessionStorage` / `localStorage`
             * 在每次重建后都读回 `null`（真机 probe 证实：设完 `ls=3`，十几秒后读回 `null`），
             * 于是"用户选了极速档"活不过一次切章 —— 上报放大失效、退回纯 2x。
             *
             * 宿主是唯一可靠的持久层（SharedPreferences 的 speed），所以每轮补发；
             * 注入侧 `setSpeed` 有 alreadyOk 判断，不会重复点倍速控件。
             */
            /**
             * **2026-12-22 修：每轮都下发当前档位（不再只发 >=3 的档）**。
             *
             * 旧写法只在 `speed >= 3` 时补发，于是用户从「上报加速」切回 **2x** 后，
             * 宿主不再发 rate=2，页面里 `selectedRate` 还停在 localStorage 的 3
             * → 放大没关 → 界面明明选着 2x、实测却一直是 3.0x（用户实测反馈）。
             * 现在无条件补发，注入侧 `setSpeed` 自带 alreadyOk 判断，不会重复点控件。
             */
            shell.sendCommand("shuakeSetSpeed", "{\"rate\":${state.shuake.speed}}")
            shell.sendCommand("shuakeTick", "{}")
            /**
             * **随课做题卡死兜底**（4.3.12 加）。
             *
             * 真机踩到（2026-12-18 21:22）：4.10 章的测验 URL 打开后页面一直是
             * `other / 骨架=none / 题目数=0`，答题页永不就绪 → `busy` 永不清 →
             * 之后所有 `shuakeNeedWork` 都被「随课做题忙」丢掉，UI 钉死在
             * 「打开测验中…」，刷课链整体停摆（用户以为「刷课又停了」）。
             * 这里每 tick 检查一次，超 40 秒未就绪就判卡死、跳过该测验继续刷。
             */
            if (::workRunner.isInitialized) workRunner.checkStale()
            // 图片 PDF 内容在跨域隔离帧，注入 JS 滚不动 → 宿主补一次人工等价上滑
            if (state.shuake.docBlocked) {
                shell.swipeReaderUp()
            }
            shuakeTickHandler.postDelayed(this, 3000L)
        }
    }

    /**
     * 当前登录账号的 `_uid`（学习通身份 cookie；未登录/拿不到返回空串）。
     * 2026-12-16 加：用于把课程/作业缓存绑定到账号，换号后自动丢弃旧号缓存。
     */
    private fun currentUid(): String {
        val cm = android.webkit.CookieManager.getInstance()
        // `_uid` 在不同登录路径下落在不同 host（passport2 / mooc1 / mooc2-ans），逐个域名找
        for (url in listOf(
            "https://mooc1.chaoxing.com/",
            "https://mooc2-ans.chaoxing.com/",
            "https://mooc1-api.chaoxing.com/",
            "https://chaoxing.com/",
            "https://passport2.chaoxing.com/",
        )) {
            val raw = runCatching { cm.getCookie(url) }.getOrNull() ?: continue
            val uid = Regex("(?:^|;\\s*)_uid=([^;\\s]+)").find(raw)?.groupValues?.getOrNull(1)?.trim()
            if (!uid.isNullOrBlank()) return uid
        }
        return ""
    }

    /**
     * **拉课程（刷课页「拉取我的课程」/「刷新课程」/ 换号后自动重拉 共用）**。
     *
     * 2026-12-16 从 AppRoot 的 onShuakeLoadCourses lambda 里抽出来，
     * 换号登录后 onAutoSession 也要调它，lambda 外部拿不到。
     */
    private fun loadShuakeCourses() {
        /**
         * 进度可视化（2026-11-05 需求3）。
         *
         * 用户原话：「刷课拉取课程好慢好慢…给个进度条啥的，
         * 不然干等很难受，跳转页面也要能做到后台一直拉取」。
         *
         * 关键：loadBusy 是 AppState 级别的状态（不是 BufferScope），
         * 所以用户切到别的 tab，进度条依然在顶部横幅显示。
         */
        state.shuake.phase = "拉课程"
        state.shuake.statusText = "正在切到课程域…"
        state.shuake.loadBegin("正在切到课程域…")
        state.bgTaskStart("正在拉取课程列表", AppTab.Shuake)
        state.bgTaskProgress("正在切到课程域…")
        /**
         * **标记导航开始时间**（2026-11-06 修登录死循环）。
         *
         * 切课程域会让页面短暂跳到登录页（302 中间态），
         * 必须让会话失效检测知道「这是导航，不是真失效」。
         */
        state.lastShuakeNavAt = System.currentTimeMillis()
        /**
         * ⚠️ **拉课程必须切桌面 UA**（2026-11-06 定稿）。
         *
         * 实测：所有成功拉到 53 门的运行（16:08 / 18:29 日志）
         * 都有「切到桌面 UA」。中间一度去掉它，结果
         * `mooc2-ans` 桌面版页面直接 302 到 mlogin → CORS 失败。
         *
         * 死循环的真正原因不是 UA，而是**会话失效检测误杀导航中间态**，
         * 那个已经单独修好（AppState 的 navigating 判断）。
         */
        shell.setDesktopUserAgent(true)
        shell.openShuakeCourses()
        startShuakePolling()
        /**
         * **拉课程超时保护**（2026-11-05 加）。
         *
         * 用户反馈：「刷课拉不下来」——实测卡在「正在解析课程列表…」永不结束。
         *
         * 原因是脚本失败时只写日志不改状态，界面就一直转圈。
         * 除了让脚本报错（已修），这里再加一道**兜底超时**：
         * 25 秒还没拿到课程列表就判定失败，让用户能重试。
         */
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            val sk = state.shuake
            if (sk.phase == "拉课程") {
                sk.loadEnd()
                state.bgTaskAbort()
                if (sk.courses.isEmpty()) {
                    sk.phase = "出错"
                    sk.statusText =
                        "拉课程超时（25 秒无响应）—— 检查是否已登录学习通，或点「拉取我的课程」重试"
                    state.addLog("shuake", "error", "拉课程超时（25 秒）")
                } else {
                    // 刷新超时：保留旧列表，只是让转圈停下（2026-12-16）
                    sk.phase = "选课程"
                    sk.statusText = "刷新超时（25 秒无响应），仍是上次的 ${sk.courses.size} 门课 · 可再点「刷新课程」"
                    state.addLog("shuake", "warn", "刷新课程超时（25 秒），保留旧列表")
                }
            }
        }, 25_000L)
                    
    }

    /**
     * **拉某门课的章节**（2026-12-16 从 `onShuakeSelectCourse` 里抽出来 · 可重试）。
     *
     * 抽出来的唯一原因：原来是一段内联代码，失败后**没有任何重试入口**，
     * 而它依赖「下发命令 → 注入脚本回包」这条链路。
     * 自动刷课推进时 WebView 文档会被换掉，命令正好落在换页瞬间就**永远没有回包**
     * → 界面停在「正在拉《…》的章节…」。现在带 [attempt]，由 [scheduleChapterGuard] 决定重试。
     */
    private fun fetchChaptersFor(c: top.xxtauto.app.shuake.ShuakeCourse, attempt: Int) {
        chapterFetchCourseId = c.courseId
        scheduleChapterGuard(c, attempt)
        val href = c.href.ifBlank { "" }
        if (href.isNotEmpty()) {
            state.addLog("shuake", "info", "原生侧抓章节（studentcourse）:《${c.title}》" + if (attempt > 0) "（第 ${attempt + 1} 次）" else "")
            Thread {
                val abs = if (href.startsWith("http")) {
                    href
                } else {
                    "https://mooc1.chaoxing.com" +
                        (if (href.startsWith("/")) "" else "/") + href
                }
                val mid = top.xxtauto.app.net.SimpleHttp
                    .fetchPageWithWebViewCookies(url = abs)
                val midText = mid.body.toString(Charsets.UTF_8)
                var enc = Regex("var\\s+enc\\s*=\\s*\"([a-fA-F0-9]{16,})\"")
                    .find(midText)?.groupValues?.getOrNull(1)
                    ?: Regex("[?&]enc=([a-fA-F0-9]{16,})")
                        .find(abs)?.groupValues?.getOrNull(1)
                    ?: ""
                if (enc.isEmpty()) {
                    enc = "39e3d5ca101eba1f309f4c57471ef8f8"
                    state.addLog("shuake", "debug", "enc 未从页面取到，用 toOld 常量兜底")
                }

                state.addLog(
                    "shuake", "info",
                    "中间页 ${mid.code} / ${midText.length} 字节，enc=${enc.take(12)}…",
                )

                if (enc.isNotEmpty()) {
                    val chapterUrl =
                        "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/studentcourse" +
                            "?courseid=${c.courseId}&clazzid=${c.clazzId}" +
                            "&cpi=${c.cpi}&enc=$enc&ut=s"
                    val r2 = top.xxtauto.app.net.SimpleHttp
                        .fetchPageWithWebViewCookies(url = chapterUrl)
                    val text2 = r2.body.toString(Charsets.UTF_8)
                    runOnUiThread {
                        state.addLog(
                            "shuake", "info",
                            "studentcourse ${r2.code}，${text2.length} 字节",
                        )
                        if (r2.isOk && text2.length > 2000) {
                            deliverChaptersHtml(c, text2)
                        } else {
                            state.addLog(
                                "shuake", "warn",
                                "studentcourse 内容不足，退回注入脚本",
                            )
                            fallbackChapterFetch(c)
                        }
                    }
                } else {
                    runOnUiThread {
                        state.addLog("shuake", "warn", "中间页没拿到 enc，退回注入脚本")
                        fallbackChapterFetch(c)
                    }
                }
            }.apply { isDaemon = true }.start()
        } else {
            state.addLog("shuake", "warn", "这门课没有入口 URL，走注入脚本拼接")
            fallbackChapterFetch(c)
        }
    }

    /**
     * **把原生抓到的章节 HTML 交给注入脚本解析**（2026-12-16 加）。
     *
     * 只有当 WebView 真在学习通域上、脚本才在——否则命令会被**静默丢弃**
     * （这正是「卡在正在拉章节」的另一半原因）。
     * 不在学习通域上就先存起来 + 导航回课程域，等 `onPageReady` 再补发。
     */
    private fun deliverChaptersHtml(c: top.xxtauto.app.shuake.ShuakeCourse, html: String) {
        deliverChaptersHtml(c, html, 0)
    }

    /**
     * 下发章节 HTML，页面不在学习通域上就每秒重试，最多 15 次（约 15 秒）。
     *
     * 期间页面可能正被自动刷课导航走 —— 等它落到学习通页面上再发，
     * 命令才不会白丢。15 秒还没等到就放弃，交给 [scheduleChapterGuard] 收尾。
     */
    private fun deliverChaptersHtml(c: top.xxtauto.app.shuake.ShuakeCourse, html: String, tries: Int) {
        if (state.shuake.selectedCourse?.courseId != c.courseId) return
        val url = state.currentUrl
        if (url.contains("chaoxing.com")) {
            shell.sendCommand(
                "shuakeParseChapters",
                org.json.JSONObject().put("html", html).toString(),
            )
            return
        }
        if (tries >= 15) {
            state.addLog("shuake", "warn", "等学习通页面超时，章节 HTML 没能下发")
            return
        }
        if (tries == 0) {
            state.addLog("shuake", "warn", "当前页面不是学习通域（脚本不在），等页面就绪再解析章节")
        }
        chapterGuard.postDelayed({ deliverChaptersHtml(c, html, tries + 1) }, 1_000L)
    }

    /** 原生抓不到时退回注入脚本二次拼接（原来内联在选课回调里的那两段）。 */
    private fun fallbackChapterFetch(c: top.xxtauto.app.shuake.ShuakeCourse) {
        val cur = state.currentUrl
        if (cur.contains("mooc2-ans.chaoxing.com")) {
            shell.sendCommand(
                "shuakeChapters",
                org.json.JSONObject()
                    .put("courseId", c.courseId)
                    .put("clazzId", c.clazzId)
                    .put("cpi", c.cpi)
                    .put("href", c.href)
                    .toString(),
            )
        } else {
            // 页面不在课程域：先回去，回来再发（onPageReady 里会补）
            shell.openShuakeCourses()
        }
    }

    /** 20 秒守卫：没拉到就自动重拉一次，仍失败才报错（2026-12-16 加）。 */
    private fun scheduleChapterGuard(c: top.xxtauto.app.shuake.ShuakeCourse, attempt: Int) {
        chapterGuardRun?.let { chapterGuard.removeCallbacks(it) }
        val run = Runnable {
            val sk = state.shuake
            val stillThis = sk.phase == "拉章节" && sk.selectedCourse?.courseId == c.courseId
            if (!stillThis) return@Runnable
            if (attempt < 1) {
                state.addLog("shuake", "warn", "拉章节 20 秒无回包，自动重试一次")
                sk.statusText = "正在重试拉《${c.title}》的章节…"
                fetchChaptersFor(c, attempt + 1)
            } else {
                sk.chapterFetchStarted = false
                sk.phase = "出错"
                sk.statusText =
                    "拉《${c.title}》的章节超时（20 秒无回包）—— 点「‹ 返回课程列表」再点这门课重试"
                state.addLog("shuake", "error", "拉章节超时（已重试 1 次）")
            }
        }
        chapterGuardRun = run
        chapterGuard.postDelayed(run, 20_000L)
    }

    /** 自动刷课开/关时同步前台保活服务与后台驱动。 */
    /**
     * **启动时恢复刷课开关**（4.3.12 加）。
     *
     * 真机事故：16:18 开自动刷课推进 3 节 → 16:26 进程被系统回收重建 →
     * 两个开关回到 `false` → 之后十小时零 tick，界面上却还停着旧文案，
     * 用户看到的就是「怎么刷课又停了」。
     *
     * 开关现在落盘在 `xxt_auto` 这个 SharedPreferences（`shuake.auto` / `shuake.dowork`），
     * 这里读回：自动刷课为开 → 直接续上 tick 循环 + 前台上传保活服务；
     * 随课做题为开 → 直接恢复勾选态（做题链由注入脚本按 state 判断，不用额外启动）。
     */
    private fun restoreShuakeSwitches() {
        val sp = getSharedPreferences("xxt_auto", MODE_PRIVATE)
        val auto = sp.getBoolean("shuake.auto", false)
        val work = sp.getBoolean("shuake.dowork", false)
        /**
         * **没配模型就不恢复「随课做题」**（2026-12-19）。
         *
         * 以前只要盘里是 true 就直接恢复，用户换机/清过 Key 之后会出现
         * 「开关亮着但一题也做不出来、还把刷课拖住」。这里按当前是否配好模型再决定；
         * 盘里的值不擦，等配好模型下次启动自会恢复。
         */

        if (work && state.apiKeyConfigured) state.shuake.doWorkEnabled = true
        if (auto) {
            state.shuake.autoStartedOnce = true
            state.shuake.autoRunning = true
            state.addLog("shuake", "info", "已恢复上次的自动刷课开关（重启前是开启状态），继续每 3 秒驱动")
            syncShuakeKeepAlive(true)
        }
        if (work) state.addLog("shuake", "info", "已恢复上次的随课做题开关（开启）")
    }

    /**
     * **验证码要人工了 → 发一条系统通知**（2026-12-19 用户要求）。
     *
     * 用户原话：「提交两三次过不去发手机通知让用户手动过，这时候再让用户点提交，
     * 程序自己能过就尽量无感」。
     *
     * 所以现在的策略是：识别到就自动交（最多 3 轮，每轮服务端会换新图）；
     * 3 轮还不过就停自动、弹系统通知，等用户点开 App 手动输一次。
     * 通知失败（没授权/渠道被关）只吞掉，不影响刷课主流程。
     */
    private fun notifyCaptchaNeeded(customText: String? = null) {
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
            val title = "刷课被验证码拦住了"
            val text = customText ?: "自动识别 3 次没通过，点开 App 手动输一次就能继续刷"
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    android.app.NotificationChannel(
                        "xxt_captcha",
                        "刷课提醒",
                        android.app.NotificationManager.IMPORTANCE_HIGH,
                    ).apply { description = "验证码需要人工确认时提醒" },
                )
                val n = android.app.Notification.Builder(this, "xxt_captcha")
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setAutoCancel(true)
                    .build()
                nm.notify(0x1C0DE, n)
            } else {
                @Suppress("DEPRECATION")
                val n = android.app.Notification.Builder(this)
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setAutoCancel(true)
                    .build()
                nm.notify(0x1C0DE, n)
            }
            state.addLog("shuake", "info", "已发通知：验证码需要人工确认")
        } catch (e: Throwable) {
            state.addLog("shuake", "debug", "验证码通知没发出去：${e.message}")
        }
    }

    /**
     * **验证页拦路 → 暂停自动推进 + 弹通知**（2026-12-25 加）。
     *
     * 12-24 23:59 被 `antispiderShowVerify.ac` 拦在验证页后，宿主 tick 继续空转、
     * 页面永远加载不完，直到 12-25 10:45 用户来问才发现 —— 整整 10 小时 50 分钟
     * 没有任何告警。现在只要走到验证页且没法自动过，就把 `autoRunning` 关掉
     * （下一轮 tick 会给页面发 `shuakeAuto{on:false}` 并停掉保活服务），
     * 同时弹系统通知；通知 60 秒内只弹一次（验证页每次 onPageReady 都会重复进来）。
     */
    private fun pauseAutoForCaptcha(text: String) {
        val wasRunning = state.shuake.autoRunning
        state.shuake.autoRunning = false
        if (wasRunning) {
            state.addLog("shuake", "warn", "已暂停自动刷课（等手动过验证码）")
        }
        val now = System.currentTimeMillis()
        if (now - lastCaptchaNotifyAt > 60_000L) {
            lastCaptchaNotifyAt = now
            notifyCaptchaNeeded(text)
        }
    }


    private fun syncShuakeKeepAlive(on: Boolean) {        if (on) {
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 0x58)
            }
            top.xxtauto.app.shuake.ShuakeKeepAliveService.start(this)
            shuakeTickHandler.removeCallbacks(shuakeTickRunnable)
            shuakeTickHandler.postDelayed(shuakeTickRunnable, 3000L)
            /**
             * **屏幕常亮**（4.3.13 加，修「放着不动就暂停」）。
             *
             * `ShuakeKeepAliveService` 只持 `PARTIAL_WAKE_LOCK`（保 CPU），屏幕照旧会息。
             * 真机现场（2026-12-18 21:34）：无人值守几分钟后 UI 变成「这一节暂停中」，
             * 视频进度不再走 —— WebView 在息屏 / 页面不可见时被 Chromium 暂停渲染与播放。
             * 用户明确要求「24 小时不关手机也要刷完」，所以开自动刷课时把屏点亮住。
             */
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            shuakeTickHandler.removeCallbacks(shuakeTickRunnable)
            top.xxtauto.app.shuake.ShuakeKeepAliveService.stop(this)
        }
    }

    /** 用当前设置拼一份模型调用配置（Key 只在内存里传，不落日志）。 */
    private fun llmConfig(): LlmConfig = LlmConfig(
        providerId = settings.providerId,
        baseUrl = settings.baseUrl,
        apiKey = settings.apiKey,
        model = settings.model,
        timeoutMs = settings.timeoutSeconds * 1000,
        maxRetries = settings.retries,
    )

    /**
     * **验证码专用的模型配置**（2026-11-07 加）。
     *
     * ## 为什么必须分开
     *
     * 实测配置是 `deepseek-v4.1-flash` —— **非视觉模型**。
     * 把验证码图丢给它，它只能瞎猜，正确率当然低。
     *
     * 这里优先读 `captchaModel` / `captchaApiKey` / `captchaBaseUrl`；
     * 没配就回落到作答模型（万一用户作答模型本来就是视觉模型，也能用）。
     */
    private fun captchaConfig(): LlmConfig {
        val base = llmConfig()
        val model = settings.captchaModel.ifBlank { base.model }
        val key = settings.captchaApiKey.ifBlank { base.apiKey }
        val url = settings.captchaBaseUrl.ifBlank { base.baseUrl }
        return base.copy(model = model, apiKey = key, baseUrl = url)
    }

    /**
     * **图片题专用视觉配置**（2026-11-27 加，修「AI 一直识别不了图片」）。
     *
     * ## 根因
     *
     * 旧版图片题直接复用 `captchaConfig()` —— 手机上那是 Cloudflare
     * llama-3.2-11b（准确率低）；而 OVH 匿名端点在海外，手机国内直连
     * 经常连不上 → 图片题整份失败。dsh 插件在 PC 上「一直在线」是因为
     * PC 走代理，手机没有。
     *
     * ## 现在的优先级
     *
     * 1. 用户显式配了 OVH（含本机 8788 转发）→ 尊重用户选择；
     * 2. 作答厂商是百炼 → 直接用百炼 omni 视觉链（国内直连免代理，
     *    2026-11-27 实测 qwen3.8-omni-flash 识图+JSON+关思考全通过）；
     * 3. 有百炼 key 备份 → 同样走百炼；
     * 4. 都没有 → 回落验证码视觉配置。
     */
    private fun visionConfig(): LlmConfig {
        val cap = captchaConfig()
        /**
         * ① 用户显式配了专用视觉 Key → 专用视觉就是主配置。
         *
         * ⚠️ 2026-11-28 修：之前主厂商是百炼时，下面的百炼 omni 分支会把专用视觉（如混元 tokenhub）
         * 劫持掉，导致每题都先白跑一次「百炼 Access denied」+「OVH 限流」，最后才落到能用的混元。
         * 配了独立视觉 Key 就说明用户指定了视觉渠道，优先尊重它。
         */
        if (settings.captchaApiKey.isNotBlank()) return cap
        if (cap.baseUrl.contains("ovh.net", ignoreCase = true) || cap.baseUrl.contains(":8788")) {
            return cap
        }
        if (settings.providerId == "dashscope" ||
            settings.baseUrl.contains("dashscope.aliyuncs.com", ignoreCase = true)
        ) {
            return llmConfig().copy(model = Solver.DASHSCOPE_VISION_CHAIN.first())
        }
        /**
         * **商汤自己的视觉档优先**（2026-12-15 加）。
         *
         * 手机里存的正是商汤 key（`apiKey_sensenova`），那就不该把题图交给
         * 海外匿名端点。实测 4 张题图：`sensenova-6.9-flash` 成功 3/4，
         * 旧默认 `sensenova-6.8-flash` 只有 2/4（一半答案塞进 reasoning 取不到）。
         */
        if (settings.providerId == "sensenova" ||
            settings.baseUrl.contains("sensenova.cn", ignoreCase = true)
        ) {
            return llmConfig().copy(model = Solver.SENSENOVA_VISION_CHAIN.first())
        }
        /**
         * **智谱 GLM-4.6V-Flash 优先于 OVH 匿名端点**（2026-12-15 加）。
         *
         * OVH 在海外，手机国内直连经常超时；智谱免费档国内直连、且 4.6V 是新架构。
         * 只有真的存了智谱 key 才会走到这里，不影响没配智谱的用户。
         */
        zhipuVisionBackup()?.let { return it }
        dashscopeVisionBackup()?.let { return it }
        return cap
    }

    /** 用 KeyBackup 里的百炼 key 拼一份国内直连视觉配置（没有 key 返回 null）。 */
    private fun dashscopeVisionBackup(): LlmConfig? {
        val key = KeyBackup.load(this, settings.backupPassphrase.ifBlank { null })["dashscope"] ?: return null
        if (key.isBlank()) return null
        return LlmConfig(
            providerId = "dashscope",
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            apiKey = key,
            model = Solver.DASHSCOPE_VISION_CHAIN.first(),
            timeoutMs = 35_000,
            maxRetries = 1,
        )
    }

    /**
     * **智谱视觉配置**（2026-12-15 加，用户要求「换个免费的视觉模型」）。
     *
     * ## 为什么选它
     *
     * 智谱 GLM-4.6V-Flash 官方定价页写明「输入免费、输出免费、缓存免费」，
     * 端点在 `open.bigmodel.cn` —— **国内直连，手机不需要梯子**。
     * 相比 OVH 匿名端点（海外、手机常连不上）和付费档，这是目前最省事的一档。
     *
     * ## 为什么不能直接复用 captchaConfig()
     *
     * `captchaConfig()` 没单独配视觉时回落到**作答模型**；
     * 作答模型常是文本模型（如 `glm-4.7-flash`），把题图丢给它只能瞎猜 ——
     * 这正是「图片题给垃圾选项」的老根因之一。这里显式钉死视觉模型名。
     *
     * @return 有 key 才有配置；没 key 返回 null（上层自然跳过）。
     */
    private fun zhipuVisionBackup(): LlmConfig? {
        /**
         * key 的取用顺序（2026-12-16 改）：
         * ① `keys.json` 备份里的 zhipu —— 最理想，但**当前口令解不开**（`BAD_DECRYPT`）；
         * ② **SP 里按厂商存的 `apiKey_zhipu`** —— 这一条是本轮加的，
         *    让智谱在「主厂商不是智谱」时也能被当成**交叉校验的第二模型**用。
         *    设置页切到「智谱」填一次 key 就会写进这个槽位，也可由备份回填。
         * ③ 当前厂商就是智谱时的 `apiKey`（旧逻辑，保留兜底）。
         */
        val backup = KeyBackup.load(this, settings.backupPassphrase.ifBlank { null })
        val key = backup["zhipu"]?.takeIf { it.isNotBlank() }
            ?: settings.apiKeyFor("zhipu").takeIf { it.isNotBlank() }
            ?: settings.apiKey.takeIf {
                settings.providerId == "zhipu" && it.isNotBlank()
            }
            ?: return null
        return LlmConfig(
            providerId = "zhipu",
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            apiKey = key,
            model = Solver.ZHIPU_VISION_CHAIN.first(),
            timeoutMs = 30_000,
            maxRetries = 1,
        )
    }

    /**
     * **视觉兜底链**：主视觉整条链失败后依次再试。
     * 百炼（国内直连）→ OVH 匿名（免 key，短超时快速失败）→ 用户配的验证码视觉。
     */
    private fun visionFallbacks(): List<LlmConfig> {
        val primary = visionConfig()
        val out = ArrayList<LlmConfig>()
        /** 主厂商百炼 → 百炼 omni 视觉链作为兜底（专用视觉失败时顶上）。 */
        if (settings.providerId == "dashscope" ||
            settings.baseUrl.contains("dashscope.aliyuncs.com", ignoreCase = true)
        ) {
            val omni = llmConfig().copy(model = Solver.DASHSCOPE_VISION_CHAIN.first())
            if (omni.normalizedBase != primary.normalizedBase && omni.model != primary.model) {
                out.add(omni)
            }
        }
        dashscopeVisionBackup()?.let {
            if (it.normalizedBase != primary.normalizedBase) out.add(it)
        }
        /**
         * **智谱 GLM-4.6V-Flash 兜底**（2026-12-15 加）。
         *
         * 放在 OVH 前面：OVH 是海外匿名端点，手机国内直连经常连不上、
         * 连上了也会 429；智谱免费档国内直连，更适合当「主链挂了」的第一顺位。
         */
        zhipuVisionBackup()?.let {
            if (it.normalizedBase != primary.normalizedBase &&
                out.none { c -> c.normalizedBase == it.normalizedBase }
            ) {
                out.add(it)
            }
        }
        out.add(
            LlmConfig(
                providerId = "ovh",
                baseUrl = "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1",
                apiKey = "",
                model = "Qwen2.5-VL-72B-Instruct",
                timeoutMs = 20_000,
                maxRetries = 0,
            ),
        )
        val cap = captchaConfig()
        if (cap.baseUrl.isNotBlank() &&
            cap.normalizedBase != primary.normalizedBase &&
            out.none { it.normalizedBase == cap.normalizedBase }
        ) {
            out.add(cap)
        }
        return out
    }

    /**
     * **宿主侧打开当前章节的任务卡**（2026-11-11 加，自动切章专用）。
     *
     * 与 `onShuakeFetchCaptcha` 里的打开逻辑保持一致（NATIVE/NAVIGATE 自适应）：
     * - NATIVE = 原生抓 HTML + `loadDataWithBaseURL` 注入（不弹验证码）
     * - NAVIGATE = WebView 直接导航（会弹验证码，手动过）
     * - NATIVE 拿到反爬页 → `onNativeFetchResult` 自动转 NAVIGATE + 冷却退避
     *   （30 分钟起步翻倍，见成功/失败回调）
     *
     * 与 UI 手点路径的两处**刻意差异**：
     * 1. 不下发 `shuakeFetchCardsViaWebView` —— 那条实验性并行 fetch 会让同一
     *    URL 发两次请求，自动循环里没必要加重风控分；
     * 2. 不带验证码预取（本来就停用了）。
     *
     * UI 手点路径**保持原样不动**（零回归风险）。
     */
    private fun openCurrentChapterCardsForAuto() {
        val c = state.shuake.selectedCourse
        val ch = state.shuake.selectedChapter
        if (c == null || ch == null) {
            state.shuake.statusText = "先选课程和章节"
            return
        }
        val enc = state.shuake.courseEnc
        if (enc.isNullOrBlank()) {
            state.addLog(
                "shuake", "warn",
                "本课 enc 还没拿到 —— 请重新点一次课程（重新拉章节会带回 enc）",
            )
            state.shuake.statusText = "本课 enc 缺失，请重新点一次这门课程"
            return
        }
        state.shuake.phase = "等验证码"
        state.shuake.statusText = "正在进入「${ch.title}」…"
        /**
         * ⚠️ **所有进章节路径的统一保险**（2026-12-01 修）。
         *
         * 实测：2 秒轮询原来只在「拉课程」时启动，
         * 走章节进入的路径全部没有轮询 → 进度条不动、按钮不变。
         * 这里统一保证轮询在跑（`startShuakePolling` 内部幂等判重）。
         */
        startShuakePolling()
        /** 每次进新章节都重置换图轮数（与手点路径一致）。 */
        captchaRetryRound = 0
        state.addLog("shuake", "info", "进入章节用本课 enc=${enc.take(12)}…")
        state.addLog("shuake", "info", "直接进入任务卡页（绕开 studentstudy 验证码）")
        val cardsUrl =
            "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards" +
                "?clazzid=${c.clazzId}&courseid=${c.courseId}" +
                "&knowledgeid=${ch.chapterId}&num=0&ut=s&cpi=${c.cpi}" +
                "&mooc2=1&isMicroCourse=false&editorPreview=0"
        val nowMs = System.currentTimeMillis()
        /** 冷却期过了就自动切回 NATIVE 再试一次（与手点路径一致）。 */
        if (state.shuake.shuakeMode == ShuakeMode.NAVIGATE &&
            nowMs >= state.shuake.nativeRetryAfter
        ) {
            state.shuake.shuakeMode = ShuakeMode.NATIVE
            state.addLog(
                "shuake", "info",
                "冷却期已过，自动重试「原生注入」路线（不需要验证码）",
            )
        }
        if (state.shuake.shuakeMode == ShuakeMode.NATIVE) {
            state.addLog("shuake", "info", "当前路线：原生注入（期望无需验证码）")
            shell.onNativeFetchResult = { success ->
                if (success) {
                    state.shuake.nativeFailCount = 0
                } else {
                    state.shuake.nativeFailCount += 1
                    /** 30 分钟起步、翻倍、封顶 2 小时（2026-11-10 改）。 */
                    val cooldownMin =
                        (30L shl (state.shuake.nativeFailCount - 1)).coerceAtMost(120L)
                    state.shuake.shuakeMode = ShuakeMode.NAVIGATE
                    state.shuake.nativeRetryAfter =
                        System.currentTimeMillis() + cooldownMin * 60_000L
                    state.addLog(
                        "shuake", "warn",
                        "原生注入拿到反爬页（第 ${state.shuake.nativeFailCount} 次）→ " +
                            "转「普通导航」路线；${cooldownMin} 分钟后自动重试原生路线",
                    )
                    shell.openTaskCards(
                        courseId = c.courseId,
                        clazzId = c.clazzId,
                        cpi = c.cpi,
                        chapterId = ch.chapterId,
                    )
                }
            }
            shell.loadHtmlWithBase(
                url = cardsUrl,
                baseUrl = "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards",
                referer = "https://mooc1.chaoxing.com/mycourse/studentstudy",
            )
        } else {
            state.addLog(
                "shuake", "info",
                "当前路线：普通导航（会弹验证码，请照图输入）",
            )
            shell.openTaskCards(
                courseId = c.courseId,
                clazzId = c.clazzId,
                cpi = c.cpi,
                chapterId = ch.chapterId,
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        state = AppState()
        settings = SettingsStore(applicationContext)
        /**
         * **从公共目录恢复 API Key**（2026-11-05 新增）。
         *
         * 用户需求：「key 每次都要重新输入吗？能保存到本地，卸载重装也能读到」。
         *
         * 时机：必须在 `needsSetup` 判定**之前** ——
         * 否则重装后 key 还没恢复就判成"新用户"，会被踢去设置页。
         */
        val restoredKeys = settings.restoreKeysFromBackup()

        // 真提交审计持久化：注入 store → 启动时把历史读回内存（2026-11-04）
        state.auditStore = settings
        /**
         * **注入空课名单**（2026-11-06）。
         *
         * 用户点某门课确认没章节后，courseId 记进 SettingsStore，
         * 下次拉取时自动隐藏 —— 等效于「拉取时排除」，但零风控。
         */
        state.emptyCourseIds = settings.emptyCourseIds
        state.onMarkCourseEmpty = { cid -> settings.markCourseEmpty(cid) }
        /**
         * **刷课进度落盘**（2026-12-21 加）：任务点 + 每节视频的「进度底」。
         * 没它的话，拉章节响应少一个字段就把进度显示成 0，重新打开一节还会
         * 用 `playingTime≈5` 把服务端进度盖掉（用户说的「刷了白刷」）。
         */
        state.progressStore = top.xxtauto.app.shuake.ShuakeProgressStore(applicationContext)
        state.uidProvider = { currentUid() }
        /**
         * **验证码图片到达 → 交给视觉模型识别**（2026-11-06）。
         */
        state.onVerifyCaptchaImage = { b64, mime -> onVerifyCaptchaImage(b64, mime) }
        state.restoreSubmitAudits()
        // 「AI 做过的作业 / 还有空题」记录也持久化（2026-11-05 需求2）
        state.restoreBlankWorks()
        // 说明小字显隐偏好回填（2026-11-28）
        state.hideHints = settings.hideHints
        // 纯 UI 预览模式：载入假数据方便验收排版（正常用户路径不会进这里）
        if (settings.uiPreview) {
            state.loadPreviewFixture()
        }
        /**
         * **首次启动的使用说明 / 风险告知**（2026-11-04 加）。
         *
         * 用户要求：「所有东西在启动进入之后弄个弹窗吧，同意讲解一下」。
         * 判据：`SettingsStore.agreedDisclaimer` 为 false（全新安装 / 清过数据）
         *      → 弹全屏不可跳过的说明，把工具边界 + 封号/多端/考试风险一次讲清。
         * 同意后写持久化，以后不再弹；点不同意直接退出 App。
         */
        state.showDisclaimer = !settings.agreedDisclaimer
        shell = WebShell(this, state)
        loginClient = LoginClient()
        // 4.3.12：把上次的刷课开关读回来（进程被杀 / 重装后不再静默停摆）
        restoreShuakeSwitches()

        state.addLog("shell", "info", "启动：WebView 外壳就绪（v4.0.0）")
        if (restoredKeys > 0) {
            state.addLog("llm", "info", "已从 Download/xxt_auto/keys.json 恢复 $restoredKeys 个厂商的 API Key")
        }

        // App 内更新：启动后后台悄悄查 GitHub 最新版（失败静默，有新版才弹窗）
        Thread {
            val info = top.xxtauto.app.app.AppUpdater.checkLatest(applicationContext)
            if (info != null) {
                runOnUiThread {
                    state.updateInfo = info
                    state.addLog("update", "info", "发现新版本 v${info.versionName}，已提示更新")
                }
            }
        }.start()

        /**
         * **申请存储权限**（2026-11-06 加 · Android 10 兼容）。
         *
         * ## 为什么 Android 10 也需要申请
         *
         * 之前 `KeyBackup.hasPermission()` 在 API < 30 一律返回 `true`，
         * 理由是「WRITE_EXTERNAL_STORAGE 已在 manifest 声明（安装即授予）」——
         * **这是错的**。从 Android 6.0 起存储权限就是运行时权限，
         * Android 10 上必须用户在系统里真实授予。
         *
         * 实测 MI 8（Android 10）没给权限就报：
         * ```
         * [keybackup] 读取失败：FileNotFoundException:
         *   /storage/emulated/0/Download/xxt_auto/keys.json: open failed: EACCES
         * ```
         *
         * ## 处理方式
         *
         * - API 30+：需要「所有文件访问」，没法弹窗申请 →
         *   保持现状（设置页有「开启权限」按钮跳系统设置）
         * - API 29：直接弹系统权限框（WRITE/READ_EXTERNAL_STORAGE）
         * - API < 29：安装即授予，不用管
         *
         * 拿不到权限也不影响主流程 —— App 只是「卸载后 Key 不保留」而已。
         */
        requestStoragePermissionIfNeeded()

        /**
         * **新用户引导**（2026-11-04 加，为了便于分发）。
         *
         * 场景：把这个 APK 发给同学用。他们的手机上**没有任何 Key**
         * （key 存在每台设备自己的 `SharedPreferences`，`MODE_PRIVATE`，不随 APK 走），
         * 所以第一次打开必须先引导他们去注册 + 填自己的 key。
         *
         * 判据：`providerId` 还是预置默认值 **且** 该厂商的 key 为空
         *      → 说明从来没配过（老用户升级不会误触发）。
         */
        run {
            val p = LlmProviders.byId(settings.providerId)
            val noKey = settings.apiKeyFor(p.id).isBlank() && settings.apiKey.isBlank()
            state.needsSetup = noKey
            if (noKey) {
                state.tab = AppTab.Settings
                state.addLog(
                    "llm", "info",
                    "第一次使用：先去设置页填你自己的模型 Key（商汤/百炼都有免费额度，注册就能拿）",
                )
            }
        }

        // ── 刷课（M4.5）：页面到了对应域就发对应命令 ────────────
        shell.onPageReady = { url ->
        /**
         * **捕获 URL 变化里的 enc**（2026-11-06）。
         *
         * 用户在 App 内手动点课程时，学习通 302 到
         * `/mycourse/stu?courseid=…&enc=xxx` —— 那个 enc 是
         * **一次性会话令牌**，只在这一跳出现，过后就变。
         *
         * 抓到就缓存，下次同一门课直接复用，不用再手动点。
         */
        shell.onUrlObserved = { u ->
            if (u.contains("/mycourse/stu") && u.contains("enc=")) {
                val enc = Regex("[?&]enc=([a-fA-F0-9]{16,})").find(u)?.groupValues?.get(1) ?: ""
                val cid = Regex("[?&]courseid=(\\d+)").find(u)?.groupValues?.get(1) ?: ""
                if (enc.isNotEmpty() && cid.isNotEmpty()) {
                    val prev = settings.getCourseEnc(cid)
                    if (prev != enc) {
                        settings.setCourseEnc(cid, enc)
                        state.addLog("shuake", "info", "已学到课程 $cid 的 enc（以后自动进章节）")
                    }
                    // 到了章节页 → 直接读 DOM
                    if (state.showShuakeWeb) {
                        shell.sendCommand("readChaptersFromDom", "{}")
                    }
                }
            }
        }
            /**
             * **记录所有页面 URL**（2026-11-06 诊断）。
             *
             * 目的：抓"真实点击课程时用的 enc"。
             * 已知框架页给的 enc 会被服务端拒（「参数验证不通过」），
             * 而用户手动点课程时 URL 里带的 enc 是对的 ——
             * 那个 enc 只能从这里捕获。
             */
            if (url.contains("mycourse") || url.contains("enc=") || url.contains("antispider")) {
                state.addLog("shuake", "debug", "页面: $url")
            }
            /**
             * **等待章节页面的场景**（2026-11-06）。
             *
             * 点课程 → 导航到中间页 → 学习通跳到 `/mycourse/stu` →
             * 页面渲染完 → 这里发 `readChaptersFromDom` 读活的 DOM。
             *
             * ⚠️ 必须等页面**真的渲染完**再读，所以用 onPageReady
             *    （WebViewClient.onPageFinished 的回调）而不是立即读。
             */
            /**
             * **被反爬拦到验证页**（2026-11-06）。
             *
             * 实测：导航 `stucoursemiddle` **单次也会立刻**被重定向到
             * `antispiderShowVerify.ac`（0.2 秒内），跟请求频率无关 ——
             * 这个入口对 WebView 完全封死。
             *
             * 处理：告知用户需要手动过验证码，并提供「显示网页」让他自己点。
             * 过了之后会话会被信任，再试就能进章节。
             */
            /**
             * **手动点击课程 → 自动抓 enc**（2026-11-06 最终方案）。
             *
             * ## 为什么必须这样
             *
             * 实测结论（多轮验证）：
             *  - 自己拼参数 → 「参数验证不通过」（783 字节）
             *  - 框架页的 enc → 值是错的
             *  - 课程列表块 → 根本没有 enc 字段
             *  - 导航 stucoursemiddle → **必定**被重定向到反爬验证页
             *  - 切桌面 UA → 一样被拒
             *
             * **enc 只在真人点击课程时由学习通动态生成。**
             *
             * ## 方案
             *
             * 用户点「显示网页」→ 在 App 内 WebView 里自己点课程 →
             * 页面跳到 `/mycourse/stu?…&enc=xxx` → 这里截下 enc 并缓存 →
             * 之后同类请求直接复用。
             */
            run {
                val m = Regex("[?&]enc=([a-fA-F0-9]{16,})").find(url)
                val e = m?.groupValues?.get(1) ?: ""
                if (e.isNotEmpty()) {
                    val cid = Regex("[?&]courseid=(\\\\d+)").find(url)?.groupValues?.get(1) ?: ""
                    if (cid.isNotEmpty()) {
                        settings.setCourseEnc(cid, e)
                        state.addLog("shuake", "info", "已捕获课程 $cid 的真实 enc（下次自动复用）")
                    }
                }
            }
            if (url.contains("antispiderShowVerify")) {
                awaitingChapters = false
                /**
                 * **自动过验证码**（2026-11-06）。
                 *
                 * ## 实测结构（很简单）
                 *
                 * ```html
                 * <form action="/html/processVerify.ac">
                 *   <input type="hidden" name="app" value="0">
                 *   <input id="ucode" name="ucode" maxlength="4">   ← 4 位字母数字
                 *   <img id="ccc" src="/processVerifyPng.ac?t=随机" width="104" height="44">
                 *   <input type="submit" value="提交">
                 * </form>
                 * ```
                 *
                 * **无 canvas、无 SDK、无轨迹校验、无加密参数** —— 纯 OCR 就能过。
                 *
                 * ## 流程
                 *
                 * ```
                 * 验证页 → fetchVerifyCaptcha（取图 base64）
                 *        → 视觉模型识别 4 位字符
                 *        → submitVerifyCaptcha（填 ucode + 提交）
                 *        → 页面 302 回原页 → 继续拉章节
                 * ```
                 */
                state.shuake.phase = "过反爬验证"
                state.shuake.statusText = "学习通要求验证，正在自动识别…"
                state.addLog("shuake", "info", "遇到反爬验证，尝试自动识别验证码")
                autoSolveVerifyCaptcha(1)
            }
            val chapterPageReady = awaitingChapters && url.contains("/mycourse/stu")
            if (awaitingChapters) {
                state.addLog("shuake", "debug", "等待章节页，当前 URL: $url")
            }
            if (chapterPageReady) {
                awaitingChapters = false
                state.addLog("shuake", "info", "章节页已加载，读取章节列表")
                shell.sendCommand("readChaptersFromDom", "{}")
            } else when {
                // 课程域：拉课程列表 / 章节树
                url.contains("mooc2-ans.chaoxing.com") -> {
                    val sk = state.shuake
                    when {
                        /**
                         * **列表非空时也允许重新拉**（2026-12-16 修「刷新课程卡在正在切到课程域」）。
                         *
                         * 原来只在 `courses.isEmpty()` 时才发解析命令；课程列表态加了
                         * 「刷新课程」后，`onShuakeLoadCourses` 把 phase 置为「拉课程」
                         * 再导航过来，但这里因为列表非空**什么都不发**，
                         * 界面就一直停在「正在切到课程域…」。
                         */
                        sk.courses.isEmpty() || sk.phase == "拉课程" -> {
                            sk.phase = "拉课程"
                            sk.statusText = "正在拉课程列表…"
                            sk.loadProgress("正在解析课程列表…")
                            state.bgTaskProgress("正在解析课程列表…")
                            shell.sendCommand("shuakeCourses", "{}")
                        }

                        sk.chapters.isEmpty() && sk.selectedCourse != null -> {
                            val c = sk.selectedCourse
                            sk.phase = "拉章节"
                            sk.statusText = "正在拉《${c?.title ?: ""}》的章节…"
                            sk.loadProgress("正在拉《${c?.title ?: ""}》的章节…")
                            state.bgTaskProgress("正在拉《${c?.title ?: ""}》的章节…")
                            /**
                             * ⚠️ **改用「导航 + 读 DOM」，不用 fetch**（2026-11-06）。
                             *
                             * 之前用 `fetch()` 拉章节，两个死路：
                             *  1. **跨域**：`fetch("https://mooc1.chaoxing.com/visit/stucoursemiddle…")`
                             *     在 `mooc2-ans.chaoxing.com` 页面上跑 → 同源策略拦截
                             *     → `Failed to fetch`（实测）
                             *  2. **参数错**：自己拼 cpi/enc → 服务端 783 字节
                             *     `<p>参数验证不通过</p>`
                             *
                             * 现在的流程：
                             * ```
                             * ① loadUrl(课程中间页 href)   ← 浏览器导航，不受同源限制
                             * ② 学习通自己跳到 /mycourse/stu 并渲染章节 DOM
                             * ③ onPageReady 里发 readChaptersFromDom → 直接读活的 DOM
                             * ```
                             */
                            val href = c?.href ?: ""
                            if (href.isNotBlank()) {
                                awaitingChapters = true
                                shell.openUrl(href)
                            } else {
                                // 没有 href 才退回老的 fetch 方式
                                shell.sendCommand(
                                    "shuakeChapters",
                                    org.json.JSONObject()
                                        .put("courseId", c?.courseId ?: "")
                                        .put("clazzId", c?.clazzId ?: "")
                                        .put("cpi", c?.cpi ?: "")
                                        .toString(),
                                )
                            }
                        }
                    }
                }

                // 章节学习页（mooc1 域）：取章节验证码
                // ⚠️ 必须**等页面加载完**再发 —— 提前发会拿到 HTML 错误页（实测 contentType=text/html）
                url.contains("/mycourse/studentstudy") && state.shuake.phase == "等验证码" -> {
                    shell.sendCommand("shuakeCaptcha", "{}")
                }

                /**
                 * **反爬验证页：也从页面取图**（2026-11-12 修「9010 循环」）。
                 *
                 * WebView 被 302 到 `processVerify.ac / antispiderShowVerify.ac` 时，
                 * 校验码属于页面 img（processVerifyPng.ac）那套 session；
                 * `shuakeCaptcha` 现在会优先 canvas 读页面自身 img（码与会话一致），
                 * 所以在验证页上直接下发它即可 —— 弹窗图 = 页面图 = 服务端校验的码。
                 */
                (url.contains("processVerify") || url.contains("antispiderShowVerify")) &&
                    state.shuake.phase == "等验证码" -> {
                    shell.sendCommand("shuakeCaptcha", "{}")
                }

                /**
                 * **提交验证码后的收尾**（2026-11-05 修「提交验证码慢」）。
                 *
                 * 用户反馈：「提交验证码慢的问题」。
                 *
                 * 真正的 bug：`onShuakeLoadTasks` 把 phase 设成 `"过验证码"`，
                 * 但**没有任何地方消费这个 phase** ——
                 * 等待它的代码只认 `"等验证码"`，所以：
                 *   ① 状态永远卡在"正在提交章节验证码…"
                 *   ② 页面其实早就过了，但没人去拉任务列表
                 *   ③ 用户只能干等，看起来就是"很慢/卡住"
                 *
                 * 现在：页面回到 studentstudy 且 phase=过验证码 → 说明验证码已过，
                 * 立刻拉任务列表、切到"刷课中"。
                 */
                url.contains("/mycourse/studentstudy") && state.shuake.phase == "过验证码" -> {
                    val sk = state.shuake
                    sk.phase = "拉任务"
                    sk.statusText = "验证码已过，正在拉本节任务…"
                    // 拉任务只需要章节参数；验证码已过，传空即可
                    shell.sendCommand(
                        "shuakeTasks",
                        org.json.JSONObject()
                            .put("chapterId", sk.selectedChapter?.chapterId ?: "")
                            .put("verifyCode", "")
                            .toString(),
                    )
                }

                // 章节页加载完（拿到验证码之后）：若页面已经有 video → 直接设倍速
                url.contains("/mycourse/studentstudy") &&
                    state.shuake.phase != "等验证码" &&
                    state.shuake.phase != "过验证码" -> {
                    val sk = state.shuake
                    if (sk.videoCount == 0) {
                        shell.sendCommand(
                            "shuakeSetSpeed",
                            org.json.JSONObject().put("rate", sk.speed).toString(),
                        )
                    }
                }
            }
        }

        // 整卷采集完成后：推进队列 → 调模型生成答案草稿（M2.4）
        state.onPaperReady = {
            if (state.queueRunning) {
                // 队列模式：标记"已采集" → 推进到"作答中"（这一步会调 solve）
                queueRunner.markCollected()
            } else if (scanner?.isRunning() == true) {
                // 扫描模式：收结果 → 进下一份（2026-11-05）
                scanner?.step()
            } else if (::workRunner.isInitialized && workRunner.isBusy) {
                // 随课做题：测验整卷采集完成 → 先查限次/限时，再决定作答/跳过（FR-09c）
                onWorkPaperReady()
            } else if (state.solveRequested) {
                // 用户点了「让 AI 做」→ 接着调模型
                markSolveStage("整卷已采集，开始调模型")
                runSolve()
            }
        }

        // 服务端要求验证码时：去拉图片（网页侧取，因为要 cookie）
        state.onCaptchaNeeded = { fetchSubmitCaptcha() }

        // ── 队列（M4）───────────────────────────────────────────
        queueRunner = QueueRunner(
            state = state,
            minIntervalMs = { settings.minIntervalMs },
            openHomework = { ref -> shell.openTaskWork(ref) },
            collectPaper = { expected -> shell.collectPaper(expected) },
            solve = { runSolve() },
            submit = { submitCurrentDrafts() },
        )
        /** 队列正常结束/失败 → 取消作答看门狗，避免 3 分钟后误报。 */
        queueRunner.onFinished = { cancelSolveWatchdog() }
        state.onQueueNext = { queueRunner.step() }

        // ── 随课做题（FR-09c / R27）────────────────────────────────
        workRunner = top.xxtauto.app.shuake.ShuakeWorkRunner(
            actions = object : top.xxtauto.app.shuake.ShuakeWorkRunner.Actions {
                override fun doWorkEnabled(): Boolean = state.shuake.doWorkEnabled
                override fun advanceChapter() {
                    // 开关关 / 跳过 → 直接切下一章（复用现有自动推进）。
                    val chapters = state.shuake.chapters
                    val cur = state.shuake.selectedChapter?.chapterId
                    val idx = chapters.indexOfFirst { it.chapterId == cur }
                    /**
                     * **随课做题开着时，不跳过「已完成」章节**（2026-12-17 修）。
                     *
                     * 用户反馈：「之前刷过的课里面的题也给做了嗷，然后跟随刷课继续往后做」。
                     *
                     * 根因：章节推进只挑 `!finished`，视频刷完的章节直接被跳过 ——
                     * 挂在那些章节里的章节测验**永远没人去碰**，视频 100%、测验 0/15。
                     *
                     * 现在：开关打开 → 向后一律逐章走（含已完成），
                     * 注入脚本在已完成章节里会立刻 `docFinished()` 判完成 →
                     * 有未完成测验就上报随课做题，没有就直接切下一章。
                     * 开关关闭 → 保持旧行为（只推进未完成章节）。
                     */
                    val includeFinished = state.shuake.doWorkEnabled
                    val next = if (idx >= 0) {
                        val rest = chapters.drop(idx + 1)
                        if (includeFinished) rest.firstOrNull() else rest.firstOrNull { !it.finished }
                    } else null
                    if (next == null) {
                        state.addLog("shuake", "info", "随课做题：已是最后一章")
                        state.shuake.autoRunning = false
                    } else {
                        state.onShuakeAutoAdvance?.invoke(next)
                    }
                }
                override fun openWork(url: String, title: String) {
                    state.shuake.workNow = title.ifBlank { "章节测验" }
                    state.shuake.workProgress = "打开测验中…"
                    state.shuake.phase = "随课做题"
                    state.shuake.statusText = "正在做：${state.shuake.workNow}"
                    shell.openUrl(url)
                }
                override fun checkWorkState(): top.xxtauto.app.shuake.ShuakeWorkRunner.WorkState {
                    // 限时/限次由注入脚本 checkWorkState 结构上报；
                    // 还没拿到时按「不限」处理，避免误跳过正常测验。
                    return state.lastWorkState ?: top.xxtauto.app.shuake.ShuakeWorkRunner.WorkState()
                }
                override fun collectAndSolve() {
                    shell.collectPaper(state.paperTotal.takeIf { it > 0 })
                    state.shuake.workProgress = "采集中…"
                }
                override fun submit(isReal: Boolean) {
                    state.oneShotRealSubmit = isReal
                    submitCurrentDrafts()
                }
                /**
                 * **随课做题一律正式交分**（2026-12-17 定）。
                 *
                 * 用户要求「课程和题一起完成、学习通里要显示任务点已完成」——
                 * 章节测验只有真提交才会点亮任务点，暂存不交等于没做。
                 * 安全阀在 `decideSubmit()` 里：限时测验 / 只剩 1 次机会仍然不真交；
                 * 另外一道题都没答出来时（题干读不了）走 `onWorkSolveFinished` 的跳过分支，不交白卷。
                 */
                override fun submitForReal(): Boolean = true
                override fun backToShuake(sectionKey: String, skipped: Boolean) {
                    state.shuake.workNow = null
                    state.shuake.workProgress = null
                    if (skipped) {
                        // R27 §4.3.4：跳过时记进 workSkipped，UI 标黄「限时测验，留给你自己做」
                        state.shuake.workSkipped = state.shuake.workSkipped + sectionKey
                    } else {
                        state.shuake.workDone += 1
                    }
                    state.addLog("shuake", "info", "随课做题收尾：回到章节页，按 2x 继续刷课")
                    // 回章节页 + 恢复 2x 自动刷课（R27 §5：不要用 saved.rate 的极速档）。
                    reopenCurrentChapterAndResume()
                }
                override fun audit(title: String, count: Int, stuStatus: Int, real: Boolean) {
                    // 真提交审计沿用 FR-11：只记会交分的，暂存不记。
                    if (real) state.recordSubmitAudit(title, count, stuStatus, "随课做题")
                }
                override fun log(tag: String, level: String, msg: String) {
                    state.addLog(tag, level, msg)
                }
            },
        )
        state.onShuakeNeedWork = { tasks -> workRunner.onNeedWork(tasks) }
        /** 混淆字体认字：阻塞的是模型调用（几秒），必须离开主线程。 */
        state.onShuakeOcr = { image, chars -> Thread { ocrCxSecret(image, chars) }.start() }
        state.onDoWorkToggle = { on ->
            shell.sendCommand("shuakeSetDoWork", "{\"on\":$on}")
            if (!on) {
                // 关掉开关时若正在做题，复位 Runner，避免孤儿状态。
                workRunnerReset()
            }
        }
        // 作答完成 → 随课做题接管（决定提交/暂存/回刷课）；正常流程此钩子不做事。
        state.onSolveFinished = { onWorkSolveFinished() }

        // ── 扫描器（2026-11-05 新增）───────────────────────────
        /**
         * 用户需求：「一进 App 就扫描学习通，看哪些作业有空题」。
         *
         * 严格串行（并发会触发风控），每扫完一份立刻落盘（断点续扫）。
         */
        scanner = Scanner(
            state = state,
            scanner = state.scanner,
            store = ScanStore(applicationContext),
            paperCache = paperCache,
            openHomework = { ref -> shell.openTaskWork(ref) },
            jumpToAnswer = { shell.jumpToAnswerPage() },
            collectPaper = { expected -> shell.collectPaper(expected) },
            minIntervalMs = { settings.minIntervalMs },
        )
        state.scannerRunner = scanner
        /**
         * **采集完成 → 写题目缓存**（2026-11-13 加，用户要求「题目一般不变，存起来」）。
         * 下次同一份作业直接读缓存，跳过 20~60 秒的爬取 + 风控额度。
         */
        state.onPaperCollected = { workKey, title, questions ->
            paperCache.save(workKey, title, questions)
        }
        // 启动时把上次的扫描结果读回来（不用等用户点"开始扫描"才看到）
        scanner?.restore()

        /**
         * **冷启动缓存优先**（2026-11-27 提速）：先把上次的作业/课程列表
         * 恢复到界面（秒开），网络拉取在后台照常进行，新数据到了就覆盖。
         */
        val listCache = ListCache(this)
        /**
         * **换号登录 → 清旧号列表并自动重拉课程**（2026-12-16 加）。
         *
         * 用户反馈：「换完账号之前账号要刷的课程还在页面中，换账号不应该重新拉取课程吗？」
         * 课程/作业缓存原来不带账号标识，换号后旧号的课还在界面上。
         *
         * 这里比对 cookie 里的 `_uid` 与缓存记录的账号：不一致 → 清掉旧号的
         * 课程/作业（磁盘 + 内存），并晚 10 秒自动重拉课程（作业列表要先在同一个
         * WebView 里加载解析完，两个导航不能同时发）。
         *
         * 调用点：冷启动、网页登录成功（onAutoSession）、App 自绘登录页登录成功。
         */
        val onAccountMaybeSwitched: () -> Unit = {
            val uidNow = currentUid()
            val knownUid = listCache.cacheUid()
            /**
             * **放宽判定**（2026-12-16 改，修「换号后旧号课程还在」）。
             *
             * 旧条件要求 `knownUid` 非空 —— 但缓存写入时若读不到 `_uid`
             * （`currentUid()` 返回空，登录早期常见），缓存归属就是空串，
             * 之后换到任何账号都判定不了「换了」，旧列表一直留着。
             * 现在：当前账号读得到、且与记录不一致（含「记录为空但有数据」）就清。
             */
            val switched = uidNow.isNotBlank() && uidNow != knownUid &&
                (knownUid.isNotBlank() || state.shuake.courses.isNotEmpty() || state.homeworks.isNotEmpty())
            if (switched) {
                listCache.clearAccountData()
                state.homeworks = emptyList()
                with(state.shuake) {
                    courses = emptyList()
                    chapters = emptyList()
                    tasks = emptyList()
                    selectedCourse = null
                    selectedChapter = null
                    pointsDone = 0
                    pointsTotal = 0
                    phase = "空闲"
                    statusText = ""
                }
                state.addLog("shuake", "info", "检测到换了账号，已清掉旧号的课程/作业，10 秒后自动重新拉取课程")
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (state.loggedIn && state.shuake.courses.isEmpty() && state.shuake.phase != "拉课程") {
                        loadShuakeCourses()
                    }
                }, 10_000L)
            }
            if (uidNow.isNotBlank()) listCache.saveCacheUid(uidNow)
            if (!switched) {
                state.addLog("shuake", "info", "账号核对：当前 uid=${uidNow.ifBlank { "（未读到）" }}，缓存归属=${knownUid.ifBlank { "（无记录）" }}，无需重拉")
            }
        }
        onAccountMaybeSwitched()
        // 失效作业名单持久化（2026-12-07 #23）：冷启动回填，判定失效即落盘
        val expiredStore = ExpiredStore(applicationContext)
        state.loadExpired(expiredStore.all())
        state.onWorkExpired = { hw ->
            expiredStore.add(AppState.expiredKeyOf(hw.title, hw.course), hw.title, hw.course)
        }
        /**
         * **读盘恢复前先验账号归属**（2026-12-16 加）。
         *
         * 原来这里是直接 `listCache.loadHomeworks()` / `loadCourses()`：
         * 只要换号检测漏了一次（读不到 `_uid`、网页登录没走 App 回调、
         * 进程被杀后恢复……），A 账号的课程就会原样摆到 B 账号的刷课页上。
         * 现在多一道判据：缓存归属 != 当前账号 → 当作没有缓存（并顺手清掉）。
         *
         * ⚠️ 冷启动那一刻 `currentUid()` 常常读不到（WebView 还没起）——
         * 实测日志出现过「当前 uid=（未读到）」。所以这里**先等它可读**（最多 3 秒），
         * 读不到就这一轮不显示缓存也不删（免得每次启动都把好缓存清掉），
         * 只有「读得到且不是本人」才动手清。
         */
        val cacheHandler = android.os.Handler(android.os.Looper.getMainLooper())
        fun restoreCacheFromDisk(attempt: Int = 0) {
            val uidNow = currentUid()
            val owner = listCache.cacheUid()
            if (uidNow.isBlank() && attempt < 10) {
                cacheHandler.postDelayed({ restoreCacheFromDisk(attempt + 1) }, 300L)
                return
            }
            if (uidNow.isBlank()) {
                state.addLog("shuake", "info", "读不到当前账号 uid，这一轮不恢复缓存（避免显示别人的课程）")
                return
            }
            if (owner.isNotBlank() && owner != uidNow) {
                listCache.clearAccountData()
                state.addLog(
                    "shuake", "info",
                    "缓存归属与当前账号不一致（当前=$uidNow，缓存=$owner），已丢弃旧缓存",
                )
                return
            }
            if (owner.isBlank()) {
                // 旧版本留下的缓存没有归属记录：无法确认是谁的，同样不信
                listCache.clearAccountData()
                return
            }
            listCache.loadHomeworks()?.takeIf { it.isNotEmpty() }?.let { cached ->
                val visible = cached.filterNot { h ->
                    expiredStore.isExpired(AppState.expiredKeyOf(h.title, h.course))
                }
                state.homeworks = visible
                state.addLog("worklist", "info", "缓存优先：先显示上次 ${visible.size} 项作业，后台刷新中")
            }
            listCache.loadCourses()?.takeIf { it.isNotEmpty() }?.let {
                state.shuake.courses = it
                state.shuake.phase = "选课程"
                state.shuake.statusText = "缓存 ${it.size} 门课 · 点「拉取我的课程」可刷新"
            }
        }
        restoreCacheFromDisk()
        state.onHomeworksPersist = { listCache.saveHomeworks(it); listCache.saveCacheUid(currentUid()) }
        state.onCoursesPersist = { listCache.saveCourses(it); listCache.saveCacheUid(currentUid()) }
        /**
         * **退出登录 = 账号结束**（2026-12-16 加）。
         *
         * 只清 cookie 不够：内存里的课程/作业、磁盘缓存、归档偏好全都还是上一个号的，
         * 新号登录后界面就直接把这些数据当成"自己的"显示出来（用户实测到的现象）。
         * 这里一次性清干净，下次进刷课页只能重新拉。
         */
        state.onAccountReset = {
            runCatching {
                listCache.clearAccountData()
                listCache.saveCacheUid("")
            }
            state.homeworks = emptyList()
            state.shuake.courses = emptyList()
            state.shuake.noBrushCourseIds = emptySet()
            state.shuake.doneCourseIds = emptySet()
            state.shuake.doneReturnCourseIds = emptySet()
            // 空课名单也是按课程（=按账号）记的，换号必须一起清，否则新号的同名课会被误隐藏
            runCatching { settings.emptyCourseIds = emptySet() }
            state.emptyCourseIds = emptySet()
            state.shuake.phase = "空闲"
            state.shuake.statusText = ""
            state.addLog("shuake", "info", "已退出登录：课程/作业缓存与内存列表已清空，换号后需重新拉取")
        }

        /**
         * **课程级归档偏好回填**（2026-12-01 加，需求二 / 需求三）。
         *
         * 用户自己标的「不用刷」+ App 判定的「已刷完」都是**设置**，
         * 跟课程缓存同源存进 ListCache；冷启动回填后，
         * 从缓存恢复出来的课程列表立刻就能分对区，不用等网络拉取。
         */
        listCache.loadCourseArchive()?.let { p ->
            state.shuake.noBrushCourseIds = p.noBrushCourseIds
            state.shuake.doneCourseIds = p.doneCourseIds
            state.shuake.doneReturnCourseIds = p.doneReturnCourseIds
            state.shuake.longPressHintSeen = p.hintSeen
        }
        /** 四个字段整包回写，避免半新半旧的状态。 */
        val saveShuakeArchive = {
            listCache.saveCourseArchive(
                CourseArchivePrefs(
                    noBrushCourseIds = state.shuake.noBrushCourseIds,
                    doneCourseIds = state.shuake.doneCourseIds,
                    doneReturnCourseIds = state.shuake.doneReturnCourseIds,
                    hintSeen = state.shuake.longPressHintSeen,
                ),
            )
        }
        /**
         * **章节拉到且全部完成 → 自动归档**（2026-12-01 加，需求二）。
         *
         * 三道"不要归档"的闸门，宁可留在主线也不误归档：
         *  - 用户手动标了「不用刷」→ 已经归到人工那条，不再叠一个「已刷完」
         *  - 用户手动移回过 → 用户明确要留在列表里，App 不再自作主张
         *  - 已经在名单里 → 幂等
         */
        state.onMarkCourseDone = { courseId, chapterCount ->
            runOnUiThread {
                val sk = state.shuake
                if (courseId in sk.noBrushCourseIds ||
                    courseId in sk.doneReturnCourseIds ||
                    courseId in sk.doneCourseIds
                ) {
                    return@runOnUiThread
                }
                sk.doneCourseIds = sk.doneCourseIds + courseId
                state.addLog(
                    "shuake", "info",
                    "《${sk.selectedCourse?.title ?: courseId}》${chapterCount} 个章节全部完成，已移入「已刷完」",
                )
                saveShuakeArchive()
            }
        }

        /**
         * **归档自愈**（2026-12-22 加）：重新拉章节发现已归档课程还有待完成 →
         * 摘掉「已刷完」放回主线并落盘（防止服务端回退后课程被藏在归档区里）。
         */
        state.onUnmarkCourseDone = { courseId, openCount ->
            runOnUiThread {
                val sk = state.shuake
                if (courseId in sk.doneCourseIds) {
                    sk.doneCourseIds = sk.doneCourseIds - courseId
                    state.addLog(
                        "shuake", "info",
                        "《${sk.selectedCourse?.title ?: courseId}》还有 $openCount 个章节未完成，已从「已刷完」移回待刷",
                    )
                    saveShuakeArchive()
                }
            }
        }

        /** 注册调试广播入口（只在 debug 构建生效）。 */
        registerDebugReceiver()

        /**
         * 把题目缓存里的选项打出来（2026-11-29 诊断「选项只显示 A. B. 没内容」）。
         * 缓存存的是采集时的原样 —— 这里最权威。
         */
        state.dumpCachedOptions(paperCache)

        // 页面变化时推进队列（详情页 → 答题页 → 采集）
        state.onPageProbed = {
            /**
             * 扫描模式优先（2026-11-05）：
             * 扫描器自己会按 详情页→答题页→采集 推进，这里只要把页面变化告诉它。
             */
            if (scanner?.isRunning() == true) {
                scanner?.step()
            } else if (state.queueRunning) {
                queueRunner.step()
            } else if (::workRunner.isInitialized && workRunner.isBusy) {
                // 随课做题：打开测验后，详情页先跳答题页，答题页再采集（FR-09c）
                when (state.pageKind) {
                    "homework-detail" -> shell.jumpToAnswerPage()
                    "homework-answer", "quiz-answer" -> {
                        if (state.paperQuestions.isEmpty()) {
                            shell.collectPaper(state.paperTotal.takeIf { it > 0 })
                        }
                    }
                    else -> Unit
                }
            } else if (state.pageKind == "homework-answer" && state.paperQuestions.isEmpty()) {
                // 到了答题页 → 自动采集整卷（这样总览页立刻显示"几题能自动做"）
                // ⚠️ 只采集、**不调模型** —— 调模型必须用户明确点「让 AI 做」（省 token）
                val expected = state.paperTotal.takeIf { it > 0 }
                shell.collectPaper(expected)
            }
        }

        // 提交完成（含失败）→ 队列模式下推进到下一阶段
        state.onSubmitDone = {
            // 收到回调 → 撤掉看门狗（否则 60 秒后它会误报超时）
            submitWatchdog?.cancel()
            submitWatchdog = null
            // 随课做题：本轮测验提交完成 → 记审计、回章节页继续刷（FR-09c）
            val workBusy = ::workRunner.isInitialized && workRunner.isBusy
            if (workBusy) {
                workRunner.settle(
                    skipped = false,
                    title = state.shuake.workNow ?: "章节测验",
                    count = state.paperQuestions.size,
                    stuStatus = state.lastStuStatus,
                    real = workSubmitWasReal,
                )
            }
            if (state.queueRunning) {
                queueRunner.step()
            }
            /**
             * **提交完成后刷新作业列表**（2026-11-05 修「显示不更新」）。
             *
             * 用户反馈：「为什么做过你这个显示不更新？」
             *
             * 根因：提交成功后学习通里那份作业的状态已经变了（未提交 → 待批阅），
             * 但 `homeworks` 还是提交之前拉的那份 —— 界面自然不更新。
             * 原来这里**只推进队列，完全没重拉列表**。
             *
             * 现在：延迟 1.5 秒重拉（给学习通一点时间落库，立刻拉可能还是旧状态）。
             * ⚠️ 队列模式不自动刷：每份都要过闸门，中途刷列表会打断采集的页面状态。
             */
            if (!state.queueRunning && !workBusy) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (state.scanner.running) {
                        state.addLog("worklist", "info", "扫描中，暂不自动刷新列表")
                    } else {
                        state.addLog("worklist", "info", "提交完成，正在刷新作业列表…")
                        shell.openWorklist()
                    }
                }, 1500L)
            }
        }

        // 冷启动自动判定为已登录时：直接落在「总览」页并拉一次作业列表
        state.onAutoSession = {
            /**
             * ⚠️ **新用户不要跳总览**（2026-11-04 修）。
             *
             * 这个回调在"冷启动时检测到已有登录态"时触发，会把 tab 强制设成 Overview ——
             * 于是前面 `needsSetup` 设的「去设置页配 Key」被覆盖掉了，
             * 新用户（同学的干净安装）看到的是总览页，根本不知道要先配 Key。
             *
             * 这里保留设置页：只要还没配 Key，就停在设置页。
             */
            if (!state.needsSetup) {
                state.tab = AppTab.Overview
            }
            /**
             * **冷启动补一次课程域 cookie**（2026-11-07 加）。
             *
             * 存量用户升级到 3.0.0 后**不用重新登录**：WebView 里身份还在
             * （只是当初按 host-only 写的，`mooc2-ans` 拿不到），
             * 这里读出来重新以 domain cookie 形式写一遍即可。
             *
             * 放在 openWorklist 之前：此时 WebView 刚加载完 home 页，
             * CookieManager 里已经有完整的 `chaoxing.com` cookie 串。
             */
            val migrated = loginClient.migrateWebViewCookiesToCourseDomain()
            if (migrated > 0) {
                state.addLog(
                    "shuake", "info",
                    "启动时已把 ${Redact.countOnly("cookie", migrated)} 迁移到课程域（刷课可直接用）",
                )
            }
            /**
             * **换号登录 → 清旧号列表并自动重拉课程**（2026-12-16 加）。
             *
             * 用户反馈：「换完账号之前账号要刷的课程还在页面中，换账号不应该重新拉取课程吗？」
             * 退出登录按钮不一定被用到（会话失效 → 网页登录页直接换号），
             * 所以在「检测到会话」这个所有登录路径都会经过的回调里比对账号：
             * cookie 里的 `_uid` 与缓存记录不一致 → 清旧号课程/作业，并自动重拉。
             */
            onAccountMaybeSwitched()
            /**
             * 已在列表页（冷启动直达）或列表已有数据（缓存恢复）时不重复导航，
             * 省一次整页加载；否则照常拉一次。
             */
            if (!state.currentUrl.contains("stu-work") && state.homeworks.isEmpty()) {
                shell.openWorklist()
            }
            /**
             * **启动即扫**（2026-11-05 需求）。
             *
             * 用户原话：「那这个能不能提前跑呢？」
             * 冷启动检测到已登录 → 拉完作业列表后**自动开始扫描**。
             *
             * 延迟 2.5 秒：等作业列表解析完（`openWorklist` 是异步的，
             * 立刻扫会拿到空列表）。宁可多等一会儿，也不要扫了个空。
             */
            if (settings.scanOnStart && state.apiKeyConfigured) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    /**
                     * 必须等**本次启动真正拉到新列表**（worklistLoadedAt>0）再扫：
                     * 缓存恢复的旧列表 enc_task 可能已过期，拿它开作业会失败。
                     */
                    if (state.homeworks.isNotEmpty() && state.worklistLoadedAt > 0 &&
                        scanner?.isRunning() != true
                    ) {
                        state.addLog("scan", "info", "启动即扫：自动开始扫描作业")
                        scanner?.start()
                    }
                }, 2500)
            }
        }

        /**
         * **空章节自动跳下一节**（2026-11-08 加）。
         *
         * 由 `onShuakeTasks` 在 `empty=true` 时触发：空章节已从列表剔除，
         * 这里点一次「下一节」让自动刷课继续跑，不让用户卡住。
         */
        state.onSkipEmptyChapter = {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                shell.sendCommand("shuakeNext", "{}")
                state.addLog("shuake", "info", "已自动点下一节（跳过空章节）")
            }, 600L)
        }

        /**
         * **播完宿主切下一章**（2026-11-11 加，配合 `shuakeNeedNext` / `shuakeNext ok=false` 上报）。
         *
         * ## 为什么需要
         *
         * NATIVE 注入页只有任务卡本体，没有外层章节导航 ——
         * 页面脚本 `clickNext()` 永远点不到「下一节」，播完就停（实测：
         * 「这一节播完了，但页面上找不到『下一节』——自动刷课已停止」）。
         *
         * 宿主在自己维护的章节列表里选下一章，**与手点章节走同一条状态路径**
         * （selectedChapter → inStudyPage → 打开任务卡），打开用同样的
         * NATIVE/NAVIGATE 自适应（见 [openCurrentChapterCardsForAuto]）。
         * ⚠️ 仍是页面级操作（真实打开下一章），不伪造进度上报（铁律 5）。
         */
        state.onShuakeAutoAdvance = { next ->
            state.shuake.selectedChapter = next
            state.shuake.captchaInput = ""
            state.shuake.inStudyPage = true
            state.shuake.phase = "等验证码"
            state.shuake.statusText = "自动切到「${next.title}」"
            state.addLog("shuake", "info", "宿主切章 → 打开「${next.title}」任务卡")
            shell.resetTaskCardsInjected()
            state.shuake.captchaPromptVisible = false
            /**
             * ⚠️ **切章也要保证轮询在跑**（2026-12-01 修）。
             * 自动推进这条路径不经过「选章节」入口，轮询可能已经停了。
             */
            startShuakePolling()
            openCurrentChapterCardsForAuto()
        }

        /**
         * **拿到任务后导航到任务卡页**（2026-11-07 加，刷课关键一步）。
         *
         * 之前只 fetch HTML 拿数据，页面没渲染 → `video` 恒为 0 → 倍速无效。
         * 现在真导航过去，让学习通 JS 渲染出 `<video>`，之后倍速/播放/下一节才有对象。
         *
         * 延迟 400ms：等宿主把任务清单渲染完，再跳页，避免 UI 闪一下。
         */
        state.onOpenTaskCards = onOpen@{
            /**
             * ⚠️ **方案 A 已注入过就不再导航**（2026-11-09 加）。
             *
             * 注入路线里，是「先抓 HTML → 注入渲染 → 送解析任务」，
             * 解析出任务后 `onShuakeTasks` 会回调这里 ——
             * 如果这时再 `openTaskCards` 导航，会**把刚注入好的页面覆盖掉**，
             * 而且那次导航又会撞反爬。
             *
             * 所以用 `taskCardsInjected` 标记：注入成功过就跳过导航。
             */
            if (shell.taskCardsInjected) {
                state.addLog(
                    "shuake", "info",
                    "任务卡已通过原生注入渲染，跳过二次导航",
                )
                return@onOpen
            }
            val c = state.shuake.selectedCourse
            val ch = state.shuake.selectedChapter
            if (c != null && ch != null) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    shell.openTaskCards(
                        courseId = c.courseId,
                        clazzId = c.clazzId,
                        cpi = c.cpi,
                        chapterId = ch.chapterId,
                    )
                }, 400L)
            }
        }

        /**
         * **图书阅读任务点（`type=read`）→ 宿主打开阅读器**（4.3.10，2026-12-18 加）。
         *
         * 页面里的「去阅读」是 `window.open`，WebView 没开多窗口 → 点了没反应
         * （真机 CDP 实测：URL、正文、窗口数全无变化）。注入脚本已经拼好
         * `/mooc-ans/course/<bookId>.html?_from_=…`（302 到 `/mooc-ans/zt/<bookId>.html`），
         * 这里直接导航过去 —— 和用户亲手点「去阅读」等价。
         */
        state.onOpenRead = { url ->
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                shell.openReadPage(url)
            }, 300L)
        }

        /**
         * **阅读器本轮翻阅结束 → 回刷课页核对任务点**（满 10 分钟触发一次）。
         *
         * 复用「跳下一节」那条返回路径：先重置注入标记再打开当前章节任务卡，
         * 这样 `.ans-job-finished` 会被重新解析，任务点是否变绿一眼能看到。
         */
        state.onBackToShuake = back@{
            val c = state.shuake.selectedCourse ?: return@back
            val ch = state.shuake.selectedChapter ?: return@back
            state.addLog("shuake", "info", "图书阅读：回到本章任务卡核对进度")
            shell.resetTaskCardsInjected()
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                shell.openTaskCards(
                    courseId = c.courseId,
                    clazzId = c.clazzId,
                    cpi = c.cpi,
                    chapterId = ch.chapterId,
                )
            }, 300L)
        }

        /**
         * **课程列表拉完 → 后台预检空课**（2026-11-07 加，问题①）。
         *
         * 用户原话：「没有课程的给个判断给踢掉，有的留下」。
         *
         * ## 做法
         *
         * 串行逐门打原生 `studentcourse`（带 WebView cookie），判断有没有章节：
         *  - 有 `toOld(...)` 或 `chapter_item` → 通过，留在列表
         *  - `nodata` / `0/0 任务点` → 记进 `emptyCourseIds` 并**立即从列表移除**
         *
         * ## 为什么走原生而不是 WebView
         *
         * WebView 导航 `stucoursemiddle` 会在 0.2 秒内被重定向到
         * `antispiderShowVerify.ac`（反爬验证页）；而原生纯 HTTP GET
         * `studentcourse` 不是导航，不触发那套风控 —— Python 直连实测连发多门全 200。
         *
         * ## 限速
         *
         * 每门之间 1200ms。结果落盘（`emptyCourseIds`），下次拉取直接过滤，**只跑一次**。
         */
        state.onCoursesLoadedForProbe = probe@{ list ->
            if (state.shuake.probeBusy) return@probe
            val todo = list.filter { it.courseId !in state.emptyCourseIds }
            if (todo.isEmpty()) return@probe
            state.shuake.probeBusy = true
            state.shuake.probeTotal = todo.size
            state.shuake.probeDone = 0
            state.shuake.probePassedIds = emptySet()
            state.addLog("shuake", "info", "开始预检 ${todo.size} 门课（间隔 ~1.5s±40% 抖动，空课自动隐藏）")

            Thread {
                var passed = emptySet<String>()
                var emptyCount = 0
                for ((idx, c) in todo.withIndex()) {
                    runOnUiThread {
                        state.shuake.probeCurrentTitle = c.title
                        state.shuake.probeDone = idx
                    }
                    try {
                        val enc = state.shuake.courseEnc ?: ""
                        val url =
                            "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/studentcourse" +
                                "?courseid=${c.courseId}&clazzid=${c.clazzId}" +
                                "&cpi=${c.cpi}&enc=${enc.ifBlank { "39e3d5ca101eba1f309f4c57471ef8f8" }}&ut=s"
                        val r = top.xxtauto.app.net.SimpleHttp
                            .fetchPageWithWebViewCookies(url = url, paceGapMs = 1_500L)
                        val html = r.body.toString(Charsets.UTF_8)
                        /**
                         * ## 判定顺序很关键（2026-11-07 实测修正）
                         *
                         * 第一版把 `hasChapter` 放在最前，结果**空课全被判成有章节**：
                         * 空课页面里的 CSS 样式表同样含 `chapter_item` 字样
                         * （`.chapter_item{cursor:pointer}`），正则一匹配就误判。
                         *
                         * 实测对照（Python 直连）：
                         * | 课程 | 字节 | `toOld(` 出现次数 | `nodata` |
                         * |---|---|---|---|
                         * | 有章节（Linux操作系统） | 44871 | 10+ | 无 |
                         * | 空课（某门无内容课） | **16566** | **0** | 有 |
                         *
                         * ⇒ **先判 `nodata` / `0/0` 空课标记，再判章节**。
                         */
                        val isNoData =
                            Regex("class=\"[^\"]*nodata").containsMatchIn(html) ||
                                Regex("已完成任务点[：:]\\s*<span[^>]*>\\s*0\\s*</span>\\s*/\\s*0")
                                    .containsMatchIn(html)
                        /**
                         * 真章节的判据：`toOld(courseid, chapterId, ...)` **实调用**。
                         * ⚠️ 不用 `chapter_item` —— 它在 CSS 里也出现（会误判）。
                         */
                        val hasChapter =
                            Regex("toOld\\s*\\(\\s*'?\\d+").containsMatchIn(html)
                        /**
                         * ⚠️ **反爬/异常页一律不能判空课**（2026-11-10 修「有视频课拉不到」）。
                         *
                         * 用户反馈：「有些时候明明有视频课，但是就是拉不到」。
                         *
                         * 根因：预检逐门打 `studentcourse` 时，若某门课这次返回的是
                         * **反爬页/提交失败页**（不是真实章节树），页面里可能恰好带
                         * `nodata`/`0/0` 字样 → 被当成空课写进 `emptyCourseIds`
                         * → **永久隐藏**，用户再也看不到那门有视频的课。
                         *
                         * 修法：只要响应带反爬/异常标记，就走"判不准先保留"分支，
                         * 绝不写黑名单。宁可多留一门，也不能误杀。
                         */
                        val isBadPage =
                            html.contains("antispiderShowVerify") ||
                                html.contains("processVerify.ac") ||
                                html.contains("提交失败") ||
                                html.contains("参数验证不通过") ||
                                (html.contains("验证码") && html.length < 8000) ||
                                html.length < 2000
                        when {
                            isBadPage -> {
                                passed = passed + c.courseId
                                state.addLog(
                                    "shuake", "info",
                                    "预检《${c.title}》拿到反爬/异常页（${html.length}字节），保留不隐藏",
                                )
                            }
                            isNoData -> {
                                emptyCount++
                                state.addLog("shuake", "info", "预检《${c.title}》空课，已隐藏")
                                runOnUiThread {
                                    state.emptyCourseIds = state.emptyCourseIds + c.courseId
                                    state.onMarkCourseEmpty?.invoke(c.courseId)
                                }
                            }
                            hasChapter -> {
                                passed = passed + c.courseId
                                state.addLog("shuake", "debug", "预检《${c.title}》有章节 ✓")
                            }
                            else -> {
                                // 判不准就不动它 —— 宁可留着让用户点，也不误杀
                                passed = passed + c.courseId
                                state.addLog(
                                    "shuake", "debug",
                                    "预检《${c.title}》判不准（${html.length}字节），先保留",
                                )
                            }
                        }
                    } catch (e: Exception) {
                        passed = passed + c.courseId
                        state.addLog("shuake", "warn", "预检《${c.title}》异常，先保留")
                    }
                    // 间隔改由 RateGate 抖动控制（~1.5s ± 40%，2026-11-10），不再固定 sleep
                    // —— 固定间隔本身就是机器人特征。
                }
                runOnUiThread {
                    state.shuake.probeBusy = false
                    state.shuake.probeDone = todo.size
                    state.shuake.probeCurrentTitle = ""
                    state.shuake.probePassedIds = passed
                    state.addLog(
                        "shuake", "info",
                        "预检完成：有章节 ${passed.size} 门 / 空课 $emptyCount 门",
                    )
                    // 预检期间被标记为空课的，从当前列表里摘掉
                    val keep = state.shuake.courses.filter {
                        it.courseId in passed || it.courseId !in state.emptyCourseIds
                    }
                    state.shuake.courses = keep
                    state.shuake.statusText =
                        "共 ${keep.size} 门课（已剔除 $emptyCount 门空课），选一门开始"
                    /**
                     * **预检结束才弹完成窗**（2026-11-07 修数字不一致）。
                     *
                     * 弹窗里的数字必须是**最终值**，否则用户看到"共 52 门"
                     * 而列表只有 24 门，会以为漏了。
                     */
                    state.bgTaskFinish(
                        "课程预检完成",
                        "共 ${keep.size} 门课程有章节可刷。" +
                            if (emptyCount > 0) "\n已自动剔除 $emptyCount 门没有章节的课。" else "",
                    )
                }
            }.apply { isDaemon = true }.start()
        }

        // 调试用：允许用 adb 直接把壳导航到指定页面，便于自动化取证（M0）
        //   adb shell am start -n top.xxtauto.app.debug/top.xxtauto.app.MainActivity -d "https://..."
        intent?.data?.toString()?.takeIf { it.isNotBlank() }?.let { startUrl ->
            state.addLog("shell", "info", "按 Intent 打开：$startUrl")
            shell.openUrl(startUrl)
        }

        /**
         * 作业列表加载完 → 探测每份作业「交完还能不能改」（2026-11-04）。
         *
         * 用户需求：「这个可不可以修改答案能不能也显示到每个作业上面，到时候我能知道
         * 要不要让ai全权负责，他写得不好就算我交了也有挽回的余地」。
         *
         * ⚠️ **代价**：每份作业一个请求（38 份 = 38 个）。所以：
         *  - 只探测**用户可能动手的**（跳过已完成的 —— 已完成的本来也改不了）；
         *  - 注入脚本内部并发 4，逐份上报，界面一件件亮。
         */
        state.onWorklistLoaded = {
            val refs = state.homeworks.mapNotNull { h ->
                val r = h.ref ?: return@mapNotNull null
                // ⚠️ **全部都探**（2026-11-04 改）：之前跳过「已完成」是为了省请求，
                //    但**恰恰是已交过的作业，用户才最需要知道能不能改** ——
                //    「交错了还有没有挽回余地」问的就是它们。
                //    38 份 × 并发4 ≈ 1.5 秒，可以接受。
                org.json.JSONObject()
                    .put("taskrefId", r.taskrefId)
                    .put("courseId", r.courseId)
                    .put("clazzId", r.clazzId)
                    .put("userId", r.userId)
                    .put("encTask", r.encTask)
                    .put("vx", r.vx)
            }
            if (refs.isNotEmpty()) {
            state.addLog("worklist", "info", "开始探测 ${refs.size} 份作业的「交完能否修改」")
            shell.sendCommand(
                "probeModifiable",
                org.json.JSONObject()
                    .put("refs", org.json.JSONArray(refs.toString()))
                    .put("cpi", state.homeworks.firstNotNullOfOrNull { it.ref?.cpi } ?: "414308353")
                    .toString(),
            )
            }
        }

        /**
         * 系统返回键。
         *
         * ⚠️ **2026-11-04 改**：删掉「学习通」分页后，返回键不该再"跳回网页页"
         * （用户看不到网页了）。现在的行为：
         *  1. 不在「总览」→ 回总览（这是主页面）
         *  2. 在总览 → 退出 App
         *
         * **不再拦截 WebView 的 goBack** —— 那会把隐藏页面导航到别处，
         * 导致下一次采集拿到的不是答题页（隐蔽 bug）。
         */
        onBackPressedDispatcher.addCallback(this) {
            if (state.tab != AppTab.Overview) {
                state.tab = AppTab.Overview
                return@addCallback
            }
            isEnabled = false
            onBackPressedDispatcher.onBackPressed()
        }

        setContent {
            XxtTheme {
                AppRoot(
                    shell = shell,
                    state = state,
                    settings = settings,
                    onLogin = { username, password, captcha ->
                        // 铁律 4：password 只在本次调用链里传递，不落任何字段、不进任何日志
                        state.loginBusy = true
                        state.loginError = null
                        state.addLog("login", "info", "开始登录（账号与密码均不进日志）")
                        loginClient.loginAsync(username, password, captcha) { result ->
                            state.loginBusy = false
                            when (result) {
                                is LoginResult.Success -> {
                                    val n = loginClient.exportCookiesToWebView()
                                    state.loggedIn = true
                                    state.needCaptcha = false
                                    state.captchaBytes = null
                                    state.webFallbackReason = null
                                    state.addLog(
                                        "login",
                                        "info",
                                        "登录成功，会话已交给 WebView（" +
                                            Redact.countOnly("cookie", n) + "）",
                                    )
                                    /**
                                     * ⚠️ **先盖住原生界面，再让 WebView 静默拉列表**（2026-11-07 修）。
                                     *
                                     * ## 原来的 bug（用户反馈）
                                     *
                                     * 「我们 app 登录的时候还是会跳转到学习通页面几秒钟再回到我们软件，
                                     *   观感很不好」。
                                     *
                                     * 原因：原来是
                                     * ```kotlin
                                     * state.showWebLogin = false
                                     * shell.openWorklist()          // ← 立刻 loadUrl
                                     * ```
                                     * `showWebLogin = false` 只是**改了状态**，Compose 的重新布局是
                                     * **下一帧**才发生的；而 `openWorklist()` 是同步 `loadUrl`，
                                     * 于是这中间 WebView 仍处于 VISIBLE（网页登录模式没有遮罩）
                                     * → 用户看到它去加载学习通作业页 → 几秒后才被原生界面盖住。
                                     *
                                     * ## 修法
                                     *
                                     * 先置 `showWebLogin = false` 让重组发生，**延迟 150ms** 再 loadUrl。
                                     * 此时 WebView 已经 INVISIBLE（不可见但仍在跑 JS，见 AppRoot 的说明），
                                     * 页面加载完全在后台完成，用户看不到任何跳转。
                                     *
                                     * ⚠️ 不能用 GONE：GONE 的 WebView 不执行 JS，采集会彻底失败。
                                     *    这里要的是"不可见但运行"，正好是 INVISIBLE 的语义。
                                     */
                                    state.showWebLogin = false
                                    // 自绘登录页登录成功同样要走换号检测（2026-12-16）
                                    onAccountMaybeSwitched()
                                    android.os.Handler(android.os.Looper.getMainLooper())
                                        .postDelayed({
                                            shell.openWorklist()
                                        }, 150L)
                                    state.tab = AppTab.Overview
                                    /**
                                     * ⚠️ **还没配模型 Key 就直接去设置页**（2026-11-04 加）。
                                     * 否则用户登录完看到总览，点「✨ 让 AI 做」才发现不能用 ——
                                     * 体验断在这里。已配过就不打扰。
                                     */
                                    if (settings.apiKey.isBlank() &&
                                        settings.providerId != "doubao-local"
                                    ) {
                                        state.tab = AppTab.Settings
                                        state.addLog(
                                            "login",
                                            "info",
                                            "还没配模型 Key，先带你去设置页（商汤日日新有免费额度）",
                                        )
                                    }
                                }

                                is LoginResult.NeedCaptcha -> {
                                    state.needCaptcha = true
                                    state.captchaBytes = result.image
                                    state.loginError = result.message
                                    state.addLog(
                                        "login", "warn",
                                        "服务端要求验证码：" + Redact.of(result.message),
                                    )
                                }

                                is LoginResult.NeedWebFallback -> {
                                    state.webFallbackReason = result.reason
                                    state.loginError = null
                                    state.addLog(
                                        "login", "warn",
                                        "自绘登录不可用，自动改用网页登录：" + Redact.of(result.reason),
                                    )
                                    /**
                                     * **自动切到网页登录**（2026-11-05 补）。
                                     *
                                     * 之前这里只记了个 reason，什么都没做 ——
                                     * 用户点「登录」后界面毫无反应，以为卡死。
                                     * 现在直接切过去。
                                     */
                                    state.showWebLogin = true
                                    shell.openUrl("https://passport2.chaoxing.com/login")
                                }

                                is LoginResult.Failed -> {
                                    state.loginError = result.message
                                    state.addLog(
                                        "login", "error",
                                        "登录失败：" + Redact.of(result.message),
                                    )
                                }
                            }
                        }
                    },
                    onFetchCaptcha = {
                        state.addLog("login", "info", "尝试获取验证码图片（候选端点，待实测）")
                        loginClient.fetchCaptchaAsync { bytes ->
                            state.captchaBytes = bytes
                            state.addLog(
                                "login",
                                if (bytes != null) "info" else "warn",
                                if (bytes != null) "验证码图片已获取（${bytes.size} 字节）"
                                else "验证码候选端点未返回图片，建议改用网页登录",
                            )
                        }
                    },
                    onUseWebLogin = {
                        state.showWebLogin = true
                        state.loginError = null
                        state.addLog("login", "info", "用户选择用学习通网页登录")
                        shell.openUrl("https://passport2.chaoxing.com/login")
                    },
                    onAgreeDisclaimer = {
                        settings.agreedDisclaimer = true
                        state.showDisclaimer = false
                        state.addLog("ui", "info", "已阅读并同意使用说明/风险告知")
                    },
                    onDisagreeDisclaimer = {
                        state.addLog("ui", "info", "未同意使用说明，退出 App")
                        // finish() 在某些机型/Android 版本上不会真正关闭进程
                        finishAffinity()  // 关闭所有 Activity 并退出进程
                    },
                    onRefreshWorklist = { shell.openWorklist() },
                    onOpenHomework = { ref ->
                        // 进作业详情页（第二跳），详情页上会显示题型构成，注入脚本自动上报
                        // ⚠️ 2026-11-04：不再跳「学习通」分页（已删除）—— 留在总览，
                        //    注入脚本在后台把题型分流结果报上来，总览页会实时更新。
                        /**
                         * ⚠️ **先从缓存恢复 triage，再打开网络页面**（2026-11-15 加）。
                         *
                         * 用户反馈：重启 App 后明明是 16 题全可自动的作业，
                         * 又显示「0 题能自动做 · 1 题要你自己做」。
                         *
                         * 原因：`triageAuto` 是内存状态，重启归零；
                         * 而 `paper_cache` 里存着完整题目，但**打开作业时没去读**。
                         *
                         * 现在：命中缓存就立刻填回 `paperQuestions` + triage，
                         * UI 马上显示正确数字，不用等网络往返。
                         */
                        val key = ref.taskrefId
                        val cached = paperCache.load(key)
                        /**
                         * ⚠️⚠️ **先清掉上一份作业的残留题目**（2026-11-29 修「AI 作答卡住」）。
                         *
                         * ## 实测 bug
                         *
                         * ```
                         * [llm] 作答阶段：题目已有，直接调模型
                         * [llm] 共 1 道题，可自动作答 0 道 —— 跳过模型调用
                         * ```
                         *
                         * 「1 道题」是**上一份作业**留下的（`paperQuestions` 是全局状态）。
                         * 打开新作业时缓存没命中 → `paperQuestions` 没被覆盖 →
                         * 作答时对着**上一份**的题目跑 → 什么也没做。
                         *
                         * 用户看到的还是「AI 作答了好久都没显示完成」。
                         *
                         * 所以：**先清空，再看缓存有没有命中**。
                         */
                        state.paperQuestions = emptyList()
                        state.triageAuto = 0
                        state.triageManual = 0
                        state.triageByType = emptyMap()
                        state.triageSource = ""
                        state.triageStable = false
                        state.paperTotal = 0
                        state.paperWorkRef = ref
                        state.triageWorkRef = ref
                        if (cached != null && cached.questions.isNotEmpty()) {
                            state.paperQuestions = cached.questions
                            state.paperByWork[key] = cached.questions
                            val auto = cached.questions.count { it.auto }
                            state.triageAuto = auto
                            state.triageManual = cached.questions.size - auto
                            state.triageByType = cached.questions.groupingBy { it.type }.eachCount()
                            state.triageSource = "paper"
                            state.triageStable = true
                            state.paperTotal = cached.questions.size
                            state.triageWorkRef = ref
                            state.paperWorkRef = ref
                            state.addLog(
                                "triage", "info",
                                "从缓存恢复：${cached.questions.size} 题（可自动 $auto）",
                            )
                        }
                        // 草稿回填独立于题目缓存命中（2026-11-28 修）：
                        // 即使题目缓存过期/没命中，上次生成的答案草稿也要能恢复到确认页。
                        if (key.isNotBlank()) {
                            settings.loadDrafts(key)?.let { ds ->
                                state.drafts = ds
                                state.addLog("llm", "info", "从缓存恢复草稿：${ds.size} 题")
                            }
                        }
                        shell.openTaskWork(ref)
                        state.tab = AppTab.Overview
                    },
                    onSolve = { startSolveInternal() },
                    onStartQueue = { keys ->
                        startQueue(keys)
                    },
                    onSubmitDrafts = { selected ->
                        /**
                         * M3：提交（默认暂存模式）。
                         *
                         * ⚠️ **这是「用户亲手确认」的唯一入口**（2026-12-07 修 #21）。
                         *
                         * `PreviewScreen` 的 `onSubmit` 只在用户点下
                         * 「保存答案 / 确认提交 / 直接提交」并且过了二次确认弹窗后才回调。
                         * 所以在这里置 `previewConfirmed=true` 是安全的；
                         * 队列的自动推进走的是 `submitCurrentDrafts()`，不经过这里，
                         * 因而不会被误判成「用户已确认」。
                         */
                        state.previewConfirmed = true
                        onSubmitImpl(selected)
                    },
                    onCaptchaSubmit = { code -> retryWithCaptcha(code) },
                    onCaptchaRefresh = { fetchSubmitCaptcha() },

                    // ── 刷课（M4.5）─────────────────────────────────
                    onShuakeLoadCourses = { loadShuakeCourses() },
                    onShuakeSelectCourse = { c ->
                        state.shuake.selectedCourse = c
                        state.shuake.chapters = emptyList()
                        state.shuake.tasks = emptyList()
                        /**
                         * **不再无条件置 0**（2026-12-21 改，治「切课/重进就变 0/109」）。
                         * 先用本地落盘的进度顶上，等服务端响应回来再在 `onShuakeChapters`
                         * 里取 max 合并 —— 这样中途网络慢或响应缺字段都不会显示成清零。
                         */
                        run {
                            val uid = currentUid()
                            val pts =
                                if (uid.isNotBlank()) state.progressStore?.points(uid, c.courseId) else null
                            state.shuake.pointsDone = pts?.first ?: 0
                            state.shuake.pointsTotal = pts?.second ?: 0
                        }
                        state.shuake.phase = "拉章节"
                        state.shuake.statusText = "正在拉《${c.title}》的章节…"
                        /**
                         * ⚠️ **标记"这次拉取进行中"**（2026-11-07 修「每门课挂小红字」）。
                         *
                         * 拉取过程和拉取结束（结果 0 章节）必须区分：
                         *  - 进行中：`chapterFetchStarted = true` → 不显示"没拉到章节"
                         *  - 结束且为空：置 false → 才显示失败提示
                         *
                         * 少了这个标记，课程列表阶段 `chapters` 天然为空，
                         * 导致**每一门课**都被标红。
                         */
                        state.shuake.chapterFetchStarted = true
                        /**
                         * **不导航，只用 fetch**（2026-11-06 定稿）。
                         *
                         * ## 为什么放弃导航
                         *
                         * 实测：导航 `stucoursemiddle` **单次也会 0.2 秒内**被重定向到
                         * `antispiderShowVerify.ac` —— 这个入口对 WebView 完全封死，
                         * 跟请求频率无关。导航的唯一后果是**用户点课程直接进不去**。
                         *
                         * ## 现在的取舍
                         *
                         * fetch 至少能拿到明确响应（哪怕是被拒的 783 字节），
                         * 不会把 WebView 弄到验证页 —— 用户还能继续用其他功能。
                         *
                         * 章节的确切 `enc` 需要真人浏览器点击才产生，
                         * 这条路暂时走不通，已在界面上如实告知用户。
                         */
                        /**
                         * **优先走原生侧抓页**（2026-11-07 彻底修「0 章节」）。
                         *
                         * ## 为什么必须在原生侧发请求
                         *
                         * 实测链路（Python 直连设备 cookie 验证）：
                         *
                         * ```
                         * GET mooc1.chaoxing.com/visit/stucoursemiddle?...
                         *   → 302 mooc2-ans.chaoxing.com/mooc2-ans/mycourse/stu?...&enc=新值
                         *   → 200 103292 字节，完整章节树
                         * ```
                         *
                         * 但**在 WebView 里 `fetch()` 这条路必死**：
                         * 当前页面在 `mooc2-ans` 域，去 fetch `mooc1` 域的中间页
                         * → 跨域拦截 → `TypeError: Failed to fetch`（实测日志确认）。
                         *
                         * 原生 `HttpURLConnection` **没有同源策略**，带上 CookieManager 的
                         * cookie 就能像浏览器一样走完重定向链，直接拿到 103KB 章节页。
                         *
                         * ## 失败才退回注入脚本的二次拼接
                         *
                         * 原生侧拿不到（cookie 失效 / 网络）时，仍走 `shuakeChapters` 命令，
                         * 至少给用户一个明确的错误，而不是静默。
                         */
                        fetchChaptersFor(c, 0)
                    },
                    onShuakeSelectChapter = { ch ->
                        state.shuake.selectedChapter = ch
                        state.shuake.captchaInput = ""
                        state.shuake.inStudyPage = true
                        state.shuake.phase = "等验证码"
                        state.shuake.statusText = "「${ch.title}」可能需要过章节验证码"
                        /** 换了章节 —— 新节还没开始刷，主按钮回到「开始刷课」。 */
                        state.shuake.chapterStarted = false
                        state.shuake.sectionDone = false
                        /**
                         * ⚠️ **这里必须启动 2 秒轮询**（2026-12-01 修）。
                         *
                         * 实测根因：轮询只在「拉课程」路径启动，
                         * 用户从已加载的课程列表**直接点章节**进来时，
                         * 轮询线程从未启动 → 界面进度条永远不动、
                         * 按钮不变「暂停本节」（实测日志 0 条 `下发命令 shuakeStatus`）。
                         */
                        startShuakePolling()
                    },
                    onShuakeFetchCaptcha = {
                        /** 点新章节 → 重置注入标记（本次要重新抓取注入）。 */
                        shell.resetTaskCardsInjected()
                        /**
                         * **同时收起验证码输入区**（2026-11-09 加）。
                         *
                         * 新章节不一定需要验证码；等**真收到验证码图**时再显示。
                         * 否则用户每点一节都被要求输码（他的原话：
                         * 「网页没弹就被让我输入了」）。
                         */
                        state.shuake.captchaPromptVisible = false
                        state.shuake.captchaInput = ""
                        val c = state.shuake.selectedCourse
                        val ch = state.shuake.selectedChapter
                        if (c == null || ch == null) {
                            state.shuake.statusText = "先选课程和章节"
                        } else {
                            /**
                             * ⚠️ **2026-11-07 修「点课进不去」**。
                             *
                             * ## 真因（Python 直连实测）
                             *
                             * `studentstudy` 用的是**该课程自己的 enc**：
                             *
                             * ```
                             * 用常量 39e3d5ca…（其他课的值）→ 791 字节 "enc校验失败"
                             * 用本课   431e79a2…（studentcourse 里 var enc）→ 151367 字节，正常
                             * ```
                             *
                             * 而 `state.shuake.courseEnc` 是 `studentcourse` 的
                             * `<input id="enc">` 解析来的，**就是本课那个正确值**。
                             *
                             * ⚠️ 之前 `?: ""` 会拿空 enc 去撞，服务端同样报「enc校验失败」。
                             *    现在空就直接提示重新点课程。
                             */
                            val enc = state.shuake.courseEnc
                            if (enc.isNullOrBlank()) {                                state.addLog(
                                    "shuake", "warn",
                                    "本课 enc 还没拿到 —— 请重新点一次课程（重新拉章节会带回 enc）",
                                )
                                state.shuake.statusText = "本课 enc 缺失，请重新点一次这门课程"
                            } else {
                                state.shuake.phase = "等验证码"
                                state.shuake.statusText = "正在进入「${ch.title}」…"
                                /**
                                 * **每次进新章节都重置换图轮数**（2026-11-07 加）。
                                 * 否则上一章节用完了 3 轮，这一章节一开始就直接判"超限"。
                                 */
                                captchaRetryRound = 0
                                /**
                                 * ⚠️ **进章节也要确保轮询在跑**（2026-12-01 修）。
                                 *
                                 * 选章节时已启动一次，这里再调一次是幂等的
                                 * （`startShuakePolling` 内部判重），目的只是覆盖
                                 * 「自动推进切章」等没走选章节入口的路径。
                                 */
                                startShuakePolling()
                                state.addLog(
                                    "shuake", "info",
                                    "进入章节用本课 enc=${enc.take(12)}…",
                                )
                                /**
                                 * ⚠️ **尝试直接跳 `knowledge/cards`，绕开 `studentstudy` 的验证码**
                                 * （2026-11-08 改）。
                                 *
                                 * ## 为什么
                                 *
                                 * 实测：**导航 `studentstudy` 会被学习通 302 到
                                 * `antispiderShowVerify.ac`**，然后要求图形验证码。
                                 * 而那张图笔画严重扭曲，视觉模型只有 1~2/5 一致 ——
                                 * 人工核对确认模型给的是错的（图上 `CPqP`，模型给 `CRQP`）。
                                 *
                                 * 更糟的是学习通对取图**限流**：第 2 次请求就回 HTML，
                                 * 想"换一张重试"根本没有第二张图。
                                 *
                                 * ## 关键事实
                                 *
                                 * 刷课真正需要的是 `knowledge/cards` —— 那里才渲染 `<video>` 播放器
                                 * （§21.43 已验证：导航过去后 `video-js` 正常加载、能设倍速）。
                                 * `studentstudy` 只是个中间跳板页，**它带来的只有验证码麻烦**。
                                 *
                                 * ⇒ 直接跳 `knowledge/cards`，如果它不弹验证码，整个验证码环节就可以消失。
                                 */
                                state.addLog(
                                    "shuake", "info",
                                    "直接进入任务卡页（绕开 studentstudy 验证码）",
                                )
                                /**
                                 * ⚠️ **改用「原生抓取 + loadDataWithBaseURL 注入」**
                                 * （2026-11-08 方案 A，绕开 WebView 指纹反爬）。
                                 *
                                 * 实证：同一个 URL、同一份 cookie、同一个桌面 UA，
                                 * Python 原生请求 **不触发反爬**，而 App 的
                                 * `webView.loadUrl` **必被 302 到反爬页** ——
                                 * 反爬认的是 **WebView 83 的指纹**（页面脚本连
                                 * `Object.hasOwn` 都没有）。
                                 *
                                 * 所以这里：原生抓 HTML（与 Python 同机制，不触发反爬）
                                 * → `loadDataWithBaseURL(baseURL=真实域, html)` 塞进 WebView，
                                 * 让播放器在"看起来是同源"的环境里渲染。
                                 *
                                 * 抓取失败（比如这次也被反爬）时回退到普通导航，
                                 * 至少行为和之前一致。
                                 */
                                val cardsUrl =
                                    "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards" +
                                        "?clazzid=${c.clazzId}&courseid=${c.courseId}" +
                                        "&knowledgeid=${ch.chapterId}&num=0&ut=s&cpi=${c.cpi}" +
                                        "&mooc2=1&isMicroCourse=false&editorPreview=0"
                                /**
                                 * **先试 WebView fetch**（2026-11-08 加，绕 TLS 指纹）。
                                 *
                                 * 实证：同一 URL + 同一 cookie，
                                 * Python 通、App 原生 `HttpURLConnection` 被反爬拦 ——
                                 * 差别在 TLS 指纹。WebView 的 Chromium TLS 栈更像真浏览器，
                                 * 而单纯 fetch 不执行页面脚本，不会被"WebView 83 太老"拖累。
                                 */
                                shell.sendCommand(
                                    "shuakeFetchCardsViaWebView",
                                    org.json.JSONObject().put("url", cardsUrl).toString(),
                                )
                                state.addLog("shuake", "info", "已下发 WebView fetch（先验证 TLS 路线）")
                                /**
                                 * **风控自适应：按当前模式决定走哪条路**（2026-11-10 加）。
                                 *
                                 * 用户要求：「可以设置两条路，检测到风控不严的时候走没验证码的，
                                 * 严的话再换路呗」
                                 *
                                 * ## 规则
                                 *
                                 * | 情况 | 走哪条 |
                                 * |---|---|
                                 * | 现在是 NATIVE 且不在冷却期 | 原生抓 + 注入（**不需要验证码**）|
                                 * | NATIVE 失败（拿到反爬页）| 记失败 + 转 NAVIGATE + 冷却 30 分钟起步翻倍 |
                                 * | 现在是 NAVIGATE | 直接普通导航（会弹验证码，手动过）|
                                 * | 冷却期过了 | 自动重试 NATIVE（风控可能已回落）|
                                 */
                                val nowMs = System.currentTimeMillis()
                                /** 冷却期过了就自动切回 NATIVE 再试一次。 */
                                if (state.shuake.shuakeMode == ShuakeMode.NAVIGATE &&
                                    nowMs >= state.shuake.nativeRetryAfter
                                ) {
                                    state.shuake.shuakeMode = ShuakeMode.NATIVE
                                    state.addLog(
                                        "shuake", "info",
                                        "冷却期已过，自动重试「原生注入」路线（不需要验证码）",
                                    )
                                }

                                if (state.shuake.shuakeMode == ShuakeMode.NATIVE) {
                                    state.addLog("shuake", "info", "当前路线：原生注入（期望无需验证码）")
                                    /**
                                     * ⚠️ **异步**：`loadHtmlWithBase` 立即返回，
                                     * 真实结果走 `onNativeFetchResult`（不阻塞 UI）。
                                     *
                                     * 之前在这里同步 `t.join(25_000)` 把主线程卡死，
                                     * 用户点「提交」没反应又点一次 → 重复提交。
                                     */
                                    shell.onNativeFetchResult = { success ->
                                        if (success) {
                                            state.shuake.nativeFailCount = 0
                                        } else {
                                            state.shuake.nativeFailCount += 1
                                            state.shuake.shuakeMode = ShuakeMode.NAVIGATE
                                            /**
                                             * **退避翻倍**（2026-11-10 改：原来固定 10 分钟）。
                                             * 实测「第 2、3、4 次全拦」＝重试在续烧计数器。
                                             * 30 分钟起步、每次被拦翻倍、封顶 2 小时；
                                             * 成功一次 nativeFailCount 归零即回落（上面 success 分支）。
                                             */
                                            val cooldownMin =
                                                (30L shl (state.shuake.nativeFailCount - 1))
                                                    .coerceAtMost(120L)
                                            state.shuake.nativeRetryAfter =
                                                System.currentTimeMillis() + cooldownMin * 60_000L
                                            state.addLog(
                                                "shuake", "warn",
                                                "原生注入拿到反爬页（第 ${state.shuake.nativeFailCount} 次）→ " +
                                                    "转「普通导航」路线；${cooldownMin} 分钟后自动重试原生路线",
                                            )
                                            shell.openTaskCards(
                                                courseId = c.courseId,
                                                clazzId = c.clazzId,
                                                cpi = c.cpi,
                                                chapterId = ch.chapterId,
                                            )
                                        }
                                    }
                                    shell.loadHtmlWithBase(
                                        url = cardsUrl,
                                        baseUrl = "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards",
                                        referer = "https://mooc1.chaoxing.com/mycourse/studentstudy",
                                    )
                                } else {
                                    state.addLog(
                                        "shuake", "info",
                                        "当前路线：普通导航（会弹验证码，请照图输入）",
                                    )
                                    shell.openTaskCards(
                                        courseId = c.courseId,
                                        clazzId = c.clazzId,
                                        cpi = c.cpi,
                                        chapterId = ch.chapterId,
                                    )
                                }
                                if (false) {
                                    // 保留旧路径以备回退（studentstudy + 验证码）
                                    shell.openShuakeChapter(
                                        courseId = c.courseId,
                                        clazzId = c.clazzId,
                                        cpi = c.cpi,
                                        chapterId = ch.chapterId,
                                        enc = enc,
                                    )
                                }
                                /**
                                 * **验证码并行预取**（2026-11-07 加，问题③）。
                                 *
                                 * ## 用户反馈
                                 *
                                 * 「点验证码拿到很慢」。
                                 *
                                 * ## 原来的慢在哪
                                 *
                                 * 链路是：`loadUrl(studentstudy)` → **等 onPageFinished**
                                 * → 下发 `shuakeCaptcha` → 页面内 fetch → FileReader → base64 回传。
                                 * 一次完整页面加载（151KB + 一堆 JS/CSS）+ 回调往返，
                                 * 实测要 3~6 秒。
                                 *
                                 * ## 现在
                                 *
                                 * 验证码图**和页面加载并行**：直接在原生侧 GET
                                 * `/mooc-ans/verifyCode/studychapter`（带 WebView cookie），
                                 * 拿到 JPEG 立刻解码上屏 —— 通常 200~500ms。
                                 *
                                 * 页面加载完如果又收到一份（onPageReady 那条），
                                 * 以**先到的为准**，后来的覆盖不影响（用户已经在看图了）。
                                 *
                                 * ✅ 2026-11-08：**验证码预取已停用**。
                                 *
                                 * 改成「原生抓 HTML + 注入」后**根本不需要验证码**，
                                 * 再打 `/mooc-ans/verifyCode/studychapter` 只是多余的
                                 * 打点，会加重风控分。
                                 *
                                 * 保留代码块（`NEED_CAPTCHA_PREFETCH = false`）方便回退。
                                 */
                                if (NEED_CAPTCHA_PREFETCH) Thread {
                                    /**
                                     * ⚠️ **必须用 `fetchCaptchaImage`**（2026-11-08 修）。
                                     *
                                     * 原来用 `fetchPageWithWebViewCookies`（Accept 头是
                                     * `text/html,...`），学习通对验证码端点做内容协商，
                                     * 只回 **HTTP 202 + text/html 的反爬页**，
                                     * 所以日志一直是「原生直取验证码没拿到图（202/text/html）」。
                                     *
                                     * Python 直连对照（同 cookie、同 URL）：
                                     * - Accept 通配 → **200 image/jpeg 2014 字节** ✅
                                     * - Accept 是 text/html 类 → 202 text/html ❌
                                     */
                                    val r = top.xxtauto.app.net.SimpleHttp
                                        .fetchCaptchaImage(
                                            url = "https://mooc1.chaoxing.com" +
                                                "/mooc-ans/verifyCode/studychapter",
                                            referer = "https://mooc1.chaoxing.com/mycourse/studentstudy",
                                            debugTag = "capImg",
                                        )
                                    val ct = r.contentType
                                    runOnUiThread {
                                        if (r.isOk && ct.contains("image") && r.body.isNotEmpty()) {
                                            state.shuake.chapterCaptchaBytes = r.body
                                            /**
                                             * **真拿到验证码图 = 网页真弹了验证码**（2026-11-09 加）。
                                             * 只有这时才显示输入区 + 弹窗提醒用户。
                                             */
                                            state.shuake.captchaPromptVisible = true
                                            state.shuake.captchaAlertSeq += 1
                                            state.addLog(
                                                "shuake", "info",
                                                "验证码图就绪（原生直取 ${r.body.size} 字节）—— 已弹出输入提醒",
                                            )
                                            /**
                                             * **验证码自动识别**（2026-11-07 加，问题③）。
                                             *
                                             * 用户问：「验证码不说自动过吗」。
                                             *
                                             * ## 之前为什么没做
                                             *
                                             * 《需求文档》底线 4 写的是「验证码一律人工输入」。
                                             * 但 2026-11-06 已经给 `ChatMessage` 加了多模态支持
                                             * （`imageBase64`，就是为识别这类验证码准备的），
                                             * 只是章节验证码这条链路一直没接上。
                                             *
                                             * ## 现在的行为
                                             *
                                             * ① 图一到就先给用户看（人工兜底，随时可手输）
                                             * ② 同时丢给视觉模型识别
                                             * ③ 识别成功 → 自动填进输入框；**不自动提交**
                                             *    （提交动作仍由用户点「开始学习这一节」决定，留可核对）
                                             * ④ 识别失败/超时 → 就保持人工输入，不阻塞
                                             *
                                             * ⚠️ 模型没配 Key 时直接跳过，不报错。
                                             */
                                            autoRecognizeCaptcha(r.body)
                                        } else {
                                            state.addLog(
                                                "shuake", "debug",
                                                "原生直取验证码没拿到图（${r.code}/${ct}），等页面回调",
                                            )
                                        }
                                    }
                                }.apply { isDaemon = true }.start()
                            }
                        }
                    },
                    onShuakeLoadTasks = { verifyCode ->
                        val c = state.shuake.selectedCourse
                        val ch = state.shuake.selectedChapter
                        /**
                         * ⚠️ **防重复提交**（2026-11-10 修「好像还重复提交了」）。
                         *
                         * 用户点「提交」后如果 UI 卡住（旧版主线程被网络请求阻塞 25 秒），
                         * 会以为没点着再点一次 → 同一个码提交两遍 → 服务端状态更乱。
                         *
                         * 现在：3 秒内的重复调用直接忽略并打日志。
                         */
                        val nowSubmit = System.currentTimeMillis()
                        if (nowSubmit - lastCaptchaSubmitAt < 3000L) {
                            state.addLog("shuake", "warn", "忽略 3 秒内的重复验证码提交")
                        } else if (c == null || ch == null) {
                            state.shuake.statusText = "先选课程和章节"
                        } else {
                            lastCaptchaSubmitAt = nowSubmit
                            /**
                             * ⚠️ **提交后收起两个输入入口**（2026-11-10 修「点完弹窗还有图中那部分」）。
                             *
                             * 用户原话：「点完弹窗之后还有图中那部分，看着很重复，很冗余」。
                             *
                             * 根因：弹窗点提交后 `show=false` → `captchaDialogShowing=false`
                             * → 页面那份「章节验证码」输入区**又显示出来**，用户以为还要再点一遍。
                             *
                             * 现在：提交时直接把 `captchaPromptVisible` 清掉，
                             * 两个入口都消失；只有服务端**真又发来新验证码图**时才重新出现。
                             */
                            state.shuake.captchaPromptVisible = false
                            state.shuake.captchaDialogShowing = false
                            state.shuake.phase = "过验证码"
                            state.shuake.statusText = "正在提交章节验证码…"
                            /**
                             * ⚠️⚠️ **按页面类型选提交方式**（2026-11-10 修「过了又弹」）。
                             *
                             * ## 实证
                             *
                             * 日志里两套提交都在跑：
                             * ```
                             * 验证码已填入输入框（id=ucode）      ← 反爬页
                             * 提交参数：courseId=… chapterId=…   ← 章节页那套
                             * 接口返回 HTTP 202 … 验证码错=true  ← 服务端说没通过
                             * ```
                             *
                             * 原因：这个回调写死调 `shuakeSubmitVerify`（为 `studentstudy`
                             * 页设计，认 `#identifyCodeRandom`）。但 NAVIGATE 路线停在反爬页，
                             * 页面上只有 `#ucode` 表单 —— 提交对了才怪。
                             *
                             * ## 现在
                             *
                             * - **反爬页**（有 `#ucode`）→ 用 `submitVerifyCaptcha`
                             * - **章节页**（有 `identifyCodeRandom`）→ 用 `shuakeSubmitVerify`
                             *
                             * 让注入脚本自己探测页面结构决定，宿主两种都下发，
                             * 由脚本按实际 DOM 选一个执行（见 `shuakeSubmitAny`）。
                             */
                            shell.sendCommand(
                                "shuakeSubmitAny",
                                org.json.JSONObject()
                                    .put("code", verifyCode.trim())
                                    .put("courseId", c.courseId)
                                    .put("clazzId", c.clazzId)
                                    .put("chapterId", ch.chapterId)
                                    .put("cpi", c.cpi)
                                    .toString(),
                            )
                            /**
                             * **提交后的进度反馈**（2026-11-13 加）。
                             *
                             * 用户反馈：「人工输入之后感觉他发送速度好慢」。
                             *
                             * 实测代码里**没有任何人为延迟** —— 只发了一条
                             * `shuakeSubmitAny`，之后就等页面自己跳转。
                             * 慢的是学习通那侧：反爬页 `processVerify.ac` 提交后
                             * 要走 302 链才到真正的 `knowledge/cards`，
                             * 这个过程 2~6 秒，期间界面只有一句静态的
                             * 「正在提交章节验证码…」，用户以为卡死了。
                             *
                             * 这里分阶段更新状态，让等待"看得见"：
                             * 1.5s → 表单已提交，等页面跳转
                             * 4s   → 仍在跳转（说明服务端慢），提示可手动刷新
                             */
                            android.os.Handler(android.os.Looper.getMainLooper())
                                .postDelayed({
                                    if (state.shuake.phase == "过验证码") {
                                        state.shuake.statusText =
                                            "验证码已提交，正在等学习通跳转（通常 2~6 秒）…"
                                    }
                                }, 1500L)
                            android.os.Handler(android.os.Looper.getMainLooper())
                                .postDelayed({
                                    if (state.shuake.phase == "过验证码") {
                                        state.shuake.statusText =
                                            "跳转较慢（已 4 秒），服务端响应慢或又被拦了 —— " +
                                                "可以稍等，或点「返回课程列表」重来"
                                        state.addLog(
                                            "shuake", "warn",
                                            "验证码提交后 4 秒仍未跳转，可能又被反爬拦了",
                                        )
                                    }
                                }, 4000L)
                            if (false) {
                            /**
                             * **把课程/章节 id 一起传下去**（2026-11-07 修）。
                             *
                             * 注入脚本现在优先**直接调 `studentstudyAjax`**
                             * （带 `verificationcode`），不再依赖页面 JS 的
                             * `continueGetTeacherAjax` / 「继续学习」按钮 ——
                             * 实测那两条路点了按钮服务端也不认。
                             *
                             * 直接调接口需要 courseId/clazzId/chapterId/cpi，
                             * 宿主这边都有，直接给，省得注入脚本再从页面刮。
                             */
                            shell.sendCommand(
                                "shuakeSubmitVerify",
                                org.json.JSONObject()
                                    .put("code", verifyCode.trim())
                                    .put("courseId", c.courseId)
                                    .put("clazzId", c.clazzId)
                                    .put("chapterId", ch.chapterId)
                                    .put("cpi", c.cpi)
                                    .toString(),
                            )
                            /**
                             * **再补一枪：页面原生模式 + 录网**（2026-11-07 加）。
                             *
                             * 上面的 `shuakeSubmitVerify` 会依次试「直接调接口 → 调 JS 函数
                             * → 点按钮」，三条都实测没被服务端接受。
                             *
                             * 那就交给页面自己走：`shuakeSubmitVerifyNative` 只填值 +
                             * 点带 `continue_learning()` 的那个按钮，**不调任何函数**。
                             * 同时装 XHR/fetch 钩子，把这次点击发出的**真实请求**录下来 ——
                             * 拿到之后就知道服务端到底认哪个端点、哪些参数。
                             */
                            android.os.Handler(android.os.Looper.getMainLooper())
                                .postDelayed({
                                    shell.sendCommand("shuakeHookNet", "{}")
                                    shell.sendCommand(
                                        "shuakeSubmitVerifyNative",
                                        org.json.JSONObject()
                                            .put("code", verifyCode.trim())
                                            .toString(),
                                    )
                                }, 800L)
                            /** 再等 6 秒把钩子记到的东西拉出来（无论成功失败都有证据）。 */
                            android.os.Handler(android.os.Looper.getMainLooper())
                                .postDelayed({
                                    shell.sendCommand("shuakeDumpNet", "{}")
                                }, 7000L)
                            /**
                             * **兜底超时**（2026-11-05 加）。
                             *
                             * 如果验证码错了 / 页面没反应，`phase` 会一直卡在 `"过验证码"`，
                             * 用户看到的是"永远正在提交"。8 秒后还没过就提示重试。
                             */
                            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                                if (state.shuake.phase == "过验证码") {
                                    state.shuake.statusText =
                                        "验证码没通过（或页面无响应）—— 换一张重新输入试试"
                                    state.addLog("shuake", "warn", "章节验证码 5 秒未通过，提示用户重试")
                                    /**
                                     * **失败时自动跑一次页面结构诊断**（2026-11-07 加）。
                                     *
                                     * 实测「识别结果对（图上明明是 UDER）但提交不过」，
                                     * 说明问题在提交链路而不是识别。自动把页面上
                                     * 所有 input / 按钮 / 相关全局函数名打出来，
                                     * 一次就能定位到底该调哪个。
                                     */
                                    shell.sendCommand("shuakeDiagVerify", "{}")
                                }
                            }, 5000L)
                            }  // end if(false) 旧提交路径
                        }
                    },
                    onShuakeSetSpeed = { rate ->
                        state.shuake.speed = rate
                        shell.sendCommand(
                            "shuakeSetSpeed",
                            org.json.JSONObject().put("rate", rate).toString(),
                        )
                    },
                    onShuakePlay = {
                        /** 点过播放 → 主按钮从「开始刷课」进到「正在刷课/暂停刷课」两态。 */
                        state.shuake.chapterStarted = true
                        shell.sendCommand("shuakePlay", "{}")
                    },
                    onShuakePause = { shell.sendCommand("shuakePause", "{}") },
                    onShuakeNext = {
                        /** 换节了 —— 新的一节还没开始刷，主按钮回到「开始刷课」。 */
                        state.shuake.chapterStarted = false
                        state.shuake.sectionDone = false
                        shell.sendCommand("shuakeNext", "{}")
                    },
                    /**
                     * 自动刷课开关（2026-11-04 加）。
                     *
                     * 开了之后注入脚本每 3 秒跑一轮：保持播放 → 播完自动点下一节 → 文档自动下滚。
                     * ⚠️ 状态同时存进 sessionStorage，跨页面导航也能继续。
                     */
                    onShuakeToggleDoWork = { on ->
                        /**
                         * **没配模型就别打开**（2026-12-19）。
                         *
                         * UI 已经把开关置灰，这里再兜一层：`state.setDoWork(true)` 会把
                         * `shuakeSetDoWork{on:true}` 下发给注入脚本，让它去抓题/答題 ——
                         * 没有模型就是空转，还会把刷课链拖住。所以只允许"关"，不允许"开"。
                         * 刷课本身（autoTick）不依赖这个开关，照常推进。
                         */
                        if (on && !state.apiKeyConfigured) {
                            state.addLog("shuake", "info", "没配置模型，随课做题用不了；刷课照常跑")
                        } else {
                            state.setDoWork(on)
                            // 4.3.12：开关落盘（见 shuake.auto 同一处的说明）
                            getSharedPreferences("xxt_auto", MODE_PRIVATE)
                                .edit().putBoolean("shuake.dowork", on).apply()
                        }
                    },
                    onShuakeToggleAuto = { on ->
                        state.shuake.autoRunning = on
                        /**
                         * **开关落盘**（4.3.12 加，修「刷课又停了」的结构性原因）。
                         *
                         * 真机现场：16:18 开了自动刷课、推进 3 节，16:26 进程被系统回收重建，
                         * 两个开关 `mutableStateOf(false)` 回到关，之后十小时一次 tick 都没有，
                         * UI 却还挂着「已自动推进 3 节」。只要进程重建、重装、被 MIUI 杀，
                         * 无人值守就静默停摆。
                         * 现在写进 SharedPreferences，启动时读回来自动续上（见 restoreShuakeSwitches）。
                         */
                        getSharedPreferences("xxt_auto", MODE_PRIVATE)
                            .edit().putBoolean("shuake.auto", on).putBoolean("shuake.dowork", state.shuake.doWorkEnabled).apply()
                        /** 打开过就记下来 —— 关掉之后标题写「自动刷课已暂停」而不是「开始自动刷课」。 */
                        if (on) state.shuake.autoStartedOnce = true
                        state.shuake.autoAction = null
                        if (!on) state.shuake.autoNextCount = 0
                        syncShuakeKeepAlive(on)
                        shell.sendCommand(
                            "shuakeAuto",
                            org.json.JSONObject()
                                .put("on", on)
                                .put("rate", state.shuake.speed)
                                .toString(),
                        )
                        state.addLog(
                            "shuake", "info",
                            if (on) {
                                "自动刷课已开启（${state.shuake.speed}x，每 3 秒检查一次）"
                            } else {
                                "自动刷课已停止"
                            },
                        )
                    },
                    /**
                     * **课程域拉不下来 → 就地补会话**（2026-11-07 重写）。
                     *
                     * ## 用户反馈
                     *
                     * 「这个拉不下来课在网页再登一次说白了就是登录呗，
                     *   直接用我们这个 app 的登陆页不行了吗」
                     *
                     * 用户说得对。原来这里导航到 `mooc2-ans/visit/interaction`，
                     * 逼用户在学习通网页里再登一次 —— 等于让用户**登两遍**。
                     *
                     * ## 现在的做法（三级）
                     *
                     * 1. **先试补种**：`reseedCourseDomain()` 把本进程登录过的 cookie
                     *    再往 `mooc2-ans` 写一遍（升级用户不用重新登录就可能直接好）。
                     * 2. **补种无效 → 走 App 登录页**：清会话、回原生登录页，
                     *    用户输一次账号密码即可（这才是用户要的）。
                     * 3. 只有自绘登录被风控判 `NeedWebFallback` 时，才退回网页登录。
                     *
                     * ⚠️ 不再一上来就跳学习通网页 —— 那是观感最差的路。
                     */
                    onShuakeOpenWeb = {
                        /**
                         * **三级补救，顺序很重要**（2026-11-07 定稿）。
                         *
                         * ① `reseedCourseDomain()`：本进程登录过的 cookie 补种到课程域。
                         * ② `migrateWebViewCookiesToCourseDomain()`：**从 WebView 现有 cookie
                         *    就地迁移** —— 这条专门救存量用户（升级后没重新登录，但 WebView
                         *    里身份还在，只是写成了 host-only）。
                         * ③ 都没有 → 真的只能重新登录（弹会话失效对话框，走 App 登录页）。
                         */
                        val fromMem = loginClient.reseedCourseDomain()
                        val migrated = loginClient.migrateWebViewCookiesToCourseDomain()
                        val total = fromMem + migrated
                        if (total > 0) {
                            state.addLog(
                                "shuake", "info",
                                "已把课程域 cookie 补好（内存 ${Redact.countOnly("cookie", fromMem)} + " +
                                    "迁移 ${Redact.countOnly("cookie", migrated)}）",
                            )
                            /**
                             * 补好之后**自动重试一次拉课程**，用户不用再点。
                             * 延迟 300ms：等 CookieManager.flush 落盘。
                             */
                            android.os.Handler(android.os.Looper.getMainLooper())
                                .postDelayed({
                                    state.addLog("shuake", "info", "补种完成，自动重试拉取课程")
                                    state.shuake.phase = "拉课程"
                                    state.shuake.statusText = "正在切到课程域…"
                                    state.shuake.loadBegin("正在切到课程域…")
                                    state.bgTaskStart("正在拉取课程列表", AppTab.Shuake)
                                    state.lastShuakeNavAt = System.currentTimeMillis()
                                    shell.setDesktopUserAgent(true)
                                    shell.openShuakeCourses()
                                    startShuakePolling()
                                }, 300L)
                        } else {
                            state.addLog(
                                "shuake", "warn",
                                "WebView 里也没有可用会话 —— 需要重新登录一次（用 App 登录页，不用跳网页）",
                            )
                            state.sessionExpired = true
                        }
                    },
                    /**
                     * **长按一门课 → 改分区**（2026-12-01 加，需求二 / 需求三）。
                     *
                     * 主列表和两个归档区都汇到这里，改哪个集合按动作定：
                     *  - 标记不用刷 → 进人工归档；顺手从「已刷完」摘掉（不会两条归档都挂着）
                     *  - 取消不用刷 → 回主线
                     *  - 移回待刷 → 摘「已刷完」并记进 `doneReturnCourseIds`，
                     *    之后即使章节仍全完成也不再自动归档
                     */
                    onShuakeArchiveCourse = { course, action ->
                        val sk = state.shuake
                        when (action) {
                            CourseArchiveAction.MARK_NO_BRUSH -> {
                                sk.noBrushCourseIds = sk.noBrushCourseIds + course.courseId
                                sk.doneCourseIds = sk.doneCourseIds - course.courseId
                                state.addLog("shuake", "info", "《${course.title}》标记为不用刷，已隐藏")
                            }
                            CourseArchiveAction.UNMARK_NO_BRUSH -> {
                                sk.noBrushCourseIds = sk.noBrushCourseIds - course.courseId
                                state.addLog("shuake", "info", "《${course.title}》取消不用刷，回到待刷列表")
                            }
                            CourseArchiveAction.MOVE_BACK -> {
                                sk.doneCourseIds = sk.doneCourseIds - course.courseId
                                sk.doneReturnCourseIds = sk.doneReturnCourseIds + course.courseId
                                state.addLog("shuake", "info", "《${course.title}》移回待刷列表（不再自动归档）")
                            }
                        }
                        saveShuakeArchive()
                    },
                    onShuakeHintDismissed = {
                        /** 一次性教学用掉；持久化后不再出现。 */
                        state.shuake.longPressHintSeen = true
                        saveShuakeArchive()
                    },
                    onTestConnection = {
                        if (!state.llmBusy) {
                            state.llmBusy = true
                            state.llmStatus = null
                            val cfg = llmConfig()
                            state.addLog(
                                "llm", "info",
                                "测试连接：${cfg.providerId} / ${cfg.model} / ${cfg.normalizedBase}",
                            )
                            Thread {
                                val r = llmClient.testConnection(cfg)
                                runOnUiThread {
                                    state.llmBusy = false
                                    when (r) {
                                        is LlmResult.Ok -> {
                                            state.llmStatusOk = true
                                            state.llmStatus =
                                                "连接成功 · ${r.latencyMs}ms · 用掉 ${r.promptTokens}+${r.completionTokens} tokens"
                                            state.needsSetup = false  // 配通了就不再显示新用户引导
                                            state.addLog("llm", "info", "测试连接成功（${r.latencyMs}ms）")
                                        }

                                        is LlmResult.Err -> {
                                            state.llmStatusOk = false
                                            state.llmStatus = describeLlmError(r)
                                            state.addLog("llm", "error", "测试连接失败：" + describeLlmError(r))
                                        }
                                    }
                                }
                            }.start()
                        }
                    },
                    onFetchModels = {
                        if (!state.llmBusy) {
                            state.llmBusy = true
                            state.llmStatus = null
                            val cfg = llmConfig()
                            Thread {
                                val models = llmClient.listModels(cfg)
                                runOnUiThread {
                                    state.llmBusy = false
                                    if (models.isNullOrEmpty()) {
                                        state.llmStatusOk = false
                                        state.llmStatus = "这家厂商不支持拉取模型列表，或请求失败——直接手填模型名即可"
                                        state.addLog("llm", "warn", "拉取模型列表失败（可手填）")
                                    } else {
                                        state.modelOptions = models
                                        state.llmStatusOk = true
                                        state.llmStatus = "拉到 ${models.size} 个模型，点模型名右侧「选择」挑一个"
                                        state.addLog("llm", "info", "拉到 ${models.size} 个模型")
                                    }
                                }
                            }.start()
                        }
                    },
                    onTestVision = {
                        if (!state.llmBusy) {
                            state.llmBusy = true
                            state.llmStatus = null
                            val cfg = captchaConfig()
                            state.addLog(
                                "llm", "info",
                                "测试视觉连接：${cfg.model} / ${cfg.normalizedBase}",
                            )
                            Thread {
                                val r = llmClient.testConnection(cfg)
                                runOnUiThread {
                                    state.llmBusy = false
                                    when (r) {
                                        is LlmResult.Ok -> {
                                            state.llmStatusOk = true
                                            state.llmStatus =
                                                "视觉连接成功 · ${r.latencyMs}ms · 用掉 ${r.promptTokens}+${r.completionTokens} tokens"
                                            state.addLog("llm", "info", "视觉测试连接成功（${r.latencyMs}ms）")
                                        }
                                        is LlmResult.Err -> {
                                            state.llmStatusOk = false
                                            state.llmStatus = describeLlmError(r)
                                            state.addLog("llm", "error", "视觉测试连接失败：" + describeLlmError(r))
                                        }
                                    }
                                }
                            }.start()
                        }
                    },
                )
            }
        }
    }

    override fun onPause() {
        super.onPause()
        // 小米/MIUI 上不主动落盘可能丢登录态
        shell.flushCookies()
        top.xxtauto.app.app.AppUpdater.setForeground(false)
    }

    override fun onResume() {
        super.onResume()
        top.xxtauto.app.app.AppUpdater.setForeground(true)
    }

    override fun onDestroy() {
        super.onDestroy()
        shuakeTickHandler.removeCallbacks(shuakeTickRunnable)
        top.xxtauto.app.shuake.ShuakeKeepAliveService.stop(this)
        shell.destroy()
    }


    // ── 自动过学习通反爬验证码（2026-11-06）────────────────

    /**
     * **自动识别并提交学习通的图形验证码**。
     *
     * ## 目标
     *
     * `mooc1.chaoxing.com/antispiderShowVerify.ac`，实测 HTML：
     * ```html
     * <form action="/html/processVerify.ac"
     *       onsubmit="return /[0-9a-zA-Z]{4}/g.test(...)">
     *   <input type="hidden" name="app" value="0">
     *   <input id="ucode" name="ucode" maxlength="4">
     *   <img id="ccc" src="/processVerifyPng.ac?t=随机" width="104" height="44">
     *   <input type="submit" value="提交">
     * </form>
     * ```
     *
     * **难度点评**：4 位字母数字、白底蓝字、无干扰线、
     * 无 canvas、无第三方 SDK、无轨迹校验、无加密参数。
     * 这是十年前那种最朴素的验证码，视觉模型几乎必中。
     *
     * ## 为什么用视觉模型而不是本地 OCR
     *
     * 用户已经在 App 里配了支持图片输入的模型（商汤日日新 / 百炼），
     * 直接复用，不额外引入 tesseract 那套依赖（APK 会大好几 MB）。
     *
     * **难度实测修正**（2026-11-08）：上面这段描述是**早期**的乐观判断。
     * 实测学习通现在的反爬验证码是**严重扭曲的波浪笔画**（140x50），
     * 人工核对确认视觉模型经常认错（图上 `CPqP`，模型给 `CRQP`），
     * 多尺度投票也只有 1~2/5 一致。**不能指望全自动**。
     *
     * @param attempt 第几次尝试（失败会**复用同一张图**再识别，最多 2 次）
     */
    private fun autoSolveVerifyCaptcha(attempt: Int) {
        /**
         * ⚠️ **只试 2 次就转手动**（2026-11-08 从 5 次降下来）。
         *
         * 因为学习通对取图限流，第 2 次就回 HTML —— 重试用的**永远是同一张图**，
         * 同一张图问同一个模型 5 次不会变得更准（实测反复给 1/5、2/5），
         * 只是白白让用户等。
         *
         * 一次拿不准就赶紧把网页显示出来让用户手输，体验好得多。
         */
        if (attempt > 2) {
            state.shuake.phase = "需人工验证"
            /**
             * **兜底：直接把网页显示出来让用户手输**（2026-11-08 改）。
             *
             * 原来只提示"点「返回刷课」再点「打开网页自己点」"—— 要用户自己走两步，
             * 而且反爬页是**藏在隐藏 WebView 里**的，用户根本看不到验证码图。
             *
             * 现在自动把 WebView 显示出来（`showShuakeWeb = true`），
             * 用户直接在页面上看图输码，输完继续刷课。
             *
             * ⚠️ 这条兜底是必要的：学习通对取图限流，
             *    第 2 次取图就回 HTML，自动识别没有第二次机会。
             */
            state.showShuakeWeb = true
            state.shuake.statusText =
                "验证码自动识别没成功 —— 已暂停自动刷课并显示网页，请手动输入验证码"
            state.addLog(
                "shuake", "warn",
                "验证码自动识别 2 次失败，已自动显示网页，请手动输一次",
            )
            pauseAutoForCaptcha("验证码自动识别 2 次失败，已暂停自动刷课")
            return
        }
        val cfg = llmConfig()
        if (cfg.apiKey.isBlank()) {
            state.shuake.phase = "需人工验证"
            state.shuake.statusText = "没配模型 Key，验证码需手动输入；自动刷课已暂停"
            state.addLog("shuake", "warn", "没 Key，跳过自动识别 → 暂停自动刷课并通知")
            pauseAutoForCaptcha("没配模型 Key，验证码要手动输；已暂停自动刷课")
            return
        }
        /**
         * **重试不再取新图，直接复读缓存的那张**（2026-11-08 修）。
         *
         * ## 实证
         *
         * 服务端对取图端点**限流**：
         * ```
         * 第 1 次 → 200 image    ✅  （img 单次加载 140x50 → canvas 读取）
         * 第 2 次 → HTML 反爬页  ❌  （canvas 读图失败（0x0），退回 fetch 拿到 text/html）
         * ```
         *
         * 而会话里存的码**还是首张图那个**，所以：
         *  - 继续取新图 → 拿不到图，卡死；
         *  - 复读首张图重新识别 → 有机会认对，且码一定对得上。
         *
         * 这就是"识别不可信就换一张"在**限流场景下必须改成"复读"**的原因。
         */
        if (attempt > 1 && lastVerifyCaptchaB64.isNotBlank()) {
            /**
             * ⚠️ **必须更新 `pendingCaptchaAttempt`**（2026-11-08 修死循环）。
             *
             * 复用路径原来没更新它，于是 `onVerifyCaptchaImage` 里读到的
             * 还是旧值 → `retryCaptchaLater(旧值+1)` → 永远停在同一个轮次，
             * 日志连续刷「第 2 次识别验证码…（复用同一张图）」，App 不收敛。
             */
            pendingCaptchaAttempt = attempt
            state.addLog("shuake", "info", "第 $attempt 次识别验证码…（复用同一张图）")
            onVerifyCaptchaImage(lastVerifyCaptchaB64, lastVerifyCaptchaMime)
            return
        }
        state.addLog("shuake", "info", "第 $attempt 次识别验证码…")
        // 让注入脚本取图（同源，带 cookie）
        pendingCaptchaAttempt = attempt
        shell.sendCommand("fetchVerifyCaptcha", "{}")
    }

    /**
     * 收到验证码图片 → 交模型识别 → 自动提交。
     *
     * 由 `AppState.onBridge` 转过来（`kind == "verifyCaptchaImage"`）。
     */
    private fun onVerifyCaptchaImage(b64: String, mime: String) {
        if (b64.isBlank()) {
            state.addLog("shuake", "warn", "验证码图是空的")
            return
        }
        /**
         * **缓存这张图**（2026-11-08 加）。
         *
         * 服务端限流，第 2 次取图就回 HTML —— 重试只能**复读这张图**。
         * 见 [lastVerifyCaptchaB64] 的说明。
         */
        lastVerifyCaptchaB64 = b64
        lastVerifyCaptchaMime = mime
        /**
         * **反爬页真弹验证码 → 显示输入区 + 弹窗提醒**（2026-11-09 加）。
         */
        state.shuake.captchaPromptVisible = true
        state.shuake.captchaAlertSeq += 1
        /**
         * ⚠️⚠️ **新图到了必须清空输入框**（2026-11-10 修「识别还是不准确」）。
         *
         * ## 实证
         *
         * 用户截图：验证码图上是 `EXPR` 一类，而输入框里填着 **`RNdd`** ——
         * `RNdd` 是**上一张图**的识别结果。
         *
         * 原因：收到新图时没清 `captchaInput`，输入框保留旧值；
         * 用户看到"图和框对不上"，以为识别不准，其实是被旧值骗了。
         *
         * ## 现在
         *
         * 每次新图到达先清空，等识别结果填进来（或用户手输）。
         */
        state.shuake.captchaInput = ""
        /**
         * **同时把图存进 UI 用的字段**（2026-11-09 修「弹窗里没有图」）。
         *
         * 弹窗读的是 `chapterCaptchaBytes`，而这条路径原来只把 base64 存到
         * `lastVerifyCaptchaB64` —— 于是弹窗里只有文字、图显示不出来。
         * 这里顺手解码存一份，弹窗就能直接显示。
         */
        try {
            state.shuake.chapterCaptchaBytes =
                android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
        } catch (e: Exception) {
            state.addLog("shuake", "debug", "验证码图解码失败：" + e.message)
        }
        /**
         * **把验证码原图存到 App 缓存目录**（2026-11-08 加，诊断用）。
         *
         * 排障时需要**人工核对**模型到底认对没有 —— 只有原图能给出答案。
         * 存到 `cacheDir/captcha/last.png`，用 adb pull 就能取出来看。
         * 只留最后一张，不堆积。
         */
        try {
            val dir = java.io.File(filesDir, "captcha").apply { mkdirs() }
            val f = java.io.File(dir, "last.png")
            f.writeBytes(android.util.Base64.decode(b64, android.util.Base64.DEFAULT))
            state.addLog(
                "shuake", "debug",
                "验证码原图已存：${f.absolutePath}（adb pull 可取）",
            )
        } catch (e: Exception) {
            state.addLog("shuake", "debug", "验证码原图保存失败：${e.message}")
        }
        /**
         * **反爬验证验证码 → 与章节验证码走同一套视觉模型 + 3 票投票**（2026-11-08 修）。
         *
         * ## 为什么改
         *
         * 原来这里硬编码用 `qwen3-omni-flash`（百炼），单模型、无投票、无预处理：
         * ```kotlin
         * val cfg = llmConfig().copy(model = if (providerId=="dashscope") "qwen3-omni-flash" else model)
         * val code = Regex("[0-9a-zA-Z]{4}").find(r.content)?.value
         * ```
         *
         * 而用户实际配的是 **tokenhub 的 `hy-vision-2.0-instruct`**（2026-11-08 §21.39 实测
         * 4/4 正确），百炼那个 Key 根本没配 → 识别质量差 → 一提交就被打到
         * `processVerify.ac?ucode=XXXX` 验证失败页，反复卡住。
         *
         * 实测症状：`识别结果：ASSP` / `FXWR` → 立刻跳 `processVerify.ac`。
         *
         * ## 现在
         *
         * 统一用 `captchaConfig()`（视觉模型）+ `buildCaptchaVariants`（多尺度）+ 3 票投票，
         * 和章节验证码完全一致 —— 一套代码，一种准确率。
         */
        val cfg = captchaConfig()
        if (cfg.apiKey.isBlank()) {
            state.addLog("shuake", "warn", "没配模型 Key，反爬验证码没法自动识别（去设置页填验证码 Key）")
            return
        }
        val attempt = pendingCaptchaAttempt
        state.addLog("shuake", "info", "正在识别反爬验证码（多尺度投票 · ${cfg.model}）…")
        Thread {
            try {
                /** base64 → jpeg 字节，走和章节验证码一样的预处理 + 投票。 */
                val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                val bmps = buildCaptchaVariants(bytes)
                if (bmps.isEmpty()) {
                    runOnUiThread { state.addLog("shuake", "warn", "验证码图片解码失败，请手输") }
                    return@Thread
                }
                val votes = mutableListOf<Pair<String, Boolean>>()
                for (v in bmps) {
                    val msg = top.xxtauto.app.llm.ChatMessage.userWithImage(
                        """
                        这是一个学习通图形验证码，**正好 4 个字符**，大小写字母/数字混合。
                        请严格按 JSON 输出，不要任何解释、不要 Markdown：
                        {"code":"你看到的4个字符","confidence":"high 或 low"}

                        要求：
                        - **大小写原样输出**（例如 `cQaK` 就输出 `cQaK`，绝对不要转成大写）
                        - 只输出 4 个字符，不要空格、不要标点
                        - ⚠️ 这些字符**极易混淆**，请特别分辨：
                          `c` 和 `e`（c 开口向右、e 有横杠）、
                          `Q` 和 `O` 或 `p`（Q 有尾巴）、
                          `i` 和 `l` 或 `1`、`S` 和 `5`、`Z` 和 `2`
                        - 图片上有一条斜穿的干扰线，那不是字符，请忽略
                        - 看不清就把 confidence 填 low，不要硬猜
                        """.trimIndent(),
                        android.util.Base64.encodeToString(v, android.util.Base64.NO_WRAP),
                        "image/jpeg",
                    )
                    val r = llmClient.chat(cfg = cfg, messages = listOf(msg), jsonMode = true)
                    if (r is LlmResult.Ok) votes.add(parseCaptchaVote(r.content))
                }

                if (votes.isEmpty()) {
                    /** 主模型全失败 → 换视觉模型再试一轮（2026-12-17 加：真机 22:14 全部失败，而 6.8-flash 认字形图 96/96）。 */
                    val alt = visionConfig()
                    if (alt.apiKey.isNotBlank() && alt.model != cfg.model) {
                        runOnUiThread { state.addLog("shuake", "info", "验证码主模型没结果，换 ${alt.model} 再试") }
                        for (v in bmps.take(2)) {
                            val msg2 = top.xxtauto.app.llm.ChatMessage.userWithImage(
                                "这是学习通图形验证码，正好 4 个字符（字母或数字，区分大小写，有斜穿干扰线）。只输出这 4 个字符，不要解释。",
                                android.util.Base64.encodeToString(v, android.util.Base64.NO_WRAP),
                                "image/jpeg",
                            )
                            val r2 = llmClient.chat(cfg = alt, messages = listOf(msg2), jsonMode = false)
                            if (r2 is LlmResult.Ok) {
                                val code2 = Regex("[0-9A-Za-z]{4}").find(r2.content)?.value ?: ""
                                if (code2.isNotEmpty()) votes.add(code2 to true)
                            }
                        }
                    }
                }
                if (votes.isEmpty()) {
                    runOnUiThread { state.addLog("shuake", "warn", "验证码识别全部失败，请手输") }
                    return@Thread
                }
                val codes = votes.map { it.first }.filter { it.isNotEmpty() }
                val best = codes.groupingBy { it }.eachCount().maxByOrNull { it.value }
                val winner = best?.key ?: ""
                val agreeCount = best?.value ?: 0
                /**
                 * ⚠️ **反爬验证码必须正好 4 位**（2026-11-08 修）。
                 *
                 * 那个表单是 `<input id="ucode" maxlength="4">` —— 只收 4 个字符。
                 * 原来这里写 `winner.length in 4..5`（照搬章节验证码的标准，
                 * 章节码确实是 4~5 位），结果模型给了 `XFWNK`（5 位）也被当"可信"提交，
                 * 必然被服务端打回。
                 */
                /**
                 * ⚠️ **提高可信门槛：5 票里至少 3 票一致**（2026-11-10 修「提交后循环弹窗」）。
                 *
                 * ## 实证
                 *
                 * 真机抓到一张图，上面清晰是 `XACP`，而模型给出 `YACP`（把 X 认成 Y），
                 * 当时是 `2/5 一致` —— 旧逻辑 `agreeCount >= 2` 就放行提交。
                 * 服务端当然拒绝，于是**又弹新验证码**，用户看到的就是"提交一次又出来，
                 * 根本刷不上课"。
                 *
                 * ## 现在
                 *
                 * 只有 **≥3 票**（严格多数）才自动提交；2 票及以下不提交，
                 * 直接换图重试 —— 宁可多试一次，也不要提交错码浪费一轮。
                 */
                val confident = agreeCount >= 3 && winner.length == 4

                runOnUiThread {
                    if (winner.isEmpty()) {
                        state.addLog("shuake", "warn", "验证码没识别出字符，请手输")
                        retryCaptchaLater(attempt + 1)
                    } else if (confident &&
                        /**
                         * **4.3.32：不再要求"自动刷课开着"才自动提交。**
                         *
                         * 用户要求「验证码让程序自己过，不行告诉我，我肉眼看完输入好自己提交」。
                         * 之前只在 `autoRunning` 或 phase=过验证码 时才自动交，
                         * 手动进章节遇到验证码时会停在"已识别，等你点提交"。
                         * 现在只要识别到了就交（最多 3 轮），3 轮不过才发通知转人工。
                         */
                        true
                    ) {
                        /**
                         * **无人值守：识别到就自动交**（2026-12-17 加）。
                         *
                         * 用户原话：后台刷课弹了验证码根本没人知道，挂一天白挂。
                         * 所以自动刷课开着时不再"填进弹窗等人点"，直接提交；
                         * 交错了服务端会再发一张新图，就再走一遍，最多 6 轮。
                         */
                        val nowAuto = System.currentTimeMillis()
                        if (nowAuto - autoCaptchaLastAt > 180_000L) autoCaptchaTries = 0
                        autoCaptchaLastAt = nowAuto
                        autoCaptchaTries += 1
                        if (autoCaptchaTries <= 3) {
                            state.shuake.captchaInput = winner
                            state.addLog(
                                "shuake", "info",
                                "验证码自动识别：$winner（$agreeCount/${votes.size} 一致）→ 自动提交（第 $autoCaptchaTries 次）",
                            )
                            autoSubmitVerifyCode(winner)
                            return@runOnUiThread
                        }
                        state.addLog("shuake", "warn", "验证码连续 3 次没通过 → 停止自动，转人工（并发通知提醒）")
                        state.showShuakeWeb = true
                        state.shuake.statusText = "验证码自动识别 3 次没通过，请手动输一次（自动刷课已暂停）"
                        pauseAutoForCaptcha("自动识别 3 次没通过，点开 App 手动输一次就能继续刷")
                        /**
                         * ⚠️⚠️ **只填值，不自动提交**（2026-11-10 改，修「提交后循环弹窗」）。
                         *
                         * ## 为什么不再自动提交
                         *
                         * 这段反爬验证码的图**笔画严重扭曲**，实测模型会把
                         * `XACP` 认成 `YACP`（`2/5 一致`）、`QmQC` 认成 `QmQC` 也可能错。
                         *
                         * 自动提交一旦认错 → 服务端拒绝 → 又弹新图 → 再认再错 →
                         * **无限循环，用户完全刷不上课**（用户原话：
                         * 「这个验证码提交一次又出来，根本刷不上课呀」）。
                         *
                         * ## 现在
                         *
                         * 识别结果**只填进弹窗输入框**，让用户核对一眼 ——
                         * 对了直接点「提交」，错了改一个字。人眼一秒的事，
                         * 比自动提交错了再重来快得多。
                         *
                         * 弹窗本身就在眼前（含验证码大图），核对成本极低。
                         */
                        state.shuake.captchaInput = winner
                        state.addLog(
                            "shuake", "info",
                            "反爬验证码已识别：$winner（$agreeCount/${votes.size} 一致）—— " +
                                "已填入弹窗，请核对后点「提交」",
                        )
                        state.shuake.statusText = "识别到 $winner，请核对后点「提交」"
                    } else {
                        /**
                         * ⚠️ **不可信时不再自动换图重试**（2026-11-10 改）。
                         *
                         * 每次"换图重试"都是一次新请求 → 又可能触发反爬 → 死循环。
                         * 而且验证码图扭曲严重，多试几次也未必对。
                         *
                         * 现在：把模型猜的填进去（哪怕不准），让用户看着图改。
                         */
                        if (winner.isNotEmpty()) {
                            state.shuake.captchaInput = winner
                        }
                        state.addLog(
                            "shuake", "warn",
                            "反爬验证码不确定（$winner / $agreeCount/${votes.size} 一致）—— " +
                                "请照着弹窗里的图手动核对/输入",
                        )
                        state.shuake.statusText = "请照图手动输入验证码"
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    state.addLog(
                        "shuake", "warn",
                        "验证码识别异常：${e.message?.take(60)} —— 请照图手动输入",
                    )
                    state.shuake.statusText = "请照图手动输入验证码"
                }
            }
        }.start()
    }

    /**
     * **自动提交反爬验证码**（2026-12-17 加，修「后台刷课弹验证码没人知道」）。
     *
     * 无人值守时用户看不到弹窗：识别到就直接交，交错了服务端会发新图再来一轮，
     * 连续多轮不通过才把网页显示出来交给人。参数与弹窗「提交」按钮完全一致。
     */
    private fun autoSubmitVerifyCode(code: String) {
        val c = state.shuake.selectedCourse
        val ch = state.shuake.selectedChapter
        if (c == null || ch == null) {
            state.addLog("shuake", "warn", "自动提交验证码：课程/章节信息缺失，转人工")
            state.showShuakeWeb = true
            return
        }
        state.shuake.captchaPromptVisible = false
        state.shuake.captchaDialogShowing = false
        state.shuake.phase = "过验证码"
        state.shuake.statusText = "正在自动提交验证码…"
        shell.sendCommand(
            "shuakeSubmitAny",
            org.json.JSONObject()
                .put("code", code.trim())
                .put("courseId", c.courseId)
                .put("clazzId", c.clazzId)
                .put("chapterId", ch.chapterId)
                .put("cpi", c.cpi)
                .toString(),
        )
    }
    /** 过 2 秒换个新图重试（同一张图重试没意义，服务端会换）。 */
    private fun retryCaptchaLater(next: Int) {
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            autoSolveVerifyCaptcha(next)
        }, 2000L)
    }
    /**
     * **执行「AI 作答」**（2026-11-14 抽出，供 UI 与调试广播共用）。
     *
     * ## 为什么抽出来
     *
     * 原来逻辑内联在 `onSolve = { ... }` 里，只能靠点屏幕触发。
     * 而排障时列表会滚动、折叠状态会变、「让 AI 做」按钮还要
     * `triageKnown && triageAuto > 0` 才出现 —— **每次点坐标都点不准**。
     *
     * 抽成方法后：
     * - UI 按钮 → `onSolve = { startSolveInternal() }`
     * - ADB 广播 → `am broadcast -a top.xxtauto.app.DEBUG --es cmd solve`
     *
     * 两者走**完全相同**的链路，测出来的结果可信。
     */
    private fun startSolveInternal() {
        // ① 采集整卷（注入脚本在答题页里同源 fetch 逐题取）
        // ② → ③ 拿到题目后调模型 → ④ 生成草稿 → ⑤ 切到预览页
        if (state.solving) return
        state.solveRequested = true
        state.solving = true
        state.solvingStartedAt = System.currentTimeMillis()
        state.solveError = null
        state.solveFailures = emptyList()
        state.solveStatus = null
        /**
         * ⚠️ **作答看门狗**（2026-11-13 加，修「一上午都显示作答中」）。
         *
         * `solving=true` 一开始就置上，但真正调模型要等：
         * 打开作业页 → 注入脚本采集整卷 → `onPaperReady` 回调 → `runSolve()`。
         * 这条链**任何一环没回来**，`solving` 就永远是 true。
         *
         * 3 分钟还没结束 → 自动复位 + 明确报错，并告诉你卡在哪一步。
         */
        scheduleSolveWatchdog()
        state.solvingStage = "准备中"
        /**
         * ⚠️ **先看横幅这份作业有没有真正采集过**（2026-11-12 修「0 题能做」）。
         *
         * `paperQuestions` 是全局残留（可能是上一份扫过的简答题），
         * 横幅显示的"16 题能做"却来自当前作业的题型估算 ——
         * 直接 runSolve 会对着上一份的题报「没有能自动作答的题目」。
         */
        val ref = state.triageWorkRef
        if (ref != null && state.paperWorkRef != ref) {
            markSolveStage("正在打开作业页（等整卷采集回调）")
            shell.openTaskWork(ref)
        } else if (state.paperQuestions.isEmpty()) {
            markSolveStage("正在采集整卷（等注入脚本回调）")
            val expected = state.paperTotal.takeIf { it > 0 }
            shell.collectPaper(expected)
        } else {
            markSolveStage("题目已有，直接调模型")
            runSolve()
        }
    }

    /**
     * **调试广播入口**（2026-11-14 加，只在 debug 构建生效）。
     *
     * ## 用法
     * ```
     * adb shell am broadcast -a top.xxtauto.app.DEBUG --es cmd solve
     * adb shell am broadcast -a top.xxtauto.app.DEBUG --es cmd scan
     * adb shell am broadcast -a top.xxtauto.app.DEBUG --es cmd status
     * ```
     *
     * ## 为什么需要
     *
     * 触发「AI 作答」本来只能靠 ADB 点屏幕坐标，而列表会滚动、
     * 折叠状态会变、按钮还要求 `triageKnown && triageAuto > 0` 才出现 ——
     * 每次排障都要试好几轮点坐标，非常低效。
     *
     * 有了这个入口，一条命令触发全链路，**正式包不受影响**。
     */
    private fun registerDebugReceiver() {
        /**
         * 用 applicationInfo 的 debuggable 标志判断，避免依赖 BuildConfig 导入。
         *
         * ⚠️ **临时放开 release 包**（2026-11-15）：排障「作业已完成，无法提交」
         * 需要在**已登录学习通的正式包**里抓详情页 HTML —— debug 包没登录态抓不到。
         *
         * 排障完成后应改回 `if (!debuggable) return`。
         */
        val debuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        @Suppress("UNUSED_VARIABLE")
        val allowReleaseForDiag = true
        if (!debuggable && !allowReleaseForDiag) return
        try {
            val recv = object : android.content.BroadcastReceiver() {
                override fun onReceive(
                    context: android.content.Context?,
                    intent: android.content.Intent?,
                ) {
                    val cmd = intent?.getStringExtra("cmd") ?: return
                    state.addLog("debug", "info", "收到调试命令：$cmd")
                    when (cmd) {
                        "solve" -> startSolveInternal()
                        "scan" -> scanner?.start()
                        "status" -> shell.sendCommand("shuakeStatus", "{}")
                        /**
                         * **诊断「重做」接口**（2026-11-15 加，临时排障）。
                         *
                         * 正式提交报「作业已完成，无法提交」——
                         * 需要先点页面的「重做」按钮重置状态。
                         * 这条命令把详情页里的 redo() JS / 按钮 / 请求路径打出来。
                         *
                         * 用法（url 从日志里的 task-work?taskrefId=... 复制）：
                         * ```
                         * adb shell am broadcast -a top.xxtauto.app.DEBUG --es cmd diagRedo \
                         *   --es url "https://mooc1-api.chaoxing.com/mooc-ans/work/phone/task-work?..."
                         * ```
                         */
                        "diagRedo" -> {
                            val u = intent?.getStringExtra("url") ?: ""
                            if (u.isBlank()) {
                                state.addLog("debug", "warn", "diagRedo 需要 --es url")
                            } else {
                                shell.sendCommand(
                                    "diagRedo",
                                    org.json.JSONObject().put("url", u).toString(),
                                )
                            }
                        }
                        /** 查当前作业的真实提交状态（排障「作业已完成，无法提交」）。 */
                        "checkWork" -> shell.sendCommand("checkWorkState", "{}")
                        /** 在详情页点「重做」按钮（重置作业状态）。 */
                        "clickRedo" -> shell.sendCommand("clickRedo", "{}")
                        /** dump 当前页的题目容器候选结构（排障「整卷采集到 0 题」）。 */
                        "dumpContainers" -> shell.sendCommand("dumpContainers", "{}")
                        /** 在答题页 fetch 自己并用采集选择器数命中（更直接）。 */
                        "probeDom" -> shell.sendCommand("probeAnswerDom", "{}")
                        /**
                         * **关掉「详情页自动跳答题页」**（排障用）。
                         *
                         * 已交作业打开详情页会立刻 `status=1` 跳去答题页，
                         * 导致「重做」按钮来不及点。关掉自动跳转就能停在详情页。
                         */
                        "noAutoJump" -> shell.sendCommand(
                            "setAutoAdvance",
                            org.json.JSONObject().put("enabled", false).toString(),
                        )
                        /** 打开「详情页自动跳」 */
                        "allowAutoJump" -> shell.sendCommand(
                            "setAutoAdvance",
                            org.json.JSONObject().put("enabled", true).toString(),
                        )
                        /** 抓当前页面（含 redo 片段），用于排障「作业已完成，无法提交」。 */
                        "dumpPage" -> shell.sendCommand("dumpCurrentPage", "{}")
                        /**
                         * **实验：用页面原生 submitForm(false) 真提交**。
                         *
                         * ⚠️ 会真的交分。用法：`--es cmd nativeSubmit --ez confirm true`
                         */
                        "nativeSubmit" -> {
                            val ok = intent?.getBooleanExtra("confirm", false) ?: false
                            shell.sendCommand(
                                "tryNativeSubmit",
                                org.json.JSONObject().put("confirm", ok).toString(),
                            )
                        }
                        /**
                         * **直接打开作业详情页**（`task-work`，不是答题页）。
                         *
                         * 「重做」按钮只在详情页上，答题页没有。
                         * 用 `--es taskrefId 58252448 ...` 传参。
                         */
                        "openDetail" -> {
                            val id = intent?.getStringExtra("taskrefId") ?: ""
                            val cid = intent?.getStringExtra("courseId") ?: ""
                            val clz = intent?.getStringExtra("clazzId") ?: ""
                            val uid = intent?.getStringExtra("userId") ?: ""
                            val enc = intent?.getStringExtra("encTask") ?: ""
                            if (id.isBlank() || cid.isBlank()) {
                                state.addLog("debug", "warn", "openDetail 需要 taskrefId + courseId")
                            } else {
                                val ref = top.xxtauto.app.app.WorkRef(
                                    taskrefId = id,
                                    courseId = cid,
                                    clazzId = clz,
                                    userId = uid,
                                    encTask = enc,
                                )
                                shell.openTaskWork(ref)
                            }
                        }
                        /**
                         * **打印选项 DOM 真面目**（2026-11-29 加）。
                         *
                         * 用来定位「确认答案页只显示 A. B.、没有选项内容」。
                         * 打的是**采集用的同一套选择器**读出来的原始结果。
                         */
                        "dumpOptions" -> shell.sendCommand("dumpOptions", "{}")
                        else -> state.addLog("debug", "warn", "未知调试命令：$cmd")
                    }
                }
            }
            val filter = android.content.IntentFilter("top.xxtauto.app.DEBUG")
            /**
             * ⚠️⚠️ **必须用 RECEIVER_EXPORTED**（2026-11-29 修「广播收不到」）。
             *
             * 之前用 `RECEIVER_NOT_EXPORTED` —— API 33+ 上 **adb 发的广播进不来**，
             * 表现是 `am broadcast` 返回 `result=0` 但 App 里毫无反应，
             * 排障时一度以为命令名写错了。
             *
             * `RECEIVER_NOT_EXPORTED` 的语义是「只有本 App 能发」，
             * 而 `adb shell am broadcast` 是**外部进程** → 被系统挡掉。
             *
             * 安全边界：action 是本 App 私有字符串 `top.xxtauto.app.DEBUG`，
             * 只有本机的 adb 能触发，且只调内部调试命令。
             */
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(
                    recv, filter, android.content.Context.RECEIVER_EXPORTED,
                )
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(recv, filter)
            }
        } catch (e: Exception) {
            state.addLog("debug", "warn", "调试广播注册失败：${e.message}")
        }
    }

    /**
     * 整卷拿到后调模型生成答案草稿（M2.4）。
     *
     * 只处理**能自动作答**的题；人工题不进模型（省 token，也避免模型瞎编）。
     */
    private fun runSolve() {
        /**
         * ⚠️⚠️ **看门狗必须放在 runSolve 里**（2026-11-13 修「批量处理卡一上午」）。
         *
         * ## 之前漏掉的路径
         *
         * `scheduleSolveWatchdog()` 只写在 `onSolve`（用户点「让 AI 做」）里。
         * 但**队列模式**是 `QueueRunner.solve = { runSolve() }` 直接调进来的，
         * 根本不经过 `onSolve` → 看门狗从来没挂上。
         *
         * 用户截图：「批量处理中: 0/1 《平时考核2》· 作答中」卡一上午 ——
         * 正是队列路径。队列在 `已采集 → 作答中` 时调 solve()，
         * 然后死等 runSolve 末尾的 queueRunner.step()；
         * 任何一步没回来就永久卡住。
         *
         * ## 现在
         *
         * 无论单份还是队列，只要进 runSolve 就挂看门狗 + 记开始时间。
         */
        if (state.solvingStartedAt <= 0) {
            state.solvingStartedAt = System.currentTimeMillis()
        }
        scheduleSolveWatchdog()
        markSolveStage("调用模型中")
        val questions = state.paperQuestions
        /**
         * ⚠️ **不要用「题干有文字」过滤**（2026-11-13 修「15 道单选全要人工」）。
         *
         * 原来 `it.auto && it.stem.isNotBlank()` —— 但「有文字 + 带图」的题
         * （题干配统计图/表格，`stemImages` 非空）`auto=true` 却因为
         * 文字判空逻辑被漏掉；反过来「只有图没文字」的扫描卷题也被排除。
         *
         * 现在：`auto` 且（有文字 或 有图 URL）都要进模型。
         */
        val autoQs = questions.filter {
            it.auto && (it.stem.isNotBlank() || it.stemImages.isNotEmpty())
        }
        if (autoQs.isEmpty()) {
            cancelSolveWatchdog()
            state.solving = false
            /**
             * ⚠️⚠️ **区分「没采到题」和「全是人工题」**（2026-11-29 修「AI 作答好久没显示完成」）。
             *
             * ## 原来的 bug
             *
             * 两种情况都只打一句「无可自动作答的题，跳过模型调用」，
             * 用户看到的就是**什么都没发生**（既不报错也不显示完成）。
             *
             * 实测案例《大数据编程技术作业二》：
             * ```
             * [paper] 整卷采集到 0 题（页面可能不是答题页）
             * [inject] 整卷采集完成：0 题  警告：第 1 题没解析出内容；只抓到 0/21 题
             * [llm] 无可自动作答的题，跳过模型调用
             * ```
             * —— 实际是**打开了失效的作业页**（taskrefId 过期），
             * 用户看到的却是「AI 作答了好久都没显示完成」。
             *
             * ## 现在
             *
             * - 一道题都没采到 → **明确报错**（多半是打开的页面不对），
             *   提示用户点「刷新」重新拉列表
             * - 采到了题但全是人工 → 照旧，但文案说清楚「有几道题要你自己做」
             */
            if (questions.isEmpty()) {
                state.solveError =
                    "没读到这份作业的题目（可能作业页面已失效）—— 点「刷新」重新拉一次作业列表再试"
                state.addLog(
                    "llm", "error",
                    "整卷采集到 0 题：作业页面打不开或已失效 —— " +
                        "请点「刷新」重新拉取作业列表（taskrefId 每次刷新都会变）",
                )
            } else {
                state.solveError = "这份作业 ${questions.size} 道题都要你自己做（AI 没把握）"
                state.addLog(
                    "llm", "warn",
                    "共 ${questions.size} 道题，可自动作答 0 道 —— 跳过模型调用",
                )
            }
            // 队列模式下：让队列继续下一份
            if (state.queueRunning) {
                queueRunner.step()
            }
            // 随课做题：没有可自动的题 → 跳过本节测验、继续刷课（FR-09c）
            state.onSolveFinished?.invoke()
            return
        }
        val solveQs = autoQs.map {
            SolveQuestion(
                qid = it.qid,
                type = it.type,
                stem = it.stem,
                options = it.options.map { o -> SolveOption(o.value, o.label) },
                blanks = it.blanks,
                score = it.score,
                stemImages = it.stemImages,
            )
        }
        /**
         * ⚠️⚠️ **图片下载改为后台线程 + 并发**（2026-11-13 修「AI 作答很慢」）。
         *
         * ## 原来为什么慢
         *
         * ① **在主线程串行下载** —— `solveQs.map { fetch(...) }` 直接在
         *    `runSolve()` 里跑，而 `runSolve()` 是 Compose 回调调进来的（主线程）。
         *    15 题 × 每张至少 300ms 节流 ⇒ 光下载就 4.5 秒起步，
         *    加上网络往返十几秒，**这期间整个 UI 卡死**。
         * ② **每题只下第一张** —— `stemImages.first()`，但采集到的是 3 张，
         *    模型只看到 1/3 的图，判定自然不准。
         *
         * ## 现在
         *
         * - 整段放到后台线程（UI 立刻可用）
         * - **并发 6 路**下载（`Pool`），比串行快数倍
         * - 每题取**前 2 张**（信息量与耗时折中）
         */
        markSolveStage("下载题干图（并发）")
        val solveQsWithImgs = java.util.Collections.synchronizedList(
            mutableListOf<SolveQuestion>(),
        )
        /** 原图字节缓存（qid → 前 2 张 raw）——视觉失败时本地 OCR 兜底用。 */
        val rawByQid = java.util.concurrent.ConcurrentHashMap<String, List<ByteArray>>()
        run {
            val pool = java.util.concurrent.Executors.newFixedThreadPool(6)
            val futures = solveQs.map { q ->
                pool.submit {
                    val withImg = if (q.stemImages.isEmpty()) {
                        q
                    } else {
                        /**
                         * **全部题干图都下载**（2026-11-14 改，不再限 2 张）：
                         * 实测图片题的第 2/3 张是**选项图**（选项文字在图里），
                         * 只发第一张会让模型瞎猜 —— 错误率高的根因。
                         */
                        val parts = q.stemImages.mapNotNull { url ->
                            try {
                                val resp = top.xxtauto.app.net.SimpleHttp
                                    .fetchPageWithWebViewCookies(url, paceGapMs = 0)
                                val bytes = resp.body
                                /**
                                 * ⚠️ **不能用「> 1000 字节」判成功**（2026-11-14 修）。
                                 *
                                 * 实测：学习通的题干图经常只有几百字节 ——
                                 * `mooc1-api.chaoxing.com/ananas/latex/p/865` → HTTP 200, **158 字节** PNG；
                                 * `p.ananas.chaoxing.com/star3/origin/xxx.png` → HTTP 200, **421 字节**。
                                 *
                                 * 老判断把这些**完全正常的图**判成「题干图下载失败（HTTP 200）」，
                                 * 于是图片题没有图 → 视觉模型瞎猜 → 答案错。
                                 *
                                 * 现在：只要求「有内容」（> 64 字节）且**文件头像图片**
                                 * （PNG/JPEG/GIF/WEBP，或 content-type 以 image 开头），
                                 * 防止把 HTML 错误页当图片发给模型。
                                 */
                                val looksLikeImage = bytes.size > 64 && (
                                    bytes.size > 4 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() ||
                                        bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() ||
                                        bytes.size > 3 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() ||
                                        bytes.size > 12 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() ||
                                        resp.contentType.startsWith("image/")
                                    )
                                if (resp.isOk && bytes.size > 64 && looksLikeImage) {
                                    val mime = when {
                                        resp.contentType.startsWith("image/") -> resp.contentType
                                        bytes.size > 4 &&
                                            bytes[0] == 0x89.toByte() &&
                                            bytes[1] == 'P'.code.toByte() -> "image/png"
                                        else -> "image/jpeg"
                                    }
                                    /**
                                     * ⚠️ **图片题用轻量增强，不二值化**（2026-11-13 加）。
                                     *
                                     * 题干图是统计图表（有坐标轴/图例/灰阶），
                                     * 复用验证码那套二值化会把灰阶压没、反而更难认。
                                     * 这里只做「小图放大 + 控制体积」，保持彩色原貌。
                                     */
                                    val enhanced = enhanceImageForVision(bytes)
                                    val b64 = if (enhanced != null) {
                                        enhanced
                                    } else {
                                        /** 增强失败就退回原图 base64，别让整题丢掉。 */
                                        android.util.Base64.encodeToString(
                                            bytes, android.util.Base64.NO_WRAP,
                                        )
                                    }
                                    /**
                                     * **保留原图字节给本地 OCR 兜底**（2026-11-14 改）：
                                     * 视觉模型优先（OVH Qwen2.5-VL 读原图，实测验证码全对），
                                     * 只有视觉失败的题才用 ML Kit 本地 OCR 转文本重试。
                                     */
                                    rawByQid[q.qid] = (rawByQid[q.qid] ?: emptyList()) + bytes
                                    Triple(b64, mime, null as String?)
                                } else {
                                    state.addLog(
                                        "llm", "warn",
                                        "题干图下载失败（HTTP ${resp.code}）：$url",
                                    )
                                    null
                                }
                            } catch (e: Exception) {
                                state.addLog("llm", "warn", "题干图异常：${e.message?.take(60)}")
                                null
                            }
                        }
                        /**
                         * **OCR 成功 → 转文本题**：题干拼上 OCR 文字，
                         * 清掉图片字段 —— solveText 分块并发接管。
                         * 多张图时把每张的 OCR 结果按序拼接。
                         */
                        /** 视觉优先（2026-11-14 改）：图片题直接走视觉模型，OCR 只在视觉失败后兜底。 */
                        if (parts.isEmpty()) {
                            q
                        } else {
                            q.copy(
                                stemImageBase64 = parts.first().first,
                                stemImageMime = parts.first().second,
                                stemImageBase64Extra = parts.getOrNull(1)?.first,
                                /** 全部图都带上（2026-11-14）：选项文字在图里，少发一张就是瞎猜。 */
                                stemImageBase64List = parts.map { it.first },
                            )
                        }
                    }
                    solveQsWithImgs.add(withImg)
                    /**
                     * **把图写回 `state.paperQuestions`**（2026-11-13 加）。
                     *
                     * 图片题的题干内容全在图里，确认答案页必须能显示图，
                     * 用户才能核对 AI 的答案对不对。
                     */
                    val b64 = withImg.stemImageBase64
                    if (b64 != null) {
                        runOnUiThread {
                            state.paperQuestions = state.paperQuestions.map { item ->
                                if (item.qid == withImg.qid) {
                                    item.copy(
                                        stemImageBase64 = b64,
                                        stemImageMime = withImg.stemImageMime,
                                    )
                                } else {
                                    item
                                }
                            }
                        }
                    }
                }
            }
            pool.shutdown()
            /**
             * ⚠️⚠️ **必须在后台线程等待，不能阻塞主线程**（2026-11-29 修 ANR）。
             *
             * 实测 ANR 堆栈：
             *   MainActivity.runSolve -> ThreadPoolExecutor.awaitTermination
             *
             * `runSolve()` 由 Compose 回调调到主线程；在这里等 30 秒会直接 ANR，
             * 用户看到的就是「作答好久没完成」+ 界面卡死。
             */
            java.util.concurrent.Executors.newSingleThreadExecutor().execute {
                var finished = false
                try {
                    // 后台等（不阻塞 UI）。129 张图 × 6 并发约 100~170 秒，留 5 分钟
                    finished = pool.awaitTermination(300, java.util.concurrent.TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                state.addLog(
                    "llm", "debug",
                    "题干图下载${if (finished) "完成" else "超时（用已下载的）"}：" +
                        "${solveQsWithImgs.size}/${solveQs.size} 题",
                )
                runOnUiThread {
                    continueSolveAfterImages(solveQs, solveQsWithImgs, rawByQid)
                }
            }
            return // 主线程立即返回，后续在 continueSolveAfterImages 里
        }
        /** 并发下顺序会乱，按原题序重排，保证 qid 对齐。 */
        val ordered = solveQs.map { q -> solveQsWithImgs.firstOrNull { it.qid == q.qid } ?: q }
        state.addLog("llm", "info", "开始调用模型：${solveQsWithImgs.size} 道题（其中图片题 ${solveQsWithImgs.count { it.stemImageBase64 != null }}）")
        state.bgTaskStart("AI 正在自动答题", AppTab.Preview)
        /** **已用时间 + 分块进度**（2026-11-12 加）：让"慢"看得见——用户能知道卡了多久、进行到哪。 */
        val solveStartedAt = System.currentTimeMillis()
        val progressHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val progressTicker = object : Runnable {
            override fun run() {
                if (!state.solving) return
                val sec = (System.currentTimeMillis() - solveStartedAt) / 1000
                state.bgTaskProgress("正在生成 ${solveQsWithImgs.size} 道题的答案…（已用 ${sec}s，模型慢时属正常）")
                progressHandler.postDelayed(this, 3000)
            }
        }
        progressHandler.postDelayed(progressTicker, 3000)
        Thread {
            /**
             * ⚠️ **异常兜底**（2026-11-13 加）：`Solver.solve` 若抛异常（线程被杀、
             * OOM、JSON 构造崩），线程会直接死掉，`solving` 永远 true ——
             * 看门狗虽会兜住，但要等 3 分钟。这里立即复位并报错。
             */
            val outcome = try {
                Solver.solve(llmClient, llmConfig(), ordered, visionConfig(), visionFallbacks()) { done, total ->
                    val sec = (System.currentTimeMillis() - solveStartedAt) / 1000
                    runOnUiThread {
                        if (state.solving) {
                            state.bgTaskProgress("模型进度 $done/$total 块（已用 ${sec}s）")
                        }
                    }
                }
            } catch (e: Exception) {
                progressHandler.removeCallbacks(progressTicker)
                cancelSolveWatchdog()
                runOnUiThread {
                    state.solving = false
                    state.solveRequested = false
                    state.solveError = "作答异常：${e.message?.take(80) ?: e.javaClass.simpleName}"
                    state.addLog("llm", "error", "作答线程异常：" + (e.message ?: ""))
                    state.bgTaskAbort()
                }
                return@Thread
            }
            progressHandler.removeCallbacks(progressTicker)
            cancelSolveWatchdog()

            /**
             * ⚠️⚠️ **视觉失败的图片题 → 本地 OCR 重试**（2026-11-14 加）。
             *
             * 主路径：OVH Qwen2.5-VL-72B 读原图（准确率首选）。
             * 兜底：视觉失败（配额耗尽/429/超时/识别为空）的题，
             * 用 ML Kit 本地 OCR 把原图读成文字 → 转文本题 → 主模型重答一轮，
             * 合并回最终草稿 —— 两层能力互补，尽量不让图片题空着。
             */
            var finalOutcome = outcome
            runCatching {
                val failedImgQids = outcome.drafts
                    .filter { it.source == "manual" && rawByQid.containsKey(it.qid) }
                    .map { it.qid }
                if (failedImgQids.isNotEmpty()) {
                    runOnUiThread {
                        state.bgTaskProgress("视觉失败 ${failedImgQids.size} 题 → 本地 OCR 重试…")
                    }
                    val retryQs = failedImgQids.mapNotNull { qid ->
                        val base = ordered.firstOrNull { it.qid == qid } ?: return@mapNotNull null
                        val ocrText = rawByQid[qid]
                            ?.mapNotNull { raw -> runCatching { ocrChineseSync(raw) }.getOrNull() }
                            ?.filter { it.isNotBlank() && it.length >= 15 }
                            ?.joinToString("\n")
                            ?.take(800) ?: return@mapNotNull null
                        base.copy(
                            stem = (base.stem.ifBlank { "" } + "\n" + ocrText).trim(),
                            stemImageBase64 = null,
                            stemImageBase64Extra = null,
                        )
                    }
                    if (retryQs.isNotEmpty()) {
                        state.addLog("llm", "info", "本地 OCR 重试 ${retryQs.size} 题（视觉失败兜底）")
                        val ocrOutcome = Solver.solve(llmClient, llmConfig(), retryQs) { _, _ -> }
                        runOnUiThread {
                            state.drafts = state.drafts.map { d ->
                                ocrOutcome.drafts.firstOrNull { it.qid == d.qid && it.source == "ai" } ?: d
                            }
                        }
                        finalOutcome = SolveOutcome(
                            drafts = outcome.drafts.map { d ->
                                ocrOutcome.drafts.firstOrNull { it.qid == d.qid && it.source == "ai" } ?: d
                            },
                            complete = outcome.drafts.all { it.source == "ai" && it.answer.isNotBlank() },
                            promptTokens = outcome.promptTokens + ocrOutcome.promptTokens,
                            completionTokens = outcome.completionTokens + ocrOutcome.completionTokens,
                            latencyMs = outcome.latencyMs,
                            error = null,
                        )
                    }
                }
            }

            runOnUiThread {
                markSolveStage("模型已返回，整理答案")
                state.solving = false
                state.drafts = finalOutcome.drafts
                state.solveTokens = finalOutcome.promptTokens + finalOutcome.completionTokens
                /**
                 * **逐题失败明细入库**（2026-11-13 加）。
                 *
                 * 用户要求：「失败说清楚原因是啥（红色小字或弹窗，样式交给 kimi 设计）」。
                 * 这里只准备「哪题、为什么」，怎么展示交给 UI 层。
                 */
                state.solveFailures = finalOutcome.failures.map { f ->
                    /** 显示「第 N 题」比裸 qid 友好。 */
                    val idx = finalOutcome.drafts.indexOfFirst { it.qid == f.qid }
                    val label = if (idx >= 0) "第 ${idx + 1} 题" else f.qid
                    label to f.message
                }
                if (finalOutcome.failures.isNotEmpty()) {
                    state.addLog(
                        "llm", "warn",
                        "作答失败 ${finalOutcome.failures.size} 题：" +
                            finalOutcome.failures.take(5).joinToString("；") { "${it.qid}=${it.kind}" },
                    )
                }
                if (finalOutcome.error != null) {
                    state.solveError = finalOutcome.error
                    state.addLog("llm", "error", "作答失败：${finalOutcome.error}")
                    /**
                     * ⚠️ **失败也要收尾 + 推进队列**（2026-11-13 修「批量 0/1 卡死」）。
                     * 之前失败分支只报错，`solving` 没复位、看门狗没取消、队列没推进——
                     * 队列项永远停在「作答中」（实测 401 后卡 6 分钟没动）。
                     */
                    cancelSolveWatchdog()
                    state.solving = false
                    state.solveRequested = false
                    state.bgTaskAbort()
                    if (state.queueRunning) {
                        queueRunner.failCurrent("AI 作答失败：${finalOutcome.error}")
                    }
                } else {
                    val ok = finalOutcome.drafts.count { it.source == "ai" }
                    state.solveStatus =
                        "生成完成：${finalOutcome.drafts.size} 题里 $ok 题有可用答案" +
                            "（${finalOutcome.latencyMs}ms，${state.solveTokens} tokens）"
                    state.addLog("llm", "info", state.solveStatus ?: "")
                    /**
                     * 记录「这份作业 AI 做过 + 还有几道空题」（2026-11-05 需求2）。
                     *
                     * 为什么要在这里记：这是唯一知道「AI 给了几个答案」的时刻。
                     * 用户需要这份信息来找回「做了一半的作业」。
                     */
                    recordBlankState(finalOutcome.drafts)
                    state.bgTaskFinish(
                        "答题完成",
                        state.solveStatus ?: "AI 已生成答案",
                    )
                    // 随课做题：不抢屏到「确认」，留在刷课页无感做题（2026-12-17 用户要求）
                    if (!inShuakeWork()) state.tab = AppTab.Preview
                    // 队列模式下：模型已返回 → 推进到「待确认」
                    if (state.queueRunning) {
                        queueRunner.step()
                    }
                    // 随课做题：模型已返回 → Runner 决定提交/暂存/回刷课（FR-09c）
                    state.onSolveFinished?.invoke()
                }
            }
        }.start()
    }

    /**
     * **图片下载完成后继续模型调用**（2026-11-29 抽出，修 ANR）。
     *
     * 由 [runSolve] 在后台下载完成后 `runOnUiThread` 调用。
     * 原 runSolve 里这段代码已成死代码（下载启动后 `return`）。
     */
    private fun continueSolveAfterImages(
        solveQs: List<SolveQuestion>,
        solveQsWithImgs: List<SolveQuestion>,
        rawByQid: java.util.concurrent.ConcurrentHashMap<String, List<ByteArray>>,
    ) {
        /** 并发下顺序会乱，按原题序重排，保证 qid 对齐。 */
        val ordered = solveQs.map { q -> solveQsWithImgs.firstOrNull { it.qid == q.qid } ?: q }
        state.addLog("llm", "info", "开始调用模型：${solveQsWithImgs.size} 道题（其中图片题 ${solveQsWithImgs.count { it.stemImageBase64 != null }}）")
        state.bgTaskStart("AI 正在自动答题", AppTab.Preview)
        /** **已用时间 + 分块进度**（2026-11-12 加）：让"慢"看得见——用户能知道卡了多久、进行到哪。 */
        val solveStartedAt = System.currentTimeMillis()
        val progressHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val progressTicker = object : Runnable {
            override fun run() {
                if (!state.solving) return
                val sec = (System.currentTimeMillis() - solveStartedAt) / 1000
                state.bgTaskProgress("正在生成 ${solveQsWithImgs.size} 道题的答案…（已用 ${sec}s，模型慢时属正常）")
                progressHandler.postDelayed(this, 3000)
            }
        }
        progressHandler.postDelayed(progressTicker, 3000)
        Thread {
            /**
             * ⚠️ **异常兜底**（2026-11-13 加）：`Solver.solve` 若抛异常（线程被杀、
             * OOM、JSON 构造崩），线程会直接死掉，`solving` 永远 true ——
             * 看门狗虽会兜住，但要等 3 分钟。这里立即复位并报错。
             */
            val outcome = try {
                Solver.solve(llmClient, llmConfig(), ordered, visionConfig(), visionFallbacks()) { done, total ->
                    val sec = (System.currentTimeMillis() - solveStartedAt) / 1000
                    runOnUiThread {
                        if (state.solving) {
                            state.bgTaskProgress("模型进度 $done/$total 块（已用 ${sec}s）")
                        }
                    }
                }
            } catch (e: Exception) {
                progressHandler.removeCallbacks(progressTicker)
                cancelSolveWatchdog()
                runOnUiThread {
                    state.solving = false
                    state.solveRequested = false
                    state.solveError = "作答异常：${e.message?.take(80) ?: e.javaClass.simpleName}"
                    state.addLog("llm", "error", "作答线程异常：" + (e.message ?: ""))
                    state.bgTaskAbort()
                }
                return@Thread
            }
            progressHandler.removeCallbacks(progressTicker)
            cancelSolveWatchdog()

            /**
             * ⚠️⚠️ **视觉失败的图片题 → 本地 OCR 重试**（2026-11-14 加）。
             *
             * 主路径：OVH Qwen2.5-VL-72B 读原图（准确率首选）。
             * 兜底：视觉失败（配额耗尽/429/超时/识别为空）的题，
             * 用 ML Kit 本地 OCR 把原图读成文字 → 转文本题 → 主模型重答一轮，
             * 合并回最终草稿 —— 两层能力互补，尽量不让图片题空着。
             */
            var finalOutcome = outcome
            runCatching {
                val failedImgQids = outcome.drafts
                    .filter { it.source == "manual" && rawByQid.containsKey(it.qid) }
                    .map { it.qid }
                if (failedImgQids.isNotEmpty()) {
                    runOnUiThread {
                        state.bgTaskProgress("视觉失败 ${failedImgQids.size} 题 → 本地 OCR 重试…")
                    }
                    val retryQs = failedImgQids.mapNotNull { qid ->
                        val base = ordered.firstOrNull { it.qid == qid } ?: return@mapNotNull null
                        val ocrText = rawByQid[qid]
                            ?.mapNotNull { raw -> runCatching { ocrChineseSync(raw) }.getOrNull() }
                            ?.filter { it.isNotBlank() && it.length >= 15 }
                            ?.joinToString("\n")
                            ?.take(800) ?: return@mapNotNull null
                        base.copy(
                            stem = (base.stem.ifBlank { "" } + "\n" + ocrText).trim(),
                            stemImageBase64 = null,
                            stemImageBase64Extra = null,
                        )
                    }
                    if (retryQs.isNotEmpty()) {
                        state.addLog("llm", "info", "本地 OCR 重试 ${retryQs.size} 题（视觉失败兜底）")
                        val ocrOutcome = Solver.solve(llmClient, llmConfig(), retryQs) { _, _ -> }
                        runOnUiThread {
                            state.drafts = state.drafts.map { d ->
                                ocrOutcome.drafts.firstOrNull { it.qid == d.qid && it.source == "ai" } ?: d
                            }
                        }
                        finalOutcome = SolveOutcome(
                            drafts = outcome.drafts.map { d ->
                                ocrOutcome.drafts.firstOrNull { it.qid == d.qid && it.source == "ai" } ?: d
                            },
                            complete = outcome.drafts.all { it.source == "ai" && it.answer.isNotBlank() },
                            promptTokens = outcome.promptTokens + ocrOutcome.promptTokens,
                            completionTokens = outcome.completionTokens + ocrOutcome.completionTokens,
                            latencyMs = outcome.latencyMs,
                            error = null,
                        )
                    }
                }
            }

            runOnUiThread {
                markSolveStage("模型已返回，整理答案")
                state.solving = false
                state.drafts = finalOutcome.drafts
                state.solveTokens = finalOutcome.promptTokens + finalOutcome.completionTokens
                /**
                 * **逐题失败明细入库**（2026-11-13 加）。
                 *
                 * 用户要求：「失败说清楚原因是啥（红色小字或弹窗，样式交给 kimi 设计）」。
                 * 这里只准备「哪题、为什么」，怎么展示交给 UI 层。
                 */
                state.solveFailures = finalOutcome.failures.map { f ->
                    /** 显示「第 N 题」比裸 qid 友好。 */
                    val idx = finalOutcome.drafts.indexOfFirst { it.qid == f.qid }
                    val label = if (idx >= 0) "第 ${idx + 1} 题" else f.qid
                    label to f.message
                }
                if (finalOutcome.failures.isNotEmpty()) {
                    state.addLog(
                        "llm", "warn",
                        "作答失败 ${finalOutcome.failures.size} 题：" +
                            finalOutcome.failures.take(5).joinToString("；") { "${it.qid}=${it.kind}" },
                    )
                }
                if (finalOutcome.error != null) {
                    state.solveError = finalOutcome.error
                    state.addLog("llm", "error", "作答失败：${finalOutcome.error}")
                    /**
                     * ⚠️ **失败也要收尾 + 推进队列**（2026-11-13 修「批量 0/1 卡死」）。
                     * 之前失败分支只报错，`solving` 没复位、看门狗没取消、队列没推进——
                     * 队列项永远停在「作答中」（实测 401 后卡 6 分钟没动）。
                     */
                    cancelSolveWatchdog()
                    state.solving = false
                    state.solveRequested = false
                    state.bgTaskAbort()
                    if (state.queueRunning) {
                        queueRunner.failCurrent("AI 作答失败：${finalOutcome.error}")
                    }
                } else {
                    val ok = finalOutcome.drafts.count { it.source == "ai" }
                    state.solveStatus =
                        "生成完成：${finalOutcome.drafts.size} 题里 $ok 题有可用答案" +
                            "（${finalOutcome.latencyMs}ms，${state.solveTokens} tokens）"
                    state.addLog("llm", "info", state.solveStatus ?: "")
                    /**
                     * 记录「这份作业 AI 做过 + 还有几道空题」（2026-11-05 需求2）。
                     *
                     * 为什么要在这里记：这是唯一知道「AI 给了几个答案」的时刻。
                     * 用户需要这份信息来找回「做了一半的作业」。
                     */
                    recordBlankState(finalOutcome.drafts)
                    state.bgTaskFinish(
                        "答题完成",
                        state.solveStatus ?: "AI 已生成答案",
                    )
                    // 随课做题：不抢屏到「确认」，留在刷课页无感做题（2026-12-17 用户要求）
                    if (!inShuakeWork()) state.tab = AppTab.Preview
                    // 队列模式下：模型已返回 → 推进到「待确认」
                    if (state.queueRunning) {
                        queueRunner.step()
                    }
                    // 随课做题：模型已返回 → Runner 决定提交/暂存/回刷课（FR-09c）
                    state.onSolveFinished?.invoke()
                }
    }

        }.start()
    }

    /**
     * 记录「这份作业 AI 做了几题、还剩几道空题」（2026-11-05 需求2）。
     *
     * 用户原话：「AI做完一半的作业要在出个存放位置，不然弄多了就不知道哪些有空的题」。
     *
     * 取当前打开的作业标题（state.pageTitle 或队列当前项），
     * 把「总题数 / AI 给出答案的数 / 空题数」记进 AppState。
     */
    private fun recordBlankState(drafts: List<AnswerDraft>) {
        val total = drafts.size
        if (total <= 0) return
        val answered = drafts.count { it.answer.isNotBlank() }
        val blank = total - answered

        // 作业标识：优先当前打开的作业 ref（taskrefId 唯一），退化到列表标题/URL 匹配，再退化标题。
        // 2026-11-28 修：原来只按标题/URL 在列表里模糊匹配，标题相近时会错配到另一份作业，
        // 导致草稿存错 key，重启后对应作业取不到草稿。
        val ref = state.triageWorkRef ?: state.paperWorkRef
        val curHw = state.homeworks.firstOrNull {
            it.title == state.pageTitle || it.url == state.currentUrl
        }
        val workKey = ref?.taskrefId?.takeIf { it.isNotBlank() }
            ?: curHw?.taskrefId
            ?: curHw?.index?.toString()
            ?: state.pageTitle
        if (workKey.isBlank()) return
        val title = curHw?.title ?: state.pageTitle.ifBlank { "当前作业" }
        val course = curHw?.course ?: ""

        state.markSolved(
            workKey,
            top.xxtauto.app.app.SolvedMark(
                title = title,
                at = System.currentTimeMillis(),
                total = total,
                answered = answered,
                blankCount = blank,
            ),
        )
        state.recordBlankWork(
            top.xxtauto.app.app.BlankWork(
                workKey = workKey,
                title = title,
                course = course,
                blankCount = blank,
                total = total,
                at = System.currentTimeMillis(),
            ),
        )
        state.addLog(
            "llm",
            if (blank > 0) "warn" else "info",
            "作业「$title」：$total 题，AI 答 $answered 题，空 $blank 题",
        )
        // 草稿落盘（2026-11-28）：重启/被杀后打开同一份作业能恢复确认页
        settings.saveDrafts(workKey, drafts)
    }

    /**
     * 开始批量队列（M4）。
     *
     * 队列会**逐份**作业走完整流程，每份都停下来等用户确认（铁律 3）。
     */
    private fun startQueue(keys: Set<String>) {
        if (state.queueRunning) return
        val items = state.homeworks
            .filter { (it.taskrefId ?: it.index.toString()) in keys }
            .map { top.xxtauto.app.app.QueueItem(it) }
        if (items.isEmpty()) {
            state.queueSummary = "没选到可处理的作业"
            return
        }
        state.queue = items
        state.queueIndex = 0
        state.queueRunning = true
        state.queueSummary = null
        /**
         * ⚠️ **队列也要挂作答看门狗**（2026-11-13 加）。
         *
         * 队列卡死最常发生在「进作业 / 采集中」阶段（等 `onPaperReady` 不来），
         * 那时还没走到 `runSolve()`，看门狗根本没挂过。
         * 这里从队列一开始就把计时和看门狗挂上，覆盖全链路。
         */
        state.solvingStartedAt = System.currentTimeMillis()
        state.solvingStage = "批量处理开始"
        scheduleSolveWatchdog()
        state.addLog("queue", "info", "队列开始：${items.size} 份")
        queueRunner.step()
    }

    /**
     * 提交当前草稿（预览页点「确认提交」时调用）。
     *
     * 队列模式下用它；非队列模式也用它。
     */
    private fun submitCurrentDrafts() {
        val selected = state.drafts.filter { it.answer.isNotBlank() && it.source == "ai" }
        onSubmitImpl(selected)
    }

    // ── 随课做题流程驱动（FR-09c / R27）───────────────────────────────

    /**
     * 测验整卷采集完成：读限次/限时 → 决定继续作答还是跳过。
     * 由 [onPaperReady] 在 workRunner 忙时调用。
     */
    private fun onWorkPaperReady() {
        if (!::workRunner.isInitialized || !workRunner.isBusy) return
        // 下发 checkWorkState，让注入脚本结构上报限次/限时（异步；本轮读取用上一份默认值，
        // 下一轮可用；真机联调时确认该命令已在答题页生效）。
        shell.sendCommand("checkWorkState", "{}")
        // paper 上报已带 limitSubmitTimes，优先用它补一份状态（省一次异步往返）。
        val cur = state.lastWorkState ?: top.xxtauto.app.shuake.ShuakeWorkRunner.WorkState()
        val merged = if (state.limitSubmitTimes > 0 && cur.limitWorkSubmitTimes < 0) {
            cur.copy(limitWorkSubmitTimes = state.limitSubmitTimes)
        } else cur
        state.lastWorkState = merged

        when (workRunner.onWorkPageReady()) {
            top.xxtauto.app.shuake.ShuakeWorkRunner.Decision.SKIP -> {
                // Runner 已 settle + 回刷课；这里只需停掉可能的作答标记。
                state.solveRequested = false
            }
            top.xxtauto.app.shuake.ShuakeWorkRunner.Decision.PROCEED -> {
                state.shuake.workProgress = "AI 作答中…"
                state.solveRequested = true
                markSolveStage("随课做题：整卷已采集，开始作答")
                runSolve()
            }
        }
    }

    /**
     * AI 作答完成（草稿已进 state.drafts）：随课做题据此提交/暂存/回刷课。
     * 由 [onSolveFinished] 在 workRunner 忙时调用。
     */
    /**
     * **当前是不是「随课做题」场景**（2026-12-17 加）。
     *
     * 刷课顺带做的章节测验要「无感」：AI 答完不该把界面抢到「确认答案」页，
     * 而是留在刷课页继续刷、答案直接交掉。判据是 Runner 有活、或刷课阶段在随课做题。
     */
    private fun inShuakeWork(): Boolean {
        val busy = ::workRunner.isInitialized && workRunner.isBusy
        return busy || !state.shuake.workNow.isNullOrBlank() || state.shuake.phase == "随课做题"
    }
    private fun onWorkSolveFinished() {
        if (!::workRunner.isInitialized || !workRunner.isBusy) return
        /**
         * **一道题都没答出来 → 不交白卷**（2026-12-17 加）。
         *
         * 实测：题干被 `font-cxsecret` 混淆时 `triage` 全判「需人工」，
         * 模型压根没被调用、`drafts` 是空的。这时候真提交就是白交一份 0 分卷，
         * 既没意义又浪费一次机会 —— 直接跳过，回去继续刷课。
         */
        val answerable = state.drafts.count { it.answer.isNotBlank() && it.source == "ai" }
        if (answerable == 0) {
            state.addLog("shuake", "warn", "随课做题：这卷一道题都没答出来（题干读不了），跳过不交分")
            state.solveRequested = false
            workRunner.settle(skipped = true)
            return
        }
        /**
         * **答案把握度统计**（2026-12-17 加）。
         *
         * 章节测验通常是「只能整卷交一次」的，没有暂存可挑 —— 所以判断只看把握度：
         * 高把握占比够高就直接交，全部交完在日志里留一条，用户事后在「确认」里也能回看。
         */
        val sure = state.drafts.count { it.confidence == "high" }
        val mid = state.drafts.count { it.confidence == "medium" }
        val unsure = state.drafts.count { it.confidence == "low" || it.confidence == "unknown" }
        state.addLog(
            "shuake", if (unsure > 0) "warn" else "info",
            "随课做题：${state.drafts.size} 题（高把握 $sure / 一般 $mid / 不确定 $unsure）→ " +
                if (unsure == 0) "直接交分，不弹确认" else "仍直接交分（这卷没有暂存可挑），交完可在确认页回看",
        )

        val ws = state.lastWorkState ?: top.xxtauto.app.shuake.ShuakeWorkRunner.WorkState()
        val real = workRunner.decideSubmit(ws)
        workSubmitWasReal = real
        state.shuake.workProgress = if (real) "正式提交中…" else "暂存答案中…"
        // 走既有提交入口：设置 oneShot 覆盖全局开关，提交后由 onSubmitted 收尾。
        state.oneShotRealSubmit = real
        submitCurrentDrafts()
    }

    /** 做题回来后回章节页、按 2x 恢复自动刷课（R27 §5）。 */
    private fun reopenCurrentChapterAndResume() {
        /**
         * ⚠️ **必须真的离开答题页**（2026-12-17 加，修「做完又重做一遍」）。
         *
         * 原来这里直接 `onOpenTaskCards` —— 而它看到 `shell.taskCardsInjected` 为真
         * 就跳过导航（那条标记是给「切新章节」用的，那时页面确实是注入好的章节页）。
         * 但做题收尾时页面还停在 `doHomeWorkNew` 答题页，跳过导航等于**把人留在卷子上**：
         * 注入脚本随后又在答题页跑 autoTick，把同一份测验再判成"待做"，反复做题。
         *
         * 真机证据（22:57:35 交分成功后）：
         * `任务卡已通过原生注入渲染，跳过二次导航` → 22:59:05 同一卷又被采集。
         *
         * 现在收尾先把标记清掉，让 `onOpenTaskCards` 走真正的导航回到章节任务页。
         */
        shell.resetTaskCardsInjected()
        state.onOpenTaskCards?.invoke()
        // 恢复自动刷课，档位封顶 2x（与 main.ts 的 restoreRate 口径一致）。
        state.shuake.autoRunning = true
        state.shuake.autoStartedOnce = true
        shell.sendCommand("shuakeAuto", "{\"on\":true,\"rate\":2}")
        shell.sendCommand("shuakeResumeAfterWork", "{}")
        startShuakePolling()
    }

    /**
     * **混淆字体认字**（2026-12-17 新增）。
     *
     * 学习通把章节测验的题干汉字替换成假字，靠 `font-cxsecret` 定制字体才显示成真字。
     * 注入脚本把假字用页面字体画成「带编号的字形图」，这里交给视觉模型逐格念出来，
     * 拼成 `{"假字":"真字"}` 回给页面 —— 页面再用它把采集到的 HTML 还原成正常题目。
     *
     * 每一行对应一个格子：模型偶尔会带编号或标点，这里只取每行第一个汉字（或 `?`）。
     */
    private fun ocrCxSecret(imageBase64: String, chars: String) {
        val n = chars.length
        val cfg = visionConfig()
        if (cfg.apiKey.isBlank()) {
            state.addLog("shuake", "warn", "混淆字体识别：没配可用模型，跳过")
            sendCxMap(emptyMap())
            return
        }
        val prompt = buildString {
            append("这张图是一张「字形表」：一共 $n 个格子，每格顶部有红色数字编号 1~$n，")
            append("编号下面是用某种字体显示的汉字。\n")
            append("请按编号顺序，把每一格里的汉字读出来。\n")
            append("要求：每行只输出一个汉字，只输出汉字本身（不要编号、不要标点、不要解释），共 $n 行；")
            append("实在看不清的格子输出一个英文问号 ?。")
        }
        val res = try {
            llmClient.chat(
                cfg,
                listOf(top.xxtauto.app.llm.ChatMessage.userWithImage(prompt, imageBase64, "image/png")),
                jsonMode = false,
                maxTokens = 1500,
            )
        } catch (e: Throwable) {
            LlmResult.Err(LlmErrorKind.Network, e.message ?: "调用失败")
        }
        if (res is LlmResult.Err) {
            state.addLog("shuake", "warn", "混淆字体识别失败（${cfg.model}）：${res.message}")
            sendCxMap(emptyMap())
            return
        }
        val text = (res as LlmResult.Ok).content
        /** 逐行取第一个「汉字或 ?」。 */
        var tokens = text.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { line ->
                val cleaned = line.replace(Regex("^\\s*\\d+\\s*[.、:：)）]?\\s*"), "")
                val c = cleaned.firstOrNull { it in '\u4e00'..'\u9fff' || it == '?' }
                c?.toString() ?: ""
            }
            .filter { it.isNotEmpty() }
        /** 行数不对就退一步：整段文字里按顺序取汉字（模型经常一口气写完）。 */
        if (tokens.size != n) {
            val flat = text.filter { it in '\u4e00'..'\u9fff' || it == '?' }.map { it.toString() }
            if (flat.size == n) tokens = flat
        }
        if (tokens.size != n) {
            state.addLog(
                "shuake",
                "warn",
                "混淆字体识别：认出 ${tokens.size} 个字，和 $n 个对不上，本次放弃",
            )
            sendCxMap(emptyMap())
            return
        }
        val map = LinkedHashMap<String, String>()
        for (i in 0 until n) {
            val t = tokens[i]
            if (t != "?" && t.isNotEmpty()) map[chars[i].toString()] = t
        }
        val sample = map.entries.take(6).joinToString(" ") { "${it.key}→${it.value}" }
        state.addLog("shuake", "info", "混淆字体识别成功：${map.size}/$n 个字（$sample…）")
        sendCxMap(map)
    }

    /** 把「假字→真字」映射回给注入脚本。 */
    private fun sendCxMap(map: Map<String, String>) {
        val obj = org.json.JSONObject()
        val m = org.json.JSONObject()
        for ((k, v) in map) m.put(k, v)
        obj.put("map", m)
        shell.sendCommand("shuakeOcrMap", obj.toString())
    }

    /** 强制复位随课做题（关开关 / 换课 / 退出登录）。 */
    private fun workRunnerReset() {
        if (::workRunner.isInitialized) workRunner.reset()
        state.lastWorkState = null
    }

    /**
     * 刷课时的状态轮询（读倍速/播放进度，更新 UI）。
     *
     * 每 2 秒问一次；只在刷课阶段跑。
     */
    private fun startShuakePolling() {
        /**
         * ⚠️ **幂等 + 可重启**（2026-12-01 修「2 秒轮询不发 shuakeStatus」）。
         *
         * ## 实测根因（小米 8 真机）
         *
         * 1. `shuakePolling` 原本只在「拉课程」路径被置 true，且**从来没有复位**，
         *    线程一旦被任何异常打断就再也起不来；
         * 2. 更关键的是**选章节路径根本不调用它** —— 直接从已加载的课程列表
         *    点章节进入时，轮询线程从未启动，日志里 0 条 `下发命令 shuakeStatus`；
         * 3. 原实现只 catch `InterruptedException`，其它任何 Throwable 都会
         *    静默杀死线程（`shuakePolling` 仍为 true，连重试机会都没有）；
         * 4. 闸门只放行「刷课中 / 等验证码」，phase 一旦落到别的值就完全静默，
         *    **无法区分「闸门关闭」与「线程已死」**。
         *
         * ## 现在的做法
         *
         * - 用 [shuakePollingThread] 记线程本身，重复调用不会起第二个线程；
         * - 线程退出时（异常/中断）把 `shuakePolling` 复位为 false，允许再次启动；
         * - catch `Throwable` 并写日志，不再静默死亡；
         * - 闸门放宽到「除空闲/完成/出错外都轮询」，并且**放行条件记进日志**，
         *   这样「没派发」时能一眼看出是闸门还是线程的问题。
         */
        if (shuakePolling) {
            state.addLog("shell", "debug", "刷课轮询已在运行，不重复启动")
            return
        }
        shuakePolling = true
        val t = Thread {
            var lastPhase = ""
            /**
             * **随课做题卡死看门狗**（2026-12-17 加）。
             *
             * 真机实测：测验入口打开的页面如果**一道题都没有**（入口地址只有壳、
             * 或者被拦成"信息提示"页），采集永远等不到题目 →
             * `ShuakeWorkRunner.busy` 一直为 true → 之后所有 `shuakeNeedWork`
             * 都被"随课做题忙，忽略"，刷课也停在那一步不动。
             *
             * 所以这里兜一手：进「随课做题」超过 3 分钟、且**一道题都没采到**
             * （paperTotal 仍是 0）→ 判定这个测验做不了，跳过、回去继续刷课。
             */
            var workSince = 0L
            var lastAdvanceCount = -1
            var lastWatchT = -1
            var stallSince = System.currentTimeMillis()
            /** 2026-12-21：进度底快照的节流时间（每 10 秒取一次，别每轮都发）。 */
            var lastFloorPullAt = 0L
            while (shuakePolling) {
                try {
                    Thread.sleep(2000)
                    val sk = state.shuake
                    val phase = sk.phase
                    if (phase != lastPhase) {
                        lastPhase = phase
                        pollLog("刷课轮询心跳：phase=$phase")
                    }
                    if (phase == "随课做题") {
                        if (workSince == 0L) workSince = System.currentTimeMillis()
                        val waited = System.currentTimeMillis() - workSince
                        if (waited > 180_000L && state.paperTotal == 0) {
                            workSince = 0L
                            state.addLog(
                                "shuake",
                                "warn",
                                "随课做题超时：3 分钟一道题都没采到（入口没出题），跳过本次测验继续刷课",
                            )
                            workRunner?.settle(skipped = true)
                        }
                    } else {
                        workSince = 0L
                    }
                    /**
                     * **推进停滞看门狗**（2026-12-17 加，修「卡在查看本章有没有测验不动」）。
                     *
                     * 真机 21:45–21:58：UI 停在「查看本章有没有测验」「已推进 1 节」，
                     * 倍速选 2x 但实际 1.0x，日志连续 6 分钟全是 `派发结果：null`
                     * —— 注入脚本没在这个页面上跑起来，所有命令都石沉大海，
                     * 而页面上的场景判定又一直认为「任务已完成，跳过」，于是空转。
                     *
                     * 兜底：自动刷课开着、阶段是刷课中，但 `autoNextCount` 120 秒没变
                     * → 主动点一次「下一节」（等同用户手点，不碰任何上报接口）。
                     */
                    val autoOn = sk.autoRunning
                    if (autoOn && phase == "刷课中") {
                        val cnt = sk.autoNextCount
                        /**
                         * **2026-12-22 修：进度在走就不算卡住**。
                         *
                         * 旧判据只看 `autoNextCount`（切节次数），于是「上报加速」档一节课
                         * 要 5~6 分钟才到 90%，2 分钟没切节就被这里当成卡死、强行点「下一节」
                         * —— 真机日志 13:07:38 `自动刷课 120 秒没推进`，当时 t 正以 3/s 往前跑。
                         * 现在把 `currentTime` 变化也算「有推进」。
                         */
                        val tNow = sk.currentTime
                        if (cnt != lastAdvanceCount || tNow != lastWatchT) {
                            lastAdvanceCount = cnt
                            lastWatchT = tNow
                            stallSince = System.currentTimeMillis()
                        } else if (stallSince > 0 && System.currentTimeMillis() - stallSince > 120_000L) {
                            stallSince = System.currentTimeMillis()
                            state.addLog(
                                "shuake", "warn",
                                "自动刷课 120 秒没推进（疑似注入脚本失联/任务判定卡住）→ 主动点「下一节」",
                            )
                            shell.sendCommand("shuakeNext", "{}")
                        }
                    } else {
                        stallSince = System.currentTimeMillis()
                    }

                    if (sk.phase != "刷课中" && sk.phase != "等验证码" &&
                        sk.phase != "拉章节" && sk.phase != "拉课程"
                    ) continue
                    shell.sendCommand("shuakeStatus", "{}")
                    /**
                     * **每 10 秒取一次进度底快照**（2026-12-21 加）。
                     *
                     * 页面里的 `localStorage` 记着 `objectId → 已播秒数`，但 WebView
                     * 清缓存/换域会丢；这里同步回宿主落盘，下次进页面再回灌。
                     */
                    val nowFloor = System.currentTimeMillis()
                    if (nowFloor - lastFloorPullAt > 10_000L) {
                        lastFloorPullAt = nowFloor
                        shell.sendCommand("shuakeFloors", "{}")
                    }
                } catch (_: InterruptedException) {
                    pollLog("刷课轮询被中断")
                    shuakePolling = false
                    return@Thread
                } catch (e: Throwable) {
                    /**
                     * ⚠️ **必须兜住**（2026-12-01 修）。
                     * 原来这里没 catch，线程静默死掉，而 `shuakePolling` 仍是 true，
                     * 之后再也不会重新启动 —— 表现为「轮询永久失灵」。
                     */
                    pollLog(
                        "刷课轮询异常退出：${e.javaClass.simpleName} ${e.message ?: ""}",
                        "error",
                    )
                    shuakePolling = false
                    return@Thread
                }
            }
            pollLog("刷课轮询已停止")
        }
        shuakePollingThread = t
        t.start()
    }

    /**
     * **轮询线程专用日志**（2026-12-01 加）。
     *
     * 轮询线程不是主线程，直接往 Compose 的 [androidx.compose.runtime.mutableStateListOf]
     * 里塞条目有「非主线程改状态」的风险（界面刷新可能错乱）。
     * 这里统一切回主线程写日志，线程本身只负责判定。
     */
    private fun pollLog(msg: String, level: String = "debug") {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        handler.post { state.addLog("shell", level, msg) }
    }

    private var shuakePolling = false

    /** 轮询线程句柄：用于重复启动时收拢旧线程 + 退出时复位状态。 */
    private var shuakePollingThread: Thread? = null

    /**
     * **本地离线中文 OCR**（2026-11-14 加）。
     *
     * ML Kit bundled 版（text-recognition-chinese）—— 模型打进 APK、
     * 不依赖 Google Play、不联网、免费。把扫描卷的题干图读成文字后，
     * 图片题就转成普通文本题交给主模型（deepseek 分块并发），
     * 彻底解决「没有视觉模型 API」的问题。
     *
     * @return 识别文本（保留换行）；失败/无字返回 null。
     */
    private fun ocrChineseSync(bytes: ByteArray): String? {
        var recognizer: com.google.mlkit.vision.text.TextRecognizer? = null
        var bmp: android.graphics.Bitmap? = null
        var scaled: android.graphics.Bitmap? = null
        return try {
            val raw = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: return null
            /**
             * ⚠️⚠️ **ML Kit 要求图片至少 32×32**（2026-11-14 修）。
             *
             * ## 实证
             *
             * 日志：`本地 OCR 失败：InputImage width and ...`（被 take(60) 截断）
             * 完整报错是 `InputImage width and height must be at least 32 pixels`。
             *
             * 原因：学习通的 LaTeX 公式图**极小** ——
             * `mooc1-api.chaoxing.com/ananas/latex/p/865` 是 **8×14 像素**、158 字节。
             * 直接喂给 ML Kit 会抛异常。
             *
             * ## 现在
             *
             * 小于 32 的边先放大（LANCZOS 保清晰度），再 OCR。
             */
            val minSide = 32
            val needScale = raw.width < minSide || raw.height < minSide
            val scale = if (needScale) {
                maxOf(
                    minSide.toFloat() / raw.width.coerceAtLeast(1),
                    minSide.toFloat() / raw.height.coerceAtLeast(1),
                ).coerceAtLeast(2f)
            } else {
                1f
            }
            bmp = raw
            val work = if (needScale) {
                android.graphics.Bitmap.createScaledBitmap(
                    raw,
                    (raw.width * scale).toInt().coerceAtLeast(minSide),
                    (raw.height * scale).toInt().coerceAtLeast(minSide),
                    true,
                ).also { scaled = it }
            } else {
                raw
            }
            recognizer = com.google.mlkit.vision.text.TextRecognition.getClient(
                com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions.Builder().build(),
            )
            val img = com.google.mlkit.vision.common.InputImage.fromBitmap(work, 0)
            val text = com.google.android.gms.tasks.Tasks.await(
                recognizer.process(img),
            ).text
            text.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            /** ⚠️ 不要在 take(60) 截断 —— 关键信息（如 at least 32 pixels）会被切掉。 */
            state.addLog(
                "llm", "warn",
                "本地 OCR 失败：${e.message?.take(140) ?: e.javaClass.simpleName}",
            )
            null
        } finally {
            runCatching { recognizer?.close() }
            runCatching { scaled?.takeIf { it !== bmp }?.recycle() }
            runCatching { bmp?.recycle() }
        }
    }

    /**
     * **作答看门狗**（2026-11-13 加，修「一上午都显示作答中」）。
     *
     * **90 秒**内没结束就强制复位，避免 `solving` 永远 true / 队列永远 0/1。
     * 阈值依据：正常作答 = 采集(几秒) + 模型分块并发(每块≤60s)，
     * 15 题最多 2 块并发 → 应在 2 分钟内完成。
     * ⚠️ 2026-11-13 从 3 分钟下调：用户实际卡了「一上午」，反馈必须快。
     */
    private var solveWatchdog: Timer? = null

    private fun scheduleSolveWatchdog() {
        solveWatchdog?.cancel()
        solveWatchdog = Timer().apply {
            schedule(object : java.util.TimerTask() {
                override fun run() {
                    runOnUiThread {
                        /**
                         * ⚠️⚠️ **队列模式下 state.solving 根本没被置 true**
                         * （2026-11-13 修「批量处理 0/1 卡一上午」）。
                         *
                         * `startQueue()` 只置 `queueRunning=true`，从不碰 `solving`；
                         * 队列的 `solve = { runSolve() }` 直接调进来。
                         * 所以旧版这个 `if (!solving) return` 会让看门狗**永远不生效**，
                         * 队列项停在「作答中」，`waitAndNext()` 又拒绝推进 → 死锁。
                         *
                         * 现在：只要「作答中」或「队列里当前项卡在作答/采集」就救。
                         */
                        val queueStuck = state.queueRunning &&
                            state.queue.getOrNull(state.queueIndex)?.stage in
                            listOf("作答中", "采集中", "已采集", "进作业")
                        if (!state.solving && !queueStuck) return@runOnUiThread
                        val sec = (System.currentTimeMillis() - state.solvingStartedAt) / 1000
                        val stage = state.solvingStage.ifBlank {
                            state.queue.getOrNull(state.queueIndex)?.stage ?: "未知"
                        }
                        state.solving = false
                        state.solveRequested = false
                        state.solveError =
                            "作答超时（已用 ${sec}s，卡在「$stage」）—— 已自动停止，请重试"
                        state.addLog(
                            "llm", "error",
                            "作答看门狗触发：超时 ${sec}s，阶段=$stage，自动复位",
                        )
                        /**
                         * ⚠️ **队列模式下把当前项标失败并推进**（2026-11-13 加）。
                         * 否则队列项停在「作答中」，`waitAndNext()` 的防重复保护
                         * 会拒绝推进 → 「批量处理中 0/1」永远不动。
                         */
                        if (state.queueRunning) {
                            queueRunner.failCurrent("作答超时（${sec}s，卡在「$stage」）")
                        }
                        state.bgTaskAbort()
                    }
                }
            }, 90 * 1000L)
        }
    }

    /** 正常结束/失败时取消看门狗。 */
    private fun cancelSolveWatchdog() {
        solveWatchdog?.cancel()
        solveWatchdog = null
    }

    /** 更新作答阶段（UI 可见 + 看门狗报错时能定位卡点）。 */
    private fun markSolveStage(stage: String) {
        state.solvingStage = stage
        state.addLog("llm", "info", "作答阶段：$stage")
    }

    /**
     * 提交看门狗（2026-11-04 加）。
     *
     * 提交开始后 60 秒内没收到 `onSubmitted` 回调 → 恢复按钮 + 提示用户去学习通确认。
     * 防止按钮永远卡在「提交中…」。
     */
    private var submitWatchdog: Timer? = null

    /**
     * 提交（M3）。
     *
     * 流程：把勾选的草稿转成"题号 + 答案文本"，下发 `submitAnswers` 命令，
     * 由注入脚本负责**编码 + 逐题提交**（页面字段、令牌都在网页侧，最准确）。
     *
     * ⚠️ 默认 **tempSave=true（暂存）**：不交分、不占提交次数。
     *    真正提交（tempSave=false）是另一个开关，等暂存验证过再开。
     */
    private fun onSubmitImpl(selected: List<top.xxtauto.app.llm.AnswerDraft>) {
        if (state.submitting) return
        // 只提交有答案、且来源可信的题
        val usable = selected.filter { it.answer.isNotBlank() }
        if (usable.isEmpty()) {
            state.submitStatus = "没有可提交的答案"
            state.submitOk = false
            return
        }
        // 找出每题的类型码与答案字段名（来自采集结果）
        val questions = state.paperQuestions.associateBy { it.qid }
        // ⚠️ 必须用 JSONArray 显式构造：`JSONObject.put(key, List<JSONObject>)` 会把每个元素
        //    toString() 变成字符串（双重编码），下游拿到的是 "[{...}]" 字符串而不是数组。
        val arr = org.json.JSONArray()
        usable.forEach { d ->
            val q = questions[d.qid] ?: return@forEach
            arr.put(
                JSONObject()
                    .put("qid", d.qid)
                    .put("typeCode", typeCodeOf(q.type))
                    .put("answerFields", org.json.JSONArray(q.answerFields))
                    .put("value", d.answer),
            )
        }
        if (arr.length() == 0) {
            state.submitStatus = "这些答案没有对应的题目信息（请先重新采集整卷）"
            state.submitOk = false
            return
        }
        state.submitting = true
        state.submitResultArrived = false
        state.submitStatus = null
        state.submitDetails = emptyList()
        state.pendingSubmitItems = arr.toString()

        /**
         * ⚠️ **超时兜底（2026-11-04 修）**。
         *
         * `state.submitting = true` 之后要靠注入脚本的 `onSubmitted` 回调来清。
         * 但**回调可能永远不来**：
         *  - 注入脚本崩了 / 页面被导航走（比如用户手滑点了别处）；
         *  - 网络挂起、服务端不响应。
         *
         * 没有兜底的话按钮会**永远卡在「提交中…」**，用户既不知道结果，也没法重试。
         * （用户实测反馈："这个一直显示提交中啊，也不知道交上没"。）
         *
         * 这里开一个 60 秒的看门狗：到点还没收到回调，就恢复按钮并明确告知
         * 「没收到结果，请回学习通看一眼」——**不要假装成功，也不要假装失败**。
         */
        submitWatchdog?.cancel()
        submitWatchdog = Timer().apply {
            schedule(
                object : TimerTask() {
                    override fun run() {
                        runOnUiThread {
                            if (state.submitting) {
                                state.submitting = false
                                state.submitOk = false
                                state.submitStatus =
                                    "60 秒没收到学习通的结果 —— 请回学习通确认这批答案有没有交上，别重复提交"
                                state.addLog(
                                    "submit", "error",
                                    "提交超时：60 秒内没收到 onSubmitted 回调，已恢复按钮",
                                )
                            }
                        }
                    }
                },
                60_000,
            )
        }

        // ⚠️ 默认暂存；正式提交要在设置里显式打开（会真的交分，收不回来）
        // ⚠️⚠️ **交后可改/可重做的作业强制走正式提交**（2026-11-14 修「作业已完成，无法提交」）：
        //    已交的作业再走暂存接口会被服务端拒（实测 16 题全报「作业已完成，无法提交」）——
        //    「重做改分」本来就是要重新交分，所以这类作业自动转正式提交。
        //
        // ⚠️ **2026-11-14 补：`redo` 也要算**。
        //    原来只判 `modifiable == "edit"`，但老师打回的作业标记是 `redo`
        //    （截图里显示「重做次数已用完」+「已完成」+「老师已打回，可以重新作答」）——
        //    这些作业走暂存同样被拒，16 题全失败。
        val curWork = state.homeworks.firstOrNull { h ->
            state.pageTitle?.contains(h.title) == true || h.title == state.pageTitle
        }
        val alreadySubmitted = curWork?.modifiable == "edit" ||
            curWork?.modifiable == "redo" ||
            curWork?.isRedo == true
        /**
         * **一次性直接提交**（2026-11-27 加）：预览页「直接提交」按钮置位的
         * oneShotRealSubmit 优先于全局开关，用完即清。
         */
        val oneShot = state.oneShotRealSubmit
        state.oneShotRealSubmit = false
        val forReal = settings.submitForReal || alreadySubmitted || oneShot
        if (oneShot && !settings.submitForReal && !alreadySubmitted) {
            state.addLog("submit", "info", "用户选择「直接提交」→ 本次正式交分")
        }
        if (alreadySubmitted && !settings.submitForReal) {
            state.addLog(
                "submit", "info",
                "《${curWork?.title ?: state.pageTitle ?: "?"}》已交过（${curWork?.modifiable ?: "redo"}）" +
                    " → 自动转正式提交（重新交分）",
            )
        }
        state.pendingSubmitTempSave = !forReal
        state.addLog(
            "submit", "info",
            "准备提交 ${arr.length()} 题（${if (forReal) "正式提交" else "暂存模式"}）",
        )

        val arg = JSONObject()
            .put("answers", arr)
            .put("tempSave", !forReal)
            .toString()
        shell.sendCommand("submitAnswers", arg)
    }

    /**
     * 拉取提交用的验证码图片。
     *
     * ⚠️ 这个端点要**学习通 cookie**，原生侧直接 GET 拿不到图 ——
     *    所以下发命令让注入脚本在网页上下文里 fetch，再转 base64 回来。
     *
     * 铁律 4：只把图片交给用户输入，**不做自动识别**。
     */
    private fun fetchSubmitCaptcha() {
        state.addLog("submit", "info", "请求验证码图片")
        shell.sendCommand("fetchCaptcha", "{}")
    }

    /** 用用户输入的验证码重试提交。 */
    private fun retryWithCaptcha(code: String) {
        if (code.isBlank()) return
        state.verifyingCaptcha = true
        val answersText = state.pendingSubmitItems
        if (answersText.isBlank()) {
            state.verifyingCaptcha = false
            state.addLog("submit", "error", "没有待重试的答案")
            return
        }
        // ⚠️ pendingSubmitItems 存的是 **JSON 数组文本**，要原样塞回去（不能再包一层）
        val arg = JSONObject()
            .put("answers", org.json.JSONArray(answersText))
            .put("tempSave", state.pendingSubmitTempSave)
            .put("captchaCode", code)
            .toString()
        state.addLog("submit", "info", "带上验证码重试")
        state.submitResultArrived = false
        shell.sendCommand("submitAnswers", arg)
    }

    /** 归一化题型 → 页面题型码（实测 0 单选 / 1 多选 / 2 填空 / 3 判断 / 4 简答）。 */
    private fun typeCodeOf(type: String): String = when (type) {
        "single" -> "0"
        "multiple" -> "1"
        "blank" -> "2"
        "judge" -> "3"
        "short" -> "4"
        else -> "0"
    }

    /**
     * 把模型调用的错误翻成用户能看懂的一句话（不含 Key）。
     */
    private fun describeLlmError(e: LlmResult.Err): String {
        val tail = when (e.kind) {
            LlmErrorKind.Network -> "连不上，检查网络或 Base URL"
            LlmErrorKind.Timeout -> "超时了，把「超时」调大或换个模型"
            LlmErrorKind.Unauthorized -> "Key 不对或没权限"
            LlmErrorKind.Quota -> "该模型免费额度用完（已自动换模型重试）"
            LlmErrorKind.RateLimited -> "被限流，歇一会儿再试"
            LlmErrorKind.BadRequest -> "请求被拒绝（多半是模型名不对）"
            LlmErrorKind.ServerError -> "对方服务器出错"
            LlmErrorKind.Parse -> "返回格式看不懂"
            LlmErrorKind.Unknown -> "未知错误"
        }
        val code = e.httpCode?.let { " · HTTP $it" } ?: ""
        val ms = if (e.latencyMs > 0) " · ${e.latencyMs}ms" else ""
        return "$tail$code$ms\n${Redact.of(e.message)}"
    }

    /**
     * **章节验证码自动识别 · 第二版**（2026-11-07 重写）。
     *
     * 用户反馈：「你这个验证码识别正确率太低了」。
     *
     * ## 第一版为什么不准（看了 12 张真图才明白）
     *
     * 抓下来实测样本（`recon/captchas/cap_00~11.jpg`）：
     *  - 尺寸只有 **150×40**，字符挤在一起
     *  - **有一条斜线横穿整个验证码**（学习通加的干扰线）
     *  - 4~5 个字符互相重叠、笔画细
     *
     * 这种图**单次单模型**直接问，正确率天然就低。光调提示词没用。
     *
     * ## 六项增强
     *
     * 1. **先上采样再发**：150×40 太小，放大到 2×、3×（双三次插值）后模型看得清
     * 2. **灰度 + 拉对比度**：去掉彩色干扰（样本里有蓝、绿、棕不同底色）
     * 3. **两次采样 + 投票**：原图、2×、3× 三张一起问，取多数结果
     * 4. **严格 JSON 输出**：让模型给 `{"code":"XXXX","confidence":"high|low"}`，
     *    结构化比自由文本好解析，也能拿到它自己的把握度
     * 5. **字符集约束**：提示词里点明"只要大写字母和数字，长度 4~5"
     * 6. **识别不可信就自动换一张**：置信度 low / 长度不对 / 投票不一致
     *    → 自动重新抓图再识别（最多 3 轮），而不是让用户对着看不清的图干瞪眼
     *
     * ## 仍然不自动提交
     *
     * 提交由用户点「开始学习这一节」。识别只是把输入框填好，
     * 用户扫一眼就能确认 —— 这是最后一道保险。
     */
    private fun autoRecognizeCaptcha(jpeg: ByteArray) {
        /**
         * 检查的是**验证码专用 Key**（没配就回落到作答 Key）。
         * 两个都空才跳过 —— 否则用户配了 captchaApiKey 却不生效。
         */
        val cfgForCheck = captchaConfig()
        if (cfgForCheck.apiKey.isBlank()) {
            state.addLog("shuake", "debug", "没配模型 Key，验证码跳过自动识别（手输即可）")
            return
        }
        /**
         * ⚠️ **提示用的模型名**：如果用户没单独配验证码模型，
         * 而作答模型又不是视觉模型（如 deepseek-flash），识别率会很低。
         * 这里主动告诉用户该配什么，比让他猜好。
         */
        if (settings.captchaModel.isBlank()) {
            state.addLog(
                "shuake", "warn",
                "没配验证码专用模型，正在用作答模型「${cfgForCheck.model}」看图 —— " +
                    "如果它不是视觉模型（名字里没有 vl/vision/4o/gemini 之类），识别率会很低",
            )
        }
        state.addLog("shuake", "info", "正在识别验证码（多尺度投票 · ${cfgForCheck.model}）…")
        Thread {
            try {
                val bmps = buildCaptchaVariants(jpeg)
                if (bmps.isEmpty()) {
                    runOnUiThread { state.addLog("shuake", "warn", "验证码图片解码失败，请手输") }
                    return@Thread
                }
                val cfg = captchaConfig()
                val votes = mutableListOf<Pair<String, Boolean>>()
                for (v in bmps) {
                    val msg = top.xxtauto.app.llm.ChatMessage.userWithImage(
                        """
                        这是一个学习通图形验证码，**正好 4 个字符**，大小写字母/数字混合。
                        请严格按 JSON 输出，不要任何解释、不要 Markdown：
                        {"code":"你看到的4个字符","confidence":"high 或 low"}

                        要求：
                        - **大小写原样输出**（例如 `cQaK` 就输出 `cQaK`，绝对不要转成大写）
                        - 只输出 4 个字符，不要空格、不要标点
                        - ⚠️ 这些字符**极易混淆**，请特别分辨：
                          `c` 和 `e`（c 开口向右、e 有横杠）、
                          `Q` 和 `O` 或 `p`（Q 有尾巴）、
                          `i` 和 `l` 或 `1`、`S` 和 `5`、`Z` 和 `2`
                        - 图片上有一条斜穿的干扰线，那不是字符，请忽略
                        - 看不清就把 confidence 填 low，不要硬猜
                        """.trimIndent(),
                        android.util.Base64.encodeToString(v, android.util.Base64.NO_WRAP),
                        "image/jpeg",
                    )
                    val r = llmClient.chat(
                        cfg = cfg,
                        messages = listOf(msg),
                        jsonMode = true,
                    )
                    if (r is LlmResult.Ok) {
                        votes.add(parseCaptchaVote(r.content))
                    }
                }

                if (votes.isEmpty()) {
                    runOnUiThread {
                        state.addLog("shuake", "warn", "验证码识别全部失败，请手输")
                    }
                    return@Thread
                }

                val codes = votes.map { it.first }.filter { it.isNotEmpty() }
                val best = codes.groupingBy { it }.eachCount().maxByOrNull { it.value }
                val winner = best?.key ?: ""
                val agreeCount = best?.value ?: 0
                val confident = agreeCount >= 2 && winner.length in 4..5

                runOnUiThread {
                    when {
                        winner.isEmpty() -> {
                            state.addLog("shuake", "warn", "验证码没识别出字符，请手输")
                        }
                        confident -> {
                            state.shuake.captchaInput = winner
                            state.addLog(
                                "shuake", "info",
                                "验证码已识别：$winner（$agreeCount/${votes.size} 一致，核对后点「开始学习这一节」）",
                            )
                        }
                        else -> {
                            /**
                             * **不可信 → 自动换一张**（最多 3 轮）。
                             *
                             * 与其把可能错的码填进去让用户试一次失败、再换图、再识别，
                             * 不如直接换图重来 —— 用户感知上快得多。
                             *
                             * ⚠️ **轮数必须递增**（2026-11-07 修死循环）。
                             *    第一版写死 `autoRetryCaptcha(1)`，结果永远到不了
                             *    `round > 3` 的止损条件 → 日志里连续出现
                             *    「已换第 1 张」无数次，App 一直换图不收敛。
                             */
                            state.addLog(
                                "shuake", "warn",
                                "识别不可信（$winner / $agreeCount/${votes.size} 一致），" +
                                    "自动换第 ${captchaRetryRound + 1} 张",
                            )
                            captchaRetryRound++
                            autoRetryCaptcha(captchaRetryRound)
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    state.addLog("shuake", "warn", "验证码识别异常，请手输")
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * **生成多尺度 + 提纯的验证码变体**（2026-11-07 加）。
     *
     * 实测样本 150×40，字符挤、有斜线干扰、底色有蓝/绿/棕。
     * 这里做三件事：
     * 1. 灰度化（去掉底色干扰）
     * 2. 对比度拉满（细笔画变实）
     * 3. 放大 2× 和 3×（双三次插值）—— 模型对小字的分辨能力有明显提升
     *
     * 返回：原图(灰度) / 2× / 3× 三张 JPEG。
     */
    /**
     * **图片题（题干图）的轻量增强**（2026-11-13 加）。
     *
     * ## 为什么不能复用验证码那套二值化
     *
     * 验证码是「白底 + 深色扭曲字符」，二值化能提清晰度。
     * 但**作业图片题的题干图是统计图表**：有坐标轴、网格、灰阶、彩色标注。
     * 二值化会把灰阶压成黑白，**图例、细网格、浅色标注全丢** ——
     * 模型反而更看不懂。
     *
     * ## 这里做什么
     *
     * 1. **小图放大**：原图宽度 < 800 时放大到约 1000（视觉模型对细节更敏感）
     * 2. **保持彩色**：不转灰度、不二值化
     * 3. **不裁切**：保持完整图表（模型需要整体结构）
     * 4. 体积控制：JPEG 88，超过 ~1.2MB 就降质量重压（避免请求体过大）
     *
     * @return Base64（不含 data: 前缀）；解码失败返回 null
     */
    private fun enhanceImageForVision(raw: ByteArray): String? {
        val bmp = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size)
            ?: return null
        val maxSide = 1280
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return null

        val scale = when {
            /** 太小的图放大（模型看不清细字）。 */
            w < 800 -> (1000.0 / w).coerceAtMost(3.0)
            /** 太大的图缩小（控制请求体积）。 */
            maxOf(w, h) > maxSide -> maxSide.toDouble() / maxOf(w, h)
            else -> 1.0
        }
        val target = if (scale == 1.0) {
            bmp
        } else {
            android.graphics.Bitmap.createScaledBitmap(
                bmp,
                (w * scale).toInt().coerceAtLeast(1),
                (h * scale).toInt().coerceAtLeast(1),
                true,
            )
        }

        fun compress(quality: Int): ByteArray {
            val bos = java.io.ByteArrayOutputStream()
            target.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, bos)
            return bos.toByteArray()
        }

        var bytes = compress(88)
        if (bytes.size > 1_200_000) bytes = compress(72)
        if (bytes.size > 1_200_000) bytes = compress(60)
        return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    }

    /**
     * **验证码图片预处理 → 多变体**（2026-11-13 强化）。
     *
     * ## 用户要求
     *
     * 「多尺度投票 + 图片预处理这两个先做」
     *
     * ## 原有的（2026-11-08 起就有）
     *
     * 5 个变体：1x/2x/3x 放大 × 固定阈值 120/150/180 二值化 → 5 票投票。
     *
     * ## 这次加了什么
     *
     * **① 3×3 中值滤波去噪**
     * 学习通验证码底色接近纯白、笔画深蓝，但有零散噪点。
     * 固定阈值二值化时噪点会被放大成黑块，干扰模型。中值滤波专门去孤立点，
     * 且**不会像均值滤波那样把细笔画糊掉**。
     *
     * **② Otsu 自适应阈值**
     * 固定 120/150/180 是拍脑袋的经验值。Otsu 用类间方差最大化**自动**算出
     * 这张图的最优阈值 —— 不同亮度/对比度的验证码都能自适应。
     *
     * **③ 变体扩到 7 个**
     * 原来 5 个，常出现 `1/5 一致`（5 张给 5 个答案，投票毫无意义）。
     * 现在加入「去噪 + Otsu」和「去噪 + 固定 150」两组，让正确的那类视角多几票。
     *
     * ## 为什么不无脑加更多变体
     *
     * 每多一个变体 = 多一次视觉模型调用（Cloudflare 每次 7.6 neurons）。
     * 7 个变体 ≈ 53 neurons/次识别，10,000 neurons/天 仍够 180+ 次。
     * 再多就不划算了 —— 不如让用户手输。
     */
    private fun buildCaptchaVariants(jpeg: ByteArray): List<ByteArray> {
        val src = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            ?: return emptyList()
        val out = mutableListOf<ByteArray>()

        /** 3×3 中值滤波：去孤立噪点，保细笔画。 */
        fun median3x3(gray: IntArray, w: Int, h: Int): IntArray {
            val dst = IntArray(w * h)
            val win = IntArray(9)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    var n = 0
                    for (dy in -1..1) {
                        for (dx in -1..1) {
                            val nx = (x + dx).coerceIn(0, w - 1)
                            val ny = (y + dy).coerceIn(0, h - 1)
                            win[n++] = gray[ny * w + nx]
                        }
                    }
                    win.sort()
                    dst[y * w + x] = win[4]
                }
            }
            return dst
        }

        /**
         * **Otsu 自适应阈值**：让「前景/背景」两类之间的方差最大。
         * 返回 0~255 的最佳分割阈值。
         */
        fun otsu(gray: IntArray): Int {
            val hist = IntArray(256)
            for (v in gray) hist[v.coerceIn(0, 255)]++
            val total = gray.size
            var sum = 0L
            for (i in 0..255) sum += i.toLong() * hist[i]
            var sumB = 0L
            var wB = 0
            var best = 0.0
            var thresh = 128
            for (t in 0..255) {
                wB += hist[t]
                if (wB == 0) continue
                val wF = total - wB
                if (wF == 0) break
                sumB += t.toLong() * hist[t]
                val mB = sumB.toDouble() / wB
                val mF = (sum - sumB).toDouble() / wF
                val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
                if (between > best) {
                    best = between
                    thresh = t
                }
            }
            return thresh.coerceIn(40, 220)
        }

        /**
         * 生成一个变体。
         *
         * @param denoise 是否先去噪
         * @param threshold 二值化阈值；传 -1 表示用 Otsu 自适应
         */
        fun emit(scale: Float, threshold: Int, denoise: Boolean = false) {
            val w = (src.width * scale).toInt().coerceAtLeast(1)
            val h = (src.height * scale).toInt().coerceAtLeast(1)
            val scaled = android.graphics.Bitmap.createScaledBitmap(src, w, h, true)
            val px = IntArray(w * h)
            scaled.getPixels(px, 0, w, 0, 0, w, h)

            var gray = IntArray(w * h)
            for (i in px.indices) {
                val p = px[i]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                gray[i] = (r * 30 + g * 59 + b * 11) / 100
            }
            if (denoise) gray = median3x3(gray, w, h)

            val th = if (threshold < 0) otsu(gray) else threshold
            for (i in gray.indices) {
                val v = if (gray[i] < th) 0 else 255
                px[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }

            val bmp = android.graphics.Bitmap.createBitmap(
                w, h, android.graphics.Bitmap.Config.ARGB_8888,
            )
            bmp.setPixels(px, 0, w, 0, 0, w, h)
            val bos = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, bos)
            out.add(bos.toByteArray())
        }

        /**
         * 7 个变体：**先放"去噪 + Otsu"这类最可能对的两个**，
         * 因为投票时先入为主不影响结果，但日志/首票能看到更好的基线。
         */
        emit(2f, -1, denoise = true)   // 去噪 + Otsu（最稳）
        emit(3f, -1, denoise = true)   // 去噪 + Otsu + 放大
        emit(2f, 150, denoise = true)  // 去噪 + 经验阈值
        emit(1f, 150)                  // 原图尺度（保留原始观感）
        emit(2f, 150)                  // 原方案
        emit(3f, 150)                  // 原方案
        emit(2f, 120)                  // 更严（抗噪）
        return out
    }

    /** 解析模型返回的 `{"code":"XXXX","confidence":"high|low"}`；失败回退到裸文本。 */
    private fun parseCaptchaVote(raw: String): Pair<String, Boolean> {
        val t = raw.trim()
        val m = Regex("\"code\"\\s*:\\s*\"([^\"]*)\"").find(t)
        val c = Regex("\"confidence\"\\s*:\\s*\"([^\"]*)\"").find(t)
        /**
         * ⚠️⚠️ **不能转大写！**（2026-11-08 修，这是"识别对了但服务端不认"的真凶）
         *
         * ## 实证
         *
         * 人工核对真机反爬验证码图，看到的是 **`RNdd`** ——
         * 前两位大写 `RN`、后两位**小写 `dd`**。学习通这张图是**大小写混合**的。
         *
         * 而这里原来有 `.uppercase()`，把 `RNdd` 变成 `RNDD` 提交 →
         * 服务端当然不认。之前几次"图上 `KJXY` 识别成 `KJXY` 却过不去"，
         * 就是因为图里其实有被我们抹掉的小写字母。
         *
         * ## 现在
         *
         * **保留原样大小写**，只过滤非法字符。
         */
        val code = (m?.groupValues?.getOrNull(1) ?: t)
            .filter { it.isLetterOrDigit() }
            .take(8)
        val high = (c?.groupValues?.getOrNull(1) ?: "").lowercase().contains("high")
        return code to high
    }

    /**
     * **识别不可信 → 自动换一张重试**（2026-11-07 加）。
     *
     * @param round 当前第几轮（1 起），超过 3 轮就停手交给用户手输
     */
    private fun autoRetryCaptcha(round: Int) {
        if (round > 3) {
            state.addLog("shuake", "warn", "连续 3 轮都识别不准，请手动输入")
            state.shuake.statusText = "验证码请手动输入（自动识别 3 轮未达标）"
            return
        }
        Thread {
            try {
                val r = top.xxtauto.app.net.SimpleHttp.fetchCaptchaImage(
                    url = "https://mooc1.chaoxing.com/mooc-ans/verifyCode/studychapter?" +
                        System.currentTimeMillis(),
                    referer = "https://mooc1.chaoxing.com/mycourse/studentstudy",
                )
                if (r.isOk && r.contentType.contains("image") && r.body.isNotEmpty()) {
                    runOnUiThread {
                        state.shuake.chapterCaptchaBytes = r.body
                        state.shuake.captchaInput = ""
                        state.addLog("shuake", "info", "已换第 $round 张验证码，重新识别…")
                        autoRecognizeCaptcha(r.body)
                    }
                } else {
                    runOnUiThread {
                        state.addLog("shuake", "warn", "换图失败，请手输")
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { state.addLog("shuake", "warn", "换图异常，请手输") }
            }
        }.apply { isDaemon = true }.start()
    }
}
