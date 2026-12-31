package xq

import kotlin.math.abs

/**
 * 杀棋步数的语义与「已证明」判据。全工程只此一处，显示层、判停、缓存、安全审查都调用它。
 *
 * ## UCI「score mate N」是什么
 * Stockfish / Pikafish 的 UCI 输出 `score mate N`，N 是**走子方还差 N 步将死对方**
 * （1 步 = 走子方的一着，对方必须应一着；也就是 2N-1 个 ply）。
 * 依据：Stockfish `src/uci.cpp` 的 `UCI::value()`：
 *   `if (v >= VALUE_MATE_IN_MAX_PLY) return "mate " + to_string((VALUE_MATE - v + 1) / 2);`
 * 内部 mate 分以 ply 计（`mate_in(ply) = VALUE_MATE - ply`），所以：
 *   mate 1 = 1 ply（立刻将死）；mate 2 = 3 ply；mate 3 = 5 ply；…… mate N = 2N-1 ply。
 * 双方向各走一着后（2 ply），N 应减 1：N → N-1。
 *
 * ## 为什么浅层 mate N 不能信
 * 置换表（TT）里存着以前深搜得到的 mate 分，浅层重新搜到同一局面时引擎会立刻从 TT
 * 取回它，并在 `info depth 1 ... score mate 15` 里原样报出来。0.3.82 真机日志里
 * `引擎意见 杀15 d1 用时8ms`、`杀7 d2 用时11ms` 全是这种：8ms 不可能证明 15 步杀。
 * 这类值随 TT 命中与搜索层数上下跳（15→16→9→8→…→4→12），不能拿来判停、不能显示步数、
 * 不能写缓存、不能当弃子证据。
 *
 * ## 判据
 * 一个 mate N 只有在搜索至少到达 `2|N|-1` 层（整条杀棋线都在视野内）时才算被证明。
 * 这只用引擎自己报的 depth 与 mate，不依赖任何引擎内部状态，可在 JVM 上直接单测。
 */
object MateSteps {
    /** UCI mate N → 证明它需要的最少搜索层数（ply）。N<=0 返回 0。 */
    fun proofDepth(moves: Int): Int = if (moves == 0) 0 else 2 * abs(moves) - 1

    /** 这一步 mate 结论是否被 depth 层搜索证明。null / 0 一律不算。 */
    fun proven(moves: Int?, depth: Int): Boolean = moves != null && moves != 0 && depth >= proofDepth(moves)

    /** 已证明的 mate 原样返回，否则返回 null（调用方按「没有步数信息」处理，不要显示步数）。 */
    fun provenMate(moves: Int?, depth: Int): Int? = moves?.takeIf { proven(it, depth) }

    /** UCI mate N → 杀棋线还剩多少 ply（N 步杀 = 2N-1 ply）。 */
    fun plies(moves: Int): Int = if (moves == 0) 0 else 2 * abs(moves) - 1

    /**
     * 双方各走一着（2 ply）之后，同一个杀棋的剩余步数：N → N-1（最小到 1，表示下一步就将死）。
     * 只用于测试和日志核对：走子方视角的 mate N 在对手应招后（轮到对手）是 -(N-1)，
     * 对手应完、再轮到走子方时又是 +(N-1)。N=1 时对方已经无路可走，不会再有下一手。
     */
    fun afterFullMove(moves: Int): Int = if (moves > 0) moves - 1 else moves + 1
}
