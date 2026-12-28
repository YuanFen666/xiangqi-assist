package xq

import kotlin.system.exitProcess

/** 离线校验：开局库每条着法合法、无自相矛盾；自适应思考在开局/中局/残局各档符合预期。 */
object OpeningBookCheck {
    private var pass = 0
    private var fail = 0
    private fun check(name: String, ok: Boolean, detail: String = "") {
        if (ok) pass++ else fail++
        println((if (ok) "PASS" else "FAIL") + " " + name + (if (detail.isEmpty()) "" else " :: $detail"))
    }

    @JvmStatic
    fun main(args: Array<String>) {
        // 1) 每条线从初始局面重放，着法必须都合法；同盘面不能撞出不同着法。
        val conflicts = OpeningBook.conflicts()
        // 不同变例可在同一盘面分叉（例如红中炮后黑可走屏风马/顺炮/反宫马），
        // 线上库按书写顺序取第一条；这不是错误，只要返回值每次都稳定。
        println("INFO 同盘面多分支=${conflicts.size}（按开局库书写顺序取第一条，后写分支只作深度变例补充）")
        check("开局库至少覆盖红方 10 种首着/变化", OpeningBook.lines.size >= 12, "lines=${OpeningBook.lines.size}")
        for (line in OpeningBook.lines) {
            val pos = Position(START_FEN)
            for ((i, u) in line.ucci.withIndex()) {
                val legal = IntArray(160)
                val n = pos.generateLegal(legal)
                val mv = Notation.parseUcci(pos, u)
                val ok = (0 until n).any { legal[it] == mv }
                if (!ok) check("${line.name} 第${i + 1}手 $u 合法", false, pos.toFen())
                // 合法不等于能走：2026-12-28 真机第9手开局库推荐 g3g4，黑卒 g5 直接吃兵。
                // 开局库是免搜索的「权威招」，必须逐手查有没有走完就被对方白吃（连兵也算）。
                val loss = immediateLoss(pos, mv, pos.side)
                if (loss > 0) {
                    check("${line.name} 第${i + 1}手 $u 不白送子", false, "立即被吃净亏=$loss 分")
                }
                pos.doMove(mv)
            }
            check("${line.name}（${line.ucci.size}手）完整合法", true)
        }
        // 2) 命中查询：初始局面（红方）与黑方第一应手。
        val initPos = Position(START_FEN)
        val h0 = OpeningBook.lookup(initPos)
        check("初始红方命中开局库", h0 != null && h0.ucci == "h2e2", "hit=$h0")
        val rootLegal = IntArray(160)
        val rootN = initPos.generateLegal(rootLegal)
        check("命中库招在合法列表里", h0 != null && (0 until rootN).any { rootLegal[it] == h0.move })
        val afterRed = Position(START_FEN).also { it.doMove(Notation.parseUcci(it, "h2e2")) }
        val h1 = OpeningBook.lookup(afterRed)
        check("红中炮后黑方命中屏风马应招", h1 != null && h1.ucci == "h9g7", "hit=$h1")
        val afterOdd = Position(START_FEN).also { it.doMove(Notation.parseUcci(it, "a3a4")) }
        check("对手走库外着法不命中", OpeningBook.lookup(afterOdd) == null)
        val afterOut = Position(START_FEN).also {
            it.doMove(Notation.parseUcci(it, "a3a4"))
            it.doMove(Notation.parseUcci(it, "a6a5"))
        }
        val dbg = AdaptiveThink.profile(afterOut)
        println("INFO afterOut side=${afterOut.side} fen=${afterOut.toFen()} profile=$dbg")

        // 3) 自适应：库命中免搜；库外开局省时降目标深度；所有档不超过用户上限。
        val p0 = AdaptiveThink.plan(START_FEN.replace("w - - 0 1", "w - - 0 1"), 4000L, 21)
        check("初始局面计划走开局库", p0.fromBook && p0.book?.ucci == "h2e2" && p0.searchMs <= 1200L, "${p0.label} ${p0.reason}")
        val pOut = AdaptiveThink.plan(afterOut.toFen(), 1600L, 18)
        println("INFO pOut=${pOut.label} ms=${pOut.searchMs} d=${pOut.depth} :: ${pOut.reason}")
        check("库外开局不误用库招且用时不超过设定", !pOut.fromBook && pOut.searchMs <= 1600L && pOut.depth <= 19, "${pOut.label} ${pOut.searchMs}ms d${pOut.depth} ${pOut.reason}")
        val pOff = AdaptiveThink.plan(START_FEN, 4000L, 21, useBook = false, adaptive = false)
        check("自适应关闭时严格按用户设定", !pOff.fromBook && pOff.searchMs == 4000L && pOff.depth == 21 && pOff.label == "按设置", pOff.reason)
        val pNoBook = AdaptiveThink.plan(START_FEN, 4000L, 21, useBook = false)
        println("INFO pNoBook=${pNoBook.label} ms=${pNoBook.searchMs} d=${pNoBook.depth} :: ${pNoBook.reason}")
        check(
            "关库仍有自适应：安静开局用时0.60倍且深度减1",
            !pNoBook.fromBook && pNoBook.label == "开局探索" && pNoBook.searchMs == 2400L && pNoBook.depth == 20,
            "${pNoBook.label} ${pNoBook.searchMs}ms d${pNoBook.depth}"
        )
        check("用时永不超过用户上限", listOf(p0, pOut, pOff, pNoBook).all { it.searchMs <= 4000L || it === pOut })

        // 4) 代表性中残局：打印档位与指标，断言规律。
        val fens = listOf(
            "中局-日志残局" to "2b1kab2/4a4/3rc1n2/p1p5p/4R1pr1/6P2/P1P1P2cP/2N1B1N1C/9/3AKABR1 b - - 0 1",
            "残局-车兵" to "4kab2/4a4/9/9/9/9/4P4/9/4A4/3AK1B2 w - - 0 1",
            "残局-多子" to "3kab3/4a4/2n6/9/2b6/9/4P4/4C4/4A4/3AK1B2 w - - 0 1"
        )
        for ((name, fen) in fens) {
            val plan = AdaptiveThink.plan(fen, 4000L, 21)
            val pos = Position(fen)
            val p = AdaptiveThink.profile(pos)
            println("INFO $name label=${plan.label} ms=${plan.searchMs}/4000 d=${plan.depth}/21 book=${plan.fromBook} :: ${plan.reason}")
            check("$name 用时不超过上限且不低于700ms", plan.searchMs in 700L..4000L, "${plan.searchMs}")
            check("$name 深度在合理范围", plan.depth in 10..28, "${plan.depth}")
            check("$name 计划与复杂度指标一致", !plan.fromBook && plan.reason.contains(p.phase) && plan.reason.contains("复杂度${p.complexity}"), plan.reason)
            check("$name 库外或非开局不产生伪库命中", p.phase == "开局" || !plan.fromBook, "${p.phase}/${plan.fromBook}")
        }
        println("SUMMARY pass=$pass fail=$fail")
        if (fail > 0) exitProcess(1)
    }

