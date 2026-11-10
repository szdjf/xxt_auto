package top.xxtauto.app.login

import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.CookieManager
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 登录结果。用密封类强制调用方处理每一种情况——尤其是"要验证码"和"该降级到网页登录"。
 */
sealed interface LoginResult {
    /** 登录成功，cookie 已经交给 WebView。 */
    data class Success(val message: String) : LoginResult

    /** 服务端要验证码：把图片渲染出来交人工输入，不自动识别。 */
    data class NeedCaptcha(val message: String, val image: ByteArray?) : LoginResult

    /** 命中二次验证 / 滑块 / 未知风控：不在壳外硬闯，交给学习通登录页由用户自己过。 */
    data class NeedWebFallback(val reason: String) : LoginResult

    /** 明确的失败（密码错、参数错等）。 */
    data class Failed(val message: String) : LoginResult
}

/**
 * 学习通登录客户端。
 *
 * 铁律 4（硬约束，改这个文件前先读 docs/02-开发文档.md §1.2）：
 * 1. 密码**只作为方法参数与局部变量存在**，绝不赋值给字段、绝不入 Settings/SharedPreferences/文件/剪贴板；
 * 2. 一切日志过 [Redact.of]；请求体与响应体原文**不进日志**；
 * 3. 验证码只把图片字节交给 UI 渲染，不落盘、不识别；
 * 4. cookie 只在内存里，成功后交给 WebView 的 CookieManager，不自己另存一份。
 *
 * ⚠️ 待实测项（见 docs/03-考察报告.md）：
 *  - AES key `u2oh6Vu^HWe4_AES` 来自第三方实现（2023），**本机未验证**是否仍有效；
 *  - 登录页的验证码图片接口**没有可靠证据**，本文件只做"尝试候选端点 + 失败即降级"，不猜协议。
 */
class LoginClient {

    companion object {
        private const val AES_KEY = "u2oh6Vu^HWe4_AES" // 第三方实现实测值（2023）
        private const val LOGIN_PAGE = "https://passport2.chaoxing.com/login"
        private const val LOGIN_POST = "https://passport2.chaoxing.com/fanyalogin"

        /** 候选验证码端点：来自 chaoxing-samueli/api/captcha.py（已核实其用法，但属于 mooc1 流程，登录流程是否共用待实测）。 */
        private const val CAPTCHA_CANDIDATE = "https://mooc1.chaoxing.com/processVerifyPng.ac"

        /**
         * 【2026-11-03 真机实测】学习通登录页有两个版本，由 UA 决定：
         *  - 移动 UA → `https://passport2.chaoxing.com/mlogin?null`（手机版登录页）
         *  - 桌面 UA → `https://passport2.chaoxing.com/login`
         * 而所有**已知可用**的第三方登录实现走的都是「桌面 UA + /login + POST fanyalogin」，
         * 所以这里刻意用桌面 UA，复现已验证的组合，不去赌手机版登录协议。
         * （实测确认 /login 页面上 `input#uuid` 与 `input#enc` 都是 32 字符，登录依赖的令牌还在。）
         */
        private const val UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/129.0.0.0 Safari/537.36 Edg/129.0.0.0"
    }

    /** 仅内存的 cookie 罐；不带任何持久化。 */
    private val cookieJar = LinkedHashMap<String, String>()

    fun loginAsync(
        username: String,
        password: String,
        captcha: String?,
        onDone: (LoginResult) -> Unit,
    ) {
        // password 只作为参数往下传，不保存到任何字段
        Thread {
            val result: LoginResult = try {
                doLogin(username, password, captcha)
            } catch (t: Throwable) {
                LoginResult.Failed("网络异常：" + Redact.of(t.message ?: t.javaClass.simpleName))
            }
            Handler(Looper.getMainLooper()).post { onDone(result) }
        }.apply { isDaemon = true }.start()
    }

    /** 尝试取验证码图片（候选端点，失败返回 null → UI 会引导走网页登录）。 */
    fun fetchCaptchaAsync(onImage: (ByteArray?) -> Unit) {
        Thread {
            val bytes = try {
                val conn = (URL("$CAPTCHA_CANDIDATE?t=" + (0..2147483647).random()).openConnection()
                    as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15000
                    readTimeout = 15000
                    setRequestProperty("User-Agent", UA)
                    setRequestProperty("Cookie", cookieHeader())
                    setRequestProperty("Accept", "image/*")
                }
                val type = conn.contentType ?: ""
                val body = if (conn.responseCode == 200 && type.contains("image")) {
                    conn.inputStream.use { it.readBytes() }
                } else {
                    null
                }
                captureCookies(conn)
                conn.disconnect()
                body
            } catch (t: Throwable) {
                null
            }
            Handler(Looper.getMainLooper()).post { onImage(bytes) }
        }.apply { isDaemon = true }.start()
    }

