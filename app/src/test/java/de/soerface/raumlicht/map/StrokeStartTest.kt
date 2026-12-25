package de.soerface.raumlicht.map

import de.soerface.raumlicht.map.StrokeStart.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

class StrokeStartTest {
    private val slop = 8f

    @Test
    fun secondFingerBeforeTheDelayIsAPinchAndNeverPaints() {
        // the first finger of a pinch, still alone and still: wait
        assertEquals(Decision.WAIT, StrokeStart.decide(1, 0f, slop, 0))
        assertEquals(Decision.WAIT, StrokeStart.decide(1, 3f, slop, 40))
        // the second finger lands 60 ms later
        assertEquals(Decision.PINCH, StrokeStart.decide(2, 3f, slop, 60))
        // even if the first one had already moved a little
        assertEquals(Decision.PINCH, StrokeStart.decide(2, 20f, slop, 10))
    }

    @Test
    fun oneFingerPaintsOnceItMovesOrStays() {
        assertEquals(Decision.PAINT, StrokeStart.decide(1, slop + 1f, slop, 10))
        assertEquals(Decision.PAINT, StrokeStart.decide(1, 0f, slop, StrokeStart.DELAY_MILLIS))
        assertEquals(Decision.WAIT, StrokeStart.decide(1, slop, slop, StrokeStart.DELAY_MILLIS - 1))
    }

    @Test
    fun quickTapStillPaintsADot() {
        assertEquals(Decision.TAP, StrokeStart.decide(0, 0f, slop, 50))
    }
}
