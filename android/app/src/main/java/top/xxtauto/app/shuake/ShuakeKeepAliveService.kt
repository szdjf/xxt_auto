package top.xxtauto.app.shuake

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import top.xxtauto.app.MainActivity

/**
 * **刷课后台保活前台服务**（2026-11-27 加）。
 *
 * ## 解决什么问题
 *
 * 用户反馈：「一退出软件（不清后台）刷课任务自动暂停了，或者直接不刷了」。
 *
 * 根因有两层：
 *  1. Activity 退到后台 → WebView 窗口不可见 → Chromium 对隐藏页面做
 *     **JS 定时器节流**（setInterval 从 3s 被拉到分钟级甚至冻结）→
 *     注入脚本的 autoTick 不跑 → 视频暂停没人恢复、文档不滚、播完不切节。
 *  2. MIUI 等国产 ROM 对后台进程降优先级 / 断网 / 杀进程。
 *
 * ## 解法
 *
 *  - 前台服务（通知栏常驻「刷课进行中」）把进程钉在前台优先级，
 *    ROM 不再当它是可杀的后台；
 *  - PARTIAL_WAKE_LOCK 保证息屏后 CPU 不休眠，宿主的 Handler 能按时 firing；
 *  - **真正的 tick 驱动在 MainActivity**：每 3 秒 `evaluateJavascript` 直接
 *    调注入脚本的 `shuakeTick` 命令 —— evaluateJavascript 是宿主→渲染器的
 *    直接调用，**不受页面定时器节流影响**，后台也能照常推进。
 *
 * 服务本身只做保活，不含业务逻辑；自动刷课关闭时由宿主 stopService。
 */
class ShuakeKeepAliveService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "xxt:shuake").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android 14+ 必须显式带前台服务类型（与 manifest 的 specialUse 对应）
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIF_ID,
                buildNotification(),
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIF_ID, buildNotification())
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { wakeLock?.release() }
        wakeLock = null
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "刷课保活",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "自动刷课期间保持后台运行（关闭自动刷课即消失）"
                        setShowBadge(false)
                    },
                )
            }
        }
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("小嫂嫂助手 · 刷课进行中")
            .setContentText("退到后台也会继续刷课，关闭自动刷课即停止")
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "shuake_keepalive"
        private const val NOTIF_ID = 0x5854

        fun start(ctx: Context) {
            val i = Intent(ctx, ShuakeKeepAliveService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(i)
            } else {
                ctx.startService(i)
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, ShuakeKeepAliveService::class.java))
        }
    }
}