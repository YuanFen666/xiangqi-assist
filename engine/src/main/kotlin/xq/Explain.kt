package xq

/**
 * 把引擎算出来的东西翻译成人话。
 *
 * 三层信息：
 *   1. 最优着法 + 分数（Pikafish 给）
 *   2. 主变（把 ucci 着法串回放到棋盘上，翻成中文记谱）
 *   3. 对手意图（Threat 模块穷举对方全部着法得出）
 */
object Explain {

    /** 在合法着法里按 ucci 串找回着法编码 */
    fun findMove(pos: Position, ucci: String): Int {
        val buf = IntArray(192)
        val n = pos.generateLegal(buf)
        for (i in 0 until n) if (Notation.ucci(buf[i]) == ucci) return buf[i]
        return 0
    }

    /** 分数转人话。UCI 的分数是「轮走方视角」，轮走方就是我们 */
    fun scoreText(info: UciEngine.Info): String {
        // 0.3.83：只有被 depth >= 2|N|-1 证明的 mate 才说「N 步内绝杀」；浅层 mate 是置换表取回的
        // 估计，按普通评分说，不报步数。
        val mate = MateSteps.provenMate(info.mateIn, info.depth)
        if (mate != null && mate != 0) {
            return when {
                // 评分封顶 9999：有杀就是最高分，同时保留「几步杀」的信息。
                mate > 0 -> "我方领先 ${EvalText.MAX_SCORE} 分（$mate 步内绝杀）"
                else -> "我方落后 ${EvalText.MAX_SCORE} 分（对方 ${-mate} 步内绝杀）"
            }
        }
        val cp = (info.scoreCp ?: return "评估未知").coerceIn(-EvalText.MAX_SCORE, EvalText.MAX_SCORE)
        val pawn = cp / 100.0
        val abs = kotlin.math.abs(pawn)
        val lead = cp >= 0
        if (abs < 1) return "双方均势（差距 ${"%.1f".format(abs)} 分内）"
        // 以前落后时也拼「明显优势/略占上风」，会出现「我方落后 4.2 分（明显优势）」这种自相矛盾的话
        val verb = if (lead) "我方领先" else "我方落后"
        val tier = when {
            abs >= 8 -> if (lead) "胜势已定" else "大势已去"
            abs >= 3 -> if (lead) "优势明显" else "劣势明显"
            else -> if (lead) "略占上风" else "略处下风"
        }
        return "$verb ${"%.1f".format(abs)} 分（$tier）"
    }

    /** 主变翻成中文着法，例如 ["红 车六进七", "黑 将5平4", "红 炮八进五"] */
    fun pvChinese(fen: String, pv: List<String>, maxPlies: Int = 8): List<String> {
        val pos = Position(fen)
        val out = ArrayList<String>(maxPlies)
        for (u in pv.take(maxPlies)) {
            val m = findMove(pos, u) ?: break
            val sd = Pc.side(pos.b[m shr 8])
            val txt = runCatching { Notation.move(pos, m) }.getOrDefault(u)
            out.add((if (sd == Pc.RED) "红 " else "黑 ") + txt)
            pos.doMove(m)
        }
        return out
    }

    /** 把 Pikafish 的结果转成界面用的 Hint（着法高亮 + 理由列表） */
    fun toHint(fen: String, info: UciEngine.Info): Reason.Hint? {
        val pos = Position(fen)
        val m = findMove(pos, info.bestMove)
        if (m == 0) return null
        val redToMove = pos.side == Pc.RED
        val mateRed = MateSteps.provenMate(info.mateIn, info.depth)?.let { if (redToMove) it else -it }
        val cpRed = EvalText.normalizeScore(info.scoreCp?.let { if (redToMove) it else -it } ?: 0, mateRed)
        val pvCn = pvChinese(fen, info.pv)
        val reasons = ArrayList<String>(4)
        reasons.add(scoreText(info))
        if (pvCn.size > 1) {
            reasons.add("主变：" + pvCn.joinToString(" → ") + if ((MateSteps.provenMate(info.mateIn, info.depth) ?: 0) > 0) "（绝杀）" else "")
        }
        reasons.add(Threat.headline(Threat.analyze(pos, 3)))
        return Reason.Hint(
            move = m,
            ucci = Notation.ucci(m),
            chinese = runCatching { Notation.move(pos, m) }.getOrDefault(info.bestMove),
            scoreRed = cpRed,
            scoreText = scoreText(info),
            depth = info.depth,
            nodes = 0L,
            timeMs = info.elapsedMs,
            pvChinese = pvCn,
            reasons = reasons
        )
    }

    /**
     * 拼成给悬浮窗显示的一段字。
     * 顺序：最优着法 → 主变 → 对手意图 → 一句话结论
     */
    fun build(fen: String, info: UciEngine.Info): String {
        val pos = Position(fen)
        val sb = StringBuilder()

        val m = findMove(pos, info.bestMove)
        val firstCn = if (m != 0) runCatching { Notation.move(pos, m) }.getOrDefault(info.bestMove) else info.bestMove
        sb.append("最优：").append(firstCn)
            .append("（").append(UciEngine.pretty(info.bestMove)).append("）\n")
        sb.append("评估：").append(scoreText(info))
            .append("　深度 ").append(info.depth)
            .append("　").append(info.elapsedMs).append("ms\n")

        val pvCn = pvChinese(fen, info.pv)
        if (pvCn.size > 1) {
            sb.append("主变：").append(pvCn.joinToString(" → "))
            if ((MateSteps.provenMate(info.mateIn, info.depth) ?: 0) > 0) sb.append("（绝杀）")
            sb.append("\n")
        }

        val threats = Threat.analyze(pos, 3)
        sb.append("对手：").append(Threat.headline(threats)).append("\n")

        // 一句话结论：优先讲清「该不该抢攻 / 要不要防守」
        val mate = MateSteps.provenMate(info.mateIn, info.depth)
        when {
            mate != null && mate > 0 -> sb.append("结论：这是杀棋，先走上去，别犹豫。")
            mate != null && mate < 0 -> sb.append("结论：局面已经危险，先找最顽强的防守。")
            threats.any { it.kind == "绝杀" } -> sb.append("结论：对方有一步杀，必须走将军或解杀，别贪子。")
            threats.any { it.kind == "将军" } -> sb.append("结论：对方能先手将军，注意提前防守。")
            (info.scoreCp ?: 0) > 80 -> sb.append("结论：局面占优，按主变推进即可。")
            (info.scoreCp ?: 0) < -80 -> sb.append("结论：局面偏亏，先稳住阵地。")
            else -> sb.append("结论：均势局面，选结构更好的走法。")
        }
        return sb.toString()
    }
}