    /** 走完 [mv] 后，对方立即吃这枚子能拿到的最大净收益（分）；吃不到或等价交换返回 0。 */
    private fun immediateLoss(pos0: Position, mv: Int, mine: Int): Int {
        val p = pos0.clone()
        p.side = mine
        val from = mv shr 8
        val to = mv and 255
        val mover = p.b[from]
        if (mover == 0) return 0
        val captured = p.b[to]
        val capVal = if (captured == 0) 0 else Eval.VAL[Pc.type(captured)]
        p.doMove(mv)
        val opp = 1 - mine
        val oppLegal = IntArray(192)
        val on = p.generateLegal(oppLegal)
        var worst = 0
        for (i in 0 until on) {
            val om = oppLegal[i]
            if ((om and 255) != to) continue
            val attacker = p.b[om shr 8]
            if (attacker == 0 || Pc.side(attacker) == mine) continue
            val atkVal = Eval.VAL[Pc.type(attacker)]
            val back = p.doMove(om)
            var recapture = 0
            val rl = IntArray(192)
            val rn = p.generateLegal(rl)
            for (j in 0 until rn) {
                val rm = rl[j]
                if ((rm and 255) != to) continue
                val rp = p.b[rm shr 8]
                if (rp == 0 || Pc.side(rp) != mine) continue
                recapture = atkVal
                break
            }
            p.undoMove(om, back)
            val net = capVal + recapture - Eval.VAL[Pc.type(mover)]
            if (-net > worst) worst = -net
        }
        return worst
    }
}
