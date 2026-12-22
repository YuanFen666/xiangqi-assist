package xq.vision.jj

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 模板候选（JS: {key,score}） */
internal class JjAlt(val key: String, val score: Double)

/** matchCell 返回（JS: {key,score,warmRatio,alts}） */
internal class JjMatch(val key: String, val score: Double, val warmRatio: Double, val alts: List<JjAlt>? = null)

/** 归一化后的模板实例（JS: {w,r,i,_ni}） */
internal class JjTpl(val key: String, val w: FloatArray, val r: FloatArray, val i: FloatArray?, var ni: Int = -1)

/**
 * 识别器（逐行移植 vendor/jjcheat/src/vision/recognizer.js 的 BoardRecognizer）。
 * 像素入参：px IntArray ARGB（0xAARRGGBB），w×h。
 */
class JjRecognizer(corners: FloatArray, enableLowConfRefine: Boolean = true) {
    /** 8 个数：[x00,y00, x10,y10, x11,y11, x01,y01] 左上、右上、右下、左下 */
    var corners: FloatArray = corners.copyOf()
    var cellRadiusRatio: Float = 0.34f
    var scoreMode: String = "mass"
    var massK: Float = 0.70f
        set(value) {
            field = value
            massKD = value.toDouble()
        }
    internal var massKD: Double = 0.70
    var bgModel: JjBgModel? = null
    var occluded: BooleanArray? = null
    var occludedCount = 0
    var pipOverlap = false
    var lastConf: FloatArray? = null
    var lastRanked: Array<Array<String>>? = null
    val enableLowConfRefine: Boolean = enableLowConfRefine

    // 调试/内部状态
    var lastRefined = 0
    var lastRecentered = 0
    /** 每格黑车复核结论（诊断用）：为什么保留/改成车 */
    var lastDarkDiag: Array<String?> = arrayOfNulls(90)
        private set
    /** 黑子内圈亮面复核结果：该格重采样后是否明确匹配到车模板。只改最终兵/卒代码，不回写原始样本。 */
    private val faceRook = BooleanArray(90)
    var lastPts: FloatArray? = null
    var lastCell = 0f
    var lastRadius = 0f
    var lastGain = 0f
    var pipRect: IntArray? = null   // [x0,y0,x1,y1] 或 null

    /** 径向权重（中心高、边缘低），24×24 高斯，float32 逐步取整与 JS 一致 */
    val patchWeights: FloatArray

    /** key -> 归一化模板列表；key 按 1..14 升序（JS for-in 对整数键按数值升序） */
    private var templates: LinkedHashMap<String, List<JjTpl>>
    private var templateKeys: List<String>

    val templateCount: Int
        get() = templateKeys.sumOf { templates[it]!!.size }

    /** 内置模板（从 JjTemplates 来），本机学到的模板只追加不改它 */
    private val builtinTemplates: LinkedHashMap<String, List<JjTpl>>
    private var learnedTplCount = 0
    // 只有从磁盘读回过本机学习模板（真机标定/学习过开局）才放开 0~2 行的内圈改判。
    // JjVerify 的旧七图是现场 learnBoard 后立刻分类，learnedTplCount 也会 >0，但它们
    // 是卡通/合成棋子，内圈复核误报多；用「是否持久化模板」区分真机与旧离线样本。
    private var persistedLearned = false

    init {
        val pw = JjTemplates.PW
        val w = FloatArray(pw * pw)
        var sum = 0.0
        val half = (pw - 1) / 2.0
        for (py in 0 until pw) {
            for (px in 0 until pw) {
                val dx = (px - half) / half
                val dy = (py - half) / half
                val v = exp(-(dx * dx + dy * dy) * 1.2)
                w[py * pw + px] = v.toFloat()
                sum += v
            }
        }
        for (i in w.indices) w[i] = (w[i].toDouble() / sum).toFloat()
        patchWeights = w

        // _buildBuiltinTemplates：从 JjTemplates.ITEMS 分桶 + 归一化
        val raw = LinkedHashMap<String, MutableList<JjTpl>>()
        for (it in JjTemplates.ITEMS) {
            val nw = normalizePatch(it.w)
            val nr = normalizePatch(it.r)
            if (nw == null || nr == null) continue
            val ni = normalizePatch(it.i)
            val list = raw.getOrPut(it.key) { ArrayList() }
            list.add(JjTpl(it.key, nw, nr, ni))
        }
        val ordered = LinkedHashMap<String, List<JjTpl>>()
        val keys = raw.keys.sortedBy { it.toIntOrNull() ?: Int.MAX_VALUE }
        for (k in keys) {
            ordered[k] = raw[k]!!
        }
        builtinTemplates = ordered
        templates = ordered
        templateKeys = keys
    }

    /**
     * 用开局帧里「与开局表一致」的格子学本机模板（适配本机分辨率/主题/JPEG 压缩）。
     * stats 下标是屏幕格序；flippedNow 时屏幕 (r,c) 对应标准开局格 (9-r, 8-c)。
     * 只学 clsCodes[sq] == 开局表[标准格] 的棋子，避免把已走动的子学成开局位置的模板。
     * 返回本次学到的模板数。
     */
    fun learnTemplatesFromOpening(
        stats: Array<JjSample>, startMap: IntArray, flippedNow: Boolean, clsCodes: IntArray
    ): Int {
        val learned = LinkedHashMap<String, MutableList<JjTpl>>()
        var cnt = 0
        for (sq in 0 until 90) {
            val r = sq / 9
            val c = sq % 9
            val std = if (flippedNow) (9 - r) * 9 + (8 - c) else sq
            val code = if (std in startMap.indices) startMap[std] else 0
            if (code == 0) continue
            if (clsCodes.size <= sq || clsCodes[sq] != code) continue
            val s = stats[sq]
            val pw = s.patchW ?: continue
            val pr = s.patchR ?: continue
            val pi = s.patchI ?: continue
            val nw = normalizePatch(pw) ?: continue
            val nr = normalizePatch(pr) ?: continue
            val ni = normalizePatch(pi) ?: continue
            learned.getOrPut(code.toString()) { ArrayList() }.add(JjTpl(code.toString(), nw, nr, ni))
            cnt++
        }
        if (cnt == 0) return 0
        val groups = LinkedHashMap<String, MutableList<JjTpl>>()
        for ((k, l) in learned) groups[k] = l
        learnedGroups = groups
        applyLearned(groups)
        return cnt
    }

    /** 本机学到的模板（key -> 列表）。学开局后覆盖；保存/加载都用它 */
    private var learnedGroups: LinkedHashMap<String, MutableList<JjTpl>> = LinkedHashMap()

    /** 把「内置模板 + 本机学到的模板」合成当前使用的 templates/templateKeys。 */
    private fun applyLearned(groups: LinkedHashMap<String, MutableList<JjTpl>>) {
        val merged = LinkedHashMap<String, MutableList<JjTpl>>()
        for (k in builtinTemplates.keys) merged[k] = ArrayList(builtinTemplates[k]!!)
        for ((k, l) in groups) merged.getOrPut(k) { ArrayList() }.addAll(l)
        val keys = merged.keys.sortedBy { it.toIntOrNull() ?: Int.MAX_VALUE }
        val ordered = LinkedHashMap<String, List<JjTpl>>()
        for (k in keys) ordered[k] = merged[k]!!
        templates = ordered
        templateKeys = keys
        learnedTplCount = groups.values.sumOf { it.size }
    }

