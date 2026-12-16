package xq.pc

import xq.Notation
import xq.Pc
import xq.Position
import xq.Repetition

/**
 * 长将判定的回归测试。
 *
 * 局面（红在下，第 0 行是黑方底线）：红車在 a7，黑将在 e9，红兵在 e4 挡住将帅照面，红帅在 e0。
 *
 *   P0  車(0,2)  将(4,0)   红走
 *   P1  車(0,0)  将(4,0)   車下到 a9，将军
 *   P2  車(0,0)  将(4,1)   黑将逃到 e8
 *   P3  車(0,1)  将(4,1)   車横到 a8，再将军
 *   P4  車(0,1)  将(4,0)   黑将逃回 e9
 *   → 红再走 車 a8→a9 回到 P1，而这个循环里红的两步都在将军 = 长将，必须禁手。
 */
fun main() {
    var fail = 0
    fun check(name: String, ok: Boolean, extra: String = "") {
        println((if (ok) "  通过  " else "  失败  ") + name + (if (extra.isEmpty()) "" else "  $extra"))
        if (!ok) fail++
    }
    fun sq(file: Int, rank: Int): Int = rank * 9 + file

    val p0 = "4k4/9/R8/9/9/4P4/9/9/9/4K4"
    val pos = Position("$p0 w - - 0 1")
    val hist = ArrayList<String>()
    hist.add(p0)
    fun step(from: Int, to: Int): String {
        pos.doMove(sq(from shr 8 and 15, from shr 12) shl 8 or sq(to and 15, to shr 4))
        return pos.toFen().substringBefore(' ')
    }
    // 直接用 (file,rank) 推演
    fun mv(f0: Int, r0: Int, f1: Int, r1: Int): String {
        pos.doMove(sq(f0, r0) shl 8 or sq(f1, r1))
        return pos.toFen().substringBefore(' ')
    }

    check("P0 起始不将军", !pos.inCheck(Pc.BLACK), p0)
    val p1 = mv(0, 2, 0, 0); hist.add(p1)
    check("P1 車下 a9 后黑将被将军", pos.inCheck(Pc.BLACK), p1)
    val p2 = mv(4, 0, 4, 1); hist.add(p2)
    check("P2 黑将逃到 e8 后不再被将", !pos.inCheck(Pc.BLACK), p2)
    val p3 = mv(0, 0, 0, 1); hist.add(p3)
    check("P3 車横到 a8 后黑将被将军", pos.inCheck(Pc.BLACK), p3)
    val p4 = mv(4, 1, 4, 0); hist.add(p4)
    check("P4 黑将逃回 e9 后不再被将", !pos.inCheck(Pc.BLACK), p4)
    check("P4 轮到红走", pos.side == Pc.RED, "side=${pos.side}")
    check("P1 确实是历史里出现过的局面", hist.contains(p1), p1)

    // ① 真长将：红再把車走回 a9，回到 P1，循环里红两步全在将军
    val back = sq(0, 1) shl 8 or sq(0, 0)
    check("① 长将被判禁手", Repetition.wouldPerpetualCheck(pos, back, Pc.RED, hist),
        "着法=" + Notation.ucci(back) + " 回到=" + p1)

    // ② 同一个循环里红只有一步在将军（P3 换成「車回 a7、不将军」）→ 不算长将
    val hist2 = ArrayList(hist)
    hist2[3] = "9/4k4/R8/9/9/4P4/9/9/9/4K4"
    check("② 循环里红不是每步都将军 → 放行",
        !Repetition.wouldPerpetualCheck(pos, back, Pc.RED, hist2))

    // ③ 红走一步不将军的棋 → 放行
    check("③ 这一步不将军 → 放行",
        !Repetition.wouldPerpetualCheck(pos, sq(0, 1) shl 8 or sq(0, 3), Pc.RED, hist))

    // ④ 这一步将军，但走完是新局面 → 放行（車 a8→e8，贴着将）
    val freshChk = sq(0, 1) shl 8 or sq(4, 1)
    val probe = pos.clone(); probe.doMove(freshChk)
    check("④ 将军但走完是新局面 → 放行",
        !Repetition.wouldPerpetualCheck(pos, freshChk, Pc.RED, hist),
        "走完=" + probe.toFen().substringBefore(' ') + " 被将=" + probe.inCheck(Pc.BLACK))

    // ⑤ 历史为空 → 放行
    check("⑤ 历史为空 → 放行", !Repetition.wouldPerpetualCheck(pos, back, Pc.RED, emptyList()))

    // ⑥ 对方（黑）在长将、红在逃：按规则将军方犯规，红逃回老局面是赢，不该拦
    val pBlack = Position("$p4 b - - 0 1")
    check("⑥ 黑走不将军的棋 → 放行",
        !Repetition.wouldPerpetualCheck(pBlack, sq(4, 0) shl 8 or sq(4, 1), Pc.BLACK, hist))

    // ⑦ note：连续同一个局面只记一条，超过上限丢最老的
    val h = ArrayList<String>()
    Repetition.note(h, "$p0 w - - 0 1")
    Repetition.note(h, "$p0 b - - 0 1")
    check("⑦ note 去重", h.size == 1, "size=${h.size}")
    repeat(Repetition.CAP + 20) { Repetition.note(h, "$p0/$it") }
    check("⑦ note 上限", h.size == Repetition.CAP, "size=${h.size}")

    // ⑧ 试走不能弄脏原局面（clone 用得对不对）
    val before = pos.toFen()
    Repetition.wouldPerpetualCheck(pos, back, Pc.RED, hist)
    check("⑧ 试走后原局面不变", pos.toFen() == before && pos.side == Pc.RED, pos.toFen())

    println(if (fail == 0) "全部通过" else "失败 $fail 项")
}
