package xq.vision

/**
 * 屏幕列行坐标网格：xs 是 9 条列线在屏幕上的 x，ys 是 10 条行线在屏幕上的 y。
 * flipped=true 表示屏幕朝向是黑在下（棋盘 180° 翻转）。
 * 旧 BoardVision 管线删除后从 BoardVision.Grid 独立出来，语义保持不变。
 */
class BoardGrid(val xs: IntArray, val ys: IntArray, val flipped: Boolean = false) {
    val dx: Double = (xs[8] - xs[0]) / 8.0
    val dy: Double = (ys[9] - ys[0]) / 9.0
    fun sane(): Boolean = dx in 40.0..400.0 && dy in 40.0..400.0
    /** 棋盘坐标（0,0 = 黑方底线左端）→ 屏幕 x */
    fun xOf(file: Int): Int = if (flipped) xs[8 - file] else xs[file]
    /** 棋盘坐标 → 屏幕 y */
    fun yOf(rank: Int): Int = if (flipped) ys[9 - rank] else ys[rank]
}

/** 标准开局盘面（10 行，不含走子方）。 */
const val OPENING_FEN = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR"
