package xq

/**
 * 评估函数：子力价值 + 位置价值表（PST）。
 * 所有表都按「红方视角」书写，row 0 = 屏幕上方（黑方底线），row 9 = 屏幕下方（红方底线）。
 * 黑方取值时把行翻转（9-r）。
 */
object Eval {

    /** 下标 = 棋子类型 1..7 */
    val VAL = intArrayOf(0, 10000, 200, 200, 420, 900, 450, 100)

    private fun t(vararg rows: IntArray): IntArray {
        require(rows.size == 10) { "PST 必须有 10 行" }
        val a = IntArray(90)
        for (r in 0..9) for (c in 0..8) a[r * 9 + c] = rows[r][c]
        return a
    }

    private val PAWN = t(
        intArrayOf(0, 0, 0, 20, 30, 20, 0, 0, 0),
        intArrayOf(20, 30, 45, 65, 80, 65, 45, 30, 20),
        intArrayOf(18, 30, 45, 60, 75, 60, 45, 30, 18),
        intArrayOf(14, 22, 30, 42, 48, 42, 30, 22, 14),
        intArrayOf(10, 15, 20, 26, 32, 26, 20, 15, 10),
        intArrayOf(0, 0, 8, 0, 12, 0, 8, 0, 0),
        intArrayOf(0, 0, 0, 0, 6, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0)
    )

    private val ROOK = t(
        intArrayOf(14, 14, 12, 18, 16, 18, 12, 14, 14),
        intArrayOf(16, 20, 18, 24, 26, 24, 18, 20, 16),
        intArrayOf(12, 12, 12, 18, 18, 18, 12, 12, 12),
        intArrayOf(12, 18, 16, 22, 22, 22, 16, 18, 12),
        intArrayOf(12, 14, 12, 18, 18, 18, 12, 14, 12),
        intArrayOf(12, 16, 14, 20, 20, 20, 14, 16, 12),
        intArrayOf(6, 10, 8, 14, 14, 14, 8, 10, 6),
        intArrayOf(4, 8, 6, 14, 12, 14, 6, 8, 4),
        intArrayOf(8, 4, 8, 16, 8, 16, 8, 4, 8),
        intArrayOf(-2, 10, 6, 14, 12, 14, 6, 10, -2)
    )

    private val CANNON = t(
        intArrayOf(6, 4, 0, -10, -12, -10, 0, 4, 6),
        intArrayOf(2, 2, 0, -4, -14, -4, 0, 2, 2),
        intArrayOf(2, 2, 0, -10, -8, -10, 0, 2, 2),
        intArrayOf(0, 0, -2, 4, 10, 4, -2, 0, 0),
        intArrayOf(0, 0, 0, 2, 8, 2, 0, 0, 0),
        intArrayOf(-2, 0, 4, 2, 6, 2, 4, 0, -2),
        intArrayOf(0, 0, 0, 2, 4, 2, 0, 0, 0),
        intArrayOf(4, 0, 8, 6, 10, 6, 8, 0, 4),
        intArrayOf(0, 2, 4, 6, 6, 6, 4, 2, 0),
        intArrayOf(0, 0, 2, 6, 6, 6, 2, 0, 0)
    )

    private val HORSE = t(
        intArrayOf(4, 8, 16, 12, 4, 12, 16, 8, 4),
        intArrayOf(4, 10, 28, 16, 8, 16, 28, 10, 4),
        intArrayOf(12, 14, 16, 20, 18, 20, 16, 14, 12),
        intArrayOf(8, 24, 18, 24, 20, 24, 18, 24, 8),
        intArrayOf(6, 16, 14, 18, 16, 18, 14, 16, 6),
        intArrayOf(4, 12, 16, 14, 12, 14, 16, 12, 4),
        intArrayOf(2, 6, 8, 6, 10, 6, 8, 6, 2),
        intArrayOf(4, 2, 8, 8, 4, 8, 8, 2, 4),
        intArrayOf(0, 2, 4, 4, -2, 4, 4, 2, 0),
        intArrayOf(0, -4, 0, 0, 0, 0, 0, -4, 0)
    )

    private val ADVISOR = t(
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 3, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0)
    )

    private val ELEPHANT = t(
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 3, 0, 0, 0, 3, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0)
    )

    private val KING = t(
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0)
    )

    private val TABLES = arrayOf(
        IntArray(90), PAWN, ADVISOR, ELEPHANT, HORSE, ROOK, CANNON, PAWN
    )

    fun pst(type: Int, sq: Int, side: Int): Int {
        val table = when (type) {
            Pc.K -> KING
            Pc.A -> ADVISOR
            Pc.B -> ELEPHANT
            Pc.N -> HORSE
            Pc.R -> ROOK
            Pc.C -> CANNON
            else -> PAWN
        }
        return if (side == Pc.RED) table[sq] else table[(9 - sq / 9) * 9 + (sq % 9)]
    }

    /** 返回「走子方视角」的分数 */
    fun eval(pos: Position): Int {
        var s = 0
        val b = pos.b
        for (sq in 0..89) {
            val p = b[sq]
            if (p == 0) continue
            val sd = Pc.side(p)
            val ty = Pc.type(p)
            val v = VAL[ty] + pst(ty, sq, sd)
            s += if (sd == Pc.RED) v else -v
        }
        // 兵过河额外鼓励、将帅安全微调
        s += kingSafety(pos, Pc.RED) - kingSafety(pos, Pc.BLACK)
        return if (pos.side == Pc.RED) s else -s
    }

    private fun kingSafety(pos: Position, s: Int): Int {
        var v = 0
        val a = Pc.of(s, Pc.A)
        val e = Pc.of(s, Pc.B)
        var na = 0
        var nb = 0
        for (sq in 0..89) {
            if (pos.b[sq] == a) na++
            else if (pos.b[sq] == e) nb++
        }
        if (na >= 2) v += 12
        if (nb >= 2) v += 8
        return v
    }

    /** 红方视角分数，用于界面上「谁占优」的显示 */
    fun evalRed(pos: Position): Int = if (pos.side == Pc.RED) eval(pos) else -eval(pos)
}
