package xq.vision.jj

import xq.vision.BoardGrid

/**
 * 出招前复查的语义快路：只回答「棋盘上的棋子和文字是否仍与基准帧一致」。
 *
 * 不能用整块截图逐像素相等：JJ 的棋子外圈一直有呼吸光晕，红兵/相被吃时还有
 * 「吃」字金光；实测同一盘面相隔 250ms 就有上万像素变化。这里只看每格中心圆盘内
 * 两个对光效不敏感的量：
 *   1. 棋子占位：圆盘平均暖色 (R-B)。空位约 5..20，有子约 36..105。
 *   2. 字面墨迹：亮度低于本格均值 35 的像素集合。只看相对明暗，整格变亮/变暗不改变字形。
 * 占位变了，或任一格墨迹二值图相差超过容差，就返回「变了」，由调用方走完整识别。
 * 这只用于跳过重复识别，不替代任何盘面合法性、轮次或安全审查。
 */
object BoardRecheck {
    private const val OCC_WARM = 28.0f
    private const val MAX_WARM_DELTA = 8.0f
    private const val INK_OFFSET = 35.0f
    private const val MAX_INK_DIFF = 80

    data class Result(
        val unchanged: Boolean,
        val changedCells: Int,
        val maxInkDiff: Int,
        val reason: String
    )

    fun inspect(
        previous: IntArray, previousWidth: Int, previousHeight: Int,
        current: IntArray, currentWidth: Int, currentHeight: Int,
        grid: BoardGrid
    ): Result {
        fun bad(why: String) = Result(false, -1, -1, why)
        if (previousWidth <= 0 || previousHeight <= 0 || previousWidth != currentWidth || previousHeight != currentHeight) return bad("尺寸不同")
        if (previous.size < previousWidth * previousHeight || current.size < currentWidth * currentHeight) return bad("像素缓冲不足")
        if (grid.xs.size != 9 || grid.ys.size != 10) return bad("网格不是9×10")
        val dx = (grid.xs[8] - grid.xs[0]) / 8.0
        val dy = (grid.ys[9] - grid.ys[0]) / 9.0
        if (dx !in 40.0..400.0 || dy !in 40.0..400.0) return bad("网格尺寸异常")
        val radius = (minOf(dx, dy) * 0.245).coerceAtLeast(8.0)
        val rInt = radius.toInt()
        val r2 = radius * radius

        val warmOld = FloatArray(90)
        val warmNow = FloatArray(90)
        val lumOld = FloatArray(90)
        val lumNow = FloatArray(90)
        val counts = IntArray(90)
        for (row in 0..9) for (col in 0..8) {
            val idx = row * 9 + col
            val cx = grid.xs[col]; val cy = grid.ys[row]
            var sw0 = 0.0f; var sw1 = 0.0f; var sl0 = 0.0f; var sl1 = 0.0f; var n = 0
            for (yy in -rInt..rInt) {
                val y = cy + yy
                if (y < 0 || y >= currentHeight) continue
                val dy2 = yy * yy
                val base = y * currentWidth
                for (xx in -rInt..rInt) {
                    if (xx * xx + dy2 > r2) continue
                    val x = cx + xx
                    if (x < 0 || x >= currentWidth) continue
                    val i = base + x
                    val p = previous[i]; val q = current[i]
                    val pr = (p shr 16) and 255; val pg = (p shr 8) and 255; val pb = p and 255
                    val qr = (q shr 16) and 255; val qg = (q shr 8) and 255; val qb = q and 255
                    sw0 += pr - pb; sw1 += qr - qb
                    sl0 += 0.299f * pr + 0.587f * pg + 0.114f * pb
                    sl1 += 0.299f * qr + 0.587f * qg + 0.114f * qb
                    n++
                }
            }
            if (n == 0) return bad("网格越出画面")
            counts[idx] = n
            warmOld[idx] = sw0 / n; warmNow[idx] = sw1 / n
            lumOld[idx] = sl0 / n; lumNow[idx] = sl1 / n
        }

        var changed = 0
        var maxInk = 0
        for (row in 0..9) for (col in 0..8) {
            val idx = row * 9 + col
            val occOld = warmOld[idx] > OCC_WARM
            val occNow = warmNow[idx] > OCC_WARM
            if (occOld != occNow) {
                changed++
                continue
            }
            if (kotlin.math.abs(warmOld[idx] - warmNow[idx]) > MAX_WARM_DELTA) {
                changed++
                continue
            }
            // 第二遍只数二值墨迹的差异，不保存整帧签名；占位已变时提前返回，省掉这一遍。
            val cx = grid.xs[col]; val cy = grid.ys[row]
            val inkOld = lumOld[idx] - INK_OFFSET
            val inkNow = lumNow[idx] - INK_OFFSET
            var diff = 0
            for (yy in -rInt..rInt) {
                val y = cy + yy
                if (y < 0 || y >= currentHeight) continue
                val dy2 = yy * yy
                val base = y * currentWidth
                for (xx in -rInt..rInt) {
                    if (xx * xx + dy2 > r2) continue
                    val x = cx + xx
                    if (x < 0 || x >= currentWidth) continue
                    val i = base + x
                    val p = previous[i]; val q = current[i]
                    val py = 0.299f * ((p shr 16) and 255) + 0.587f * ((p shr 8) and 255) + 0.114f * (p and 255)
                    val qy = 0.299f * ((q shr 16) and 255) + 0.587f * ((q shr 8) and 255) + 0.114f * (q and 255)
                    if ((py < inkOld) != (qy < inkNow)) diff++
                }
            }
            if (diff > maxInk) maxInk = diff
            if (diff > MAX_INK_DIFF) changed++
        }
        if (changed > 0) return Result(false, changed, maxInk, "占位/暖色/字形有变，$changed 格超限，最大墨迹差 $maxInk")
        return Result(true, 0, maxInk, "占位稳定、字形最大差 $maxInk")
    }
}
