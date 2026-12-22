package xq

/**
 * 轻量开局库：只收常见开局前 5–6 回合的主流走法，按「盘面（含走子方）」精确命中。
 *
 * 为什么不用「残局/开局识别提示」：那只是给建议文字，自动下棋仍要等引擎。
 * 这里记录的是可验证合法性的完整着法序列，命中后直接省掉一次搜索。
 * 对手只要走出库外着法就自然不命中，退回引擎，不会把棋走死。
 */
object OpeningBook {
    data class Line(val name: String, val ucci: List<String>)
    data class Hit(val move: Int, val ucci: String, val line: String, val ply: Int, val totalPlies: Int)

    // 红方在奇数手（0,2,4…），黑方在偶数手（1,3,5…）。每条线都从初始局面开始。
    val lines: List<Line> = listOf(
        Line(
            "中炮对屏风马·五七炮",
            listOf("h2e2", "h9g7", "h0g2", "i9h9", "i0h0", "b9c7", "c3c4", "g6g5", "g3g4", "c6c5")
        ),
        Line(
            "中炮对顺炮直车",
            listOf("h2e2", "h7e7", "h0g2", "h9g7", "i0h0", "i9h9", "c3c4", "c6c5", "b0c2", "b9c7")
        ),
        Line(
            "中炮对反宫马",
            listOf("h2e2", "b9c7", "h0g2", "g6g5", "i0h0", "a9b9", "c3c4", "h9g7", "g3g4", "i9h9")
        ),
        Line(
            "中炮对屏风马·三兵",
            listOf("h2e2", "h9g7", "h0g2", "g6g5", "i0h0", "b9c7", "g3g4", "c6c5", "c3c4", "i9h9")
        ),
        Line(
            "左中炮对屏风马",
            listOf("b2e2", "h9g7", "h0g2", "i9h9", "i0h0", "b9c7", "c3c4", "g6g5")
        ),
        Line(
            "仙人指路对卒底炮",
            listOf("g3g4", "g6g5", "h0g2", "h9g7", "c3c4", "b9c7", "i0h0", "i9h9")
        ),
        Line(
            "仙人指路转中炮",
            listOf("g3g4", "g6g5", "b2e2", "h9g7", "b0c2", "b9c7", "h0g2", "i9h9")
        ),
        Line(
            "兵七进一",
            listOf("c3c4", "h9g7", "h0g2", "i9h9", "i0h0", "b9c7", "g3g4", "g6g5")
        ),
        Line(
            "飞相局对屏风马",
            listOf("g0e2", "h9g7", "h0g2", "i9h9", "i0h0", "b9c7", "c3c4", "g6g5", "b0c2", "c6c5")
        ),
        Line(
            "起马局",
            listOf("b0c2", "h9g7", "h0g2", "b9c7", "g3g4", "i9h9", "i0h0", "a9b9", "c3c4", "c6c5")
        ),
        Line(
            "过宫炮",
            listOf("h2d2", "h9g7", "h0g2", "i9h9", "i0h0", "b9c7", "c3c4", "g6g5")
        ),
        Line(
            "中炮直车对屏风马·横车",
            listOf("h2e2", "h9g7", "h0g2", "g6g5", "i0h0", "b9c7", "c3c4", "c6c5", "b0c2", "i9h9")
        )
    )

    private class Node(val hit: Hit, val full: Line)

    private val table: Map<String, Node>

    init {
        val m = LinkedHashMap<String, Node>()
        for (line in lines) {
            val pos = Position(START_FEN)
            val legal = IntArray(128)
            line.ucci.forEachIndexed { i, u ->
                val n = pos.generateLegal(legal)
                val mv = Notation.parseUcci(pos, u)
                require((0 until n).any { legal[it] == mv }) {
                    "开局库着法不合法：${line.name} 第${i + 1}手 $u 盘面=${pos.toFen()}"
                }
                val key = pos.toFen().substringBefore(" - -")
                val hit = Hit(mv, u, line.name, i + 1, line.ucci.size)
                val old = m[key]
                if (old == null) {
                    m[key] = Node(hit, line)
                } else if (old.hit.move != mv) {
                    // 同一盘面不同线给不同着法：保留先写的那条，保证结果稳定可解释。
                    // 新增线时测试会打印此类冲突，方便刻意选择主推变化。
                }
                pos.doMove(mv)
            }
        }
        table = m
    }

    /** 当前盘面是否在库里；命中返回应走的着法、所属开局线、第几手。 */
    fun lookup(pos: Position): Hit? = table[pos.toFen().substringBefore(" - -")]?.hit

    fun lookupFen(fen: String): Hit? = try {
        lookup(Position(fen))
    } catch (_: Throwable) {
        null
    }

    /** 第一手第 0 层（红先）的候选名，供主界面/日志展示，不参与走棋。 */
    fun rootLines(): List<String> = lines.map { "${it.name}（${it.ucci.size} 手）" }

    /** 同盘面冲突统计，只用于离线校验，不在走棋路径上调用。 */
    fun conflicts(): List<String> {
        val out = ArrayList<String>()
        val seen = LinkedHashMap<String, Hit>()
        for (line in lines) {
            val pos = Position(START_FEN)
            line.ucci.forEachIndexed { i, u ->
                val key = pos.toFen().substringBefore(" - -")
                val mv = Notation.parseUcci(pos, u)
                val old = seen[key]
                if (old != null && old.move != mv) {
                    out.add("$key 已有「${old.line}」走${old.ucci}，新线「${line.name}」想走$u")
                } else if (old == null) {
                    seen[key] = Hit(mv, u, line.name, i + 1, line.ucci.size)
                }
                pos.doMove(mv)
            }
        }
        return out
    }
}
