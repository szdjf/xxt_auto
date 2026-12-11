package top.xxtauto.app.app

import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * **API Key 跨卸载备份**（2026-11-05 新增，2026-12-11 改为 Keystore 加密）。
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
 * ## 解法：双写 + Keystore 加密
 *
 * 除了 SharedPreferences，再往**公共目录**写一份（默认 `Download/xxt_auto/keys.json`）。
 * 公共目录在 `/storage/emulated/0/Download/`，属于用户可见的外部存储：
 *  - **卸载 App 不会删**（它不是 App 私有目录）
 *  - **重装后读回来**，Key 自动恢复
 *
 * ## ⚠️ 加密（2026-12-11 改，修「明文落公共存储」）
 *
 * 之前是**明文 JSON**。问题（实测报告 §七）：
 * 它在 `/storage/emulated/0/Download/`，**任何有存储权限的 App 都能读**
 * —— 等于把密钥交给所有声明了 `READ_EXTERNAL_STORAGE` 的 App。
 *
 * 现在用 **Android Keystore 里的 AES-256/GCM 密钥**加密后再落盘：
 *  - 加密密钥存在系统 Keystore（硬件-backed，**导不出来**）
 *  - `keys.json` 里只有 IV + 密文，**没密钥解不开**
 *  - 密钥**绑设备**：文件被拷到别的手机也没用；但**本机卸载重装仍能解**
 *    （Keystore 不随 App 卸载而删，所以「卸载不丢」功能照旧）
 *
 * ## 兼容：明文旧文件自动迁移
 *
 * 老版本写的是明文 `version:1`。新版 `load` 读到明文旧文件**照样能读**
 * （兼容），下次 `save` 会自动升级成加密 `version:2`。用户无感。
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
 * ## 兜底：Keystore 不可用时
 *
 * 极少数设备 Keystore 初始化失败（系统损坏等）。此时**回落到明文**
 * （老行为），保证「卸载不丢」这个核心功能不失效 —— 丢功能比降级安全更糟。
 * 正常设备都会走加密路径。
 *
 * ## 安全说明
 *
 * **绝不打包进 APK**（那是分发风险，完全是另一回事）。
 * 密钥也**绝不写进任何版本化文件**。
 */
object KeyBackup {

    /** 备份目录（公共 Download 下）。 */
    private const val DIR_NAME = "xxt_auto"

    /** 备份文件名。 */
    private const val FILE_NAME = "keys.json"

    /**
     * 备份文件版本号。
     *  - `1` = 明文 JSON（老版本）
     *  - `2` = Android Keystore AES/GCM（上一版；卸载后密钥丢失不可恢复，仅兼容同安装读取）
     *  - `3` = PBKDF2 派生 AES/GCM（当前；口令模式可跨设备恢复，无口令模式同机自动恢复）
     */
    private const val FORMAT_VERSION = 3

    private const val VERSION_PLAINTEXT = 1
    private const val VERSION_KEYSTORE = 2

    /** Android Keystore 里旧 v2 备份密钥的别名（仅迁移读取用）。 */
    private const val KEYSTORE_ALIAS = "xxt_keybackup"

    /** GCM IV 长度（字节）。12 是 NIST 推荐。 */
    private const val GCM_IV_BYTES = 12

    /** PBKDF2 盐长度（字节），每次保存随机生成并写入文件。 */
    private const val SALT_BYTES = 16

    /** PBKDF2 迭代次数：兼顾安全与低端机耗时。 */
    private const val PBKDF2_ITERATIONS = 100_000

    /** GCM auth tag 长度（字节）。 */
    private const val GCM_TAG_BYTES = 128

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

    // ── PBKDF2 密钥派生（v3；不再依赖 Keystore 存活）────────────────

    /**
     * 从口令 + 盐派生 AES-256 密钥。
     *
     * 用户选了 B 方案：「用户可能会换手机」——因此恢复能力不能只绑当前设备。
     * 这里分两种模式：
     *  - **口令模式**（用户在设置里填了备份口令）：`password = 口令`，可跨设备恢复；
     *  - **无口令模式**（默认）：`password = ANDROID_ID`，同机卸载重装可自动恢复，
     *    不增加用户记忆负担；换机文件无法在本机口令模式下打开，需在原机设口令备份。
     *
     * 盐每次保存随机生成并写入 `keys.json` 的 `salt` 字段；派生本身不落盘明文密钥。
     */
    private fun deriveKey(password: String, salt: ByteArray): SecretKey {
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return SecretKeySpec(raw, "AES")
    }

