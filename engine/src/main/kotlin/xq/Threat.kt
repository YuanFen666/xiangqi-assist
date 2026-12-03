package xq

/**
 * 对手意图分析：站在对方角度，看它下一步能干什么、想干什么。
 *
 * 做法不是猜，是穷举：把轮走方翻给对方，枚举它全部合法着法，逐个判断
 *   - 是不是直接吃我的子、吃的是哪颗、净赚多少
 *   - 是不是将军
 *   - 是不是一步绝杀（走完我没有合法着法且被将）
 *   - 是不是同时威胁我两颗以上（双重威胁）
 * 然后按「绝杀 > 将军 > 吃子价值」排序，取前几条给人看。
 */
object Threat {

    data class Item(
        val move: Int,
        val ucci: String,
        val chinese: String,
        val kind: String,      // 绝杀 / 将军 / 吃子 / 威胁
        val gain: Int,         // 净赚分值（吃子时）
        val victim: String,    // 被吃的子
        val detail: String     // 一句话说明
    )

    /** 对方（假设轮到它走）的全部威胁，已排序 */
    fun analyze(pos: Position, limit: Int = 8): List<Item> {
        val p = pos.clone()
        p.side = 1 - pos.side            // 假设对手先走
        val me = pos.side
        val buf = IntArray(192)
        val n = p.generateLegal(buf)
        val items = ArrayList<Item>(n)

        for (i in 0 until n) {
            val m = buf[i]
            val from = m shr 8
            val to = m and 255
            val mover = p.b[from]
            val victimPc = p.b[to]
            val chinese = Notation.move(p, m)

            var gain = 0
            var victimName = ""
            if (victimPc != 0) {
                victimName = Pc.name(victimPc)
                val defended = p.attacked(to, me)   // 我的子有没有根
                gain = Eval.VAL[Pc.type(victimPc)] - if (defended) Eval.VAL[Pc.type(mover)] else 0
            }

            val cap = p.doMove(m)
            val givesCheck = p.inCheck(me)
            var isMate = false
            var threats = ArrayList<String>(3)
            if (givesCheck) {
                val reply = IntArray(192)
                if (p.generateLegal(reply) == 0) isMate = true
            }
            if (!isMate) {
                // 走完这步后，我方哪些子正在被它白白攻击（有根的不算）
                for (sq in 0 until 90) {
                    val q = p.b[sq]
                    if (q == 0 || Pc.side(q) != me) continue
                    if (Pc.type(q) == Pc.K) continue
                    if (!p.attacked(sq, 1 - me)) continue
                    if (p.attacked(sq, me)) continue          // 有根，不算
                    if (sq == to) continue                    // 刚被吃掉的格
                    threats.add(Pc.name(q))
                }
            }
            p.undoMove(m, cap)

            if (isMate) {
                items.add(Item(m, Notation.ucci(m), chinese, "绝杀", 30000, "", "它下一步就能将死我"))
                continue
            }
            if (givesCheck) {
                items.add(Item(m, Notation.ucci(m), chinese, "将军", 500, victimName, "它下一步就能将军，我必须先应付"))
            }
            if (victimPc != 0 && gain > 0) {
                val note = if (gain >= 300) "白吃我的$victimName，价值${gain}分" else "能吃我的$victimName（净赚${gain}分）"
                items.add(Item(m, Notation.ucci(m), chinese, "吃子", gain, victimName, note))
            }
            if (threats.size >= 2 && victimPc == 0) {
                items.add(Item(m, Notation.ucci(m), chinese, "威胁", 0, "", "同时威胁我的" + threats.joinToString("、")))
            }
        }

        // 去重：同一着法只留最严重的一条
        val best = LinkedHashMap<String, Item>()
        for (it in items) {
            val old = best[it.ucci]
            if (old == null || rank(it) > rank(old)) best[it.ucci] = it
        }
        return best.values.sortedByDescending { rank(it) }.take(limit)
    }

    private fun rank(i: Item): Int = when (i.kind) {
        "绝杀" -> 100000
        "将军" -> 50000 + i.gain
        "吃子" -> 20000 + i.gain
        "威胁" -> 10000
        else -> 0
    }

    /** 一句话总结：对方最想干什么 */
    fun headline(items: List<Item>): String {
        if (items.isEmpty()) return "对方暂时没有直接威胁，可以慢慢调整阵型。"
        val top = items.first()
        return when (top.kind) {
            "绝杀" -> "危险：对方有一步杀的着法 ${top.chinese}，必须马上化解。"
            "将军" -> "对方可以 ${top.chinese} 将军，先手在它手里。"
            "吃子" -> "对方想 ${top.chinese}，${top.detail}。"
            "威胁" -> "对方 ${top.chinese} 之后，${top.detail}。"
            else -> "对方最优着法可能是 ${top.chinese}。"
        }
    }
}
