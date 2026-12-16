package top.xxtauto.app.app

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * **App 内更新**（2026-12-11 加）。
 *
 * 用户需求：「版本更新之后能不能不卸载直接通过 app 内部进行更新？出来个更新弹窗然后直接点立即更新即可更新呀」
 *
 * 流程：启动后后台查 GitHub 最新 Release → 比对 versionCode → 有新版弹窗 → 点「立即更新」
 * → DownloadManager 下载 APK 到公共 Download → 完成广播调系统安装器（FileProvider）→ 覆盖安装。
 * 全程不用卸载，数据（登录态、Key、设置）天然保留（同包名同签名覆盖安装）。
 *
 * ⚠️ 首次点更新会跳系统设置要求「允许安装未知来源应用」——Android 安全要求，无法绕过，
 *    设置好之后后续更新一键完成。
 */
object AppUpdater {

    private const val TAG = "XXT"
    private const val REPO = "szdjf/xxt_auto"
    private const val LATEST_API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val PREF_SKIPPED = "updateSkippedVersion"
    /** 进行中/已完成的更新下载（DownloadManager id + 目标 versionCode），进程被杀后据此续传。 */
    private const val PREF_DL_ID = "updateDownloadId"
    private const val PREF_DL_VER = "updateDownloadVersion"
    private const val FILE_DIR = "update"

