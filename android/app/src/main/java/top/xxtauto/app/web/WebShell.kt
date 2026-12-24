package top.xxtauto.app.web

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import org.json.JSONObject
import top.xxtauto.app.app.AppState

/** 首页：学习通个人空间（登录入口）。登录完全由用户在页面里自己完成。 */
const val HOME_URL = "https://i.chaoxing.com"

/**
 * 学习通页面脚本靠 UA 里有没有 `ChaoXingStudy` 来判断"是不是学习通 App 内置浏览器"：
 *
 * ```
 * Ext.isChaoxing = navigator.userAgent.indexOf('ChaoXingStudy') > -1
 * ```
 *
 * videojs-ext 上报学习时长的函数开头有一道闸：
 * ```
 * if (!Ext.isChaoxing && (Ext.isAndroid || Ext.isIos)) return;   // 安卓/iOS 浏览器直接不上报
 * ```
 * 我们的 WebView UA 是安卓默认 UA（含 Android、不含 ChaoXingStudy）→ 命中 return →
 * 视频播完也不发 `/multimedia/log` 上报 → 学习通不记任务点 → 刷课进度永远 0%。
 * 所以所有刷课相关 UA 都带上这个标记。
 */
const val CX_UA_TAG = " ChaoXingStudy"

/** 保持手机 UA（默认）。作业相关页面支持手机版。 */
const val MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 10; M2007J3SC Build/QKQ1.200616.002) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Version/4.0 Chrome/83.0.4103.101 Mobile Safari/537.36" + CX_UA_TAG

/**
 * 全局作业列表页（手机版，服务端渲染 HTML）。
 * 实测于 2026-11-03：容器 `ul.nav > li`，字段见 `src/adapters/chaoxing/worklist.ts`。
 */
const val WORKLIST_URL = "https://mooc1-api.chaoxing.com/work/stu-work"

/**
 * 注入脚本 → 原生 的上报通道。
 *
 * 安全性说明：addJavascriptInterface 会把该对象暴露给 WebView 里加载的**所有**页面。
 * 本 App 的 WebView 只用于学习通域名，可接受；后续可换成
 * androidx.webkit 的 addWebMessageListener（可限定 origin），见《开发文档》§12。
 */
class JsBridge(
    private val activity: ComponentActivity,
    private val state: AppState,
) {
    @JavascriptInterface
    fun report(json: String) {
        activity.runOnUiThread { state.onBridgeReport(json) }
    }

    /**
     * 宿主 → 注入脚本 的命令通道（M2.4）。
     *
     * ⚠️ 安全：`addJavascriptInterface` 暴露给页面所有脚本，**不能**在这里直接 `eval`。
     * 所以只做一件事：把命令**转发**给注入脚本里注册的白名单处理器
     * （见 `src/platform/bridge.ts` 的 `dispatchCommand`）。
     */
    /**
     * **注入脚本失联回调**（2026-12-17 加，修「自动刷课卡在查看本章有没有测验」）。
     *
     * 页面整页重载后注入脚本可能没重新跑起来，此时所有命令的 `evaluateJavascript`
     * 都返回 `null`（真机 21:45–21:52 连续 6 分钟全是 `派发结果：null`，
     * UI 卡在「查看本章有没有测验」、已推进节数不再变）。
     * 连续 5 次拿不到返回就判定失联，交给外壳补注入。
     */
    var onInjectionLost: (() -> Unit)? = null
    private var nullStreak = 0

    @JavascriptInterface
    fun call(cmd: String, arg: String) {
        activity.runOnUiThread {
            state.addLog("bridge", "debug", "下发命令：$cmd（${arg.length} 字节）")
            val js = "window.__xxtDispatch && window.__xxtDispatch(" +
                quote(cmd) + "," + quote(arg) + ")"
            state.addLog("bridge", "debug", "派发 JS：${js.take(120)}")
            val wv = webViewRef
            if (wv == null) {
                state.addLog("bridge", "error", "webViewRef 为空，命令发不出去")
                return@runOnUiThread
            }
            wv.evaluateJavascript(js) { result ->
                state.addLog("bridge", "debug", "派发结果：${result ?: "null"}")
                if (result == null || result == "null") {
                    nullStreak++
                    if (nullStreak >= 5) {
                        nullStreak = 0
                        state.addLog("bridge", "warn", "注入脚本失联（连续 5 次没返回）→ 补注入一次")
                        onInjectionLost?.invoke()
                    }
                } else {
                    nullStreak = 0
                }
            }
        }
    }

    private fun quote(s: String): String =
        org.json.JSONObject.quote(s ?: "")

    /** 由 WebShell 注入，避免这里依赖 WebView 造成循环引用问题。 */
    var webViewRef: WebView? = null
}

/**
 * WebView 外壳：只做"浏览器 + 注入"，不含任何业务逻辑。
 *
 * 边界（《开发文档》§12）：本文件不包含任何与"提交作业"相关的路径或控件操作。
 */
