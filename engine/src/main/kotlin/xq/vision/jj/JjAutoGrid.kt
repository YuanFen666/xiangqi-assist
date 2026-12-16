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
    val reason: String = ""
) {
    /** JjVision 需要的 4 角：[TLx,TLy, TRx,TRy, BRx,BRy, BLx,BLy]（四角格心，屏幕坐标）。 */
    fun corners(): FloatArray = floatArrayOf(
        x0.toFloat(), y0.toFloat(),
        (x0 + 8 * dx).toFloat(), y0.toFloat(),
        (x0 + 8 * dx).toFloat(), (y0 + 9 * dy).toFloat(),
        x0.toFloat(), (y0 + 9 * dy).toFloat()
    )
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
        return JjAutoGridResult(true, colX0, colDx, rf.a, rf.b, cf.m, rf.m, "ok")
    }

    private fun fail(why: String) = JjAutoGridResult(false, 0.0, 0.0, 0.0, 0.0, 0, 0, why)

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
