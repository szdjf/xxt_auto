package top.xxtauto.app.shuake

import android.content.Context
import org.json.JSONObject

/**
 * 刷课进度持久化（2026-12-21 加）。
 *
 * ## 为什么需要
 *
 * 用户反馈两件事，其实是同一个 bug 的两面：
 *
 * 1. **「APP 进度清零」**：`onShuakeChapters` 直接 `pointsDone = optInt("pointsDone", 0)`，
 *    只要这一次拉章节的响应里没带这个字段（或解析失败/空课），进度立刻掉成 0；
 *    选课时 `onShuakeSelectCourse` 也会先置 0。界面上一看「0/109」，就是「又清零了」。
 * 2. **「提交又覆盖学习通进度」**：学习通那节视频的进度只有一个字段，
 *    `/multimedia/log?playingTime=X` 是**后来者覆盖**。重新打开一节，页面从 0 起步报
 *    `playingTime≈5`，服务端就把 900 改成 5 —— 越刷越少，等于白刷。
 *
 * ## 解决思路
 *
 * - 任务点：本地存「历史最大值」，服务端回来的值只用来抬、不用来降；
 * - 每节视频：本地存 `objectId → 历史最大 playingTime`（进度底），
 *   每次进页面回灌给注入脚本，脚本的 `XMLHttpRequest` 护栏把低于底的上报直接拦下
 *   （见 `shuakeDriver.ts` 的 `installLogRollbackGuard`）。
 *
 * 存 SharedPreferences 而不是 `localStorage`：WebView 清缓存 / 换域 / 重装都不会丢。
 */
class ShuakeProgressStore(ctx: Context) {

    private val sp = ctx.getSharedPreferences("shuake_progress", Context.MODE_PRIVATE)

    // ── 任务点（页头「已完成任务点: X/Y」）──────────────────────

    fun points(uid: String, courseId: String): Pair<Int, Int>? {
        val s = sp.getString("pts:$uid:$courseId", null) ?: return null
        val p = s.split("/")
        val d = p.getOrNull(0)?.toIntOrNull() ?: return null
        val t = p.getOrNull(1)?.toIntOrNull() ?: return null
        return d to t
    }

    /**
     * 保存任务点：**只增不减**。
     *
     * `@return` 合并后的 (done, total)。
     */
    fun savePoints(uid: String, courseId: String, done: Int, total: Int): Pair<Int, Int> {
        val old = points(uid, courseId)
        val d = maxOf(done, old?.first ?: 0)
        val t = maxOf(total, old?.second ?: 0)
        sp.edit().putString("pts:$uid:$courseId", "$d/$t").apply()
        return d to t
    }

    // ── 每节视频的「进度底」─────────────────────────────────

    /** 读某人全部进度底：`objectId → 已播秒数`。 */
    fun floors(uid: String): Map<String, Int> {
        val raw = sp.getString("fl:$uid", null) ?: return emptyMap()
        val out = mutableMapOf<String, Int>()
        try {
            val o = JSONObject(raw)
            for (k in o.keys()) {
                val v = o.optInt(k, 0)
                if (v > 0) out[k] = v
            }
        } catch (_: Exception) {
            // 坏数据当没有，不要把 App 卡死
        }
        return out
    }

    /** 合并一批进度底（只抬不降），返回合并后的全量。 */
    fun mergeFloors(uid: String, incoming: Map<String, Int>): Map<String, Int> {
        val cur = floors(uid).toMutableMap()
        for ((k, v) in incoming) {
            if (k.isNotBlank() && v > (cur[k] ?: 0)) cur[k] = v
        }
        val o = JSONObject()
        for ((k, v) in cur) o.put(k, v)
        sp.edit().putString("fl:$uid", o.toString()).apply()
        return cur
    }

    /** 给注入脚本回灌用的 JSON 字面量（`{"objectId":秒}`）。 */
    fun floorSeedJson(uid: String): String {
        val f = floors(uid)
        val o = JSONObject()
        for ((k, v) in f) o.put(k, v)
        return o.toString()
    }
}