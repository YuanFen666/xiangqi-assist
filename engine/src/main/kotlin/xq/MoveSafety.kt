package xq

/**
 * 出招前的最后一道安全审查（不依赖引擎，只看象棋规则 + 子力账）。
 *
 * 引擎给的着法并不天然可信：识别出的盘面哪怕只错一格，或者引擎/预判结果已经过期，
 * 出来的着法都可能是合法的臭棋。真正落到棋盘之前逐条过：
 *   - ILLEGAL：不在当前盘面的合法着法里（规则不允许 / 没应将）；
 *   - SELF_CHECK：走完己方帅（将）还处于被攻击（含将帅照面）——理论上被 ILLEGAL 包含，单独留证；
 *   - MISSED_MATE：当前有一步将死的合法着法，却走了别的；
 *   - ALLOW_MATE_IN_ONE：这手走完，对方马上有一步将死我方的着法；
 *   - HANGING：走完后对方能合法白吃掉刚走的车/马/炮（净亏 ≥ 300 分，且没吃回等价子）；
 *     将军弃子也照账检查，是否属于有效战术由 trustsEngineSacrifice 仅凭充分、收敛的深搜证据判断。
 *
 * 有解的违规都带 suggestion（一步现成的安全替代）；HANGING / ALLOW 需要调用方再问引擎候选。
 * 纯函数，不改调用方传入的 Position。
 */
object MoveSafety {

    data class Verdict(
        val ok: Boolean,
        val code: String,
        val reason: String,
        val detail: String = "",
        val suggestion: Int = 0
    )

    /** 净亏达到这个值才算「送子」：丢兵 100、丢士象 200 不算；丢马(420)/炮(450)/车(900) 算。 */
    const val HANGING_LOSS = 300
    /** 只有已经收敛、达到中后段深度且明显占优时，才承认静态账面上的弃子。 */
    const val SACRIFICE_TRUST_DEPTH = 20
    const val SACRIFICE_TRUST_CP = 400

    /**
     * HANGING 是静态子力账：只看见「走完这枚子会被吃」，看不见弃车之后的连将杀、
     * 引离、抽将或等价交换。它适合拦开局库、自研浅搜、来源不明的着法；
     * 不能再拿来否决已经由 Pikafish 完整搜索过的首选，否则会把战术弃子改成更差的退让。
     * 2026-12-24 真机实测：引擎首选弃车，安全审查按账面强改，评 +473 → +91，最终和棋循环。
     * 只放行这一种软告警；非法、自将、漏杀、漏防杀仍由 review 的硬结论决定。
     */
    fun trustsEngineSacrifice(source: String, code: String, info: UciEngine.Info?): Boolean {
        if (code != "HANGING" || info == null) return false
        // 只信任未经二次改选的原始引擎首选。连续将军复审、避长将/避长捉会换成另一招，
        // 原首选的评分不能挪给改后的着法；开局库、自研搜索则没有专业深搜背书。
        if (source != "Pikafish" && source != "预判命中" && source != "局面缓存") return false
        if (!info.settled || info.bestMove.length < 4) return false
        // 正杀已经证明有强制结果，哪怕中途要弃子也允许；负杀/无评分绝不拿子力去赌。
        // 0.3.83：只有 depth >= 2N-1 的 mate 才算证明（浅层 mate 多是置换表取回的估计，
        // 不能拿来给弃子背书）。未证明的 mate 落到下面的评分判据，没有评分就不信任。
        if (info.mateIn != null) {
            if (info.mateIn > 0 && MateSteps.proven(info.mateIn, info.depth)) return true
            if (info.mateIn < 0) return false
            // 未证明的正杀不替弃子背书，但也不能遮住已经收敛的大优评分：落到下面的评分判据。
        }
        val cp = info.scoreCp ?: return false
        return info.depth >= SACRIFICE_TRUST_DEPTH && cp >= SACRIFICE_TRUST_CP
    }

    private fun fromOf(m: Int): Int = m shr 8
    private fun toOf(m: Int): Int = m and 255

    fun review(fen: String, mv: Int, mine: Int): Verdict = review(Position(fen), mv, mine)

