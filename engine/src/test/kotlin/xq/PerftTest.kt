package xq

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PerftTest {

    private fun perft(pos: Position, depth: Int): Long {
        if (depth == 0) return 1
        val moves = IntArray(192)
        val n = pos.generateLegal(moves)
        if (depth == 1) return n.toLong()
        var total = 0L
        for (i in 0 until n) {
            val m = moves[i]
            val c = pos.doMove(m)
            total += perft(pos, depth - 1)
            pos.undoMove(m, c)
        }
        return total
    }

    @Test
    fun perftStartPosition() {
        val pos = Position()
        assertEquals(44L, perft(pos, 1), "深度1")
        assertEquals(1920L, perft(pos, 2), "深度2")
        assertEquals(79666L, perft(pos, 3), "深度3")
        assertEquals(3290240L, perft(pos, 4), "深度4")
    }

    @Test
    fun fenRoundTrip() {
        val pos = Position()
        assertEquals(START_FEN, pos.toFen())
    }

    @Test
    fun chineseNotation() {
        val pos = Position()
        // 红炮 h2 -> e2 应为「炮二平五」
        val m = Notation.parseUcci(pos, "h2e2")
        assertEquals("炮二平五", Notation.move(pos, m))
        // 黑马 b9 -> c7 应为「马2进3」
        val mv = Notation.parseUcci(pos, "b9c7")
        assertEquals("马2进3", Notation.move(pos, mv))
    }

    @Test
    fun engineTakesFreePiece() {
        // 黑马在 e9 无人保护，红车 e5 应直接吃掉
        val pos = Position("3k5/4n4/9/9/4R4/9/9/9/9/4K5 w - - 0 1")
        val res = Engine(pos).think(maxDepth = 6, timeMs = 1500)
        val m = res.move
        assertEquals(4 * 9 + 4, m shr 8, "起子格应是 e5")
        assertEquals(1 * 9 + 4, m and 255, "落子格应是 e9（吃马）")
        assertTrue(res.score > 300, "吃完白赚一马，分数应该明显为正: ${res.score}")
    }

    @Test
    fun engineAlwaysLegal() {
        val rnd = Random(7)
        val pos = Position()
        val engine = Engine(pos, ttBits = 16)
        var plies = 0
        while (plies < 120) {
            val legal = IntArray(192)
            val n = pos.generateLegal(legal)
            if (n == 0) break
            val res = engine.think(maxDepth = 4, timeMs = 120)
            var ok = false
            for (i in 0 until n) if (legal[i] == res.move) { ok = true; break }
            assertTrue(ok, "引擎给出了非法着法 ${Notation.ucci(res.move)}，FEN=" + pos.toFen())
            pos.doMove(res.move)
            plies++
            if (rnd.nextInt(10) == 0) pos.recomputeHash()
        }
        System.out.println("随机对局 $plies 回合全部合法")
    }

    @Test
    fun hintHasReasons() {
        val pos = Position()
        val res = Engine(pos).think(maxDepth = 5, timeMs = 800)
        val h = Reason.explain(pos, res)
        println("建议: ${h.chinese} (${h.ucci})  评分: ${h.scoreText}")
        h.reasons.forEach { println("  - $it") }
        println("  主变: ${h.pvChinese.joinToString(" ")}")
        assertTrue(h.reasons.isNotEmpty(), "必须给出理由")
        assertTrue(h.chinese.isNotBlank(), "必须给出中文着法")
    }
}
