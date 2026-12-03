package xq

import kotlin.math.abs

/** 棋子编码：红 1..7，黑 9..15；0 为空。type = p and 7 */
object Pc {
    const val RED = 0
    const val BLACK = 1

    const val K = 1 // 帅/将
    const val A = 2 // 仕/士
    const val B = 3 // 相/象
    const val N = 4 // 马
    const val R = 5 // 车
    const val C = 6 // 炮
    const val P = 7 // 兵/卒

    fun side(p: Int): Int = if (p < 9) RED else BLACK
    fun type(p: Int): Int = p and 7
    fun of(s: Int, t: Int): Int = if (s == RED) t else t or 8

    fun name(p: Int): String {
        if (p == 0) return "空"
        val red = side(p) == RED
        return when (type(p)) {
            K -> if (red) "帅" else "将"
            A -> if (red) "仕" else "士"
            B -> if (red) "相" else "象"
            N -> "马"
            R -> "车"
            C -> "炮"
            P -> if (red) "兵" else "卒"
            else -> "?"
        }
    }
}

object Zobrist {
    val piece = Array(16) { LongArray(90) }
    val sideKey: Long

    init {
        val rnd = java.util.Random(20241203L)
        for (p in 1..15) for (s in 0..89) piece[p][s] = rnd.nextLong()
        sideKey = rnd.nextLong()
    }
}

const val START_FEN = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1"

/**
 * 棋盘：90 格，index = row * 9 + col。
 * row 0 = 黑方底线（屏幕上方），row 9 = 红方底线（屏幕下方）。
 */
class Position(fen: String = START_FEN) {

    val b = IntArray(90)
    var side = Pc.RED
    var ply = 0
    val kingSq = intArrayOf(-1, -1)
    var hash = 0L

    private val hashHist = ArrayList<Long>(256)

    init {
        fromFen(fen)
    }

    // ---------- FEN ----------

    fun fromFen(f: String) {
        b.fill(0)
        kingSq[0] = -1
        kingSq[1] = -1
        hashHist.clear()
        ply = 0
        val parts = f.trim().split(Regex("\\s+"))
        val rows = parts[0].split('/')
        require(rows.size == 10) { "FEN 必须有 10 行: $f" }
        for (r in 0..9) {
            var c = 0
            for (ch in rows[r]) {
                if (ch in '1'..'9') {
                    c += ch - '0'
                } else {
                    val red = ch.isUpperCase()
                    val t = when (ch.lowercaseChar()) {
                        'k' -> Pc.K
                        'a' -> Pc.A
                        'b' -> Pc.B
                        'n' -> Pc.N
                        'r' -> Pc.R
                        'c' -> Pc.C
                        'p' -> Pc.P
                        else -> 0
                    }
                    val p = Pc.of(if (red) Pc.RED else Pc.BLACK, t)
                    require(c < 9) { "FEN 第 ${r + 1} 行超宽: ${rows[r]}" }
                    b[r * 9 + c] = p
                    if (t == Pc.K) kingSq[if (red) Pc.RED else Pc.BLACK] = r * 9 + c
                    c++
                }
            }
            require(c == 9) { "FEN 第 ${r + 1} 行宽度是 $c 不是 9: ${rows[r]}" }
        }
        side = if (parts.size > 1 && parts[1].startsWith("b")) Pc.BLACK else Pc.RED
        recomputeHash()
    }

    fun toFen(): String {
        val sb = StringBuilder()
        for (r in 0..9) {
            var empty = 0
            for (c in 0..8) {
                val p = b[r * 9 + c]
                if (p == 0) {
                    empty++
                } else {
                    if (empty > 0) { sb.append(empty); empty = 0 }
                    val ch = when (Pc.type(p)) {
                        Pc.K -> 'k'; Pc.A -> 'a'; Pc.B -> 'b'; Pc.N -> 'n'
                        Pc.R -> 'r'; Pc.C -> 'c'; Pc.P -> 'p'; else -> '?'
                    }
                    sb.append(if (Pc.side(p) == Pc.RED) ch.uppercaseChar() else ch)
                }
            }
            if (empty > 0) sb.append(empty)
            if (r < 9) sb.append('/')
        }
        sb.append(if (side == Pc.RED) " w" else " b")
        sb.append(" - - 0 1")
        return sb.toString()
    }