    /**
     * 把登录得到的 cookie 交给 WebView，之后的页面（作业列表/**课程域**/答题页）就带着会话了。
     *
     * ⚠️ **2026-11-07 重写：原来按 host 精确写入，导致课程域 `mooc2-ans` 拿不到身份 cookie。**
     *
     * ## 原来的 bug（真机取证，`app_webview/Default/Cookies` 直接读出来的）
     *
     * ```kotlin
     * val hosts = listOf("https://chaoxing.com", "https://i.chaoxing.com",
     *                    "https://mooc1.chaoxing.com", "https://mooc1-api.chaoxing.com",
     *                    "https://passport2.chaoxing.com")   // ← 没有 mooc2-ans
     * cm.setCookie(host, "$k=$v; path=/")                      // ← 没带 Domain
     * ```
     *
     * `setCookie(url, "k=v; path=/")` 写出来的是 **host-only cookie**：只对那个精确 host 生效。
     * 实测每个 host 上的身份 cookie（`UID`/`_uid`/`p_auth_token`/`cx_p_token`/`xxtenc`/`uf`/`vc3`）
     * 创建时间戳**完全相同**（`...54073xxx`），就是这 5 次循环写出来的。
     *
     * 而 `mooc2-ans.chaoxing.com` 上只有 `k8s`/`route`/`jrose` 三个，
     * 且 `jrose` 后缀是 `.mooc2-1`（服务端现签的），不是 `.mooc-p2`（登录身份签的）
     * → **课程域压根没有身份**。
     *
     * 后果：刷课页拉课程 → `mooc2-ans/visit/courselistdata` 直接 302 到 `passport2/login`
     * → 25 秒超时 → 界面灰白（只剩登录页那行协议文字）。
     *
     * ## 修法
     *
     * 写 **domain cookie**（`Domain=.chaoxing.com`），一次覆盖所有子域；
     * 再对几个已知的子域各写一遍 host-only 版本做兜底（有些服务端读 host-only 更稳）。
     *
     * 关键：`Domain=.chaoxing.com` 前那个点必须留 —— 它是 RFC 6265 里 domain cookie 的标记，
     * 少了点就退化成 host-only，等于没改。
     */
    fun exportCookiesToWebView(): Int {
        val cm = CookieManager.getInstance()
        /**
         * 顶级域：写 domain cookie，覆盖全部子域（含 mooc2-ans）。
         * 这里必须带 `Domain=.chaoxing.com`，不能只写 `path=/`。
         */
        val domainHost = "https://chaoxing.com"
        for ((k, v) in cookieJar) {
            cm.setCookie(domainHost, "$k=$v; path=/; Domain=.chaoxing.com")
        }
        /**
         * 逐域兜底：保留原有 5 个域，**并补上课程域**（`mooc2-ans` / `mooc2`）。
         *
         * 为什么要两份：实测 `mooc1-api` 上同时存在 host-only 与 domain 两套同名 cookie，
         * 服务端在不同接口读的可能是不同的那份。多写一份没有副作用。
         */
        val hosts = listOf(
            "https://chaoxing.com",
            "https://i.chaoxing.com",
            "https://mooc1.chaoxing.com",
            "https://mooc1-api.chaoxing.com",
            "https://passport2.chaoxing.com",
            // ⚠️ 课程域（刷课用）—— 原来漏了这两个，是刷课拉不到课程的根因
            "https://mooc2-ans.chaoxing.com",
            "https://mooc2.chaoxing.com",
        )
        for (host in hosts) {
            for ((k, v) in cookieJar) {
                cm.setCookie(host, "$k=$v; path=/")
            }
        }
        cm.flush()
        return cookieJar.size
    }

