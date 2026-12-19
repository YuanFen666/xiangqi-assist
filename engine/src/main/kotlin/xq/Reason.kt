package xq

import kotlin.math.abs

/** 把引擎的选择翻译成人话：为什么走这步、对方怎么应、局面谁好 */
object Reason {

    data class Hint(
        val move: Int,
        val ucci: String,
        val chinese: String,
        val scoreRed: Int,
        val scoreText: String,
        val depth: Int,
        val nodes: Long,
        val timeMs: Long,
        val pvChinese: List<String>,
        val reasons: List<String>
    )

    /**
     * 评分的一句话总结。口径统一走 [EvalText] —— 以前这里自带一套
     * 「红方大优/占优/均势」的阈值，和浮窗那一行不一致（这里没有「稍优」档、边界是 100/400，
     * 浮窗那边是 30/100/250/600），同一个局面两处说法不同。
     */
    fun scoreText(redScore: Int): String {
        if (abs(redScore) > Engine.MATE - 1000) {
            // 自研引擎的杀棋分是 ±(30000-ply)：展示时统一成胜方 9999 分，并换回「几步杀」。
            val steps = (((Engine.MATE - abs(redScore)) + 1) / 2).coerceAtLeast(1)
            val mateRed = if (redScore > 0) steps else -steps
            return EvalText.scoreLabel(0, mateRed)
        }
        val v = redScore.coerceIn(-EvalText.MAX_SCORE, EvalText.MAX_SCORE)
        return EvalText.verdict(v) + "（" + EvalText.scoreText(v) + "）"
    }

    /** 我方棋子落在 to 之后，这颗子正在威胁哪些敌子 */
    private fun threatsOf(pos: Position, to: Int): List<Int> {
        val out = ArrayList<Int>(4)
        pos.doNull() // 轮到我方"再看一眼"
        val buf = IntArray(192)
        val n = pos.generateMoves(buf)
        for (i in 0 until n) {
            val mm = buf[i]
            if ((mm shr 8) == to) {
                val q = pos.b[mm and 255]
                if (q != 0) out.add(q)
            }
        }
        pos.undoNull()
        return out
    }

    fun explain(pos: Position, res: Engine.Result): Hint {
        val m = res.move
        val from = m shr 8
        val to = m and 255
        val p = pos.b[from]
        val sd = if (p != 0) Pc.side(p) else pos.side
        val opp = 1 - sd
        val victim = pos.b[to]
        val pieceName = Pc.name(p)

        val wasAttacked = pos.attacked(from, opp)
        val wasDefended = pos.attacked(from, sd)

        val cap = pos.doMove(m)
        val gaveCheck = pos.inCheck(opp)
        val oppStuck = !pos.hasLegalMove()
        val defended = pos.attacked(to, sd)
        val attackedNow = pos.attacked(to, opp)
        val threats = if (oppStuck) emptyList() else threatsOf(pos, to)
        pos.undoMove(m, cap)

        val reasons = ArrayList<String>(6)

        if (victim != 0) {
            val gain = Eval.VAL[Pc.type(victim)]
            reasons.add("吃掉对方的${Pc.name(victim)}，净赚 $gain 分。")
        }

        if (oppStuck) {
            reasons.add(if (gaveCheck) "这是一步杀：将军且对方无解。" else "对方已无棋可走（困毙），直接获胜。")
        } else if (gaveCheck) {
            reasons.add("走完就是将军，对方必须先应付，主动权在你手里。")
        }

        if (wasAttacked && !wasDefended) {
            reasons.add("顺带把被攻击、又没人保护的${pieceName}挪开了，避免白丢子。")
        }

        if (threats.isNotEmpty()) {
            val myVal = Eval.VAL[Pc.type(p)]
            val big = threats.filter { Eval.VAL[Pc.type(it)] >= myVal - 100 }
            if (big.isNotEmpty()) {
                val names = big.map { Pc.name(it) }.distinct().joinToString("、")
                if (big.size >= 2) {
                    reasons.add("形成双重威胁：同时打对方的$names，他只能挡一头，另一头保不住。")
                } else {
                    reasons.add("顺手威胁对方的$names，是个先手。")
                }
            }
        }

        if (victim == 0 && !attackedNow && !gaveCheck && threats.isEmpty()) {
            reasons.add("落点干净，对方没有子能直接吃到你这颗${pieceName}。")
        }
        if (attackedNow && !defended) {
            reasons.add("注意：这颗${pieceName}落点没人保护，对方若来吃会换子，是主动兑子的思路。")
        }

        if (res.isMate) {
            reasons.add("引擎判定 ${res.mateInMoves} 步内可以拿下。")
        }

        val rawRed = res.redScore(sd)
        val scoreTxt = scoreText(rawRed)
        val scoreRed = EvalText.normalizeScore(rawRed, if (res.isMate) (if (rawRed > 0) res.mateInMoves else -res.mateInMoves) else null)
        reasons.add("引擎评分：$scoreTxt（搜索 ${res.depth} 层，${res.nodes} 个局面，${res.timeMs} ms）。")

        // 主变（双方最佳应对）
        val pvCn = ArrayList<String>(6)
        val clone = pos.clone()
        val legalBuf = IntArray(192)
        for (mv in res.pv) {
            val ln = clone.generateLegal(legalBuf)
            var ok = false
            for (i in 0 until ln) if (legalBuf[i] == mv) { ok = true; break }
            if (!ok) break
            val tag = if (clone.side == Pc.RED) "红" else "黑"
            pvCn.add("$tag " + Notation.move(clone, mv))
            clone.doMove(mv)
            if (pvCn.size >= 10) break
        }

        return Hint(
            move = m,
            ucci = Notation.ucci(m),
            chinese = Notation.move(pos, m),
            scoreRed = scoreRed,
            scoreText = scoreTxt,
            depth = res.depth,
            nodes = res.nodes,
            timeMs = res.timeMs,
            pvChinese = pvCn,
            reasons = reasons
        )
    }
}