    fun recomputeHash() {
        var h = 0L
        for (s in 0..89) {
            val p = b[s]
            if (p != 0) h = h xor Zobrist.piece[p][s]
        }
        if (side == Pc.BLACK) h = h xor Zobrist.sideKey
        hash = h
    }

    // ---------- 基础查询 ----------

    fun inPalace(s: Int, r: Int, c: Int): Boolean {
        if (c < 3 || c > 5) return false
        return if (s == Pc.RED) r in 7..9 else r in 0..2
    }

    fun kingsFacing(): Boolean {
        val rk = kingSq[Pc.RED]
        val bk = kingSq[Pc.BLACK]
        if (rk < 0 || bk < 0) return false
        if (rk % 9 != bk % 9) return false
        val col = rk % 9
        val r1 = minOf(rk / 9, bk / 9) + 1
        val r2 = maxOf(rk / 9, bk / 9) - 1
        for (r in r1..r2) if (b[r * 9 + col] != 0) return false
        return true
    }

    /** sq 是否被 by 方攻击 */
    fun attacked(sq: Int, by: Int): Boolean {
        val r = sq / 9
        val c = sq % 9

        // 兵/卒
        if (by == Pc.RED) {
            if (r + 1 <= 9 && b[(r + 1) * 9 + c] == Pc.of(Pc.RED, Pc.P)) return true
            if (r <= 4) {
                if (c > 0 && b[r * 9 + c - 1] == Pc.of(Pc.RED, Pc.P)) return true
                if (c < 8 && b[r * 9 + c + 1] == Pc.of(Pc.RED, Pc.P)) return true
            }
        } else {
            if (r - 1 >= 0 && b[(r - 1) * 9 + c] == Pc.of(Pc.BLACK, Pc.P)) return true
            if (r >= 5) {
                if (c > 0 && b[r * 9 + c - 1] == Pc.of(Pc.BLACK, Pc.P)) return true
                if (c < 8 && b[r * 9 + c + 1] == Pc.of(Pc.BLACK, Pc.P)) return true
            }
        }

        // 马
        for (i in 0 until 8) {
            val rr = r + HORSE_DR[i]
            val cc = c + HORSE_DC[i]
            if (rr < 0 || rr > 9 || cc < 0 || cc > 8) continue
            val p = b[rr * 9 + cc]
            if (p == 0 || Pc.side(p) != by || Pc.type(p) != Pc.N) continue
            val dr = r - rr
            val dc = c - cc
            val legR = if (abs(dr) == 2) rr + dr / 2 else rr
            val legC = if (abs(dc) == 2) cc + dc / 2 else cc
            if (b[legR * 9 + legC] == 0) return true
        }

        // 象
        for (i in 0 until 4) {
            val rr = r + ELE_DR[i]
            val cc = c + ELE_DC[i]
            if (rr < 0 || rr > 9 || cc < 0 || cc > 8) continue
            val p = b[rr * 9 + cc]
            if (p == 0 || Pc.side(p) != by || Pc.type(p) != Pc.B) continue
            if (by == Pc.RED && rr < 5) continue
            if (by == Pc.BLACK && rr > 4) continue
            if (b[(rr + r) / 2 * 9 + (cc + c) / 2] == 0) return true
        }

        // 仕
        for (i in 0 until 4) {
            val rr = r + DIAG_DR[i]
            val cc = c + DIAG_DC[i]
            if (rr < 0 || rr > 9 || cc < 0 || cc > 8) continue
            val p = b[rr * 9 + cc]
            if (p == 0 || Pc.side(p) != by || Pc.type(p) != Pc.A) continue
            if (inPalace(by, rr, cc) && inPalace(by, r, c)) return true
        }

        // 车 / 炮 / 将（贴脸）
        for (d in DIR4) {
            var rr = r + d[0]
            var cc = c + d[1]
            var screens = 0
            while (rr in 0..9 && cc in 0..8) {
                val p = b[rr * 9 + cc]
                if (p != 0) {
                    if (screens == 0) {
                        if (Pc.side(p) == by) {
                            val t = Pc.type(p)
                            if (t == Pc.R) return true
                            if (t == Pc.K && abs(rr - r) + abs(cc - c) == 1) return true
                        }
                        screens = 1
                    } else {
                        if (Pc.side(p) == by && Pc.type(p) == Pc.C) return true
                        break
                    }
                }
                rr += d[0]
                cc += d[1]
            }
        }
        return false
    }

