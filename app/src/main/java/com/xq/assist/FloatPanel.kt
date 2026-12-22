package com.xq.assist

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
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

    private const val PREF = "float_panel"
    private const val KEY_HIDDEN = "userHidden"

    /**
     * 用户在主界面把浮窗关了。
     *
     * 开着的时候 pause() / resume() / forceShow() / 12 秒兜底看门狗**一律不再把它放回来** ——
     * 否则用户刚关掉，下一帧读屏的 resume() 就又把它弹出来，开关等于没有。
     */
    @Volatile var userHidden = false
        private set

    fun ensure(ctx: Context): Boolean {
        // JjVision 要先拿到 applicationContext 才能读 SharedPreferences("jj_vision") 里的四角。
        // 幂等，调多次无副作用；AutoReader.loadSkin 里也会调一次。
        try { JjVision.attach(ctx.applicationContext) } catch (t: Throwable) {
            LogFile.w("FloatPanel", "JjVision.attach 失败：$t")
        }
        // 2026-12-08 23:57 v14 真机实测：canDrawOverlays=false 时这里**静默** return，
        // 三例（phone1/6/7）全是 `浮窗=null`，翻遍 App 日志只有一行
        // `用户开关浮窗：显示=true（浮窗还没创建，可能没给悬浮窗权限）`，定位不到。
        if (!Settings.canDrawOverlays(ctx)) {
            LogFile.w("FloatPanel", "ensure 失败：canDrawOverlays=false（去 设置 → 应用 → 象棋助手 → 悬浮窗 打开）")
            return false
        }
        userHidden = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY_HIDDEN, false)
        if (p == null) p = FloatPanel(ctx.applicationContext).also {
            it.show()
            if (userHidden) it.setHidden(true)
        } else if (userHidden) {
            p?.setHidden(true)
        }
        return p != null
    }

    /** 主界面那个开关：显示/隐藏浮窗，并把选择记住。 */
    fun setUserVisible(ctx: Context, visible: Boolean) {
        userHidden = !visible
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean(KEY_HIDDEN, userHidden).commit()
        if (visible && p == null) ensure(ctx)
        p?.setHidden(userHidden)
        LogFile.w(
            "AutoTap",
            "用户开关浮窗：显示=" + visible + (if (p == null) "（浮窗还没创建，可能没给悬浮窗权限）" else "")
        )
    }
    fun setBgAlpha(ctx: Context, alpha: Float) {
        val a = alpha.coerceIn(0.35f, 1f)
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putFloat("bgAlpha", a).apply()
        p?.applyBgAlpha(a)
        LogFile.w("AutoTap", "浮窗背景不透明度：" + (a * 100).toInt() + "%")
    }

    /** 上一次识别到的棋盘范围（屏幕坐标），由 AutoReader 每次读盘成功后写入 */
    @Volatile var boardRect: android.graphics.Rect? = null

    private var hiddenForShot = false
    private var movedAway = false
    /** 上一帧 pause() 时浮窗确实压着棋盘，于是那一帧是把面板整个藏起来拍的。 */
    @Volatile var overlapping = false
        private set
    fun stillOverlapping(): Boolean = overlapping
    /** 保留字段但不再使用：自动挪动已整个删掉（见 pause()），留着免得改动拖动处理。 */
    @Volatile private var forceHideNext = false

    /** 读屏失败后调用。**现在是空操作** —— 以前会「下一帧无条件藏一次」，面板闪一下，
     *  而位置其实没变、遮挡关系也没变，闪了也白闪。遮挡判断改成每帧先刷新真实位置再比。 */
    fun hideNextShot() { }

    /** 上一帧抓屏时浮窗有没有被藏起来（诊断用：没藏的话「没找到棋盘」很可能是遮挡） */
    fun wasHiddenForShot(): Boolean = hiddenForShot

    /**
     * 抓屏前让路。**绝不挪动浮窗** —— 用户 16:20 明确要求「不要让他乱跑，用户自己会移动到
     * 不遮挡棋盘的地方」。以前 pause() 会自动把面板挪到棋盘上下方，副作用是识别一失败就
     * 换个地方，用户刚摆好的位置被顶掉（16:20 截图：用户放在右下角，被挪到了左上角）。
     *
     * 现在只做一件事：浮窗当前确实压着棋盘，就这一帧把它藏起来拍，finish() 里的 resume()
     * 会无条件放回来。**位置一像素都不动。**
     */
    fun pause() {
        val panel = p ?: return
        // 顶边一旦跑到底线以上（系统挪位 / 收展 / 夹取），先按回底线再量。
        panel.assertStrip()
        // 每帧先量真实位置再比：cachedRect 可能是上一次 setCollapsed / 拖动时留下的旧值。
        panel.refreshNow()
        val b = boardRect
        val r = panel.rect()
        // 逐帧取证：浮窗在「抓屏前」这一刻到底在哪。2026-12-08 真机实测 phone1 有一帧
        // 落盘成 [258,2133][1145,2406]，而 FloatPanel 的自动夹取/收展日志一条都没有 ——
        // 不把 pause() 和 finish() 两个时刻都打出来，就分不清是「真被挪了」还是
        // 「抓屏那几秒主线程卡住、cachedRect 是旧值」。
        LogFile.w("AutoTap", "抓屏前浮窗=${r?.toShortString() ?: "未知"} ${overlapInfo()}")
        val hit = b != null && r != null && android.graphics.Rect.intersects(r, b)
        overlapping = hit
        hiddenForShot = hit
        if (hiddenForShot) {
            LogFile.w(
                "AutoTap",
                "浮窗压着棋盘，本帧藏起来拍（位置不动）${overlapInfo()}"
            )
            panel.setHidden(true)
        }
    }

    fun resume() {
        // 无条件放回。原来门控在 hiddenForShot 上，但 forceHide()/forceShow() 那条路
        // （结算页检查、读屏失败后的无条件藏）根本不置这个标志 —— 一旦 forceShow() 没跑到，
        // 浮窗就永久不显示，而且后面每次 resume() 都被门控挡住、修不回来。
        // 13:56 实测：点「自动」后浮窗消失 + 读屏超时，就是这个。
        //
        // 注意：**不要**在这里把 hiddenForShot 复位成 false。pause() 每帧都会无条件重算它，
        // 而 TestBench 落盘的 `hiddenForShot` 是**读屏结束时**读的 —— 一复位这个字段就永远
        // 是 false，bench 的「3.2-A 读屏时不该藏浮窗」那条断言等于形同虚设。
        if (!userHidden) p?.setHidden(false)
    }

    /** 结算页检查这类「必须看清整屏」的截图：无条件藏起来（**不挪位置**） */
    fun moveToTop() { p?.setHidden(true) }

    fun forceHide() { p?.setHidden(true) }

    fun forceShow() { if (!userHidden) p?.setHidden(false) }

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
    /** 3.2-A 底部空白带的顶边（1145x2560 上 = 2284）。自动夹取绝不许把浮窗顶到它上面。 */
    private var stripTopPx = 0
    /** 屏幕高度（像素）。show() 里量一次，assertStrip() 自愈时要用。 */
    private var screenHPx = 0
    /** 屏幕 density。show() 里的 dp() 是局部函数，assertStrip() 用不到，这里存一份。 */
    private var densityF = 3f
    private fun dpOut(v: Int) = (v * densityF).toInt()
    /** 上一次「顶边越界自愈」的时间戳，防止在布局回调里来回抖。 */
    private var lastAssertMs = 0L
    /** 恒为 false：2026-12-08 用户拍板「拖完松手就夹回底部空白带」，所以不再给「用户拖过」任何豁免。 */
    private var draggedByUser = false
    /**
     * 我们自己每动一次窗口（updateViewLayout / addView / removeViewImmediate）就 +1。
     * 标题行的触摸处理用它判断「这次 MOVE 的 raw 坐标基准是不是已经变了」——变了就重新取基准，
     * 否则我们自己挪窗口产生的坐标漂移会被算成用户在拖（真机实测：单点按住 150ms 被算成 dy=-120px）。
     */
    private var layoutEpoch = 0

    /**
     * 手指此刻正按在标题行上（DOWN 已发生、UP 还没来）。
     *
     * 2026-12-08 用户实测「拖动浮窗很卡」之后加：`assertStrip()` 会在读屏开始时把越界的浮窗
     * 按回底线，如果这一刻用户正在拖，窗口会被我们从手指底下拽走 —— 所以拖动期间一律不夹，
     * 夹取只在松手（ACTION_UP）时做（用户 22:04 拍板的「松手就夹回底部空白带」）。
     */
    @Volatile
    private var dragging = false

    /** 上一次 `wm.updateViewLayout` 的时刻 —— 拖动时按 16ms 节流，别每个 MOVE 都打一次 binder。 */
    private var lastDragLayoutAt = 0L

    /** 上一次打「拖动中」轨迹日志的时刻 —— 120ms 一条，用来看拖动到底跟不跟手。 */
    private var lastDragLogAt = 0L

    private var btnAutoRefresh: (() -> Unit)? = null
    private var btnCalibRef: TextView? = null
    private var calibListener: (() -> Unit)? = null

    private val prefs = ctx.getSharedPreferences("float_panel", Context.MODE_PRIVATE)
    private val tf: Typeface? by lazy { ResourcesCompat.getFont(ctx, R.font.xq_sans) }

    /**
     * 屏幕真实尺寸（像素）。
     *
     * **不能用 `ctx.resources.displayMetrics`** —— 2026-12-08 实测踩过：
     * 无障碍服务的 Resources 报的是 **2560x1145**（横屏配置），而真实屏幕是 1145x2560。
     * 按它算出来的横条被摆到棋盘上沿：实测浮窗矩形 `[0,962][1982,1142]`，
     * 宽 1982 直接超出屏幕（截屏里横条确实从屏幕左边一路顶到右边、右边按钮被切掉）。
     * 旧代码按 dp 写尺寸、只用 dm 夹位置，所以这个坑一直没露头；3.2-A 改成按屏幕比例后立刻炸。
     *
     * 优先取 `Display.getRealMetrics()`（不带应用自己的旋转）；拿不到再退回
     * `resources.displayMetrics`，最后按「本应用恒为竖屏」把宽高摆正。
     */
    private fun screenMetrics(): android.util.DisplayMetrics {
        val out = android.util.DisplayMetrics()
        var ok = false
        try {
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(out)
            ok = out.widthPixels > 0 && out.heightPixels > 0
        } catch (e: Throwable) {
            ok = false
        }
        if (!ok) out.setTo(ctx.resources.displayMetrics)
        if (out.widthPixels > out.heightPixels) {
            val t = out.widthPixels
            out.widthPixels = out.heightPixels
            out.heightPixels = t
        }
        LogFile.w(
            "FloatPanel",
            "屏幕 ${out.widthPixels}x${out.heightPixels} density=${out.density}" +
                "（resources 原报 ${ctx.resources.displayMetrics.widthPixels}x" +
                "${ctx.resources.displayMetrics.heightPixels}）"
        )
        return out
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (root != null) return
        if (!Settings.canDrawOverlays(ctx)) return

        val dm = screenMetrics()
        val density = dm.density
        fun dp(v: Int) = (v * density).toInt()
        // 2026-12-08 用户拍板 3.2-A：浮窗改成「棋盘下方横条」，常驻屏幕底部空白带。
        // 实测 1145x2560 屏（7 张手机截图逐张量过）：
        //   棋盘外框 y687..1847（几乎满宽 x35..1111）
        //   下头像环 cy2113 / r87 → y2026..2200；左下角 ≡ 按钮 x35..155 / y2365..2465
        // ⇒ 可用带 = x ≥ 259（避开 ≡）、y ≥ 2284，按屏幕比例算。
        //
        // **按屏幕比例算，不按 dp**（2026-12-08 实测踩过）：这台模拟器 wm density=480 ⇒
        // density=3.0，dp(254)=762px / dp(78)=234px，比目标带小了一圈（实测浮窗矩形
        // [383,908][1145,1142] 正好是 762x234）。真机 density 又是另一个值，按 dp 写
        // 永远对不上；游戏界面本身是按屏幕铺满的，所以带的位置按比例走最稳。
        val stripLeft = (dm.widthPixels * 0.226f).toInt()          // 259 / 1145
        // 0.8922 而不是 0.892：2284/2560 = 0.8921875，0.892f 算出来是 2283.5 → toInt() 截成 2283，
        // 比拍板的「y ≥ 2284」低 1px。实测浮窗矩形顶边就是这个 2283（见 docs/HANDOVER.md 3.2）。
        val stripTop = (dm.heightPixels * 0.8922f).toInt()         // 2284 / 2560
        val cardW = (dm.widthPixels - stripLeft).coerceAtLeast(dp(180))
        // 横条高度：优先占满底部空白带；带子比 dp(78) 还矮（窄屏）时退回 dp(78) 保证内容放得下
        cardHExpanded = (dm.heightPixels - stripTop - dp(1)).coerceAtLeast(dp(60))
        stripTopPx = stripTop
        screenHPx = dm.heightPixels
        densityF = dm.density
        // 收起：去掉正文那行，只剩标题+评分+按钮
        cardHCollapsed = (cardHExpanded * 0.64f).toInt().coerceAtLeast(dp(46))

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                val bgA = prefs.getFloat("bgAlpha", 0.90f).coerceIn(0.35f, 1f)
                setColor(Color.argb((bgA * 255).toInt(), 0x18, 0x1A, 0x20))      // 半透明深色，可在主界面调不透明度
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
            textSize = 12f
            tf?.let { setTypeface(it, Typeface.BOLD) }
            text = "象棋助手"
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        // 常驻评分行：自动下棋每一步的引擎结果都会写进 EvalBus，这里跟着刷新。
        // 3.2-A 起跟标题并排放在第一行（横条只有 78dp 高，正文那行留给支招文字）。
        val sc = TextView(ctx).apply {
            setTextColor(Color.parseColor("#C8CCD0"))
            textSize = 11f
            tf?.let { setTypeface(it, Typeface.BOLD) }
            text = EvalBus.text
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(6), 0, dp(4), 0)
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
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
        // 显式的展开/收起按钮：拖动手柄和它都在标题行上，正文区域专门留给滑动
        val tog = TextView(ctx).apply {
            text = if (collapsed) "展开" else "收起"
            textSize = 10.5f
            tf?.let { setTypeface(it) }
            setTextColor(Color.parseColor("#9AA0A6"))
            setPadding(dp(6), dp(1), dp(0), dp(1))
            setOnClickListener { setCollapsed(!collapsed) }
        }
        val titleRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(t)
        titleRow.addView(sc)
        titleRow.addView(tog)
        toggle = tog
        val b = TextView(ctx).apply {
            setTextColor(Color.parseColor("#E8EAED"))
            textSize = 11f
            tf?.let { setTypeface(it) }
            setLineSpacing(0f, 1f)
            // 不再截断：正文放进 ScrollView，超长就上下滑（最多 28dp 高 = 两行）
            text = HintBus.text.ifEmpty { "等待读盘…" }
        }
        // 可滚动的正文：支招的主变有时很长，截断会看不全。
        // maxH=dp(32)：横条里正文只给两行（11sp × 2 ≈ 29dp），再长就在里面上下滑。
        val sv = MaxScrollView(ctx, dp(32)).apply {
            addView(b)
            isVerticalScrollBarEnabled = true
            visibility = if (collapsed) View.GONE else View.VISIBLE
            // 权重吃掉卡片剩下的高度：卡片固定高，正文再长也只在里面滚
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        card.addView(titleRow)
        card.addView(sv)
        title = t
        body = b
        scroller = sv

        // 一行小按钮：读屏 / 求招 / 思Ns / 自动 / 算分 —— 让「点开应用 → 浮窗出来 → 点自动」只用两次点击。
        // 3.2-A 起五个按钮挤在同一行（横条 253dp 宽，每个约 46dp）。
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, 0)
        }
        fun smallBtn(label: String, on: () -> Unit): TextView = TextView(ctx).apply {
            text = label
            textSize = 10.5f
            tf?.let { setTypeface(it, Typeface.BOLD) }
            setTextColor(Color.parseColor("#FFD54F"))
            gravity = Gravity.CENTER
            setPadding(dp(2), dp(3), dp(2), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(Color.parseColor("#2A2416"))
                setStroke(dp(1), Color.parseColor("#66FFD54F"))
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginEnd = dp(3) }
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
            AutoReader.readOnce { shot, detail ->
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
        // 「帮我下」：点一下 = 读当前真机盘面、算一手并替你落子；
        // 长按 = 纯支招，只把建议走法和评分写进浮窗正文，绝不点棋盘。
        val btnHint = smallBtn("帮我下") { expand(); Adviser.ask(ctx) }.apply {
            contentDescription = "点一下帮我下，长按只支招不出手"
            setOnLongClickListener {
                expand()
                Adviser.ask(ctx, place = false)
                true
            }
        }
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
        // 算分：只算「谁占优」，不出招、不点屏幕 —— 顶上那行常驻评分会被刷新，
        // 正文里给出最好的三步各自的分数。求招只给着法、不写评分，所以这两件事必须分开。
        // 3.2-A 起它并进同一行（原来独占第二行，横条里放不下两行按钮）。
        val btnScore = smallBtn("算分") {
            expand()
            val c = core.gc
            if (Scorer.running) { HintBus.plain("正在算分…"); return@smallBtn }
            HintBus.plain("正在读屏…")
            AutoReader.readOnce { shot, detail ->
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (shot == null) {
                        c.message = "免授权读屏失败：$detail"
                        HintBus.plain("读屏失败：$detail")
                    } else {
                        c.loadFen(shot.fen, shot.low)
                        // B 路线：engineFen 的走子方段固定填我方（shot.mySide = "red"/"black"），
                        // 所以红走 = mySide=="red"；mySide 为空时退回看 FEN 的走子方段。
                        val redToMove = when {
                            shot.mySide == "red" -> true
                            shot.mySide == "black" -> false
                            else -> shot.fen.endsWith(" w - - 0 1") || shot.fen.endsWith(" w")
                        }
                        Scorer.score(ctx, shot.fen, redToMove) { msg -> HintBus.plain(msg) }
                    }
                }
            }
        }
        row.addView(btnScore)
        // 标定：未标定 → 取 4 点；刚取完角 → 学开局底图（抓最近一帧）；已标定 → 菜单（学习/重新标定/清除）。
        val btnCalib = smallBtn(Calib.label()) {
            expand()
            Calib.onClick(ctx)
        }
        btnCalibRef = btnCalib
        val cl: () -> Unit = { btnCalibRef?.text = Calib.label() }
        calibListener = cl
        Calib.addListener(cl)
        row.addView(btnCalib)
        card.addView(row)

        // 3.2-A 默认贴屏幕底部空白带、右对齐（避开左下角 ≡ 按钮）。
        // 位置键 x3/y3：x/y 是竖卡时代的位置，x2/y2 是「屏幕尺寸算反了」那一版写进去的
        // （实测浮窗落在 [0,962]，正压棋盘），两版都作废。
        val initH = if (collapsed) cardHCollapsed else cardHExpanded
        val defX = (dm.widthPixels - cardW).coerceAtLeast(0)
        val defY = (dm.heightPixels - initH - dp(1)).coerceAtLeast(0)
        val lp = WindowManager.LayoutParams(
            cardW,
            initH,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            // 不带 FLAG_LAYOUT_NO_LIMITS：让系统把浮窗限制在屏幕内，
            // 否则恢复上次位置时会整排按钮掉到屏幕外（实测踩过）。
            //
            // 2026-12-08 20:40 真机实测（phone1 帧 1）必须加 FLAG_LAYOUT_IN_SCREEN：
            // 浮窗 lp.y 一直是 2284，可 `getLocationOnScreen` 实测顶边 2133、底边 2406
            // —— 差 151px。原因是窗口被布局在**内容框**里而不是整屏里：系统底部一旦出现
            // 约 151px 的东西（实测同一帧日志里有 `收到系统窗口事件 pkg=com.oplus.safecenter`
            // 的「保持开启」提示 / 导航条），内容框就从 2560 缩到约 2409，y=2284+273=2557
            // 超出内容框，于是被系统往上夹到 2136 —— 正好压住下头像环（y2031..2205）和
            // 下计时牌（y2121..2276），那一帧环读成 0、轮次判反。
            // 而 `wm.updateViewLayout(card, lp)` 用同样的 lp.y **挪不回来**（下一行日志仍是 2133），
            // assertStrip() 只能干瞪眼。加了 IN_SCREEN 之后坐标按整屏算，lp.y 就是屏幕绝对 y。
            // 2026-12-09 10:03 真机 v18 实测：只带 IN_SCREEN 时 ColorOS 仍按内容框夹取
            // （手势条 154px inset，内容框底边 2406），`2284 + 174 = 2458 > 2406` 于是窗口
            // 被顶到 2232，七个用例全挂在「浮窗顶边 y=2232 < 2276」。
            // 加 NO_LIMITS 让窗口按整屏坐标摆；越界由 clampToScreen / assertStrip 自己夹，
            // 不会像早年那样整排按钮掉到屏幕外。
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // 存下来的位置只在「整个窗口都还在屏幕里」时才沿用；换过屏幕尺寸 / 存了脏值就回默认。
            // 位置键升到 x5/y5：x/y 是竖卡时代的位置，x2/y2 是「屏幕尺寸算反了」那一版写进去的
            // （实测浮窗落在 [0,962]，正压棋盘），x3/y3 是 3.2-A 第一版写进去的 —— 那一版默认贴到
            // y=2270，比下计时牌底边（实测 y2275）高 5px，正压牌底；x4/y4 + dragged4 是被
            // **我们自己注入的手势**写坏的（实测 (258,834) 以及 (155,2164)）。旧存档一律作废。
            val sx = prefs.getInt("x5", defX)
            val sy = prefs.getInt("y5", defY)
            val fits = sx >= 0 && sy >= 0 &&
                sx + cardW <= dm.widthPixels && sy + initH <= dm.heightPixels
            // 存档位置必须落在底部空白带里才沿用（2026-12-08 用户拍板：拖完松手就夹回底部空白带）。
            // 早先有一版是「用户亲手拖过（dragged5=true）就认」，结果浮窗一旦被拖进下计时牌那一栏，
            // assertStrip() 就永久失效、每帧读屏都得藏窗 —— 3.2-A 直接废掉。现在一律夹回。
            val sane = fits && sy >= stripTop - 1
            x = if (sane) sx else defX
            y = if (sane) sy else defY
            // 2026-12-08 用户拍板：浮窗常驻底部空白带，拖上去松手就夹回来。
            // 所以「用户拖过」不再给任何豁免 —— 留着一个恒为 false 的字段只是为了日志好读。
            draggedByUser = false
            LogFile.w(
                "FloatPanel",
                "横条 ${cardW}x$initH 屏 ${dm.widthPixels}x${dm.heightPixels} " +
                    "位置=($x,$y) 默认=($defX,$defY) 存档=($sx,$sy) 沿用=$sane 底线=$stripTop"
            )
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        /** 本次按压里收到过几次 MOVE、第一次 DOWN 是什么时候 —— 用来区分真人拖动和注入的手势。 */
        var moveCount = 0
        var downAt = 0L
        /** 这次按压是不是从本 view 的 ACTION_DOWN 开始的（注入/残留事件不算）。 */
        var downSeen = false
        /** DOWN 那一刻的 layoutEpoch；变了说明我们自己挪过窗口，raw 坐标基准已经不准。 */
        var epochAtDown = 0
        titleRow.setOnTouchListener { _, e ->
            // 我们自己正在注入手势（点 ColorOS 提示、落子 tap）时，标题行一律不收触摸。
            // 真机实测：注入的手势落在标题行上会被当成拖动/收展，把浮窗拖进下计时牌那一栏。
            if (AutoTapService.gestureUntilMs > System.currentTimeMillis()) {
                downSeen = false
                return@setOnTouchListener false
            }
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = lp.x; startY = lp.y
                    moved = false
                    moveCount = 0
                    downAt = System.currentTimeMillis()
                    epochAtDown = layoutEpoch
                    downSeen = true
                    dragging = true
                    lastDragLayoutAt = 0L
                    // 必须消费 DOWN，否则收不到后续 MOVE/UP，拖不动
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!downSeen) return@setOnTouchListener false
                    if (layoutEpoch != epochAtDown) {
                        // 我们自己在这期间挪过窗口（收展 / 顶边越界自愈 / 自动夹取），
                        // 同一个物理触点的 raw 坐标基准已经变了 —— 重新取基准，从头计数。
                        downX = e.rawX; downY = e.rawY
                        startX = lp.x; startY = lp.y
                        moveCount = 0
                        moved = false
                        downAt = System.currentTimeMillis()
                        epochAtDown = layoutEpoch
                        return@setOnTouchListener true
                    }
                    // 横条很宽（253dp），拖动时整条夹在屏幕内，不做「留 60dp 在屏内」的半截拖法
                    val minVisible = dp(60)
                    val dx = (e.rawX - downX).toInt()
                    val dy = (e.rawY - downY).toInt()
                    moveCount++
                    // **必须是真人拖**才算数。2026-12-08 21:15 真机实测：我们自己注入的手势
                    // 落在浮窗标题行上，两个手势叠在一起就被当成一次拖动，把存档写成
                    // `x4/y4 = (258,834)` —— 浮窗从此常驻棋盘正中，读屏全废（那一轮 0/6 帧）。
                    // 注入手势只有 0~2 个 MOVE、整个过程不到 100ms；真人拖动 MOVE 是一串、
                    // 跨度通常 300ms 以上。阈值取 ≥6 MOVE + ≥250ms（实测注入是 3~6 MOVE / 127~175ms，
                    // 所以 3/120 那档挡不住）。
                    if (!moved &&
                        moveCount >= 6 &&
                        System.currentTimeMillis() - downAt >= 250L &&
                        (kotlin.math.abs(dx) > dp(6) || kotlin.math.abs(dy) > dp(6))
                    ) {
                        moved = true
                        LogFile.w("FloatPanel", "判定为真人拖动 MOVE=$moveCount 跨度=${System.currentTimeMillis() - downAt}ms")
                    }
                    if (moved) {
                        lp.x = (startX + dx).coerceIn(0, (dm.widthPixels - cardW).coerceAtLeast(0))
                        lp.y = (startY + dy).coerceIn(0, (dm.heightPixels - minVisible).coerceAtLeast(0))
                        // 2026-12-08 用户实测「拖动浮窗很卡」的根因就在下面这行：
                        // 拖动自己 `updateViewLayout` 之后 `layoutEpoch++`，下一个 MOVE 一看
                        // `layoutEpoch != epochAtDown` 就判定「基准变了」，重新取基准并把
                        // `moveCount` / `moved` 清零 —— 于是**每挪一次就自断一次**，一串 MOVE 里
                        // 只有 1/8 真正挪了窗口，浮窗一顿一顿地跳。
                        // 修法：拖动自己挪的窗口不算「基准变了」，把 `epochAtDown` 跟着一起 bump。
                        // （收展 / 顶边越界自愈 / 自动夹取这些**外部**挪动仍然会 bump 而不跟，
                        //   重新取基准的逻辑对它们照旧生效。）
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastDragLayoutAt >= 16L) {
                            try {
                                wm.updateViewLayout(card, lp)
                                layoutEpoch++
                                epochAtDown = layoutEpoch
                                lastDragLayoutAt = nowMs
                            } catch (ex: Exception) {}
                        }
                        if (nowMs - lastDragLogAt >= 120L) {
                            lastDragLogAt = nowMs
                            LogFile.w(
                                "FloatPanel",
                                "拖动中 x=${lp.x} y=${lp.y} MOVE=$moveCount 距DOWN=${nowMs - downAt}ms"
                            )
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!downSeen) return@setOnTouchListener false
                    downSeen = false
                    dragging = false
                    if (!moved) {
                        // 点标题 = 收起/展开（和右边的「收起/展开」等价）
                        setCollapsed(!collapsed)
                    } else {
                        snap(lp, card, dm.widthPixels, dm.heightPixels, cardW)
                        // 2026-12-08 用户拍板：松手就夹回底部空白带（3.2-A 常驻 y≥2284）。
                        // 拖动过程中不夹（跟手），松手才夹 —— x 方向仍然完全自由。
                        if (stripTopPx > 0) lp.y = lp.y.coerceAtLeast(stripTopPx)
                        try { wm.updateViewLayout(card, lp); layoutEpoch++ } catch (ex: Exception) {}
                        prefs.edit().putInt("x5", lp.x).putInt("y5", lp.y).apply()
                        refreshRect(card)
                        // 用户自己把浮窗拖动过了：解除「已经让过路」的标记，
                        // 下次读盘会重新判断，否则它会一直压着棋盘闪。
                        FloatHost.notifyUserMoved()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    // 必须复位，否则一次被系统取消的按压会让 dragging 永久为真，
                    // assertStrip() 从此再也不夹浮窗（3.2-A 就废了）。
                    downSeen = false
                    dragging = false
                    moved = false
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(card, lp)
            card.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> refreshRect(v) }
            // 布局完成后夹一次：恢复的位置如果会让底部按钮出屏，就往上推。
            // 横条贴屏幕底边，余量只留 1dp（多留会顶到下计时牌 y2216 起）。
            card.post {
                refreshRect(card)
                // 3.2-A：自动夹取**绝不许把浮窗顶到下计时牌 / 下头像环上**。
                // 2026-12-08 真机 --panel on 实测（phone2）：浮窗某一帧被顶到 [258,2133][1145,2406]，
                // 正好压住下头像环（y2026..2200）和下计时牌（y2119..2275）——那一帧 ringLower 直接读成 0、
                // 盘面下半 4 行读成空、轮次从「我方」翻成「对手」。
                // 底边放不下就**缩高度**，不挪位置：横条顶边必须留在 stripTopPx 以下。
                val maxTop = dm.heightPixels - card.height - dp(1)
                if (card.height > 0 && lp.y > maxTop) {
                    val floor = stripTopPx
                    lp.y = maxTop.coerceAtLeast(floor)
                    val room = dm.heightPixels - floor - dp(1)
                    if (lp.height > room) lp.height = room.coerceAtLeast(dp(60))
                    try { wm.updateViewLayout(card, lp); layoutEpoch++ } catch (e: Exception) {}
                    LogFile.w(
                        "FloatPanel",
                        "自动夹取 顶=${lp.y} 高=${lp.height} cardH=${card.height} " +
                            "maxTop=$maxTop floor=$floor 屏=${dm.widthPixels}x${dm.heightPixels}"
                    )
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

    /** 松手夹回屏内：横条很宽，不再做「靠左贴左 / 靠右贴右」的吸附（那样会把整条甩到边上）。
     *  **不避让棋盘** —— 位置由用户自己决定（16:20 需求），压着棋盘时读屏那一帧会藏起来拍。 */
    private fun snap(
        lp: WindowManager.LayoutParams,
        v: View,
        screenW: Int,
        screenH: Int,
        fallbackW: Int
    ) {
        val w = v.width.takeIf { it > 0 } ?: fallbackW
        lp.x = lp.x.coerceIn(0, (screenW - w).coerceAtLeast(0))
        val h = if (collapsed) cardHCollapsed else cardHExpanded
        lp.y = lp.y.coerceIn(0, (screenH - h).coerceAtLeast(0))
    }

    /** 藏浮窗的兜底看门狗：12 秒后无论如何放回来（见 setHidden） */
    private val showWatchdog = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var hiddenSince = 0L

    /** 抓屏前把卡片藏起来，免得浮窗挡住棋盘被一起拍进去 */
    fun setHidden(hidden: Boolean) {
        val r = root ?: return
        // 藏起来的同时把窗口设成不可触摸：否则我们自己注入的手势（点 ColorOS 提示的
        // dispatchTap、AutoPlayer 的落子 tap）会落在浮窗标题行上，被当成用户拖动。
        // 2026-12-08 21:15 真机实测存档被写成 `x4/y4=(258,834)`，浮窗从此常驻棋盘正中。
        runCatching {
            val lp = r.layoutParams as? WindowManager.LayoutParams ?: return@runCatching
            val has = (lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0
            if (hidden != has) {
                lp.flags = if (hidden) lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                else lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                wm.updateViewLayout(r, lp)
                layoutEpoch++
            }
        }
        val want = if (hidden) View.INVISIBLE else View.VISIBLE
        if (r.visibility == want) {
            // 状态已经对了就别再打日志/排看门狗（resume() 现在每帧都无条件调一次）
            if (!hidden) { hiddenSince = 0L; showWatchdog.removeCallbacksAndMessages(null) }
            return
        }
        if (hidden) {
            // 兜底：藏起来之后 12 秒无论如何放回来。恢复原本只挂在 finish() 上，
            // 抓屏回调永远不来（ColorOS 的 takeScreenshot 会永久阻塞）或 forceShow() 没跑到，
            // 浮窗就一直不显示 —— 13:56 实测「点自动后浮窗消失 + 读屏超时」就是这个。
            hiddenSince = System.currentTimeMillis()
            showWatchdog.removeCallbacksAndMessages(null)
            showWatchdog.postDelayed({
                // 用户自己关掉浮窗时不能兜底放回来，否则开关等于没有。
                if (hiddenSince > 0L && !FloatHost.userHidden) {
                    LogFile.w("AutoTap", "浮窗已藏 ${System.currentTimeMillis() - hiddenSince}ms 仍未被放回，兜底强制显示")
                    hiddenSince = 0L
                    try { r.visibility = View.VISIBLE } catch (e: Exception) { }
                }
            }, 12000L)
        } else {
            hiddenSince = 0L
            showWatchdog.removeCallbacksAndMessages(null)
        }
        val apply = {
            try {
                r.visibility = want
                LogFile.w("AutoTap", "浮窗可见=${!hidden}")
            } catch (e: Exception) {
            }
        }
        // 已经在主线程就**立刻**改。原来一律 r.post，pause() 本身跑在主线程，
        // post 会排到下一轮主循环；主线程一忙，120ms 后的抓屏就把还没藏好的浮窗拍进了棋盘。
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) apply() else r.post { apply() }
    }

    /** 浮窗当前在屏幕上的真实范围（不含状态栏偏移误差：用 getLocationOnScreen 现算） */
    fun rect(): android.graphics.Rect? = cachedRect

    private fun refreshRect(v: View) {
        try {
            if (v.width <= 0 || v.height <= 0) return
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            // 刚 addView 回来、还没布局的 view 会被量成 (0,0)。3.2-A 的浮窗永远在 y>=stripTop，
            // 所以 (0,0) 一定是「还没布局」而不是真实位置 —— 别用它覆盖 cachedRect，
            // 否则 pause() 会拿 [0,0][w,h] 去比 boardRect 判成「不相交」，把压着棋盘的
            // 浮窗拍进识别（v11 phone1 帧1 就栽在这）。改为挂一个 post，等布局完再量。
            if (loc[0] == 0 && loc[1] == 0 && cachedRect != null) {
                v.post { try { refreshRect(v) } catch (e: Exception) {} }
                return
            }
            cachedRect = android.graphics.Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
        } catch (e: Exception) {
        }
    }

    /** 挪到棋盘下方空白处（一次性，用户之后还能自己拖） */
    /**
     * 挪到屏幕上方：结算页的「再来一局」在屏幕中下部，浮窗停在那里会正好压住它，
     * 一局打完就把面板收到上面去，让用户自己点。
     */
    /** 立刻重量一次真实位置。pause() 每帧调用 —— cachedRect 可能是上一次 setCollapsed /
     *  拖动时留下的旧值，靠它判断「压没压棋盘」会漏。必须在主线程调用。 */
    fun refreshNow() { root?.let { refreshRect(it) } }

    /**
     * 顶边越界自愈 —— 每帧 pause() 调一次。
     *
     * 2026-12-08 真机实测（phone1 帧 1）：浮窗某一帧报在 [258,2133][1145,2406]，压住下头像环
     * （y2031..2205）和下计时牌（y2121..2276），那一帧环读成 0、轮次判反；而 FloatPanel 自己的
     * 「自动夹取 / 收展」日志一条都没有 —— 说明**不是我们改的**，是系统把 overlay 窗口挪了位
     * （同一帧日志里有 `收到系统窗口事件 pkg=com.oplus.safecenter`，ColorOS 弹了「保持开启」提示）。
     * 所以不能只在 show()/setCollapsed() 里夹，得每帧量一次、越界就按回底线。
     * 2026-12-08 用户拍板：用户自己把浮窗拖上去也一样夹回（3.2-A 常驻 y≥2284），不再有豁免。
     */
    fun assertStrip() {
        val r = root ?: return
        if (stripTopPx <= 0 || screenHPx <= 0) return
        // 手指正按在标题行上：别把窗口从用户手指底下拽走。夹取只在松手时做。
        if (dragging) return
        val now = System.currentTimeMillis()
        if (now - lastAssertMs < 800L) return
        val lp = r.layoutParams as? WindowManager.LayoutParams ?: return
        val loc = IntArray(2)
        try { r.getLocationOnScreen(loc) } catch (e: Exception) { return }
        if (loc[1] >= stripTopPx) return
        lastAssertMs = now
        val old = lp.y
        val measured = loc[1]
        if (old >= stripTopPx) {
            // lp.y 已经是底线了却还实测越界 ⇒ **系统把 overlay 顶进了内容框**，挪不回来。
            // 真机实测（2026-12-08 v11 phone1 帧1）：`lp.y=2383 高=174 底线=2284`，
            // 实测顶边 2232 —— 差 151px，正是 ColorOS 弹「保持开启」提示时底部被占掉的那一条
            // （`dumpsys window displays` 里 `app=1145x2560`，但提示一弹出来内容框底边就缩到 2409，
            //  窗口底边 2557 > 2409 被系统夹到 2409-174=2235）。
            // **这里原来做的是摘挂重建，实测无效**（重建完还是 2232），而且更糟：刚 `addView`
            // 回来的 view 还没布局，`refreshRect` 把它量成 `[0,0][887,174]`，`pause()` 拿这个
            // 矩形去比 boardRect 判成「不相交」⇒ 不藏浮窗 ⇒ 压着棋盘的那一帧被拍进识别，
            // 环下读成 0、轮次判反（v11 phone1 帧1 的 `遮=[258,2232][1145,2406] cov下=28%` 就是它）。
            // 所以现在**不重建**，只把实测位置写进 cachedRect，让 pause() 判 hitBand 成立、
            // 这一帧老老实实把浮窗藏起来拍 —— 宁可少一帧，也不出一个错的轮次。
            // 2026-12-09 10:03：原来这一支只打日志就放弃，于是每一帧都压住下计时牌。
            // 改成按**实测差值**修正：差多少就往回挪多少，最多试 3 次；
            // 还装不下（内容框本身就不够高）就把高度缩到「实测底边 - 底线」。
            var y = old
            var cur = measured
            var ok = false
            for (i in 0 until 3) {
                y += (stripTopPx - cur)
                if (y + lp.height > screenHPx) y = screenHPx - lp.height
                lp.y = y
                try { wm.updateViewLayout(r, lp); layoutEpoch++ } catch (e: Exception) { break }
                try { r.getLocationOnScreen(loc) } catch (e: Exception) { break }
                cur = loc[1]
                if (cur >= stripTopPx) { ok = true; break }
            }
            if (!ok) {
                val room = cur + lp.height - stripTopPx
                if (room in 1 until lp.height) {
                    lp.height = room.coerceAtLeast(dpOut(60))
                    lp.y = stripTopPx
                    try { wm.updateViewLayout(r, lp); layoutEpoch++ } catch (e: Exception) {}
                    try { r.getLocationOnScreen(loc) } catch (e: Exception) {}
                    cur = loc[1]
                }
            }
            LogFile.w(
                "FloatPanel",
                "顶边越界修正（系统顶的）实测顶=$measured lp.y=$old → ${lp.y} 高=${lp.height} 修正后实测顶=$cur 底线=$stripTopPx 到位=$ok"
            )
        } else {
            lp.y = stripTopPx
            val room = screenHPx - stripTopPx - dpOut(1)
            if (lp.height > room) lp.height = room.coerceAtLeast(dpOut(60))
            try { wm.updateViewLayout(r, lp); layoutEpoch++ } catch (e: Exception) {}
            LogFile.w(
                "FloatPanel",
                "顶边越界自愈 实测顶=$measured lp.y=$old → ${lp.y} 高=${lp.height} 底线=$stripTopPx"
            )
        }
        refreshRect(r)
    }


    fun hide() {
        calibListener?.let { Calib.removeListener(it) }
        calibListener = null
        btnCalibRef = null
        EvalBus.listener = null
        scoreTv = null
        val r = root ?: return
        try { wm.removeView(r) } catch (e: Exception) {}
        root = null
        HintBus.listener = null
    }

    /** 主界面滑杆实时调浮窗卡片背景不透明度；按钮、文字和边框保持清晰。 */
    fun applyBgAlpha(alpha: Float) {
        val a = alpha.coerceIn(0.35f, 1f)
        val r = root ?: return
        val bg = r.background as? GradientDrawable ?: return
        bg.setColor(Color.argb((a * 255).toInt(), 0x18, 0x1A, 0x20))
        bg.setStroke(dpOut(1), Color.parseColor("#33FFFFFF"))
        r.invalidate()
    }

    /** 展开/收起正文。收起后去掉正文那行（50dp），只剩标题+评分+按钮，挡棋盘的面积最小。
     *  3.2-A 起横条**保持底边不动**、向上长/缩：贴屏幕底时不会因为收起就浮到半空，
     *  被拖到别处时也只会往上长，不会往下顶到下计时牌。 */
    fun setCollapsed(v: Boolean) {
        collapsed = v
        val r = root ?: return
        r.post {
            scroller?.visibility = if (v) View.GONE else View.VISIBLE
            toggle?.text = if (v) "展开" else "收起"
            prefs.edit().putBoolean("collapsed", v).apply()
            try {
                val lp = r.layoutParams as? WindowManager.LayoutParams
                if (lp != null) {
                    val h = if (v) cardHCollapsed else cardHExpanded
                    val dm = screenMetrics()
                    // 底边用**实测高度**算，不能用 lp.height：lp.height 在上一次
                    // updateViewLayout 生效前是旧值，拿它算 bottom 会把底边算低，
                    // 展开时 lp.y = bottom - h 就一路往上漂（实测漂到 2133，压住下头像环和下牌）。
                    val curH = if (r.height > 0) r.height else lp.height
                    val bottom = lp.y + curH          // 先记下原来的底边
                    lp.height = h
                    var ny = (bottom - h).coerceIn(0, (dm.heightPixels - h).coerceAtLeast(0))
                    // 3.2-A 的底线：顶边不许越过底部空白带（2026-12-08 用户拍板，拖上去也夹回）。
                    if (stripTopPx > 0) ny = ny.coerceAtLeast(stripTopPx)
                    lp.y = ny
                    // 不再避让棋盘：展开长出来的那截要是压到棋盘，读屏那一帧会把它藏起来拍。
                    // 以前这里会 clampAwayFromBoard() 自动挪走，用户摆好的位置被顶掉（16:20 需求）。
                    wm.updateViewLayout(r, lp)
                    layoutEpoch++
                    LogFile.w(
                        "FloatPanel",
                        "收展 v=$v 顶=${lp.y} 高=${lp.height} 原高=$curH 底=$bottom " +
                            "拖过=$draggedByUser 底线=$stripTopPx"
                    )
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

/**
 * 棋盘标定（B 路线 · JjVision）。
 *
 * 流程分两段：
 *   1) 取 4 点：全屏透明覆盖层，依次点屏幕上的 左上 → 右上 → 右下 → 左下 四个棋盘角。
 *      坐标直接用 MotionEvent.rawX/rawY（屏幕物理像素，与截图/手势同一坐标系，**不用换算**）；
 *      点完调 JjVision.setCorners(...)（落盘由 JjVision 负责）并在 float_panel 里记
 *      jjLearnPending=true，提示「请把棋盘摆成开局后再点「标定」」。
 *   2) 学开局：再点一次「标定」→ 抓一帧（AutoReader.grabBitmap）→ JjVision.learnFrom(px,w,h)，
 *      校验 ok（偏差 ≤8 格，说明这一帧确实是开局）就清掉 pending，否则提示摆成开局再试。
 *   3) 已学完后再点「标定」→ 菜单：学习开局 / 重新标定 / 清除标定 / 取消。
 */
object Calib {
    private const val TAG = "Calib"
    private const val PREF = "float_panel"
    private const val KEY_PENDING = "jjLearnPending"

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var overlay: View? = null
    private var owm: WindowManager? = null
    @Volatile private var learning = false

    fun addListener(l: () -> Unit) { listeners.addIfAbsent(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun notifyChanged() {
        for (l in listeners) {
            try { l() } catch (t: Throwable) { }
        }
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    fun isPending(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_PENDING, false)
    private fun setPending(ctx: Context, v: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_PENDING, v).commit()
    }

    /** 浮窗按钮上的短标签 */
    fun label(): String = if (JjVision.hasCorners()) "标定✓" else "标定"

    /** 状态文字：未标定 / 已标定（待学开局）/ 已标定 */
    fun status(ctx: Context): String = when {
        !JjVision.hasCorners() -> "未标定"
        isPending(ctx) -> "已标定（待学开局）"
        else -> "已标定"
    }

    /** 正在取点 / 学开局（防止重复点） */
    fun busy(): Boolean = overlay != null || learning

    /**
     * 标定入口：未标定 → 取 4 点；刚取完角 → 抓帧学开局；已标定 → 菜单。
     * 浮窗按钮和主界面按钮都走这里。
     */
    fun onClick(ctx: Context) {
        val c = ctx.applicationContext
        if (overlay != null || learning) return
        when {
            !JjVision.hasCorners() -> autoCalibrate(c, true)
            else -> showMenu(c)
        }
    }

    /**
     * 全自动定位棋盘：抓一帧 → JjVision.autoCalibrate（识别 9×10 网格，直接落盘四角）→ 进入「待学开局」。
     * fallbackPick=true 时失败自动退回手动点四角；菜单里重找时传 false，失败只提示。
     */
    fun autoCalibrate(ctx: Context, fallbackPick: Boolean) {
        val c = ctx.applicationContext
        if (learning) return
        val ok = canOverlay(c)
        if (!ok && !fallbackPick) {
            Toast.makeText(c, "请先给「显示在其他应用上层」权限", Toast.LENGTH_LONG).show()
            return
        }
        learning = true
        HintBus.plain("正在自动定位棋盘…")
        FloatHost.forceHide()
        AutoReader.grabBitmapEx { bmp, why ->
            if (bmp == null) {
                main.post {
                    learning = false
                    FloatHost.resume()
                    notifyChanged()
                    if (why == "无障碍服务未连接") {
                        // 无障碍掉线时抓不了帧，退回手动点四角也没意义（学开局同样要抓帧）
                        val msg = "取帧失败：无障碍服务未连接。请到系统设置 → 无障碍 → 已安装的服务 → 象棋助手 重新开启后再点「标定」"
                        HintBus.plain(msg)
                        Toast.makeText(c, "无障碍服务未连接，先重新开启无障碍", Toast.LENGTH_LONG).show()
                        return@post
                    }
                    HintBus.plain("取帧失败（$why）：请确认屏幕常亮，再试一次")
                    Toast.makeText(c, "取帧失败（$why），请稍后再点「标定」", Toast.LENGTH_LONG).show()
                    if (fallbackPick) startPick(c)
                }
                return@grabBitmapEx
            }
            Thread {
                var good = false
                var msg = "自动定位失败"
                try {
                    val w = bmp.width
                    val h = bmp.height
                    val px = IntArray(w * h)
                    bmp.getPixels(px, 0, w, 0, 0, w, h)
                    try { bmp.recycle() } catch (t: Throwable) { }
                    val r = JjVision.autoCalibrate(px, w, h)
                    good = r.ok
                    val reason = r.reason
                    val gridMiss = !good && (
                        reason.contains("列晶格") || reason.contains("行晶格") ||
                            reason.contains("缺口") || reason.contains("横线峰")
                        )
                    if (gridMiss) saveFailFrame(c, px, w, h, "auto")
                    msg = if (good) {
                        "已自动定位棋盘（格距 ${"%.1f".format(r.dx)}×${"%.1f".format(r.dy)}px）。再把棋盘摆成开局，点「标定」→「学习开局（当前帧）」即可学开局底图（已有本机模板可不学，直接开「自动」）"
                    } else if (gridMiss) {
                        "自动定位失败：当前画面里没找到棋盘（$reason）：屏幕上多半不是棋局画面（大厅/结算/弹层），或棋盘被挡住、变暗了。请先进入能看到完整棋盘的棋局再点「标定」"
                    } else {
                        "自动定位失败（$reason）" + if (fallbackPick) "，改手动点四角" else "：请让棋盘完整可见再试"
                    }
                    LogFile.w(
                        TAG,
                        "autoCalibrate ok=${r.ok} reason=${r.reason} x0=${r.x0} dx=${r.dx} y0=${r.y0} dy=${r.dy} col=${r.colHits} row=${r.rowHits}" +
                            if (gridMiss) " failFrame=已存" else ""
                    )
                } catch (t: Throwable) {
                    msg = "自动定位异常：${t.message}"
                    LogFile.w(TAG, "autoCalibrate 异常：$t")
                }
                val goodFinal = good
                main.post {
                    learning = false
                    FloatHost.resume()
                    if (goodFinal) setPending(c, true)
                    HintBus.plain(msg)
                    Toast.makeText(c, msg, Toast.LENGTH_LONG).show()
                    notifyChanged()
                    if (!goodFinal && fallbackPick) startPick(c)
                }
            }.apply { name = "xq-calib-auto"; isDaemon = true }.start()
            Unit
        }
    }

    /** 自动定位没找到棋盘时把那一帧存下来（应用目录 fail-frames/，只留最近 6 张），下次能直接看清当时屏幕上是什么。 */
    private fun saveFailFrame(c: Context, px: IntArray, w: Int, h: Int, tag: String) {
        try {
            val base = c.getExternalFilesDir(null) ?: c.filesDir
            val dir = java.io.File(base, "fail-frames").apply { mkdirs() }
            val stamp = java.text.SimpleDateFormat("MMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
            val f = java.io.File(dir, "calib-$tag-$stamp.png")
            val bmp = android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888)
            java.io.FileOutputStream(f).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            try { bmp.recycle() } catch (_: Throwable) { }
            val olds = dir.listFiles { x -> x.isFile && x.name.startsWith("calib-") }
                ?.sortedByDescending { it.lastModified() } ?: emptyList()
            for (i in 6 until olds.size) olds[i].delete()
            LogFile.w(TAG, "失败帧已存 ${f.absolutePath}")
        } catch (t: Throwable) {
            LogFile.w(TAG, "失败帧保存失败：$t")
        }
    }

    private fun canOverlay(c: Context): Boolean = Settings.canDrawOverlays(c)

    private fun addOverlay(ctx: Context, v: View): Boolean {
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        removeOverlay()
        return try {
            wm.addView(v, lp)
            overlay = v
            owm = wm
            true
        } catch (t: Throwable) {
            LogFile.w(TAG, "标定层 addView 失败：$t")
            Toast.makeText(ctx, "打开标定层失败：${t.message}", Toast.LENGTH_LONG).show()
            false
        }
    }

    fun removeOverlay() {
        val v = overlay
        overlay = null
        val w = owm
        owm = null
        if (v != null && w != null) {
            try { w.removeViewImmediate(v) } catch (t: Throwable) {
                try { w.removeView(v) } catch (t2: Throwable) { }
            }
        }
    }

    // ---------------------------------------------------------------- 取 4 点

    fun startPick(ctx: Context) {
        val c = ctx.applicationContext
        if (!canOverlay(c)) {
            Toast.makeText(c, "请先给「显示在其他应用上层」权限", Toast.LENGTH_LONG).show()
            return
        }
        val d = c.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val names = arrayOf("左上", "右上", "右下", "左下")
        val pick = PickView(c)
        val hint = TextView(c).apply {
            text = "点棋盘${names[0]}角  1/4"
            textSize = 17f
            setTextColor(Color.parseColor("#FFFFD54F"))
            setTypeface(typeface, Typeface.BOLD)
        }
        val sub = TextView(c).apply {
            text = "依次点棋盘四角：①左上 → ②右上 → ③右下 → ④左下（当前：${status(c)}）"
            textSize = 12f
            setTextColor(Color.parseColor("#FFC8CCD0"))
            setPadding(0, dp(4), 0, 0)
        }
        val cancel = TextView(c).apply {
            text = "取消"
            textSize = 13f
            setTextColor(Color.parseColor("#FFFFD54F"))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor("#2A2416"))
                setStroke(dp(1), Color.parseColor("#66FFD54F"))
            }
            setOnClickListener { removeOverlay(); notifyChanged() }
        }
        val barRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(sub, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(cancel, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) })
        }
        val bar = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#E6101216"))
            setPadding(dp(16), dp(12), dp(16), dp(10))
            isClickable = true
            addView(hint)
            addView(barRow)
        }
        pick.hint = { n -> hint.text = if (n < 4) "点棋盘${names[n]}角  ${n + 1}/4" else "已取满 4 点" }
        pick.done = { a -> onPicked(c, a) }
        pick.validate = { a -> quadProblem(a, d) }
        val root = FrameLayout(c).apply {
            addView(pick, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            ))
            addView(bar, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ))
        }
        if (addOverlay(c, root)) LogFile.w(TAG, "进入取点层：${status(c)}")
    }

    /** 手动四角自检：返回 null 表示通过；否则返回给用户看的原因（不让明显点错/顺序反了的四点落盘）。 */
    private fun quadProblem(a: FloatArray, d: Float): String? {
        val tlx = a[0]; val tly = a[1]; val trx = a[2]; val tryy = a[3]
        val brx = a[4]; val bry = a[5]; val blx = a[6]; val bly = a[7]
        if (trx <= tlx + 20f || bly <= tly + 20f || bry <= tryy + 20f || brx <= blx + 20f) {
            return "四角顺序不对（这一下没算）：请按 ①左上 → ②右上 → ③右下 → ④左下 依次点棋盘四角；前面也点错了就点「取消」重来"
        }
        val wTop = trx - tlx
        val wBot = brx - blx
        val hL = bly - tly
        val hR = bry - tryy
        val wMin = 8f * 24f * d
        val hMin = 9f * 24f * d
        if (wTop < wMin || wBot < wMin || hL < hMin || hR < hMin) {
            return "四点太挤了（这一下没算）：请对着棋盘四个角点；点在同一处不算，可点「取消」重新标定"
        }
        if (kotlin.math.abs(wTop - wBot) > 0.15f * kotlin.math.max(wTop, wBot) ||
            kotlin.math.abs(hL - hR) > 0.15f * kotlin.math.max(hL, hR)) {
            return "这四点没对准棋盘四角（这一下没算）：上下宽度或左右高度差太多，请重新点第 4 个点；前面点错就点「取消」重来"
        }
        val ratio = (wTop + wBot) / (hL + hR)
        if (ratio < 0.50f || ratio > 1.15f) {
            return "这四点连起来不像棋盘（这一下没算）：宽高比 ${"%.2f".format(ratio)} 不对，请重新点第 4 个点；前面点错就点「取消」重来"
        }
        return null
    }

    /** 第 4 点点完：存四角、记「待学开局」、提示用户摆成开局再点标定 */
    private fun onPicked(ctx: Context, a: FloatArray) {
        removeOverlay()
        try {
            JjVision.setCorners(a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7])
        } catch (t: Throwable) {
            LogFile.w(TAG, "setCorners 失败：$t")
            Toast.makeText(ctx, "保存四角失败：${t.message}", Toast.LENGTH_LONG).show()
            return
        }
        setPending(ctx, true)
        LogFile.w(
            TAG,
            "四角已保存 " + (0 until 4).joinToString(" ") {
                "(${a[it * 2].toInt()},${a[it * 2 + 1].toInt()})"
            }
        )
        val msg = "四角已保存。请把棋盘摆成开局后再点「标定」学习开局底图"
        HintBus.plain(msg)
        Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
        notifyChanged()
    }

    // ---------------------------------------------------------------- 学开局

    /**
     * 抓最近一帧（AutoReader.grabBitmap，内部会先 pause 浮窗）→ 转 ARGB IntArray →
     * JjVision.learnFrom(px,w,h)。ok=true 才清 pending；否则保持 pending，提示摆成开局再点。
     */
    fun learnNow(ctx: Context) {
        val c = ctx.applicationContext
        if (learning) return
        if (!JjVision.hasCorners()) {
            Toast.makeText(c, "未标定：请先点「标定」取棋盘四角", Toast.LENGTH_SHORT).show()
            return
        }
        if (!canOverlay(c)) {
            Toast.makeText(c, "请先给「显示在其他应用上层」权限", Toast.LENGTH_LONG).show()
            return
        }
        learning = true
        HintBus.plain("正在抓帧学习开局底图…")
        // 不让浮窗进入画面：先无条件藏起来，抓完（grabBitmap 的 fin 或下面兜底）再 resume()。
        FloatHost.forceHide()
        AutoReader.grabBitmapEx { bmp, why ->
            if (bmp == null) {
                main.post {
                    learning = false
                    FloatHost.resume()
                    val msg = if (why == "无障碍服务未连接")
                        "取帧失败：无障碍服务未连接。请到系统设置 → 无障碍 → 已安装的服务 → 象棋助手 重新开启后再点「标定」"
                    else
                        "取帧失败（$why）：请确认屏幕常亮，再点「标定」"
                    HintBus.plain(msg)
                    Toast.makeText(c, msg, Toast.LENGTH_LONG).show()
                }
                return@grabBitmapEx
            }
            Thread {
                var ok = false
                var msg = "学习失败：未知错误"
                try {
                    val w = bmp.width
                    val h = bmp.height
                    val px = IntArray(w * h)
                    bmp.getPixels(px, 0, w, 0, 0, w, h)
                    try { bmp.recycle() } catch (t: Throwable) { }
                    val r = JjVision.learnFrom(px, w, h)
                    ok = r.learned && r.ok
                    msg = if (ok) {
                        "开局底图学习成功：模板 ${r.templateCount}，盘面偏差 ${r.verifyDiff}，" +
                            (if (r.flipped) "我方执黑" else "我方执红")
                    } else {
                        "这一帧不像开局（偏差 ${r.verifyDiff}）：请把棋盘摆成开局后再点「标定」"
                    }
                    LogFile.w(
                        TAG,
                        "learnFrom learned=${r.learned} ok=${r.ok} verifyDiff=${r.verifyDiff} warm=${r.warmThreshold} " +
                            "templates=${r.templateCount} flipped=${r.flipped} mySide=${r.mySide} " +
                            "diffNormal=${r.diffNormal} diffFlipped=${r.diffFlipped}"
                    )
                } catch (t: Throwable) {
                    msg = "学习失败：${t.message}"
                    LogFile.w(TAG, "learnFrom 异常：$t")
                }
                val okFinal = ok
                main.post {
                    learning = false
                    if (okFinal) setPending(c, false)
                    FloatHost.resume()
                    HintBus.plain(msg)
                    Toast.makeText(c, msg, Toast.LENGTH_LONG).show()
                    notifyChanged()
                }
            }.apply { name = "xq-calib-learn"; isDaemon = true }.start()
            Unit
        }
    }

    // ---------------------------------------------------------------- 菜单 / 清除

    fun showMenu(ctx: Context) {
        val c = ctx.applicationContext
        if (!canOverlay(c)) {
            Toast.makeText(c, "请先给「显示在其他应用上层」权限", Toast.LENGTH_LONG).show()
            return
        }
        val d = c.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val card = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#F2181A20"))
                setStroke(dp(1), Color.parseColor("#66FFD54F"))
            }
            isClickable = true
        }
        fun tv(t: String, size: Float, color: String, bold: Boolean = false) = TextView(c).apply {
            text = t
            textSize = size
            setTextColor(Color.parseColor(color))
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(3), 0, dp(3))
        }
        card.addView(tv("棋盘标定：${status(c)}", 15f, "#FFFFD54F", true))
        card.addView(tv("学习开局：把棋盘摆成开局后点它，抓当前帧学底图\n自动定位：按当前画面自动找棋盘（竖线+楚河+横线）\n手动标定：依次点棋盘 左上→右上→右下→左下 四角\n清除标定：删掉已存的四角", 12f, "#FFC8CCD0"))
        fun btn(label: String, on: () -> Unit): TextView = TextView(c).apply {
            text = label
            textSize = 14f
            setTextColor(Color.parseColor("#FFFFD54F"))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor("#2A2416"))
                setStroke(dp(1), Color.parseColor("#66FFD54F"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
            setOnClickListener { removeOverlay(); on() }
        }
        card.addView(btn("学习开局（当前帧）") { learnNow(c) })
        card.addView(btn("自动定位棋盘（按当前画面）") { autoCalibrate(c, false) })
        card.addView(btn("手动标定（取 4 点）") { startPick(c) })
        card.addView(btn("清除标定") { clear(c) })
        card.addView(btn("导出诊断包") { LogExport.share(c) })
        // 局中也能先留一份现场；正常收尾时仍会自动归档并滚动保留最近 5 局。
        card.addView(btn("归档本局诊断包") { LogExport.archiveGameAsync(c) })
        card.addView(btn("取消") { notifyChanged() })
        val cw = (c.resources.displayMetrics.widthPixels - dp(32)).coerceAtMost(dp(320)).coerceAtLeast(dp(200))
        val root = FrameLayout(c).apply {
            setBackgroundColor(Color.parseColor("#88000000"))
            isClickable = true
            setOnClickListener { removeOverlay(); notifyChanged() }
            addView(card, FrameLayout.LayoutParams(cw, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        addOverlay(c, root)
        LogFile.w(TAG, "打开标定菜单：${status(c)}")
    }

    fun clear(ctx: Context) {
        val c = ctx.applicationContext
        removeOverlay()
        try {
            JjVision.clearCorners()
        } catch (t: Throwable) {
            LogFile.w(TAG, "clearCorners 异常：$t")
        }
        setPending(c, false)
        val msg = "已清除标定（棋盘四角）"
        HintBus.plain(msg)
        Toast.makeText(c, msg, Toast.LENGTH_SHORT).show()
        LogFile.w(TAG, "clearCorners")
        notifyChanged()
    }

    // ---------------------------------------------------------------- 取点视图

    /** 全屏取点层：每点一次画一个带序号 1..4 的准星，前一点到下一点连线。坐标存 rawX/rawY（屏幕像素）。 */
    private class PickView(c: Context) : View(c) {
        val pts = ArrayList<FloatArray>()
        var hint: ((Int) -> Unit)? = null
        var done: ((FloatArray) -> Unit)? = null
        var validate: ((FloatArray) -> String?)? = null
        private val d = resources.displayMetrics.density
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFFFD54F")
            style = Paint.Style.STROKE
            strokeWidth = 2f * d
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#55FFD54F")
            style = Paint.Style.FILL
        }
        private val link = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#99FFD54F")
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * d
        }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 16f * d
            isFakeBoldText = true
        }
        private val orderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFFFD54F")
            textSize = 13f * d
        }
        private val orderTxt = arrayOf("① 左上", "② 右上", "③ 右下", "④ 左下")

        init {
            setBackgroundColor(Color.parseColor("#59000000"))
            isClickable = true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            // 屏幕下沿的角点顺序提示
            val w = width.toFloat()
            val h = height.toFloat()
            val base = h - 28f * d
            for (i in 0 until 4) {
                canvas.drawText(orderTxt[i], w / 2f - 86f * d + i * 48f * d, base, orderPaint)
            }
            for (i in 0 until pts.size - 1) {
                canvas.drawLine(pts[i][2], pts[i][3], pts[i + 1][2], pts[i + 1][3], link)
            }
            for (i in pts.indices) {
                val x = pts[i][2]
                val y = pts[i][3]
                canvas.drawCircle(x, y, 14f * d, fill)
                canvas.drawCircle(x, y, 14f * d, stroke)
                canvas.drawLine(x - 22f * d, y, x + 22f * d, y, stroke)
                canvas.drawLine(x, y - 22f * d, x, y + 22f * d, stroke)
                canvas.drawText("${i + 1}", x + 9f * d, y - 9f * d, label)
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                // [0..1] 屏幕坐标（存盘给识别用）；[2..3] 视图本地坐标（画准星用，避免浮窗带状态栏偏移时画歪）
                pts.add(floatArrayOf(e.rawX, e.rawY, e.x, e.y))
                invalidate()
                val n = pts.size
                if (n >= 4) {
                    val a = FloatArray(8)
                    for (i in 0 until 4) {
                        a[i * 2] = pts[i][0]
                        a[i * 2 + 1] = pts[i][1]
                    }
                    val problem = validate?.invoke(a)
                    if (problem != null) {
                        // 第 4 点点错：撤销这一点、保留前三点，让用户重点第 4 个
                        pts.removeAt(3)
                        invalidate()
                        hint?.invoke(3)
                        Toast.makeText(context, problem, Toast.LENGTH_LONG).show()
                        LogFile.w("Calib", "取点被拒：$problem 点=(${a[0].toInt()},${a[1].toInt()})(${a[2].toInt()},${a[3].toInt()})(${a[4].toInt()},${a[5].toInt()})(${a[6].toInt()},${a[7].toInt()})")
                        return true
                    }
                    val cb = done
                    // 从触摸派发里返回后再拆窗口，避免在 dispatch 中途 removeView
                    post { cb?.invoke(a) }
                } else {
                    hint?.invoke(n)
                }
            }
            return true
        }
    }
}
