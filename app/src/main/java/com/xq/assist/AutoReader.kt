package com.xq.assist

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import xq.vision.BoardVision

/**
 * 免授权的读盘闭环：无障碍抓屏 → 位图转 ARGB 数组 → BoardVision 识别。
 *
 * 之所以不用 MediaProjection：它每次装包都要重新授权，且 ColorOS 会静默拦截；
 * 无障碍截图只需要一次「无障碍服务」授权，长期有效。
 *
 * 截图回调实测会**彻底不回来**（ColorOS 的 takeScreenshot 偶发吞掉回调），
 * 所以这里做了两道超时：4 秒没回结果就当成失败交给调用方重试，并强制恢复浮窗。
 * 没有这道兜底，一次丢帧就能让整局永久停摆（踩过两次）。
 */
object AutoReader {

    /**
     * 识别专用线程（一次只跑一个，避免抢 CPU）。
     * 优先级提到「显示级」：预判期间两个 Pikafish 实例（6+2 线程）会占满 8 个核，
     * 默认优先级的识别线程被挤到只剩一半速度（实测 1250ms → 3010ms）。
     */
    private val recExec = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread({
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY) } catch (_: Throwable) { }
            r.run()
        }, "board-vision")
    }

    data class Shot(
        val fen: String,
        val low: Int,
        val w: Int,
        val h: Int,
        val grid: BoardVision.Grid,
        /** 上一手是谁走的（JJ 的绿色光圈）：0=红 1=黑，-1=没看到光圈 */
        val glowSide: Int = -1
    )

    /** 上一帧棋盘区域的亮度指纹 + 交叉点指纹 + 当时的识别结果：像素没变就不必再识别一遍 */
    private class Cache(val rect: IntArray, val cols: Int, val fp: ByteArray, val cellFp: ByteArray, val shot: Shot)

    /** 整块指纹里允许「不一样」的采样点数（只用于诊断日志） */
    private const val PIXEL_TOL = 40

    /**
     * 交叉点指纹里允许「不一样」的采样点数。
     * 一个棋子挪一格会改 2 个交叉点 × 144 = 288 个采样点，60 是将近 5 倍的安全余量。
     */
    private const val CELL_TOL = 60

    @Volatile
    private var cache: Cache? = null

    /** 新开一局时清掉，避免拿上一局的盘面顶替 */
    fun resetCache() {
        cache = null
        val now = System.currentTimeMillis()
        headerFp = null
        footerFp = null
        footerMask = null
        headerChangedAt = now
        footerChangedAt = now
        redClockMoving = true
        blackClockMoving = true
        redClockSeen = false
        blackClockSeen = false
    }

    /** 棋盘区域按 3 取 1 的亮度指纹（0~255 存成 Byte） */
    private fun finger(px: IntArray, w: Int, h: Int, rect: IntArray): ByteArray? {
        val l = (rect[0].coerceAtLeast(0) / 3) * 3
        val t = (rect[1].coerceAtLeast(0) / 3) * 3
        val r = rect[2].coerceAtMost(w)
        val b = rect[3].coerceAtMost(h)
        val cols = (r - l) / 3
        val rows = (b - t) / 3
        if (cols <= 8 || rows <= 8) return null
        val out = ByteArray(cols * rows)
        var k = 0
        for (y in 0 until rows) {
            var p = (t + y * 3) * w + l
            for (x in 0 until cols) {
                val c = px[p]
                out[k++] = (((c shr 16 and 255) * 299 + (c shr 8 and 255) * 587 + (c and 255) * 114) / 1000).toByte()
                p += 3
            }
        }
        return out
    }

    /** 两个指纹里亮度差超过 24 的采样点数；长度不同返回 -1 */
    private fun diffCount(a: ByteArray, b: ByteArray): Int {
        if (a.size != b.size) return -1
        var n = 0
        for (i in a.indices) {
            val d = a[i].toInt() - b[i].toInt()
            if (d > 24 || d < -24) n++
        }
        return n
    }

    /**
     * 只看 90 个交叉点附近 36×36 的小方块（按 3 取 1 → 每格 144 个采样点）。
     * 判定「棋子有没有动」必须只看这里：棋盘区域里还有 JJ 的走子提示光标、计时器、
     * 边框等会自己动的东西，看整块会被它们骗过去（17:33 实测整块差值始终 > 40，闸门一次没生效）。
     */
    private fun cellFinger(px: IntArray, w: Int, h: Int, g: BoardVision.Grid): ByteArray? {
        val out = ByteArray(90 * 144)
        var k = 0
        for (r in 0 until 10) {
            for (c in 0 until 9) {
                val cx = g.xs[c]
                val cy = g.ys[r]
                var y = cy - 18
                while (y < cy + 18) {
                    var x = cx - 18
                    while (x < cx + 18) {
                        val v = if (x < 0 || y < 0 || x >= w || y >= h) 0 else px[y * w + x]
                        out[k++] = (((v shr 16 and 255) * 299 + (v shr 8 and 255) * 587 + (v and 255) * 114) / 1000).toByte()
                        x += 3
                    }
                    y += 3
                }
            }
        }
        return out
    }

    /** 整块指纹里差异落在哪个范围、差多少（诊断用） */
    private fun describeDiff(a: ByteArray, b: ByteArray, cols: Int): String {
        if (a.size != b.size || cols <= 0) return "尺寸不同"
        val rows = a.size / cols
        var minX = Int.MAX_VALUE; var maxX = -1; var minY = Int.MAX_VALUE; var maxY = -1
        var maxD = 0; var soft = 0
        for (i in a.indices) {
            val d = a[i].toInt() - b[i].toInt()
            val ad = if (d < 0) -d else d
            if (ad > 8) soft++
            if (ad > 24) {
                val x = i % cols
                val y = i / cols
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                if (ad > maxD) maxD = ad
            }
        }
        if (maxX < 0) return "无差异"
        return "包围盒 x=$minX..$maxX y=$minY..$maxY（共 ${cols}x$rows）最大亮度差=$maxD 弱差异(>8)=$soft"
    }

    /** 最近一次光圈扫描的诊断信息（给日志看） */
    @Volatile
    var lastGlow: String = ""

    /** 棋盘上沿以上那一栏（红方头像/名字/计时器）的上一帧指纹 */
    private var headerFp: ByteArray? = null

    /** 棋盘下沿以下那一栏（黑方头像/名字/计时器）的上一帧指纹 */
    private var footerFp: ByteArray? = null

    /** 上一次算下沿指纹时挖掉浮窗用的范围；浮窗挪了位置就得重建基线 */
    private var footerMask: android.graphics.Rect? = null

    /** 那一栏最近一次发生变化的时间 */
    @Volatile
    private var headerChangedAt = System.currentTimeMillis()

    @Volatile
    private var footerChangedAt = System.currentTimeMillis()

    /** 判定「计时器在走」的时间窗：最近这么多毫秒内那一栏变过就算在走 */
    private const val CLOCK_WINDOW = 1600L

    /** 那一栏里亮度差超过 24 的采样点数超过这个数才算「变了」（挡掉压缩噪声） */
    private const val CLOCK_TOL = 20

    /**
     * 红方 / 黑方那一栏最近 1.6 秒内有没有变过：变了说明那一方的计时器在走 = 轮到那一方。
     *
     * 这是「上一手光圈」之外的第二条独立信号。17:41 用户指出：光圈不一定有
     * （JJ 可能只亮几秒、也可能压根不亮），没光圈时以前只能干等 12 秒。
     * 计时器不用 OCR —— 比两次截图那一栏的像素就够了，数字一跳就会有一片像素变。
     */
    @Volatile
    var redClockMoving: Boolean = true
        private set

    @Volatile
    var blackClockMoving: Boolean = true
        private set

    /**
     * 这一局里有没有真的见过那一方的计时器跳字。
     * 没见过就不能拿「没动」当证据 —— 自由对局可能压根不显示计时器，
     * 那时「一直没动」会被误读成「对手早就走完了」。
     */
    @Volatile
    var redClockSeen: Boolean = false
        private set

    @Volatile
    var blackClockSeen: Boolean = false
        private set

    /**
     * 棋盘上沿以上 / 下沿以下区域按 4 取 1 的亮度指纹（0~255 存成 Byte）。
     * mask 里的采样点一律写 0：浮窗自己会刷字，不挖掉的话它一动就等于「计时器在走」。
     */
    private fun stripFinger(px: IntArray, w: Int, h: Int, y0: Int, y1: Int, mask: android.graphics.Rect?): ByteArray? {
        val top = y0.coerceAtLeast(0)
        val bot = y1.coerceAtMost(h)
        val cols = w / 4
        val rows = (bot - top) / 4
        if (cols <= 8 || rows <= 8) return null
        val out = ByteArray(cols * rows)
        var k = 0
        for (y in 0 until rows) {
            val sy = top + y * 4
            var p = sy * w
            for (x in 0 until cols) {
                val sx = x * 4
                val c = if (mask != null && mask.contains(sx, sy)) 0 else px[p]
                out[k++] = (((c shr 16 and 255) * 299 + (c shr 8 and 255) * 587 + (c and 255) * 114) / 1000).toByte()
                p += 4
            }
        }
        return out
    }

    private fun updateClocks(px: IntArray, w: Int, h: Int, g: BoardVision.Grid) {
        val now = System.currentTimeMillis()
        val hf = stripFinger(px, w, h, 0, g.ys[0] - 40, null)
        if (hf != null) {
            val old = headerFp
            if (old != null && old.size == hf.size && diffCount(old, hf) > CLOCK_TOL) {
                headerChangedAt = now
                redClockSeen = true
            }
            headerFp = hf
        }
        val mask = FloatHost.panelRect()
        if (mask != footerMask) {
            // 浮窗挪过位置：挖掉的采样点换了一批，旧基线不能比，重建一次
            footerMask = mask
            footerFp = null
            footerChangedAt = now
        }
        val ff = stripFinger(px, w, h, g.ys[9] + 40, h, mask)
        if (ff != null) {
            val old = footerFp
            if (old != null && old.size == ff.size && diffCount(old, ff) > CLOCK_TOL) {
                footerChangedAt = now
                blackClockSeen = true
            }
            footerFp = ff
        }
        val rm = now - headerChangedAt < CLOCK_WINDOW
        val bm = now - footerChangedAt < CLOCK_WINDOW
        if (rm != redClockMoving || bm != blackClockMoving) {
            LogFile.w(
                "AutoTap",
                "计时器：红方" + (if (rm) "在走" else "停了") + " 黑方" + (if (bm) "在走" else "停了") +
                    "（见过跳字 红=" + redClockSeen + " 黑=" + blackClockSeen + "）"
            )
        }
        redClockMoving = rm
        blackClockMoving = bm
    }

    /** FEN 里第 row 行第 col 列的棋子（空位返回 ' '）。大写=红 小写=黑 */
    private fun boardAt(fen: String, row: Int, col: Int): Char {
        var r = 0
        for (line in fen.substringBefore(' ').split('/')) {
            if (r == row) {
                var c = 0
                for (ch in line) {
                    if (ch.isDigit()) {
                        c += ch - '0'
                    } else {
                        if (c == col) return ch
                        c++
                    }
                }
                return ' '
            }
            r++
        }
        return ' '
    }

    /**
     * 找 JJ 标在「上一手」那子外面的亮绿环，返回上一手走子方（0=红 1=黑），找不到返回 -1。
     *
     * 17:43 实测（board_now.png）：光圈半径 60~80px（格宽 134.6），绿色像素 5200 个，
     * 全棋盘只此一处；判定用 g - max(r,b) > 60，没上一手标记时绿色像素为 0。
     * 棋盘背景是青蓝色（b >= g），不会被误判成绿。
     *
     * 用途：中途启动 / 连续 5 帧解释不了而重新对齐之后，差分给不出轮次，
     * 执黑会白等 12 秒「等红方先走」（17:41 用户反馈），靠这个能直接读出轮到谁。
     */
    private fun glowSide(px: IntArray, w: Int, h: Int, g: BoardVision.Grid, fen: String): Int {
        val x0 = (g.xs[0] - 60).coerceAtLeast(0)
        val x1 = (g.xs[8] + 60).coerceAtMost(w - 1)
        val y0 = (g.ys[0] - 60).coerceAtLeast(0)
        val y1 = (g.ys[9] + 60).coerceAtMost(h - 1)
        if (x1 <= x0 || y1 <= y0) { lastGlow = "范围无效"; return -1 }
        var n = 0
        var sx = 0L
        var sy = 0L
        var p = y0 * w + x0
        for (y in y0..y1) {
            var q = p
            for (x in x0..x1) {
                val c = px[q++]
                val r = c shr 16 and 255
                val gg = c shr 8 and 255
                val b = c and 255
                val m = if (r > b) r else b
                if (gg - m > 60) { n++; sx += x; sy += y }
            }
            p += w
        }
        if (n < 800) { lastGlow = "绿像素=$n（不够 800，没有上一手光圈）"; return -1 }
        val cx = sx.toDouble() / n
        val cy = sy.toDouble() / n
        val dx = (g.xs[8] - g.xs[0]) / 8.0
        val dy = (g.ys[9] - g.ys[0]) / 9.0
        if (dx <= 0 || dy <= 0) { lastGlow = "格距无效"; return -1 }
        val col = Math.round((cx - g.xs[0]) / dx).toInt()
        val row = Math.round((cy - g.ys[0]) / dy).toInt()
        if (col !in 0..8 || row !in 0..9) { lastGlow = "绿像素=$n 质心出界(" + cx.toInt() + "," + cy.toInt() + ")"; return -1 }
        val ch = boardAt(fen, row, col)
        if (ch == ' ') { lastGlow = "绿像素=$n 质心(" + cx.toInt() + "," + cy.toInt() + ") 落在空格 row=$row col=$col"; return -1 }
        val side = if (ch.isUpperCase()) 0 else 1
        lastGlow = "绿像素=$n 质心(" + cx.toInt() + "," + cy.toInt() + ") row=$row col=$col 子=$ch 上一手=" + (if (side == 0) "红" else "黑")
        return side
    }

    @Volatile
    private var busy = false

    @Volatile
    private var busyAt = 0L

    /**
     * 只要一张原始截图（不做识别）。用来「找按钮」——结算界面的「再来一局」在不同结果下
     * 上下差 80 多像素，写死坐标必然翻车，改成按颜色找那块绿色胶囊。
     */
    fun grabBitmap(onDone: (Bitmap?) -> Unit) {
        val svc = AutoTapService.current() ?: run { onDone(null); return }
        FloatHost.pause()
        val h = Handler(Looper.getMainLooper())
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        fun fin(b: Bitmap?) {
            if (!done.compareAndSet(false, true)) return
            FloatHost.resume()
            onDone(b)
        }
        h.postDelayed({ if (!done.get()) fin(null) }, 9000L)
        h.postDelayed({ svc.shoot { bmp -> fin(bmp) } }, 120L)
    }

    /** 上一帧读对时的网格（xs+ys 拼起来），下一帧优先用它，避免投影定位在残局盘面上跑偏 */
    @Volatile var stickyGrid: IntArray? = null

    /** 已经在读屏的时长（毫秒），没在读返回 0；给看门狗用 */
    fun stuckMs(): Long = if (busy) System.currentTimeMillis() - busyAt else 0L

    /** 强制放行：截图回调彻底不回来时用，避免整局停摆 */
    fun forceRelease() {
        busy = false
        FloatHost.resume()
    }

    /** 抓一帧并识别；回调只会在主线程调用一次（成功、失败、超时三选一） */
    fun readOnce(tpl: List<BoardVision.Template>, onResult: (Shot?, String) -> Unit) {
        // busy 卡死兜底：上一轮卡住超过 6 秒直接放行
        if (busy && System.currentTimeMillis() - busyAt > 11000L) {
            busy = false
            LogFile.w("AutoTap", "读屏卡死 11 秒，强制放行")
        }
        if (busy) { onResult(null, "正在读"); return }
        val svc = AutoTapService.current()
        if (svc == null) { onResult(null, "无障碍服务未开启"); return }

        busy = true
        busyAt = System.currentTimeMillis()
        val h = Handler(Looper.getMainLooper())
        val done = java.util.concurrent.atomic.AtomicBoolean(false)

        fun finish(shot: Shot?, detail: String) {
            if (!done.compareAndSet(false, true)) return
            busy = false
            LogFile.w("AutoTap", "读屏结束（$detail），恢复浮窗")
            // 记下棋盘范围：浮窗只要不压在这块区域上，抓屏时就不用藏，浮窗也就不会闪
            if (shot != null) {
                val g = shot.grid
                try {
                    FloatHost.boardRect = android.graphics.Rect(
                        g.xs[0] - 40, g.ys[0] - 40, g.xs[8] + 40, g.ys[9] + 40
                    )
                } catch (e: Throwable) {
                }
            }
            FloatHost.resume()
            onResult(shot, detail)
        }

        LogFile.w("AutoTap", "读屏开始")
        FloatHost.pause()

        // 超时兜底：4 秒没结果就报失败，让调用方重来
        h.postDelayed({
            if (!done.get()) {
                LogFile.w("AutoTap", "读屏超时 9 秒，放弃本帧")
                finish(null, "抓屏超时")
            }
        }, 9000L)

        h.postDelayed({
            svc.shoot { bmp ->
                if (bmp == null) { finish(null, "抓屏失败"); return@shoot }
                val w = bmp.width
                val hh = bmp.height
                val px = IntArray(w * hh)
                bmp.getPixels(px, 0, w, 0, 0, w, hh)
                bmp.recycle()
                // 识别要 1~1.5 秒，放主线程会把界面和超时计时器一起冻住
                recExec.execute {
                    // 像素闸门：棋盘区域跟上一帧几乎一样，就不必再识别（一次识别 1.2~3 秒）。
                    // 等对手走的时候每轮都要读屏，识别一次就把轮询周期撑到 1.8 秒；
                    // 跳过识别后一轮只要 200ms，对手落子能早 1 秒多被发现。
                    val c = cache
                    if (c != null) updateClocks(px, w, hh, c.shot.grid)
                    if (c != null) {
                        val fp = finger(px, w, hh, c.rect)
                        val cellFp = cellFinger(px, w, hh, c.shot.grid)
                        if (fp != null && cellFp != null) {
                            val n = diffCount(fp, c.fp)
                            val cn = diffCount(cellFp, c.cellFp)
                            if (cn in 0..CELL_TOL) {
                                LogFile.w("AutoTap", "棋子像素未变（交叉点差 $cn / 整块差 $n），沿用上一帧识别结果，跳过识别")
                                h.post { finish(c.shot, "ok-像素未变") }
                                return@execute
                            }
                            if (n in 0..PIXEL_TOL) {
                                // 交叉点变了但整块几乎没变：说明是棋子在动，识别是对的
                                LogFile.w("AutoTap", "棋子动了（交叉点差 $cn，整块差 $n），需要识别")
                            } else {
                                LogFile.w("AutoTap", "整块指纹差异大（$n 处）：${describeDiff(fp, c.fp, c.cols)}；交叉点差 $cn")
                            }
                        }
                    }
                    val t1 = System.currentTimeMillis()
                    LogFile.w("AutoTap", "识别开始 ${w}x$hh")
                    val shot = try {
                        val res = BoardVision.read(px, w, hh, tpl, stickyGrid)
                        if (res == null) null else Shot(res.fen, res.lowConfidence, w, hh, res.grid, glowSide(px, w, hh, res.grid, res.fen))
                    } catch (e: Throwable) {
                        LogFile.w("AutoTap", "识别异常：${e.message}")
                        null
                    }
                    LogFile.w("AutoTap", "识别结束 ${System.currentTimeMillis() - t1}ms  ${xq.vision.BoardVision.lastPhases}  光圈：$lastGlow")
                    if (shot != null) {
                        try {
                            val g = shot.grid
                            val rect = intArrayOf(g.xs[0] - 40, g.ys[0] - 40, g.xs[8] + 40, g.ys[9] + 40)
                            val fp = finger(px, w, hh, rect)
                            val cellFp = cellFinger(px, w, hh, g)
                            val cols = ((rect[2].coerceAtMost(w) - (rect[0].coerceAtLeast(0) / 3) * 3) / 3)
                            if (fp != null && cellFp != null) cache = Cache(rect, cols, fp, cellFp, shot)
                        } catch (e: Throwable) {
                        }
                    }
                    h.post { if (shot == null) finish(null, "没找到棋盘") else finish(shot, "ok") }
                }
            }
        }, 120L)
    }
}
