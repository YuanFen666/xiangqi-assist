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

    /** 上一次识别到的棋盘范围（屏幕坐标），由 AutoReader 每次读盘成功后写入 */
    @Volatile var boardRect: android.graphics.Rect? = null

    private var hiddenForShot = false
    private var movedAway = false

    /**
     * 抓屏前让路。只有浮窗真的压在棋盘上才需要藏——
     * 之前每步都藏一次，用户看到的就是「浮窗一闪一闪」。
     * 第一次发现压着棋盘，直接把浮窗挪到棋盘下方，之后就不再闪了。
     */
    fun pause() {
        val panel = p ?: return
        val b = boardRect
        val r = panel.rect()
        if (b == null || r == null) {
            // 还没成功读过盘（不知道棋盘在哪）：宁可多闪一次，也不能让浮窗压着棋盘被拍进去
            hiddenForShot = true
            panel.setHidden(true)
            return
        }
        if (!android.graphics.Rect.intersects(r, b)) { hiddenForShot = false; return }
        if (!movedAway) {
            movedAway = true
            panel.moveToBottom()
            LogFile.w("AutoTap", "浮窗挡住棋盘，已挪到棋盘下方")
        }
        // 挪走的那一帧同样不能拍进去：一律先藏，挪完下一帧自然就不交了
        hiddenForShot = true
        panel.setHidden(true)
    }

    fun resume() {
        if (hiddenForShot) {
            p?.setHidden(false)
            hiddenForShot = false
        }
    }

    /** 结算页检查这类「必须看清整屏」的截图：无条件藏起来 */
    fun moveToTop() { p?.moveToTop() }

    fun forceHide() { p?.setHidden(true) }

    fun forceShow() { p?.setHidden(false) }

    /** 排查用：浮窗和棋盘各自的范围 + 是否相交。读屏缺子时打出来，一眼分清是遮挡还是识别错 */
    fun overlapInfo(): String {
        val r = p?.rect()
        val b = boardRect
        val hit = if (r != null && b != null) android.graphics.Rect.intersects(r, b).toString() else "?"
        return "浮窗=" + (r?.toShortString() ?: "未知") + " 棋盘=" + (b?.toShortString() ?: "未知") + " 相交=$hit"
    }

    /** 浮窗当前在屏幕上的位置；读屏时用来把它从「黑方那一栏」的指纹里挖掉 */
    fun panelRect(): android.graphics.Rect? = p?.rect()

    /** 用户手动拖动过浮窗 —— 让它重新参与「避让棋盘」的一次性挪动 */
    fun notifyUserMoved() { movedAway = false }

    fun drop() { p?.hide(); p = null }
}


