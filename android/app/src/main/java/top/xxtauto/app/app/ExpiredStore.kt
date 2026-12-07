package top.xxtauto.app.app

import android.content.Context
import org.json.JSONObject

/**
 * 已失效（已过时效 / 不能操作）作业的持久化名单（2026-12-07，需求 #23）。
 *
 * ## 背景
 *
 * 服务端把过期作业锁死后，答题页只返回「信息提示 已过时效，不能操作!」，
 * 但**列表页、详情页都没有失效标记**（实测：失效两份在列表里仍显示「未提交」，
 * 图标灰色也和已交/待批阅的老作业无法区分）。这类作业留在待办里只会干扰列表，
 * 一旦在答题页确认失效，就从列表清除，并把稳定身份记入本名单 ——
 * 下次刷新 / 重启都不再显示。
 *
 * ## 为什么用「标题+课程」当键
 *
 * `taskrefId` 每次刷新列表都会变（它是「这条消息」的 id，不是作业稳定身份，
 * 见 `mergeFreshParams` 注释），不能当持久键。稳定身份用 标题+课程。
 */
class ExpiredStore(context: Context) {

    private val sp = context.getSharedPreferences("xxt_auto", Context.MODE_PRIVATE)

    companion object {
        private const val KEY = "expired_work"
    }

    /** 全部失效作业的稳定身份集合（标题|课程）。 */
    fun all(): Set<String> = load().keys

    fun isExpired(key: String): Boolean = load().containsKey(key)

    /** 记一份失效作业并立即落盘（同键覆盖）。 */
    fun add(key: String, title: String, course: String) {
        val m = load()
        m[key] = JSONObject()
            .put("title", title)
            .put("course", course)
            .put("at", System.currentTimeMillis())
        save(m)
    }

    private fun load(): MutableMap<String, JSONObject> {
        val raw = sp.getString(KEY, null) ?: return mutableMapOf()
        return runCatching {
            val obj = JSONObject(raw)
            val out = mutableMapOf<String, JSONObject>()
            obj.keys().forEach { k -> out[k] = obj.optJSONObject(k) ?: JSONObject() }
            out
        }.getOrDefault(mutableMapOf())
    }

    private fun save(m: Map<String, JSONObject>) {
        runCatching {
            val obj = JSONObject()
            m.forEach { (k, v) -> obj.put(k, v) }
            sp.edit().putString(KEY, obj.toString()).apply()
        }
    }
}
