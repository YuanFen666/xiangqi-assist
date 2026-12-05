package com.xq.assist

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import xq.vision.BoardVision
import kotlin.random.Random

/**
 * 无障碍点击服务。
 *
 * 普通 App 想把触摸注入到别的 App（JJ 象棋）里需要 INJECT_EVENTS，那是系统权限，拿不到；
 * 无障碍服务的 dispatchGesture 是唯一一条不需要 root 的官方正路。
 *
 * 注意：dispatchGesture 用的是**屏幕坐标**（物理像素），和 MediaProjection 抓到的图像
 * 坐标只有在「抓图分辨率 = 屏幕分辨率」时才一一对应。所以抓图必须用全分辨率。
 */
class AutoTapService : AccessibilityService() {

    /** 截图回调专用线程池：每次 new 一个会漏线程（实测 pool-13/14/15 越堆越多） */
    private val shotExec = java.util.concurrent.Executors.newSingleThreadExecutor()
    /** 发请求用的线程池：takeScreenshot 卡死时不连累后续请求 */
    private val shotIssue = java.util.concurrent.Executors.newCachedThreadPool()
    /** 还没回调的抓屏请求数：ColorOS 会串行化截图，堆多了必然卡住 */
    private val shotPending = java.util.concurrent.atomic.AtomicInteger(0)

    /** 抓屏未回调数（给看门狗看） */
    fun pendingShots(): Int = shotPending.get()

    /**
     * 所有「读窗口树」的活都放这个线程。
     *
     * rootInActiveWindow 是**同步 binder 调用**，JJ 是 Unity 大进程，主线程上调用它
     * 会卡到几百毫秒甚至永久（实测主线程卡死 5 分钟、日志断在「读屏开始」，就是它）。
     * 所以：主线程一律不碰窗口树，改成缓存包名 + 后台线程读。
     */
    private val bgExec = java.util.concurrent.Executors.newSingleThreadExecutor()

    private val main = Handler(Looper.getMainLooper())

    /** 当前前台包名，靠无障碍事件刷新（事件在主线程但只读字符串，不碰窗口树） */
    @Volatile private var lastPkg: String = ""

