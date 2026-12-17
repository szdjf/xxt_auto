package top.xxtauto.app.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import top.xxtauto.app.shuake.ShuakeCourse

/**
 * **列表冷启动缓存**（2026-11-27 加，修「进入软件加载太慢」）。
 *
 * ## 解决什么问题
 *
 * 启动链是串行的：WebView 加载 home → 探针判登录 → 导航作业列表页 →
 * 解析上报 → 界面才有数据；课程列表还要用户进刷课页再拉一次。
 * 网络慢时用户盯着空界面等十几秒（「总是拉取这拉取那个」）。
 *
 * ## 现在的做法：缓存优先
 *
 * 每次成功解析作业列表 / 课程列表，顺手写一份到 SharedPreferences；
 * 下次冷启动**立刻**把上次的数据恢复到界面（标注「缓存，后台刷新中」），
 * 网络拉取在后台照常进行，拿到新数据就覆盖。
 *
 * 只缓存「列表元数据」（标题/状态/参数），不缓存题目内容（那是 PaperCache 的事）。
 * enc_task 等一次性令牌可能过期 —— 缓存只是让用户先看到东西，
 * 真正打开作业时用的仍是刷新后的新列表。
 */
class ListCache(context: Context) {

    private val sp = context.getSharedPreferences("xxt_list_cache", Context.MODE_PRIVATE)

    // ── 账号绑定（2026-12-16 加：换号登录后缓存串号）────────────────
    //
    // 作业/课程缓存是**按账号**的数据，但之前缓存里不带账号标识：
    // 设置页「退出登录（换账号）」只清 cookie，缓存原样留着；
    // 换号后冷启动仍把**旧号**的课程回填到界面，而「拉取我的课程」按钮
    // 只在课程为空时才显示 → 旧号列表霸屏，新号的课根本拉不了。
    //
    // 现在：缓存落盘时顺手记下 `_uid`；启动时 cookie 里的 `_uid` 与记录不一致
    // → 丢弃课程/作业缓存（归档偏好是账号级设置，一并清，避免 courseId 串号）。

    /** 记录"这份缓存属于哪个账号"（学习通 `_uid` cookie；拿不到就记空）。 */
    fun saveCacheUid(uid: String) {
        runCatching { sp.edit().putString("cacheUid", uid).apply() }
    }

    fun cacheUid(): String = runCatching { sp.getString("cacheUid", "") ?: "" }.getOrDefault("")

    /**
     * **这份缓存能不能给当前账号看**（2026-12-16 加，修「换号后旧号课程还在」）。
     *
     * 光在登录回调里比对 uid 不够 —— 只要有一条路径（冷启动直接读盘、进程被杀后
     * 恢复、网页登录没走 App 的回调）没经过比对，界面就会把 A 账号的课摆给 B 看。
     *
     * 所以把判据下沉到读缓存这一步：**归属不明或不是本人的，一律当作没有缓存**。
     * 宁可多转一次圈，也不能把别人的课列表/作业列表显示出来。
     */
    fun belongsTo(uidNow: String): Boolean {
        val owner = cacheUid()
        if (uidNow.isBlank()) return false      // 读不到当前账号 → 不信缓存
        if (owner.isBlank()) return false       // 缓存没记归属 → 无法确认，按不可信处理
        return owner == uidNow
    }

    /** 换号：清掉课程/作业/归档缓存（题目缓存 PaperCache 是按作业 key 的，不受影响）。 */
    fun clearAccountData() {
        runCatching {
            sp.edit()
                .remove("homeworks").remove("homeworksAt")
                .remove("courses").remove("coursesAt")
                .remove("courseArchive").remove("courseArchiveAt")
                .apply()
        }
    }

    // ── 作业列表 ────────────────────────────────────────────

