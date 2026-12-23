package com.xq.assist

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import xq.vision.BoardGrid
import xq.vision.jj.JjEngine
import xq.vision.jj.JjLearnResult
import xq.vision.jj.JjProcess

/**
 * D1: 识别核心从旧 BoardVision/PieceNet 切到 xq.vision.jj.JjEngine。
 * 像素一律是 Bitmap.getPixels 得到的 IntArray ARGB（866x变高 屏幕坐标）。
 * 角点持久化在 SharedPreferences("jj_vision") 的 "jj_corners"（8 个 float: TL,TR,BR,BL 屏幕坐标）。
 */
object JjVision {
    private const val TAG = "JjVision"
    private const val PREF = "jj_vision"
    private const val KEY = "jj_corners"
    private const val KEY_VER = "jj_ver"
    private const val VER = 10
    private const val TPL_FILE = "jj_templates.bin"

    private val lock = Any()
    private val engineLock = Any()
    private val engine = JjEngine()

    @Volatile private var appCtx: Context? = null
    @Volatile private var corners: FloatArray? = null
    @Volatile private var tplLoaded = false

    /** 主线程可调；幂等。 */
    fun attach(ctx: Context) {
        val app = ctx.applicationContext ?: ctx
        synchronized(lock) {
            if (appCtx === app && corners != null) return
            appCtx = app
            migrateOldCorners(app)
            if (!tplLoaded) loadTemplatesLocked(app)
            if (corners == null) loadLocked(app)
            android.util.Log.i(TAG, "模板就绪 共 " + engine.templateCount + " 条")
        }
    }

    /** 启动时读回上次「学开局」存下的本机模板；没有就继续用内置模板。 */
    private fun loadTemplatesLocked(app: Context) {
        tplLoaded = true
        try {
            val n = synchronized(engineLock) { engine.attachLearnedTemplates(java.io.File(app.filesDir, TPL_FILE)) }
            android.util.Log.i(TAG, "本机模板加载 " + n + " 条，当前共 " + engine.templateCount)
        } catch (e: Throwable) {
            android.util.Log.w(TAG, "load templates failed: ${e.message}")
        }
    }

    /**
     * 0.3.6 及以前手动标定时准星用屏幕坐标画在视图本地坐标上（浮窗带偏移时会画歪），那时存下的四角可能不准。
     * 首次跑 0.3.7 时清掉旧角点，让用户重新走「自动定位」。
     */
    private fun migrateOldCorners(app: Context) {
        try {
            val p = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            if (p.getInt(KEY_VER, 0) < VER) {
                p.edit().remove(KEY).putInt(KEY_VER, VER).apply()
            }
        } catch (_: Throwable) {
        }
    }