    fun review(pos0: Position, mv: Int, mine: Int): Verdict {
        val p = pos0.clone()
        p.side = mine
        val legal = IntArray(192)
        val ln = p.generateLegal(legal)
        if (mv == 0 || (0 until ln).none { legal[it] == mv }) {
            return Verdict(false, "ILLEGAL", "不在合法着法列表里（规则不允许或没应将）", "合法着法数=$ln")
        }
        val from = fromOf(mv)
        val to = toOf(mv)
        val mover = p.b[from]
        if (mover == 0 || Pc.side(mover) != mine) {
            return Verdict(false, "ILLEGAL", "起点没有我方棋子", "from=$from")
        }
        val captured = p.b[to]
        val capVal = if (captured != 0) Eval.VAL[Pc.type(captured)] else 0
        p.doMove(mv)
        if (p.inCheck(mine)) {
            return Verdict(false, "SELF_CHECK", "走完后己方帅/将仍被将军（或照面）")
        }
        val opp = 1 - mine
        val givesCheck = p.inCheck(opp)
        val oppLegal = IntArray(192)
        val on = p.generateLegal(oppLegal)
        if (givesCheck && on == 0) {
            return Verdict(true, "PASS", "一步将死", "绝杀，对手无合法着法")
        }

        // 1) 漏杀：当前有现成的一步将死却走别的。先查这个：自己能杀就不存在「被对方反杀」的借口。
        val altPos = pos0.clone()
        altPos.side = mine
        for (i in 0 until ln) {
            val m = legal[i]
            if (m == mv) continue
            val c = altPos.doMove(m)
            val mate = altPos.inCheck(opp) && !altPos.hasLegalMove()
            altPos.undoMove(m, c)
            if (mate) {
                return Verdict(
                    false, "MISSED_MATE", "盘面有一步将死的着法，却走了别的",
                    "应走 ${Notation.ucci(m)} 绝杀", m
                )
            }
        }

        // 2) 这手走完让对方有一步将死 → 漏防。附带一个合法避杀着法（哪怕要弃子也比被将死强），
        //    调用方仍会先向引擎要更好的候选，只有没有通过完整审查的候选时才用它保命。
        for (i in 0 until on) {
            val om = oppLegal[i]
            val oc = p.doMove(om)
            val mate = p.inCheck(mine) && !p.hasLegalMove()
            p.undoMove(om, oc)
            if (mate) {
                return Verdict(
                    false, "ALLOW_MATE_IN_ONE", "走完这手后对方有一步将死我方",
                    "对方杀着 ${Notation.ucci(om)}", escapeFromMate(pos0, legal, ln, mv, mine)
                )
            }
        }

        // 2.5) 这手让开了保护/线路，对方可白吃我方另一枚子（不是刚走的那枚）。以走子前、
        //      走子后对方能拿到的最坏一步净得比较，只拦「这手新暴露出来的」损失，不算旧账。
        val preOther = worstImmediateGain(pos0, opp, fromOf(mv))
        val postOther = worstImmediateGain(p, opp, toOf(mv))
        if (postOther.gain >= HANGING_LOSS && postOther.gain - preOther.gain >= HANGING_LOSS) {
            return Verdict(
                false, "HANGING", "这手让开后对方能白吃我方另一子（新暴露净亏 ${postOther.gain - preOther.gain} 分）",
                postOther.desc
            )
        }

        // 3) 送子：走完后对方可以合法吃掉刚走的子，我方立刻吃不回等价损失。
        //    将军不是免检理由：2026-12-25 真机两局正是将军/攻杀的弃炮、弃马，浅层未收敛时仍用
        //    账面净亏骗过了「将军着法直接 PASS」。这里一律记账；有充分证据的战术弃子由
        //    trustsEngineSacrifice 放行，证据不足的由调用方换安全候选。绝杀已在上文提前放行。
        val moverVal = Eval.VAL[Pc.type(mover)]
        var worstLoss = 0
        var worstDesc = ""
        for (i in 0 until on) {
            val om = oppLegal[i]
            if (toOf(om) != to) continue
            val attacker = p.b[fromOf(om)]
            if (attacker == 0 || Pc.side(attacker) == mine) continue
            val atkVal = Eval.VAL[Pc.type(attacker)]
            val back = p.doMove(om)
            // 对方吃掉后轮到我方。能否马上在落点吃回？（枚举我方合法着法，包含应将约束）
            // 吃回赚到的是「吃掉对方那枚攻击子」的价值（attacker），不是我方吃回子本身的价值。
            // 旧实现按我方吃回子的价值算，低值子吃回高价车时会把等价交换误报成送车。
            var bestRecapture = 0
            val rl = IntArray(192)
            val rn = p.generateLegal(rl)
            for (j in 0 until rn) {
                val rm = rl[j]
                if (toOf(rm) != to) continue
                val rp = p.b[fromOf(rm)]
                if (rp == 0 || Pc.side(rp) != mine) continue
                bestRecapture = atkVal
                break
            }
            p.undoMove(om, back)
            // 我方净得 = 本手吃到的 + 吃回对方的 - 被吃掉的；为负就是亏
            val net = capVal + bestRecapture - moverVal
            val loss = -net
            if (loss > worstLoss) {
                worstLoss = loss
                worstDesc = "对方${Pc.name(attacker)}($atkVal)吃${Pc.name(mover)}($moverVal)，本手吃到$capVal，可吃回$bestRecapture"
            }
        }
        if (worstLoss >= HANGING_LOSS) {
            return Verdict(
                false, "HANGING", "走完后可被对方白吃子（净亏 $worstLoss 分）",
                worstDesc + if (givesCheck) "；即使本手将军也须有深搜证据才可弃子" else ""
            )
        }
        return Verdict(true, "PASS", "通过", "合法、不送子、不漏杀、不让对方一步杀；本手被吃净亏=$worstLoss")
    }

