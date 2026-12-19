package xq

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EvalTextTest {

    @Test
    fun normalScoreIsClampedTo9999() {
        assertEquals(9999, EvalText.normalizeScore(10005, null))
        assertEquals(-9999, EvalText.normalizeScore(-10005, null))
        assertEquals(340, EvalText.normalizeScore(340, null))
        assertEquals(0, EvalText.normalizeScore(0, 0))
        assertEquals("红优9999分", EvalText.advantageText(12345))
        assertEquals("黑优9999分", EvalText.advantageText(-12345))
        assertEquals("均势", EvalText.advantageText(0))
    }

    @Test
    fun mateIsAlwaysTopScoreAndKeepsSteps() {
        assertEquals(9999, EvalText.normalizeScore(0, 1))
        assertEquals(9999, EvalText.normalizeScore(30000, 1))
        assertEquals(-9999, EvalText.normalizeScore(-12, -3))
        assertEquals(-9999, EvalText.normalizeScore(0, -8))
        assertEquals("红优9999分·1步杀", EvalText.scoreLabel(0, 1))
        assertEquals("黑优9999分·3步杀", EvalText.scoreLabel(-30000, -3))
        assertEquals("红优340分", EvalText.scoreLabel(340, null))
    }

    @Test
    fun panelLineShowsScoreForMateAndNormal() {
        assertEquals("黑优9999分·1步杀　d22Pikafish", EvalText.panelLine(0, -1, 22, "Pikafish"))
        assertEquals("红优9999分·3步杀　d20算分", EvalText.panelLine(0, 3, 20, "算分"))
        assertEquals("红优31分　d18算分", EvalText.panelLine(31, null, 18, "算分"))
        assertEquals("黑优9999分", EvalText.panelLine(-29997, null, 0, ""))
    }

    @Test
    fun selfEngineMateScoreIsConvertedForDisplay() {
        // 自研引擎杀棋原始分 = ±(30000-ply)，显示时换成 ±9999 + 步数
        assertEquals("红优9999分·3步杀", Reason.scoreText(Engine.MATE - 5))
        assertEquals("黑优9999分·2步杀", Reason.scoreText(-(Engine.MATE - 3)))
        val normal = Reason.scoreText(10005)
        assertTrue(normal.startsWith("红方胜势"), normal)
        assertFalse(normal.contains("10005"), normal)
    }

    @Test
    fun explainMateTextIncludesTopScore() {
        val win = UciEngine.Info("h2e2", null, 2, 20, listOf("h2e2"), 100)
        assertEquals("我方领先 9999 分（2 步内绝杀）", Explain.scoreText(win))
        val lose = UciEngine.Info("h2e2", null, -1, 20, listOf("h2e2"), 100)
        assertEquals("我方落后 9999 分（对方 1 步内绝杀）", Explain.scoreText(lose))
    }
}