    /**
     * **只补课程域 cookie**（2026-11-07 新增）。
     *
     * 用于"已经登录着、但课程域还是没会话"的场景（存量用户升级后不用重新登录）：
     * 把 cookieJar 里的身份 cookie 再往 `mooc2-ans` 写一遍。
     *
     * ⚠️ 局限：`cookieJar` 只在**本进程登录过**时才有内容。
     * 冷启动（进程被杀后重开）它是空的 —— 那种情况只能重新登录。
     * 所以这个方法是"锦上添花"，不是"替代登录"。
     *
     * @return 写入的条数（0 表示 cookieJar 为空，需要重新登录）
     */
    fun reseedCourseDomain(): Int {
        if (cookieJar.isEmpty()) return 0
        val cm = CookieManager.getInstance()
        val hosts = listOf(
            "https://chaoxing.com",
            "https://mooc2-ans.chaoxing.com",
            "https://mooc2.chaoxing.com",
        )
        for (host in hosts) {
            for ((k, v) in cookieJar) {
                cm.setCookie(host, "$k=$v; path=/")
            }
        }
        cm.flush()
        return cookieJar.size
    }

    /**
     * **从 WebView 现有 cookie 里"就地迁移"到课程域**（2026-11-07 新增，存量用户救急）。
     *
     * ## 为什么需要它
     *
     * `reseedCourseDomain()` 依赖 `cookieJar`，但那是**本进程登录过**才有内容的。
     * 冷启动（进程被杀 / 升级后重开）它是空的 —— 而 WebView 的 cookie 是持久化的，
     * 身份还在，只是**写成了 host-only**，所以 `mooc2-ans` 用不到。
     *
     * 真机取证（3.0.0 装机后读 `app_webview/Default/Cookies`）：
     * `chaoxing.com` 上有完整的 `UID` / `_uid` / `p_auth_token` / `cx_p_token` /
     * `xxtenc` / `uf` / `vc3` / `JSESSIONID` / `fid`，**但都只写在裸域上**，
     * `mooc2-ans.chaoxing.com` 拿到的是 0 个身份 cookie。
     *
     * ## 做法
     *
     * 读 `https://chaoxing.com` 的 cookie 串，逐条重新以 domain cookie 形式
     * 写进 `mooc2-ans`；再写一份 `Domain=.chaoxing.com` 的到顶级域。
     *
     * 这样**升级用户不必重新登录**就能修好课程域（前提是 cookie 本身没过期）。
     *
     * ⚠️ `CookieManager.getCookie(url)` 只返回 name=value 串，**不带域名/过期等属性**，
     *    所以这里只能原样搬值、自己补 `path=/` 和 `Domain=`。够用：这批复制的都是
     *    会话 cookie（`expires=0`，即 session），本来就不需要过期时间。
     *
     * @return 迁移的 cookie 条数（0 = WebView 里也没有可用 cookie，只能重新登录）
     */
    fun migrateWebViewCookiesToCourseDomain(): Int {
        val cm = CookieManager.getInstance()
        val source = try {
            cm.getCookie("https://chaoxing.com")
        } catch (t: Throwable) {
            null
        }
        if (source.isNullOrBlank()) return 0

        /**
         * ⚠️ 分号切分要小心：cookie 值里理论上可能有 `;`（带引号的情况），
         * 但学习通这批都是纯 token/数字，直接用 `;` 切是安全的。
         * 每条再按**第一个** `=` 切，避免值里含 `=`（base64 常见）。
         */
        val pairs = source.split(";").mapNotNull { seg ->
            val s = seg.trim()
            if (s.isEmpty()) return@mapNotNull null
            val idx = s.indexOf('=')
            if (idx <= 0) null else s.substring(0, idx) to s.substring(idx + 1)
        }
        if (pairs.isEmpty()) return 0

        var count = 0
        for ((k, v) in pairs) {
            // ① 顶级域 domain cookie（覆盖所有子域，最稳）
            cm.setCookie("https://chaoxing.com", "$k=$v; path=/; Domain=.chaoxing.com")
            // ② 课程域 host-only 兜底
            cm.setCookie("https://mooc2-ans.chaoxing.com", "$k=$v; path=/")
            cm.setCookie("https://mooc2.chaoxing.com", "$k=$v; path=/")
            count++
        }
        cm.flush()
        return count
    }

    // ── 内部实现 ────────────────────────────────────────────────