    /**
     * 事件不一定送达（实测 ColorOS 有时根本不发窗口事件），所以再加一条兜底：
     * 亮屏期间每 700ms 看一眼当前活动窗口，是安全中心就点掉提示。
     * 只读 rootInActiveWindow 的包名，成本很低。
     */
    private val pollRunnable = object : Runnable {
        override fun run() {
            val pkg = lastPkg
            if (PROMPT_PKGS.any { pkg.contains(it) }) {
                bgExec.execute {
                    if (clickKeepEnabled()) LogFile.w("AutoTap", "轮询点掉提示 pkg=$pkg")
                }
            }
            main.postDelayed(this, 700L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        inst = this
        LogFile.init(this)
        Watchdog.start()
        AutoPlayer.attach(this)
        // 浮窗走单例，和无障碍解耦：服务连上只是「顺手确认它在」，不是它存在的条件
        FloatHost.ensure(this)
        // ColorOS 的安全提示往往就在「服务刚连上」这一刻弹出来，事件可能赶不上：
        // 连上后隔几个时间点主动找一次「保持开启」
        val h = Handler(Looper.getMainLooper())
        for (delay in longArrayOf(600L, 1500L, 3000L, 6000L)) {
            h.postDelayed({
                bgExec.execute {
                    if (clickKeepEnabled()) LogFile.w("AutoTap", "启动后主动点掉提示")
                }
            }, delay)
        }
        main.removeCallbacks(pollRunnable)
        main.postDelayed(pollRunnable, 500L)
        // 事件有时不送达（尤其从桌面直接切回 JJ），每 8 秒后台补读一次前台包名
        val refresher = object : Runnable {
            override fun run() {
                refreshFgPackage()
                main.postDelayed(this, 30000L)
            }
        }
        main.postDelayed(refresher, 2000L)
    }

    override fun onDestroy() {
        main.removeCallbacks(pollRunnable)
        super.onDestroy()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        inst = null
        main.removeCallbacks(pollRunnable)
        AutoPlayer.attach(null)
        return super.onUnbind(intent)
    }

    /**
     * ColorOS 每次启动会弹「检测到象棋助手获取无障碍权限 → 关闭无障碍 / 保持开启」，
     * 盖在浮窗之上、adb tap 点不掉。这里用自己的无障碍能力把它点掉：
     * 只在系统安全类包名的窗口里找「保持开启」并点，别的一概不碰。
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        val pkg = e.packageName?.toString() ?: return
        // 我们自己的浮窗也会变成「活动窗口」，点一下按钮就把 lastPkg 写成 com.xq.assist，
        // 前台守卫随即误判「不在 JJ」——所以自家包名一律不记。
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            pkg.isNotEmpty() && pkg != packageName
        ) {
            lastPkg = pkg
        }
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (PROMPT_PKGS.none { pkg.contains(it) }) return
        LogFile.w("AutoTap", "收到系统窗口事件 pkg=$pkg")
        // 弹窗刚出来时窗口还没画完，rootInActiveWindow 可能还是旧窗口：多试几次。
        // 全部丢到后台线程，主线程绝不碰窗口树。
        for (delay in longArrayOf(0L, 350L, 800L, 1500L)) {
            main.postDelayed({
                bgExec.execute {
                    if (clickKeepEnabled()) LogFile.w("AutoTap", "已点掉 ColorOS 无障碍提示")
                }
            }, delay)
        }
    }

    private fun clickKeepEnabled(): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        val wanted = setOf("保持开启", "保持开启无障碍", "Keep enabled")
        val queue = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
        queue.add(rootNode)
        var guard = 0
        while (queue.isNotEmpty() && guard++ < 300) {
            val n = queue.removeFirst()
            val label = (n.text ?: n.contentDescription)?.toString()?.trim()
            if (label != null && wanted.contains(label)) {
                // 坐标点击优先：ColorOS 这个弹窗的「保持开启」节点常常挂在装饰性容器下，
                // performAction 会返回 true 却什么都没发生（实测点了三次弹窗还在）
                val r = android.graphics.Rect()
                n.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0) {
                    dispatchTap(r.centerX().toFloat(), r.centerY().toFloat())
                    LogFile.w("AutoTap", "按坐标点「保持开启」 ${r.centerX()},${r.centerY()}")
                    return true
                }
                var p: android.view.accessibility.AccessibilityNodeInfo? = n
                var depth = 0
                while (p != null && depth++ < 6) {
                    if (p.isClickable) {
                        val ok = p.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                        LogFile.w("AutoTap", "点击「保持开启」=> $ok")
                        if (ok) return true
                    }
                    p = p.parent
                }
                return false
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return false
    }

    private fun dispatchTap(x: Float, y: Float) {
        val path = android.graphics.Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        runCatching { dispatchGesture(g, null, null) }
    }

    override fun onInterrupt() {}

    /** 当前前台包名（缓存值，不碰窗口树——主线程调用它是安全的） */
    fun fgPackage(): String = lastPkg

    /** 主动刷新一次前台包名（后台线程读窗口树，结果回主线程） */
    fun refreshFgPackage(cb: ((String) -> Unit)? = null) {
        bgExec.execute {
            var p = ""
            try {
                // 只认「应用窗口」，跳过我们自己的无障碍浮窗（TYPE_ACCESSIBILITY_OVERLAY）
                val ws = windows
                val app = ws?.firstOrNull {
                    it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
                }
                p = app?.root?.packageName?.toString() ?: ""
            } catch (t: Throwable) {
            }
            if (p.isEmpty()) {
                p = try { rootInActiveWindow?.packageName?.toString() ?: "" } catch (t: Throwable) { "" }
            }
            if (p.isNotEmpty() && p != packageName) lastPkg = p
            if (cb != null) main.post { cb(p) }
        }
    }

    companion object {
        @Volatile private var inst: AutoTapService? = null
        fun current(): AutoTapService? = inst

        private val PROMPT_PKGS = listOf(
            "coloros", "oplus", "securitypermission", "permissioncontroller", "securitycenter"
        )
    }

    /** 无障碍抓屏：不需要 MediaProjection 授权，Android 11(30) 起可用 */
    fun shoot(onResult: (Bitmap?) -> Unit) {
        if (android.os.Build.VERSION.SDK_INT < 30) {
            onResult(null); return
        }
        val left = shotPending.get()
        if (left >= 2) {
            // 上一次请求还没回调：ColorOS 的截图通道已经卡住，继续排队只会雪上加霜
            LogFile.w("AutoTap", "抓屏通道卡住（未回调 $left 个），本帧跳过")
            onResult(null); return
        }
        val cb = object : TakeScreenshotCallback {
            override fun onSuccess(res: ScreenshotResult) {
                shotPending.decrementAndGet()
                val bmp = try {
                    Bitmap.wrapHardwareBuffer(res.hardwareBuffer, res.colorSpace)
                        ?.copy(Bitmap.Config.ARGB_8888, false)
                } catch (e: Exception) { null }
                try { res.hardwareBuffer.close() } catch (e: Exception) {}
                LogFile.w("AutoTap", "抓屏回调 成功 bmp=${bmp != null}")
                onResult(bmp)
            }
            override fun onFailure(errorCode: Int) {
                shotPending.decrementAndGet()
                LogFile.w("AutoTap", "抓屏回调 失败 code=$errorCode")
                onResult(null)
            }
        }
        // takeScreenshot 的 binder 调用在 ColorOS 上会**永久阻塞**（实测主线程卡死、
        // 连超时计时器都不执行，浮窗一直隐藏）。所以请求本身也丢到独立线程，
        // 卡住只泄漏一个线程，不拖死整个进程。
        shotPending.incrementAndGet()
        shotIssue.execute {
            try {
                takeScreenshot(android.view.Display.DEFAULT_DISPLAY, shotExec, cb)
            } catch (t: Throwable) {
                shotPending.decrementAndGet()
                // 实测 ColorOS 会在这里抛 IllegalStateException（上一次请求没回收）
                LogFile.w("AutoTap", "抓屏请求抛异常：${t}")
                onResult(null)
            }
        }
    }

    /** 按系统返回键（无障碍全局动作，比注入 keyevent 更可靠） */
    fun back(then: () -> Unit) {
        val ok = try {
            performGlobalAction(GLOBAL_ACTION_BACK)
        } catch (t: Throwable) {
            false
        }
        LogFile.w("AutoTap", "返回键 $ok")
        then()
    }

    /** 在 (x,y) 点一下，按住 holdMs 毫秒，回调无论成功失败都会触发 */
    fun tap(x: Float, y: Float, holdMs: Long, then: () -> Unit) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, holdMs))
            .build()
        val ok = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?): Unit = then()
                override fun onCancelled(d: GestureDescription?): Unit = then()
            },
            Handler(Looper.getMainLooper())
        )
        if (!ok) then()
    }
}

