package xq

/**
 * 长将判负（中国象棋规则）。
 *
 * 引擎自己的重复检测要么当和棋（自研引擎 `Search.alphaBeta` 原来无条件 `return 0`）、
 * 要么残局深度不够看不见，所以 app 层在落子前自己再判一次：把局面历史摆出来，
 * 看这一步走完是不是又回到了一个出现过的局面，而且**我方在这个循环里的每一步都在将军**。
 *
 * 另加简化版的长捉：只在我方这步会把局面走回历史里出现过的局面时才启用，
 * 看循环里我方每个局面是否都在攻击对方某个大子（车/马/炮/仕/相）。不细究「被追的子有没有根」，
 * 因为只在「已经形成重复」这个前提下才触发，宁可换一招也不要在真机上被平台判长捉。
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
     * 局面 [pos] 里，[mine] 方是否正在捉对方某个非兵非帅的棋子（有合法吃它的威胁）。
     * 只看静态攻击关系：对方大子/仕相被我方任一子攻击即算。
     */
    fun chases(pos: Position, mine: Int): Boolean {
        val foe = if (mine == Pc.RED) Pc.BLACK else Pc.RED
        for (sq in 0 until 90) {
            val p = pos.b[sq]
            if (p == 0 || Pc.side(p) != foe) continue
            val t = Pc.type(p)
            if (t == Pc.K || t == Pc.P) continue
            try {
                if (pos.attacked(sq, mine)) return true
            } catch (_: Throwable) {
            }
        }
        return false
    }

    /**
     * 走完 [move] 是否会让局面回到历史里出现过的局面，并且循环里我方每一步都在捉对方棋子（长捉）。
     * 将军步交给 [wouldPerpetualCheck]；这里要求走完不给对方将军。
     * 只看历史里「我方走完」的那些局面（偏移偶数）：循环里只要有一处我方没有在捉，就不算我方长捉。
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
        if (idx < 0) return false
        if (!chases(p2, mine)) return false
        var mineN = 1
        var k = 2
        while (idx + k < hist.size) {
            val e = hist[idx + k]
            val p = try { Position(e) } catch (t: Throwable) { return false }
            if (!chases(p, mine)) return false
            mineN++
            k += 2
        }
        return mineN >= 2
    }
}
