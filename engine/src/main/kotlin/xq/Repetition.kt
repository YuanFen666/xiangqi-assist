package xq

/**
 * 长将判负（中国象棋规则）。
 *
 * 引擎自己的重复检测要么当和棋（自研引擎 `Search.alphaBeta` 原来无条件 `return 0`）、
 * 要么残局深度不够看不见，所以 app 层在落子前自己再判一次：把局面历史摆出来，
 * 看这一步走完是不是又回到了一个出现过的局面，而且**我方在这个循环里的每一步都在将军**。
 *
 * 另加长捉：只在我方这步会把局面走回历史里出现过的局面时才启用。判定必须同时满足：
 *   1. 循环里我方每一步都是主动走出新威胁（被将军时的应将/逃帅不算追捉）；
 *   2. 新威胁是「走之前没有、走之后才有」的合法吃子威胁（本来就瞄着对方某个子不算）；
 *   3. 循环里我方每一步新捉的是同一类目标（被追的子会逃到别的格，所以按兵种跟踪，不按格）；
 *   4. 对手在循环里不是每一步都在将军（对手长将我时，应将的是我，长将方是对手）。
 *
 * 旧版只看「我方走完后的局面里，我方有没有静态攻击对方某个非兵子」，红车一直瞄着黑士
 * 也会被算成捉，甚至黑车连续将军、红帅来回应将也被当成我方长捉，导致自动改走送子的臭棋。
 */
object Repetition {

    /** 局面历史最多留多少条（200 个回合，够任何长将循环）。 */
    const val CAP = 400

    /** 把一个已确认的局面记进历史（连续重复的同一局面只记一条）。 */
    fun note(hist: MutableList<String>, fen: String) {
        val key = fen.substringBefore(' ')
        if (key.isEmpty() || hist.lastOrNull() == key) return
        hist.add(key)
        while (hist.size > CAP) hist.removeAt(0)
    }

    /**
     * 走完 [move] 会不会让我方构成长将。
     *
     * 循环里谁走的第几步按奇偶推：[move] 是我方走的，走完的局面轮到对方走；
     * 所以历史上那次出现之后，偏移 1 是对方走的、偏移 2 是我方走的、……
     * 偏移偶数的位置轮到对方走且可能正被将军 —— 那正是「我方那一步在将军」。
     *
     * 用 clone 试走，不动原局面：`doMove` 会往 `hashHist` 压哈希、`undoMove` 未必弹干净，
     * 弄脏原局面会让后面的自研引擎误判重复。
     *
     * @param hist 已确认过的局面键（FEN 的盘面部分），按时间顺序
     */
    fun wouldPerpetualCheck(pos: Position, move: Int, mine: Int, hist: List<String>): Boolean {
        if (hist.isEmpty()) return false
        val foe = if (mine == Pc.RED) Pc.BLACK else Pc.RED
        val p2 = try { pos.clone() } catch (t: Throwable) { return false }
        val after = try {
            p2.doMove(move)
            p2.toFen().substringBefore(' ')
        } catch (t: Throwable) { "" }
        val gives = try { p2.inCheck(foe) } catch (t: Throwable) { false }
        if (after.isEmpty() || !gives) return false
        val idx = hist.lastIndexOf(after)
        if (idx < 0) return false
        var mineN = 1   // 我方在这个循环里走的步数（本步算一步）
        var chkN = 1    // 其中将军的步数
        // 偏移 k 对应 hist[idx + k]，k 的上限是 hist.size - 1 - idx（别越界：写成 ..(size-idx) 会多取一格）
        for (k in 1 until (hist.size - idx)) {
            if (k % 2 == 1) continue   // 偏移奇数是对方走的
            val e = hist[idx + k]
            mineN++
            val chk = try {
                Position("$e ${if (foe == Pc.RED) "w" else "b"} - - 0 1").inCheck(foe)
            } catch (t: Throwable) { false }
            if (chk) chkN++
        }
        return chkN == mineN && mineN >= 2
    }

