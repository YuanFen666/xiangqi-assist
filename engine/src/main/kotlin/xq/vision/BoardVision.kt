package xq.vision

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 从手机截图中读出棋局（纯 Kotlin，无 Android 依赖，PC 上可单测）。
 *
 * 流程：灰度 → 分离式盒式模糊求局部背景 → 高频残差在 x/y 方向投影找棋盘线
 *      → 拟合等间距网格 → 每个交叉点找最亮圆心（棋盘上的"子"是亮圆盘）
 *      → 逐子裁 48×48 归一化后与模板做余弦匹配，颜色单独判定
 *      → 组装 FEN。
 */
object BoardVision {

    const val TPL = 48

    class Template(val piece: Char, val vec: FloatArray) {
        val red: Boolean = piece in RED_CHARS
    }

    class Grid(val xs: IntArray, val ys: IntArray, val flipped: Boolean = false) {
        val dx: Double = (xs[8] - xs[0]) / 8.0
        val dy: Double = (ys[9] - ys[0]) / 9.0
        fun sane(): Boolean = dx in 40.0..400.0 && dy in 40.0..400.0
        /** 棋盘坐标（0,0 = 黑方底线左端）→ 屏幕 x */
        fun xOf(file: Int): Int = if (flipped) xs[8 - file] else xs[file]
        /** 棋盘坐标 → 屏幕 y */
        fun yOf(rank: Int): Int = if (flipped) ys[9 - rank] else ys[rank]
    }

    data class Cell(
        val file: Int,
        val rank: Int,
        val cx: Int,
        val cy: Int,
        val piece: Char,
        val score: Double,
        val bright: Double,
        /** 外圈（0.62R~R）里 pn 为正的占比。真棋子接近 1，棋盘上的杂散亮纹远低于 0.8。 */
        val ring: Double = 1.0
    )

    data class Result(
        val fen: String,
        val grid: Grid,
        val cells: List<Cell>,
        val unknown: Int,
        val lowConfidence: Int,
        /** 上一步走的是哪个子（JJ 用白色光晕标出来）；0 表示没找到光晕 */
        val lastMover: Char = 0.toChar()
    )

    private val RED_CHARS = "帥仕相俥傌炮兵帅仕相车马炮兵"
    /** 棋子类型字母 → 红/黑两种字形，用于按红度重新定色。 */
    private val RED_OF = mapOf(
        'R' to '车', 'N' to '马', 'B' to '相', 'A' to '仕', 'K' to '帅', 'C' to '炮', 'P' to '兵'
    )
    private val BLACK_OF = mapOf(
        'R' to '車', 'N' to '馬', 'B' to '象', 'A' to '士', 'K' to '將', 'C' to '砲', 'P' to '卒'
    )

    // ---------- 模板 ----------

    fun loadTemplates(file: File): List<Template> = loadTemplates(file.readBytes())

    fun loadTemplates(bytes: ByteArray): List<Template> {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = ByteArray(4).also { bb.get(it) }
        require(String(magic) == "XQT1") { "模板文件格式不对" }
        val n = bb.int
        val out = ArrayList<Template>(n)
        repeat(n) {
            val code = bb.int
            val v = FloatArray(TPL * TPL * 2)
            for (i in v.indices) v[i] = bb.float
            out.add(Template(code.toChar(), v))
        }
        return out
    }

    // ---------- 基础图像运算 ----------

    fun gray(argb: IntArray, w: Int, h: Int): FloatArray {
        val g = FloatArray(w * h)
        for (i in g.indices) {
            val c = argb[i]
            val r = (c shr 16) and 0xFF
            val gg = (c shr 8) and 0xFF
            val b = c and 0xFF
            g[i] = 0.299f * r + 0.587f * gg + 0.114f * b
        }
        return g
    }

