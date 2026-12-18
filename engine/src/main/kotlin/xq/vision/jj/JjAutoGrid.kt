package xq.vision.jj

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sqrt

/**
 * 全自动棋盘定位（移植自 tools/tmp/emu/auto5.js，已在 7 张真机截图上验证与手工网格一致）。
 * 输入：整屏 ARGB 像素（Bitmap.getPixels 格式，屏幕坐标）。
 * 输出：9 列 10 行的格心网格 (x0, dx, y0, dy)，以及换算成 JjVision 四点角标的 corners()。
 *
 * 思路：
 *  1. 竖线：逐列统计「比左右 ±3 暗 12 以上」的 y 占比 -> 9 条竖线间距晶格 -> 最小二乘精修。
 *  2. 楚河缺口：中间 7 列各自找「竖线缺一段」的最长区段，取众数 -> 缺口中心 = 第 4.5 行（绝对锚点）。
 *  3. 横线：逐行统计「比上下 ±3 暗 12 以上」的 x 占比 -> 峰列表；用楚河中心锚定，搜 dy 115..124，最近邻迭代拟合，
 *     每轮校验「行 4 贴缺口上沿、行 5 贴缺口下沿」，防止整体错一行。
 *  4. 不依赖主题颜色、不依赖棋子位置；只要求棋盘竖线和楚河可见。
 */
class JjAutoGridResult(
    val ok: Boolean,
    val x0: Double, val dx: Double, val y0: Double, val dy: Double,
    val colHits: Int, val rowHits: Int,
    val reason: String = "",
    /** 透视四角 [TLx,TLy, TRx,TRy, BRx,BRy, BLx,BLy]（格心，屏幕坐标）；null 时按线性网格退化成矩形 */
    val quad: FloatArray? = null
) {
    /** JjVision 需要的 4 角：[TLx,TLy, TRx,TRy, BRx,BRy, BLx,BLy]（四角格心，屏幕坐标）。 */
    fun corners(): FloatArray {
        val q = quad
        if (q != null && q.size == 8) return q.copyOf()
        return floatArrayOf(
            x0.toFloat(), y0.toFloat(),
            (x0 + 8 * dx).toFloat(), y0.toFloat(),
            (x0 + 8 * dx).toFloat(), (y0 + 9 * dy).toFloat(),
            x0.toFloat(), (y0 + 9 * dy).toFloat()
        )
    }
}

object JjAutoGrid {

    private class Pt(val i: Int, val v: Double)

    private class Lat(var x0: Double, var sp: Double, var hit: Int, var sum: Double)
    private class Fit(val a: Double, val b: Double, val m: Int, val err: Double)