    /**
     * 局面 [pos] 里 [by] 方下一着能吃掉对方哪些非将/非兵子（返回目标格）。
     *
     * [legal] = false 只看着法几何（被钉住的攻击也算），用来比较走子前后攻击关系是否变化；
     * [legal] = true 要求吃完己方不被将军，用来确认新威胁真的能兑现。
     * 兵卒、帅将的攻击不计入「捉」的素材。
     */
    private fun captureTargets(pos: Position, by: Int, legal: Boolean): Set<Int> {
        val foe = if (by == Pc.RED) Pc.BLACK else Pc.RED
        val p = try { pos.clone() } catch (t: Throwable) { return emptySet() }
        p.side = by
        val buf = IntArray(192)
        val n = try {
            if (legal) p.generateLegal(buf) else p.generateMoves(buf)
        } catch (t: Throwable) { return emptySet() }
        val out = HashSet<Int>()
        for (i in 0 until n) {
            val m = buf[i]
            val from = m shr 8
            val to = m and 255
            val victim = p.b[to]
            if (victim == 0 || Pc.side(victim) != foe) continue
            val vt = Pc.type(victim)
            if (vt == Pc.K || vt == Pc.P) continue
            val attacker = p.b[from]
            if (attacker == 0 || Pc.side(attacker) != by) continue
            val at = Pc.type(attacker)
            if (at == Pc.K || at == Pc.P) continue
            out.add(to)
        }
        return out
    }

    /**
     * 局面 [pos] 里 [mine] 方当前能合法吃掉的对方非将/非兵子目标格。
     * 只用于诊断/单局面查询；长捉判定要用「走子前后新增了哪些威胁」，见 [newChaseTargets]。
     */
    fun chases(pos: Position, mine: Int): Boolean = captureTargets(pos, mine, legal = true).isNotEmpty()

    /**
     * 从 [before] 走一步到 [after] 后，[mine] 方**新产生**的捉子目标。
     * 被将军时的应将/逃帅不算主动追捉；原本就存在的静态攻击不算新威胁；
     * 几何上新出现但兑现会送帅的假威胁（被钉住）也不算。
     */
    private fun newChaseTargets(before: Position, after: Position, mine: Int): Set<Int> {
        val inChk = try { before.inCheck(mine) } catch (t: Throwable) { true }
        if (inChk) return emptySet()
        val pre = captureTargets(before, mine, legal = false)
        val post = captureTargets(after, mine, legal = false)
        val fresh = post.filterTo(HashSet()) { it !in pre }
        if (fresh.isEmpty()) return emptySet()
        val legalPost = captureTargets(after, mine, legal = true)
        fresh.retainAll(legalPost)
        return fresh
    }

    /**
     * 走完 [move] 是否会让局面回到历史里出现过的局面，并且循环里我方每一步都在主动追捉同一个目标（长捉）。
     * 将军步交给 [wouldPerpetualCheck]；这里要求走完不给对方将军。
     * 偏移偶数 hist[idx+k] 是我方走完后的局面，偏移奇数是我方走之前的局面（对手刚走完）。
     */
    fun wouldPerpetualChase(pos: Position, move: Int, mine: Int, hist: List<String>): Boolean {
        if (hist.isEmpty()) return false
        val foe = if (mine == Pc.RED) Pc.BLACK else Pc.RED
        val p2 = try { pos.clone() } catch (t: Throwable) { return false }
        val after = try {
            p2.doMove(move)
            p2.toFen().substringBefore(' ')
        } catch (t: Throwable) { "" }
        if (after.isEmpty()) return false
        val gives = try { p2.inCheck(foe) } catch (t: Throwable) { false }
        if (gives) return false
        val idx = hist.lastIndexOf(after)
        // 我方在循环里至少要走两步（历史上已有一步 + 现在这一步）才谈得上「长捉」
        if (idx < 0 || idx + 2 >= hist.size) return false

        // 对手在循环里每一步都在将军 → 长将方是对手，我方来回应将不是长捉
        var oppMoves = 0
        var oppChecks = 0
        var ko = 1
        while (idx + ko < hist.size) {
            val po = try { Position(hist[idx + ko]) } catch (t: Throwable) { return false }
            oppMoves++
            if (try { po.inCheck(mine) } catch (t: Throwable) { false }) oppChecks++
            ko += 2
        }
        if (oppMoves > 0 && oppChecks == oppMoves) return false

        val common = HashSet<Int>()
        for (sq in newChaseTargets(pos, p2, mine)) common.add(Pc.type(p2.b[sq]))
        if (common.isEmpty()) return false
        var mineN = 1
        var k = 2
        while (idx + k < hist.size) {
            val before = try { Position(hist[idx + k - 1]) } catch (t: Throwable) { return false }
            val afterPos = try { Position(hist[idx + k]) } catch (t: Throwable) { return false }
            val types = HashSet<Int>()
            for (sq in newChaseTargets(before, afterPos, mine)) types.add(Pc.type(afterPos.b[sq]))
            common.retainAll(types)
            if (common.isEmpty()) return false
            mineN++
            k += 2
        }
        return mineN >= 2 && common.isNotEmpty()
    }
}
