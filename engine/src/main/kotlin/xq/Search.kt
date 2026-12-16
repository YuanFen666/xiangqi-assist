package xq

import kotlin.math.abs

/**
 * Negamax + Alpha-Beta，带：置换表 / 杀手走法 / 历史启发 / 空着裁剪 /
 * 静态搜索（吃子展开）/ 将军延伸 / 迭代加深。
 */
class Engine(private val pos: Position, ttBits: Int = 18) {

    companion object {
        const val MATE = 30000
        const val INF = 32000
        const val MAX_PLY = 80
    }

    data class Result(
        val move: Int,
        val score: Int,          // 走子方视角（正 = 走子方好）
        val depth: Int,
        val nodes: Long,
        val timeMs: Long,
        val pv: IntArray
    ) {
        val nps: Long get() = if (timeMs <= 0) nodes * 1000 else nodes * 1000 / timeMs
        val isMate: Boolean get() = abs(score) > MATE - 1000
        val mateInMoves: Int get() = if (!isMate) 0 else ((MATE - abs(score)) + 1) / 2
        /** 红方视角分数 */
        fun redScore(sideToMove: Int): Int = if (sideToMove == Pc.RED) score else -score
    }

    private val mask = (1 shl ttBits) - 1
    private val ttKeys = LongArray(mask + 1)
    private val ttMoves = IntArray(mask + 1)
    private val ttScores = IntArray(mask + 1)
    private val ttDepths = ByteArray(mask + 1)
    private val ttFlags = ByteArray(mask + 1) // 0 空 / 1 精确 / 2 下界 / 3 上界

    private val pvLen = IntArray(MAX_PLY)
    private val pvTab = Array(MAX_PLY) { IntArray(MAX_PLY) }
    private val killers = Array(MAX_PLY) { IntArray(2) }
    private val history = Array(2) { IntArray(23040) }

    var debug = false

    private var nodes = 0L
    private var startTime = 0L
    private var timeLimit = 0L
    private var timeUp = false

    fun think(maxDepth: Int = 64, timeMs: Long = 2000): Result {
        startTime = System.currentTimeMillis()
        timeLimit = timeMs
        timeUp = false
        nodes = 0
        java.util.Arrays.fill(ttFlags, 0)
        for (k in killers) { k[0] = 0; k[1] = 0 }
        for (h in history) java.util.Arrays.fill(h, 0)

        var bestMove = 0
        var bestScore = 0
        var bestPv = IntArray(0)
        var doneDepth = 0

        for (d in 1..maxDepth) {
            val s = alphaBeta(d, -INF, INF, 0, true)
            if (timeUp) break
            bestScore = s
            doneDepth = d
            if (pvLen[0] > 0) {
                bestMove = pvTab[0][0]
                bestPv = pvTab[0].copyOf(pvLen[0])
            }
            if (abs(s) > MATE - 1000) break
            if (System.currentTimeMillis() - startTime > timeLimit * 6 / 10) break
        }

        if (bestMove != 0) {
            val rebuilt = pvFromTt(bestMove, 12)
            if (rebuilt.size >= bestPv.size || bestPv.isEmpty()) bestPv = rebuilt
        }

        if (bestMove == 0) {
            val buf = IntArray(192)
            val n = pos.generateLegal(buf)
            if (n > 0) bestMove = buf[0]
            bestPv = if (n > 0) intArrayOf(bestMove) else IntArray(0)
        }

        val elapsed = System.currentTimeMillis() - startTime
        return Result(bestMove, bestScore, doneDepth, nodes, elapsed, bestPv)
    }

    private fun idx(k: Long): Int = ((k xor (k ushr 32)).toInt()) and mask