    fun detect(px: IntArray, w: Int, h: Int): JjAutoGridResult {
        if (w < 200 || h < 200 || px.size < w * h) return fail("像素不足")
        val k = w / 1145.0
        val L = luminance(px, w, h)

        // ---------- 列 ----------
        val cs = colScore(L, w, h, (0.1 * h).toInt(), (0.75 * h).toInt())
        val cp = peaks(cs, 10.0, 20, 0, w)
        var cl = lattice(cp, w * 0.075, w * 0.125, 9, 4.0, 7, w) ?: return fail("列晶格失败")
        var cf = refine(cl, 9, 5.0, cp)
        if (cf.m < 7) return fail("列精修失败 m=${cf.m}")
        val colX0 = cf.a
        val colDx = cf.b
        val xa = max(0, (colX0 - 0.2 * colDx).roundToInt())
        val xb = minOf(w - 1, (colX0 + 8 * colDx + 0.2 * colDx).roundToInt())

        // ---------- 楚河缺口 ----------
        val gaps = ArrayList<DoubleArray>()
        val gLo = (0.35 * h).toInt()
        val gHi = (0.65 * h).toInt()
        for (c in 1..7) {
            val xk = (colX0 + c * colDx).roundToInt()
            if (xk < 8 || xk >= w - 8) continue
            val on = BooleanArray(h)
            for (y in 4 until h - 4) {
                var best = 1e9
                var bx = xk
                for (x in xk - 4..xk + 4) {
                    val l = L[y * w + x].toDouble()
                    if (l < best) { best = l; bx = x }
                }
                val side = (L[y * w + bx - 6].toDouble() + L[y * w + bx + 6].toDouble()) / 2.0
                on[y] = side - best > 22.0
            }
            val sm = BooleanArray(h)
            for (y in 2 until h - 2) {
                var s = 0
                for (i in -2..2) if (on[y + i]) s++
                sm[y] = s >= 3
            }
            var bestLen = 0
            var bs = 0
            var be = 0
            var cur = -1
            for (y in gLo until gHi) {
                if (!sm[y]) {
                    if (cur < 0) cur = y
                } else if (cur >= 0) {
                    if (y - cur > bestLen) { bestLen = y - cur; bs = cur; be = y - 1 }
                    cur = -1
                }
            }
            if (cur >= 0 && gHi - cur > bestLen) { bestLen = gHi - cur; bs = cur; be = gHi - 1 }
            // 缺口长度应接近一格
            if (bestLen > 60 * k && bestLen < 170 * k) gaps.add(doubleArrayOf(bs.toDouble(), be.toDouble(), bestLen.toDouble()))
        }
        if (gaps.isEmpty()) return fail("没找到楚河缺口")
        val maxLen = gaps.maxOf { it[2] }
        val gg = gaps.filter { it[2] >= 0.75 * maxLen }.sortedBy { it[0] }
        val gm = gg[gg.size / 2]
        val g0 = gm[0]
        val g1 = gm[1]
        val yr = (g0 + g1) / 2.0

        // ---------- 行 ----------
        val rs = rowScore(L, w, h, xa, xb)
        val rp = peaks(rs, 12.0, 25, (0.1 * h).toInt(), (0.95 * h).toInt())
        if (rp.size < 6) return fail("横线峰太少 ${rp.size}")

        var best: Fit? = null
        var d = 115.0 * k
        val dEnd = 124.0 * k
        while (d <= dEnd + 1e-9) {
            var off = -2.0
            while (off <= 2.0 + 1e-9) {
                var a0 = yr + (off - 4.5) * d
                var b0 = d
                var c: Fit? = null
                for (it in 0..1) {
                    c = assign(rp, a0, b0, if (it == 0) 9.0 else 5.0)
                    if (c.m < 7) { c = null; break }
                    // 楚河锚点校验：行 4 贴缺口上沿、行 5 贴缺口下沿
                    if (abs((c.a + 4 * c.b) - g0) > 9.0 || abs((c.a + 5 * c.b) - g1) > 9.0) { c = null; break }
                    a0 = c.a; b0 = c.b
                }
                if (c != null && c.m >= 7) {
                    val cur = best
                    if (cur == null || c.m > cur.m || (c.m == cur.m && c.err < cur.err)) best = c
                }
                off += 0.5
            }
            d += 0.25
        }
        val rf = best ?: return fail("行晶格失败")
        val quad = refineByPieces(px, w, h, colX0, colDx, rf.a, rf.b)
        return JjAutoGridResult(true, colX0, colDx, rf.a, rf.b, cf.m, rf.m, "ok", quad)
    }

    private fun fail(why: String) = JjAutoGridResult(false, 0.0, 0.0, 0.0, 0.0, 0, 0, why)

