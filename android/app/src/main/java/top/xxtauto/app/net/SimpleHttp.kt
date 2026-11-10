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

    data class Response(
        val code: Int,
        val body: ByteArray,
        val contentType: String,
    ) {
        val isOk: Boolean get() = code in 200..299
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
     * @param url 要抓的 URL（通常是课程中间页）
     * @param referer 可选 Referer（部分接口校验）
     * @return HTTP 响应；网络异常时 `code = -1`
     */
    fun fetchPageWithWebViewCookies(
        url: String,
        referer: String? = null,
        timeoutMs: Int = 20_000,
    ): Response {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                // ⚠️ 必须 true：中间页 → 章节页 靠这一次跳转拿到带 enc 的最终 URL
                instanceFollowRedirects = true
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
                )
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
                 * `HttpURLConnection` 会自动补 `Accept-Encoding` 等底层头，无需我们管。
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
                    /**
                     * ⚠️⚠️ **必须给 cookie 去重**（2026-11-08 修，原生请求被反爬的真因）。
                     *
                     * 打印实际请求头发现：
                     * ```
                     * items=32 names=JSESSIONID,route,fid,_uid,_d,UID,vc3,uf,cx_p_token,
                     * p_auth_token,xxtenc,DSSTASH_LOG,   ← 从这里开始重复
                     * JSESSIONID,fid,_uid,_d,UID,vc3,uf,cx_p_token,p_auth_token,xxtenc,DSSTASH_LOG,…
                     * ```
                     * `JSESSIONID`/`_uid`/`_d`/`UID`/`vc3`/`uf` 等**各出现两次**且值不同。
                     *
                     * `CookieManager.getCookie(url)` 会把 `chaoxing.com` 与 `.chaoxing.com`
                     * 两个域的同名 cookie **都拼进来**，形成「同名不同值」的非法 Cookie 头
                     * → 服务端解析冲突 → **直接判风险**。
                     *
                     * Python 侧按域优先级去重（26 项）所以不触发反爬 —— 这就是差异所在。
                     */
                    val rawCount = cookie.split(";").count { it.isNotBlank() }
                    val seen = LinkedHashMap<String, String>()
                    for (part in cookie.split(";")) {
                        val p = part.trim()
                        if (p.isEmpty()) continue
                        val name = p.substringBefore("=").trim()
                        if (name.isEmpty()) continue
                        if (!seen.containsKey(name)) seen[name] = p
                    }
                    setRequestProperty("Cookie", seen.values.joinToString("; "))
                    if (seen.size != rawCount) {
                        android.util.Log.d(
                            "XXT",
                            "[cookieDedup] 原始 $rawCount 项 → 去重后 ${seen.size} 项",
                        )
                    }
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
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
                )
                /** 只发 UA + Cookie（+ Referer），**不发 Sec-Fetch-\* 等嗅探头**。 */
                if (referer != null) setRequestProperty("Referer", referer)
                val cookie = try {
                    CookieManager.getInstance().getCookie(url)
                } catch (t: Throwable) {
                    null
                }
                if (!cookie.isNullOrBlank()) setRequestProperty("Cookie", cookie)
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