class WebShell(
    private val activity: ComponentActivity,
    private val state: AppState,
) {
    val webView: WebView = WebView(activity)
    private var cachedScript: String? = null
    private var pausedFlag = false

    /**
     * **暂停前的当前 URL**（2026-11-07 修「恢复后整页空白」）。
     *
     * ## 为什么要记
     *
     * 暂停时的动作是 `loadUrl("about:blank")` —— 这会把 WebView 的当前页**替换成空白页**。
     * 于是恢复时 `webView.reload()` 重新加载的是 **about:blank 自己**，
     * 不是原来的业务页面 → WebView 永久空白（用户截图里只剩学习通登录页那行协议文字）。
     *
     * 实测路径（2026-11-07）：刷课页 → 切走 → 切回 → WebView 空白且无法自愈。
     *
     * ## 记什么
     *
     * 记 `webView.url`（当前页 URL），恢复时用它 `loadUrl` 回去。
     * `about:blank` 本身不记（没有意义，恢复也无内容）。
     */
    private var pausedUrl: String? = null

    private val bridge = JsBridge(activity, state)

    /** 页面加载完成的回调（宿主用它做"到了某个域就发命令"这类事）。 */
    var onPageReady: ((String) -> Unit)? = null

    /**
     * **每次 URL 变化都回调**（2026-11-06 新增）。
     *
     * 用于抓学习通 302 跳转里出现的一次性令牌 `enc` ——
     * 只有真人点课程时才生成，且只在那一次跳转的 URL 里。
     */
    var onUrlObserved: ((String) -> Unit)? = null

    init {
        // debug 包打开 WebView 远程调试，方便用 chrome://inspect 看页面与注入脚本
        val debuggable =
            (activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        // TODO(排障后还原)：临时在 release 也强制开启调试，用于定位 PDF 文档阅读器滚动容器
        WebView.setWebContentsDebuggingEnabled(true)
        if (debuggable) {
            WebView.setWebContentsDebuggingEnabled(true)
        }

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            // 学习通部分子资源仍是 http，用兼容模式放行图片等被动内容（manifest 的网络策略已限定域名）
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            allowFileAccess = false
            allowContentAccess = false
            cacheMode = WebSettings.LOAD_DEFAULT
            // 保持系统移动端 UA：这是手机 App，不伪装桌面浏览器。
            // 若后续需要对照桌面版 DOM，在这里切换 userAgentString（见《考察报告》§f.4-18）。
        }

        // 2026-12-16：默认 UA 也补上 ChaoXingStudy 标记。
        // 没切过 UA 时（例如 App 重启后直接停在刷课页）WebView 用的是系统默认 UA，
        // 不含该标记 → isChaoxing=false → 安卓 UA 会被判成"普通手机浏览器"→ 视频不上报。
        if (!webView.settings.userAgentString.contains("ChaoXingStudy")) {
            webView.settings.userAgentString = webView.settings.userAgentString + CX_UA_TAG
        }

        // ⚠️ 把 WebView 当前的真实 UA 镜像给原生 HTTP（2026-11-10）：
        // 原生请求永远和 WebView 同一身份，不再多出第四种 UA（修「session 内 UA 跳变」）。
        top.xxtauto.app.net.SimpleHttp.userAgent = webView.settings.userAgentString

        webView.addJavascriptInterface(bridge, "XXT")
        bridge.webViewRef = webView
        /** 失联就补注入（见 JsBridge.onInjectionLost 注释）。 */
        bridge.onInjectionLost = { inject(webView) }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                state.currentUrl = url ?: ""
                /** **记下 taskrefId**（2026-11-15 加）：答题页 URL 里没有它，只能从详情页记。 */
                Regex("[?&]taskrefId=(\\d+)").find(url ?: "")
                    ?.groupValues?.getOrNull(1)
                    ?.let { state.lastTaskrefId = it }
                state.injectStatus = "页面加载中…"
            }

            /**
             * **捕获每一次 URL 变化**（2026-11-06 新增）。
             *
             * ## 为什么必须有这个
             *
             * 用户手动点课程时，学习通会 302 跳转：
             * ```
             * stucoursemiddle?courseid=…
             *   → 302 /mycourse/stu?courseid=…&enc=abc123…
             * ```
             *
             * **那个 enc 只在这次跳转的 URL 里出现。**
             *
             * `onPageFinished` 只报最终 URL，中间跳转可能被合并、也可能
             * 因为 SPA 路由不触发。而 `doUpdateVisitedHistory` **每次历史记录变化都回调**，
             * 是最可靠的抓取点。
             *
             * 抓到 enc 就立刻缓存 → 之后同一门课可以自己请求章节，不用再手动点。
             */
            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                onUrlObserved?.invoke(url ?: "")
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                state.currentUrl = url ?: ""
                /** 同上：详情页 URL 里能拿到 taskrefId。 */
                Regex("[?&]taskrefId=(\\d+)").find(url ?: "")
                    ?.groupValues?.getOrNull(1)
                    ?.let { state.lastTaskrefId = it }
                state.pageTitle = view?.title ?: ""
                // 同步"能不能返回"，供顶栏显示「‹ 返回」按钮
                state.canGoBack = view?.canGoBack() ?: false
                inject(view)
                // 刷课：到了 mooc2-ans 域就自动把待执行的命令发出去
                // （课程列表/章节树要同源，跨域会被浏览器拦）
                onPageReady?.invoke(url ?: "")
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme ?: return false
                // http/https 一律留在壳内（登录、跳转、作业页都在壳里完成）
                if (scheme == "http" || scheme == "https") return false
                // chaoxing://、intent://、market:// 等交给系统处理
                return try {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                } catch (e: Exception) {
                    state.addLog("shell", "warn", "无法处理的外部链接：$uri")
                    true
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                state.progress = newProgress
            }

            override fun onConsoleMessage(cm: ConsoleMessage): Boolean {
                val msg = cm.message() ?: ""
                /**
                 * **过滤无用的页面噪音**（2026-11-05）。
                 *
                 * 学习通页面会往控制台喷大量 Mixed Content 警告：
                 *   "The page at 'https://mooc2-ans...' was loaded over HTTPS,
                 *    but requested an insecure image 'http://p.ananas.chaoxing.com/...'"
                 *
                 * 一条几百字符，一次能刷几十条 —— **把 App 自己的诊断日志全淹没了**
                 * （实测：想看章节拉取结果，结果满屏都是这个）。
                 *
                 * 这些警告对我们毫无价值（图片是 http 不代表功能有问题，
                 * 而且我们已经在 mixedContentMode 里放行了）。
                 * 所以：**含 Mixed Content / insecure 的一律丢弃**，不写进日志。
                 */
                val noise = msg.contains("Mixed Content", true) ||
                    msg.contains("insecure", true) ||
                    msg.contains("ERR_", true) ||
                    msg.contains("Failed to load resource", true)
                if (noise) return true
                state.addLog("page", "debug", "[${cm.sourceId()}:${cm.lineNumber()}] $msg")
                return true
            }

            /**
             * **拦截所有网页弹窗**（2026-11-05 加，这是个死结）。
             *
             * 用户反馈：「我现在没登陆啊，怎么老提醒我这个」——
             * 弹出的是学习通的 `detect.chaoxing.com` 提示：
             * 「您的账号于18:43在一台谷歌内核浏览器设备登入章节页面。多端登录可能会被判定异常学习…」
             *
             * ⚠️ **这个问题比"看着烦"严重得多**：
             *    `alert()` 在 WebView 里会**阻塞页面 JS 线程**，
             *    直到用户点「确定」为止 —— 期间注入脚本的探针、命令回调、
             *    自动刷课的定时器**全部停摆**。
             *
             *    所以它会同时造成：
             *      · 「提交验证码慢」——验证码提交后页面弹窗，后续流程全卡住
             *      · 「扫描卡住/只扫一个科目」——扫到一半弹窗，扫描器永远等不到页面回调
             *      · 明明没登录却反复提示多端登录（那是隐藏 WebView 的会话被判成另一台设备）
             *
             * 修法：**自动确认所有 alert**，只把内容记进日志（用户想看可以翻日志页）。
             * 页面继续跑，不再阻塞。
             */
            override fun onJsAlert(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?,
            ): Boolean {
                val msg = (message ?: "").replace("\n", " ").trim()
                state.addLog("page", "warn", "网页提示（已自动确认）：$msg")
                result?.confirm()
                return true
            }

            /** 同上，confirm 一律当「确定」。 */
            override fun onJsConfirm(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?,
            ): Boolean {
                val msg = (message ?: "").replace("\n", " ").trim()
                state.addLog("page", "warn", "网页确认框（已自动确定）：$msg")
                result?.confirm()
                return true
            }

            /**
             * prompt 一律取消（返回 null）。
             *
             * 我们的流程不依赖网页 prompt 输入 —— 需要填的内容都由注入脚本直接操作表单，
             * 或者由原生界面收集。所以这里取消是安全的，且避免阻塞。
             */
            override fun onJsPrompt(
                view: WebView?,
                url: String?,
                message: String?,
                defaultValue: String?,
                result: JsPromptResult?,
            ): Boolean {
                val msg = (message ?: "").replace("\n", " ").trim()
                state.addLog("page", "warn", "网页输入框（已取消）：$msg")
                result?.cancel()
                return true
            }
        }

        /**
         * **冷启动直达作业列表**（2026-11-27 提速）。
         *
         * 原来无条件先加载 home（i.chaoxing.com 整页好几秒），探针判登录后
         * 再导航作业列表页 —— 两次整页加载串行。现在：CookieManager 里已有
         * 学习通会话 cookie 时**直接加载作业列表页**，省掉 home 这一跳；
         * 列表页探针（homework-list）同样会判登录并触发启动流程。
         * cookie 失效时列表页会 302 到登录页，走既有的失效重登流程，不受影响。
         */
        val existingCookie = CookieManager.getInstance().getCookie("https://mooc1-api.chaoxing.com") ?: ""
        val hasSession = listOf("UID=", "_uid=", "JSESSIONID=", "uf=", "vc3=").any {
            existingCookie.contains(it)
        }
        if (hasSession) {
            state.addLog("shell", "info", "检测到会话 cookie，启动直达作业列表（跳过 home 加载）")
            webView.loadUrl(WORKLIST_URL)
        } else {
            webView.loadUrl(HOME_URL)
        }
    }

    private fun readInjectScript(): String? {
        cachedScript?.let { return it }
        return try {
            activity.assets.open("inject.js").bufferedReader().use { it.readText() }
                .also { cachedScript = it }
        } catch (e: Exception) {
            state.addLog("shell", "error", "读取 assets/inject.js 失败：${e.message}")
            null
        }
    }

    private fun inject(view: WebView?) {
        if (view == null) return
        val script = readInjectScript() ?: return
        /**
         * **回灌「进度底」**（2026-12-21 加）。
         *
         * 页面每次重建（学习通换章会重建视频 iframe）前，把本地存的
         * `objectId → 已播秒数` 塞进 `window.__xxtFloorSeed`，
         * 注入脚本 boot 时读它并写进 localStorage —— 这样即使 WebView 清过缓存，
         * 护栏也还在，第一跳 `playingTime≈5` 不会把服务端进度盖掉。
         */
        val seedJson = try {
            val uid = state.uidProvider?.invoke() ?: ""
            if (uid.isBlank()) "{}" else state.progressStore?.floorSeedJson(uid) ?: "{}"
        } catch (e: Exception) {
            "{}"
        }
        // 必须用字符串拼接而不是 Kotlin 字符串模板：脚本里含 $ 会被模板引擎吃掉
        val wrapped = "(function(){try{window.__xxtFloorSeed=$seedJson;}catch(e){}})();" +
            "(function(){try{" + script +
            "\n}catch(e){try{XXT.report(JSON.stringify({kind:'error',msg:'inject failed: '+String(e&&e.message||e)}))}catch(_){}}})();"
        view.evaluateJavascript(wrapped) { result ->
            state.addLog("shell", "debug", "注入执行返回：${result ?: "null"}")
        }
    }

    /**
     * 在 UI 线程执行 WebView 操作。
     *
     * ⚠️ **必须走这个**：WebView 的所有方法只能在创建它的线程（主线程）调用，
     * 否则会抛 `WebView method was called on thread 'Thread-N'` 并让 WebView 渲染进程崩溃
     * —— 进而拖垮整个 App 进程（实测队列在后台线程调 `loadUrl` 就是这么崩的）。
     */
    private fun onUi(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            activity.runOnUiThread(block)
        }
    }

    /**
     * 暂停 / 恢复隐藏 WebView。
     *
     * 为什么需要：原生界面（总览/预览/设置）显示时，隐藏 WebView 其实还在跑页面与网络。
     * ① 省内存省流量；② **规避 MIUI 的后台限制** —— 实测在「预览页」停留时，
     *    MIUI 会把 App 的联网白名单摘掉（`whiteListUid: wmm=del`）并直接杀进程，
     *    表现为 App 无崩溃日志地退出到桌面。
     *
     * 暂停时加载 about:blank（不是 destroy —— 那会丢 cookie 与状态）。
     *
     * ⚠️ **恢复必须用 `loadUrl(暂停前的 URL)`，不能 `reload()`**（2026-11-07 修）。
     *
     * ## 原来的 bug
     *
     * ```kotlin
     * webView.loadUrl("about:blank")   // 暂停
     * webView.reload()                 // 恢复 → 重新加载的是 about:blank！
     * ```
     *
     * `reload()` 重载的是**当前页**，而当前页已经被换成 about:blank，
     * 所以恢复后 WebView 是**永久空白**，而且再也回不去（除非重新导航）。
     * 用户截图（2026-11-07）就是这个现象：刷课页只剩一片灰白，
     * 顶部还挂着学习通登录页那行「我已阅读并同意学习通《隐私政策》和《用户协议》」。
     *
     * ## 现在的做法
     *
     * 1. 暂停前先记下 `webView.url`（空白页不记）；
     * 2. 恢复时 `loadUrl(记下的 URL)` —— 回到原来的业务页；
     * 3. 记不下 URL（首帧还没加载完）时退回 `goBack()`，
     *    再不行才 `reload()`（此时 about:blank 重载也无害，反正本来就没内容）。
     */
    fun setPaused(paused: Boolean) {
        if (paused == pausedFlag) return
        pausedFlag = paused
        onUi {
            if (paused) {
                val current = try {
                    webView.url
                } catch (e: Exception) {
                    null
                }
                pausedUrl = current?.takeIf { it.isNotBlank() && it != "about:blank" }
                state.addLog(
                    "shell", "debug",
                    "暂停隐藏 WebView（切到原生界面）" +
                        (pausedUrl?.let { "，已记住当前页：$it" } ?: "（无当前页，记住空白）"),
                )
                webView.loadUrl("about:blank")
            } else {
                val back = pausedUrl
                pausedUrl = null
                state.addLog(
                    "shell", "debug",
                    if (back != null) "恢复隐藏 WebView：回到 $back"
                    else "恢复隐藏 WebView（没有可恢复的 URL，直接 reload）",
                )
                when {
                    back != null -> webView.loadUrl(back)
                    webView.canGoBack() -> webView.goBack()
                    else -> webView.reload()
                }
            }
        }
    }

    fun reload() {
        onUi { webView.reload() }
    }

    /**
     * **主机层在阅读器区域派发一次上滑手势**（2026-11-28 加）。
     *
     * ## 背景
     * 图片 PDF 阅读器把页面图放在跨域 / origin-keyed 隔离的嵌套帧（`#panView`）里，
     * 注入 JS 读不到它的 `scrollHeight/scrollTop`，连 `contentWindow.scrollBy` 都被
     * SecurityError 拦死。但触摸事件由 WebView 输入管线分发，**不受同源策略限制** ——
     * 所以宿主直接向 WebView 派发一段人工等价的上滑（从下 3/4 滑到上 1/5），
     * 让隔离帧内部的阅读器自己感知滚动、走到它自己的完成判定。
     *
     * ⚠️ 仍是页面级等价操作：不调进度上报接口、不伪造时长，和真人手指上滑一致。
     */
    fun swipeReaderUp() {
        onUi {
            val w = webView.width
            val h = webView.height
            if (w <= 0 || h <= 0) return@onUi
            val cx = w / 2f
            val startY = h * 0.78f
            val endY = h * 0.22f
            val downTime = SystemClock.uptimeMillis()
            val durationMs = 250L
            val steps = 8

            dispatchTouch(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, cx, startY, 0))
            for (i in 1..steps) {
                val t = i.toFloat() / steps
                val y = startY + (endY - startY) * t
                dispatchTouch(
                    MotionEvent.obtain(
                        downTime,
                        downTime + (t * durationMs).toLong(),
                        MotionEvent.ACTION_MOVE,
                        cx,
                        y,
                        0,
                    ),
                )
            }
            dispatchTouch(
                MotionEvent.obtain(downTime, downTime + durationMs, MotionEvent.ACTION_UP, cx, endY, 0),
            )
        }
    }

    private fun dispatchTouch(event: MotionEvent) {
        try {
            webView.dispatchTouchEvent(event)
        } catch (e: Exception) {
            state.addLog("shell", "warn", "主机滑动派发失败：${e.message}")
        } finally {
            event.recycle()
        }
    }

    fun goBack(): Boolean {
        if (!webView.canGoBack()) return false
        onUi { webView.goBack() }
        return true
    }

    /**
     * 能不能返回（给 UI 判断要不要显示「返回」按钮用）。
     *
     * ⚠️ `WebView.canGoBack()` **必须在主线程调用**，所以这里用 `onUi` 包一层。
     * 不过 UI 组合期间频繁查询会卡帧，所以 WebShell 在每次 `onPageFinished`
     * 时把状态同步到 `state.canGoBack`，UI 直接读状态（见下面的回调）。
     */
    fun refreshCanGoBack() {
        onUi {
            val can = webView.canGoBack()
            if (state.canGoBack != can) state.canGoBack = can
        }
    }

    fun goHome() {
        onUi { webView.loadUrl(HOME_URL) }
    }

    /**
     * 让隐藏 WebView 去加载作业列表页；页面加载完成后注入脚本会自动解析并上报，
     * 原生「总览」页直接从状态取数据（Kotlin 侧不实现 HTML 解析）。
     */
    /**
     * **UA 自动切回手机**（2026-11-05 加，修「多端登录」误报）。
     *
     * ## 问题现象
     *
     * 用户截图：学习通弹窗「您的账号于19:11在一台谷歌内核浏览器设备登入章节页面。
     * 多端登录可能会被判定异常学习…」
     *
     * ## 真正的原因
     *
     * 刷课必须用**桌面 UA**（手机 UA 下学习通不记录学习进度，实测）。
     * 但原来的代码只有 `setDesktopUserAgent(true)` 一处调用，
     * **没有任何地方切回手机 UA** —— 于是：
     *
     * ```
     * 用户点「拉取我的课程」
     *   → UA 变成 "Mozilla/5.0 (Windows NT 10.0...) Chrome/120"
     *   → 从此永久是桌面 UA
     *   → 后续所有作业操作都带这个桌面身份
     *   → 学习通看到"安卓手机 cookie + Windows Chrome"，判定成第二台设备
     *   → 反复弹「多端登录可能异常」
     * ```
     *
     * ## 修法
     *
     * 任何**作业相关**的操作（拉列表/进作业/提交/采集）前，强制切回手机 UA。
     * 刷课自己会调 `setDesktopUserAgent(true)`，互不干扰。
     *
     * ⚠️ 为什么不在刷课结束时自动切回：
     *    刷课的自动推进循环跑在页面里（autoRunning），可能跨多次页面跳转，
     *    中途切 UA 会让它掉进手机版页面、学习记录失效。所以让"作业操作"主动纠正更稳。
     */
    private fun ensureMobileUserAgent() {
        if (webView.settings.userAgentString == MOBILE_UA) return
        webView.settings.userAgentString = MOBILE_UA
        /** 原生请求同步镜像（2026-11-10）：原生与 WebView 永远同一身份。 */
        top.xxtauto.app.net.SimpleHttp.userAgent = MOBILE_UA
        state.addLog("shell", "info", "作业操作前切回手机 UA（避免学习通误判多端登录）")
    }

    fun openWorklist() {
        /**
         * ⚠️ **扫描期间不许拉列表**（2026-11-05 修「作业变少」）。
         *
         * 用户反馈「为啥我作业变少了？未做的不显示了」。
         *
         * 根因：扫描器会**逐份打开作业详情/答题页**（为了采集题目）。
         * 如果这时用户（或启动即扫的定时器）又调了一次 `openWorklist`，
         * WebView 会被拉到列表页 → 扫描器期待的 `pageKind=homework-answer` 没了 →
         * 那一份采集失败；更糟的是列表页可能只加载了一半就上报，
         * `homeworks` 被替换成不完整的一份列表 → 用户看到"作业变少"。
         *
         * 所以扫描期间**拒绝**重拉列表，把当前列表保住。
         */
        if (state.scanner.running) {
            state.addLog("worklist", "warn", "扫描进行中，先不重拉作业列表（避免打断扫描 / 列表被截断）")
            return
        }
        ensureMobileUserAgent()
        state.addLog("shell", "info", "拉取作业列表（隐藏 WebView 导航）")
        onUi { webView.loadUrl(WORKLIST_URL) }
    }

    /**
     * 打开某份作业（走实测的第一跳）。
     *
     * 第一跳就是列表页 `li[data]` 里的那个 mtaskmsgspecial URL；
     * 它会自动重定向到详情页（task-work），详情页上再点「开始答题」进答题页。
     *
     * ⚠️ **必须带 `&vx=<vx>`** —— 实测缺了会返回「信息提示 / 班级id不正确」。
     */
    fun openHomework(ref: top.xxtauto.app.app.WorkRef) {
        val url = buildString {
            append("https://mooc1-api.chaoxing.com/mooc-ans/android/mtaskmsgspecial")
            append("?taskrefId=").append(ref.taskrefId)
            append("&msgId=0")
            append("&courseId=").append(ref.courseId)
            append("&userId=").append(ref.userId)
            append("&clazzId=").append(ref.clazzId)
            append("&type=work")
            append("&enc_task=").append(ref.encTask)
            append("&vx=").append(ref.vx)
        }
        ensureMobileUserAgent()
        state.addLog("shell", "info", "打开作业 ${ref.taskrefId}（第一跳）")
        onUi { webView.loadUrl(url) }
    }

    /**
     * 直接跳到作业详情页（跳过第一跳）。
     *
     * 详情页 URL 形如：
     * `/mooc-ans/work/phone/task-work?taskrefId=…&courseId=…&classId=…&userId=…&role=&source=0&enc_task=…&cpi=…&vx=…&fromGroup=0`
     *
     * `cpi` 是课程进度 id，从列表页拿不到；留空时服务端有时也能给默认卷。
     */
    fun openTaskWork(ref: top.xxtauto.app.app.WorkRef, cpi: String = "") {
        val url = buildString {
            append("https://mooc1-api.chaoxing.com/mooc-ans/work/phone/task-work")
            append("?taskrefId=").append(ref.taskrefId)
            append("&courseId=").append(ref.courseId)
            append("&classId=").append(ref.clazzId)
            append("&userId=").append(ref.userId)
            append("&role=&source=0")
            append("&enc_task=").append(ref.encTask)
            if (cpi.isNotBlank()) append("&cpi=").append(cpi)
            append("&vx=").append(ref.vx)
            append("&fromGroup=0")
        }
        state.addLog("shell", "info", "打开作业详情 ${ref.taskrefId}")
        onUi { webView.loadUrl(url) }
    }

    /**
     * 下发命令给注入脚本（白名单，见 `src/platform/bridge.ts`）。
     *
     * ⚠️ 这里只做**转发**，不 eval 任意 JS —— `addJavascriptInterface` 对页面所有脚本可见，
     * 直接 eval 等于让任何页面都能执行任意代码。
     */
    fun sendCommand(cmd: String, argJson: String = "{}") {
        // ⚠️ state.logs 是 Compose 的 mutableStateListOf，后台线程直接 add 属于未定义行为。
        // 2 秒轮询线程会高频调用本方法（每秒半次），所以日志必须切回主线程再写。
        onUi { state.addLog("shell", "debug", "下发命令 $cmd") }
        bridge.call(cmd, argJson)
    }

    /**
     * 从作业详情页跳到答题页。
     *
     * 详情页（task-work）里的「开始答题」按钮调用 `jump()`，它拼的是：
     *   `/work/phone/doHomeWork?courseId=…&workId=…&classId=…&oldWorkId=&cpi=…&mooc=1
     *    &msgId=0&source=0&checkIntegrity=true&enc=<32位 enc>&<ios_focus_problem>`
     *
     * ⚠️ `enc` 是**详情页页面级的 32 位令牌**，不在列表页里 —— 必须从详情页拿到。
     *    所以这个方法由注入脚本在详情页上执行（见 `src/adapters/chaoxing/paper.ts`）。
     */
    fun jumpToAnswerPage() {
        state.addLog("shell", "info", "从详情页进入答题页")
        sendCommand("jumpToAnswer", "{}")
    }

    /**
     * 让注入脚本采集整卷。
     *
     * 前提：当前 WebView 已经停在**答题页**（`doHomeWork`）——采集脚本要在这里
     * 用同源 fetch 逐题取 `&index=n`。
     */
    fun collectPaper(expectedCount: Int?) {
        val url = state.currentUrl
        val arg = JSONObject()
            .put("answerUrl", url)
            .put("expectedCount", expectedCount ?: JSONObject.NULL)
            .toString()
        state.collecting = true
        if (url.contains("/work/phone/doHomeWork")) {
            state.addLog(
                "shell", "info",
                "请求采集整卷（期望 ${expectedCount?.takeIf { it > 0 } ?: "未知"} 题）",
            )
        } else {
            // 还没到答题页 → 注入脚本会记下请求，等页面到了自动执行
            state.addLog("shell", "info", "请求采集整卷（等页面跳到答题页后自动执行）")
        }
        sendCommand("collectPaper", arg)
    }

    /**
     * 刷课：导航到 `mooc2-ans` 域（课程列表与章节树在那儿）。
     *
     * ⚠️ **必须同源**：浏览器会拦跨域 fetch，所以课程列表/章节树要在 mooc2-ans 域里取。
     *    章节验证码与任务卡片则在 mooc1 域（见 `openShuakeChapter`）。
     *
     * ⚠️ **2026-11-04 优化：只加载该域的轻量根路径，不加载接口页**。
     *    原来导航到 `/mooc2-ans/visit/courselistdata` —— 那是个 **POST 接口**，
     *    用 GET 打开会返回一个 35KB 的页面（没带 cookie 时还重定向到登录页），
     *    WebView 要渲染完整个页面才 `onPageFinished`，实测「拉课程」因此慢好几秒。
     *
     *    实测各候选（Node 直连）：
     *    | URL | 状态 | 字节 | 耗时 |
     *    |---|---|---|---|
     *    | `/mooc2-ans/visit/courselistdata` | 200→登录页 | 35KB | 139ms+重定向 |
     *    | **`/`** | **404** | **500B** | **196ms** |
     *    | `/robots.txt` | 404 | 500B | 37ms |
     *
     *    404 没关系 —— 我们只需要**域对了、注入脚本能跑**，
     *    课程列表是注入脚本在这个域里自己 POST 拿的，不靠页面内容。
     *    换成根路径后，页面瞬间加载完 → `onPageReady` 立刻发 `shuakeCourses`。
     */
    fun openShuakeCourses() {
        /**
         * ⚠️ **恢复根路径**（2026-11-06 修「一拉课程就让重新登录」死循环）。
         *
         * ## 之前改错在哪
         *
         * 2026-11-05 为了修「章节拉不到」，把这里从域名根改成了
         * `/mooc2-ans/visit/interaction`。结果**引入更严重的回归**：
         *
         * ```
         * 拉课程 → 导航 interaction → 服务端 302 到 passport2/login
         *        → 会话失效检测判失效 → 踢回登录 → 用户登完再点又重复
         * ```
         *
         * 实测日志（2026-11-06 20:30）：
         * ```
         * [shell] 切到桌面 UA
         * [shell] 切到课程域（mooc2-ans 课程列表页）
         * [login] 检测到会话失效：页面已跳回登录页
         * [page] redirect to passport2-api.../passport404.html（CORS 拦截）
         * [inject] 拉课程列表失败：Failed to fetch
         * ```
         *
         * ## 根路径为什么可用
         *
         * 根路径虽然是 404，但它**同域、不重定向、瞬间加载完**，
         * 注入脚本在这个域里 POST `/mooc2-ans/visit/courselistdata`
         * 一直能拿到 138597 字节 / 53 门课（v2.4.0 起实测稳定）。
         *
         * 课程列表根本不靠页面内容 —— 靠的是那个 POST。
         * 所以 404 完全没关系。章节的问题是接口参数问题，
         * 不该靠改这个 URL 来修。
         */
        /**
         * **用 WebView 原生 POST 拉课程列表**（2026-11-06 最终解法）。
         *
         * ## 为什么必须换掉 JS fetch
         *
         * 实测（21:14 日志）：无论根路径还是 interaction，
         * 页面都会落到 404 / passport2 域，JS 里
         * `fetch("/mooc2-ans/visit/courselistdata")` 一律 `Failed to fetch`
         * （POST 被 302 到 passport2-api 后 CORS 拦截）。
         *
         * ## postUrl 的优势
         *
         * `WebView.postUrl()` 是**浏览器原生导航**，不是 JS XHR：
         *  - 不受页面 origin / CORS 限制
         *  - 自动带该域 cookie
         *  - POST 响应直接渲染成页面
         *
         * 渲染出来的页面就是 `div.course` 课程列表，
         * 注入脚本用 `parseCourseList(document.documentElement.outerHTML)`
         * 直接读 DOM 即可，完全不用再发一次请求。
         */
        state.addLog("shell", "info", "原生 POST 课程列表（mooc2-ans）")
        val postData = "courseType=1&courseFolderId=0&query=&superstarClass=0"
        onUi {
            webView.postUrl(
                "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/courselistdata",
                postData.toByteArray(Charsets.UTF_8),
            )
        }
    }

    /** 刷课：导航到章节学习页（mooc1 域），用于取验证码与任务卡片。 */
    fun openShuakeChapter(
        courseId: String,
        clazzId: String,
        cpi: String,
        chapterId: String,
        enc: String,
    ) {
        val url =
            "https://mooc1.chaoxing.com/mycourse/studentstudy" +
                "?chapterId=$chapterId&courseId=$courseId&clazzid=$clazzId" +
                "&cpi=$cpi&mooc2=1&enc=$enc"
        state.addLog("shell", "info", "打开章节学习页 $chapterId")
        onUi { webView.loadUrl(url) }
    }

    /**
     * **导航到任务卡页面 —— 真正让播放器渲染出来**（2026-11-07 加，刷课关键一步）。
     *
     * ## 为什么必须导航
     *
     * 之前一直在注入脚本里用 `fetch('/mooc-ans/knowledge/cards?…')` **取 HTML 字符串**，
     * 然后用正则/JSON 解析里面的 `mArg.attachments` 来"拿到任务列表"。
     *
     * 这只能拿到**数据**，拿不到**播放器**：
     * - `video` 元素数量永远是 **0**（日志实测 `video 0 个`）
     * - `playbackRate` 无处可设
     * - 「继续播放 / 下一节」点了也没反应
     *
     * ⇒ **刷课的本质是让页面自己把视频渲染出来，我们再在活页面上调倍速。**
     * 拿 HTML 字符串解析只是"诊断"，不是"刷课"。
     *
     * ## 用法
     *
     * 验证码通过后调这个方法，WebView 会真正跳到 `/knowledge/cards`，
     * 由学习通自己的 JS 渲染出 `<video>` / pptx / pdf。
     * 之后 `shuakeSetSpeed` / `shuakePlay` / `shuakeNext` 才会真正生效。
     */
    fun openTaskCards(
        courseId: String,
        clazzId: String,
        cpi: String,
        chapterId: String,
    ) {
        val url =
            "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards" +
                "?clazzid=$clazzId&courseid=$courseId&knowledgeid=$chapterId" +
                "&num=0&ut=s&cpi=$cpi&mooc2=1&isMicroCourse=false&editorPreview=0"
        state.addLog("shell", "info", "导航到任务卡页（让播放器渲染）：$chapterId")
        onUi { webView.loadUrl(url) }
    }

    /**
     * **打开超星思政图书阅读器**（2026-12-18 加，图书阅读任务点 `type=read`）。
     *
     * 页面里的「去阅读」是 `window.open(...)`，WebView 没开多窗口 → 点了没反应
     * （真机实测：URL、正文、窗口数全无变化）。所以由注入脚本拼好
     * `/mooc-ans/course/<bookId>.html?_from_=…`（会 302 到 `/mooc-ans/zt/<bookId>.html`
     * 专题阅读器）交给宿主 `loadUrl` —— 和用户亲手点「去阅读」等价。
     */
    fun openReadPage(url: String) {
        if (url.isBlank()) return
        state.addLog("shell", "info", "打开图书阅读器：${url.take(90)}…")
        onUi { webView.loadUrl(url) }
    }

    /**
     * **用原生请求抓页面，再塞进 WebView 渲染**（2026-11-08 加，绕开反爬）。
     *
     * ## 为什么需要这个
     *
     * 实证：同一个 URL、同一份 cookie（26 项）、同一个桌面 UA ——
     *
     * | 客户端 | 结果 |
     * |---|---|
     * | Python `urllib` | ✅ HTTP 200，**不触发反爬** |
     * | App 的 `webView.loadUrl` | ❌ 302 → `antispiderShowVerify.ac` |
     *
     * ⇒ 反爬认的是 **WebView 指纹**（本机 WebView = `83.0.4103.101`，
     * 2020 年版本，页面脚本报 `Object.hasOwn is not a function`），
     * 不是 cookie、不是 UA。
     *
     * ## 做法
     *
     * 1. 原生 `SimpleHttp` 带 cookie 抓 HTML（**和 Python 同机制，不触发反爬**）
     * 2. `loadDataWithBaseURL(baseUrl=真实 mooc1 地址, html)` 塞进 WebView
     *    —— baseURL 用真实域，这样：
     *    - 页面里的相对路径资源（`/ananas/...`）能正常解析
     *    - `document.domain`/同源判断正确，播放器 iframe 才有机会加载
     *    - cookie 仍按 mooc1 域自动带上
     *
     * ## 风险（必须实测）
     *
     * `loadDataWithBaseURL` 的文档 origin 与真实网络 origin **不是同一个**，
     * 某些依赖 `location.href` 精确匹配或 `XHR withCredentials` 的脚本可能失败。
     * 视频播放器用的是 iframe（`ananas/modules/video/index.html`），
     * 它**会自己发起新的网络请求** —— 那一次请求是真实导航，可能又被反爬拦。
     *
     * 所以这个方法先拿来做**验证性实验**：如果播放器能出来，就说明方案可行。
     *
     * @return true = 已抓取并塞入；false = 抓取失败（调用方应回退到导航）
     */
    /**
     * **任务卡是否已经通过原生注入渲染过**（2026-11-09 加）。
     *
     * 用途：`onShuakeTasks` 解析出任务后会回调 `onOpenTaskCards`，
     * 但注入路线**已经渲染好了** —— 再导航会把页面覆盖掉，还再撞一次反爬。
     *
     * 所以注入成功后置 true，`onOpenTaskCards` 看到它就跳过导航。
     * 每次点新章节前由调用方重置为 false。
     */
    var taskCardsInjected: Boolean = false
        private set

    /**
     * 用原生请求抓页面，再塞进 WebView 渲染（方案 A）。
     */
    fun loadHtmlWithBase(
        url: String,
        baseUrl: String,
        referer: String? = null,
    ): Boolean {
        /** ⚠️ 第一行就打标记 —— 之前怀疑"方法没被调用"，靠这行能立刻区分。 */
        state.addLog("shell", "info", "【loadHtmlWithBase 进入】url=${url.take(60)}…")
        state.addLog("shell", "info", "原生抓取后注入渲染：$url")
        /**
         * ⚠️⚠️ **改成全异步，不再 `t.join()`**（2026-11-10 修「提交好慢 / 重复提交」）。
         *
         * ## 原实现的问题
         *
         * `t.join(25_000)` 是**在主线程**上阻塞等待网络请求 —— UI 最长卡 25 秒。
         * 用户点「提交验证码」后界面没反应，以为没点着又点一次 → **重复提交**；
         * 而且这 25 秒里任何点击都排不上队，感觉就是"慢"。
         *
         * ## 现在
         *
         * 网络请求在后台线程，抓到结果后 `onUi { ... }` 切回主线程注入 +
         * 通知宿主。**方法立即返回**，UI 全程不卡。
         *
         * 返回值改为"是否已启动异步任务"，由 `onNativeFetchResult` 回调把
         * 成功/失败告诉宿主（用于自适应切换路线）。
         */
        Thread {
            val r = top.xxtauto.app.net.SimpleHttp.fetchPageWithWebViewCookies(
                url = url,
                referer = referer,
                /** NATIVE 任务卡抓取：章节级节奏，10s ± 40% 抖动（2026-11-10 加）。 */
                paceGapMs = 10_000L,
            )
            val ok = r.isOk && r.body.isNotEmpty()
            val txt = if (ok) String(r.body, Charsets.UTF_8) else ""
            val isAnti = ok && (
                txt.contains("antispiderShowVerify") ||
                    txt.contains("processVerify.ac") ||
                    (txt.contains("验证码") && txt.contains("<img") && txt.length < 8000)
            )

            if (!ok || isAnti) {
                state.addLog(
                    "shell", "warn",
                    if (isAnti) "原生抓取也拿到反爬页（${txt.length} 字节）"
                    else "原生抓取失败：HTTP ${r.code} / ${r.contentType}",
                )
                /** 通知宿主切到 NAVIGATE 路线。 */
                onUi { onNativeFetchResult?.invoke(false) }
                return@Thread
            }

            state.addLog("shell", "info", "原生抓取成功 ${txt.length} 字符，准备注入")
            /** 把同一份 HTML 送去解析任务（注入只解决渲染，不解决数据）。 */
            try {
                val payload = org.json.JSONObject().put("html", txt).toString()
                state.addLog(
                    "shell", "info",
                    "把抓到的 HTML 送去解析任务（${payload.length} 字符）",
                )
                onUi { sendCommand("shuakeParseTasksFromHtml", payload) }
            } catch (e: Exception) {
                state.addLog("shell", "warn", "送解析失败：${e.message}")
            }

            onUi {
                webView.loadDataWithBaseURL(
                    /** baseURL 用真实域 —— 相对资源、同源判断才正确。 */
                    baseUrl,
                    txt,
                    "text/html",
                    "UTF-8",
                    null,
                )
                state.addLog("shell", "info", "已用 loadDataWithBaseURL 注入（base=${baseUrl.take(60)}）")
                /** 标记注入成功 → `onOpenTaskCards` 不再导航覆盖。 */
                taskCardsInjected = true
                onNativeFetchResult?.invoke(true)
            }
        }.apply { isDaemon = true }.start()

        /** 立即返回：表示"异步任务已启动"，真实结果走 [onNativeFetchResult]。 */
        return true
    }

    /** 原生抓取结果回调：true=注入成功（继续 NATIVE），false=撞反爬（转 NAVIGATE）。 */
    var onNativeFetchResult: ((Boolean) -> Unit)? = null

    /** 重置注入标记（点新章节 / 回课程列表时调）。 */
    fun resetTaskCardsInjected() {
        taskCardsInjected = false
    }

    /**
     * 切换 User-Agent。
     *
     * ⚠️ **为什么刷课需要换 UA**（实测 2026-11-04）：
     * 学习通在**手机 UA + 非 App 环境**下，章节学习页会显示
     * 「手机浏览器无法记录您的学习信息，为保证学习成绩，请使用学习通App进行学习」，
     * 也就是**学习进度根本不会被记录** —— 刷课等于白刷。
     * 换成桌面 UA 后这个提示消失，学习记录才正常。
     *
     * 注意：这**只影响刷课页**；作业相关页面保持手机 UA（它们本来就支持手机版）。
     */
    fun setDesktopUserAgent(desktop: Boolean) {
        val ua = if (desktop) {
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36" + CX_UA_TAG
        } else {
            MOBILE_UA
        }
        if (webView.settings.userAgentString == ua) return
        webView.settings.userAgentString = ua
        /** 原生请求同步镜像（2026-11-10）：原生与 WebView 永远同一身份。 */
        top.xxtauto.app.net.SimpleHttp.userAgent = ua
        state.addLog(
            "shell", "info",
            if (desktop) "切到桌面 UA（刷课用，学习记录才生效）" else "切回手机 UA",
        )
    }

    /** 桌面 UA 模式下缓存 cookie 仍可用（同域）。 */
    fun openUrl(url: String) {
        onUi { webView.loadUrl(url) }
    }

    /** onPause 时落盘 cookie —— 小米/MIUI 上不落盘可能丢登录态。 */
    fun flushCookies() {
        CookieManager.getInstance().flush()
    }

    /**
     * **退出登录 / 清会话**（2026-11-05 加）。
     *
     * 用户反馈「没地方让我登录」→ 设置页加了「退出登录（换账号）」按钮。
     *
     * 退出登录必须做三件事，缺一不可：
     *  1. 清 CookieManager 里的 cookie（否则 WebView 下次请求仍带旧凭据）
     *  2. 清 WebView 的缓存/表单（避免自动填充旧账号）
     *  3. 把页面导航到登录页（让用户能马上重新登）
     */
    fun clearSession() {
        onUi {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            webView.clearCache(true)
            webView.clearFormData()
            webView.clearHistory()
            webView.loadUrl("https://passport2.chaoxing.com/mlogin?fid=&newversion=true&refer=https%3A%2F%2Fi.chaoxing.com")
        }
        /**
         * **换号必须连旧号的列表缓存一起清**（2026-12-16 加）。
         *
         * 用户反馈「换号登录之后没法拉取另一个号的课程」：原来只清 cookie，
         * 课程/作业缓存还在 → 下次启动把**旧号**的课回填到界面，
         * 而「拉取我的课程」按钮只在课程为空时显示，新号的课根本拉不了。
         * 这里同时清：① 磁盘缓存（ListCache）② 内存里的课程/章节/作业列表。
         */
        runCatching { top.xxtauto.app.app.ListCache(activity).clearAccountData() }
        state.homeworks = emptyList()
        with(state.shuake) {
            courses = emptyList()
            chapters = emptyList()
            tasks = emptyList()
            selectedCourse = null
            selectedChapter = null
            phase = "空闲"
            statusText = ""
        }
        state.addLog("shell", "warn", "已清除学习通登录态（cookie / 缓存 / 表单），并清掉旧号的课程/作业列表缓存")
    }

    fun destroy() {
        webView.destroy()
    }
}
