package xq.vision.jj

/** 兵种编码 / 局面辅助（对照 vendor/jjcheat/tools/bundle.js + tracker.js） */
object JjCodes {
    const val EMPTY = 0
    const val RED_PC = 1
    const val BLK_PC = 2

    val PC2FEN = arrayOf("", "K", "A", "B", "N", "R", "C", "P", "k", "a", "b", "n", "r", "c", "p")

    /** 只拼棋盘部分（不带走子方），空格用数字压缩 —— bundle.js codesToBoardFen */
    fun codesToBoardFen(codes: IntArray): String {
        val sb = StringBuilder()
        for (r in 0 until 10) {
            if (r > 0) sb.append('/')
            var empty = 0
            for (c in 0 until 9) {
                val v = codes[r * 9 + c]
                if (v == 0) {
                    empty++
                    continue
                }
                if (empty > 0) {
                    sb.append(empty)
                    empty = 0
                }
                sb.append(if (v in 1..14) PC2FEN[v] else "1")
            }
            if (empty > 0) sb.append(empty)
        }
        return sb.toString()
    }

    /** 旋转 180°（不是上下翻转） */
    fun flipGrid(grid: IntArray): IntArray {
        val out = IntArray(90)
        for (sq in 0 until 90) {
            val r = sq / 9
            val c = sq % 9
            out[(9 - r) * 9 + (8 - c)] = grid[sq]
        }
        return out
    }

    fun flipCodes(codes: IntArray): IntArray {
        val out = IntArray(90)
        for (sq in 0 until 90) {
            val r = sq / 9
            val c = sq % 9
            out[(9 - r) * 9 + (8 - c)] = codes[sq]
        }
        return out
    }

    /** bundle.js validateCodes：每方最多 16 子，且总数不少于 6 */
    fun validateCodes(codes: IntArray): Boolean {
        var redN = 0
        var blkN = 0
        for (i in 0 until 90) {
            val v = codes[i]
            if (v == 0) continue
            if (v in 1..7) redN++ else if (v in 8..14) blkN++
        }
        if (redN > 16 || blkN > 16) return false
        if (redN + blkN < 6) return false
        return true
    }

    fun codesUsable(codes: IntArray): Boolean {
        for (i in 0 until 90) if (codes[i] != 0) return true
        return false
    }

    /** bundle.js codesLegal：只拦上限，不设下限 */
    fun codesLegal(codes: IntArray): Boolean {
        val lim = intArrayOf(0, 1, 2, 2, 2, 2, 2, 5)
        val cnt = Array(2) { IntArray(8) }
        var redN = 0
        var blkN = 0
        for (i in 0 until 90) {
            val v = codes[i]
            if (v == 0) continue
            if (v in 1..7) {
                redN++; cnt[0][v]++
            } else if (v in 8..14) {
                blkN++; cnt[1][v - 7]++
            }
        }
        if (redN > 16 || blkN > 16) return false
        for (s in 0 until 2) {
            for (t in 1..7) if (cnt[s][t] > lim[t]) return false
        }
        return true
    }

    /** 找出「某兵种数量超上限」的所有格子（合法性兜底重判用） */
    fun overLimitSquares(codes: IntArray): IntArray {
        val lim = intArrayOf(0, 1, 2, 2, 2, 2, 2, 5)
        val cnt = Array(2) { IntArray(8) }
        for (i in 0 until 90) {
            val v = codes[i]
            if (v == 0) continue
            if (v in 1..7) cnt[0][v]++ else if (v in 8..14) cnt[1][v - 7]++
        }
        var n = 0
        for (i in 0 until 90) {
            val v = codes[i]
            if (v == 0) continue
            val side = if (v <= 7) 0 else 1
            val t = if (v <= 7) v else v - 7
            if (cnt[side][t] > lim[t]) n++
        }
        val out = IntArray(n)
        var k = 0
        for (i in 0 until 90) {
            val v = codes[i]
            if (v == 0) continue
            val side = if (v <= 7) 0 else 1
            val t = if (v <= 7) v else v - 7
            if (cnt[side][t] > lim[t]) out[k++] = i
        }
        return out
    }

    /** JS 编码 → xq 编码（黑子 +1；空 0 不变） */
    fun jsToXq(codes: IntArray): IntArray {
        val out = IntArray(codes.size)
        for (i in codes.indices) {
            val v = codes[i]
            out[i] = if (v < 8) v else v + 1
        }
        return out
    }

    /** xq 编码 → JS 编码（黑子 -1） */
    fun xqToJs(codes: IntArray): IntArray {
        val out = IntArray(codes.size)
        for (i in codes.indices) {
            val v = codes[i]
            out[i] = if (v < 9) v else v - 1
        }
        return out
    }

    /** xq 棋盘（红 1..7 黑 9..15）→ 三分类 0/1/2 */
    fun boardToGrid(board: IntArray): IntArray {
        val g = IntArray(90)
        for (sq in 0 until 90) {
            val pc = board[sq]
            g[sq] = if (pc == 0) EMPTY else if (pc < 9) RED_PC else BLK_PC
        }
        return g
    }

    /** 开局 90 格，JS 编码（红 1..7 在下，黑 8..14 在上） */
    fun startCodes(): IntArray = intArrayOf(
        12, 11, 10, 9, 8, 9, 10, 11, 12,
        0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 13, 0, 0, 0, 0, 0, 13, 0,
        14, 0, 14, 0, 14, 0, 14, 0, 14,
        0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0,
        7, 0, 7, 0, 7, 0, 7, 0, 7,
        0, 6, 0, 0, 0, 0, 0, 6, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0,
        5, 4, 3, 2, 1, 2, 3, 4, 5
    )

    /** 不同的格数 */
    fun compare(a: IntArray, b: IntArray): Int {
        var d = 0
        for (i in 0 until 90) if (a[i] != b[i]) d++
        return d
    }
}