class FloatPanel(private val ctx: Context) {

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: LinearLayout? = null
    @Volatile private var cachedRect: android.graphics.Rect? = null
    private var title: TextView? = null
    private var body: TextView? = null
    private var scroller: View? = null
    private var scoreTv: TextView? = null
    private var toggle: TextView? = null
    private var collapsed: Boolean = false
    // 卡片高度固定成两档（收起 / 展开），内容长短不再影响它
    private var cardHCollapsed = 0
    private var cardHExpanded = 0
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
        val cardW = dp(186)
        // 卡片高度固定：内容变长只能在正文里滚动，卡片本身不许长高。
        // 以前窗口高度是 WRAP_CONTENT，评分行一换行、支招主变一长，卡片就往下长；
        // 浮窗被挪到棋盘附近时（结算页 moveToTop，或用户自己拖上去），长出来的那截正好压在棋盘上，
        // 抓屏会把浮窗连同被盖住的棋子一起拍进去 —— 18:35 实测黑炮 (0,8) 就是这么丢的。
        cardHCollapsed = dp(106)
        cardHExpanded = dp(206)

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(7), dp(10), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#E6181A20"))      // 半透明深色
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
        }

        collapsed = prefs.getBoolean("collapsed", false)
        // 浮窗上「思Ns」点过的档位要记住，重开浮窗不能跳回默认。
        // 旧键 thinkMs 存过一版「循环顺序排错」的值（点两下反而掉到 2s），换新键直接作废。
        LogFile.w("FloatPanel", "档位恢复 prefs=" + prefs.getLong("thinkMs2", -1) + " 现值=" + AutoDriver.thinkMs)
        AutoDriver.thinkMs = AutoDriver.snapToLevel(prefs.getLong("thinkMs2", AutoDriver.thinkMs))
        AppCore.gc.thinkMs = AutoDriver.thinkMs.toInt()

        val t = TextView(ctx).apply {
            setTextColor(Color.parseColor("#FFD54F"))
            textSize = 13.5f
            tf?.let { setTypeface(it, Typeface.BOLD) }
            text = "象棋助手"
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        // 显式的展开/收起按钮：拖动手柄和它都在标题行上，正文区域专门留给滑动
        val tog = TextView(ctx).apply {
            text = if (collapsed) "展开" else "收起"
            textSize = 10.5f
            tf?.let { setTypeface(it) }
            setTextColor(Color.parseColor("#9AA0A6"))
            setPadding(dp(8), dp(1), dp(0), dp(1))
            setOnClickListener { setCollapsed(!collapsed) }
        }
        val titleRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(t)
        titleRow.addView(tog)
        toggle = tog
        val b = TextView(ctx).apply {
            setTextColor(Color.parseColor("#E8EAED"))
            textSize = 11.5f
            tf?.let { setTypeface(it) }
            setLineSpacing(dp(1).toFloat(), 1f)
            // 不再截断：正文放进 ScrollView，超长就上下滑（最多 200dp 高）
            text = HintBus.text.ifEmpty { "等待读盘…" }
        }
        // 可滚动的正文：支招的主变有时很长，截断会看不全
        val sv = MaxScrollView(ctx, dp(112)).apply {
            addView(b)
            isVerticalScrollBarEnabled = true
            visibility = if (collapsed) View.GONE else View.VISIBLE
            // 权重吃掉卡片剩下的高度：卡片固定高，正文再长也只在里面滚
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        // 常驻评分行：自动下棋每一步的引擎结果都会写进 EvalBus，这里跟着刷新。
        // 放在标题行下面、正文上面 —— 正文可以收起，评分不会跟着藏起来。
        val sc = TextView(ctx).apply {
            setTextColor(Color.parseColor("#C8CCD0"))
            textSize = 11.5f
            tf?.let { setTypeface(it, Typeface.BOLD) }
            text = EvalBus.text
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(3), 0, dp(1))
        }
        scoreTv = sc
        // EvalBus.put 可能来自引擎线程（自动下棋）或 Dispatchers.Default（点「算分」），
        // TextView 只能在主线程改，所以一律 post 过去。
        val ui = android.os.Handler(android.os.Looper.getMainLooper())
        EvalBus.listener = { txt, cp, mate ->
            ui.post {
                sc.text = txt
                sc.setTextColor(
                    when {
                        mate != null && mate > 0 -> Color.parseColor("#FF8A80")
                        mate != null && mate < 0 -> Color.parseColor("#8AB4FF")
                        cp >= 30 -> Color.parseColor("#FF8A80")
                        cp <= -30 -> Color.parseColor("#8AB4FF")
                        else -> Color.parseColor("#C8CCD0")
                    }
                )
            }
        }
        card.addView(titleRow)
        card.addView(sc)
        card.addView(sv)
        title = t
        body = b
        scroller = sv

        // 一行小按钮：读屏 / 求招 / 自动 —— 让「点开应用 → 浮窗出来 → 点自动」只用两次点击
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        fun smallBtn(label: String, on: () -> Unit): TextView = TextView(ctx).apply {
            text = label
            textSize = 10.5f
            tf?.let { setTypeface(it, Typeface.BOLD) }
            setTextColor(Color.parseColor("#FFD54F"))
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(7).toFloat()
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
            expand()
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
        // 支招：一键读当前真机盘面 + 引擎算一手，结果直接进浮窗正文（不点棋盘）
        val btnHint = smallBtn("求招") { expand(); Adviser.ask(ctx) }
        // 思考时长档位：点一下往下走一档，转圈。时间越长搜得越深，但每步也更慢。
        // 1.5s≈d16 3s≈d20 5s≈d25 8s≈d27 12s≈d29（真机实测，8 核 6 线程 128MB 哈希）
        fun thinkLabel(): String {
            val ms = AutoDriver.thinkMs
            return if (ms % 1000L == 0L) "思" + (ms / 1000) + "s" else "思" + String.format("%.1f", ms / 1000.0) + "s"
        }
        var btnThinkRef: TextView? = null
        val btnThink = smallBtn(thinkLabel()) {
            val lv = AutoDriver.THINK_LEVELS
            var idx = 0
            var best = Long.MAX_VALUE
            for (i in lv.indices) {
                val d = Math.abs(lv[i] - AutoDriver.thinkMs)
                if (d < best) { best = d; idx = i }
            }
            AutoDriver.thinkMs = lv[(idx + 1) % lv.size]
            prefs.edit().putLong("thinkMs2", AutoDriver.thinkMs).commit()  // 必须同步落盘：点完马上被 force-stop 会丢
            AppCore.gc.thinkMs = AutoDriver.thinkMs.toInt()   // 支招跟自动用同一个档位
            btnThinkRef?.text = thinkLabel()
        }
        btnThinkRef = btnThink
        btnAutoRefresh = { btnAuto.text = if (core.gc.auto) "自动✓" else "自动" }
        row.addView(btnRead)
        row.addView(btnHint)
        row.addView(btnThink)
        row.addView(btnAuto)
        card.addView(row)

        // 第二行：算分。只算「谁占优」，不出招、不点屏幕 —— 顶上那行常驻评分会被刷新，
        // 正文里给出最好的三步各自的分数。求招只给着法、不写评分，所以这两件事必须分开。
        val row2 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(5), 0, 0)
        }
        val btnScore = smallBtn("算分") {
            expand()
            val c = core.gc
            if (Scorer.running) { HintBus.plain("正在算分…"); return@smallBtn }
            HintBus.plain("正在读屏…")
            AutoReader.readOnce(TemplateStore.load(ctx)) { shot, detail ->
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (shot == null) {
                        c.message = "免授权读屏失败：$detail"
                        HintBus.plain("读屏失败：$detail")
                    } else {
                        c.loadFen(shot.fen, shot.low)
                        // shot.fen 只有盘面；走子方从「上一手是谁走的」推：红刚走完就是黑走。
                        // 读不出上一手（glowSide=-1）就按红方走算，和开局一致。
                        val redToMove = shot.glowSide != 0
                        Scorer.score(ctx, shot.fen, redToMove) { msg -> HintBus.plain(msg) }
                    }
                }
            }
        }
        row2.addView(btnScore)
        card.addView(row2)

        // 默认贴在右侧、屏幕 30% 高处；有历史位置就还原
        val defX = (dm.widthPixels - cardW).coerceAtLeast(0)
        // 默认停在棋盘下方空白处：那儿不挡棋，抓屏时不用藏，浮窗就不会闪
        val defY = (dm.heightPixels - cardHCollapsed - (2 * dm.density).toInt()).coerceAtLeast(0)
        val lp = WindowManager.LayoutParams(
            cardW,
            if (collapsed) cardHCollapsed else cardHExpanded,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            // 不带 FLAG_LAYOUT_NO_LIMITS：让系统把浮窗限制在屏幕内，
            // 否则恢复上次位置时会整排按钮掉到屏幕外（实测踩过）。
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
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
        titleRow.setOnTouchListener { _, e ->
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
                        // 点标题 = 收起/展开（和右边的「收起/展开」等价）
                        setCollapsed(!collapsed)
                    } else {
                        snap(lp, card, dm.widthPixels, dm.heightPixels, cardW)
                        try { wm.updateViewLayout(card, lp) } catch (ex: Exception) {}
                        prefs.edit().putInt("x", lp.x).putInt("y", lp.y).apply()
                        refreshRect(card)
                        // 用户自己把浮窗拖回棋盘上了：解除「已经让过路」的标记，
                        // 下次读盘会再把它挪开，否则它会一直压着棋盘闪。
                        FloatHost.notifyUserMoved()
                    }
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(card, lp)
            card.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> refreshRect(v) }
            // 布局完成后夹一次：恢复的位置如果会让底部按钮出屏，就往上推
            card.post {
                refreshRect(card)
                val maxTop = dm.heightPixels - card.height - (12 * dm.density).toInt()
                if (card.height > 0 && lp.y > maxTop) {
                    lp.y = maxTop.coerceAtLeast(0)
                    try { wm.updateViewLayout(card, lp) } catch (e: Exception) {}
                    refreshRect(card)
                }
            }
            card.post { refreshRect(card) }
            root = card
            HintBus.listener = { text ->
                body?.text = text
                (scroller as? android.widget.ScrollView)?.scrollTo(0, 0)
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
        val h = if (collapsed) cardHCollapsed else cardHExpanded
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

    /** 浮窗当前在屏幕上的真实范围（不含状态栏偏移误差：用 getLocationOnScreen 现算） */
    fun rect(): android.graphics.Rect? = cachedRect

    private fun refreshRect(v: View) {
        try {
            if (v.width <= 0 || v.height <= 0) return
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            cachedRect = android.graphics.Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
        } catch (e: Exception) {
        }
    }

    /** 挪到棋盘下方空白处（一次性，用户之后还能自己拖） */
    /**
     * 挪到屏幕上方：结算页的「再来一局」在屏幕中下部，浮窗停在那里会正好压住它，
     * 一局打完就把面板收到上面去，让用户自己点。
     */
    fun moveToTop() {
        val r = root ?: return
        // 先收起：收起后的固定高度才放得进棋盘上沿以上那一条，
        // 展开着挪上去（206dp）底部会压到棋盘上沿以下。
        if (!collapsed) setCollapsed(true)
        r.post {
            try {
                val lp = r.layoutParams as? WindowManager.LayoutParams ?: return@post
                val dm = ctx.resources.displayMetrics
                lp.height = cardHCollapsed
                lp.y = (110 * dm.density).toInt()
                wm.updateViewLayout(r, lp)
                refreshRect(r)
            } catch (e: Exception) {
            }
        }
    }

    fun moveToBottom() {
        val r = root ?: return
        r.post {
            try {
                val lp = r.layoutParams as? WindowManager.LayoutParams ?: return@post
                val dm = ctx.resources.displayMetrics
                // 用固定估值而不是实测高度：挪的这一刻面板可能正收起着，实测只有标题那么高，
                // 于是算出来的位置偏低，展开后整排按钮被屏幕底边裁掉（实测踩过）。
                val h = if (collapsed) cardHCollapsed else cardHExpanded
                // 放在屏高 74% 处：棋盘下沿大约就在这里，再往下会被屏幕底边裁掉按钮。
                lp.y = (dm.heightPixels - h - (2 * dm.density).toInt()).coerceAtLeast(0)
                wm.updateViewLayout(r, lp)
                // 这是自动挪的临时位置，不写进 prefs，免得下次启动浮窗被裁在屏幕外
                refreshRect(r)
            } catch (e: Exception) {
            }
        }
    }


    fun hide() {
        EvalBus.listener = null
        scoreTv = null
        val r = root ?: return
        try { wm.removeView(r) } catch (e: Exception) {}
        root = null
        HintBus.listener = null
    }

    /** 展开/收起正文。收起后只剩标题和按钮，挡棋盘的面积最小 */
    fun setCollapsed(v: Boolean) {
        collapsed = v
        val r = root ?: return
        r.post {
            scroller?.visibility = if (v) View.GONE else View.VISIBLE
            toggle?.text = if (v) "展开" else "收起"
            prefs.edit().putBoolean("collapsed", v).apply()
            // 卡片高度跟着状态切（收起 106dp / 展开 206dp），内容长短不再影响它；
            // 顺带把 y 夹回屏幕内，免得展开后整排按钮掉到屏幕底边以下。
            try {
                val lp = r.layoutParams as? WindowManager.LayoutParams
                if (lp != null) {
                    val h = if (v) cardHCollapsed else cardHExpanded
                    val dm = ctx.resources.displayMetrics
                    lp.height = h
                    lp.y = lp.y.coerceIn(0, (dm.heightPixels - h).coerceAtLeast(0))
                    wm.updateViewLayout(r, lp)
                }
            } catch (e: Exception) {
            }
            refreshRect(r)
        }
    }

    /** 求招/读屏这类「马上要显示一大段」的动作：先展开，免得用户以为没反应 */
    fun expand() { if (collapsed) setCollapsed(false) }

    fun setText(main: String, detail: String = "") {
        title?.text = main
        if (detail.isNotEmpty()) body?.text = detail
    }
}

/** 有最大高度的 ScrollView：内容短就正常包裹，内容长就到上限后内部滚动 */
private class MaxScrollView(ctx: Context, private val maxH: Int) : android.widget.ScrollView(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (maxH > 0 && measuredHeight > maxH) {
            setMeasuredDimension(measuredWidth, maxH)
        }
    }
}