    /** 当前应用的 versionCode。 */
    fun currentVersionCode(context: Context): Int = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode.toInt() else info.versionCode
    } catch (_: Exception) {
        0
    }

    /** 当前应用的 versionName。 */
    fun currentVersionName(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }

    /**
     * 后台查最新 Release；有新版（versionCode 更大且未被用户跳过）返回 [UpdateInfo]，否则 null。
     * 在 IO 线程调用，任何失败都吞掉返回 null（检查失败绝不打扰用户）。
     */
    fun checkLatest(context: Context): UpdateInfo? {
        return try {
            val conn = (URL(LATEST_API).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "xxt-auto-updater")
                setRequestProperty("Accept", "application/vnd.github+json")
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            parseLatest(body, context)
        } catch (e: Exception) {
            android.util.Log.w(TAG, "[update] 检查新版失败：${e.message}")
            null
        }
    }

    /** 解析 GitHub Release JSON；versionCode 从 tag（vX.Y.Z / 纯数字）或 release 名提取。 */
    fun parseLatest(body: String, context: Context): UpdateInfo? {
        val root = JSONObject(body)
        val tag = root.optString("tag_name").trim().removePrefix("v").removePrefix("V")
        val assets = root.optJSONArray("assets") ?: return null
        var apkUrl = ""
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val name = a.optString("name")
            if (name.endsWith(".apk", ignoreCase = true)) {
                apkUrl = a.optString("browser_download_url")
                break
            }
        }
        if (apkUrl.isBlank()) return null
        // 版本号：优先用 Release 正文里约定的 `versionCode: N`，否则从 tag/name 粗提取
        val bodyText = root.optString("body")
        val remoteCode = Regex("""versionCode\D*(\d+)""").find(bodyText)
            ?.groupValues?.get(1)?.toIntOrNull()
            ?: extractVersionCode(tag, root.optString("name"))
        val localCode = currentVersionCode(context)
        if (remoteCode <= localCode) return null
        val skipped = context.getSharedPreferences("xxt_auto", Context.MODE_PRIVATE)
            .getInt(PREF_SKIPPED, 0)
        if (remoteCode == skipped) return null
        return UpdateInfo(
            versionName = tag.ifBlank { remoteCode.toString() },
            versionCode = remoteCode,
            apkUrl = apkUrl,
            releaseNotes = root.optString("body").take(800),
            htmlUrl = root.optString("html_url"),
        )
    }

    /**
     * 从 tag / release 名里提取 versionCode。
     * 约定：Release tag 用纯数字（如 `51`）或带 v 的版本号；无数字时用 tag 字符和兜底（保证不误报）。
     */
    fun extractVersionCode(tag: String, name: String): Int {
        val t = tag.trim().removePrefix("v").removePrefix("V")
        t.toIntOrNull()?.let { return it }
        // tag 形如 4.1.12 → 不直接当 code（code 是递增整数，与 semver 无关）；尝试从 name 找纯数字
        val m = Regex("""v?(\d{2,6})""").find(name)
        m?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        // 最后一个兜底：tag 所有数字拼接（4.1.12 → 412）——仅用于「比本地大」的粗判断
        val digits = t.filter { it.isDigit() }
        return digits.toIntOrNull() ?: 0
    }

    /** 用户点「稍后」：下次启动不再弹这个版本。 */
    fun markSkipped(context: Context, versionCode: Int) {
        context.getSharedPreferences("xxt_auto", Context.MODE_PRIVATE)
            .edit().putInt(PREF_SKIPPED, versionCode).apply()
    }

    /**
     * **正在进行的下载**（2026-12-16 改：下载不再跟 Activity 绑定）。
     *
     * 用户反馈：「只要 APP 在更新时不在前台，他就断了重新更新」。
     * 原因：完成广播用 Activity 的 context 注册、进度轮询线程的回调也指向当时的界面状态，
     * App 切后台一旦 Activity 被重建，回调就全丢了 —— 回来看到又是「立即更新」，
     * 再点一次就把已下好的文件删掉重下。
     *
     * 现在：下载 id / 进度 / 结果都放在这个单例里（广播用 application context 注册），
     * 界面重建后调 [reattach] 重新接上；进程被杀也能凭 SharedPreferences 里的 id 续传。
     */
    @Volatile private var activeId: Long = -1L
    @Volatile private var activeVersion: Int = -1
    @Volatile private var activeOut: File? = null
    /** 下载结束后的结果（null = 还没结束）。 */
    @Volatile private var activeResult: File? = null
    @Volatile private var activeFinished: Boolean = false
    @Volatile private var lastProgress: Float = -1f
    private var progressCb: ((Float) -> Unit)? = null
    private var doneCb: ((File?) -> Unit)? = null
    private var receiver: BroadcastReceiver? = null
    private var pollThread: Thread? = null

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("xxt_auto", Context.MODE_PRIVATE)

    /** 查某个下载的状态：null = 查不到（已被系统清掉）。 */
    private fun statusOf(dm: DownloadManager, id: Long): Triple<Int, Long, Long>? {
        val cursor = dm.query(DownloadManager.Query().setFilterById(id))
        return try {
            if (!cursor.moveToFirst()) return null
            Triple(
                cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)),
            )
        } finally {
            cursor.close()
        }
    }

    private fun deliverDone(file: File?) {
        activeFinished = true
        activeResult = file
        resultDelivered = false
        maybeDeliver()
    }

    /** App 是否在前台（MainActivity onPause/onResume 上报）。后台完成时不弹安装器，回前台再弹。 */
    @Volatile private var foreground = true
    @Volatile private var resultDelivered = false

    fun setForeground(f: Boolean) {
        foreground = f
        if (f) maybeDeliver()
    }

    private fun maybeDeliver() {
        if (!activeFinished || resultDelivered) return
        // Android 10+ 后台启动 Activity 会被系统拦下：留到回前台 / 界面重新接上时再弹安装器
        if (!foreground) return
        val cb = doneCb ?: return
        resultDelivered = true
        val f = activeResult
        android.os.Handler(android.os.Looper.getMainLooper()).post { cb(f) }
    }

    private fun registerReceiver(app: Context, dm: DownloadManager, id: Long, out: File) {
        if (receiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val doneId = i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
                // 别的 App / 别的下载完成：与我们无关，不能当成失败（老代码会误报）
                if (doneId != id) return
                try { app.unregisterReceiver(this) } catch (_: Exception) {}
                receiver = null
                val st = statusOf(dm, id)
                if (st != null && st.first == DownloadManager.STATUS_SUCCESSFUL && out.exists() && out.length() > 0) {
                    deliverDone(out)
                } else {
                    deliverDone(null)
                }
            }
        }
        receiver = r
        val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.registerReceiver(r, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            app.registerReceiver(r, filter)
        }
    }

    private fun startPolling(app: Context, dm: DownloadManager, id: Long, out: File) {
        if (pollThread?.isAlive == true) return
        val t = Thread {
            while (true) {
                val st = try { statusOf(dm, id) } catch (_: Exception) { null }
                if (st == null) { if (!activeFinished) deliverDone(null); break }
                val (status, done, total) = st
                if (total > 0) {
                    val p = (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                    if (kotlin.math.abs(p - lastProgress) > 0.02f) {
                        lastProgress = p
                        val cb = progressCb
                        android.os.Handler(android.os.Looper.getMainLooper()).post { cb?.invoke(p) }
                    }
                }
                if (status == DownloadManager.STATUS_SUCCESSFUL) {
                    // 广播可能晚到/已丢失：这里直接兜底结算
                    if (out.exists() && out.length() > 0 && !activeFinished) deliverDone(out)
                    break
                }
                if (status == DownloadManager.STATUS_FAILED) {
                    if (!activeFinished) deliverDone(null)
                    break
                }
                try { Thread.sleep(800) } catch (_: Exception) { break }
            }
        }
        t.isDaemon = true
        pollThread = t
        t.start()
    }

    /**
     * 界面（重建后）重新接上进行中的下载：接上回调、回报当前进度或结果。
     * 没有对应版本的下载在跑就什么都不做。
     */
    fun reattach(
        context: Context,
        info: UpdateInfo,
        onProgress: (Float) -> Unit,
        onDone: (File?) -> Unit,
    ) {
        progressCb = onProgress
        doneCb = onDone
        if (activeVersion != info.versionCode) {
            // 进程被杀后单例是空的：从持久化的 id 恢复
            resumeFromPrefs(context, info)
            return
        }
        if (activeFinished) {
            maybeDeliver()
        } else if (activeId > 0 && lastProgress >= 0f) {
            onProgress(lastProgress)
        }
    }

    /** 进程被杀后：按 SharedPreferences 里的下载 id 续传 / 直接安装已下好的文件。 */
    private fun resumeFromPrefs(context: Context, info: UpdateInfo) {
        val app = context.applicationContext
        val p = prefs(app)
        val id = p.getLong(PREF_DL_ID, -1L)
        val ver = p.getInt(PREF_DL_VER, -1)
        if (id <= 0 || ver != info.versionCode) return
        val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val out = File(
            File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "xxt_auto/$FILE_DIR",
            ),
            "xxt_auto_${info.versionCode}.apk",
        )
        val st = statusOf(dm, id) ?: run { p.edit().remove(PREF_DL_ID).remove(PREF_DL_VER).apply(); return }
        when (st.first) {
            DownloadManager.STATUS_SUCCESSFUL ->
                if (out.exists() && out.length() > 0) deliverDone(out)
            DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED -> {
                activeId = id; activeVersion = ver; activeOut = out
                lastProgress = if (st.third > 0) (st.second.toFloat() / st.third).coerceIn(0f, 1f) else 0f
                registerReceiver(app, dm, id, out)
                startPolling(app, dm, id, out)
                progressCb?.invoke(lastProgress)
            }
            else -> p.edit().remove(PREF_DL_ID).remove(PREF_DL_VER).apply()
        }
    }

    /**
     * 用 DownloadManager 下载 APK 到公共 Download/xxt_auto/update/，完成后回调 [onDone]。
     * [onProgress] 回报 0~1。
     *
     * 同一版本已在下载 / 已下好时**不会重下**：进行中就接着报进度，已下好直接回调文件。
     */
    fun downloadApk(
        context: Context,
        info: UpdateInfo,
        onProgress: (Float) -> Unit,
        onDone: (File?) -> Unit,
    ) {
        val app = context.applicationContext
        progressCb = onProgress
        doneCb = onDone

        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "xxt_auto/$FILE_DIR",
        )
        dir.mkdirs()
        val out = File(dir, "xxt_auto_${info.versionCode}.apk")
        val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

        // ① 同版本已有下载（本进程内或进程被杀前）：续传 / 直接用
        if (activeVersion == info.versionCode && activeId > 0) {
            if (activeFinished) { deliverDone(activeResult); return }
            registerReceiver(app, dm, activeId, out)
            startPolling(app, dm, activeId, out)
            onProgress(lastProgress.coerceAtLeast(0f))
            return
        }
        resumeFromPrefs(context, info)
        if (activeVersion == info.versionCode && activeId > 0) {
            if (activeFinished) { deliverDone(activeResult); return }
            registerReceiver(app, dm, activeId, out)
            startPolling(app, dm, activeId, out)
            onProgress(lastProgress.coerceAtLeast(0f))
            return
        }

        // ② 全新下载
        if (out.exists()) out.delete()
        val req = DownloadManager.Request(Uri.parse(info.apkUrl)).apply {
            setTitle("小嫂嫂助手 v${info.versionName}")
            setDescription("正在下载更新…")
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            setDestinationUri(Uri.fromFile(out))
            setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI or DownloadManager.Request.NETWORK_MOBILE)
        }
        val id = dm.enqueue(req)
        activeId = id
        activeVersion = info.versionCode
        activeOut = out
        activeResult = null
        activeFinished = false
        lastProgress = 0f
        prefs(app).edit().putLong(PREF_DL_ID, id).putInt(PREF_DL_VER, info.versionCode).apply()
        registerReceiver(app, dm, id, out)
        startPolling(app, dm, id, out)
        onProgress(0f)
    }

    /** 是否已获得「安装未知来源应用」授权。 */
    fun canInstall(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else true
    }

    /** 跳系统设置请求安装授权。 */
    fun requestInstallPermission(context: Context) {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (_: Exception) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {}
        }
    }

    /** 调系统安装器打开已下载的 APK（FileProvider 绕过 file:// 限制）。 */
    fun installApk(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
