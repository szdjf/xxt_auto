package top.xxtauto.app.app

import android.content.Context
import android.os.Build
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * **API Key 跨卸载备份**（2026-11-05 新增）。
 *
 * ## 用户需求
 *
 * 用户原话：「这个 key 每次都要重新输入吗？能想办法保存到本地，
 * 就算删掉下载新版本也能读取到可以吗？」
 *
 * ## 为什么 SharedPreferences 不够
 *
 * Key 现在存在 `SharedPreferences`（`/data/data/<包名>/shared_prefs/`）。
 * 这是 **App 私有目录** —— 卸载时系统会**连同整个目录一起删除**。
 * 所以覆盖安装（升级）能保留，但**卸载再装就丢了**，用户要重新手打一遍。
 *
 * ## 解法：双写
 *
 * 除了 SharedPreferences，再往**公共目录**写一份（默认 `Download/xxt_auto/keys.json`）。
 * 公共目录在 `/storage/emulated/0/Download/`，属于用户可见的外部存储：
 *  - **卸载 App 不会删**（它不是 App 私有目录）
 *  - **重装后读回来**，Key 自动恢复
 *
 * ## 权限说明（重要）
 *
 * Android 11（API 30）起，直接读写公共目录要 `MANAGE_EXTERNAL_STORAGE`
 * （即"所有文件访问权限"，要在系统设置里手动开）。
 * 本 App targetSdk=36，所以走这条路径。
 *
 * 用户没授权时：**静默降级** —— 只用 SharedPreferences，
 * 功能完全正常，只是卸载后会丢。不会因为没权限而报错或卡住。
 *
 * ## 安全说明
 *
 * 这是**明文 JSON**。为什么要说清楚：
 *  - 它在 `/storage/emulated/0/Download/`，任何有存储权限的 App 都能读
 *  - 但用户自己的手机、自己的免费 Key，这个风险用户已接受（他要的就是"卸载不丢"）
 *  - **绝不打包进 APK**（那是分发风险，完全是另一回事）
 */
object KeyBackup {

    /** 备份目录（公共 Download 下）。 */
    private const val DIR_NAME = "xxt_auto"

    /** 备份文件名。 */
    private const val FILE_NAME = "keys.json"

    /** 备份文件的版本号（将来格式变了能识别）。 */
    private const val FORMAT_VERSION = 1

    /**
     * 备份文件的完整路径。
     *
     * 注意用 `Environment.getExternalStoragePublicDirectory`：
     * 在 API 29+ 已被标记 deprecated，但它仍然是访问公共 Download 的标准方式，
     * 且配合 `MANAGE_EXTERNAL_STORAGE` 能正常工作。
     */
    private fun backupFile(): File {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        return File(File(dir, DIR_NAME), FILE_NAME)
    }

    /**
     * 当前是否具备写公共目录的权限。
     *
     * ⚠️ **Android 10 (API 29) 也要检查运行时权限**（2026-11-06 修 MI 8 兼容）。
     *
     * 之前的判断是：
     * ```kotlin
     * if (SDK_INT >= R) isExternalStorageManager() else true   // ← API 29 直接当有权限
     * ```
     *
     * 结果在 **MI 8（Android 10）上读备份直接报**：
     * ```
     * [keybackup] 读取失败：FileNotFoundException:
     *   /storage/emulated/0/Download/xxt_auto/keys.json: open failed: EACCES
     * ```
     *
     * 原因：Android 10 虽然有 `requestLegacyExternalStorage`，
     * 但 **WRITE_EXTERNAL_STORAGE 已经是运行时权限**，必须在系统里真实授予
     * （MIUI 还要在「权限管理」里单独开）。
     * 装完不给 = 没权限，代码却以为有 → 一读就崩。
     *
     * 现在分三段判断：
     *  - API 30+：`isExternalStorageManager()`（所有文件访问）
     *  - API 29：真实的运行时存储权限
     *  - API < 29：安装即授予
     */
    fun hasPermission(context: Context): Boolean {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                Environment.isExternalStorageManager()
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                // Android 10：检查真实的运行时权限
                context.checkSelfPermission(
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            }
            else -> true
        }
    }

    /**
     * 把一份 key 备份到公共目录。
     *
     * 采用「读旧 → 改这一项 → 写回」的方式，**不覆盖别的厂商的 key**。
     * 任何异常都吞掉：备份失败不该影响主流程（用户在设置页填 key 时不能因此报错）。
     *
     * @param providerId 厂商 id（如 sensenova / dashscope）
     * @param apiKey key 值；传空字符串表示**删除这一项**
     */
    fun save(context: Context, providerId: String, apiKey: String) {
        if (!hasPermission(context)) {
            android.util.Log.w("XXT", "[keybackup] 没有存储权限，跳过备份")
            return
        }
        try {
            val file = backupFile()
            val root = if (file.exists()) {
                JSONObject(file.readText())
            } else {
                JSONObject().put("version", FORMAT_VERSION)
            }
            val keys = root.optJSONObject("keys") ?: JSONObject()
            if (apiKey.isBlank()) {
                keys.remove(providerId)
            } else {
                keys.put(providerId, apiKey)
            }
            root.put("version", FORMAT_VERSION)
            root.put("keys", keys)
            root.put("updatedAt", System.currentTimeMillis())

            file.parentFile?.mkdirs()
            file.writeText(root.toString(2))
            android.util.Log.i("XXT", "[keybackup] 已备份 $providerId → ${file.absolutePath}")
        } catch (e: Exception) {
            android.util.Log.w("XXT", "[keybackup] 备份失败：${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /**
     * 从公共目录读出全部备份的 key。
     *
     * @return providerId → apiKey；没有备份文件 / 没权限 / 文件坏了都返回空 map
     */
    fun load(context: Context): Map<String, String> {
        if (!hasPermission(context)) return emptyMap()
        return try {
            val file = backupFile()
            if (!file.exists()) return emptyMap()
            val root = JSONObject(file.readText())
            val keys = root.optJSONObject("keys") ?: return emptyMap()
            val out = mutableMapOf<String, String>()
            keys.keys().forEach { pid ->
                val v = keys.optString(pid)
                if (v.isNotBlank()) out[pid] = v
            }
            out
        } catch (e: Exception) {
            android.util.Log.w("XXT", "[keybackup] 读取失败：${e.javaClass.simpleName}: ${e.message}")
            emptyMap()
        }
    }

    /** 备份文件的路径（给设置页显示"备份到哪了"）。 */
    fun describePath(): String = backupFile().absolutePath
}
