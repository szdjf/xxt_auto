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
     * 用 DownloadManager 下载 APK 到公共 Download/xxt_auto/update/，完成后回调 [onDone]。
     * [onProgress] 回报 0~1。
     */
    fun downloadApk(
        context: Context,
        info: UpdateInfo,
        onProgress: (Float) -> Unit,
        onDone: (File?) -> Unit,
    ) {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "xxt_auto/$FILE_DIR",
        )
        dir.mkdirs()
        val out = File(dir, "xxt_auto_${info.versionCode}.apk")
        if (out.exists()) out.delete()

        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val req = DownloadManager.Request(Uri.parse(info.apkUrl)).apply {
            setTitle("小嫂嫂助手 v${info.versionName}")
            setDescription("正在下载更新…")
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            setDestinationUri(Uri.fromFile(out))
            setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI or DownloadManager.Request.NETWORK_MOBILE)
        }
        val id = dm.enqueue(req)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                try { c.unregisterReceiver(this) } catch (_: Exception) {}
                val doneId = i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
                if (doneId != id) {
                    onDone(null); return
                }
                val cursor = dm.query(DownloadManager.Query().setFilterById(id))
                if (cursor.moveToFirst()) {
                    val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    cursor.close()
                    if (status == DownloadManager.STATUS_SUCCESSFUL && out.exists() && out.length() > 0) {
                        onDone(out); return
                    }
                }
                onDone(null)
            }
        }
        val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }

        // 轮询进度
        Thread {
            var last = -1f
            while (true) {
                try {
                    val cursor = dm.query(DownloadManager.Query().setFilterById(id))
                    if (!cursor.moveToFirst()) { cursor.close(); break }
                    val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    val done = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    cursor.close()
                    if (total > 0) {
                        val p = (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        if (kotlin.math.abs(p - last) > 0.02f) {
                            last = p
                            android.os.Handler(android.os.Looper.getMainLooper()).post { onProgress(p) }
                        }
                    }
                    if (status == DownloadManager.STATUS_SUCCESSFUL ||
                        status == DownloadManager.STATUS_FAILED
                    ) break
                } catch (_: Exception) {
                    break
                }
                try { Thread.sleep(800) } catch (_: Exception) { break }
            }
        }.start()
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