    /**
     * 棋子中心精修（透视 + 线/子错位一起修）：
     *  行列线暗谷中心与棋子图形中心并不重合（棋盘上窄下宽，边框线还比棋子中心低 3~5px），
     *  而识别采样必须落在棋子中心。做法：在粗网格每格附近找一块「木色」连通域（R-B>22 且 R>80），
     *  取外接框中心当该格棋子中心；全部点用归一化 DLT 拟合单应（透视），迭代最多 3 轮。
     *  找不到足够棋子或结果离谱返回 null，调用方退回粗线性矩形。
     */
    private fun refineByPieces(px: IntArray, w: Int, h: Int, x0: Double, dx: Double, y0: Double, dy: Double): FloatArray? {
        val cell = (dx + dy) / 2.0
        if (cell < 20.0) return null
        val rough = floatArrayOf(
            x0.toFloat(), y0.toFloat(),
            (x0 + 8 * dx).toFloat(), y0.toFloat(),
            (x0 + 8 * dx).toFloat(), (y0 + 9 * dy).toFloat(),
            x0.toFloat(), (y0 + 9 * dy).toFloat()
        )
        var quad = rough
        for (iter in 0..2) {
            val us = ArrayList<Double>(); val vs = ArrayList<Double>()
            val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
            for (sq in 0..89) {
                val c = sq % 9; val r = sq / 9
                val p = JjGridMap.map(quad, c / 8.0, r / 9.0)
                val ctr = pieceCenter(px, w, h, p[0], p[1], cell) ?: continue
                us.add(c / 8.0); vs.add(r / 9.0); xs.add(ctr[0]); ys.add(ctr[1])
            }
            if (xs.size < 8) return if (iter == 0) null else quad
            val rows = vs.distinct().size
            val cols = us.distinct().size
            if (rows < 3 || cols < 3) return if (iter == 0) null else quad
            val nq = fitHomography(us, vs, xs, ys) ?: return if (iter == 0) rough else quad
            var bad = false
            for (i in 0 until 4) {
                if (abs(nq[i * 2] - rough[i * 2]) > 0.8 * cell || abs(nq[i * 2 + 1] - rough[i * 2 + 1]) > 0.8 * cell) bad = true
            }
            if (bad) return if (iter == 0) rough else quad
            var moved = 0.0
            for (i in 0 until 8) moved = max(moved, abs(nq[i] - quad[i]).toDouble())
            quad = nq
            if (moved < 0.2) break
        }
        return quad
    }

    /** 在预测中心附近找一块木色连通域（棋子），返回外接框中心；附近没子/形状不对返回 null。
     *  preferFace=true 时优先返回「棋子内圈亮面」的中心：黑子外圈 3D 倒角把最外沿的木色圆环
     *  往下多带出 5~7px，圆盘外接框中心比字面中心低，固定半径采样会把黑「車」切偏成卒。 */
    internal fun pieceCenter(px: IntArray, w: Int, h: Int, cx: Double, cy: Double, cell: Double, preferFace: Boolean = false): DoubleArray? {
        val half = max(10, (cell * 0.85).roundToInt())
        val xa = max(0, cx.roundToInt() - half); val xb = minOf(w - 1, cx.roundToInt() + half)
        val ya = max(0, cy.roundToInt() - half); val yb = minOf(h - 1, cy.roundToInt() + half)
        if (xb - xa < 8 || yb - ya < 8) return null
        val bw = xb - xa + 1; val bh = yb - ya + 1
        val seen = BooleanArray(bw * bh)
        val stack = IntArray(bw * bh)
        var bestArea = 0
        var bminx = 0; var bmaxx = 0; var bminy = 0; var bmaxy = 0
        var faceArea = 0
        var fminx = 0; var fmaxx = 0; var fminy = 0; var fmaxy = 0
        // 窗口内所有木色连通域都扫一遍，取「不贴窗边」的最大块当棋子（贴边的多半是隔壁棋子的边角）
        for (sy in ya..yb) {
            for (sx in xa..xb) {
                val idx = (sy - ya) * bw + (sx - xa)
                if (seen[idx] || !isWarmPx(px[sy * w + sx])) continue
                var sp = 0
                seen[idx] = true; stack[sp++] = idx
                var minx = sx; var maxx = sx; var miny = sy; var maxy = sy; var cnt = 0
                var touch = false
                while (sp > 0) {
                    val cur = stack[--sp]
                    val x = xa + cur % bw; val y = ya + cur / bw
                    cnt++
                    if (x < minx) minx = x
                    if (x > maxx) maxx = x
                    if (y < miny) miny = y
                    if (y > maxy) maxy = y
                    if (x == xa || x == xb || y == ya || y == yb) touch = true
                    if (x > xa) { val ni = cur - 1; if (!seen[ni] && isWarmPx(px[y * w + x - 1])) { seen[ni] = true; stack[sp++] = ni } }
                    if (x < xb) { val ni = cur + 1; if (!seen[ni] && isWarmPx(px[y * w + x + 1])) { seen[ni] = true; stack[sp++] = ni } }
                    if (y > ya) { val ni = cur - bw; if (!seen[ni] && isWarmPx(px[(y - 1) * w + x])) { seen[ni] = true; stack[sp++] = ni } }
                    if (y < yb) { val ni = cur + bw; if (!seen[ni] && isWarmPx(px[(y + 1) * w + x])) { seen[ni] = true; stack[sp++] = ni } }
                }
                if (touch) continue
                if (cnt > bestArea) { bestArea = cnt; bminx = minx; bmaxx = maxx; bminy = miny; bmaxy = maxy }
                if (preferFace) {
                    val cw = maxx - minx + 1; val ch = maxy - miny + 1
                    if (cw >= 0.55 * cell && cw <= 0.82 * cell && ch >= 0.55 * cell && ch <= 0.82 * cell &&
                        abs(cw - ch) <= 0.18 * max(cw, ch) && cnt >= 0.12 * cell * cell && cnt > faceArea) {
                        faceArea = cnt; fminx = minx; fmaxx = maxx; fminy = miny; fmaxy = maxy
                    }
                }
            }
        }
        if (preferFace && faceArea > 0) {
            val fx = (fminx + fmaxx) / 2.0; val fy = (fminy + fmaxy) / 2.0
            if (abs(fx - cx) <= 0.5 * cell && abs(fy - cy) <= 0.5 * cell) return doubleArrayOf(fx, fy)
        }
        if (bestArea == 0) return null
        val bwid = bmaxx - bminx + 1; val bhgt = bmaxy - bminy + 1
        if (bwid < 0.50 * cell || bwid > 1.06 * cell || bhgt < 0.50 * cell || bhgt > 1.06 * cell) return null
        if (abs(bwid - bhgt) > 0.22 * max(bwid, bhgt)) return null
        if (bestArea < 0.12 * cell * cell) return null
        val ccx = (bminx + bmaxx) / 2.0; val ccy = (bminy + bmaxy) / 2.0
        if (abs(ccx - cx) > 0.5 * cell || abs(ccy - cy) > 0.5 * cell) return null
        return doubleArrayOf(ccx, ccy)
    }

