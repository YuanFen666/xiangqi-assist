package com.xq.assist

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.res.ResourcesCompat

/**
 * 可拖动浮窗：半透明卡片，按住可拖到任意位置，松手吸附左右边缘，
 * 位置写入 SharedPreferences("float_panel")，下次打开原位出现。
 *
 * 只依赖 SYSTEM_ALERT_WINDOW，不依赖无障碍服务：无障碍没开也能显示。
 */
object FloatHost {
    @Volatile private var p: FloatPanel? = null

    fun ensure(ctx: Context): Boolean {
        if (!Settings.canDrawOverlays(ctx)) return false
        if (p == null) p = FloatPanel(ctx.applicationContext).also { it.show() }
        return p != null
    }

    fun pause() { p?.setHidden(true) }

    fun resume() { p?.setHidden(false) }

    fun drop() { p?.hide(); p = null }
}


class FloatPanel(private val ctx: Context) {

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: LinearLayout? = null
    private var title: TextView? = null
    private var body: TextView? = null
    private var btnAutoRefresh: (() -> Unit)? = null

    private val prefs = ctx.getSharedPreferences("float_panel", Context.MODE_PRIVATE)
    private val tf: Typeface? by lazy { ResourcesCompat.getFont(ctx, R.font.xq_sans) }

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (root != null) return
        if (!Settings.canDrawOverlays(ctx)) return

        val dm = ctx.resources.displayMetrics
        val density = dm.density
        fun dp(v: Int) = (v * density).toInt()
        val cardW = dp(230)

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#E6181A20"))      // 半透明深色
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
        }

        val t = TextView(ctx).apply {
            setTextColor(Color.parseColor("#FFD54F"))
            textSize = 15f
            tf?.let { setTypeface(it, Typeface.BOLD) }
            text = "象棋助手"
        }
        val b = TextView(ctx).apply {
            setTextColor(Color.parseColor("#E8EAED"))
            textSize = 12.5f
            tf?.let { setTypeface(it) }
            setLineSpacing(dp(2).toFloat(), 1f)
            // 浮窗别无限长：超过 8 行截断，完整理由回主界面卡片看
            maxLines = 8
            ellipsize = android.text.TextUtils.TruncateAt.END
            text = HintBus.text.ifEmpty { "等待读盘…" }
        }
        card.addView(t)
        card.addView(b)
        title = t
        body = b

        // 一行小按钮：读屏 / 求招 / 自动 —— 让「点开应用 → 浮窗出来 → 点自动」只用两次点击
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        fun smallBtn(label: String, on: () -> Unit): TextView = TextView(ctx).apply {
            text = label
            textSize = 11.5f
            tf?.let { setTypeface(it, Typeface.BOLD) }
            setTextColor(Color.parseColor("#FFD54F"))
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor("#2A2416"))
                setStroke(dp(1), Color.parseColor("#66FFD54F"))
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginEnd = dp(6) }
            setOnClickListener { on() }
        }
        val core = AppCore
        val btnAuto = smallBtn(if (core.gc.auto) "自动✓" else "自动") {
            val c = core.gc
            // 真正的自动下棋：读盘 → 判我方 → 引擎出招 → 点屏幕 → 等对手 → 再读盘
            AutoDriver.onStatus = { msg ->
                c.message = msg
                HintBus.plain(msg)
                // 驱动自己停下（比如对局结束）时把按钮状态也复位
                if (!AutoDriver.running && c.auto) {
                    c.auto = false
                    btnAutoRefresh?.invoke()
                }
            }
            val on = AutoDriver.toggle(ctx)
            c.auto = on
            if (!on) AutoDriver.onStatus = null
            btnAutoRefresh?.invoke()
        }
        val btnRead = smallBtn("读屏") {
            val c = core.gc
            HintBus.plain("正在读屏…")
            AutoReader.readOnce(TemplateStore.load(ctx)) { shot, detail ->
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (shot == null) {
                        c.message = "免授权读屏失败：$detail"
                        HintBus.plain("读屏失败：$detail")
                    } else {
                        c.loadFen(shot.fen, shot.low)
                        c.compute(core.scope)
                    }
                }
            }
        }
        val btnHint = smallBtn("求招") { core.gc.compute(core.scope) }
        btnAutoRefresh = { btnAuto.text = if (core.gc.auto) "自动✓" else "自动" }
        row.addView(btnRead)
        row.addView(btnHint)
        row.addView(btnAuto)
        card.addView(row)

        // 默认贴在右侧、屏幕 30% 高处；有历史位置就还原
        val defX = (dm.widthPixels - cardW).coerceAtLeast(0)
        val defY = (dm.heightPixels * 0.30f).toInt()
        val lp = WindowManager.LayoutParams(
            cardW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("x", defX)
            y = prefs.getInt("y", defY)
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        card.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = lp.x; startY = lp.y
                    moved = false
                    // 必须消费 DOWN，否则收不到后续 MOVE/UP，拖不动
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    // 拖动时至少留 60dp 在屏内，别把卡片拖丢
                    val minVisible = dp(60)
                    val dx = (e.rawX - downX).toInt()
                    val dy = (e.rawY - downY).toInt()
                    if (kotlin.math.abs(dx) > dp(6) || kotlin.math.abs(dy) > dp(6)) moved = true
                    lp.x = (startX + dx).coerceIn(-cardW + minVisible, dm.widthPixels - minVisible)
                    lp.y = (startY + dy).coerceIn(0, dm.heightPixels - minVisible)
                    try { wm.updateViewLayout(card, lp) } catch (ex: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        // 单击 = 收起/展开，只留标题，少挡棋盘
                        b.visibility = if (b.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    } else {
                        snap(lp, card, dm.widthPixels, dm.heightPixels, cardW)
                        try { wm.updateViewLayout(card, lp) } catch (ex: Exception) {}
                        prefs.edit().putInt("x", lp.x).putInt("y", lp.y).apply()
                    }
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(card, lp)
            root = card
            HintBus.listener = { text ->
                body?.text = text
            }
        } catch (e: Exception) {
            root = null
        }
    }

    /** 松手吸附：靠左贴左、靠右贴右，纵向夹在屏幕内，避免整块飞出可视区 */
    private fun snap(
        lp: WindowManager.LayoutParams,
        v: View,
        screenW: Int,
        screenH: Int,
        fallbackW: Int
    ) {
        val w = v.width.takeIf { it > 0 } ?: fallbackW
        lp.x = if (lp.x + w / 2 < screenW / 2) 0 else screenW - w
        val h = v.height.takeIf { it > 0 } ?: (120 * ctx.resources.displayMetrics.density).toInt()
        lp.y = lp.y.coerceIn(0, (screenH - h).coerceAtLeast(0))
    }

    /** 抓屏前把卡片藏起来，免得浮窗挡住棋盘被一起拍进去 */
    fun setHidden(hidden: Boolean) {
        val r = root ?: return
        // 必须在主线程改视图，抓屏回调在别的线程
        r.post {
            try {
                r.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
                LogFile.w("AutoTap", "浮窗可见=${!hidden}")
            } catch (e: Exception) {
            }
        }
    }


    fun hide() {
        val r = root ?: return
        try { wm.removeView(r) } catch (e: Exception) {}
        root = null
        HintBus.listener = null
    }

    fun setText(main: String, detail: String = "") {
        title?.text = main
        if (detail.isNotEmpty()) body?.text = detail
    }
}
