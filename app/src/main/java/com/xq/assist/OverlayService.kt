package com.xq.assist

import android.app.Service
import android.content.Intent
import android.os.IBinder

/** 提示内容的单例通道：界面算完就推给悬浮窗 */
object HintBus {
    var listener: ((String) -> Unit)? = null
    var text: String = ""
        private set

    fun publish(h: xq.Reason.Hint) {
        val sb = StringBuilder()
        sb.append(h.chinese).append("   (").append(h.ucci).append(")\n")
        sb.append(h.scoreText).append('\n')
        for (r in h.reasons.take(3)) sb.append("· ").append(r).append('\n')
        if (h.pvChinese.isNotEmpty()) sb.append("预计：").append(h.pvChinese.joinToString("  "))
        text = sb.toString()
        listener?.invoke(text)
    }

    fun plain(t: String) {
        text = t
        listener?.invoke(t)
    }
}

/**
 * 兼容用的后台服务：只负责把浮窗挂起来，不再自己画一套。
 * 浮窗本体在 [FloatPanel]，靠 SYSTEM_ALERT_WINDOW 即可，无需无障碍。
 */
class OverlayService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        FloatHost.ensure(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        FloatHost.ensure(this)
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        FloatHost.drop()
    }
}
