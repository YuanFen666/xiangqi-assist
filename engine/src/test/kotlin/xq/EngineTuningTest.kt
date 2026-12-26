package xq

import kotlin.test.Test
import kotlin.test.assertEquals

class EngineTuningTest {
    @Test
    fun eightCorePhoneLeavesHeadroomForUiRecognitionAndPonder() {
        val main = EngineTuning.slot(8, 0)
        assertEquals(4, main.threads)
        assertEquals(256, main.hashMb)
        val ponderA = EngineTuning.slot(8, 1)
        val ponderB = EngineTuning.slot(8, 2)
        assertEquals(EngineTuning.Slot(2, 32), ponderA)
        assertEquals(ponderA, ponderB)
        assertEquals(8, main.threads + ponderA.threads + ponderB.threads)
    }

    @Test
    fun smallerCoresKeepConservativeFallback() {
        assertEquals(EngineTuning.Slot(4, 64), EngineTuning.slot(6, 0))
        assertEquals(EngineTuning.Slot(1, 32), EngineTuning.slot(6, 1))
        assertEquals(EngineTuning.Slot(2, 64), EngineTuning.slot(4, 0))
        assertEquals(EngineTuning.Slot(1, 32), EngineTuning.slot(4, 2))
        assertEquals(EngineTuning.Slot(1, 32), EngineTuning.slot(2, 0))
        assertEquals(EngineTuning.Slot(1, 32), EngineTuning.slot(2, 1))
    }
}
