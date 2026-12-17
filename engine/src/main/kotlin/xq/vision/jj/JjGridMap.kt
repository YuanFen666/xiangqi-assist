package xq.vision.jj

/**
 * 单位正方形 (u,v) ∈ [0,1]² 到四边形 [TL, TR, BR, BL] 的单应（透视）映射。
 * 角点是矩形时退化为仿射，与双线性完全一致。
 * 真机上下宽窄不一的梯形棋盘必须用这个，双线性在中间行会偏 5~10px。
 */
object JjGridMap {
    /** 返回 [x, y]。corners: [TLx,TLy, TRx,TRy, BRx,BRy, BLx,BLy]。 */
    fun map(c: FloatArray, u: Double, v: Double): DoubleArray {
        val p00x = c[0].toDouble(); val p00y = c[1].toDouble()
        val p10x = c[2].toDouble(); val p10y = c[3].toDouble()
        val p11x = c[4].toDouble(); val p11y = c[5].toDouble()
        val p01x = c[6].toDouble(); val p01y = c[7].toDouble()
        val dx1 = p10x - p11x
        val dx2 = p01x - p11x
        val dx3 = p00x - p10x + p11x - p01x
        val dy1 = p10y - p11y
        val dy2 = p01y - p11y
        val dy3 = p00y - p10y + p11y - p01y
        val den = dx1 * dy2 - dx2 * dy1
        var g = 0.0
        var h = 0.0
        if (kotlin.math.abs(den) > 1e-9 && (kotlin.math.abs(dx3) > 1e-9 || kotlin.math.abs(dy3) > 1e-9)) {
            g = (dx3 * dy2 - dx2 * dy3) / den
            h = (dx1 * dy3 - dx3 * dy1) / den
        }
        val a = p10x - p00x + g * p10x
        val b = p01x - p00x + h * p01x
        val d = p10y - p00y + g * p10y
        val e = p01y - p00y + h * p01y
        val wgt = g * u + h * v + 1.0
        return doubleArrayOf((a * u + b * v + p00x) / wgt, (d * u + e * v + p00y) / wgt)
    }
}
