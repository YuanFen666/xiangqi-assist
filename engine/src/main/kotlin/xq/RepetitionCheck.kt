package xq

import kotlin.system.exitProcess

/**
 * 长将/长捉判定的离线回归（不依赖测试框架，JVM 直接跑）：
 *   java -cp engine/build/classes/kotlin/main;<kotlin-stdlib.jar> xq.RepetitionCheck
 *
 * 负例取自 2026-12-19 15:02:56 / 15:03:48 两次真机误判（日志见 docs/HANDOVER.md）。
 */
object RepetitionCheck {
    private var failed = 0

    private fun key(p: Position) = p.toFen().substringBefore(' ')
    private fun move(p: Position, ucci: String) = Notation.parseUcci(p, ucci)
    private fun check(name: String, actual: Boolean, expected: Boolean) {
        val ok = actual == expected
        if (!ok) failed++
        println((if (ok) "PASS " else "FAIL ") + name + "：实际=" + actual + " 期望=" + expected)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        // 1) 真长捉：红车追黑马，马 a6→c5→a6，红车 a4→c4→a4，每步都新产生对马的合法吃子威胁，黑两步都不将军
        run {
            val p = Position("5k3/9/9/n8/9/8R/9/9/9/3K5 w - - 0 1")
            val hist = ArrayList<String>()
            p.doMove(move(p, "i4a4")); Repetition.note(hist, key(p))
            p.doMove(move(p, "a6c5")); Repetition.note(hist, key(p))
            p.doMove(move(p, "a4c4")); Repetition.note(hist, key(p))
            p.doMove(move(p, "c5a6")); Repetition.note(hist, key(p))
            val cand = move(p, "c4a4")
            check("真长捉-红车连续追黑马", Repetition.wouldPerpetualChase(p, cand, Pc.RED, hist), true)
            check("追马过程不将军", Repetition.wouldPerpetualCheck(p, cand, Pc.RED, hist), false)
        }

        // 2) 15:02:56 第一次误判：红车 d7 原本就瞄着黑士 d0（走前走后都是同一个静态威胁），炮八平七 b2c2 没制造新威胁
        run {
            val p = Position("3ak1b2/4a4/4b4/p7p/2n1P4/P2R4P/1r7/1C2B4/4A4/3K1AB2 w - - 0 1")
            val cand = move(p, "b2c2")
            val p2 = p.clone(); p2.doMove(cand)
            val after = key(p2); val before = key(p)
            // 旧算法只看「我方走完的局面里有没有静态攻击」，这个历史足以让它误报
            val hist = arrayListOf(after, before, before)
            check("静态攻击不算新捉子-b2c2", Repetition.wouldPerpetualChase(p, cand, Pc.RED, hist), false)
        }

        // 3) 15:03:48 第二次误判（直接送相）：黑车 b9 将军，红帅六进一 d0d1 是应将；红车 d7 原本就瞄着黑士 d0
        run {
            val p = Position("3ak1b2/4a4/4b4/p7p/2n1P4/P7P/9/C2RB4/4A4/1r1K1AB2 w - - 0 1")
            check("前提-红方正被黑车将军", p.inCheck(Pc.RED), true)
            val cand = move(p, "d0d1")
            val p2 = p.clone(); p2.doMove(cand)
            val after = key(p2); val before = key(p)
            val hist = arrayListOf(after, before, before)
            check("应将不算追捉-d0d1", Repetition.wouldPerpetualChase(p, cand, Pc.RED, hist), false)
        }

        // 4) 真长将保持原样：红车 e2 将→黑将 e0d0→红车 e2d2 将→黑将 d0e0→红车 d2e2 再将（回到第一个局面）
        run {
            val p = Position("4k4/9/4R4/9/9/9/9/9/9/4K4 b - - 0 1")
            val hist = ArrayList<String>()
            Repetition.note(hist, key(p))
            // 注意本引擎 UCCI 坐标 rank = 9 - 行号：黑将 e0 格叫 e9，红车 e2 格叫 e7
            p.doMove(move(p, "e9d9")); Repetition.note(hist, key(p))
            p.doMove(move(p, "e7d7")); Repetition.note(hist, key(p))
            p.doMove(move(p, "d9e9")); Repetition.note(hist, key(p))
            val cand = move(p, "d7e7")
            check("真长将-红车连续将军", Repetition.wouldPerpetualCheck(p, cand, Pc.RED, hist), true)
            check("长将步不按长捉算", Repetition.wouldPerpetualChase(p, cand, Pc.RED, hist), false)
        }

        println(if (failed == 0) "REPETITION ALL PASS" else "REPETITION FAILED=$failed")
        if (failed != 0) exitProcess(1)
    }
}