/**
 * 自动落子控制器。只有 [enabled] 为 true 且无障碍服务已连接时才会真的动手。
 * 默认关闭——它是「让它下给我看」的演示开关，不是默认行为。
 */
object AutoPlayer {

    @Volatile
    var enabled: Boolean = false
        private set

    @Volatile
    private var svc: AutoTapService? = null

    fun attach(s: AutoTapService?) {
        svc = s
    }

    val available: Boolean get() = svc != null

    fun toggle(on: Boolean) {
        enabled = on
    }

    /** 两次点击之间的等待：JJ 有落子动画，点太快第二次点击会打在动画上。真机实测后再收窄 */
    var tapGapMs: LongRange = 700L..950L

    /** 单次按住的时长，太短（<40ms）部分机型会判成滑动而不是点击 */
    var holdMs: Long = 80L

    /** 走完一步后，留多久再抓帧复查（等动画彻底停） */
    var settleMs: Long = 600L

    /** 屏幕坐标下的两个落点：起点、终点。±8px 随机抖动，避免每次都点同一个像素 */
    fun points(grid: BoardVision.Grid, from: Int, to: Int): Pair<PointF, PointF> {
        fun jitter(v: Int): Float = v + Random.nextFloat() * 16f - 8f
        val p1 = PointF(jitter(grid.xOf(from % 9)), jitter(grid.yOf(from / 9)))
        val p2 = PointF(jitter(grid.xOf(to % 9)), jitter(grid.yOf(to / 9)))
        return p1 to p2
    }

    /**
     * 走一步：点起点 → 随机隔 130~260ms → 点终点。
     * 回调 true 表示两次点击都发出去了（不代表棋真的走成了，调用方要复查盘面）。
     */
    fun playMove(grid: BoardVision.Grid, from: Int, to: Int, onDone: (Boolean) -> Unit) {
        val s = svc
        if (!enabled || s == null) {
            onDone(false)
            return
        }
        val (p1, p2) = points(grid, from, to)
        val main = Handler(Looper.getMainLooper())
        // 浮窗盖在棋盘右上角，棋子走到那一带时点击会打在浮窗上（实测会误触「自动」把循环关掉），
        // 所以落子这两下先把浮窗藏起来，点完再放回来
        FloatHost.pause()
        LogFile.w("AutoTap", "点击 (" + p1.x.toInt() + "," + p1.y.toInt() + ") → (" + p2.x.toInt() + "," + p2.y.toInt() + ")")
        s.tap(p1.x, p1.y, holdMs) {
            main.postDelayed({
                s.tap(p2.x, p2.y, holdMs) {
                    FloatHost.resume()
                    onDone(true)
                }
            }, Random.nextLong(tapGapMs.first, tapGapMs.last + 1))
        }
    }
}