    private fun alphaBeta(depth0: Int, alpha0: Int, beta: Int, ply: Int, canNull: Boolean): Int {
        if ((++nodes and 511L) == 0L && System.currentTimeMillis() - startTime > timeLimit) timeUp = true
        if (timeUp) return 0
        pvLen[ply] = 0
        if (ply > 0 && pos.isRepetition()) {
            // 中国象棋规则：**长将判负**，不是和棋。原来这里无条件 return 0，
            // 后果是自研引擎领先时只要「一直将军」比别的分支分高就一路将下去
            // （0 分比更差的分支好），把必胜走成犯规负。
            //
            // 判据：重复局面出现时如果轮到走的一方正被将军，说明「刚走完的那一方」是在将军，
            // 也就是将军方在长将 —— 判负的是将军方，从走子方视角看是赢。
            // 反过来，走子方被将军时它该做的是「逃」，逃回同一个局面就意味着它赢。
            return if (pos.inCheck(pos.side)) MATE - ply else 0
        }
        if (ply >= MAX_PLY - 4) return Eval.eval(pos)

        val inChk = pos.inCheck(pos.side)
        var depth = depth0
        if (inChk) depth++

        if (depth <= 0) return quiesce(alpha0, beta, ply)

        var alpha = alpha0
        val key = pos.hash
        val ti = idx(key)
        var hashMove = 0
        if (ttFlags[ti] != 0.toByte() && ttKeys[ti] == key) {
            hashMove = ttMoves[ti]
            if (ttDepths[ti].toInt() >= depth) {
                val raw = ttScores[ti]
                val s = when {
                    raw > MATE - 500 -> raw - ply
                    raw < -MATE + 500 -> raw + ply
                    else -> raw
                }
                when (ttFlags[ti].toInt()) {
                    1 -> return s
                    2 -> if (s >= beta) return s
                    3 -> if (s <= alpha) return s
                }
            }
        }

        // 空着裁剪
        if (canNull && !inChk && depth >= 3 && abs(beta) < MATE - 500 && pos.hasNonPawn(pos.side)) {
            pos.doNull()
            val s = -alphaBeta(depth - 3, -beta, -beta + 1, ply + 1, false)
            pos.undoNull()
            if (!timeUp && s >= beta) return beta
        }

        val moves = IntArray(192)
        val n = pos.generateLegal(moves)
        if (n == 0) {
            if (debug) println("  [MATE] ply=$ply depth=$depth fen=" + pos.toFen())
            return -MATE + ply // 将死或困毙，都是输
        }

        val scores = IntArray(n)
        for (i in 0 until n) {
            val m = moves[i]
            scores[i] = if (m == hashMove) {
                1 shl 22
            } else {
                val victim = pos.b[m and 255]
                if (victim != 0) {
                    val att = pos.b[m shr 8]
                    (1 shl 21) + Eval.VAL[Pc.type(victim)] * 16 - Eval.VAL[Pc.type(att)]
                } else if (m == killers[ply][0]) {
                    1 shl 20
                } else if (m == killers[ply][1]) {
                    (1 shl 20) - 1024
                } else {
                    history[pos.side][m]
                }
            }
        }

        val mover = pos.side
        var best = -INF
        var bestMove = 0

        for (i in 0 until n) {
            var bi = i
            for (j in i + 1 until n) if (scores[j] > scores[bi]) bi = j
            if (bi != i) {
                val tm = moves[i]; moves[i] = moves[bi]; moves[bi] = tm
                val ts = scores[i]; scores[i] = scores[bi]; scores[bi] = ts
            }
            val m = moves[i]
            val cap = pos.doMove(m)
            val s = -alphaBeta(depth - 1, -beta, -alpha, ply + 1, true)
            pos.undoMove(m, cap)
            if (timeUp) return 0

            if (s > best) {
                best = s
                bestMove = m
                if (s > alpha) {
                    alpha = s
                    pvTab[ply][0] = m
                    val childLen = pvLen[ply + 1]
                    if (childLen > 0) System.arraycopy(pvTab[ply + 1], 0, pvTab[ply], 1, childLen)
                    pvLen[ply] = childLen + 1
                    if (alpha >= beta) {
                        if (pos.b[m and 255] == 0) {
                            if (killers[ply][0] != m) {
                                killers[ply][1] = killers[ply][0]
                                killers[ply][0] = m
                            }
                            history[mover][m] += depth * depth
                        }
                        break
                    }
                }
            }
        }

        val flag = when {
            best <= alpha0 -> 3
            best >= beta -> 2
            else -> 1
        }
        ttKeys[ti] = key
        ttMoves[ti] = bestMove
        ttScores[ti] = best
        ttDepths[ti] = depth.toByte()
        ttFlags[ti] = flag.toByte()
        return best
    }

