package com.xq.assist

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import xq.vision.BoardGrid
import xq.vision.jj.BoardRecheck
import xq.vision.jj.JjAnimationGate

/**
 * D1: 抓屏/读盘入口。识别核心已换成 JjVision（xq.vision.jj.JjEngine）。
 * Shot.fen 为 engineFen（红在下）；Shot.grid 为屏幕坐标 + flipped（JjVision.gridFromCorners）。
 * 旧 3.1 时钟（ClockJudge/ClockReader/牌/环）与像素指纹/滑窗 tracker 全部移除。
 */
object AutoReader {
    private const val TAG = "AutoReader"
    private const val BLACK_RETRY = 3
    private const val BLACK_GAP_MS = 220L
    private const val TIMEOUT_RETRY = 2
    /** 只约束「等系统回调交图」；图一旦交到手上，就必须交给识别器，不能因回调晚到而丢掉有效盘面。 */
    private const val COLD_CAPTURE_WAIT_MS = 45_000L
    private const val LOWCONF = 0.55f
    private const val MAX_DUMPS = 8

    data class Shot(
        val fen: String,            // engineFen：红永远在下（给引擎/Adviser）
        val low: Int,               // conf90 < 0.55 的格数
        val w: Int,
        val h: Int,
        val grid: BoardGrid, // 屏幕列行 + flipped
        val screenFen: String = "", // 屏幕原样 FEN（含走子方，仅调试）
        val mySide: String = "",    // "red"/"black"，process 的 mySide
        val recognized: Boolean = false,
        val stable: Boolean = false,
        val moveDetected: Boolean = false,
        val move: String = "",
        val detail: String = "",
        /** 产生这帧的截图序号；只在 AutoReader 内部用于确认像素快路对应的是同一张底图。 */
        val frameId: Long = 0L,
        /** 系统截图回调的时间（毫秒），用于区分「刚看到」与「想了几秒后才拿来点」。 */
        val capturedAt: Long = 0L
    )

    private var appCtx: Context? = null
    private var dumpDir: java.io.File? = null
    private var rawDiagDir: java.io.File? = null
    @Volatile private var lastRawDiagAt = 0L
    private var lastReadMs: Long = 0L