    private fun doLogin(username: String, password: String, captcha: String?): LoginResult {
        // 1) 先取登录页，拿一次性 uuid/enc 与会话 cookie
        val pageHtml = httpGet(LOGIN_PAGE)
        /**
         * ⚠️ **2026-11-04 修：不能假设 `id` 在 `value` 前面**。
         *
         * 学习通的 hidden input 是：
         * ```html
         * <input type="hidden" value="08cc82ea..." id="uuid"/>
         * <input type="hidden" value="effd7eb0..." id="enc"/>
         * ```
         * **value 在前、id 在后**。旧正则 `id="uuid"[^>]*value="..."` 要求 id 先出现，
         * 结果一直匹配不到 → uuid/enc 为空 → **自绘登录必然失败**（静默失败，因为
         * 下面 `if (!uuid.isNullOrEmpty())` 只是不加这两个字段，不报错）。
         *
         * 修法：先锁定 `id="uuid"` 所在的**整个 input 标签**，再从标签里取 `value=`，
         * 与属性顺序无关。
         */
        val uuid = hiddenValue(pageHtml, "uuid")
        val enc = hiddenValue(pageHtml, "enc")

        // 2) 组表单（字段名与取值对齐 2026-09 的第三方实现 + 2026-11-07 按 027-AES学习通 校准）
        val form = linkedMapOf(
            "fid" to "-1",
            "uname" to encrypt(username),
            "password" to encrypt(password),
            "refer" to URLEncoder.encode("https://i.chaoxing.com", "UTF-8"),
            "t" to "true",
            "forbidotherlogin" to "0",
            "validate" to (captcha ?: ""),
            "doubleFactorLogin" to "0",
            "independentId" to "0",
            // ⚠️ 2026-11-07 补：原来缺这两个，服务端对字段完整性敏感
            "independentNameId" to "0",
        )
        if (!uuid.isNullOrEmpty()) form["uuid"] = uuid
        if (!enc.isNullOrEmpty()) form["enc"] = enc

        // 3) 提交。注意：请求体永远不进日志
        val body = httpPostForm(LOGIN_POST, form)

        val json = try {
            JSONObject(body)
        } catch (e: Exception) {
            // 不是 JSON：多半被风控页拦了
            return LoginResult.NeedWebFallback("登录接口返回了非预期内容（可能被风控拦截）")
        }

        val status = json.optBoolean("status", false)
        val msg = Redact.of(json.optString("msg2").ifBlank { json.optString("msg") })

        if (status) {
            return LoginResult.Success(msg.ifBlank { "登录成功" })
        }

        // 4) 失败归因：区分"要验证码""要二次验证""就是密码错"
        val lower = (json.optString("msg2") + json.optString("msg")).lowercase()
        return when {
            lower.contains("验证码") || lower.contains("validate") || lower.contains("verify") ->
                LoginResult.NeedCaptcha(msg.ifBlank { "请输入验证码" }, null)

            lower.contains("二次") || lower.contains("设备") || lower.contains("手机号") ||
                lower.contains("安全") || lower.contains("doublefactor") ->
                LoginResult.NeedWebFallback("账号需要二次验证/设备验证，这一步交给网页登录自己过")

            lower.contains("频繁") || lower.contains("限制") || lower.contains("forbidden") ->
                LoginResult.NeedWebFallback("触发了频率/风控限制，建议稍后再试或先用网页登录")

            else -> LoginResult.Failed(msg.ifBlank { "登录失败（服务端未给出原因）" })
        }
    }

    private fun encrypt(plain: String): String {
        val keyBytes = AES_KEY.toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(keyBytes, "AES"),
            IvParameterSpec(keyBytes),
        )
        return Base64.encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun regexValue(html: String, pattern: String): String? =
        Regex(pattern).find(html)?.groupValues?.getOrNull(1)