    fun inCheck(me: Int): Boolean {
        val k = kingSq[me]
        if (k < 0) return true
        if (kingsFacing()) return true
        return attacked(k, 1 - me)
    }

    // ---------- 走法生成 ----------

    fun generateMoves(out: IntArray): Int {
        var n = 0
        val me = side
        val opp = 1 - me
        for (sq in 0..89) {
            val p = b[sq]
            if (p == 0 || Pc.side(p) != me) continue
            val r = sq / 9
            val c = sq % 9
            when (Pc.type(p)) {
                Pc.R -> for (d in DIR4) {
                    var rr = r + d[0]
                    var cc = c + d[1]
                    while (rr in 0..9 && cc in 0..8) {
                        val q = b[rr * 9 + cc]
                        if (q == 0) {
                            out[n++] = (sq shl 8) or (rr * 9 + cc)
                        } else {
                            if (Pc.side(q) == opp) out[n++] = (sq shl 8) or (rr * 9 + cc)
                            break
                        }
                        rr += d[0]; cc += d[1]
                    }
                }

                Pc.C -> for (d in DIR4) {
                    var rr = r + d[0]
                    var cc = c + d[1]
                    var screen = false
                    while (rr in 0..9 && cc in 0..8) {
                        val q = b[rr * 9 + cc]
                        if (!screen) {
                            if (q == 0) out[n++] = (sq shl 8) or (rr * 9 + cc)
                            else screen = true
                        } else {
                            if (q != 0) {
                                if (Pc.side(q) == opp) out[n++] = (sq shl 8) or (rr * 9 + cc)
                                break
                            }
                        }
                        rr += d[0]; cc += d[1]
                    }
                }

                Pc.N -> for (i in 0 until 8) {
                    val dr = HORSE_DR[i]
                    val dc = HORSE_DC[i]
                    val rr = r + dr
                    val cc = c + dc
                    if (rr < 0 || rr > 9 || cc < 0 || cc > 8) continue
                    val legR = if (abs(dr) == 2) r + dr / 2 else r
                    val legC = if (abs(dc) == 2) c + dc / 2 else c
                    if (b[legR * 9 + legC] != 0) continue
                    val q = b[rr * 9 + cc]
                    if (q == 0 || Pc.side(q) == opp) out[n++] = (sq shl 8) or (rr * 9 + cc)
                }

                Pc.B -> for (i in 0 until 4) {
                    val rr = r + ELE_DR[i]
                    val cc = c + ELE_DC[i]
                    if (rr < 0 || rr > 9 || cc < 0 || cc > 8) continue
                    if (me == Pc.RED && rr < 5) continue
                    if (me == Pc.BLACK && rr > 4) continue
                    if (b[(r + ELE_DR[i] / 2) * 9 + (c + ELE_DC[i] / 2)] != 0) continue
                    val q = b[rr * 9 + cc]
                    if (q == 0 || Pc.side(q) == opp) out[n++] = (sq shl 8) or (rr * 9 + cc)
                }

                Pc.A -> for (i in 0 until 4) {
                    val rr = r + DIAG_DR[i]
                    val cc = c + DIAG_DC[i]
                    if (!inPalace(me, rr, cc)) continue
                    val q = b[rr * 9 + cc]
                    if (q == 0 || Pc.side(q) == opp) out[n++] = (sq shl 8) or (rr * 9 + cc)
                }

                Pc.K -> for (d in DIR4) {
                    val rr = r + d[0]
                    val cc = c + d[1]
                    if (!inPalace(me, rr, cc)) continue
                    val q = b[rr * 9 + cc]
                    if (q == 0 || Pc.side(q) == opp) out[n++] = (sq shl 8) or (rr * 9 + cc)
                }

                Pc.P -> {
                    val fr = if (me == Pc.RED) r - 1 else r + 1
                    if (fr in 0..9) {
                        val q = b[fr * 9 + c]
                        if (q == 0 || Pc.side(q) == opp) out[n++] = (sq shl 8) or (fr * 9 + c)
                    }
                    val crossed = if (me == Pc.RED) r <= 4 else r >= 5
                    if (crossed) {
                        if (c > 0) {
                            val q = b[r * 9 + c - 1]
                            if (q == 0 || Pc.side(q) == opp) out[n++] = (sq shl 8) or (r * 9 + c - 1)
                        }
                        if (c < 8) {
                            val q = b[r * 9 + c + 1]
                            if (q == 0 || Pc.side(q) == opp) out[n++] = (sq shl 8) or (r * 9 + c + 1)
                        }
                    }
                }
            }
        }
        return n
    }

