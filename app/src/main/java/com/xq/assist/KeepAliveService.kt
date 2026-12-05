package com.xq.assist

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder

/**
 * 前台服务，唯一目的：别被 ColorOS 冻结。
 *
 * 实测（2026-12-05 10:49）：自动下棋开着、浮窗挂着、无障碍服务连着，
 * JJ 在前台时我们的进程被系统标记 `isPendingFreeze=true`，随后**所有线程停摆**——
 * 日志断在「读屏开始」，4 秒超时也不会触发（消息排在队列里，Looper 不转），
 * 主线程看门狗同样打不出栈（它自己的线程也停了）。把应用切到前台，积压的
 * 超时回调立刻执行。这就是反复「莫名卡死」的真凶。
 *
 * 前台服务是 ColorOS 冻结白名单里的唯一正规途径（无障碍服务不在白名单里）。
 * 只在「自动下棋」开着时启动，关掉就停，不常驻。
 */
class KeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(NOTIF_ID, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL, "自动下棋", NotificationManager.IMPORTANCE_MIN)
            ch.setShowBadge(false)
            nm.createNotificationChannel(ch)
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return b.setContentTitle("象棋助手正在自动下棋")
            .setContentText("点浮窗上的「自动」可以随时停下")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "xq_keep_alive"
        private const val NOTIF_ID = 4201

        fun start(ctx: Context) {
            try {
                val i = Intent(ctx, KeepAliveService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ctx.startForegroundService(i)
                } else {
                    ctx.startService(i)
                }
            } catch (t: Throwable) {
                LogFile.w("KeepAlive", "启动前台服务失败：${t.message}")
            }
        }

        fun stop(ctx: Context) {
            try {
                ctx.stopService(Intent(ctx, KeepAliveService::class.java))
            } catch (t: Throwable) {
            }
        }
    }
}