    /**
     * 把本机学到的模板写盘（重启后不用再学开局）。
     * 格式：魔数 0x4A6A5431 + 模板总数 + 每条（key UTF、长度、w/r/i 三组 float）。
     */
    fun saveLearned(file: java.io.File): Boolean {
        val groups = learnedGroups
        if (groups.isEmpty()) return false
        return try {
            java.io.DataOutputStream(java.io.BufferedOutputStream(java.io.FileOutputStream(file))).use { out ->
                out.writeInt(MAGIC)
                out.writeInt(groups.values.sumOf { it.size })
                for ((k, l) in groups) for (t in l) {
                    out.writeUTF(k)
                    out.writeInt(t.w.size)
                    for (v in t.w) out.writeFloat(v)
                    for (v in t.r) out.writeFloat(v)
                    val ink = t.i ?: FloatArray(t.w.size)
                    for (v in ink) out.writeFloat(v)
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** 读回保存过的本机模板并与内置模板合并。文件不存在 / 损坏返回 0。 */
    fun loadLearned(file: java.io.File): Int {
        if (!file.isFile) return 0
        return try {
            val groups = LinkedHashMap<String, MutableList<JjTpl>>()
            java.io.DataInputStream(java.io.BufferedInputStream(java.io.FileInputStream(file))).use { inp ->
                if (inp.readInt() != MAGIC) return 0
                val total = inp.readInt()
                if (total <= 0 || total > 4096) return 0
                for (n in 0 until total) {
                    val key = inp.readUTF()
                    val len = inp.readInt()
                    if (len != JjTemplates.PW * JjTemplates.PW) return 0
                    val w = FloatArray(len); for (i in 0 until len) w[i] = inp.readFloat()
                    val r = FloatArray(len); for (i in 0 until len) r[i] = inp.readFloat()
                    val ink = FloatArray(len); for (i in 0 until len) ink[i] = inp.readFloat()
                    groups.getOrPut(key) { ArrayList() }.add(JjTpl(key, w, r, ink))
                }
            }
            if (groups.isEmpty()) return 0
            learnedGroups = groups
            applyLearned(groups)
            persistedLearned = true
            learnedGroups.values.sumOf { it.size }
        } catch (_: Throwable) {
            0
        }
    }

    companion object {
        private const val MAGIC = 0x4A6A5431
    }

    /** bundle.js setScoreMode 语义：'mass' / 'mass:0.70' / 'dot' / 'f1' */
    fun setScoreMode(mode: String): Boolean {
        val parts = mode.split(":")
        scoreMode = parts[0]
        if (parts.size > 1) {
            val k = parts[1].toDoubleOrNull()
            if (k != null) {
                massKD = k
                massK = k.toFloat()
            }
        }
        return scoreMode == parts[0]
    }

    /** 90 个交叉点的像素坐标，FloatArray(180)：pts[sq*2], pts[sq*2+1]（单应映射，支持梯形透视） */
    fun gridPoints(): FloatArray {
        val pts = FloatArray(180)
        for (r in 0 until 10) {
            val v = r / 9.0
            for (c in 0 until 9) {
                val u = c / 8.0
                val p = JjGridMap.map(corners, u, v)
                val i = (r * 9 + c) * 2
                pts[i] = p[0].toFloat()
                pts[i + 1] = p[1].toFloat()
            }
        }
        return pts
    }

    /** 相邻交叉点距离（像素） */
    fun cellSize(pts: FloatArray): Float = cellSizeD(pts).toFloat()

    internal fun cellSizeD(pts: FloatArray): Double {
        val dx = pts[2].toDouble() - pts[0].toDouble()
        val dy = pts[3].toDouble() - pts[1].toDouble()
        return hypot(dx, dy)
    }

    fun estimateGain(px: IntArray, w: Int, h: Int, pts: FloatArray): Float = estimateGainD(px, w, h, pts).toFloat()

    /** 按帧估计亮度增益（参考亮度 150，夹在 0.55~1.9） */
    internal fun estimateGainD(px: IntArray, w: Int, h: Int, pts: FloatArray): Double {
        var sum = 0.0
        var n = 0
        val step = 3.0
        for (sq in 0 until 90) {
            val cx = pts[sq * 2].toDouble()
            val cy = pts[sq * 2 + 1].toDouble()
            var dy = -7.0
            while (dy <= 7.0) {
                val y = Math.round(cy + dy)
                if (y < 1L || y >= (h - 1).toLong()) {
                    dy += step
                    continue
                }
                var dx = -7.0
                while (dx <= 7.0) {
                    val x = Math.round(cx + dx)
                    if (x >= 1L && x < (w - 1).toLong()) {
                        val p = px[y.toInt() * w + x.toInt()]
                        sum += 0.299 * ((p shr 16) and 0xFF) + 0.587 * ((p shr 8) and 0xFF) + 0.114 * (p and 0xFF)
                        n++
                    }
                    dx += step
                }
                dy += step
            }
        }
        if (n < 50) return 1.0
        val meanL = sum / n
        if (!(meanL > 20.0)) return 1.0
        var g = 150.0 / meanL
        if (g < 0.55) g = 0.55
        if (g > 1.9) g = 1.9
        return g
    }

    fun sampleCell(
        px: IntArray, w: Int, h: Int, cx: Float, cy: Float, radius: Float,
        wantPatch: Boolean, gain: Float
    ): JjSample = sampleCellD(px, w, h, cx.toDouble(), cy.toDouble(), radius.toDouble(), wantPatch, gain.toDouble())

    /** 单格采样（double 坐标 / double 增益，和 JS 完全一致的运算精度） */
    internal fun sampleCellD(
        px: IntArray, w: Int, h: Int, cx: Double, cy: Double, radius: Double,
        wantPatch: Boolean, gain: Double
    ): JjSample {
        val g: Double = if (gain > 0.0) gain else 1.0
        var n = 0
        var sumL = 0.0
        var red = 0.0; var dark = 0.0; var bright = 0.0; var warm = 0.0; var skipped = 0
        var ink = 0.0; var redInk = 0.0; var darkInk = 0.0
        var coreN = 0; var coreInk = 0; var coreRedInk = 0; var coreDarkInk = 0
        val PW = JjTemplates.PW
        var patchW: FloatArray? = null
        var patchR: FloatArray? = null
        var patchI: FloatArray? = null
        var patchValid: ByteArray? = null

        if (wantPatch) {
            val pW = FloatArray(PW * PW)
            val pR = FloatArray(PW * PW)
            val pI = FloatArray(PW * PW)
            val pV = ByteArray(PW * PW)
            patchW = pW; patchR = pR; patchI = pI; patchValid = pV
            val span = radius * 2.0
            val stepPx = span / PW
            val halfP = (PW - 1) / 2.0
            val subOff = stepPx * 0.25
            for (py in 0 until PW) {
                for (pxi in 0 until PW) {
                    val bx = cx - radius + (pxi + 0.5) * stepPx
                    val by = cy - radius + (py + 0.5) * stepPx
                    val du = (pxi - halfP) / halfP
                    val dv = (py - halfP) / halfP
                    val rr = sqrt(du * du + dv * dv)
                    val inCore = (py >= 6 && py <= 17 && pxi >= 6 && pxi <= 17)
                    var okN = 0
                    var wN = 0; var rN = 0; var iN = 0; var riN = 0; var diN = 0
                    var lSum = 0.0
                    var redN = 0; var darkN = 0; var brightN = 0; var warmN = 0
                    for (si in 0 until 4) {
                        val sxL = Math.round(bx + (if (si == 0 || si == 2) -subOff else subOff))
                        val syL = Math.round(by + (if (si < 2) -subOff else subOff))
                        if (sxL < 1L || syL < 1L || sxL >= (w - 1).toLong() || syL >= (h - 1).toLong()) continue
                        val idx = syL.toInt() * w + sxL.toInt()
                        val p0 = px[idx]
                        var R = ((p0 shr 16) and 0xFF).toDouble()
                        var G = ((p0 shr 8) and 0xFF).toDouble()
                        var B = (p0 and 0xFF).toDouble()
                        if (g != 1.0) {
                            R = if (R * g > 255.0) 255.0 else (R * g).toInt().toDouble()
                            G = if (G * g > 255.0) 255.0 else (G * g).toInt().toDouble()
                            B = if (B * g > 255.0) 255.0 else (B * g).toInt().toDouble()
                        }
                        // 纯绿像素过滤
                        if (G > R + 30 && G > B + 30 && G > 90) continue
                        // 白色高亮圈
                        if (R > 200 && G > 200 && B > 200) continue
                        // 外圈红色高亮圈
                        if (rr > 0.66 && R > 150 && G < 125 && (R - G) > 60) continue

                        val L = 0.299 * R + 0.587 * G + 0.114 * B
                        val rb = R - B
                        okN++
                        lSum += L
                        if (rb > 22 && R > 80) { warmN++; wN++ }
                        if (R > 85 && (R - G) > 45 && rb > 45) { redN++; rN++ }
                        if (L < 72) darkN++
                        if (L > 178) brightN++
                        val isRedInk = (R > 95 && G < 115 && (R - G) > 55 && (R - B) > 65)
                        val isDarkInk = (L < 85) && !isRedInk
                        if (isRedInk || isDarkInk) iN++
                        if (isRedInk) riN++
                        if (isDarkInk) diN++
                    }
                    if (okN == 0) {
                        skipped++
                        continue
                    }
                    val inv = 1.0 / okN
                    val idx2 = py * PW + pxi
                    pV[idx2] = 1
                    pW[idx2] = if (wN * 2 >= okN) 255f else 0f
                    pR[idx2] = if (rN * 2 >= okN) 255f else 0f
                    pI[idx2] = if (iN * 2 >= okN) 255f else 0f

                    sumL += lSum * inv
                    n++
                    red += redN * inv
                    dark += darkN * inv
                    bright += brightN * inv
                    warm += warmN * inv
                    ink += iN * inv
                    redInk += riN * inv
                    darkInk += diN * inv
                    if (inCore) {
                        coreN++
                        if (iN * 2 >= okN) coreInk++
                        if (riN * 2 >= okN) coreRedInk++
                        if (diN * 2 >= okN) coreDarkInk++
                    }
                }
            }
        } else {
            val step = max(1.0, floor(radius / 5.0))
            val r2 = radius * radius
            var dy = -radius
            while (dy <= radius) {
                var dx = -radius
                while (dx <= radius) {
                    if (dx * dx + dy * dy <= r2) {
                        val x = Math.round(cx + dx)
                        val y = Math.round(cy + dy)
                        if (x >= 1L && y >= 1L && x < (w - 1).toLong() && y < (h - 1).toLong()) {
                            val p0 = px[y.toInt() * w + x.toInt()]
                            var R = ((p0 shr 16) and 0xFF).toDouble()
                            var G = ((p0 shr 8) and 0xFF).toDouble()
                            var B = (p0 and 0xFF).toDouble()
                            if (g != 1.0) {
                                R = if (R * g > 255.0) 255.0 else (R * g).toInt().toDouble()
                                G = if (G * g > 255.0) 255.0 else (G * g).toInt().toDouble()
                                B = if (B * g > 255.0) 255.0 else (B * g).toInt().toDouble()
                            }
                            if (G > R + 30 && G > B + 30 && G > 90) {
                                skipped++
                            } else if (R > 200 && G > 200 && B > 200) {
                                skipped++
                            } else {
                                val L = 0.299 * R + 0.587 * G + 0.114 * B
                                sumL += L
                                n++
                                val rb = R - B
                                if (R > 85 && (R - G) > 45 && rb > 45) red++
                                if (L < 72) dark++
                                if (L > 178) bright++
                                if (rb > 26 && R > 85) warm++

                                val isRedInk = (R > 95 && G < 115 && (R - G) > 55 && (R - B) > 65)
                                val isDarkInk = (L < 85) && !isRedInk
                                if (isRedInk || isDarkInk) ink++
                                if (isRedInk) redInk++
                                if (isDarkInk) darkInk++
                            }
                        }
                    }
                    dx += step
                }
                dy += step
            }
        }

        val denom = if (n > 0) n.toDouble() else 1.0
        val coreDen = if (coreN != 0) coreN.toDouble() else 1.0
        val s = JjSample()
        val mMeanL = sumL / denom
        val mRedR = red / denom
        val mDarkR = dark / denom
        val mBrightR = bright / denom
        val mWarmR = warm / denom
        val mInkR = ink / denom
        val mRedInkR = redInk / denom
        val mDarkInkR = darkInk / denom
        val mInkCoreR = coreInk / coreDen
        val mRedInkCoreR = coreRedInk / coreDen
        val mDarkInkCoreR = coreDarkInk / coreDen
        s.meanL = mMeanL.toFloat(); s.dMeanL = mMeanL
        s.redR = mRedR.toFloat(); s.dRedR = mRedR
        s.darkR = mDarkR.toFloat(); s.dDarkR = mDarkR
        s.brightR = mBrightR.toFloat(); s.dBrightR = mBrightR
        s.warmR = mWarmR.toFloat(); s.dWarmR = mWarmR
        s.inkR = mInkR.toFloat(); s.dInkR = mInkR
        s.redInkR = mRedInkR.toFloat(); s.dRedInkR = mRedInkR
        s.darkInkR = mDarkInkR.toFloat(); s.dDarkInkR = mDarkInkR
        s.inkCoreR = mInkCoreR.toFloat(); s.dInkCoreR = mInkCoreR
        s.redInkCoreR = mRedInkCoreR.toFloat(); s.dRedInkCoreR = mRedInkCoreR
        s.darkInkCoreR = mDarkInkCoreR.toFloat(); s.dDarkInkCoreR = mDarkInkCoreR
        s.coreN = coreN
        s.n = n
        s.skipped = skipped
        s.patchW = patchW
        s.patchR = patchR
        s.patchI = patchI
        s.patchValid = patchValid
        s.hasD = true
        return s
    }

    /** 全盘采样，返回 90 个格子的特征 */
    fun sampleAll(px: IntArray, w: Int, h: Int, wantPatch: Boolean): Array<JjSample> {
        java.util.Arrays.fill(faceRook, false)
        java.util.Arrays.fill(lastDarkDiag, null)
        lastRecentered = 0
        val pts = gridPoints()
        val cellD = cellSizeD(pts)
        val ratioD = if (cellRadiusRatio == 0.34f) 0.34 else cellRadiusRatio.toDouble()
        val radiusD = max(3.0, Math.round(cellD * ratioD).toDouble())
        val gainD = estimateGainD(px, w, h, pts)

        val out = Array(90) { JjSample() }
        for (sq in 0 until 90) {
            out[sq] = sampleCellD(
                px, w, h, pts[sq * 2].toDouble(), pts[sq * 2 + 1].toDouble(),
                radiusD, wantPatch, gainD
            )
        }
        lastPts = pts
        lastCell = cellD.toFloat()
        lastRadius = radiusD.toFloat()
        lastGain = gainD.toFloat()

        // 画中画浮窗（App 画的洋红边框）盖住的格子整格作废
        val pr = findPipRect(px, w, h)
        pipRect = pr
        val occ = BooleanArray(90)
        var occN = 0
        if (pr != null) {
            val pad = cellD * 0.5
            for (sq in 0 until 90) {
                val cx = pts[sq * 2].toDouble()
                val cy = pts[sq * 2 + 1].toDouble()
                if (cx >= pr[0] - pad && cx <= pr[2] + pad && cy >= pr[1] - pad && cy <= pr[3] + pad) {
                    occ[sq] = true
                    occN++
                }
            }
        }
        occluded = occ
        occludedCount = occN
        pipOverlap = occN > 0

        if (wantPatch && enableLowConfRefine) {
            refineLowConfidence(out, px, w, h, pts, cellD, radiusD, gainD)
        }
        // ★ 黑子「内圈亮面」复核：黑子外圈 3D 倒角把最外层木色圆环往下多带出 5~7px，
        //   真实字面中心比单应格点偏上约 5px。固定半径采样会把黑车「車」切偏认成卒。
        //   只对「低置信 + 暗墨迹 + 首猜是兵/卒」的黑子做二次复核，不碰其他格子，保持原有识别结果稳定。
        if (wantPatch) refineDarkFaces(out, px, w, h, pts, cellD, radiusD, gainD, occ)
        return out
    }

    /** 黑子低置信「兵/卒」复核：把该格移到内圈亮面中心重采样，记录是否明确指向车。只记录建议，最终由 classifyByTemplate 改代码，避免影响样本数值与超编修复。 */
    private fun refineDarkFaces(out: Array<JjSample>, px: IntArray, w: Int, h: Int, pts: FloatArray, cellD: Double, radiusD: Double, gainD: Double, occ: BooleanArray) {
        for (sq in 0 until 90) {
            if (occ[sq]) continue
            val s0 = out[sq]
            if (s0.warmRD() < 0.50 || s0.inkRD() < 0.08) continue   // 必须真的是有子的格子（空格背景不碰）
            if (s0.darkInkRD() < 0.08 || s0.redInkRD() > 0.03) continue
            val m0 = matchCell(s0)
            if (m0.key != "14" && m0.key != "7") continue      // 首猜是兵/卒
            if (m0.score >= 0.62) { lastDarkDiag[sq] = "hi:${m0.key}:${m0.score}"; continue } // 高置信兵/卒不动
            val cx0 = pts[sq * 2].toDouble(); val cy0 = pts[sq * 2 + 1].toDouble()
            val ctr0 = JjAutoGrid.pieceCenter(px, w, h, cx0, cy0, cellD, true)
            if (ctr0 == null) { lastDarkDiag[sq] = "noCtr:${m0.key}:${m0.score}"; continue }
            val ctr = ctr0
            val ddx = ctr[0] - cx0; val ddy = ctr[1] - cy0
            if (abs(ddx) < 1.0 && abs(ddy) < 1.0) { lastDarkDiag[sq] = "noShift:${m0.key}:${m0.score}"; continue }       // 字面中心没偏，不折腾
            if (abs(ddx) > 0.5 * cellD || abs(ddy) > 0.5 * cellD) { lastDarkDiag[sq] = "far:${m0.key}:${m0.score}:$ddx:$ddy"; continue }
            // 真机黑车的内圈中心几乎正对格心竖轴（|ddx| 0.1~1.1px，只有竖直方向偏上 5~6px）；
            // 旧皮肤 2D 棋子的「卒」被棋子中心检测拉到旁边笔画后 |ddx| 达 4.8~6.2px，
            // 复核会误命中车模板。用横向偏移 2.5px 把两类分开，避免把真卒改成车。
            if (abs(ddx) > 2.5) { lastDarkDiag[sq] = "ddx:${m0.key}:${m0.score}:$ddx:$ddy"; continue }
            val alt = sampleCellD(px, w, h, ctr[0], ctr[1], radiusD, true, gainD)
            if (alt.darkInkRD() < 0.08 || alt.redInkRD() > 0.03) { lastDarkDiag[sq] = "altInk:${m0.key}:${m0.score}:$ddx:$ddy"; continue }
            val m1 = matchCell(alt)
            if (m1.key != "5" && m1.key != "12") { lastDarkDiag[sq] = "m1:${m0.key}:${m0.score}:$ddx:$ddy:${m1.key}:${m1.score}"; continue }       // 复核后必须明确是车
            val alts1 = m1.alts ?: continue
            var second = 0.0
            // 红车(5)和黑车(12)字面都是「車」，黑车字面在暖光下常同时命中红车模板；
            // 两者属于同一「车」字族，不能把另一颜色的车当成竞争者来压分差。
            // 真正的竞争者是最佳非车模板（兵/卒、马、炮、象…）。
            for (a in alts1) {
                if (a.key == "5" || a.key == "12") continue
                if (a.score > second) second = a.score.toDouble()
            }
            val ms = m1.score.toDouble()
            if (ms < 0.40) { lastDarkDiag[sq] = "low:${m0.key}:${m0.score}:$ddx:$ddy:${m1.key}:${ms}"; continue }
            // 2026-12-19 第二局真机原始帧：黑车退到第 5 行、内圈复核后车 0.4344 / 最佳非车 0.3952，
            // 分差 0.0392，被旧的 0.05 门槛挡掉，结果仍当卒且判成非法兵位，连续重读 9 次后自停。
            // 真车帧的分差分布：0.0392~0.0843；动画残影帧只有 0.0082。门槛取 0.03 留出区分余量。
            if (ms - second < 0.03) { lastDarkDiag[sq] = "margin:${m0.key}:${m0.score}:$ddx:$ddy:${m1.key}:${ms}:$second"; continue }                    // 至少领先最佳非车模板 0.03
            faceRook[sq] = true
            lastDarkDiag[sq] = "ok:${m0.key}:${m0.score}:$ddx:$ddy:${m1.key}:${ms}:$second"
        }
    }

    /** 浮窗洋红边框检测（recognizer.js findPipRect） */
    private fun findPipRect(px: IntArray, w: Int, h: Int): IntArray? {
        var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
        var n = 0
        var y = 0
        while (y < h) {
            val base = y * w
            var x = 0
            while (x < w) {
                val p = px[base + x]
                val R = (p shr 16) and 0xFF
                val G = (p shr 8) and 0xFF
                val B = p and 0xFF
                if (R > 175 && G < 105 && B > 175) {
                    n++
                    if (x < x0) x0 = x
                    if (x > x1) x1 = x
                    if (y < y0) y0 = y
                    if (y > y1) y1 = y
                }
                x += 2
            }
            y += 2
        }
        if (n < 100) return null
        val rw = x1 - x0
        val rh = y1 - y0
        if (rw < 70 || rh < 40) return null
        if (rw > w * 0.9 && rh > h * 0.6) return null

        fun edgeCount(ax: Int, ay: Int, bx: Int, by: Int): Int {
            var c = 0
            for (t in 0..24) {
                val x = Math.round(ax + (bx - ax) * t / 24.0)
                val y = Math.round(ay + (by - ay) * t / 24.0)
                if (x < 1L || y < 1L || x >= (w - 1).toLong() || y >= (h - 1).toLong()) continue
                val p = px[y.toInt() * w + x.toInt()]
                val R = (p shr 16) and 0xFF
                val G = (p shr 8) and 0xFF
                val B = p and 0xFF
                if (R > 160 && G < 120 && B > 160) c++
            }
            return c
        }
        if (edgeCount(x0, y0, x1, y0) < 16) return null
        if (edgeCount(x0, y1, x1, y1) < 16) return null
        if (edgeCount(x0, y0, x0, y1) < 12) return null
        if (edgeCount(x1, y0, x1, y1) < 12) return null
        return intArrayOf(x0, y0, x1, y1)
    }

    /** 低置信度格子多尺度 + 多偏移重采样（返回被修正的格数） */
    fun refineLowConfidence(
        stats: Array<JjSample>, px: IntArray, w: Int, h: Int, pts: FloatArray,
        cell: Double, radius: Double, gain: Double
    ): Int {
        var fixed = 0
        var budget = 18
        val OFFS = intArrayOf(-1, 0, 1)
        val SCALES = doubleArrayOf(0.90, 0.95, 1.05, 1.10, 1.20, 1.30)

        var sq = 0
        while (sq < 90 && budget > 0) {
            val s = stats[sq]
            if (s.patchW == null) {
                sq++; continue
            }
            val warm = s.warmRD()
            val inkCore = s.inkCoreRD()
            if (warm < 0.24 && inkCore < 0.10) {
                sq++; continue
            }

            val m0 = matchCell(s)
            if (m0.score < 0.10) {
                sq++; continue
            }
            val m0margin = if (m0.alts != null && m0.alts.size > 1) (m0.alts[0].score - m0.alts[1].score) else 9.0
            val skipGate = if (learnedTplCount > 0) 0.75 else 0.62
            if (m0.key != "E" && m0.score >= skipGate && m0margin >= 0.10) {
                sq++; continue
            }

            budget--
            val cx = pts[sq * 2].toDouble()
            val cy = pts[sq * 2 + 1].toDouble()
            val off = cell * 0.055
            var bestStats = s
            var bestScore = if (m0.key == "E") -2.0 else m0.score

            var ox = 0; var oy = 0
            var offBest = bestScore
            var offStats = s
            for (dy in 0 until 3) {
                for (dx in 0 until 3) {
                    if (dx == 1 && dy == 1) continue
                    val nx = cx + OFFS[dx] * off
                    val ny = cy + OFFS[dy] * off
                    val ns = sampleCellD(px, w, h, nx, ny, radius, true, gain)
                    val nm = matchCell(ns)
                    if (nm.key != "E" && nm.score > offBest) {
                        offBest = nm.score
                        offStats = ns
                        ox = OFFS[dx]
                        oy = OFFS[dy]
                    }
                }
            }
            if (offStats !== s) {
                bestScore = offBest
                bestStats = offStats
            }

            if (ox != 0 || oy != 0) {
                val bx = cx + ox * off
                val by = cy + oy * off
                for (si in SCALES.indices) {
                    if (SCALES[si] == 1.0) continue
                    val r = max(3.0, Math.round(radius * SCALES[si]).toDouble())
                    val ns = sampleCellD(px, w, h, bx, by, r, true, gain)
                    val nm = matchCell(ns)
                    if (nm.key != "E" && nm.score > bestScore) {
                        bestScore = nm.score
                        bestStats = ns
                    }
                }
            }

            val baseScore = if (m0.key == "E") -2.0 else m0.score
            var decisive = 1.0
            if (bestStats !== s) {
                val mb = matchCell(bestStats)
                decisive = if (mb.alts != null && mb.alts.size > 1) (mb.alts[0].score - mb.alts[1].score) else 1.0
            }
            if (bestStats !== s && bestScore >= 0.30 && bestScore >= baseScore + 0.15 && decisive >= 0.04) {
                stats[sq] = bestStats
                fixed++
            }
            sq++
        }
        lastRefined = fixed
        return fixed
    }

    /**
     * 合法性兜底重采样：当识别结果违反棋子数量上限时，对「超限兵种」的格子强制做
     * 3×3 偏移 + 缩放扫描，取匹配分最高的样本写回 stats（不依赖低置信门槛）。
     * 返回被替换的格数；正常合法帧不会走到这里，不增加常规开销。
     */
    fun forceRefineCells(stats: Array<JjSample>, squares: IntArray, px: IntArray, w: Int, h: Int): Int {
        if (squares.isEmpty()) return 0
        val pts = lastPts ?: return 0
        val cell = lastCell.toDouble()
        val radius = lastRadius.toDouble()
        val gain = lastGain.toDouble()
        val OFFS = intArrayOf(-1, 0, 1)
        val SCALES = doubleArrayOf(0.90, 0.95, 1.05, 1.10, 1.20, 1.30)
        var changed = 0
        for (sq in squares) {
            if (sq < 0 || sq >= 90) continue
            val s = stats[sq]
            val m0 = matchCell(s)
            var bestStats = s
            var bestScore = if (m0.key == "E") -2.0 else m0.score
            val cx = pts[sq * 2].toDouble()
            val cy = pts[sq * 2 + 1].toDouble()
            val off = cell * 0.055
            var bx = 0
            var by = 0
            var moved = false
            for (dy in 0 until 3) {
                for (dx in 0 until 3) {
                    if (dx == 1 && dy == 1) continue
                    val nx = cx + OFFS[dx] * off
                    val ny = cy + OFFS[dy] * off
                    val ns = sampleCellD(px, w, h, nx, ny, radius, true, gain)
                    val nm = matchCell(ns)
                    if (nm.key != "E" && nm.score > bestScore) {
                        bestScore = nm.score
                        bestStats = ns
                        bx = OFFS[dx]
                        by = OFFS[dy]
                        moved = true
                    }
                }
            }
            if (moved && (bx != 0 || by != 0)) {
                val sx = cx + bx * off
                val sy = cy + by * off
                for (si in SCALES.indices) {
                    if (SCALES[si] == 1.0) continue
                    val r = max(3.0, Math.round(radius * SCALES[si]).toDouble())
                    val ns = sampleCellD(px, w, h, sx, sy, r, true, gain)
                    val nm = matchCell(ns)
                    if (nm.key != "E" && nm.score > bestScore) {
                        bestScore = nm.score
                        bestStats = ns
                    }
                }
            }
            if (bestStats !== s) {
                stats[sq] = bestStats
                changed++
            }
        }
        return changed
    }

    /** 用双峰自动分割学背景（warmThreshold / hiTh / loTh / inkThOcc） */
    fun learnBackground(stats: Array<JjSample>, emptySquares: IntArray): JjBgModel? {
        val lv = calibrateBoardLevel(stats)

        val vals = ArrayList<Double>()
        for (i in stats.indices) {
            val s = stats[i]
            if (s.n > 0) vals.add(s.warmRD())
        }
        if (vals.size < 10) {
            if (lv != null) {
                bgModel = lv
                return lv
            }
            return null
        }

        // ---- Otsu 双峰分割 ----
        val BINS = 64
        val hist = IntArray(BINS)
        for (v in vals) {
            var b = Math.round(v * (BINS - 1)).toInt()
            if (b < 0) b = 0
            if (b >= BINS) b = BINS - 1
            hist[b]++
        }
        val total = vals.size
        var sumAll = 0.0
        for (i in 0 until BINS) sumAll += i * hist[i]

        var wB = 0
        var sumB = 0.0
        var maxVar = -1.0
        var bestBin = 0
        for (i in 0 until BINS) {
            wB += hist[i]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += i * hist[i]
            val mB = sumB / wB
            val mF = (sumAll - sumB) / wF
            val between = wB.toDouble() * wF.toDouble() * (mB - mF) * (mB - mF)
            if (between > maxVar) {
                maxVar = between
                bestBin = i
            }
        }

        var th = bestBin.toDouble() / (BINS - 1)
        if (th < 0.02 || th > 0.60) th = max(0.06, min(0.35, if (th != 0.0) th else 0.15))

        val reds = ArrayList<Double>()
        val darks = ArrayList<Double>()
        for (i in stats.indices) {
            val s = stats[i]
            if (s.n == 0) continue
            reds.add(s.redRD())
            darks.add(s.darkRD())
        }

        fun avg(a: List<Double>): Double {
            if (a.isEmpty()) return 0.0
            var sum = 0.0
            for (x in a) sum += x
            return sum / a.size
        }

        val m = JjBgModel()
        m.warmThresholdD = th
        m.warmThreshold = th.toFloat()
        m.warmThresholdSet = true
        m.meanWarm = avg(vals).toFloat()
        m.meanRed = avg(reds).toFloat()
        m.meanDark = avg(darks).toFloat()
        m.meanL = 0f
        m.stdL = 1f
        m.meanBright = 0f
        m.stdBright = 1f
        m.meanRedRaw = avg(reds).toFloat()
        m.stdRed = 0.01f
        m.meanDarkRaw = avg(darks).toFloat()
        m.stdDark = 0.01f
        if (lv != null) {
            m.boardLD = lv.boardLD; m.boardL = lv.boardL
            m.mad = lv.mad
            m.hiThD = lv.hiThD; m.hiTh = lv.hiTh
            m.loThD = lv.loThD; m.loTh = lv.loTh
            m.levelN = lv.levelN
            m.inkThOccD = lv.inkThOccD; m.inkThOcc = lv.inkThOcc
            m.boardInkMedD = lv.boardInkMedD; m.boardInkMed = lv.boardInkMed
            m.inkGapD = lv.inkGapD; m.inkGap = lv.inkGap
            m.inkOk = lv.inkOk
            m.levelSet = true
            m.inkThOccSet = true
        }
        bgModel = m
        return m
    }

    /** 整盘 90 格中位亮度反推棋盘底色，定出 hiTh / loTh / inkThOcc */
    private fun calibrateBoardLevel(stats: Array<JjSample>): JjBgModel? {
        val ls = ArrayList<Double>()
        for (i in stats.indices) {
            val s = stats[i]
            if (s.n > 0 && s.meanLD() > 0.0) ls.add(s.meanLD())
        }
        if (ls.size < 20) return null
        ls.sort()
        val med = ls[ls.size shr 1]
        val dev = ArrayList<Double>(ls.size)
        for (v in ls) dev.add(abs(v - med))
        dev.sort()
        var mad = dev[dev.size shr 1]
        if (mad.isNaN()) mad = 0.0
        val hiTh = med + max(16.0, 3 * mad)
        val loTh = med - max(18.0, 3 * mad)
        val inks = ArrayList<Double>()
        for (i in stats.indices) {
            val s = stats[i]
            if (s.n > 0) inks.add(s.inkRD())
        }
        val inkO = inkOtsuThreshold(inks)

        val m = JjBgModel()
        m.boardLD = med
        m.boardL = med.toFloat()
        m.mad = mad.toFloat()
        m.hiThD = hiTh
        m.hiTh = hiTh.toFloat()
        m.loThD = loTh
        m.loTh = loTh.toFloat()
        m.levelN = ls.size
        m.inkThOccD = inkO.th
        m.inkThOcc = inkO.th.toFloat()
        m.boardInkMedD = inkO.med
        m.boardInkMed = inkO.med.toFloat()
        m.inkGapD = inkO.gap
        m.inkGap = inkO.gap.toFloat()
        m.inkOk = if (inkO.ok) 1 else 0
        m.levelSet = true
        m.inkThOccSet = true
        return m
    }

    private class InkOtsu(val th: Double, val gap: Double, val med: Double, val ok: Boolean)

    /** 墨迹阈值 Otsu 分簇 */
    private fun inkOtsuThreshold(values: List<Double>): InkOtsu {
        val n = values.size
        if (n < 20) return InkOtsu(0.30, 0.0, -1.0, false)
        val v = values.toMutableList()
        v.sort()
        val med = v[n shr 1]
        var sumAll = 0.0
        for (i in 0 until n) sumAll += v[i]
        var sumLow = 0.0
        var bestG = -1.0
        var bestT = 0.0
        var gap = 0.0
        for (i in 1 until n) {
            sumLow += v[i - 1]
            val w0 = i.toDouble() / n
            val w1 = 1 - w0
            val mLow = sumLow / i
            val mHigh = (sumAll - sumLow) / (n - i)
            val g = w0 * w1 * (mHigh - mLow) * (mHigh - mLow)
            if (g > bestG) {
                bestG = g
                bestT = (v[i - 1] + v[i]) * 0.5
                gap = mHigh - mLow
            }
        }
        // 双峰明显（gap>=0.06）就用分界点，低到 0.10 以下也照用（下面会钳到 0.13）：
        // 本机棋子墨迹占比只有 0.2 左右，分界点 bestT≈0.10，硬卡 bestT>=0.10 会误判失败退回 0.30，
        // 把 inkR 0.21~0.25 的整排红子全判成空格。只有看不出双峰时才退回默认 0.30。
        val ok = gap >= 0.06
        return InkOtsu(if (ok) min(0.32, max(0.13, bestT)) else 0.30, gap, med, ok)
    }

    /** 加权归一化 patch（高斯径向权重） */
    fun normalizePatch(patch: FloatArray): FloatArray? = normalizePatchW(patch, patchWeights)

    /** 用指定权重做加权归一化：减加权均值、除加权标准差（输出 Float32 精度与 JS 一致） */
    fun normalizePatchW(patch: FloatArray, weights: FloatArray?): FloatArray? {
        val n = patch.size
        if (n == 0) return null
        val w = if (weights != null && weights.size == n) weights else null

        var sum = 0.0
        var sumW = 0.0
        for (i in 0 until n) {
            val wi = if (w != null) w[i].toDouble() else 1.0
            sum += wi * patch[i].toDouble()
            sumW += wi
        }
        val mean = sum / (if (sumW != 0.0) sumW else 1.0)

        var varSum = 0.0
        for (i in 0 until n) {
            val wi = if (w != null) w[i].toDouble() else 1.0
            val d = patch[i].toDouble() - mean
            varSum += wi * d * d
        }
        var std = sqrt(varSum / (if (sumW != 0.0) sumW else 1.0))
        if (std == 0.0 || std.isNaN()) std = 1.0

        val out = FloatArray(n)
        for (i in 0 until n) out[i] = ((patch[i].toDouble() - mean) / std).toFloat()
        return out
    }

    /** 双通道 / 墨迹加权 NCC 匹配（内部返回 double 分数） */
    internal fun matchCell(stats: JjSample): JjMatch {
        val pW = stats.patchW!!
        val n = pW.size
        val valid = stats.patchValid
        var warmCount = 0
        var redCount = 0
        var validCount = 0
        val pR = stats.patchR
        for (i in 0 until n) {
            if (valid != null && valid[i].toInt() == 0) continue
            validCount++
            if (pW[i] > 0f) warmCount++
            if (pR != null && pR[i] > 0f) redCount++
        }
        val warmRatio = warmCount.toDouble() / (if (validCount != 0) validCount.toDouble() else n.toDouble())

        val bgm = bgModel
        val inkGate0 = if (bgm != null && bgm.inkThOccSet && bgm.inkThOccD > 0.0) bgm.inkThOccD else 0.13
        val inkR0 = stats.inkRD()
        val noInk = inkR0 < inkGate0
        if (bgm != null && bgm.levelSet) {
            val Lc = stats.meanLD()
            if (noInk && Lc <= bgm.hiThD && Lc >= bgm.loThD) return JjMatch("E", 0.0, warmRatio)
        } else if (noInk && warmRatio < 0.18) {
            return JjMatch("E", warmRatio, warmRatio)
        }

        val wgt: FloatArray?
        if (patchWeights.size == n) {
            if (valid != null && validCount < n) {
                val w2 = FloatArray(n)
                var sTot = 0.0
                for (i in 0 until n) {
                    val v = if (valid[i].toInt() != 0) patchWeights[i].toDouble() else 0.0
                    w2[i] = v.toFloat()
                    sTot += v
                }
                if (sTot > 1e-6) {
                    for (i in 0 until n) w2[i] = (w2[i].toDouble() / sTot).toFloat()
                    wgt = w2
                } else {
                    wgt = patchWeights
                }
            } else {
                wgt = patchWeights
            }
        } else {
            wgt = null
        }

        val vw = normalizePatchW(pW, wgt)
        val vr = normalizePatchW(pR!!, wgt)
        val vi = if (stats.patchI != null) normalizePatchW(stats.patchI!!, wgt) else null
        if (vw == null || vr == null) return JjMatch("E", 0.0, warmRatio)

        var bestKey = "E"
        var best = -2.0
        val all = ArrayList<JjAlt>()
        val useF1 = scoreMode == "f1" && stats.patchI != null
        val useMass = scoreMode == "mass" && stats.patchI != null
        var vInk = 0
        if (useF1 || useMass) {
            val vb = stats.patchI!!
            for (i in 0 until n) {
                if (valid != null && valid[i].toInt() == 0) continue
                if (vb[i] > 0f) vInk++
            }
        }

        for (key in templateKeys) {
            val arr = templates[key]!!
            var typeBest = -9.0
            for (tpl in arr) {
                val ti = tpl.i
                val score: Double
                if (ti != null && useF1) {
                    var tp = 0
                    val vb = stats.patchI!!
                    for (i in 0 until n) {
                        if (vb[i] > 0f && ti[i] > 0f) tp++
                    }
                    if (tpl.ni < 0) {
                        var s2 = 0
                        for (i in 0 until n) if (ti[i] > 0f) s2++
                        tpl.ni = s2
                    }
                    val den = vInk + tpl.ni
                    score = if (den > 0) (2.0 * tp) / den else 0.0
                } else if (ti != null) {
                    var dotI = 0.0
                    val v = vi!!
                    for (i in 0 until n) {
                        val wi = if (wgt != null) wgt[i].toDouble() else 1.0
                        dotI += wi * v[i].toDouble() * ti[i].toDouble()
                    }
                    var sc = dotI
                    if (useMass) {
                        if (tpl.ni < 0) {
                            var s2 = 0
                            for (i in 0 until n) if (ti[i] > 0f) s2++
                            tpl.ni = s2
                        }
                        val mx = if (vInk > tpl.ni) vInk else tpl.ni
                        val K = massKD
                        if (mx > 0) sc *= (1.0 - K * abs(vInk - tpl.ni) / mx)
                    }
                    score = sc
                } else {
                    var dotW = 0.0
                    var dotR = 0.0
                    for (i in 0 until n) {
                        val wi = if (wgt != null) wgt[i].toDouble() else 1.0
                        dotW += wi * vw[i].toDouble() * tpl.w[i].toDouble()
                        dotR += wi * vr[i].toDouble() * tpl.r[i].toDouble()
                    }
                    score = dotW + dotR * 0.3
                }
                if (score > typeBest) typeBest = score
                if (score > best) {
                    best = score
                    bestKey = key
                }
            }
            all.add(JjAlt(key, typeBest))
        }
        all.sortWith(compareByDescending { it.score })
        return JjMatch(bestKey, best, warmRatio, all.take(4))
    }

    /** 模板匹配版三分类（主路径） */
    fun classifyByTemplate(stats: Array<JjSample>): JjClassifyResult {
        val grid = IntArray(90)
        val codes = IntArray(90)
        val conf = FloatArray(90)
        val rankedCodes = arrayOfNulls<MutableList<Int>>(90)
        val hidden = IntArray(90)
        val margins = FloatArray(90)
        var hiddenCount = 0
        var tplFail = 0
        val bgT = bgModel
        val lvOK = bgT != null && bgT.levelSet

        for (sq in 0 until 90) {
            val s = stats[sq]
            if (s.patchW == null) {
                grid[sq] = 0
                codes[sq] = 0
                continue
            }
            val isRiverRow = (sq >= 4 * 9 && sq < 6 * 9)
            val inkBase = if (bgT != null && bgT.inkThOccSet && bgT.inkThOccD > 0.0) bgT.inkThOccD else 0.13
            val inkTh = if (isRiverRow) max(0.16, inkBase + 0.05) else inkBase

            val inkR = s.inkRD()
            val warmR = s.warmRD()
            val redInkR0 = s.redInkRD()
            val darkInkR0 = s.darkInkRD()

            val hasInk = if (isRiverRow) (inkR >= inkTh || redInkR0 >= 0.06 || darkInkR0 >= 0.15) else (inkR >= inkTh)
            val hasFace = (lvOK && ((s.meanLD() > bgT!!.hiThD) || (s.meanLD() < bgT.loThD))) || warmR >= 0.28
            if (!hasInk && !hasFace) {
                grid[sq] = 0
                codes[sq] = 0
                continue
            }

            val redInkR = s.redInkRD()
            val darkInkR = s.darkInkRD()
            val coreInkR = s.inkCoreRD()
            val coreRedR = s.redInkCoreRD()
            val coreDarkR = s.darkInkCoreRD()
            val inkRed: Boolean
            if (coreInkR >= 0.10) {
                inkRed = coreRedR >= coreDarkR
            } else if (inkR >= inkTh) {
                inkRed = redInkR >= darkInkR
            } else {
                inkRed = s.redRD() > 0.012
            }
            val inkColor = if (inkRed) 1 else 2

            val r = matchCell(s)
            conf[sq] = r.score.toFloat()
            val strongInk = (inkR >= max(0.18, inkTh * 1.5))
            // 零/极低置信的模板匹配不能因为「墨迹多」就当成棋子：高亮/光晕/动画残影的
            // 空格会得到 score=0.000、alts 只有 E 的结果，旧逻辑放行后凭空造出红车等幻影子。
            // 只对加载了持久化本机模板的真机启用；旧七图金标准是内置卡通模板，保留原行为。
            if (r.score < 0.10 && (!strongInk || persistedLearned)) {
                grid[sq] = 0
                codes[sq] = 0
                tplFail++
                continue
            }
            if (r.score < 0.10 && strongInk) tplFail++
            margins[sq] = if (r.alts != null && r.alts.size > 1) (r.alts[0].score - r.alts[1].score).toFloat() else 99f

            if (r.key == "E") {
                grid[sq] = 0
                codes[sq] = 0
                tplFail++
                continue
            }

            val code = r.key.toIntOrNull() ?: 0
            if (code == 0) {
                grid[sq] = 0
                codes[sq] = 0
                tplFail++
                continue
            }

            val codeIsRed = (code < 8)
            val finalCode: Int
            if (codeIsRed == inkRed) {
                finalCode = code
            } else {
                val t = if (codeIsRed) code else code - 7
                finalCode = if (inkRed) t else (t + 7)
            }
            grid[sq] = inkColor
            codes[sq] = finalCode

            val alts = r.alts ?: emptyList()
            val ranked = ArrayList<Int>()
            for (alt in alts) {
                val k = alt.key.toIntOrNull() ?: 0
                if (k == 0) continue
                val kRed = (k < 8)
                val t = if (kRed) k else k - 7
                val c = if (inkRed) t else (t + 7)
                if (!ranked.contains(c)) ranked.add(c)
            }
            if (!ranked.contains(finalCode)) ranked.add(0, finalCode)
            rankedCodes[sq] = ranked
        }

        // ---- 棋子数量上限修复 ----
        val LIMIT = intArrayOf(0, 1, 2, 2, 2, 2, 2, 5)
        val allowRepair = (hiddenCount == 0)
        val MARGIN_MAX = 0.35
        val MAX_REPAIR = 4
        val cnt = Array(2) { IntArray(8) }
        for (sq in 0 until 90) {
            val v = codes[sq]
            if (v == 0) continue
            if (v <= 7) cnt[0][v]++ else cnt[1][v - 7]++
        }
        val order = ArrayList<IntArray>()
        for (sq in 0 until 90) {
            val v = codes[sq]
            if (v == 0) continue
            val margin = margins[sq].toDouble()
            if (margin > MARGIN_MAX) continue
            val side = if (v <= 7) 0 else 1
            val t = if (v <= 7) v else v - 7
            if (allowRepair && cnt[side][t] > LIMIT[t]) order.add(intArrayOf(sq))
        }
        // JS: order.sort((a, b) => a.key - b.key)，稳定
        val orderSorted = order.sortedBy { margins[it[0]].toDouble() }

        var repaired = 0
        val repairedSquares = ArrayList<Int>()
        var oi = 0
        while (oi < orderSorted.size && repaired < MAX_REPAIR) {
            val sq = orderSorted[oi][0]
            oi++
            val v = codes[sq]
            if (v == 0) continue
            val side = if (v <= 7) 0 else 1
            val t = if (v <= 7) v else v - 7
            if (cnt[side][t] <= LIMIT[t]) continue
            val ranked = rankedCodes[sq] ?: continue
            for (alt in ranked) {
                if (alt == 0 || alt == v) continue
                val asd = if (alt <= 7) 0 else 1
                val at = if (alt <= 7) alt else alt - 7
                if (asd != side) continue
                if (cnt[side][at] >= LIMIT[at]) continue
                cnt[side][t]--
                cnt[side][at]++
                codes[sq] = alt
                grid[sq] = if (alt <= 7) 1 else 2
                repaired++
                repairedSquares.add(sq)
                break
            }
        }

        // ---- 将/帅必在 ----
        for (side in 0 until 2) {
            val kingCode = if (side == 0) 1 else 8
            var kingCount = 0
            for (sq in 0 until 90) if (codes[sq] == kingCode) kingCount++
            if (kingCount > 0) continue

            var bestSq = -1
            var bestRank = 99.0
            for (sq in 0 until 90) {
                val v = codes[sq]
                if (v == 0) continue
                val isRed = v <= 7
                if ((side == 0) != isRed) continue
                if (v == kingCode) continue
                val ranked = rankedCodes[sq] ?: continue
                val rank = ranked.indexOf(kingCode)
                if (rank < 0) continue
                val t = if (isRed) v else v - 7
                val overs = if (cnt[side][t] > LIMIT[t]) 0.0 else 10.0
                val score = rank * 2 + overs
                if (score < bestRank) {
                    bestRank = score
                    bestSq = sq
                }
            }
            if (bestSq >= 0) {
                val old = codes[bestSq]
                val ot = if (old <= 7) old else old - 7
                if (cnt[side][ot] > 0) cnt[side][ot]--
                codes[bestSq] = kingCode
                cnt[side][1]++
                grid[bestSq] = if (side == 0) 1 else 2
                repaired++
                repairedSquares.add(bestSq)
            }
        }

        // ---- 黑车被认成黑卒的复核修正 ----
        // 黑子最外层木色倒角把字面采样拖低约 5px，黑「車」在低置信时会输给卒模板。
        // 只修最终判成黑卒(code14)且内圈亮面复核明确指向车的格子（faceRook）。
        // 2026-12-19 真机实测黑车误读全在第 7 行，旧条件 `row > 6` 把它们全部跳过；
        // 2026-12-22 真机实测执黑（flipped）时内部 r2c5 被误读成卒，输出翻成 r7c3，
        // 当时补的 `row < 3` 又把它跳过（诊断 face=ok 却仍保留 code14）。真机已有
        // 本机学习模板时，0~2 行同样必须改判；只有纯内置模板的旧离线样本保留原行为，
        // 因为那批卡通/合成棋子在内圈复核上本来就有误报（改判后兵种数量超限）。
        // 2026-12-19 的 `row > 6` 旧限制已废弃：真机黑车可能落在任意行。
        // 不改 out 样本本身：样本数值、置信度、超编修复的输入全部保持原样，避免连带把别的格子修坏。
        var recentered = 0
        for (sq in 0 until 90) {
            if (codes[sq] != 14 || !faceRook[sq]) continue
            if (sq / 9 < 3 && !persistedLearned) continue
            codes[sq] = 12
            grid[sq] = 2
            repairedSquares.add(sq)
            recentered++
        }
        lastRecentered = recentered
        this.lastConf = conf.copyOf()
        this.lastRanked = Array(90) { i ->
            val l = rankedCodes[i]
            if (l == null) emptyArray() else l.take(3).map { it.toString() }.toTypedArray()
        }
        val res = JjClassifyResult()
        res.grid = grid
        res.conf = conf
        res.codes = codes
        res.tplFail = tplFail
        res.repaired = repaired
        res.repairedSquares = repairedSquares.toIntArray()
        res.hidden = hidden
        res.hiddenCount = hiddenCount
        return res
    }

    /** 三分类主入口：有模板走模板匹配，否则退回颜色阈值 */
    fun classify(stats: Array<JjSample>): JjClassifyResult {
        if (templates.isNotEmpty()) return classifyByTemplate(stats)
        val cr = classifyByColor(stats)
        val res = JjClassifyResult()
        res.grid = cr.grid
        res.conf = cr.conf
        res.codes = cr.codes
        return res
    }

    private fun optD(v: Float, def: Double): Double = if (v == def.toFloat()) def else v.toDouble()

    /** 颜色版三分类（只在还没采到模板时使用；learnBoard 里用它判朝向） */
    fun classifyByColor(stats: Array<JjSample>, opts: JjColorOpts = JjColorOpts()): JjColorResult {
        val oWarmTh = optD(opts.warmTh, 0.20)
        val oRedTh = optD(opts.redTh, 0.20)
        val oInkMin = optD(opts.inkMin, 0.05)
        val oDarkMin = optD(opts.darkMin, 0.20)
        val oDarkFace = optD(opts.darkFace, 0.45)
        val oRedInkMin = optD(opts.redInkMin, 0.01)
        val oRedInkRatio = optD(opts.redInkRatio, 0.30)

        val bg = bgModel
        val warmTh = if (bg != null && bg.warmThresholdSet) bg.warmThresholdD else oWarmTh
        val lvOK = bg != null && bg.levelSet

        val grid = IntArray(90)
        val conf = FloatArray(90)
        val codes = IntArray(90)

        for (sq in 0 until 90) {
            val s = stats[sq]
            if (s.n == 0) {
                grid[sq] = 0
                continue
            }
            val warmR = s.warmRD()
            val darkR = s.darkRD()
            val inkR = s.inkRD()
            val redInkR = s.redInkRD()
            val darkInkR = s.darkInkRD()
            val hasInkStats = true
            val inkThOcc = if (bg != null && bg.inkThOccSet && bg.inkThOccD > 0.0) bg.inkThOccD else 0.13
            val isRiverSq = (sq >= 4 * 9 && sq < 6 * 9)
            val inkGate = inkThOcc
            var devL = -1.0
            if (lvOK) {
                val dHi = (s.meanLD() - bg!!.hiThD) / max(1.0, bg.hiThD - bg.boardLD)
                val dLo = (bg.loThD - s.meanLD()) / max(1.0, bg.boardLD - bg.loThD)
                devL = if (dHi > dLo) dHi else dLo
            }
            var occupied: Boolean
            if (lvOK) {
                occupied = if (isRiverSq) {
                    (redInkR >= 0.06) || (darkInkR >= 0.15) || (devL > 0.25)
                } else {
                    (inkR >= inkGate) || (devL > 0.25)
                }
                conf[sq] = max(inkR / max(0.01, inkGate), devL).toFloat()
                if (conf[sq] < 0f) conf[sq] = 0f
            } else {
                occupied = (warmR >= warmTh || darkR >= oDarkFace) &&
                    (inkR >= oInkMin || darkR >= oDarkMin || redInkR >= oRedInkMin)
                conf[sq] = (if (warmTh > 0.0) warmR / warmTh else 0.0).toFloat()
            }
            if (!occupied) {
                grid[sq] = 0
                continue
            }
            val isRed = if (hasInkStats) {
                (redInkR > oRedInkMin && redInkR > darkInkR * oRedInkRatio)
            } else {
                (s.redRD() > oRedTh)
            }
            grid[sq] = if (isRed) 1 else 2
        }
        val res = JjColorResult()
        res.grid = grid
        res.conf = conf
        res.codes = codes
        return res
    }
}
