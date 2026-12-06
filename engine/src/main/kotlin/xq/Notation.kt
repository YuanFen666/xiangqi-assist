package xq

import kotlin.math.abs

/** 记谱：中文（炮二平五）+ UCCI 坐标（h2e2） */
object Notation {

    private const val CN = "一二三四五六七八九"
    private const val AR = "123456789"

    fun sqName(sq: Int): String {
        val c = sq % 9
        val r = sq / 9
        return "" + ('a' + c) + (9 - r)
    }

    fun ucci(m: Int): String = sqName(m shr 8) + sqName(m and 255)

    fun parseUcci(pos: Position, s: String): Int {
        val t = s.trim()
        require(t.length == 4) { "走法格式应为 h2e2: $s" }
        val f = (t[0] - 'a') + (9 - (t[1] - '0')) * 9
        val to = (t[2] - 'a') + (9 - (t[3] - '0')) * 9
        return (f shl 8) or to
    }

    private fun fileStr(sd: Int, col: Int): String {
        val no = if (sd == Pc.RED) 9 - col else col + 1
        return if (sd == Pc.RED) CN[no - 1].toString() else AR[no - 1].toString()
    }

    private fun numStr(sd: Int, x: Int): String =
        if (sd == Pc.RED) CN[x - 1].toString() else AR[x - 1].toString()

    /** 中文记谱，例：炮二平五 / 马8进7 */
    fun move(pos: Position, m: Int): String {
        val from = m shr 8
        val to = m and 255
        val p = pos.b[from]
        if (p == 0) return "??"
        val sd = Pc.side(p)
        val fr = from / 9
        val fc = from % 9
        val tr = to / 9
        val tc = to % 9
        val name = Pc.name(p)

        // 同一列上两个同类子：用「前/后」代替列号
        var same = 0
        var otherRow = -1
        for (r in 0..9) {
            val q = pos.b[r * 9 + fc]
            if (q == p) {
                same++
                if (r != fr) otherRow = r
            }
        }

        val head: String
        val filePart: String
        if (same >= 2 && Pc.type(p) != Pc.K) {
            val isFront = if (sd == Pc.RED) fr < otherRow else fr > otherRow
            head = if (isFront) "前" else "后"
            filePart = ""
        } else {
            head = ""
            filePart = fileStr(sd, fc)
        }

        val action: String = if (fr == tr) {
            "平" + fileStr(sd, tc)
        } else {
            val forward = if (sd == Pc.RED) tr < fr else tr > fr
            val act = if (forward) "进" else "退"
            val t = Pc.type(p)
            if (t == Pc.N || t == Pc.B || t == Pc.A) act + fileStr(sd, tc)
            else act + numStr(sd, abs(tr - fr))
        }
        return head + name + filePart + action
    }

    /** 坐标给人类看：如 "h2 → e2" */
    fun arrow(m: Int): String = "${sqName(m shr 8)} → ${sqName(m and 255)}"

    /**
     * 中文记谱反查着法：枚举这个局面的合法着法，逐个算它的中文记谱，比字符串。
     *
     * 比手写解析器稳得多 —— 前/后、平/进/退、马相仕按落点路数而车炮兵按步数，
     * 这些规则 move() 已经算过一遍，解析器不用再写一遍，也就不会两处规则不一致。
     * 记谱写错、或者不是这个局面下的着法，都返回 null。
     *
     * 已知局限：同一列有三个以上同种子（只有兵/卒可能）时 move() 只分前/后，
     * 会出现两条着法记谱相同，这时取第一条。棋谱里极少见。
     */
    fun parseCn(pos: Position, s: String): Int? {
        val t = s.trim()
        if (t.isEmpty()) return null
        val buf = IntArray(192)
        val n = pos.generateLegal(buf)
        for (i in 0 until n) if (move(pos, buf[i]) == t) return buf[i]
        return null
    }
}
