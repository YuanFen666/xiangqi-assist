package xq.vision.jj

import xq.Notation
import xq.Pc
import xq.Position
import xq.START_FEN

/**
 * tryAdvance 的结果（对应 tracker.js tryAdvance 返回的 info 对象 / fail 对象）。
 * 失败时 fail=true，move=0，只有 diff/candidates 有效。
 */
class AdvanceResult(
    val move: Int = 0,
    val ucci: String = "",
    val chinese: String = "",
    val captured: Int = 0,
    val from: Int = 0,
    val to: Int = 0,
    val diff: Int = 0,
    val sigDiff: Int = 0,
    val noiseDiff: Int = 0,
    val candidates: Int = 0,
    val side: Int = 0,
    val fen: String = "",
    val fail: Boolean = false
)

/**
 * 走法追踪器 —— 逐行移植自 vendor/jjcheat/src/vision/tracker.js（MoveTracker）。
 *
 * 与 JS 版的差异只有编码：
 *  - JS 的 Position 黑子是 8..14；xq.Position 黑子是 9..15。boardToGrid 用 Pc.side 判断颜色。
 *  - JS tracker.fen 是 getter（读 pos.getFen()）；Kotlin 用 var fen，在 pos 变化处同步刷新。
 *  - JS 的 genLegalMoves / makeMove / unmakeMove → xq 的 generateLegal / doMove / undoMove。
 *  - JS 的 mvToUcci / mvToChinese → Notation.ucci / Notation.move。
 */
class JjTracker(fen: String? = null) {

    var pos: Position = Position(fen ?: START_FEN)
    var fen: String = pos.toFen()
    var lastGrid: IntArray? = boardToGrid(pos.b)
    var lastMove: AdvanceResult? = null
    val moveList: MutableList<AdvanceResult> = ArrayList()
    var stableFrames: Int = 0
    var pendingMove: Int = 0
    var pendingCount: Int = 0
    var confirmFrames: Int = 3

    /** 对应 JS 里直接调 tracker.pos.setFen(fen)：重置局面并同步 fen 缓存（@JvmName 避开 var fen 的 setter） */
    @JvmName("applyFen")
    fun setFen(f: String) {
        pos.fromFen(f)
        fen = pos.toFen()
    }

    fun reset(fenStr: String?) {
        pos = Position(fenStr ?: START_FEN)
        fen = pos.toFen()
        lastGrid = boardToGrid(pos.b)
        lastMove = null
        moveList.clear()
        stableFrames = 0
        pendingMove = 0
        pendingCount = 0
    }

    /** 当前局面三分类（引擎视角，用于显示） */
    fun currentGrid(): IntArray = boardToGrid(pos.b)

    /**
     * 用识别到的三分类画面推断是否发生了走法。
     * 返回 null 表示局面没变 / 还在连续帧确认中；返回 fail=true 表示有变化但没有合法走法匹配。
     */
    fun tryAdvance(grid: IntArray, maxDiff: Int = 3): AdvanceResult? {
        val tol = maxDiff
        val cur = boardToGrid(pos.b)

        // ---- 第一步：把差异按结构分类 ----
        val emptied = ArrayList<Int>()   // 原来有子，现在空了
        val filled = ArrayList<Int>()    // 原来空，现在有子
        val changed = ArrayList<Int>()   // 原来有子，现在还有子但颜色变了（吃子）

        for (sq in 0..89) {
            val a = cur[sq]
            val b = grid[sq]
            if (a == b) continue
            if (a == 0) filled.add(sq)
            else if (b == 0) emptied.add(sq)
            else changed.add(sq)
        }

        val totalDiff = emptied.size + filled.size + changed.size

        // 没有任何「棋子移动」的结构 → 判定为识别噪声，局面没变
        if (emptied.isEmpty() && filled.isEmpty() && changed.isEmpty()) {
            stableFrames++
            return null
        }

        // 纯噪声：变化格数很少且不成对，直接当没走
        if (totalDiff <= tol && !(emptied.size >= 1 && filled.size >= 1)) {
            stableFrames++
            return null
        }

        // ---- 第二步：枚举全部合法走法，严格区分「签名格」与「噪声格」----
        val moveBuf = IntArray(192)
        val moveN = pos.generateLegal(moveBuf)
        var best = 0
        var bestScore = 1e9
        var bestDiff = 999
        var bestSig = 999
        var bestNoise = 999
        var bestCount = 0

        for (i in 0 until moveN) {
            val m = moveBuf[i]
            val from = m shr 8
            val to = m and 255
            val cap = pos.doMove(m)
            val g2 = boardToGrid(pos.b)
            pos.undoMove(m, cap)

            var sig = 0
            var noise = 0
            for (sq in 0..89) {
                if (g2[sq] == grid[sq]) continue
                if (sq == from || sq == to) sig++ else noise++
            }

            // 硬门槛：签名格最多错 1 个，其他噪声格最多 4 个
            if (sig > 1 || noise > 4) continue

            val score = (sig * 10 + noise).toDouble()
            if (score < bestScore) {
                bestScore = score
                best = m
                bestDiff = sig + noise
                bestSig = sig
                bestNoise = noise
                bestCount = 1
            } else if (score == bestScore) {
                bestCount++
            }
        }

        if (best == 0) {
            pendingMove = 0
            pendingCount = 0
            return AdvanceResult(move = 0, diff = totalDiff, candidates = 0, fail = true)
        }

        // ---- 连续帧确认：过滤掉只闪一帧的识别噪声 ----
        if (pendingMove == best) {
            pendingCount++
        } else {
            pendingMove = best
            pendingCount = 1
        }
        if (pendingCount < confirmFrames) {
            return null   // 还没确认，本帧先不落子
        }

        pendingMove = 0
        pendingCount = 0

        // ---- 第三步：落子 ----
        val from = best shr 8
        val to = best and 255
        val captured = pos.b[to]
        // 需要在走子前的棋盘上生成记谱
        val chinese = Notation.move(pos, best)

        pos.doMove(best)
        lastGrid = grid.copyOf()
        stableFrames = 0
        fen = pos.toFen()

        val info = AdvanceResult(
            move = best,
            ucci = Notation.ucci(best),
            chinese = chinese,
            captured = captured,
            from = from,
            to = to,
            diff = bestDiff,
            sigDiff = bestSig,
            noiseDiff = bestNoise,
            candidates = bestCount,
            side = pos.side xor 1,
            fen = fen
        )
        lastMove = info
        moveList.add(info)
        return info
    }

    /** 引擎给出的建议走法 → 中文（对应 tracker.js describe） */
    fun describe(boardSnapshot: IntArray, ucci: String, side: Int): String {
        val m = try {
            Notation.parseUcci(Position(), ucci)
        } catch (_: Exception) {
            return ucci
        }
        val p = Position()
        System.arraycopy(boardSnapshot, 0, p.b, 0, 90)
        p.side = side
        return Notation.move(p, m)
    }

    /** 开局 32 个棋子位置 → 兵种编码（JS 编码：红 1..7 黑 8..14），用于采集模板 */
    fun startPieceMap(): IntArray = JjCodes.xqToJs(Position(START_FEN).b)

    companion object {
        /** 棋盘 → 三分类（0 空 / 1 红 / 2 黑）；xq.Position 黑子 9..15，用 Pc.side 判色 */
        fun boardToGrid(board: IntArray): IntArray {
            val g = IntArray(90)
            for (sq in 0..89) {
                val p = board[sq]
                if (p == 0) g[sq] = 0
                else g[sq] = if (Pc.side(p) == Pc.RED) 1 else 2
            }
            return g
        }
    }
}