    private fun isWarmPx(v: Int): Boolean {
        val r = (v shr 16) and 0xFF
        val b = v and 0xFF
        return r - b > 40 && r > 120
    }

    /** 用 (u,v)->(x,y) 点对做归一化 DLT 拟合单应（h8=1）；点数不足/退化返回 null。输出四角 [TL,TR,BR,BL]。 */
    private fun fitHomography(us: List<Double>, vs: List<Double>, xs: List<Double>, ys: List<Double>): FloatArray? {
        val n = xs.size
        if (n < 8) return null
        var mx = 0.0; var my = 0.0
        for (i in 0 until n) { mx += xs[i]; my += ys[i] }
        mx /= n; my /= n
        var sc = 0.0
        for (i in 0 until n) sc += abs(xs[i] - mx) + abs(ys[i] - my)
        sc /= (2.0 * n)
        if (sc < 1.0) sc = 1.0
        val A = Array(8) { DoubleArray(9) }
        for (i in 0 until n) {
            val u = us[i]; val v = vs[i]
            val X = (xs[i] - mx) / sc; val Y = (ys[i] - my) / sc
            val r1 = doubleArrayOf(u, v, 1.0, 0.0, 0.0, 0.0, -X * u, -X * v)
            val r2 = doubleArrayOf(0.0, 0.0, 0.0, u, v, 1.0, -Y * u, -Y * v)
            for (a in 0 until 8) {
                for (c in 0 until 8) A[a][c] += r1[a] * r1[c] + r2[a] * r2[c]
                A[a][8] += r1[a] * X + r2[a] * Y
            }
        }
        val H = solveLinear8(A) ?: return null
        fun ev(u: Double, v: Double): DoubleArray {
            val wg = H[6] * u + H[7] * v + 1.0
            if (abs(wg) < 1e-6) return doubleArrayOf(Double.NaN, Double.NaN)
            return doubleArrayOf(
                mx + sc * (H[0] * u + H[1] * v + H[2]) / wg,
                my + sc * (H[3] * u + H[4] * v + H[5]) / wg
            )
        }
        val tl = ev(0.0, 0.0); val tr = ev(1.0, 0.0); val br = ev(1.0, 1.0); val bl = ev(0.0, 1.0)
        val out = floatArrayOf(
            tl[0].toFloat(), tl[1].toFloat(), tr[0].toFloat(), tr[1].toFloat(),
            br[0].toFloat(), br[1].toFloat(), bl[0].toFloat(), bl[1].toFloat()
        )
        for (v in out) if (v.isNaN()) return null
        return out
    }