    fun saveHomeworks(list: List<HomeworkItem>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { h ->
                arr.put(
                    JSONObject().apply {
                        put("index", h.index)
                        put("title", h.title)
                        put("status", h.status)
                        put("statusKind", h.statusKind)
                        put("course", h.course)
                        put("left", h.left)
                        put("leftMinutes", h.leftMinutes)
                        put("taskrefId", h.taskrefId ?: "")
                        put("encTask", h.encTask ?: "")
                        put("url", h.url ?: "")
                        put("modifiable", h.modifiable ?: "")
                        put("redoLeft", h.redoLeft ?: -1)
                        put("score", h.score ?: -1.0)
                        h.ref?.let { r ->
                            put(
                                "ref",
                                JSONObject().apply {
                                    put("taskrefId", r.taskrefId)
                                    put("courseId", r.courseId)
                                    put("clazzId", r.clazzId)
                                    put("userId", r.userId)
                                    put("encTask", r.encTask)
                                    put("vx", r.vx)
                                    put("cpi", r.cpi)
                                },
                            )
                        }
                    },
                )
            }
            sp.edit()
                .putString("homeworks", arr.toString())
                .putLong("homeworksAt", System.currentTimeMillis())
                .apply()
        }
    }

    fun loadHomeworks(): List<HomeworkItem>? {
        val raw = sp.getString("homeworks", null) ?: return null
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val refObj = o.optJSONObject("ref")
                HomeworkItem(
                    index = o.optInt("index"),
                    title = o.optString("title"),
                    status = o.optString("status"),
                    statusKind = o.optString("statusKind"),
                    course = o.optString("course"),
                    left = o.optString("left"),
                    leftMinutes = o.optInt("leftMinutes", -1),
                    taskrefId = o.optString("taskrefId").takeIf { it.isNotEmpty() },
                    encTask = o.optString("encTask").takeIf { it.isNotEmpty() },
                    url = o.optString("url").takeIf { it.isNotEmpty() },
                    ref = refObj?.let {
                        WorkRef(
                            taskrefId = it.optString("taskrefId"),
                            courseId = it.optString("courseId"),
                            clazzId = it.optString("clazzId"),
                            userId = it.optString("userId"),
                            encTask = it.optString("encTask"),
                            vx = it.optString("vx", "0"),
                            cpi = it.optString("cpi"),
                        )
                    },
                    modifiable = o.optString("modifiable").takeIf { it.isNotEmpty() },
                    redoLeft = o.optInt("redoLeft", -1).takeIf { it >= 0 },
                    score = o.optDouble("score", -1.0).takeIf { it >= 0 },
                )
            }
        }.getOrNull()
    }

    // ── 课程列表 ────────────────────────────────────────────

    fun saveCourses(list: List<ShuakeCourse>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { c ->
                arr.put(
                    JSONObject().apply {
                        put("courseId", c.courseId)
                        put("clazzId", c.clazzId)
                        put("cpi", c.cpi)
                        put("title", c.title)
                        put("href", c.href)
                        put("term", c.term)
                    },
                )
            }
            sp.edit()
                .putString("courses", arr.toString())
                .putLong("coursesAt", System.currentTimeMillis())
                .apply()
        }
    }

    fun loadCourses(): List<ShuakeCourse>? {
        val raw = sp.getString("courses", null) ?: return null
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                ShuakeCourse(
                    courseId = o.optString("courseId"),
                    clazzId = o.optString("clazzId"),
                    cpi = o.optString("cpi"),
                    title = o.optString("title"),
                    href = o.optString("href"),
                    term = o.optString("term"),
                )
            }
        }.getOrNull()
    }

    // ── 课程级归档偏好（2026-12-01 加：需求二 / 需求三）───────────

    /**
     * 一个 JSON 对象装完四项，**一次写 / 一次读**：
     *  - 用户逐项切换时不用四个 `sp.edit()` 分开落盘
     *  - 冷启动一次 `getString` 就恢复全部分区，不需要判断半新半旧的状态
     */
    fun saveCourseArchive(prefs: CourseArchivePrefs) {
        runCatching {
            val obj = JSONObject().apply {
                put("noBrush", JSONArray(prefs.noBrushCourseIds.toList()))
                put("done", JSONArray(prefs.doneCourseIds.toList()))
                put("doneReturn", JSONArray(prefs.doneReturnCourseIds.toList()))
                put("hintSeen", prefs.hintSeen)
            }
            sp.edit()
                .putString("courseArchive", obj.toString())
                .putLong("courseArchiveAt", System.currentTimeMillis())
                .apply()
        }
    }

    /** 从未写过（全新安装）时返回 null，宿主保持默认空状态。 */
    fun loadCourseArchive(): CourseArchivePrefs? {
        val raw = sp.getString("courseArchive", null) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            CourseArchivePrefs(
                noBrushCourseIds = parseIdSet(obj.optJSONArray("noBrush")),
                doneCourseIds = parseIdSet(obj.optJSONArray("done")),
                doneReturnCourseIds = parseIdSet(obj.optJSONArray("doneReturn")),
                hintSeen = obj.optBoolean("hintSeen", false),
            )
        }.getOrNull()
    }

    private fun parseIdSet(arr: JSONArray?): Set<String> {
        if (arr == null) return emptySet()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optString(i).takeIf { it.isNotBlank() }
        }.toSet()
    }
}

/**
 * **课程级归档偏好**（2026-12-01 加）。
 *
 * 只存 id 集合与一个布尔，全部来自 [top.xxtauto.app.shuake.ShuakeState] 的四个字段；
 * 这里不带任何 Context —— 写入/读取的时机由宿主（MainActivity）控制。
 */
data class CourseArchivePrefs(
    val noBrushCourseIds: Set<String> = emptySet(),
    val doneCourseIds: Set<String> = emptySet(),
    val doneReturnCourseIds: Set<String> = emptySet(),
    val hintSeen: Boolean = false,
)