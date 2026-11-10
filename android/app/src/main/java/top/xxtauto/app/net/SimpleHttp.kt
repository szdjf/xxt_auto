package top.xxtauto.app.net

import android.webkit.CookieManager
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 极简 HTTP 客户端（只用 JDK，不引第三方库）。
 *
 * 用途：
 *  - 拉验证码图片（`GET /mooc-ans/verifyCode/stuWork`）
 *  - **跟随重定向抓章节页**（`fetchPageWithWebViewCookies`，2026-11-07 加）
 *
 * ⚠️ 凭据（学习通 cookie）由 WebView 的 CookieManager 管理；
 *    `get()` **不**带学习通凭据，只用于取公开端点；
 *    `fetchPageWithWebViewCookies()` 会读取 CookieManager 并把它们带上去。
 */
object SimpleHttp {

    /**
     * **与 WebView 一致的 UA**（2026-11-10 改，修「session 内 UA 跳变」）。
     *
     * ## 原来的问题
     *
     * WebView 的 UA 是**动态切换**的（作业前切手机 UA、刷课切桌面 UA，
     * 见 `WebShell.setDesktopUserAgent`），而原生请求硬编码 Windows Chrome 120
     * —— 服务端看到**同一个 JSESSIONID 在短时间内换平台身份**，
     * 是典型的「session 被脚本接管」特征。
     *
     * ## 现在
     *
     * 这个字段由 `WebShell` **镜像维护**：
     * init 时捕获真实默认值，`setDesktopUserAgent` / `ensureMobileUserAgent`
     * 切换时同步写入 —— 原生请求永远和当前 WebView 的身份一致，
     * 不再多出第四种 UA。
     */
    @Volatile
    var userAgent: String = top.xxtauto.app.web.MOBILE_UA

    data class Response(
        val code: Int,
        val body: ByteArray,
        val contentType: String,
    ) {
        val isOk: Boolean get() = code in 200..299
    }

    /**
     * **同名 cookie 去重**（2026-11-08 发现，2026-11-10 抽成公用）。
     *
     * `CookieManager.getCookie(url)` 会把 `chaoxing.com` 与 `.chaoxing.com`
     * 两个域的同名 cookie **都拼进来**，形成「同名不同值」的非法 Cookie 头
     * → 服务端解析冲突 → **直接判风险**。
     *
     * 实测：32 项 → 去重后 20 项（JSESSIONID/_uid/_d/UID/vc3/uf 等
     * 各出现两次且值不同）。
     */
    private fun dedupeCookies(raw: String): String {
        val seen = LinkedHashMap<String, String>()
        for (part in raw.split(";")) {
            val p = part.trim()
            if (p.isEmpty()) continue
            val name = p.substringBefore("=").trim()
            if (name.isEmpty()) continue
            if (!seen.containsKey(name)) seen[name] = p
        }
        return seen.values.joinToString("; ")
    }