    /**
     * 从 HTML 里取某个 `id` 对应的 `<input>` 的 `value`，**不依赖属性顺序**。
     *
     * 先匹配整个 input 标签（含 id="xxx"），再从标签里取 value="..."。
     * 之所以这么绕：学习通的 hidden input 把 `value` 放在 `id` 前面，
     * 直接写 `id="uuid"[^>]*value="..."` 会漏掉（见 doLogin 里的说明）。
     */
    internal fun hiddenValue(html: String, id: String): String? {
        val tagRe = Regex("""<input\b[^>]*\bid="$id"[^>]*>""")
        val tag = tagRe.find(html)?.value ?: return null
        return Regex("""\bvalue="([^"]*)"""").find(tag)?.groupValues?.getOrNull(1)
    }

    private fun cookieHeader(): String =
        cookieJar.entries.joinToString("; ") { "${it.key}=${it.value}" }

    private fun captureCookies(conn: HttpURLConnection) {
        val fields = try {
            conn.headerFields
        } catch (t: Throwable) {
            return
        }
        for ((name, values) in fields) {
            if (name == null || !name.equals("Set-Cookie", ignoreCase = true)) continue
            for (raw in values ?: emptyList()) {
                val pair = raw.substringBefore(';')
                val key = pair.substringBefore('=').trim()
                val value = pair.substringAfter('=', "").trim()
                if (key.isNotEmpty()) cookieJar[key] = value
            }
        }
    }

    /**
     * 打开连接并设置请求头。
     *
     * ⚠️ **2026-11-07 按 027-AES学习通 校准请求头**（用户提供的现成逆向代码）。
     *
     * ## 为什么必须补这几个头
     *
     * `fanyalogin` 在学习通前端是 **AJAX 调用**（jQuery `$.post`），浏览器发出去时自带：
     *
     *   X-Requested-With: XMLHttpRequest      ← 服务端据此区分 AJAX / 表单提交
     *   Accept: application/json, text/javascript, 通配符 ; q=0.01
     *
     * 原来 App 只设了 `UA` + `Accept-Language`，缺 `X-Requested-With` ——
     * 服务端可能把请求当成普通表单提交，返回**非 JSON**（HTML 风控页 / 302），
     * 于是 `JSONObject(body)` 抛异常 → 走到 `NeedWebFallback`
     * → 用户看到"自绘登录不可用，自动改用网页登录"（就是那次跳学习通页面的来源）。
     *
     * ## 不伪造的部分
     *
     * 刻意**不加** `sec-ch-ua` / `sec-ch-ua-platform` 这类浏览器指纹头：
     * HttpURLConnection 不是浏览器，伪造这些反而和其他头自相矛盾（更容易被风控打分）。
     * 只补语义上真正影响服务端分支的头。
     */
    private fun open(method: String, url: String, body: ByteArray? = null): HttpURLConnection {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20000
            readTimeout = 20000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            /**
             * ⚠️ **按请求类型分开设 Accept**（2026-11-07）。
             *
             * - POST（`fanyalogin`）是 AJAX → 必须 `application/json...`，否则服务端
             *   可能走表单分支返回 HTML/302（那就永远拿不到 JSON）。
             * - GET（拉登录页取 uuid/enc）是**取 HTML 页面**，用 AJAX 的 Accept 反而
             *   让服务端返回 JSON 或不完整片段 → `hiddenValue()` 取不到 uuid/enc。
             *
             * 所以：有 body（POST）用 AJAX 头；无 body（GET）用浏览器取页面的头。
             */
            if (body != null) {
                setRequestProperty(
                    "Accept",
                    "application/json, text/javascript, */*; q=0.01",
                )
                setRequestProperty("X-Requested-With", "XMLHttpRequest")
                // jQuery 风格的缓存控制（和 Accept 一起构成 AJAX 特征）
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("Pragma", "no-cache")
            } else {
                setRequestProperty(
                    "Accept",
                    "text/html,application/xhtml+xml,application/xml;q=0.9," +
                        "image/avif,image/webp,*/*;q=0.8",
                )
                setRequestProperty("Upgrade-Insecure-Requests", "1")
            }
        }
        val cookie = cookieHeader()
        if (cookie.isNotEmpty()) conn.setRequestProperty("Cookie", cookie)
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            conn.setRequestProperty("Origin", "https://passport2.chaoxing.com")
            conn.setRequestProperty("Referer", LOGIN_PAGE)
        }
        return conn
    }

    private fun httpGet(url: String): String {
        val conn = open("GET", url)
        return conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            .also { captureCookies(conn); conn.disconnect() }
    }

    private fun httpPostForm(url: String, form: Map<String, String>): String {
        val encoded = form.entries.joinToString("&") { (k, v) ->
            URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
        }.toByteArray(Charsets.UTF_8)

        val conn = open("POST", url, encoded)
        conn.setFixedLengthStreamingMode(encoded.size)
        conn.outputStream.use { it.write(encoded) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.use { BufferedReader(it.reader(Charsets.UTF_8)).readText() } ?: ""
        captureCookies(conn)
        conn.disconnect()
        return text
    }
}