    /** 调试用：逐个根着法打分（不排序、不剪枝） */
    fun rootAll(depth: Int): List<Pair<Int, Int>> {
        startTime = System.currentTimeMillis()
        timeLimit = 100000
        timeUp = false
        nodes = 0
        java.util.Arrays.fill(ttFlags, 0)
        val moves = IntArray(192)
        val n = pos.generateLegal(moves)
        val out = ArrayList<Pair<Int, Int>>(n)
        for (i in 0 until n) {
            val m = moves[i]
            val cap = pos.doMove(m)
            val s = -alphaBeta(depth - 1, -INF, INF, 1, true)
            pos.undoMove(m, cap)
            out.add(m to s)
        }
        return out
    }

    /** 顺置换表把主变走一遍，边校验边拼接（避免 pvTab 在中途剪枝后残留脏着法） */
    private fun pvFromTt(first: Int, maxLen: Int): IntArray {
        val out = IntArray(maxLen)
        val undos = IntArray(maxLen)
        val caps = IntArray(maxLen)
        var len = 0
        var m = first
        val legal = IntArray(192)
        while (m != 0 && len < maxLen) {
            val n = pos.generateLegal(legal)
            var ok = false
            for (i in 0 until n) if (legal[i] == m) { ok = true; break }
            if (!ok) break
            out[len] = m
            caps[len] = pos.doMove(m)
            undos[len] = m
            len++
            val ti = idx(pos.hash)
            m = if (ttFlags[ti] != 0.toByte() && ttKeys[ti] == pos.hash) ttMoves[ti] else 0
        }
        for (i in len - 1 downTo 0) pos.undoMove(undos[i], caps[i])
        return out.copyOf(len)
    }

    private fun quiesce(alpha0: Int, beta: Int, ply: Int): Int {
        if ((++nodes and 511L) == 0L && System.currentTimeMillis() - startTime > timeLimit) timeUp = true
        if (timeUp) return 0
        pvLen[ply] = 0
        val stand = Eval.eval(pos)
        if (ply >= MAX_PLY - 6) return stand

        var alpha = alpha0
        if (stand >= beta) return stand
        if (stand > alpha) alpha = stand

        val buf = IntArray(192)
        val n = pos.generateMoves(buf)
        val caps = IntArray(n)
        val sc = IntArray(n)
        var cnt = 0
        for (i in 0 until n) {
            val m = buf[i]
            val v = pos.b[m and 255]
            if (v == 0) continue
            val a = pos.b[m shr 8]
            caps[cnt] = m
            sc[cnt] = Eval.VAL[Pc.type(v)] * 16 - Eval.VAL[Pc.type(a)]
            cnt++
        }

        for (i in 0 until cnt) {
            var bi = i
            for (j in i + 1 until cnt) if (sc[j] > sc[bi]) bi = j
            if (bi != i) {
                val tm = caps[i]; caps[i] = caps[bi]; caps[bi] = tm
                val ts = sc[i]; sc[i] = sc[bi]; sc[bi] = ts
            }
            val m = caps[i]
            val victim = pos.b[m and 255]
            // delta 裁剪
            if (stand + Eval.VAL[Pc.type(victim)] + 200 < alpha) continue
            val cap = pos.doMove(m)
            if (pos.inCheck(1 - pos.side)) {
                pos.undoMove(m, cap)
                continue
            }
            val s = -quiesce(-beta, -alpha, ply + 1)
            pos.undoMove(m, cap)
            if (timeUp) return 0
            if (s >= beta) return s
            if (s > alpha) alpha = s
        }
        return alpha
    }
}