    private data class Threat(val gain: Int, val desc: String)

    /**
     * 假设轮到 [by] 方走，枚举它所有合法吃子：每步按「吃到的我方子价值 − 我方立即在落点吃回
     * 那枚攻击子的价值」算净得（我方吃不回就全赚）。返回净得最大的一步。
     * [excludeTo] 用来排除刚走完的子所在格，只统计我方其他子受的威胁。纯查询，不改调用方局面。
     */
    private fun worstImmediateGain(pos0: Position, by: Int, excludeTo: Int): Threat {
        val q = pos0.clone()
        q.side = by
        val mine = 1 - by
        val legal = IntArray(192)
        val n = q.generateLegal(legal)
        var worst = 0
        var desc = ""
        for (i in 0 until n) {
            val om = legal[i]
            val to = toOf(om)
            if (to == excludeTo) continue
            val target = q.b[to]
            if (target == 0 || Pc.side(target) != mine) continue // 只看吃子
            val attacker = q.b[fromOf(om)]
            if (attacker == 0 || Pc.side(attacker) != by) continue
            val victimVal = Eval.VAL[Pc.type(target)]
            val attackerVal = Eval.VAL[Pc.type(attacker)]
            val back = q.doMove(om)
            var recaptureGain = 0
            val rl = IntArray(192)
            val rn = q.generateLegal(rl)
            for (j in 0 until rn) {
                val rm = rl[j]
                if (toOf(rm) != to) continue
                val rp = q.b[fromOf(rm)]
                if (rp == 0 || Pc.side(rp) != mine) continue
                recaptureGain = attackerVal
                break
            }
            q.undoMove(om, back)
            val gain = victimVal - recaptureGain
            if (gain > worst) {
                worst = gain
                desc = "对方${Pc.name(attacker)}($attackerVal)可吃我方${Pc.name(target)}($victimVal)，" +
                    "我方立即吃回${if (recaptureGain > 0) "赚 $recaptureGain" else "不了"}，对方净得 $gain"
            }
        }
        return Threat(worst, desc)
    }

    /** 走完 [mv] 后，对方是否存在一步将死我方。纯查询。 */
    private fun allowsMateInOne(pos0: Position, mine: Int, mv: Int): Boolean {
        val q = pos0.clone()
        q.side = mine
        val c = q.doMove(mv)
        val ol = IntArray(192)
        val on = q.generateLegal(ol)
        var found = false
        for (i in 0 until on) {
            val om = ol[i]
            val oc = q.doMove(om)
            val mate = q.inCheck(mine) && !q.hasLegalMove()
            q.undoMove(om, oc)
            if (mate) {
                found = true
                break
            }
        }
        q.undoMove(mv, c)
        return found
    }

    /** 从当前合法着法里找一个不会让对方下一步直接绝杀的（先过规则，再谈弃子）。找不到为 0。 */
    private fun escapeFromMate(pos0: Position, legal: IntArray, ln: Int, mv: Int, mine: Int): Int {
        for (i in 0 until ln) {
            val m = legal[i]
            if (m == mv) continue
            if (!allowsMateInOne(pos0, mine, m)) return m
        }
        return 0
    }
}