    private fun loadLocked(app: Context) {
        val raw = try {
            app.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null)
        } catch (e: Throwable) { null } ?: return
        val c = parse(raw) ?: return
        try {
            val ok = synchronized(engineLock) { engine.setCorners(c.copyOf()) }
            if (ok) corners = c
        } catch (e: Throwable) {
            android.util.Log.w(TAG, "load corners failed: ${e.message}")
        }
    }

    private fun parse(raw: String): FloatArray? {
        val parts = raw.split(',')
        if (parts.size != 8) return null
        val out = FloatArray(8)
        for (i in 0 until 8) {
            val v = parts[i].trim().toFloatOrNull() ?: return null
            if (v.isNaN() || v.isInfinite()) return null
            out[i] = v
        }
        return out
    }

    private fun ensure(): Context? {
        val app = appCtx
        if (app != null && corners != null) return app
        if (app != null) synchronized(lock) { if (corners == null) loadLocked(app) }
        return appCtx
    }

    private fun hasCornersLocked(): Boolean {
        val app = appCtx
        if (app != null && corners == null) loadLocked(app)
        return corners != null
    }

    /** 主线程可调。 */
    fun hasCorners(): Boolean = synchronized(lock) { hasCornersLocked() }

    /** 当前角点副本（TL,TR,BR,BL 的 x,y），没有则 null。 */
    fun corners(): FloatArray? = synchronized(lock) { corners?.copyOf() }

    fun flipped(): Boolean = engine.flipped

    /**
     * 保存 4 角并生效，同时写 SharedPreferences("jj_vision" / "jj_corners"，8 个 float 逗号分隔)。
     * 返回 engine.setCorners 的校验结果；校验失败不落盘。
     */
    fun setCorners(c: FloatArray): Boolean {
        if (c.size != 8) return false
        for (v in c) if (v.isNaN() || v.isInfinite()) return false
        val copy = c.copyOf()
        return synchronized(lock) {
            val ok = try { synchronized(engineLock) { engine.setCorners(copy) } } catch (e: Throwable) {
                android.util.Log.w(TAG, "setCorners failed: ${e.message}"); false
            }
            if (!ok) return false
            corners = copy
            val app = appCtx
            if (app != null) {
                if (!tplLoaded) loadTemplatesLocked(app)
                try {
                    app.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                        .putString(KEY, copy.joinToString(","))
                        .commit()
                } catch (e: Throwable) {
                    android.util.Log.w(TAG, "save corners failed: ${e.message}")
                }
            }
            true
        }
    }

    /** D2 Calib 用：8 个 float（TL.x,TL.y,TR.x,TR.y,BR.x,BR.y,BL.x,BL.y）。 */
    fun setCorners(
        x0: Float, y0: Float, x1: Float, y1: Float,
        x2: Float, y2: Float, x3: Float, y3: Float
    ): Boolean = setCorners(floatArrayOf(x0, y0, x1, y1, x2, y2, x3, y3))

    /** 清掉标定；之后 hasCorners()=false，read/learnFrom 都拒绝执行。 */
    fun clearCorners() {
        synchronized(lock) {
            corners = null
            try { synchronized(engineLock) { engine.setCorners(FloatArray(0)) } } catch (_: Throwable) {}
            val app = appCtx
            if (app != null) {
                try {
                    app.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(KEY).commit()
                } catch (_: Throwable) {}
            }
        }
    }

    /** 子代理约定：read(ctx, px, w, h, live)。ctx 可空（null 时沿用上次 attach 的 context）。 */
    fun read(ctx: Context?, px: IntArray, w: Int, h: Int, live: Boolean = false): JjProcess {
        if (ctx != null) attach(ctx)
        ensure()
        if (!hasCorners()) return JjProcess()
        if (w <= 0 || h <= 0 || px.size < w * h) return JjProcess()
        return try {
            // 每次完整读屏都从干净状态识别。共享 JjEngine 的帧间低置信合并会被一帧动画误读污染，
            // 之后即使画面清楚也持续吐出旧错盘；上层自动驱动自己做跨帧确认。
            synchronized(engineLock) { engine.processFresh(px, w, h, live, System.currentTimeMillis(), true) }
        } catch (e: Throwable) {
            android.util.Log.w(TAG, "read failed: ${e.message}")
            JjProcess()
        }
    }

    /**
     * 全自动标定：按当前帧自动找棋盘 9 列 10 行的格心网格，成功就落盘四角（四角格心）。
     * 只改角点，不学开局底图；调用方仍需让用户摆成开局再点「标定」学底图。
     */
    fun autoCalibrate(px: IntArray, w: Int, h: Int): xq.vision.jj.JjAutoGridResult {
        val r = try {
            xq.vision.jj.JjAutoGrid.detect(px, w, h)
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "autoCalibrate failed: ${t.message}")
            return xq.vision.jj.JjAutoGridResult(false, 0.0, 0.0, 0.0, 0.0, 0, 0, "异常 ${t.message}")
        }
        if (!r.ok) return r
        val c = r.corners()
        val saved = try { setCorners(c) } catch (t: Throwable) {
            android.util.Log.w(TAG, "autoCalibrate setCorners failed: ${t.message}"); false
        }
        return if (saved) r else xq.vision.jj.JjAutoGridResult(false, r.x0, r.dx, r.y0, r.dy, r.colHits, r.rowHits, "保存四角失败")
    }

    /** D2 标定用：开局点「标定」后拿一帧调这里学模板（返回 learned/ok 等由界面判成功与否）。 */
    fun learnFrom(px: IntArray, w: Int, h: Int): JjLearnResult {
        val app = ensure()
        if (!hasCorners() || w <= 0 || h <= 0 || px.size < w * h) return failLearn()
        return try {
            val r = synchronized(engineLock) { engine.learnBoard(px, w, h) }
            // 学开局成功后把本机模板写盘：重启后直接可用，不用再摆开局点「标定」
            if (r.ok && app != null) {
                try {
                    val ok = synchronized(engineLock) { engine.saveLearnedTemplates(java.io.File(app.filesDir, TPL_FILE)) }
                    android.util.Log.i(TAG, "本机模板保存 " + ok + " 条数=" + engine.templateCount)
                } catch (e: Throwable) {
                    android.util.Log.w(TAG, "save templates failed: ${e.message}")
                }
            }
            r
        } catch (e: Throwable) {
            android.util.Log.w(TAG, "learnFrom failed: ${e.message}")
            failLearn()
        }
    }

    private fun failLearn() = JjLearnResult(
        learned = false, warmThreshold = 0f, templateCount = 0, verifyDiff = 0,
        ok = false, isOpening = false, flipped = engine.flipped, mySide = engine.mySide,
        diffNormal = 0, diffFlipped = 0, bottomRed = 0, bottomBlack = 0,
        topRed = 0, topBlack = 0
    )

    /** 屏幕列行坐标 + flipped；BoardGrid 语义见 engine/src/main/kotlin/xq/vision/BoardGrid.kt。 */
    fun gridFromCorners(flipped: Boolean): BoardGrid {
        val c = synchronized(lock) { corners?.copyOf() }
            ?: return BoardGrid(IntArray(9), IntArray(10), flipped)
        val xs = IntArray(9)
        val ys = IntArray(10)
        // 透视棋盘：列 x 随行变、行 y 随列变，取棋盘中线（v=0.5 / u=0.5）处代表值，误差 ±5px 以内
        for (col in 0 until 9) {
            val u = col / 8.0
            xs[col] = Math.round(xq.vision.jj.JjGridMap.map(c, u, 0.5)[0]).toInt()
        }
        for (row in 0 until 10) {
            val v = row / 9.0
            ys[row] = Math.round(xq.vision.jj.JjGridMap.map(c, 0.5, v)[1]).toInt()
        }
        return BoardGrid(xs, ys, flipped)
    }

    /** 180 个 float 屏幕坐标（90 格 × (x,y)），没标定返回空。 */
    fun points(): FloatArray {
        if (!hasCorners()) return FloatArray(0)
        return try { synchronized(engineLock) { engine.gridPoints() } } catch (_: Throwable) { FloatArray(0) }
    }

    /**
     * 浮窗遮挡：按 gridPoints 每格半径 cellSize*0.34 与 rect 相交算 BooleanArray(90) 调 engine.setOccluded(null=清)。
     */
    fun occludeFrom(rect: Rect?) {
        if (!hasCorners()) { try { synchronized(engineLock) { engine.setOccluded(null) } } catch (_: Throwable) {}; return }
        if (rect == null || rect.isEmpty) {
            try { synchronized(engineLock) { engine.setOccluded(null) } } catch (_: Throwable) {}
            return
        }
        val pts = try { synchronized(engineLock) { engine.gridPoints() } } catch (_: Throwable) { FloatArray(0) }
        val n = pts.size / 2
        if (n <= 0) { try { synchronized(engineLock) { engine.setOccluded(null) } } catch (_: Throwable) {}; return }
        var sum = 0.0
        var cnt = 0
        for (r in 0 until 10) {
            for (col in 0 until 9) {
                val i = r * 9 + col
                if (i >= n) break
                val x = pts[i * 2].toDouble()
                val y = pts[i * 2 + 1].toDouble()
                if (col + 1 < 9 && i + 1 < n) {
                    val dx = pts[(i + 1) * 2] - x
                    val dy = pts[(i + 1) * 2 + 1] - y
                    sum += kotlin.math.sqrt(dx * dx + dy * dy); cnt++
                }
                if (r + 1 < 10 && i + 9 < n) {
                    val dx = pts[(i + 9) * 2] - x
                    val dy = pts[(i + 9) * 2 + 1] - y
                    sum += kotlin.math.sqrt(dx * dx + dy * dy); cnt++
                }
            }
        }
        val cell = if (cnt > 0) (sum / cnt).toFloat() else 40f
        val rad = cell * 0.34
        val mask = BooleanArray(90)
        val l = rect.left.toDouble(); val t = rect.top.toDouble()
        val rr = rect.right.toDouble(); val b = rect.bottom.toDouble()
        for (i in 0 until minOf(90, n)) {
            val x = pts[i * 2].toDouble()
            val y = pts[i * 2 + 1].toDouble()
            val dx = when {
                x < l -> l - x
                x > rr -> x - rr
                else -> 0.0
            }
            val dy = when {
                y < t -> t - y
                y > b -> y - b
                else -> 0.0
            }
            val d = kotlin.math.sqrt(dx * dx + dy * dy)
            mask[i] = d <= rad
        }
        try { synchronized(engineLock) { engine.setOccluded(mask) } } catch (e: Throwable) {
            android.util.Log.w(TAG, "occludeFrom failed: ${e.message}")
        }
    }

    /**
     * 便捷：直接从 Bitmap 读盘（内部 getPixels → read）。D2/界面兜底用。
     */
    fun readBitmap(ctx: Context?, bmp: Bitmap, live: Boolean = false): JjProcess {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        return read(ctx, px, w, h, live)
    }

    /** 便捷：直接从 Bitmap 学模板。 */
    fun learnBitmap(bmp: Bitmap): JjLearnResult {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        return learnFrom(px, w, h)
    }
}