    /** 积分图法盒式模糊，O(w*h) */
    private fun boxMean(g: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val sw = w + 1
        val sat = DoubleArray(sw * (h + 1))
        for (y in 0 until h) {
            var rowSum = 0.0
            val base = y * w
            for (x in 0 until w) {
                rowSum += g[base + x]
                sat[(y + 1) * sw + x + 1] = sat[y * sw + x + 1] + rowSum
            }
        }
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val y0 = maxOf(0, y - r); val y1 = minOf(h, y + r + 1)
            for (x in 0 until w) {
                val x0 = maxOf(0, x - r); val x1 = minOf(w, x + r + 1)
                val s = sat[y1 * sw + x1] - sat[y0 * sw + x1] - sat[y1 * sw + x0] + sat[y0 * sw + x0]
                out[y * w + x] = (s / ((x1 - x0) * (y1 - y0))).toFloat()
            }
        }
        return out
    }

    private data class Peak(val pos: Int, val v: Double)

    private fun peaks(prof: DoubleArray, minGap: Int, rel: Double): List<Peak> {
        var mx = 0.0
        for (v in prof) if (v > mx) mx = v
        if (mx <= 0.0) return emptyList()
        val tr = mx * rel
        val out = ArrayList<Peak>()
        var i = 0
        while (i < prof.size) {
            if (prof[i] < tr) { i++; continue }
            var j = i
            var best = i
            while (j < prof.size && prof[j] >= tr) {
                if (prof[j] > prof[best]) best = j
                j++
            }
            out.add(Peak(best, prof[best]))
            i = j
        }
        // 合并靠得太近的峰
        val merged = ArrayList<Peak>()
        for (p in out) {
            if (merged.isNotEmpty() && p.pos - merged.last().pos < minGap) {
                if (p.v > merged.last().v) merged[merged.size - 1] = p
            } else merged.add(p)
        }
        return merged
    }

    /** 在候选峰里挑出 n 个最接近等间距的 */
    private fun fitGrid(ps: List<Peak>, n: Int): IntArray? {
        if (ps.size < n) return null
        var best: IntArray? = null
        var bestScore = -1.0
        for (s in 0..ps.size - n) {
            val seg = ps.subList(s, s + n)
            val step = (seg[n - 1].pos - seg[0].pos).toDouble() / (n - 1)
            if (step < 25) continue
            var err = 0.0
            var valSum = 0.0
            for (k in 0 until n) {
                err += Math.abs(seg[k].pos - (seg[0].pos + k * step))
                valSum += seg[k].v
            }
            val score = valSum / (1.0 + err / step)
            if (score > bestScore) {
                bestScore = score
                best = IntArray(n) { k -> (seg[0].pos + k * step).toInt() }
            }
        }
        return best
    }

    /** 在整张图里找 9×10 网格（不依赖硬编码的棋盘区域） */
    fun locate(g: FloatArray, w: Int, h: Int): Grid? {
        val r = 18
        val mean = boxMean(g, w, h, r)
        val hp = FloatArray(w * h)
        for (i in hp.indices) {
            val v = g[i] - mean[i]
            if (v > 0f) hp[i] = v
        }
        val colProf = DoubleArray(w)
        val rowProf = DoubleArray(h)
        for (y in 0 until h) {
            val base = y * w
            for (x in 0 until w) {
                val v = hp[base + x]
                if (v > 0f) { colProf[x] += v; rowProf[y] += v }
            }
        }
        val xs = bestGrid(colProf, 9, w) ?: return null
        val ys = bestGrid(rowProf, 10, h) ?: return null
        val gr = Grid(xs, ys)
        return if (gr.sane()) gr else null
    }

    /**
     * 在 (起点, 间距) 二维空间里搜「n 个等距位置上投影和最大」的网格。
     *
     * 原来用的是「先找峰、再从峰里挑 n 个最接近等间距的连续段」（peaks + fitGrid）。
     * 新皮肤（青石板 + 木质圆棋）下这个办法失效：石板的砖缝本身就有很强的边缘，
     * 投影上多出一堆假峰，连续段被假峰打断，fitGrid 挑出来的 dx=110（真实 133.25）、
     * dy=123.7（真实 129.9），整张盘偏移一格多，90 格里只认出 18 个。
     *
     * 改成直接搜「让 n 个等距位置的投影和最大」：假峰不会破坏搜索，
     * 正确网格因为每个位置都落在棋子列/行上而得分最高。实测新皮肤下
     * x 搜出 start=79 step=134（真实 86 / 133.25），y 搜出 start=804 step=129（真实 786.6 / 129.9）。
     */
    private fun bestGrid(prof: DoubleArray, n: Int, len: Int): IntArray? {
        if (len < (n - 1) * 60 + 1) return null
        var best = -1.0
        var bs = -1
        var bst = 0
        val maxStep = minOf(400, (len - 1) / (n - 1))
        for (st in 60..maxStep) {
            val last = len - 1 - (n - 1) * st
            for (s in 0..last) {
                var sum = 0.0
                for (k in 0 until n) {
                    val p = s + k * st
                    val i0 = p.toInt()
                    val f = p - i0
                    sum += prof[i0] * (1 - f) + prof[minOf(len - 1, i0 + 1)] * f
                }
                if (sum > best) { best = sum; bs = s; bst = st }
            }
        }
        if (bs < 0) return null
        return IntArray(n) { bs + bst * it }
    }

    // ---------- 识别 ----------

    private fun sampleSquare(g: FloatArray, w: Int, h: Int, cx: Int, cy: Int, half: Double, n: Int): FloatArray {
        val out = FloatArray(n * n)
        for (ty in 0 until n) {
            val sy = cy - half + (ty + 0.5) * (2 * half) / n
            for (tx in 0 until n) {
                val sx = cx - half + (tx + 0.5) * (2 * half) / n
                out[ty * n + tx] = bilinear(g, w, h, sx, sy)
            }
        }
        return out
    }

    private fun bilinear(g: FloatArray, w: Int, h: Int, x: Double, y: Double): Float {
        val x0 = Math.floor(x).toInt().coerceIn(0, w - 1)
        val y0 = Math.floor(y).toInt().coerceIn(0, h - 1)
        val x1 = minOf(x0 + 1, w - 1)
        val y1 = minOf(y0 + 1, h - 1)
        val fx = (x - x0).coerceIn(0.0, 1.0)
        val fy = (y - y0).coerceIn(0.0, 1.0)
        val a = g[y0 * w + x0] * (1 - fx) + g[y0 * w + x1] * fx
        val b = g[y1 * w + x0] * (1 - fx) + g[y1 * w + x1] * fx
        return (a * (1 - fy) + b * fy).toFloat()
    }

    private fun zNormalize(v: FloatArray): FloatArray {
        var m = 0.0
        for (x in v) m += x
        m /= v.size
        var s = 0.0
        for (x in v) s += (x - m) * (x - m)
        s = Math.sqrt(s / v.size)
        if (s < 1e-6) s = 1.0
        return FloatArray(v.size) { ((v[it] - m) / s).toFloat() }
    }

    /** 灰度 + 红度 两通道拼接，各自 z 归一化 */
    private fun feature(g: FloatArray, rb: FloatArray, w: Int, h: Int, cx: Int, cy: Int, half: Double): FloatArray {
        val gp = zNormalize(sampleSquare(g, w, h, cx, cy, half, TPL))
        val rp = zNormalize(sampleSquare(rb, w, h, cx, cy, half, TPL))
        val out = FloatArray(gp.size + rp.size)
        System.arraycopy(gp, 0, out, 0, gp.size)
        System.arraycopy(rp, 0, out, gp.size, rp.size)
        return out
    }

    /** 在 ±3 像素、1.00/1.05 尺度上取最高分，抵消圆心误差 */
    private fun bestMatch(
        g: FloatArray, rb: FloatArray, w: Int, h: Int,
        cx: Int, cy: Int, R: Double, tpl: List<Template>, only: Char = ' ',
        exclude: Set<Char> = emptySet(),
        scales: DoubleArray = doubleArrayOf(1.00, 1.05),
        offsets: IntArray = intArrayOf(0, -3, 3)
    ): Pair<Char, Double> {
        // 快路：圆心已经由细搜定位准了，先只试「零偏移、1.00 尺度」这一个采样窗口。
        // 原来 2 尺度 × 3 × 3 偏移 = 18 个窗口，每格 18 次特征提取（2×2304 次双线性采样
        // + 2 次 z 归一化）外加 18×32 次 4608 维余弦，一次 read 要扫 3 遍 90 格，
        // 这一项就占了整次识别的大半。分数够高（>=0.70）说明没有歧义，直接认；
        // 不够高才退回完整搜索 —— 认出来的结果和原来完全一样，只是省掉了白试的 17 个窗口。
        if (only == ' ' && exclude.isEmpty() && scales.size == 2 && offsets.size == 3) {
            val patch = zNormalize(feature(g, rb, w, h, cx.coerceIn(0, w - 1), cy.coerceIn(0, h - 1), R))
            var fc = ' '
            var fs2 = -2.0
            for (t in tpl) {
                val sc0 = cosine(patch, t.vec)
                if (sc0 > fs2) { fs2 = sc0; fc = t.piece }
            }
            if (fs2 >= 0.70) return fc to fs2
        }
        var bc = ' '
        var bs = -2.0
        for (sc in scales) {
            for (odx in offsets) {
                for (ody in offsets) {
                    val px = (cx + odx).coerceIn(0, w - 1)
                    val py = (cy + ody).coerceIn(0, h - 1)
                    val patch = zNormalize(feature(g, rb, w, h, px, py, R * sc))
                    for (t in tpl) {
                        if (only != ' ' && t.piece != only) continue
                        if (t.piece in exclude) continue
                        val s = cosine(patch, t.vec)
                        if (s > bs) { bs = s; bc = t.piece }
                    }
                }
            }
        }
        return bc to bs
    }

    private fun cosine(a: FloatArray, b: FloatArray): Double {
        var d = 0.0
        val n = minOf(a.size, b.size)
        for (i in 0 until n) d += a[i] * b[i]
        return d / n
    }

    /**
     * 圆盘内红度：R-B 均值，> 阈值判红。
     *
     * 只取**内圈 62%**：JJ 的「上一步」「可吃」会在棋子外面套一圈暖色光晕，
     * 按整圆采样会把黑子（尤其被高亮的黑车）判成红子（实测踩过）。内圈基本只有字形本身。
     * 只统计暗像素（字形），亮像素是棋子白底。
     */
    // 返回值约定不变：>40 判红、<20 判黑、之间听模板自己的。
    // 判据一（老皮肤）：暗色字的 R-B 均值 —— 红字是暗红、黑字是纯黑。
    // 判据二（新皮肤）：亮红字占比 —— 青石板 + 木质圆棋那套皮肤的红字是亮红
    //   (255,144,140)，灰度 176 > 120，会被判据一整片跳过；实测红子占比 10~20%、
    //   黑子 0%，乘 4 之后落在 40 以上 / 0，取 max 即可两套皮肤通吃。
    private fun redness(argb: IntArray, w: Int, h: Int, cx: Int, cy: Int, R: Double): Double {
        var sum = 0.0
        var n = 0
        var redN = 0
        var tot = 0
        val r = (R * 0.62).toInt()
        for (dy in -r..r) for (dx in -r..r) {
            if (dx * dx + dy * dy > r * r) continue
            val x = cx + dx; val y = cy + dy
            if (x < 0 || y < 0 || x >= w || y >= h) continue
            val c = argb[y * w + x]
            val r0 = (c shr 16) and 0xFF
            val g0 = (c shr 8) and 0xFF
            val b0 = c and 0xFF
            val lum0 = 0.299 * r0 + 0.587 * g0 + 0.114 * b0
            tot++
            if (r0 - g0 > 60) redN++
            if (lum0 > 120) continue
            sum += r0 - b0
            n++
        }
        val dark = if (n < 25) 0.0 else sum / n
        val frac = if (tot < 25) 0.0 else redN * 100.0 / tot
        return maxOf(dark, frac * 4.0)
    }

    /** 上一帧最亮的那圈光晕强度（亮度差/40，>=0.70 才算白环），调试/日志用 */
    @Volatile
    var lastGlow: Double = 0.0
        private set

    /** 上一帧最强的「起点标记」强度（空格中心半径 12px 圆盘里的纯白像素占比，>=0.10 才算有标记） */
    @Volatile
    var lastOrigin: Double = 0.0
        private set

    /** 最近一次 read() 的耗时分解（毫秒），排障用；AutoReader 会把它打进日志。 */
    @Volatile
    var lastPhases: String = ""
        private set

    private var scanMs = 0L
    private var scanCalls = 0

    fun read(argb: IntArray, w: Int, h: Int, tpl: List<Template>): Result? = read(argb, w, h, tpl, null)

    /**
     * @param hint 上一帧成功的网格（xs[9] + ys[10] 拼成 19 个数）。
     *   投影定位在「棋子散开」的盘面上会偏 —— 实测浅色主题下一局走到中盘，
     *   定位出来的 dx=118.3 而真实约 134，整张盘右移一格，90 格里只认出 20 个。
     *   所以一旦某帧读对了，就把网格记下来，后面优先用它，别每帧重新猜。
     */
    fun read(argb: IntArray, w: Int, h: Int, tpl: List<Template>, hint: IntArray?): Result? {
        val tA = System.currentTimeMillis()
        val g = gray(argb, w, h)
        val tB = System.currentTimeMillis()
        val rb = FloatArray(w * h)
        for (i in rb.indices) {
            val c = argb[i]
            rb[i] = (((c shr 16) and 0xFF) - (c and 0xFF)).coerceIn(-120, 120).toFloat()
        }
        val tC = System.currentTimeMillis()
        scanMs = 0L
        scanCalls = 0
        var grid: Grid
        var best: Pair<ArrayList<Cell>, Int>
        val hinted = if (hint != null && hint.size == 19) Grid(hint.copyOfRange(0, 9), hint.copyOfRange(9, 19)) else null
        if (hinted != null && hinted.sane() && hinted.xs[8] < w && hinted.ys[9] < h) {
            grid = hinted
            best = scan(g, rb, w, h, hinted.xs, hinted.ys, tpl, reach = 24)
            // 用旧网格只认出很少的子，说明盘面/窗口变了，退回投影定位
            if (best.first.count { it.score >= 0.60 } < 12) {
                val g0 = locate(g, w, h)
                if (g0 != null) {
                    val b0 = scan(g, rb, w, h, g0.xs, g0.ys, tpl)
                    if (b0.first.count { it.score >= 0.60 } > best.first.count { it.score >= 0.60 }) {
                        grid = g0
                        best = b0
                    }
                }
            }
        } else {
            grid = locate(g, w, h) ?: return null
            best = scan(g, rb, w, h, grid.xs, grid.ys, tpl)
        }

        // 网格自校正：投影峰值偶尔把 dy 估小，越靠边漂移越大。用高分棋子的真实圆心反推 xs/ys 再扫一遍。
        repeat(2) {
            val good = best.first.filter { it.score >= 0.60 }
            if (good.size < 10) return@repeat
            val fx = fitLine(good.map { it.file.toDouble() to it.cx.toDouble() }) ?: return@repeat
            val fy = fitLine(good.map { it.rank.toDouble() to it.cy.toDouble() }) ?: return@repeat
            val xs2 = IntArray(9) { Math.round(fx.first + fx.second * it).toInt() }
            val ys2 = IntArray(10) { Math.round(fy.first + fy.second * it).toInt() }
            if (xs2[0] < 0 || ys2[0] < 0 || xs2[8] >= w || ys2[9] >= h) return@repeat
            val g2 = Grid(xs2, ys2)
            if (!g2.sane()) return@repeat
            if (Math.abs(g2.dx - grid.dx) < 0.8 && Math.abs(g2.dy - grid.dy) < 0.8 &&
                Math.abs(g2.xs[0] - grid.xs[0]) < 2.0 && Math.abs(g2.ys[0] - grid.ys[0]) < 2.0
            ) return@repeat
            // 自校正网格是按真实圆心拟合的，残差只有个位数，所以先用最小的 reach=12 扫一遍：
            // 范围越小越快，而且够不着棋盘边框、坐标标签这类离格点 30px 左右的杂散亮纹
            // （旧皮肤 (8,0) 那个「九」标签在 reach=32 时会被当成一颗將，score 0.144）。
            // 万一拟合网格残差偏大（reach=12 认不全），再逐级放大到 20、32 重试。
            var cand: Pair<ArrayList<Cell>, Int>? = null
            for (rc in intArrayOf(12, 20, 32)) {
                val c = scan(g, rb, w, h, xs2, ys2, tpl, reach = rc)
                cand = c
                if (c.first.count { it.score >= 0.60 } >= good.size) break
            }
            val c2 = cand!!
            if (c2.first.count { it.score >= 0.60 } >= good.size) {
                grid = g2
                best = c2
            }
        }

        // dy 兜底：投影偶尔把行距估大（实测 129.7 而真实约 119），最下面一两行整行漂出棋盘，
        // 读出来就少一整行、我方被误判成对面，然后开始乱走。这里在行距附近暴力扫一遍，
        // 取「认出来的子最多、总分最高」的那个网格。
        run {
            fun hits(list: List<Cell>) = list.count { it.score >= 0.60 }
            fun sumOf(list: List<Cell>) = list.fold(0.0) { a, c -> a + c.score }
            val broken = best.first.count { it.rank == 9 && it.score >= 0.60 } == 0 &&
                best.first.count { it.score >= 0.60 } < 12
            if (broken) {
                val y0 = grid.ys[0]
                val base = hits(best.first)
                var bg = grid
                var bc = best
                var bs = -1.0
                // 只在估计行距附近 ±12 像素扫，并且给 2.5 秒硬预算。
                // 原来扫 100..146 全区间、每档都跑一遍完整 scan（90 格 × 32 模板 × 48×48），
                // 残局里 broken 条件经常成立，一次 read 要几十秒——上层 9 秒超时后重发，
                // 单线程识别队列越堆越长，整局就此停摆（这是「跑一阵突然不动」的真正原因）。
                val dy0 = grid.dy.toInt()
                val lo = maxOf(70, dy0 - 12)
                val hi = minOf(170, dy0 + 12)
                val t0 = System.currentTimeMillis()
                for (dyi in lo..hi) {
                    if (System.currentTimeMillis() - t0 > 2500L) break
                    val ys = IntArray(10) { y0 + dyi * it }
                    if (ys[9] >= h || ys[0] < 0) break
                    val cand = scan(g, rb, w, h, grid.xs, ys, tpl)
                    val n = hits(cand.first)
                    if (n <= base) continue
                    val sc = n * 2.0 + sumOf(cand.first)
                    if (sc > bs) {
                        bs = sc
                        bg = Grid(grid.xs, ys)
                        bc = cand
                    }
                }
                grid = bg
                best = bc
            }
        }

        val cells = best.first
        val board = arrayOfNulls<Char>(90)
        for (c in cells) board[c.rank * 9 + c.file] = c.piece
        var unknown = best.second
        var low = cells.count { it.score < 0.55 }
        // 颜色校正：JJ / 天天 这类棋盘的棋子字形红黑完全一样，模板匹配只能认出「是什么子」、
        // 认不出「哪一方的子」。这里用圆盘内暗像素的 R-B 均值重新定色：
        // 实测 JJ 红子 ≈ +145、黑子 ≈ 0、空点 ≈ -30，故 >40 判红、<20 判黑，中间保留原判。
        run {
            val rc = 0.40 * minOf(grid.dx, grid.dy)
            for (i in cells.indices) {
                val c = cells[i]
                val t = c.piece.uppercaseChar()
                if (t !in "RNBAKCP") continue
                val rd = redness(argb, w, h, c.cx, c.cy, rc)
                val isRed = when {
                    rd > 40.0 -> true
                    rd < 20.0 -> false
                    else -> c.piece.isUpperCase()
                }
                val np = if (isRed) t else t.lowercaseChar()
                if (np != c.piece) {
                    cells[i] = Cell(c.file, c.rank, c.cx, c.cy, np, c.score, c.bright)
                    board[c.rank * 9 + c.file] = np
                }
            }
        }
        // 唯一性兜底：每方只有一个将/帅，少了就把"最像的那个子"改回来
        for (want in charArrayOf('K', 'k')) {
            var bi = -1
            for (i in cells.indices) if (cells[i].piece == want) { bi = i; break }
            if (bi >= 0) continue
            var bestI = -1
            var bestGain = 0.0
            for (i in cells.indices) {
                val c = cells[i]
                val kingScore = bestMatch(g, rb, w, h, c.cx, c.cy, 0.40 * minOf(grid.dx, grid.dy), tpl, want).second
                val gain = kingScore - c.score
                if (gain > bestGain) { bestGain = gain; bestI = i }
            }
            if (bestI >= 0 && bestGain > 0.02) {
                val c = cells[bestI]
                cells[bestI] = Cell(c.file, c.rank, c.cx, c.cy, want, c.score, c.bright)
                board[c.rank * 9 + c.file] = want
                if (low > 0) low--
            }
        }
        // 超出的低分格子改判成"除该兵种外"最像的那个，专治 車/砲 这类外形相近的误判。
        val caps = mapOf('K' to 1, 'A' to 2, 'B' to 2, 'N' to 2, 'R' to 2, 'C' to 2, 'P' to 5)
        for (set in listOf("KABNRCP", "kabnrcp")) {
            for (t in set) {
                val cap = caps[t.uppercaseChar()] ?: continue
                val idx = cells.indices.filter { cells[it].piece == t }.sortedByDescending { cells[it].score }
                if (idx.size <= cap) continue
                for (i in idx.drop(cap)) {
                    val c = cells[i]
                    val R0 = 0.40 * minOf(grid.dx, grid.dy)
                    val alt = bestMatch(g, rb, w, h, c.cx, c.cy, R0, tpl, exclude = setOf(t))
                    if (alt.first != ' ' && alt.second > 0.20) {
                        cells[i] = Cell(c.file, c.rank, c.cx, c.cy, alt.first, alt.second, c.bright)
                        board[c.rank * 9 + c.file] = alt.first
                    }
                }
            }
        }
        // 这里原来有一条「底线约束」（认为 0/9 行不可能是兵/炮，强制重判），**已删除**：
        // 红炮坐在对方底线是最常见的开局走法，那条规则会把「红炮」硬改成「車」。
        // 实测代价：一局里 炮在 f9，被读成 R，引擎据此以为己方多一个车、还顺手把黑车判成红车，
        // 之后连着十几步全是废棋。字形区分交给模板，位置合法性交给上层（对方无着可走就重读）。
        // 朝向归一：真人对战轮到执黑时，JJ 会把棋盘转 180°（红在上、黑在下）。
        // FEN 约定第 0 行是黑方底线，所以先找红帅：帅跑到上半盘就说明整盘是倒的，
        // 把每个子的 file/rank 翻 180°，网格标记 flipped（AutoPlayer 落点时按它换向）。
        // 不翻的后果：红相/仕被写到对方阵地，Pikafish 判非法局面直接退出进程
        // —— 2026-12-05 17:53 真人对战执黑实测，引擎连退 5 次、一步没算出来。
        run {
            val k = cells.firstOrNull { it.piece == 'K' }
            if (k != null && k.rank < 5) {
                for (i in cells.indices) {
                    val c = cells[i]
                    cells[i] = Cell(8 - c.file, 9 - c.rank, c.cx, c.cy, c.piece, c.score, c.bright)
                }
                board.fill(null)
                for (c in cells) board[c.rank * 9 + c.file] = c.piece
                grid = Grid(grid.xs, grid.ys, flipped = true)
            }
        }
        // 子力超编自愈：JJ 会给「上一步走的子」套一圈红色光晕，那一格的字形被糊掉。
        // 实测中心卒只认出 0.19 分、被当成車，黑方就成了 3 个車 —— 这种盘面喂给 Pikafish
        // 会直接退出进程（2026-12-05 真人对战实测，引擎连退 5 次一步没算）。
        // 这里用「每种子的数量上限」当硬约束反推：把超编那种棋子里分数最低的一格，
        // 排除该棋子重认一次。光晕会散、约束不会错。
        run {
            // 数量上限必须按「每一方」算：红兵 P 和黑卒 p 各 5 个，混在一起算会把红兵当成黑卒改掉。
            val cap = mapOf(
                'K' to 1, 'A' to 2, 'B' to 2, 'N' to 2, 'R' to 2, 'C' to 2, 'P' to 5,
                'k' to 1, 'a' to 2, 'b' to 2, 'n' to 2, 'r' to 2, 'c' to 2, 'p' to 5
            )
            val rr = 0.40 * minOf((grid.xs[8] - grid.xs[0]) / 8.0, (grid.ys[9] - grid.ys[0]) / 9.0)
            for (pass in 0 until 3) {
                val cnt = HashMap<Char, Int>()
                for (c in cells) cnt[c.piece] = (cnt[c.piece] ?: 0) + 1
                val over = cnt.entries.firstOrNull { (ch, n) -> n > (cap[ch] ?: 99) } ?: break
                val idx = cells.indices
                    .filter { cells[it].piece == over.key }
                    .minByOrNull { cells[it].score } ?: break
                val v = cells[idx]
                // 红黑两个写法要一起排除，否则「排除黑車」会认成红車，在两边的上限之间来回弹。
                val m = bestMatch(g, rb, w, h, v.cx, v.cy, rr, tpl,
                    exclude = setOf(v.piece, if (v.piece.isUpperCase()) v.piece.lowercaseChar() else v.piece.uppercaseChar()),
                    offsets = intArrayOf(0, -4, 4, -8, 8, -12, 12, -16, 16, -20, 20, -24, 24))
                if (m.first == ' ' || m.second <= 0.05) break
                cells[idx] = Cell(v.file, v.rank, v.cx, v.cy, m.first, m.second, v.bright)
                board[v.rank * 9 + v.file] = m.first
            }
        }

        low = cells.count { it.score < 0.55 }
        // 上一步走的那个子带白环：分数最高的那一格就是它（其余子最多只有棋盘线的干扰）
        var mover = 0.toChar()
        var gBest = 0.0
        for (c in cells) {
            // 用网格点而不是扫描出来的 c.cx/c.cy：模板匹配找的「棋子中心」会被白环和投影带偏，
            // 实测 sb1 的兵偏了 8px（扫描 886,1306 vs 网格 885,1314），环带只有 11px 宽，直接采到环外。
            val gScore = glowAt(argb, w, h, grid.xOf(c.file), grid.yOf(c.rank), 0.40 * minOf(grid.dx, grid.dy))
            if (gScore > gBest) { gBest = gScore; mover = c.piece }
        }
        lastGlow = gBest
        // 起点标记：JJ 在棋子出发的那一格（现在必须是空格）中心画白环 + 亮点。
        // 实测（4 张图 3 套皮肤）有标记时空格中心纯白占比 0.26~0.85，其余 58 个空格全是 0.000。
        // 没有起点标记就不算有上一手 —— 白环那一格再亮也不算数（青石板皮肤角落格会虚高到 0.41）。
        val occ = BooleanArray(90)
        for (c in cells) {
            val col = Math.round((c.cx - grid.xs[0]) / grid.dx).toInt()
            val row = Math.round((c.cy - grid.ys[0]) / grid.dy).toInt()
            if (col in 0..8 && row in 0..9) occ[row * 9 + col] = true
        }
        var oBest = 0.0
        for (row in 0..9) {
            for (col in 0..8) {
                if (occ[row * 9 + col]) continue
                val d = dotAt(argb, w, h, grid.xs[col], grid.ys[row])
                if (d > oBest) oBest = d
            }
        }
        lastOrigin = oBest
        // 0.60 是实测出来的分界：真白环最弱 0.701（炮的细环），假阳性天花板 0.494（青石板角落格）。
        // 原来写 0.70，正好卡在最弱的真环上，设备截图稍有偏差就判成「无上一手」。
        if (gBest < 0.60 || oBest < 0.10) mover = 0.toChar()
        val tZ = System.currentTimeMillis()
        lastPhases = "灰度=" + (tB - tA) + " 红度=" + (tC - tB) +
            " 扫描=" + scanMs + "(" + scanCalls + "次)" +
            " 其余=" + (tZ - tC - scanMs) + " 总=" + (tZ - tA)
        return Result(fen(board), grid, cells, unknown, low, mover)
    }

    /**
     * 上一手白环强度：JJ 给「上一步走的子」套一圈白色光环，环紧贴在棋子外沿外面。
     *
     * 判据 = 环带（r*1.24~r*1.46）的 min 通道均值 − 再往外一圈（r*1.70~r*1.92）的 min 通道均值，再 /40。
     *
     * 两个坑（都实测过）：
     *  1. 不能用绝对亮度：棋盘有明暗渐变（顶部、楚河一带偏亮），会把顶部的子全判成发光。
     *     所以比「环上」和「环外更远一圈」—— 光晕是局部环，背景是平的。
     *  2. 早期版本比的是「灰白像素占比（mn>=100 且 mx-mn<=50）」，在青石板皮肤上够用，
     *     但草地皮肤棋盘本身是浅灰（mn 130~150），普通格占比就会饱和到 0.74~1.00，
     *     真白环（mn≈188）只拿到 0.10，过不了门槛（dev11 实测漏检）。
     *     换成亮度差后：dev11 39.2、sb3 40.6、sb2 60.3、sb1 42.6，普通格全部 <=0。
     *  3. 红色环是另一种标记（可吃），红占比 >0.25 直接判 0。
     *     绿色环（可吃）min 通道很低，亮度差天然接近 0，不用额外排。
     */
    fun glowAt(argb: IntArray, w: Int, h: Int, cx: Int, cy: Int, r: Double): Double {
        fun ring(r0: Double, r1: Double): DoubleArray {
            var sumMin = 0.0
            var red = 0
            var total = 0
            var rad = r0
            while (rad <= r1) {
                var a = 0
                while (a < 360) {
                    val near = a % 90
                    if (near > 8 && near < 82) {
                        val x = (cx + rad * Math.cos(Math.toRadians(a.toDouble()))).toInt()
                        val y = (cy + rad * Math.sin(Math.toRadians(a.toDouble()))).toInt()
                        if (x in 1 until w - 1 && y in 1 until h - 1) {
                            val c = argb[y * w + x]
                            val cr = (c shr 16) and 0xFF
                            val cg = (c shr 8) and 0xFF
                            val cb = c and 0xFF
                            total++
                            sumMin += minOf(cr, cg, cb)
                            if (cr - cb >= 60 && cr >= 120) red++
                        }
                    }
                    a += 4
                }
                rad += 2.0
            }
            if (total == 0) return doubleArrayOf(0.0, 0.0)
            return doubleArrayOf(sumMin / total, red.toDouble() / total)
        }
        val inner = ring(r * 1.24, r * 1.46)
        val outer = ring(r * 1.70, r * 1.92)
        if (inner[1] > 0.25) return 0.0
        return ((inner[0] - outer[0]) / 40.0).coerceAtLeast(0.0)
    }

    /**
     * 起点标记强度：JJ 在棋子出发的那一格（现在是空格）中心画一个白环 + 亮点。
     * 半径 12px 圆盘里「纯白像素」（min>=200 且 max-min<=40）的占比。
     * 实测有标记时 0.26~0.85，普通空格（只有棋盘线交叉点、河界带）全是 0.000。
     */
    fun dotAt(argb: IntArray, w: Int, h: Int, cx: Int, cy: Int): Double {
        var white = 0
        var total = 0
        var rad = 0.0
        while (rad <= 12.0) {
            var a = 0
            while (a < 360) {
                val x = (cx + rad * Math.cos(Math.toRadians(a.toDouble()))).toInt()
                val y = (cy + rad * Math.sin(Math.toRadians(a.toDouble()))).toInt()
                if (x in 1 until w - 1 && y in 1 until h - 1) {
                    val c = argb[y * w + x]
                    val cr = (c shr 16) and 0xFF
                    val cg = (c shr 8) and 0xFF
                    val cb = c and 0xFF
                    val mn = minOf(cr, cg, cb)
                    total++
                    if (mn >= 200 && maxOf(cr, cg, cb) - mn <= 40) white++
                }
                a += 6
            }
            rad += 1.0
        }
        return if (total == 0) 0.0 else white.toDouble() / total
    }

    /**
     * 调试用：给一个格子坐标，返回每种棋子在该格的匹配分（从高到低）。
     * 用来查「这颗子到底被认成了什么、差多少分」，别靠猜。
     */
    fun scoresAt(
        argb: IntArray, w: Int, h: Int, tpl: List<Template>,
        cx: Int, cy: Int, r: Double
    ): List<Pair<Char, Double>> {
        val g = gray(argb, w, h)
        val rb = FloatArray(w * h)
        for (i in rb.indices) {
            val c = argb[i]
            rb[i] = (((c shr 16) and 0xFF) - (c and 0xFF)).coerceIn(-120, 120).toFloat()
        }
        val out = ArrayList<Pair<Char, Double>>()
        for (p in tpl.map { it.piece }.distinct()) {
            val m = bestMatch(g, rb, w, h, cx, cy, r, tpl, only = p)
            out.add(p to m.second)
        }
        out.sortByDescending { it.second }
        return out
    }

    /**
     * 只做「定位 + 有子判据」，不认棋子。生成模板时用：把盘面上每颗子的圆心交给 MakeTpl，
     * 模板位置和识别时的定位结果就完全一致。
     *
     * 以前 MakeTpl 自己再猜一遍位置（方框均值 ±32 + 圆盘均值 ±3），可它在两套皮肤上都会跑偏：
     * 新皮肤亮度分不开盘面和棋子，判据基本是噪声，实测把 (7,2) 的红炮定到 982,1033
     * （真实 1023,1062，偏 41px）。所以改成直接用这里的结果，不再让 MakeTpl 猜。
     */
    /** locateCells() 用的网格，dump 模式要把它打给 MakeTpl（模板半宽 = 0.40*min(dx,dy)）。 */
    @Volatile
    var lastLocatedGrid: Grid? = null
        private set

    fun locateCells(argb: IntArray, w: Int, h: Int): List<Cell>? {
        val g = gray(argb, w, h)
        val rb = FloatArray(w * h)
        for (i in rb.indices) {
            val c = argb[i]
            rb[i] = (((c shr 16) and 0xFF) - (c and 0xFF)).coerceIn(-120, 120).toFloat()
        }
        val grid = locate(g, w, h) ?: return null
        scanMs = 0L
        scanCalls = 0
        val (cells, _) = scan(g, rb, w, h, grid.xs, grid.ys, emptyList(), keepUnknown = true)
        lastLocatedGrid = grid
        return cells
    }

    private fun scan(
        g: FloatArray, rb: FloatArray, w: Int, h: Int,
        xs: IntArray, ys: IntArray, tpl: List<Template>,
        keepUnknown: Boolean = false,
        // 粗定位的搜索半径（像素）。locate() 的投影网格实测最多偏 29px，所以第一次扫必须给 32；
        // 按真实圆心拟合出来的自校正网格残差只有个位数，给 18 就够 —— 范围越小越快，
        // 也够不着棋盘边框/坐标标签这类离格点 30px 左右的杂散亮纹（旧皮肤 (8,0) 那个假子）。
        reach: Int = 32
    ): Pair<ArrayList<Cell>, Int> {
        val tScan = System.currentTimeMillis()
        scanCalls++
        val dx = (xs[8] - xs[0]) / 8.0
        val dy = (ys[9] - ys[0]) / 9.0
        val R = 0.40 * minOf(dx, dy)
        val rad = R.toInt()
        // 粗定位用的行前缀和缓冲（边长 = 2*(rad+reach)+1），整个 scan 复用一份
        val rp = DoubleArray((2 * rad + 2 * reach + 1) * (2 * rad + 2 * reach + 2))
        val cells = ArrayList<Cell>(32)
        var unknown = 0
        // 盘面基线：90 个交叉点各取一个稀疏圆盘均值，再取中位数。
        // 象棋盘上九成以上的格子是空的（最多 32 子 / 90 格），所以中位数一定是盘面颜色。
        // 判据阈值 = 基线 + 25，实测两套皮肤都留了 30 分以上的余量。
        val lumS = DoubleArray(90)
        val rbS = DoubleArray(90)
        var k = 0
        for (ri in 0 until 10) for (fi in 0 until 9) {
            var sl = 0.0; var sr = 0.0; var sn = 0
            val gx = xs[fi]; val gy = ys[ri]
            for (ddy in -rad..rad step 3) for (ddx in -rad..rad step 3) {
                if (ddx * ddx + ddy * ddy > R * R) continue
                val x = gx + ddx; val y = gy + ddy
                if (x < 0 || y < 0 || x >= w || y >= h) continue
                sl += g[y * w + x]; sr += rb[y * w + x]; sn++
            }
            lumS[k] = if (sn > 0) sl / sn else 0.0
            rbS[k] = if (sn > 0) sr / sn else 0.0
            k++
        }
        lumS.sort(); rbS.sort()
        val lumThr = (lumS[45] + 25.0).toFloat()
        val rbThr = (rbS[45] + 25.0).toFloat()

        // 棋子度图 pn：盘面处恒为 0，棋子处为正。
        // 定位（粗搜 + 细搜）原先直接用亮度 g，可两套皮肤里只有一套亮度能分开盘面和棋子：
        //   老皮肤（深绿盘 + 米白扁平子）亮度分得开（盘 58~113 / 子 171~194），色差分不开；
        //   新皮肤（青石板 + 木质圆棋）亮度完全分不开（盘 142~174 / 子 148~174），
        //   色差分得开（盘 5~18 / 子 57~109）。
        // 所以两条判据取或，各自减去盘面基线 + 25 再把负数截成 0，得到一张两套皮肤通用的
        // 「哪里是棋子」图。只在棋盘包围盒内建，省内存也省时间（约 1340×1380）。
        val bx0 = (xs[0] - 110).coerceAtLeast(0)
        val by0 = (ys[0] - 110).coerceAtLeast(0)
        val bx1 = (xs[8] + 110).coerceAtMost(w - 1)
        val by1 = (ys[9] + 110).coerceAtMost(h - 1)
        val bw = bx1 - bx0 + 1
        val bh = by1 - by0 + 1
        val pn = FloatArray(bw * bh)
        for (yy in 0 until bh) {
            val row = (by0 + yy) * w + bx0
            val o = yy * bw
            for (xx in 0 until bw) {
                val a = g[row + xx] - lumThr
                val b = rb[row + xx] - rbThr
                pn[o + xx] = (if (a > 0f) a else 0f) + (if (b > 0f) b else 0f)
            }
        }
        // 「算有子」的门槛：pn 必须明显为正。老皮肤棋子 52~75、新皮肤 15~67，
        // 而新皮肤棋盘右侧那圈草地的 pn 只有 4 左右，用 6 把它挡在外面。
        val PN_ON = 6f
        // 外圈占比门槛。走系统属性只是为了能调到 0 把所有候选的 ring 值打出来量一遍。
        val RING_MIN = (System.getProperty("xq.ring") ?: "0.70").toDouble()
        val RIN_IN = (System.getProperty("xq.rin") ?: "0.85").toDouble()

        for (fi in 0 until 9) {
            for (ri in 0 until 10) {
                var bestV = -1.0
                var bx = xs[fi]
                var by = ys[ri]
                // 粗定位：原来每个候选位置都把整块圆盘（R≈53、约 8800 像素）加一遍，
                // 169 个候选 × 90 格 ≈ 1.34 亿次读，是整次识别里最贵的一步。
                // 改成「行前缀和 + 等半径方框」：方框和 = 每行两次查表，一个候选只要 ~214 次运算，
                // 快 40 倍。圆盘换成方框只会让定位差 1 像素以内，后面的细搜（仍用精确圆盘）会修回来。
                // ±32：locate() 的投影峰值有系统偏移（实测最多偏 29px），±12 够不着。
                // 自校正后的网格由 read() 传 reach=18。
                val half = rad + reach
                val WW = 2 * half + 1
                val wx0 = xs[fi] - half - bx0
                val wy0 = ys[ri] - half - by0
                if (wx0 >= 0 && wy0 >= 0 && wx0 + WW <= bw && wy0 + WW <= bh) {
                    for (yy in 0 until WW) {
                        val base = (wy0 + yy) * bw + wx0
                        var rs = 0.0
                        val o = yy * (WW + 1)
                        for (xx in 0 until WW) { rs += pn[base + xx]; rp[o + xx + 1] = rs }
                    }
                    val span = 2 * rad + 1
                    val area = span.toDouble() * span
                    for (oy in 0..(2 * reach) step 2) for (ox in 0..(2 * reach) step 2) {
                        var s = 0.0
                        for (yy in oy until oy + span) {
                            val o = yy * (WW + 1)
                            s += rp[o + ox + span] - rp[o + ox]
                        }
                        val v = s / area
                        if (v > bestV) { bestV = v; bx = bx0 + wx0 + ox + rad; by = by0 + wy0 + oy + rad }
                    }
                } else {
                    // 贴边放不下完整窗口：退回精确圆盘算法（很少走到）
                    for (oy in -reach..reach step 2) for (ox in -reach..reach step 2) {
                        val px = (xs[fi] + ox - bx0).coerceIn(rad, bw - rad - 1)
                        val py = (ys[ri] + oy - by0).coerceIn(rad, bh - rad - 1)
                        var s = 0.0; var n = 0
                        for (ddy in -rad..rad) for (ddx in -rad..rad) {
                            if (ddx * ddx + ddy * ddy > R * R) continue
                            s += pn[(py + ddy) * bw + (px + ddx)]; n++
                        }
                        val v = if (n > 0) s / n else 0.0
                        if (v > bestV) { bestV = v; bx = px + bx0; by = py + by0 }
                    }
                }
                var pieceN = 0; var discN = 0
                var ringN = 0; var ringOn = 0
                val qx0 = bx - bx0; val qy0 = by - by0
                val rin2 = (RIN_IN * R) * (RIN_IN * R)
                for (ddy in -rad..rad) for (ddx in -rad..rad) {
                    val d2 = ddx * ddx + ddy * ddy
                    if (d2 > R * R) continue
                    val qx = qx0 + ddx; val qy = qy0 + ddy
                    if (qx < 0 || qy < 0 || qx >= bw || qy >= bh) continue
                    val on = pn[qy * bw + qx] > PN_ON
                    discN++
                    if (on) pieceN++
                    if (d2 >= rin2) { ringN++; if (on) ringOn++ }
                }
                val bright = if (discN > 0) pieceN.toDouble() / discN else 0.0
                // 外圈判据：真棋子的圆盘边缘一圈全在棋子内部，pn 处处为正；
                // 棋盘上的杂散亮纹（坐标标签、边框线）填不满一圈。
                // 实测旧皮肤 (8,0) 那个假位置 bright=0.56 压线，但外圈几乎没有棋子度。
                // bright 不能单纯抬高 —— 真棋子是双峰的（红子 0.99~1.00、黑子 0.60~0.78）。
                val ring = if (ringN > 0) ringOn.toDouble() / ringN else 0.0
                // 阈值走系统属性，只为了能把它调到 0 把所有候选的 ring 值打出来量一遍。
                if (bright < 0.45 || ring < RING_MIN) continue

                var fx2 = bx; var fy2 = by; var fineV = -1.0
                for (ddy in -3..3) for (ddx in -3..3) {
                    val px = (qx0 + ddx).coerceIn(rad, bw - rad - 1)
                    val py = (qy0 + ddy).coerceIn(rad, bh - rad - 1)
                    var s = 0.0; var n = 0
                    for (yy in -rad..rad) for (xx in -rad..rad) {
                        if (xx * xx + yy * yy > R * R) continue
                        s += pn[(py + yy) * bw + (px + xx)]; n++
                    }
                    val v = if (n > 0) s / n else 0.0
                    if (v > fineV) { fineV = v; fx2 = px + bx0; fy2 = py + by0 }
                }
                // 粗定位范围有 ±32，相邻格的子可能被吸过来。找到的位置如果离别的格点更近，
                // 那它属于那一格，这格直接算空 —— 否则同一颗子会被记两次。
                // locate() 的网格实测最多偏 29px，远小于半格（65px），所以这个判据不会误杀。
                val cfi = Math.round((fx2 - xs[0]) / dx).toInt()
                val cri = Math.round((fy2 - ys[0]) / dy).toInt()
                if (cfi != fi || cri != ri) continue
                var m = bestMatch(g, rb, w, h, fx2, fy2, R, tpl)
                // 分数太低说明这颗子的渲染尺寸不对（JJ 给「上一步走的子」加光晕并略微放大，
                // 实测被放大的中心卒只有 0.19 分，而旁边同样的卒 0.96）。放宽采样半径再试一遍。
                if (m.second < 0.45) {
                    val m2 = bestMatch(g, rb, w, h, fx2, fy2, R, tpl,
                        scales = doubleArrayOf(1.00),
                        offsets = intArrayOf(0, -4, 4, -8, 8, -12, 12, -16, 16, -20, 20, -24, 24))
                    if (System.getProperty("xq.dbg") != null) {
                        val pp = bestMatch(g, rb, w, h, fx2, fy2 - 24, R, tpl, only = 'p')
                        val pr = bestMatch(g, rb, w, h, fx2, fy2 - 24, R, tpl, only = 'r')
                        println("    probe at ${fx2},${fy2 - 24}  p=${pp.second} r=${pr.second}")
                    }
                    if (System.getProperty("xq.dbg") != null) println("  retry ($fi,$ri) at $fx2,$fy2  m1=${m.first}/${m.second}  m2=${m2.first}/${m2.second}")
                    if (m2.second > m.second) m = m2
                }
                if (m.first == ' ' && !keepUnknown) { unknown++; continue }
                cells.add(Cell(fi, ri, fx2, fy2, m.first, m.second, bright, ring))
            }
        }
        scanMs += System.currentTimeMillis() - tScan
        return cells to unknown
    }

    /** 最小二乘 y = a + b*i */
    private fun fitLine(pts: List<Pair<Double, Double>>): Pair<Double, Double>? {
        if (pts.size < 2) return null
        val n = pts.size.toDouble()
        val sx = pts.sumOf { it.first }
        val sy = pts.sumOf { it.second }
        val sxx = pts.sumOf { it.first * it.first }
        val sxy = pts.sumOf { it.first * it.second }
        val den = n * sxx - sx * sx
        if (Math.abs(den) < 1e-6) return null
        val b = (n * sxy - sx * sy) / den
        val a = (sy - b * sx) / n
        return a to b
    }

    fun fen(board: Array<Char?>): String {
        val sb = StringBuilder()
        for (row in 0 until 10) {
            var empty = 0
            for (f in 0 until 9) {
                val c = board[row * 9 + f]
                if (c == null) empty++ else {
                    if (empty > 0) { sb.append(empty); empty = 0 }
                    sb.append(c)
                }
            }
            if (empty > 0) sb.append(empty)
            if (row < 9) sb.append('/')
        }
        return sb.toString()
    }
}