    private fun solveLinear8(A0: Array<DoubleArray>): DoubleArray? {
        val n = 8
        val A = Array(n) { A0[it].copyOf() }
        for (col in 0 until n) {
            var piv = col
            for (r in col + 1 until n) if (abs(A[r][col]) > abs(A[piv][col])) piv = r
            if (abs(A[piv][col]) < 1e-9) return null
            val tmp = A[col]; A[col] = A[piv]; A[piv] = tmp
            val dv = A[col][col]
            for (c in col..n) A[col][c] /= dv
            for (r in 0 until n) {
                if (r == col) continue
                val f = A[r][col]
                if (f != 0.0) for (c in col..n) A[r][c] -= f * A[col][c]
            }
        }
        return DoubleArray(n) { A[it][n] }
    }

    private fun luminance(px: IntArray, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        for (i in 0 until w * h) {
            val v = px[i]
            val r = (v shr 16) and 0xFF
            val g = (v shr 8) and 0xFF
            val b = v and 0xFF
            out[i] = (0.299 * r + 0.587 * g + 0.114 * b).toFloat()
        }
        return out
    }

    private fun colScore(L: FloatArray, w: Int, h: Int, y0: Int, y1: Int): DoubleArray {
        val s = DoubleArray(w)
        val den = max(30, (y1 - y0) / 2)
        for (x in 4 until w - 4) {
            var v = 0.0
            var n = 0
            var y = y0
            while (y <= y1) {
                val a = L[y * w + x].toDouble()
                val b = (L[y * w + x - 3].toDouble() + L[y * w + x + 3].toDouble()) / 2.0
                val dd = b - a
                if (dd > 12.0) { v += dd; n++ }
                y += 2
            }
            s[x] = if (n > 0) round(v / den * 100.0) / 100.0 else 0.0
        }
        return s
    }

    private fun rowScore(L: FloatArray, w: Int, h: Int, xa: Int, xb: Int): DoubleArray {
        val s = DoubleArray(h)
        val den = max(30, (xb - xa) / 2)
        for (y in 4 until h - 4) {
            var v = 0.0
            var n = 0
            var x = xa
            while (x <= xb) {
                val a = L[y * w + x].toDouble()
                val b = (L[(y - 3) * w + x].toDouble() + L[(y + 3) * w + x].toDouble()) / 2.0
                val dd = b - a
                if (dd > 12.0) { v += dd; n++ }
                x += 2
            }
            s[y] = if (n > 0) round(v / den * 100.0) / 100.0 else 0.0
        }
        return s
    }

    private fun peaks(s: DoubleArray, minVal: Double, minDist: Int, lo0: Int, hi0: Int): List<Pt> {
        val out = ArrayList<Pt>()
        val lo = max(2, lo0)
        val hi = minOf(s.size - 2, hi0)
        for (i in lo..hi) {
            if (s[i] > minVal && s[i] >= s[i - 1] && s[i] >= s[i + 1]) {
                if (out.isNotEmpty() && i - out[out.size - 1].i < minDist) {
                    if (s[i] > out[out.size - 1].v) out[out.size - 1] = Pt(i, s[i])
                } else out.add(Pt(i, s[i]))
            }
        }
        return out
    }

