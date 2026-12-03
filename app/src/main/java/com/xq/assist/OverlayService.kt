package com.xq.assist

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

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
        listener?.invoke(text)
    }
}

class OverlayService : Service() {

    private lateinit var wm: WindowManager
    private var root: LinearLayout? = null
    private var body: TextView? = null
    private var collapsed = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        show()
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun show() {
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 240
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#E6101010"))
            setPadding(18, 12, 18, 12)
        }

        val title = TextView(this).apply {
            text = "象棋助手  (点我收起/展开)"
            setTextColor(Color.parseColor("#E8C48A"))
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
        }

        body = TextView(this).apply {
            text = if (HintBus.text.isBlank()) "在主界面点「求招」，结果显示在这里" else HintBus.text
            setTextColor(Color.WHITE)
            textSize = 15f
            maxWidth = 620
        }

        box.addView(title)
        box.addView(body)

        root = box
        wm.addView(box, lp)

        HintBus.listener = { t ->
            body?.post { body?.text = t }
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false

        box.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = lp.x; startY = lp.y
                    moved = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (kotlin.math.abs(dx) > 12 || kotlin.math.abs(dy) > 12) moved = true
                    lp.x = startX + dx.toInt()
                    lp.y = startY + dy.toInt()
                    wm.updateViewLayout(box, lp)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        collapsed = !collapsed
                        body?.visibility = if (collapsed) View.GONE else View.VISIBLE
                    }
                    true
                }
                else -> false
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        HintBus.listener = null
        root?.let { runCatching { wm.removeView(it) } }
    }
}