    /** 无口令模式的「口令」：本机 ANDROID_ID（同机稳定，卸载不丢；新装 App 也能读到）。 */
    private fun devicePassword(context: Context): String {
        val id = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            ?: "xxt-no-device-id"
        return "xxt-device:$id"
    }

    /** 尝试用身份（口令或设备）派生密钥；任一失败都吞掉返回 null。 */
    private fun tryDerive(password: String, salt: ByteArray): SecretKey? = try {
        deriveKey(password, salt)
    } catch (e: Exception) {
        android.util.Log.w("XXT", "[keybackup] PBKDF2 派生失败：${e.message}")
        null
    }

    /** 依次尝试：显式口令 → 设备口令（使无口令备份在同机自动打开）。 */
    private fun candidateKeys(context: Context, salt: ByteArray, passphrase: String?): List<SecretKey> {
        val out = mutableListOf<SecretKey>()
        passphrase?.takeIf { it.isNotBlank() }?.let { p ->
            tryDerive(p, salt)?.let { out.add(it) }
        }
        tryDerive(devicePassword(context), salt)?.let { out.add(it) }
        return out
    }

    /**
     * 加密一段明文字节 → base64(IV) + base64(密文)。
     *
     * @return `Pair(ivB64, ctB64)`；加密失败返回 null
     */
    private fun encrypt(key: SecretKey, plain: ByteArray): Pair<String, String>? {
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv ?: ByteArray(GCM_IV_BYTES)
            val ct = cipher.doFinal(plain)
            Pair(
                android.util.Base64.encodeToString(iv, android.util.Base64.NO_WRAP),
                android.util.Base64.encodeToString(ct, android.util.Base64.NO_WRAP),
            )
        } catch (e: Exception) {
            android.util.Log.w("XXT", "[keybackup] 加密失败：${e.message}")
            null
        }
    }

    /**
     * 解密 base64(IV) + base64(密文) → 明文字节。
     *
     * @return 明文；解密失败（口令错/换设备无口令/文件被改）返回 null
     */
    private fun decrypt(key: SecretKey, ivB64: String, ctB64: String): ByteArray? {
        return try {
            val iv = android.util.Base64.decode(ivB64, android.util.Base64.NO_WRAP)
            val ct = android.util.Base64.decode(ctB64, android.util.Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BYTES, iv))
            cipher.doFinal(ct)
        } catch (e: Exception) {
            android.util.Log.w("XXT", "[keybackup] 解密失败：${e.message}")
            null
        }
    }

    /**
     * 把一份 key 备份到公共目录（加密）。
     *
     * 采用「读旧 → 改这一项 → 写回」的方式，**不覆盖别的厂商的 key**。
     * 任何异常都吞掉：备份失败不该影响主流程（用户在设置页填 key 时不能因此报错）。
     *
     * @param providerId 厂商 id（如 sensenova / dashscope）
     * @param apiKey key 值；传空字符串表示**删除这一项**
     * @param passphrase 用户备份口令；为空走设备模式（仅同机自动恢复）
     */
    fun save(context: Context, providerId: String, apiKey: String, passphrase: String? = null) {
        if (!hasPermission(context)) {
            android.util.Log.w("XXT", "[keybackup] 没有存储权限，跳过备份")
            return
        }
        try {
            val file = backupFile()
            val keys = readKeysAnyVersion(context, file, passphrase)
            if (apiKey.isBlank()) {
                keys.remove(providerId)
            } else {
                keys.put(providerId, apiKey)
            }

            file.parentFile?.mkdirs()

            val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
            val password = passphrase?.takeIf { it.isNotBlank() } ?: devicePassword(context)
            val secret = tryDerive(password, salt)
            if (secret == null) {
                writePlaintext(file, keys)
                return
            }

            val plain = keys.toString().toByteArray(Charsets.UTF_8)
            val enc = encrypt(secret, plain)
            if (enc == null) {
                writePlaintext(file, keys)
                return
            }

            val root = JSONObject()
                .put("version", FORMAT_VERSION)
                .put("mode", if (passphrase.isNullOrBlank()) "device" else "passphrase")
                .put("salt", android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP))
                .put("iv", enc.first)
                .put("ct", enc.second)
                .put("updatedAt", System.currentTimeMillis())
            file.writeText(root.toString(2))
            android.util.Log.i("XXT", "[keybackup] 已加密备份 $providerId → ${file.absolutePath}")
        } catch (e: Exception) {
            android.util.Log.w("XXT", "[keybackup] 备份失败：${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /**
     * 从公共目录读出全部备份的 key（兼容明文 v1 / Keystore v2 / PBKDF2 v3）。
     *
     * @param passphrase 用户备份口令；为空时先试口令无、再试设备模式
     * @return providerId → apiKey；没有备份文件 / 没权限 / 口令错误都返回空 map
     */
    fun load(context: Context, passphrase: String? = null): Map<String, String> {
        if (!hasPermission(context)) return emptyMap()
        return try {
            val file = backupFile()
            if (!file.exists()) return emptyMap()
            val keys = readKeysAnyVersion(context, file, passphrase)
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

    /**
     * 读文件里的 keys，**明文 v1 和加密 v2 都认**。
     *
     * 这样做是为了兼容：老用户升级后第一次 `load`（比如重装恢复）时，
     * 文件还是老明文格式，得能读；下次 `save` 就会自动升级成加密格式。
     *
     * @return keys JSONObject（可能是空表，绝不会抛）
     */
    private fun readKeysAnyVersion(context: Context, file: File, passphrase: String?): JSONObject {
        if (!file.exists()) return JSONObject()
        val text = file.readText()
        val root = JSONObject(text)
        val version = root.optInt("version", VERSION_PLAINTEXT)
        return when (version) {
            FORMAT_VERSION -> {
                val iv = root.optString("iv")
                val ct = root.optString("ct")
                val saltB64 = root.optString("salt")
                if (iv.isBlank() || ct.isBlank() || saltB64.isBlank()) return JSONObject()
                val salt = try {
                    android.util.Base64.decode(saltB64, android.util.Base64.NO_WRAP)
                } catch (_: Exception) { return JSONObject() }
                for (key in candidateKeys(context, salt, passphrase)) {
                    val plain = decrypt(key, iv, ct)
                    if (plain != null) {
                        return try { JSONObject(String(plain, Charsets.UTF_8)) } catch (_: Exception) { JSONObject() }
                    }
                }
                JSONObject()
            }
            VERSION_KEYSTORE -> {
                val iv = root.optString("iv")
                val ct = root.optString("ct")
                if (iv.isBlank() || ct.isBlank()) return JSONObject()
                val key = legacyKeystoreKey() ?: return JSONObject()
                val plain = decrypt(key, iv, ct) ?: return JSONObject()
                try { JSONObject(String(plain, Charsets.UTF_8)) } catch (_: Exception) { JSONObject() }
            }
            else -> {
                // 明文 v1（老版本）：直接读 keys 字段
                root.optJSONObject("keys") ?: JSONObject()
            }
        }
    }

    /** 旧 v2 Keystore 密钥读取（只读迁移用；不存在/不可用返回 null）。 */
    private fun legacyKeystoreKey(): SecretKey? = try {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
    } catch (_: Exception) { null }

    /** 写一份明文 v1（Keystore 不可用 / 加密失败时的兜底）。 */
    private fun writePlaintext(file: File, keys: JSONObject) {
        val root = JSONObject()
            .put("version", VERSION_PLAINTEXT)
            .put("keys", keys)
            .put("updatedAt", System.currentTimeMillis())
        file.writeText(root.toString(2))
        android.util.Log.w("XXT", "[keybackup] ⚠️ 回落明文写入（Keystore 不可用）→ ${file.absolutePath}")
    }

    /** 备份文件的路径（给设置页显示"备份到哪了"）。 */
    fun describePath(): String = backupFile().absolutePath
}
