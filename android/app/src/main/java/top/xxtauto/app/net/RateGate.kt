package top.xxtauto.app.net

import java.util.concurrent.Semaphore

/**
 * **敏感请求的节奏闸门**（2026-11-10 加，修「连发请求烧风控计数器」）。
 *
 * ## 为什么需要
 *
 * 实测证据链：
 * - 隔 23 小时后第 1 次原生请求 → 成功（33390 字节完整任务页）
 * - 紧接着第 2、3、4 次 → 全部反爬页
 *
 * ⇒ 风控按「单位时间请求数」累积计分，且**重试本身在续烧计数器**。
 * 真实用户两次页面加载之间至少隔几秒，机器连发就是这个特征。
 *
 * ## 规则
 *
 * 1. **严格串行**：同一时刻只放行一个请求（公平信号量，先到先得）。
 *    预检、章节树、任务卡的抓取共享同一把闸门，永不并发。
 * 2. **间隔抖动**：距上一次放行至少 `gapBaseMs ± 40%` 的随机间隔
 *    —— 固定间隔本身就是机器人特征，必须抖。
 *
 * ## 与路线级冷却的关系
 *
 * 被拦后的长退避（30 分钟起步、翻倍、封顶 2 小时）不在这里，
 * 在 `ShuakeState.nativeRetryAfter`（路线级自适应）——两层配合：
 * 本闸门管「正常节奏」，nativeRetryAfter 管「撞墙后的休整」。
 */
object RateGate {

    /** 串行槽位：同一时刻只有一个请求在发（持有到 [release]）。 */
    private val slot = Semaphore(1, true)

    /** 上一次放行（请求开始发出）的时间戳。 */
    @Volatile
    private var lastPassMs = 0L

    /** 最近一次排队实际等待的毫秒数（排障用）。 */
    @Volatile
    var lastWaitMs: Long = 0L
        private set

    /**
     * 排队并等待放行（**必须在后台线程调用**，会睡眠）。
     *
     * @return true = 已持有槽位，**请求发完后必须调 [release]**；
     *         false = 被中断未放行（调用方不要 release，直接走失败分支）。
     */
    fun acquire(gapBaseMs: Long): Boolean {
        try {
            slot.acquire()
        } catch (e: InterruptedException) {
            return false
        }
        var ok = false
        try {
            val gap = jitter(gapBaseMs)
            val start = System.currentTimeMillis()
            while (true) {
                val wait = gap - (System.currentTimeMillis() - lastPassMs)
                if (wait <= 0L) break
                Thread.sleep(minOf(wait, 1000L))
            }
            lastWaitMs = System.currentTimeMillis() - start
            lastPassMs = System.currentTimeMillis()
            ok = true
            return true
        } catch (e: InterruptedException) {
            return false
        } finally {
            /** 没等到放行就要把槽位还回去；放行了则由调用方 [release]。 */
            if (!ok) slot.release()
        }
    }

    /** 请求结束，释放串行槽位（与 [acquire] 返回 true 配对使用）。 */
    fun release() {
        slot.release()
    }

    /** ±40% 抖动：固定间隔本身就是机器人特征。 */
    private fun jitter(base: Long): Long {
        if (base <= 0L) return 0L
        val delta = (base * 0.4).toLong().coerceAtLeast(1L)
        return base - delta + (0..2 * delta).random()
    }
}
