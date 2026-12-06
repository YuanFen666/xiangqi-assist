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
        val bright: Double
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
        val xs = fitGrid(peaks(colProf, 60, 0.30), 9) ?: return null
        val ys = fitGrid(peaks(rowProf, 60, 0.30), 10) ?: return null
        val gr = Grid(xs, ys)
        return if (gr.sane()) gr else null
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
    private fun redness(argb: IntArray, w: Int, h: Int, cx: Int, cy: Int, R: Double): Double {
        var sum = 0.0
        var n = 0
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
            if (lum0 > 120) continue
            sum += r0 - b0
            n++
        }
        return if (n < 25) 0.0 else sum / n
    }

    /** 上一帧最亮的那圈光晕强度，调试/日志用 */
    @Volatile
    var lastGlow: Double = 0.0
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
            rb[i] = (((c shr 16) and 0xFF) - (c and 0xFF)).coerceIn(-40, 40).toFloat()
        }
        val tC = System.currentTimeMillis()
        scanMs = 0L
        scanCalls = 0
        var grid: Grid
        var best: Pair<ArrayList<Cell>, Int>
        val hinted = if (hint != null && hint.size == 19) Grid(hint.copyOfRange(0, 9), hint.copyOfRange(9, 19)) else null
        if (hinted != null && hinted.sane() && hinted.xs[8] < w && hinted.ys[9] < h) {
            grid = hinted
            best = scan(g, rb, w, h, hinted.xs, hinted.ys, tpl)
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
            val cand = scan(g, rb, w, h, xs2, ys2, tpl)
            if (cand.first.count { it.score >= 0.60 } >= good.size) {
                grid = g2
                best = cand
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
            val gScore = glowAt(argb, w, h, c.cx, c.cy, 0.40 * minOf(grid.dx, grid.dy))
            if (gScore > gBest) { gBest = gScore; mover = c.piece }
        }
        lastGlow = gBest
        if (gBest < 0.15) mover = 0.toChar()
        val tZ = System.currentTimeMillis()
        lastPhases = "灰度=" + (tB - tA) + " 红度=" + (tC - tB) +
            " 扫描=" + scanMs + "(" + scanCalls + "次)" +
            " 其余=" + (tZ - tC - scanMs) + " 总=" + (tZ - tA)
        return Result(fen(board), grid, cells, unknown, low, mover)
    }

    /**
     * 白色光晕强度：JJ 给「上一步走的子」套一圈浅色光环，环紧贴在棋子外沿外面。
     *
     * 两个坑（都实测过）：
     *  1. 不能用绝对亮度：棋盘有明暗渐变（顶部、楚河一带偏亮），会把顶部的子全判成发光。
     *     所以比「环上」和「环外更远一圈」的灰白比例之差 —— 光晕是局部环，背景是平的。
     *  2. 红色环是另一种标记（可吃/被吃），强度比白环还高（实测 0.48 vs 0.31）。
     *     用「红像素占比」把它排掉：白环 RGB 约 (125,135,145) 红占比 0%，红环红占比 50%+。
     */
    fun glowAt(argb: IntArray, w: Int, h: Int, cx: Int, cy: Int, r: Double): Double {
        fun ring(r0: Double, r1: Double): DoubleArray {
            var gray = 0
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
                            val mx = maxOf(cr, cg, cb)
                            val mn = minOf(cr, cg, cb)
                            total++
                            if (mn >= 100 && mx - mn <= 50) gray++
                            if (cr - cb >= 60 && cr >= 120) red++
                        }
                    }
                    a += 4
                }
                rad += 2.0
            }
            if (total == 0) return doubleArrayOf(0.0, 0.0)
            return doubleArrayOf(gray.toDouble() / total, red.toDouble() / total)
        }
        val inner = ring(r * 1.24, r * 1.46)
        val outer = ring(r * 1.70, r * 1.92)
        if (inner[1] > 0.25) return 0.0
        return (inner[0] - outer[0]).coerceAtLeast(0.0)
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
            rb[i] = (((c shr 16) and 0xFF) - (c and 0xFF)).coerceIn(-40, 40).toFloat()
        }
        val out = ArrayList<Pair<Char, Double>>()
        for (p in tpl.map { it.piece }.distinct()) {
            val m = bestMatch(g, rb, w, h, cx, cy, r, tpl, only = p)
            out.add(p to m.second)
        }
        out.sortByDescending { it.second }
        return out
    }

    private fun scan(
        g: FloatArray, rb: FloatArray, w: Int, h: Int,
        xs: IntArray, ys: IntArray, tpl: List<Template>
    ): Pair<ArrayList<Cell>, Int> {
        val tScan = System.currentTimeMillis()
        scanCalls++
        val dx = (xs[8] - xs[0]) / 8.0
        val dy = (ys[9] - ys[0]) / 9.0
        val R = 0.40 * minOf(dx, dy)
        val rad = R.toInt()
        // 粗定位用的行前缀和缓冲（边长 = 2*(rad+12)+1），整个 scan 复用一份
        val rp = DoubleArray((2 * rad + 25) * (2 * rad + 26))
        val cells = ArrayList<Cell>(32)
        var unknown = 0
        for (fi in 0 until 9) {
            for (ri in 0 until 10) {
                var bestV = -1.0
                var bx = xs[fi]
                var by = ys[ri]
                // 粗定位：原来每个候选位置都把整块圆盘（R≈53、约 8800 像素）加一遍，
                // 169 个候选 × 90 格 ≈ 1.34 亿次读，是整次识别里最贵的一步。
                // 改成「行前缀和 + 等半径方框」：方框和 = 每行两次查表，一个候选只要 ~214 次运算，
                // 快 40 倍。圆盘换成方框只会让定位差 1 像素以内，后面的细搜（仍用精确圆盘）会修回来。
                val half = rad + 12
                val WW = 2 * half + 1
                val lx0 = (xs[fi] - half).coerceAtLeast(0)
                val ly0 = (ys[ri] - half).coerceAtLeast(0)
                if (xs[fi] + half <= w - 1 && ys[ri] + half <= h - 1 && lx0 == xs[fi] - half && ly0 == ys[ri] - half) {
                    for (yy in 0 until WW) {
                        val base = (ly0 + yy) * w + lx0
                        var rs = 0.0
                        val o = yy * (WW + 1)
                        for (xx in 0 until WW) { rs += g[base + xx]; rp[o + xx + 1] = rs }
                    }
                    val span = 2 * rad + 1
                    val area = span.toDouble() * span
                    for (oy in 0..24 step 2) for (ox in 0..24 step 2) {
                        var s = 0.0
                        for (yy in oy until oy + span) {
                            val o = yy * (WW + 1)
                            s += rp[o + ox + span] - rp[o + ox]
                        }
                        val v = s / area
                        if (v > bestV) { bestV = v; bx = lx0 + ox + rad; by = ly0 + oy + rad }
                    }
                } else {
                    // 贴边放不下完整窗口：退回原来的精确圆盘算法（很少走到）
                    for (oy in -12..12 step 2) for (ox in -12..12 step 2) {
                        val px = (xs[fi] + ox).coerceIn(rad, w - rad - 1)
                        val py = (ys[ri] + oy).coerceIn(rad, h - rad - 1)
                        var s = 0.0; var n = 0
                        for (ddy in -rad..rad) for (ddx in -rad..rad) {
                            if (ddx * ddx + ddy * ddy > R * R) continue
                            s += g[(py + ddy) * w + (px + ddx)]; n++
                        }
                        val v = if (n > 0) s / n else 0.0
                        if (v > bestV) { bestV = v; bx = px; by = py }
                    }
                }
                var brightN = 0; var discN = 0
                for (ddy in -rad..rad) for (ddx in -rad..rad) {
                    if (ddx * ddx + ddy * ddy > R * R) continue
                    discN++
                    if (g[(by + ddy) * w + (bx + ddx)] > 175f) brightN++
                }
                val bright = if (discN > 0) brightN.toDouble() / discN else 0.0
                if (bright < 0.45) continue

                var fx2 = bx; var fy2 = by; var fineV = -1.0
                for (ddy in -3..3) for (ddx in -3..3) {
                    val px = (bx + ddx).coerceIn(rad, w - rad - 1)
                    val py = (by + ddy).coerceIn(rad, h - rad - 1)
                    var s = 0.0; var n = 0
                    for (yy in -rad..rad) for (xx in -rad..rad) {
                        if (xx * xx + yy * yy > R * R) continue
                        s += g[(py + yy) * w + (px + xx)]; n++
                    }
                    val v = if (n > 0) s / n else 0.0
                    if (v > fineV) { fineV = v; fx2 = px; fy2 = py }
                }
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
                if (m.first == ' ') { unknown++; continue }
                cells.add(Cell(fi, ri, fx2, fy2, m.first, m.second, bright))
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