    /**
     * **用 WebView 的 cookie 抓一个页面，并让 JDK 自己跟随 302**（2026-11-07 新增）。
     *
     * ## 为什么必须走原生侧
     *
     * 课程中间页 `mooc1.chaoxing.com/visit/stucoursemiddle` 会 302 到
     * `mooc2-ans.chaoxing.com/mooc2-ans/mycourse/stu?...&enc=…`，一次就带回完整章节树
     * （实测 103KB，Python 直连验证）。
     *
     * 但在 WebView 里用 `fetch()` 去请求中间页会 **`TypeError: Failed to fetch`**
     * —— 因为当前页面在 `mooc2-ans` 域，跨域请求 `mooc1` 域被同源策略拦掉，
     * 而且重定向后还要跨回来，CORS 预检必挂（实测日志确认）。
     *
     * 原生侧 `HttpURLConnection` **没有同源策略**，只要手工把 CookieManager 里的
     * cookie 塞进请求头，就能像浏览器一样跟随整条重定向链。
     *
     * ## 节奏闸门（2026-11-10 加）
     *
     * 敏感页面请求统一过 [RateGate]：全局串行 + `paceGapMs ± 40%` 抖动间隔。
     * 实测「第 1 次成功、紧接着 2/3/4 次全拦」＝请求连发烧风控计数器。
     *
     * | 调用方 | paceGapMs |
     * |---|---|
     * | 预检（逐门 studentcourse）| 1500 |
     * | 点课/点章节的中间页 + 章节树（默认）| 2500 |
     * | NATIVE 任务卡抓取（WebShell.loadHtmlWithBase）| 10_000 |
     *
     * @param url 要抓的 URL（通常是课程中间页）
     * @param referer 可选 Referer（部分接口校验）
     * @param paceGapMs 节奏闸门基数（毫秒）；≤0 表示不过闸门
     * @return HTTP 响应；网络异常时 `code = -1`
     */
    fun fetchPageWithWebViewCookies(
        url: String,
        referer: String? = null,
        timeoutMs: Int = 20_000,
        paceGapMs: Long = 2_500L,
    ): Response {
        if (paceGapMs > 0 && !RateGate.acquire(paceGapMs)) {
            return Response(-1, ByteArray(0), "节奏闸门被中断")
        }
        try {
            var conn: HttpURLConnection? = null
            return try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    // ⚠️ 必须 true：中间页 → 章节页 靠这一次跳转拿到带 enc 的最终 URL
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", userAgent)
                    /**
                     * ⚠️⚠️ **不再发 Accept / Accept-Language**（2026-11-08 实验）。
                     *
                     * ## 对照结论
                     *
                     * 同一份 cookie、同一 URL：
                     * - **Python 只发 UA + Cookie + Referer** → HTTP 200，**不触发反爬**
                     * - **App 多发 `Accept` 和 `Accept-Language`** → **反爬到反爬页**
                     *
                     * 学习通的反爬会看这几个"浏览器协商头"：
                     * 真实浏览器导航时 `Accept` 带的是 `text/html,...` **但还会带
                     * `Sec-Fetch-*` 一整组**；我们只发 `Accept` 不发 `Sec-Fetch-*`，
                     * 反而构成"看起来像脚本"的特征组合。
                     *
                     * 干脆对齐 Python：**只发最小必要头**。
                     */
                    if (referer != null) setRequestProperty("Referer", referer)
                    // 把 WebView 里当前会话的 cookie 带上去（按目标 URL 取，CookieManager 会
                    // 自动筛出该域可用的那些）
                    val cookie = try {
                        CookieManager.getInstance().getCookie(url)
                    } catch (t: Throwable) {
                        null
                    }
                    if (!cookie.isNullOrBlank()) {
                        val deduped = dedupeCookies(cookie)
                        val rawCount = cookie.split(";").count { it.isNotBlank() }
                        if (deduped.split(";").size != rawCount) {
                            android.util.Log.d(
                                "XXT",
                                "[cookieDedup] 原始 $rawCount 项 → 去重后 ${deduped.split(";").size} 项",
                            )
                        }
                        setRequestProperty("Cookie", deduped)
                    }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.let { s ->
                    ByteArrayOutputStream().also { out ->
                        s.use { input ->
                            val buf = ByteArray(8192)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                            }
                        }
                    }.toByteArray()
                } ?: ByteArray(0)
                Response(code, body, conn.contentType ?: "")
            } catch (e: Exception) {
                Response(-1, ByteArray(0), e.message ?: e.javaClass.simpleName)
            } finally {
                conn?.disconnect()
            }
        } finally {
            if (paceGapMs > 0) RateGate.release()
        }
    }

    /**
     * **抓章节验证码图**（2026-11-08 加，专治 202 反爬页）。
     *
     * ## 问题
     *
     * 抓 `/mooc-ans/verifyCode/studychapter` 拿到 **HTTP 202 + text/html**（反爬页），
     * 而 **Python 用同一份 cookie 同一 URL 拿得到 200 image/jpeg**。
     *
     * ## 对照结论（逐项排查）
     *
     * | 变量 | Python（成功）| 本方法（原实现，失败）|
     * |---|---|---|
     * | Accept | 不发 | `image/...`（已测：发不发都成功）|
     * | **`Sec-Fetch-*` 三个头** | **不发** | **发了 3 个** ← 嫌疑最大 |
     * | Accept-Language | 不发 | 发了 |
     *
     * 服务端对这类"浏览器安全嗅探头"很敏感 —— 真实取图请求由 `<img>` 发起，
     * 不会带 `Sec-Fetch-Site: same-origin` 这种组合。
     *
     * ## 现在
     *
     * **对齐 Python 的最小头集**：只发 UA + Cookie（+ 可选 Referer）。
     * 不再自己发明浏览器头。
     *
     * 2026-11-10：UA 改用 [userAgent]（镜像 WebView），cookie **补上去重**
     * （原来这条路径没去重，32 项同名重复可能还在发生）。
     * 不过 RateGate —— 取图是恢复流程的一环，量极小，不能被节奏限制拖慢。
     *
     * @param debugTag 非空时把 cookie 长度写进日志（排障用，不泄露值）
     */
    fun fetchCaptchaImage(
        url: String,
        referer: String? = null,
        timeoutMs: Int = 20_000,
        debugTag: String? = null,
    ): Response {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent)
                /** 只发 UA + Cookie（+ Referer），**不发 Sec-Fetch-\* 等嗅探头**。 */
                if (referer != null) setRequestProperty("Referer", referer)
                val cookie = try {
                    CookieManager.getInstance().getCookie(url)
                } catch (t: Throwable) {
                    null
                }
                if (!cookie.isNullOrBlank()) setRequestProperty("Cookie", dedupeCookies(cookie))
                if (debugTag != null) {
                    val names = cookie?.split(";")?.mapNotNull {
                        it.substringBefore("=").trim().ifBlank { null }
                    } ?: emptyList()
                    android.util.Log.d(
                        "XXT",
                        "[$debugTag] cookie ${cookie?.length ?: 0} 字符 / ${names.size} 项：${names.joinToString(",")}",
                    )
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            /** ⚠️ 显式标注 `ByteArray` —— 否则 Kotlin 推断成 `Any`（两个分支的公共父类）。 */
            val body: ByteArray = stream?.let { s ->
                ByteArrayOutputStream().also { out ->
                    s.use { input ->
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }
            }?.toByteArray() ?: ByteArray(0)
            Response(code, body, conn.contentType ?: "")
        } catch (e: Exception) {
            Response(-1, ByteArray(0), e.message ?: e.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    fun get(
        url: String,
        timeoutMs: Int = 15_000,
        headers: Map<String, String> = emptyMap(),
    ): Response {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let { s ->
                ByteArrayOutputStream().also { out ->
                    s.use { input ->
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }.toByteArray()
            } ?: ByteArray(0)
            Response(code, body, conn.contentType ?: "")
        } catch (e: Exception) {
            Response(-1, ByteArray(0), e.message ?: e.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }
}
