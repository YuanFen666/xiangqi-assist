package xq.vision

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FrameGateTest {

    @Test
    fun 连续两帧相同才算稳定() {
        val g = FrameGate(need = 2)
        assertNull(g.feed("A", 0))
        assertEquals("A", g.feed("A", 100))
    }

    @Test
    fun 动画中间帧会打断连续() {
        val g = FrameGate(need = 2)
        assertNull(g.feed("A", 0))
        assertNull(g.feed("B", 100))   // 动画帧
        assertNull(g.feed("A", 200))   // 回到 A，但计数已重置
        assertEquals("A", g.feed("A", 300))
    }

    @Test
    fun 识别失败直接清零() {
        val g = FrameGate(need = 2)
        g.feed("A", 0)
        assertNull(g.feed(null, 100))
        assertEquals(0, g.stableCount)
        assertNull(g.feed("A", 200))
    }

    @Test
    fun 间隔太久不算连续() {
        val g = FrameGate(need = 2, maxAgeMs = 500)
        assertNull(g.feed("A", 0))
        assertNull(g.feed("A", 1000))
        assertEquals("A", g.feed("A", 1100))
    }

    @Test
    fun 三帧门槛() {
        val g = FrameGate(need = 3)
        assertNull(g.feed("X", 0))
        assertNull(g.feed("X", 50))
        assertEquals("X", g.feed("X", 100))
    }
}
