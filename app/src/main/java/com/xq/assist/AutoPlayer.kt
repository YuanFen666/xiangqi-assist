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
import xq.vision.BoardGrid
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
    /** 最近一次发出抓屏请求的时刻：用来判断「未回调」是还在排队，还是回调永远不来了 */
    private val shotIssuedAt = java.util.concurrent.atomic.AtomicLong(0L)
    /**
     * 抓屏通道代数：resetShotChannel() 时 +1。
     * 复位后旧请求的回调可能还会晚到（ColorOS 实测会），它只能把图交给等待方，
     * 不许再扣减新代的未回调计数 —— 否则计数会变负，或把新请求的账扣掉。
     */
    private val shotGen = java.util.concurrent.atomic.AtomicLong(0L)
    /** 最近一次真正调用 takeScreenshot 的时刻：平台按服务全局限速，靠它排队等冷却 */
    private val lastShotCallAt = java.util.concurrent.atomic.AtomicLong(0L)

    /** 抓屏未回调数（给看门狗看） */
    fun pendingShots(): Int = shotPending.get()

    /**
     * 强制把抓屏通道的计数清零。
     *
     * takeScreenshot 在 ColorOS 上会**永久阻塞**：既不回调 onSuccess/onFailure，
     * 也不抛异常，于是 shotPending 只增不减。一旦堆到 2，shoot() 就每帧直接返回 null，
     * 读屏永久失败、没有任何自愈路径 —— 这就是「读屏失败」反复出现却好不了的原因。
     */
    fun resetShotChannel() {
        val left = shotPending.getAndSet(0)
        shotGen.incrementAndGet()
        shotIssuedAt.set(0L)
        if (left > 0) LogFile.w("AutoTap", "抓屏通道计数强制复位（清掉 $left 个未回调的请求）")
    }

    /**
     * 所有「读窗口树」的活都放这个线程。
     *
     * rootInActiveWindow 是**同步 binder 调用**，JJ 是 Unity 大进程，主线程上调用它
     * 会卡到几百毫秒甚至永久（实测主线程卡死 5 分钟、日志断在「读屏开始」，就是它）。
     * 所以：主线程一律不碰窗口树，改成缓存包名 + 后台线程读。
     */
    private val bgExec = java.util.concurrent.Executors.newSingleThreadExecutor()
    /** 轮询闸：保证 bgExec 上同一时刻只有一个「找提示并点掉」的任务。 */
    private val polling = java.util.concurrent.atomic.AtomicBoolean(false)

    private val main = Handler(Looper.getMainLooper())

    /** 当前前台包名，靠无障碍事件刷新（事件在主线程但只读字符串，不碰窗口树） */
    @Volatile private var lastPkg: String = ""

    /**
     * 事件不一定送达（实测 ColorOS 有时根本不发窗口事件），所以再加一条兜底：
     * 亮屏期间每 250ms 看一眼当前活动窗口，是安全中心就点掉提示。
     *
     * 2026-12-08 20:40 真机实测（phone1 帧 1）：提示弹出来 3.4 秒之后事件才到，轮询才把它点掉，
     * 而那 3.4 秒里提示一直盖着下计时牌和下头像环 —— 实测「保持开启」按钮就在 572,2179，
     * 正压在 pillBotY0..Y1 = 2121..2276 上，那一帧 `计时牌读不到 下=null`、环读成 0、轮次判反，
     * 连浮窗都被系统的内容框收缩顶到了 y=2133。
     * 所以这里不再依赖 lastPkg（事件没来它就一直是游戏包名），改成**在后台线程直接读一次
     * 活动窗口的包名**：只读一个字符串、不遍历窗口树，成本很低。
     */
    private val pollRunnable = object : Runnable {
        override fun run() {
            // 单线程 bgExec：一次遍历窗口树可能上千毫秒，不加闸的话 250ms 一个任务会把队列堆起来。
            if (polling.compareAndSet(false, true)) {
                bgExec.execute {
                    try {
                        val pkg = try {
                            rootInActiveWindow?.packageName?.toString() ?: ""
                        } catch (e: Throwable) {
                            ""
                        }
                        if (PROMPT_PKGS.any { pkg.contains(it) }) {
                            if (clickKeepEnabled()) {
                                lastPromptDismissMs = System.currentTimeMillis()
                                LogFile.w("AutoTap", "轮询点掉提示 pkg=$pkg")
                            }
                        }
                    } finally {
                        polling.set(false)
                    }
                    // 浮窗遮挡：把浮窗矩形透传给 JjEngine（每 250ms 同步一次，浮窗隐藏时 rect=null 会清空）
                    try { JjVision.occludeFrom(FloatHost.panelRect()) } catch (_: Throwable) {}
                }
            }
            main.postDelayed(this, 250L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        inst = this
        LogFile.init(this)
        // 这一行是「服务真的连上了」的唯一确凿信号，测试台就靠它在 xq.log 里判就绪。
        // 之前拿 dumpsys 的 "Binding services" 当判据 —— 那行连上之后还是这行，
        // 会在服务还没 onServiceConnected 时就放行，TestBench 于是报「无障碍服务未开启」。
        LogFile.w("AutoTapService", "无障碍服务已连接")
        // appCtx / dumpDir / 皮肤模板必须在这里就定好：浮窗是 `FloatHost.ensure(this)` 在下面
        // 建的，建的时候它自己会读一次屏（FloatPanel.kt:436）。原来 loadSkin 只在
        // AutoDriver.start() 和 TestBench 里调，比这一下晚，于是那次读屏拿到 appCtx=null，
        // 棋子网络被永久毒死（2026-12-08 23:22 phone6/phone7 实测：6 帧全「正在读」）。
        try { AutoReader.loadSkin(this) } catch (e: Throwable) {
            LogFile.w("AutoTapService", "loadSkin 失败：${e.message}")
        }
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
                    if (clickKeepEnabled()) {
                        lastPromptDismissMs = System.currentTimeMillis()
                        LogFile.w("AutoTap", "启动后主动点掉提示")
                    }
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
        LogFile.w("AutoTapService", "无障碍服务销毁（onDestroy）")
        main.removeCallbacks(pollRunnable)
        super.onDestroy()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        LogFile.w("AutoTapService", "无障碍服务断开（onUnbind）：inst 清空，浮窗保留")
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
        // 2026-12-09 r24：点掉之后提示窗还会连发几条 WINDOW_STATE_CHANGED（实测 5.3 秒里
        // 收到 3 次 safecenter 事件、成功点掉 12 次），每条都把 sysWinAtMs 往后推，
        // 于是 `lastPromptDismissMs < sysWinAtMs` 永远成立 —— 读屏永远在等。
        // 刚点掉过（2.5 秒内）就不再武装。
        if (System.currentTimeMillis() - lastPromptDismissMs < 2500L) {
            LogFile.w("AutoTap", "提示窗刚点掉过，忽略本次窗口事件 pkg=$pkg")
            return
        }
        sysWinAtMs = System.currentTimeMillis()
        LogFile.w("AutoTap", "收到系统窗口事件 pkg=$pkg")
        // 弹窗刚出来时窗口还没画完，rootInActiveWindow 可能还是旧窗口：多试几次。
        // 全部丢到后台线程，主线程绝不碰窗口树。
        for (delay in longArrayOf(0L, 350L, 800L, 1500L)) {
            main.postDelayed({
                bgExec.execute {
                    if (clickKeepEnabled()) {
                        lastPromptDismissMs = System.currentTimeMillis()
                        LogFile.w("AutoTap", "已点掉 ColorOS 无障碍提示")
                    }
                }
            }, delay)
        }
    }

    private fun clickKeepEnabled(): Boolean {
        // ColorOS 的「保持开启」是**悬浮对话框**，常常不是「活动窗口」—— 只查 rootInActiveWindow
        // 会一直查不到。2026-12-08 21:10 真机实测（phone1 帧 2）：提示 1796735363036 弹出来，
        // 轮询直到 1796735367998 才点掉，**4.96 秒**里它一直盖着下计时牌和下头像环
        // （实测「保持开启」按钮中心在 572,2179，正压在 pillBotY0..Y1 = 2121..2276 上），
        // 那帧 `计时牌读不到 下=null`、环读成 0、轮次判反，连浮窗都被顶到了 y=2133。
        // 所以把窗口列表里所有安全中心窗口的根也加进来一起找。
        val roots = ArrayList<android.view.accessibility.AccessibilityNodeInfo>()
        try { rootInActiveWindow?.let { roots.add(it) } } catch (e: Throwable) {}
        try {
            for (w in windows) {
                val p = try { w.root?.packageName?.toString() } catch (e: Throwable) { null } ?: continue
                if (PROMPT_PKGS.any { p.contains(it) }) {
                    try { w.root?.let { roots.add(it) } } catch (e: Throwable) {}
                }
            }
        } catch (e: Throwable) {}
        if (roots.isEmpty()) return false
        // 2026-12-08 真机取证：ColorOS 按钮在倒计时期间文案是「保持开启 (4)」，用包含匹配才找得到。
        // 2026-12-22 22:08 用 uiautomator 核对：倒计时中的按钮 bounds=[140,2304][1100,2478]，
        // 但 enabled="false"；倒计时走完才 enabled="true"。此前不看 enabled 就 dispatchGesture，
        // 白点在禁用按钮上不算确认，ColorOS 随后仍会关闭无障碍。必须等节点真正可用再点。
        val wanted = listOf("保持开启", "Keep enabled")
        for (rootNode in roots) {
            val queue = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
            queue.add(rootNode)
            var guard = 0
            while (queue.isNotEmpty() && guard++ < 300) {
                val n = queue.removeFirst()
                val label = (n.text ?: n.contentDescription)?.toString()?.trim()
                if (label != null && wanted.any { label.contains(it) }) {
                    // 坐标点击优先：ColorOS 这个弹窗的「保持开启」节点常常挂在装饰性容器下，
                    // performAction 会返回 true 却什么都没发生（实测点了三次弹窗还在）
                    val r = android.graphics.Rect()
                    n.getBoundsInScreen(r)
                    // 2026-12-09 00:18 v15 phone1 实测打出过 `按坐标点「保持开启」 572,3522`
                    // —— y 超出屏幕 2560，那是另一个窗口坐标系里的节点，点它没意义。
                    val dm = resources.displayMetrics
                    val onScreen = r.width() > 0 && r.height() > 0 &&
                        r.centerX() in 0..dm.widthPixels && r.centerY() in 0..dm.heightPixels
                    if (onScreen && n.isEnabled) {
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
        }
        return false
    }

    private fun dispatchTap(x: Float, y: Float) {
        val path = android.graphics.Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        // 注入期间浮窗标题行不收触摸（见 companion.gestureUntilMs 的说明）
        gestureUntilMs = System.currentTimeMillis() + 60L + 250L
        runCatching { dispatchGesture(g, null, null) }
    }

    override fun onInterrupt() {
        LogFile.w("AutoTapService", "无障碍服务被中断（onInterrupt）")
    }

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

        /**
         * 最近一次「点掉了 ColorOS 提示」的时间戳（0 = 从没点过）。
         * AutoReader.readOnce 抓屏前会看它：提示盖着的时候下计时牌读成 null、下头像环读成 0
         * （真机实测「保持开启」按钮就在 572,2179，正压在 pillBotY0..Y1 = 2121..2276 上），
         * 所以刚点掉的那 1.5 秒内要等屏幕重绘完再拍。
         */
        @Volatile var lastPromptDismissMs = 0L
        /** 系统提示窗（ColorOS「保持开启」等）最近一次弹出的时刻；AutoReader 靠它决定要不要跳过这一帧。 */
        @Volatile var sysWinAtMs = 0L

        /**
         * 「我们自己正在注入手势」的截止时间戳。
         *
         * 2026-12-08 21:50 真机实测（bench_phone_on_v9_full.log，phone6）：浮窗被一串
         * `判定为真人拖动 MOVE=3~6 跨度=127~175ms` 拖到了 `[155,2164][1042,2437]`，
         * 压住下计时牌（…2276）→ 每一帧都 hiddenForShot → 3.2-A 断言 FAIL。
         * 那些手势**全是我们自己注入的**（点 ColorOS「保持开启」的 dispatchTap、落子 tap）。
         * 注入手势的 raw 坐标会随窗口 frame 变化而漂移，于是「单点按住 150ms」被算成
         * `dy=-120px` 的拖动。阈值提到 ≥3 MOVE + ≥120ms 挡不住（MOVE=3 跨度=127ms 就过了）。
         *
         * 所以换个办法：注入期间浮窗标题行**一律不收触摸**，真人手指不受影响。
         */
        @Volatile var gestureUntilMs = 0L

        /**
         * 抓屏前把 ColorOS 的「保持开启」提示点掉（在后台线程做，主线程绝不碰窗口树）。
         * cb(true) = 确实点掉了一个提示，调用方要等屏幕重绘完再拍。
         */
        fun dismissPromptAsync(cb: (Boolean) -> Unit) {
            val s = inst
            if (s == null) { cb(false); return }
            s.bgExec.execute {
                val hit = try { s.clickKeepEnabled() } catch (e: Throwable) { false }
                if (hit) lastPromptDismissMs = System.currentTimeMillis()
                s.main.post { cb(hit) }
            }
        }

        /**
         * 抓屏请求超过这个时长还没回调，就认定回调永远不来了（实测 ColorOS 会永久阻塞）。
         * 必须小于 AutoReader 暖读超时（下限 1500ms）：那边超时重试时 age > SHOT_DEAD_MS 才会触发复位。
         */
        private const val SHOT_DEAD_MS = 1000L

        /**
         * 平台对 takeScreenshot 的**全局**限速间隔。
         *
         * AOSP `AbstractAccessibilityServiceConnection.TAKE_SCREENSHOT_REQUEST_INTERVAL_TIMED_OUT`
         * 是 333ms，而且只用一个字段记上次时间戳、不分 display。超了就直接回 onFailure(3) ——
         * 2026-12-07 实测轮询 300ms 时 51 次 code=3、39 次抓屏超时，最后连续失败 6 次把自动下棋停掉。
         * 我们保守取 400ms。
         */
        private const val SHOT_MIN_INTERVAL_MS = 400L

        // 2026-12-09 r24：原来带裸 "coloros" / "oplus"，于是**任何** ColorOS 窗口都算
        // 「无障碍提示窗」。真机实测 `com.oplus.games`（游戏助手，进 JJ象棋必弹）也被算进去：
        // ① 每次进游戏白等 12x600ms=7.2 秒（1796790694163..1796790701390 一次、
        //    1796790727136..1796790734371 又一次）；② 轮询线程对着游戏助手狂找
        //    「保持开启」，30 次按坐标点击耗 5.3 秒（1796790720276..1796790725310）。
        // 真正的提示窗包名是 com.oplus.safecenter（日志里 `轮询点掉提示 pkg=com.oplus.safecenter`）。
        private val PROMPT_PKGS = listOf(
            "safecenter", "securitypermission", "permissioncontroller", "securitycenter"
        )
    }

    /** 无障碍抓屏：不需要 MediaProjection 授权，Android 11(30) 起可用 */
    fun shoot(onResult: (Bitmap?) -> Unit) {
        if (android.os.Build.VERSION.SDK_INT < 30) {
            onResult(null); return
        }
        val left = shotPending.get()
        // 只要有一个请求挂了 SHOT_DEAD_MS 以上没回调，就判定通道卡死。
        // 原来要「>=2 个未回调 且 满 6 秒」才复位 —— 第一次卡死时 left 只有 1，
        // 于是每一帧都跳过、永远等不到 2，也永远等不到复位（13:56 实测：浮窗消失 + 读屏超时）。
        val age = if (left > 0) System.currentTimeMillis() - shotIssuedAt.get() else 0L
        if (left >= 2 || (left >= 1 && age > SHOT_DEAD_MS)) {
            LogFile.w("AutoTap", "抓屏通道 ${age}ms 没回调（未回调 $left 个），判定卡死，自动复位后重试")
            resetShotChannel()
        }
        val myGen = shotGen.get()
        val cb = object : TakeScreenshotCallback {
            override fun onSuccess(res: ScreenshotResult) {
                if (myGen == shotGen.get()) shotPending.decrementAndGet()
                val bmp = try {
                    Bitmap.wrapHardwareBuffer(res.hardwareBuffer, res.colorSpace)
                        ?.copy(Bitmap.Config.ARGB_8888, false)
                } catch (e: Exception) { null }
                try { res.hardwareBuffer.close() } catch (e: Exception) {}
                LogFile.w("AutoTap", "抓屏回调 成功 bmp=${bmp != null}")
                onResult(bmp)
            }
            override fun onFailure(errorCode: Int) {
                if (myGen == shotGen.get()) shotPending.decrementAndGet()
                LogFile.w("AutoTap", "抓屏回调 失败 code=$errorCode")
                onResult(null)
            }
        }
        // takeScreenshot 的 binder 调用在 ColorOS 上会**永久阻塞**（实测主线程卡死、
        // 连超时计时器都不执行，浮窗一直隐藏）。所以请求本身也丢到独立线程，
        // 卡住只泄漏一个线程，不拖死整个进程。
        shotPending.incrementAndGet()
        shotIssuedAt.set(System.currentTimeMillis())
        shotIssue.execute {
            try {
                // 限速排队：平台对 takeScreenshot 是**按服务全局**限 333ms
                // （AOSP AbstractAccessibilityServiceConnection.TAKE_SCREENSHOT_REQUEST_INTERVAL_TIMED_OUT
                //  只用一个字段记上次时间戳，不分 display），超了直接回 onFailure(3)。
                // 2026-12-07 实测：轮询间隔 300ms → 51 次 code=3 + 39 次抓屏超时，
                // 最后「连续失败 6 次」把自动下棋整个停掉。
                //
                // 这里用 CAS 抢冷却格、**不加锁**：takeScreenshot 在 ColorOS 上会永久阻塞，
                // 加锁会把后面所有请求一起卡死。
                var guard = 0
                while (guard++ < 60) {
                    val last = lastShotCallAt.get()
                    val now = System.currentTimeMillis()
                    if (now - last >= SHOT_MIN_INTERVAL_MS) {
                        if (lastShotCallAt.compareAndSet(last, now)) break
                    } else {
                        try { Thread.sleep(SHOT_MIN_INTERVAL_MS - (now - last)) } catch (e: InterruptedException) { break }
                    }
                }
                lastShotCallAt.set(System.currentTimeMillis())
                val did = try { getDisplay()?.displayId ?: android.view.Display.DEFAULT_DISPLAY }
                          catch (t: Throwable) { android.view.Display.DEFAULT_DISPLAY }
                takeScreenshot(did, shotExec, cb)
            } catch (t: Throwable) {
                if (myGen == shotGen.get()) shotPending.decrementAndGet()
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
        // 注入期间浮窗标题行不收触摸（见 companion.gestureUntilMs 的说明）
        gestureUntilMs = System.currentTimeMillis() + holdMs + 250L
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

    /**
     * 两次点击之间的等待（提起棋子 → 落下棋子）。
     *
     * 真机实测 700~950ms 太慢：JJ 的落子动画只有 200ms 左右，点完起点后棋子就已经悬起来了，
     * 第二次点击打在动画尾巴上也照样收。所以基准直接压到 300~420ms。
     *
     * 压短有风险（个别机型/模式下第二次点击会被吞），所以做成自适应的：
     * 复查发现「点了没生效」就 [widenTapGap] 逐级加长（最多 4 级，约 850~1000ms），
     * 一旦走成一次就 [resetTapGap] 回到最快的档位。这样正常情况下是 220ms 起，
     * 遇到会吞点击的模式会自己退回去，不用人管。
     */
    var tapGapMs: LongRange = 220L..300L

    private const val GAP_STEPS = 4
    private var gapBoost = 0

    /** 当前该用的间隔：基准 + 加长档位 */
    val tapGapNow: LongRange
        get() {
            val b = gapBoost * 140L
            return (tapGapMs.first + b)..(tapGapMs.last + b)
        }

    /** 复查发现这一手没走成：下次点慢一点 */
    fun widenTapGap() {
        if (gapBoost < GAP_STEPS) {
            gapBoost++
            LogFile.w("AutoTap", "点击没生效，两次点击间隔加长到 ${tapGapNow.first}~${tapGapNow.last}ms")
        }
    }

    /** 走成了一次：回到最快的档位 */
    fun resetTapGap() {
        if (gapBoost != 0) {
            gapBoost = 0
            LogFile.w("AutoTap", "点击生效，间隔回到 ${tapGapMs.first}~${tapGapMs.last}ms")
        }
    }

    /** 单次按住的时长，太短（<40ms）部分机型会判成滑动而不是点击 */
    var holdMs: Long = 64L

    /** 走完一步后，留多久再抓帧复查（等动画彻底停） */
    var settleMs: Long = 600L

    /** 屏幕坐标下的两个落点：起点、终点。±8px 随机抖动，避免每次都点同一个像素 */
    fun points(grid: BoardGrid, from: Int, to: Int): Pair<PointF, PointF> {
        fun jitter(v: Int): Float = v + Random.nextFloat() * 16f - 8f
        val p1 = PointF(jitter(grid.xOf(from % 9)), jitter(grid.yOf(from / 9)))
        val p2 = PointF(jitter(grid.xOf(to % 9)), jitter(grid.yOf(to / 9)))
        return p1 to p2
    }

    /**
     * 走一步：点起点 → 随机隔 130~260ms → 点终点。
     * 回调 true 表示两次点击都发出去了（不代表棋真的走成了，调用方要复查盘面）。
     */
    fun playMove(grid: BoardGrid, from: Int, to: Int, onDone: (Boolean) -> Unit) {
        if (!enabled) {
            onDone(false)
            return
        }
        playMoveNow(grid, from, to, onDone)
    }

    /**
     * 不受「自动」开关限制地走一步（浮窗「帮我下」单步代走专用）。
     * 只要求无障碍服务还连着；连点两次的节奏、隐藏浮窗、回调语义都和 [playMove] 一样。
     */
    fun playMoveNow(grid: BoardGrid, from: Int, to: Int, onDone: (Boolean) -> Unit) {
        val s = svc
        if (s == null) {
            onDone(false)
            return
        }
        val (p1, p2) = points(grid, from, to)
        val main = Handler(Looper.getMainLooper())
        val gap = tapGapNow
        // 浮窗盖在棋盘右上角，棋子走到那一带时点击会打在浮窗上（实测会误触「自动」把循环关掉），
        // 所以落子这两下先把浮窗藏起来，点完再放回来
        FloatHost.pause()
        LogFile.w("AutoTap", "点击 (" + p1.x.toInt() + "," + p1.y.toInt() + ") → (" + p2.x.toInt() + "," + p2.y.toInt() + ") 间隔 ${gap.first}~${gap.last}ms")
        val gestureStart = System.currentTimeMillis()
        s.tap(p1.x, p1.y, holdMs) {
            main.postDelayed({
                s.tap(p2.x, p2.y, holdMs) {
                    LogFile.w("AutoTap", "点击手势完成 耗时=${System.currentTimeMillis() - gestureStart}ms（按住=${holdMs}ms，间隔档位=${gap.first}~${gap.last}ms，加长档=${gapBoost}）")
                    FloatHost.resume()
                    onDone(true)
                }
            }, Random.nextLong(gap.first, gap.last + 1))
        }
    }
}