    fun generateLegal(out: IntArray): Int {
        val buf = IntArray(192)
        val n = generateMoves(buf)
        var k = 0
        for (i in 0 until n) {
            val m = buf[i]
            val cap = doMove(m)
            val mover = 1 - side
            val ok = !inCheck(mover)
            undoMove(m, cap)
            if (ok) out[k++] = m
        }
        return k
    }

    fun hasLegalMove(): Boolean {
        val out = IntArray(192)
        return generateLegal(out) > 0
    }

    // ---------- 走子 / 撤销 ----------

    fun doMove(m: Int): Int {
        val from = m shr 8
        val to = m and 255
        val p = b[from]
        val cap = b[to]
        hashHist.add(hash)
        hash = hash xor Zobrist.piece[p][from] xor Zobrist.piece[p][to]
        if (cap != 0) hash = hash xor Zobrist.piece[cap][to]
        b[to] = p
        b[from] = 0
        if (Pc.type(p) == Pc.K) kingSq[Pc.side(p)] = to
        side = 1 - side
        hash = hash xor Zobrist.sideKey
        ply++
        return cap
    }

    fun undoMove(m: Int, captured: Int) {
        ply--
        side = 1 - side
        hash = hash xor Zobrist.sideKey
        val from = m shr 8
        val to = m and 255
        val p = b[to]
        b[from] = p
        b[to] = captured
        if (Pc.type(p) == Pc.K) kingSq[Pc.side(p)] = from
        hash = hash xor Zobrist.piece[p][from] xor Zobrist.piece[p][to]
        if (captured != 0) hash = hash xor Zobrist.piece[captured][to]
        if (hashHist.isNotEmpty()) hashHist.removeAt(hashHist.size - 1)
    }

    fun doNull() {
        hashHist.add(hash)
        side = 1 - side
        hash = hash xor Zobrist.sideKey
        ply++
    }

    fun undoNull() {
        ply--
        side = 1 - side
        hash = hash xor Zobrist.sideKey
        if (hashHist.isNotEmpty()) hashHist.removeAt(hashHist.size - 1)
    }

    fun isRepetition(): Boolean {
        if (hashHist.isEmpty()) return false
        for (i in hashHist.indices) if (hashHist[i] == hash) return true
        return false
    }

    fun hasNonPawn(s: Int): Boolean {
        for (sq in 0..89) {
            val p = b[sq]
            if (p != 0 && Pc.side(p) == s) {
                val t = Pc.type(p)
                if (t == Pc.R || t == Pc.C || t == Pc.N) return true
            }
        }
        return false
    }

    fun clone(): Position {
        val p = Position()
        System.arraycopy(b, 0, p.b, 0, 90)
        p.side = side
        p.ply = ply
        p.kingSq[0] = kingSq[0]
        p.kingSq[1] = kingSq[1]
        p.hash = hash
        return p
    }

    companion object {
        val DIR4 = arrayOf(intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(0, -1), intArrayOf(0, 1))
        val DIAG_DR = intArrayOf(-1, -1, 1, 1)
        val DIAG_DC = intArrayOf(-1, 1, -1, 1)
        val ELE_DR = intArrayOf(-2, -2, 2, 2)
        val ELE_DC = intArrayOf(-2, 2, -2, 2)
        val HORSE_DR = intArrayOf(-2, -2, -1, -1, 1, 1, 2, 2)
        val HORSE_DC = intArrayOf(-1, 1, -2, 2, -2, 2, -1, 1)

        fun sq(r: Int, c: Int) = r * 9 + c
        fun mv(from: Int, to: Int) = (from shl 8) or to
        fun fromOf(m: Int) = m shr 8
        fun toOf(m: Int) = m and 255
    }
}
