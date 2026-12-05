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
        // 第一行只留着法本身和一句局面判断：ucci 是给程序看的，人看只会占地方
        sb.append(h.chinese).append("　").append(h.scoreText).append('\n')
        // 主变放一行用箭头串起来，比原来「· 主变」和「预计」各写一遍清楚
        if (h.pvChinese.isNotEmpty()) {
            sb.append("主变：").append(h.pvChinese.joinToString(" → ")).append('\n')
        }
        // 理由只留真正补充信息的：评分那句、主变那句都已经在上面了
        val seen = HashSet<String>()
        seen.add(h.scoreText.trim())
        for (r in h.reasons) {
            val k = r.trim()
            if (k.isBlank() || k.startsWith("主变") || k.startsWith("预计") || !seen.add(k)) continue
            sb.append("· ").append(k).append('\n')
            if (seen.size >= 4) break
        }
        text = sb.toString().trimEnd()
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