    private val recExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "auto-reader-jj").apply { isDaemon = true }
    }
    private val recBusy = AtomicBoolean(false)
    private val mainH = Handler(Looper.getMainLooper())
    private val dumpExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "fail-dump").apply { isDaemon = true }
    }
    private val dumpBusy = AtomicBoolean(false)
    @Volatile private var lastDumpAt = 0L

    private var busy = false
    private var busyAt = 0L
    @Volatile private var lastPx: IntArray? = null
    private var lastW = 0
    private var lastH = 0
    /** 抓屏复用缓冲：语义快路命中时不再每 150ms 新分配 14MB IntArray，减少等待期的 GC/内存带宽干扰。 */
    private var recheckBuf: IntArray? = null
    private val frameSeq = AtomicLong(0L)
    @Volatile private var lastFrameId = -1L
    /**
     * 最近一次「完整识别成功」的盘面。只有它对应的原始像素 lastPx 才能当等待期语义比较的基准。
     * 语义快路命中时故意不覆盖 lastPx：固定基准可避免连续动画逐帧漂移把真变化当成没变。
     */
    @Volatile private var lastRecognizedShot: Shot? = null
    /** 最近一次完整识别器的原始成功结果；绝不再把它和上层修正后的盘面混为一谈。 */
    @Volatile private var lastFullShot: Shot? = null

    fun reusableShot(): Shot? = lastRecognizedShot
    /**
     * 只登记 AutoDriver 刚确认过的「原始完整识别」帧；必须与完整识别器吐出的 FEN 完全一致。
     * 合成/还原后的盘面（如 restoreToBase）没有对应的真实像素，禁止拿它污染快路基准。
     */
    fun rememberReusable(shot: Shot) {
        val full = lastFullShot ?: return
        if (shot.recognized && shot.frameId > 0L && shot.frameId == lastFrameId &&
            shot.frameId == full.frameId && shot.fen == full.fen
        ) lastRecognizedShot = shot
    }

    /**
     * verify 已经把「对手应招后的盘面」读出来、并用合法着法验证过了。
     * 以前这个结果只用来改状态，随后 step() 还要重新抓屏识别一次同样的一帧
     * （真机 14:35:28.814 已验证对手应招，直到 14:35:30.501 才重新读到并开始思考，白等 1.69 秒）。
     * 这里把验证过的帧直接交给下一次 readOnce，省掉这一次重复抓屏。
     */
    @Volatile private var injectedShot: Shot? = null

    fun injectNext(shot: Shot) { injectedShot = shot }
    fun clearInjected() { injectedShot = null }

    /** D2/界面标定入口：抓一帧（不读盘），交给 JjVision.learnFrom。 */
    fun grabBitmap(onDone: (Bitmap?) -> Unit) {
        grabBitmapEx { b, _ -> onDone(b) }
    }

    /** 同上，多带回失败原因：无障碍服务未连接 / 抓屏超时 / 抓屏失败。 */
    fun grabBitmapEx(onDone: (Bitmap?, String) -> Unit) {
        val svc = AutoTapService.current()
        if (svc == null) {
            mainH.post { onDone(null, "无障碍服务未连接") }
            return
        }
        FloatHost.pause()
        val h = mainH
        val done = AtomicBoolean(false)
        fun fin(b: Bitmap?, why: String) {
            if (!done.compareAndSet(false, true)) return
            h.post {
                try { FloatHost.resume() } catch (_: Throwable) {}
                onDone(b, why)
            }
        }
        h.postDelayed({ fin(null, "抓屏超时") }, 9000L)
        h.postDelayed({
            try {
                svc.shoot { bmp -> fin(bmp, if (bmp == null) "抓屏失败" else "") }
            } catch (_: Throwable) { fin(null, "抓屏失败") }
        }, 120L)
    }

    fun loadSkin(ctx: Context) {
        appCtx = ctx.applicationContext ?: ctx
        dumpDir = java.io.File(appCtx!!.filesDir, "jj_fail_frames")
        rawDiagDir = java.io.File(appCtx!!.filesDir, "jj_raw_diag")
        JjVision.attach(appCtx!!)
    }

    fun resetCache() { injectedShot = null; lastFrameId = -1L; lastRecognizedShot = null; lastFullShot = null }
    fun resetTracker() { injectedShot = null; lastFrameId = -1L; lastRecognizedShot = null; lastFullShot = null }

    fun isBusy(): Boolean = busy
    fun stuckMs(): Long = if (busy) System.currentTimeMillis() - busyAt else 0L

    fun forceRelease() {
        busy = false
        try { FloatHost.resume() } catch (_: Throwable) {}
    }

    fun dumpLastFrame(why: String) {
        val px = lastPx ?: return
        val w = lastW; val h = lastH
        if (w <= 0 || h <= 0 || px.size < w * h) return
        dumpFailFrame(px, w, h, why)
    }

    /**
     * 失败帧留证：一律丢后台线程。主线程做 /storage 删除 + PNG 压缩，存储吃紧时 File.delete 卡死
     * 会把整个主线程（浮窗/自动都在这）拖住（真机 Watchdog 卡住 174 秒就是这里）。
     * 限制：8 秒最多一张、并发只留一张、最多 [MAX_DUMPS] 张、半分辨率 JPEG。
     */
    private fun dumpFailFrame(px: IntArray, w: Int, h: Int, why: String) {
        val dir = dumpDir ?: return
        val now = System.currentTimeMillis()
        if (now - lastDumpAt < 8000L) return
        if (!dumpBusy.compareAndSet(false, true)) return
        lastDumpAt = now
        try {
            dumpExec.execute { writeFailFrame(dir, px, w, h, why, now) }
        } catch (_: Throwable) {
            dumpBusy.set(false)
        }
    }

    private fun writeFailFrame(dir: java.io.File, px: IntArray, w: Int, h: Int, why: String, now: Long) {
        try {
            dir.mkdirs()
            val files = (dir.listFiles() ?: emptyArray())
                .filter { it.name.endsWith(".jpg") || it.name.endsWith(".png") }
                .sortedBy { it.lastModified() }
            var keep = files.size
            for (f0 in files) {
                if (keep < MAX_DUMPS) break
                if (f0.delete()) keep-- else break   // 删不掉就停：原版 while(size>=20) 删不掉会死循环
            }
            // 诊断用：保留全分辨率（半分辨率 JPEG 重放识别结果和真机不一致，定不了位）
            val full = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
            val f = java.io.File(dir, "fail-$now.jpg")
            java.io.FileOutputStream(f).use { out -> full.compress(Bitmap.CompressFormat.JPEG, 88, out) }
            full.recycle()
            android.util.Log.w(TAG, "dumpFailFrame $why -> ${f.absolutePath}")
        } catch (e: Throwable) {
            android.util.Log.w(TAG, "dumpFailFrame failed: ${e.message}")
        } finally {
            dumpBusy.set(false)
        }
    }

    private fun isAllBlack(bmp: Bitmap): Boolean {
        val w = bmp.width; val h = bmp.height
        if (w <= 0 || h <= 0) return true
        val stepX = (w / 64).coerceAtLeast(1)
        val stepY = (h / 64).coerceAtLeast(1)
        var max = 0
        var sum = 0L
        var n = 0L
        val row = IntArray(w)
        var y = 0
        while (y < h) {
            try { bmp.getPixels(row, 0, w, 0, y, w, 1) } catch (_: Throwable) { return true }
            var x = 0
            while (x < w) {
                val p = row[x]
                val lum = (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 151 + (p and 0xFF) * 28) shr 8
                if (lum > max) max = lum
                sum += lum; n++
                x += stepX
            }
            y += stepY
        }
        val mean = if (n > 0) sum / n else 0
        return max < 8 || (mean < 6 && max < 20)
    }

    /**
     * 无损原始诊断帧：黑卒格复核结论可疑时，把 AutoTap 拿到的原始像素存 PNG（不降采样、不 JPEG）。
     * 用于离线逐像素复现「黑车被认成黑卒」。8 秒最多一张、后台线程、只留最近 12 张。
     */
    private fun dumpRawDiag(px: IntArray, w: Int, h: Int, why: String) {
        val dir = rawDiagDir ?: return
        val now = System.currentTimeMillis()
        if (now - lastRawDiagAt < 8000L) return
        if (!dumpBusy.compareAndSet(false, true)) return
        lastRawDiagAt = now
        try {
            dumpExec.execute {
                try {
                    dir.mkdirs()
                    val files = (dir.listFiles() ?: emptyArray()).filter { it.name.endsWith(".png") }.sortedBy { it.lastModified() }
                    var keep = files.size
                    for (f0 in files) {
                        if (keep < 12) break
                        if (f0.delete()) keep-- else break
                    }
                    val full = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
                    val f = java.io.File(dir, "raw-$now.png")
                    java.io.FileOutputStream(f).use { out -> full.compress(Bitmap.CompressFormat.PNG, 100, out) }
                    full.recycle()
                    LogFile.w(TAG, "原始诊断帧已存 ${f.name} 原因=$why")
                } catch (e: Throwable) {
                    android.util.Log.w(TAG, "dumpRawDiag failed: ${e.message}")
                } finally {
                    dumpBusy.set(false)
                }
            }
        } catch (_: Throwable) {
            dumpBusy.set(false)
        }
    }

    private fun retryGap(attempt: Int): Long = BLACK_GAP_MS shl attempt.coerceIn(0, 2)

    /**
     * 读一帧。onResult(shot, detail)：
     * detail 为 "ok"/"读稳" 等见下方 — 失败文本："正在读"、"无障碍服务未开启"、"未标定角点，请先点标定"、
     * "抓屏超时"、"抓屏失败"、"抓屏全黑"、"横屏帧 …"、"系统提示窗遮挡-跳过"、"ok-槽满丢弃"、"识别异常: …"、"没找到棋盘"。
     * 成功时 shot.fen 是 engineFen（红在下），shot.grid 是屏幕坐标 + flipped。
     */
    /** 无 ctx 版本（用最近的 loadSkin/attach 的 context，适配 FloatPanel 里 `AutoReader.readOnce { shot, detail -> }`）。 */
    fun readOnce(onResult: (Shot?, String) -> Unit) = readOnce(null, false, null, onResult)

    /**
     * @param allowProvisional 自动下棋专用：引擎判定「超编/位置非法」而不算 recognized 的帧，
     *   仍把它的候选盘面（engineFen）以 detail=判读不稳定 交给上层，由 AutoDriver.legalize
     *   结合上一手盘面推断修复。其它调用方（求招/顾问/界面）保持原样只收合法盘面。
     */
    fun readOnce(
        ctx: Context?,
        allowProvisional: Boolean = false,
        fastBase: Shot? = null,
        onResult: (Shot?, String) -> Unit
    ) {
        val c = ctx ?: appCtx
        if (c == null) { onResult(null, "没有应用上下文"); return }
        val injected = injectedShot
        if (injected != null) {
            injectedShot = null
            onResult(injected, "ok")
            return
        }
        if (appCtx == null) loadSkin(c) else JjVision.attach(c)
        val h = Handler(Looper.getMainLooper())
        if (busy) {
            if (System.currentTimeMillis() - busyAt > 8000L) forceRelease()
            else { onResult(null, "正在读"); return }
        }
        if (!JjVision.hasCorners()) { onResult(null, "未标定角点，请先点标定"); return }
        val svc = AutoTapService.current()
        if (svc == null) {
            // 无障碍服务没连着：最多等 3 秒看它会不会自己连回来，然后如实回「无障碍服务未开启」。
            // 以前这里把唯一回调挂起等 60 秒，期间其它调用方一律只收到「正在读」——
            // 界面看起来就是「点自动卡住、点浮窗按钮全都没反应」。
            val waitStart = System.currentTimeMillis()
            val tick = object : Runnable {
                override fun run() {
                    if (AutoTapService.current() != null) {
                        readOnce(c, allowProvisional, fastBase, onResult)
                        return
                    }
                    if (System.currentTimeMillis() - waitStart > 3000L) {
                        onResult(null, "无障碍服务未开启")
                        return
                    }
                    mainH.postDelayed(this, 250L)
                }
            }
            mainH.postDelayed(tick, 250L)
            return
        }

        busy = true
        busyAt = System.currentTimeMillis()
        val readStart = busyAt
        // 暖读等回调的耐心：ColorOS 偶尔会把 takeScreenshot 的回调弄丢。原来等满 6000ms 才重试，
        // 表现就是「对面走完、轮到我方时纯卡 6 秒」（2026-12-31 15:03 / 15:08 两次实测 5990/5975ms）。
        // 正常一帧 30~200ms，1.5s 还没回来基本就是丢了；丢了的旧请求晚到时回调照样能用（见下）。
        val captureWaitMs = if (lastReadMs == 0L || FloatHost.wasHiddenForShot()) COLD_CAPTURE_WAIT_MS
                     else (lastReadMs * 2 + 800L).coerceIn(1500L, COLD_CAPTURE_WAIT_MS)
        var finished = false
        var got = false
        var timeoutRetry = 0
        var deadlineGen = 0
        var curAttempt = 0
        var onCaptureLost: () -> Unit = {}

        fun finish(shot: Shot?, detail: String) {
            if (finished) return
            finished = true
            deadlineGen++
            busy = false
            try {
                if (shot != null) {
                    lastReadMs = (System.currentTimeMillis() - readStart).coerceAtLeast(1L)
                    val g = shot.grid
                    if (g.xs.size == 9 && g.ys.size == 10) {
                        try {
                            FloatHost.boardRect = android.graphics.Rect(
                                g.xs[0] - 40, g.ys[0] - 40, g.xs[8] + 40, g.ys[9] + 40
                            )
                        } catch (_: Throwable) {}
                    }
                    lastPx = lastPx
                }
                FloatHost.resume()
            } catch (_: Throwable) {}
            onResult(shot, detail)
        }

        fun armTimeout(ms: Long) {
            val gen = ++deadlineGen
            h.postDelayed({
                if (finished || gen != deadlineGen || got) return@postDelayed
                if (timeoutRetry < TIMEOUT_RETRY) {
                    timeoutRetry++
                    armTimeout(ms)
                    onCaptureLost()
                } else {
                    finish(null, "抓屏超时")
                }
            }, ms)
        }

        fun shootAgain(attempt: Int) {
            if (finished) return
            curAttempt = attempt
            val cap = System.currentTimeMillis()
            try {
                svc.shoot { bmp ->
                    if (finished) { try { bmp?.recycle() } catch (_: Throwable) {}; return@shoot }
                    if (bmp == null) {
                        if (attempt < BLACK_RETRY) h.postDelayed({ shootAgain(attempt + 1) }, retryGap(attempt))
                        else finish(null, "抓屏失败")
                        return@shoot
                    }
                    if (isAllBlack(bmp)) {
                        try { bmp.recycle() } catch (_: Throwable) {}
                        if (attempt < BLACK_RETRY) h.postDelayed({ shootAgain(attempt + 1) }, retryGap(attempt))
                        else finish(null, "抓屏全黑")
                        return@shoot
                    }
                    val w = bmp.width; val hh = bmp.height
                    if (w > hh) {
                        try { bmp.recycle() } catch (_: Throwable) {}
                        finish(null, "横屏帧 ${w}x$hh，请把手机转回竖屏")
                        return@shoot
                    }
                    got = true
                    deadlineGen++
                    // 系统投屏偶尔会在看门狗已经重试后才把第一张图送回来。此时回调里的 bmp 是
                    // 真实的完整帧（还要过下面的全黑/横屏检查），只是到得晚。旧逻辑在这里按
                    // 「cap-readStart > budget」直接回收并报「预算用完」，把明明可识别的帧扔了，
                    // 上层只能干等重拍；识别完成后的 elapsed>budget 检查又会二次丢弃有效结果。
                    // 等待时长只用于看门狗（armTimeout，只在还没拿到图时生效），已交图就只认像素。
                    val lateMs = cap - readStart
                    if (lateMs > captureWaitMs) {
                        LogFile.w(TAG, "截图迟到 ${lateMs}ms（等待上限 ${captureWaitMs}ms），像素有效，继续识别")
                    }
                    val scratch = recheckBuf?.takeIf { it.size >= w * hh }
                        ?: IntArray(w * hh).also { recheckBuf = it }
                    try {
                        bmp.getPixels(scratch, 0, w, 0, 0, w, hh)
                    } catch (e: Throwable) {
                        try { bmp.recycle() } catch (_: Throwable) {}
                        finish(null, "抓屏失败")
                        return@shoot
                    }
                    try { bmp.recycle() } catch (_: Throwable) {}
                    val gotPixelsAt = System.currentTimeMillis()
                    // 出招前复查快路：只证明「这一帧与产生 fastBase 的那一帧，棋子占位与字面仍一致」。
                    // 光晕/闪光的个别像素变化不算盘面变化；占位/字形有变或基帧已过期就照常完整识别。
                    val base = fastBase
                    if (base != null && base.frameId > 0L && base.frameId == lastFrameId) {
                        val oldPx = lastPx
                        val check = if (oldPx != null) BoardRecheck.inspect(
                            oldPx, lastW, lastH, scratch, w, hh, base.grid
                        ) else null
                        if (check?.unchanged == true) {
                            val fastDoneAt = System.currentTimeMillis()
                            h.post {
                                if (finished) return@post
                                // 命中也不替换 lastPx：始终拿完整识别的原始基准比较，防止连续动画累计漂移。
                                LogFile.w(TAG, "语义快路命中：${check.reason} 耗时=${fastDoneAt - cap}ms（取像素=${gotPixelsAt - cap} 比对=${fastDoneAt - gotPixelsAt}）")
                                finish(base.copy(capturedAt = fastDoneAt), "屏面未变")
                            }
                            return@shoot
                        }
                        if (check != null) LogFile.w(TAG, "语义快路未命中：${check.reason}")
                    }
                    if (!recBusy.compareAndSet(false, true)) {
                        finish(null, "ok-槽满丢弃")
                        return@shoot
                    }
                    // 完整识别会异步读这块像素，必须拿独立副本；快路命中/槽满丢弃都不分配。
                    val px = scratch.copyOf(w * hh)
                    recExec.execute {
                        var shot: Shot? = null
                        var detail = "没找到棋盘"
                        var dbg = ""
                        var diag = ""
                        try {
                            // 吃子发光横跨多格时，识别器仍可能凑出一个「合法」假盘面。
                            // 在识别前就认出明显特效并直接等下一帧；不能让它进入修补/差分，
                            // 更不能因为连续几张特效帧都读歪而停掉整个自动。
                            if (JjAnimationGate.isCaptureEffect(px, w, hh)) {
                                detail = JjAnimationGate.DETAIL
                            } else {
                            val res = JjVision.read(appCtx, px, w, hh, false)
                            val fen = res.engineFen
                            val sf = res.fen
                            dbg = res.dbg
                            diag = res.diag
                            // 非法帧的 engineFen 只在引擎判非法时才会被填写（见 JjEngine.process），
                            // 所以「有 engineFen 但不是 recognized」= 可交给上层试修复的候选盘面。
                            if ((res.recognized || (allowProvisional && !res.recognized)) && fen.isNotBlank()) {
                                val low = res.conf90?.count { it < LOWCONF } ?: 0
                                val g = JjVision.gridFromCorners(JjVision.flipped())
                                shot = Shot(
                                    fen = fen, low = low, w = w, h = hh, grid = g,
                                    screenFen = sf, mySide = res.mySide,
                                    recognized = res.recognized, stable = res.stable,
                                    moveDetected = res.moveDetected, move = res.move,
                                    detail = if (res.recognized) "ok" else "未稳定",
                                    frameId = frameSeq.incrementAndGet(), capturedAt = cap
                                )
                                detail = if (res.recognized) "ok" else "判读不稳定"
                            } else if (res.recognized) {
                                detail = "判读不稳定"
                            } else {
                                detail = "没找到棋盘"
                            }
                            }
                        } catch (e: Throwable) {
                            detail = "识别异常: ${e.javaClass.simpleName}: ${e.message}"
                        } finally {
                            recBusy.set(false)
                        }
                        // 引擎判定编码非法时就打（包括 detail=ok 但给出的盘面其实不合法的帧）
                        if (dbg.isNotEmpty()) {
                            try { LogFile.w(TAG, "识别诊断($detail) $dbg") } catch (_: Throwable) {}
                        }
                        // 只在复核结果可疑或这一帧本身没读稳时落日志：正常对局里每个黑卒每帧都打一遍
                        // 会把日志刷爆（实测 2 分钟 80 多行）。face=ok 却仍是卒，说明内圈已指向车但
                        // 改判没生效，是最关键的诊断样本，必须留日志并抓原始帧。
                        val suspect = diag.contains("face=margin:") || diag.contains("face=low:") || diag.contains("face=m1:") ||
                            diag.contains("face=noCtr:") || diag.contains("face=noShift:") || diag.contains("face=altInk:") ||
                            diag.contains("face=far:") || diag.contains("face=ddx:") || diag.contains("face=ok:") ||
                            diag.contains("recenter=1")
                        if (diag.isNotEmpty() && (suspect || detail != "ok")) {
                            try { LogFile.w(TAG, "卒位复核($detail) $diag") } catch (_: Throwable) {}
                        }
                        h.post {
                            if (finished) return@post
                            if (shot != null) {
                                lastFullShot = shot
                                lastPx = px; lastW = w; lastH = hh
                                if (shot.frameId > 0L) lastFrameId = shot.frameId
                            }
                            if (shot == null || dbg.isNotEmpty()) dumpFailFrame(px, w, hh, if (dbg.isNotEmpty()) "$detail/非法码" else detail)
                            if (suspect) dumpRawDiag(px, w, hh, "可疑卒位")
                            finish(shot, detail)
                        }
                    }
                }
            } catch (e: Throwable) {
                finish(null, "抓屏失败")
            }
        }

        onCaptureLost = { shootAgain(curAttempt + 1) }
        FloatHost.pause()
        armTimeout(captureWaitMs)
        // 系统提示窗（“保持开启”等）遮挡：等它消失再抓，最多跳过 8 次
        // dismissPromptAsync 在 AutoTapService 内
        AutoTapService.dismissPromptAsync { hit ->
            if (finished) return@dismissPromptAsync
            val since = System.currentTimeMillis() - AutoTapService.lastPromptDismissMs
            val wait = when {
                hit -> 900L
                since in 0..1200L -> 1200L - since
                else -> 0L
            }
            h.postDelayed({
                if (finished) return@postDelayed
                val sysWinAge = System.currentTimeMillis() - AutoTapService.sysWinAtMs
                val stillUp = AutoTapService.lastPromptDismissMs < AutoTapService.sysWinAtMs
                val ageOk = sysWinAge in 0..8000L
                if (ageOk && stillUp) {
                    // 确认是系统提示窗挡住，等一会儿再拍
                    h.postDelayed({ if (!finished) shootAgain(0) }, 350L)
                } else {
                    shootAgain(0)
                }
            }, wait)
        }
    }
}