    private fun lattice(
        peaks: List<Pt>, spMin: Double, spMax: Double, n: Int, tol: Double, minHit: Int, axisLen: Int
    ): Lat? {
        val top = peaks.sortedByDescending { it.v }.take(16)
        class Cand(val p: Int, val sp: Double)
        val cand = ArrayList<Cand>()
        for (i in top.indices) for (j in i + 1 until top.size) {
            val dd = abs(top[i].i - top[j].i).toDouble()
            for (kk in 1..n - 1) {
                val sp = dd / kk
                if (sp >= spMin && sp <= spMax) cand.add(Cand(top[i].i, sp))
            }
        }
        cand.sortBy { it.sp }
        class Group(val sp: Double, val pts: ArrayList<Cand> = ArrayList())
        val groups = ArrayList<Group>()
        for (c in cand) {
            if (groups.isEmpty() || abs(c.sp - groups[groups.size - 1].sp) / c.sp > 0.015) groups.add(Group(c.sp))
            groups[groups.size - 1].pts.add(c)
        }
        var best: Lat? = null
        for (g in groups) {
            val sp = g.sp
            for (c in g.pts) {
                for (a in 0 until n) {
                    val x0 = c.p - a * sp
                    if (x0 < -0.5 || x0 + (n - 1) * sp > axisLen + 0.5) continue
                    var hit = 0
                    var sum = 0.0
                    for (kk in 0 until n) {
                        val pos = x0 + kk * sp
                        var bv = 0.0
                        for (p in peaks) if (abs(p.i - pos) <= tol && p.v > bv) bv = p.v
                        if (bv > 0.0) { hit++; sum += bv }
                    }
                    val cur = best
                    if (hit >= minHit && (cur == null || hit > cur.hit || (hit == cur.hit && sum > cur.sum))) {
                        best = Lat(x0, sp, hit, sum)
                    }
                }
            }
        }
        return best
    }

    private fun refine(c: Lat, n: Int, tol: Double, arr: List<Pt>): Fit {
        return refineRaw(c.x0, c.sp, n, tol, arr)
    }

    private fun refineRaw(x0: Double, sp: Double, n: Int, tol: Double, arr: List<Pt>): Fit {
        val xs = ArrayList<Int>()
        val ys = ArrayList<Double>()
        for (k in 0 until n) {
            val pos = x0 + k * sp
            var bqI = -1
            var bqV = -1.0
            for (p in arr) if (abs(p.i - pos) <= tol && p.v > bqV) { bqV = p.v; bqI = p.i }
            if (bqI >= 0) { xs.add(k); ys.add(bqI.toDouble()) }
        }
        val m = xs.size
        if (m < 2) return Fit(x0, sp, m, 1e9)
        var mx = 0.0
        var my = 0.0
        for (i in 0 until m) { mx += xs[i]; my += ys[i] }
        mx /= m; my /= m
        var num = 0.0
        var den = 0.0
        for (i in 0 until m) {
            num += (xs[i] - mx) * (ys[i] - my)
            den += (xs[i] - mx) * (xs[i] - mx)
        }
        if (den < 1e-9) return Fit(x0, sp, m, 1e9)
        val b = num / den
        return Fit(my - b * mx, b, m, 0.0)
    }

    private fun assign(rp: List<Pt>, a: Double, b: Double, tol: Double): Fit {
        val xs = ArrayList<Int>()
        val ys = ArrayList<Double>()
        var err = 0.0
        for (r in 0 until 10) {
            val pos = a + r * b
            var bqI = -1
            var bqV = -1.0
            for (p in rp) if (abs(p.i - pos) <= tol && p.v > bqV) { bqV = p.v; bqI = p.i }
            if (bqI >= 0) {
                xs.add(r); ys.add(bqI.toDouble())
                err += abs(bqI - pos)
            }
        }
        val m = xs.size
        if (m < 2) return Fit(a, b, m, 1e9)
        var mx = 0.0
        var my = 0.0
        for (i in 0 until m) { mx += xs[i]; my += ys[i] }
        mx /= m; my /= m
        var num = 0.0
        var den = 0.0
        for (i in 0 until m) {
            num += (xs[i] - mx) * (ys[i] - my)
            den += (xs[i] - mx) * (xs[i] - mx)
        }
        if (den < 1e-9) return Fit(a, b, m, 1e9)
        val bb = num / den
        return Fit(my - bb * mx, bb, m, err)
    }

    // 小工具：Double -> Int 的 JS Math.round 语义（.5 向上）
    private fun Double.roundToInt(): Int = kotlin.math.floor(this + 0.5).toInt()
}
