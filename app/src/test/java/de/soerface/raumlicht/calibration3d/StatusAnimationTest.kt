package de.soerface.raumlicht.calibration3d

import de.soerface.raumlicht.mapping3d.LedStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusAnimationTest {
    private fun luma(c: Int) = 0.299 * (c shr 16 and 0xFF) + 0.587 * (c shr 8 and 0xFF) + 0.114 * (c and 0xFF)

    @Test
    fun beforeTheFirstViewAllDimWhite() {
        val f = StatusAnimation.frame(5, null, 123)
        for (i in 0 until 5) assertEquals(StatusAnimation.WHITE_DIM, f[i])
    }

    @Test
    fun unseenBlinksRedAtTwoHertz() {
        // on in the first half of every 500 ms period, off in the second
        assertEquals(StatusAnimation.RED, StatusAnimation.color(LedStatus.UNSEEN, 0))
        assertEquals(StatusAnimation.RED, StatusAnimation.color(LedStatus.UNSEEN, 249))
        assertEquals(0, StatusAnimation.color(LedStatus.UNSEEN, 250))
        assertEquals(0, StatusAnimation.color(LedStatus.UNSEEN, 499))
        assertEquals(StatusAnimation.RED, StatusAnimation.color(LedStatus.UNSEEN, 500))
        val onPerSecond = (0 until 1000 step 10).count { StatusAnimation.color(LedStatus.UNSEEN, it.toLong()) != 0 }
        assertEquals(50, onPerSecond)
        // red, but bright enough in luma for the grayscale camera
        val red = StatusAnimation.RED
        assertTrue((red shr 16 and 0xFF) > 4 * (red shr 8 and 0xFF))
        assertTrue(luma(red) > 90)
    }

    @Test
    fun oneViewPulsesAmberOnceASecond() {
        val low = StatusAnimation.color(LedStatus.ONE_VIEW, 0)
        val high = StatusAnimation.color(LedStatus.ONE_VIEW, 500)
        assertEquals(StatusAnimation.AMBER, high)
        assertTrue(luma(low) < 0.1 * luma(high))
        // smooth and periodic
        assertEquals(StatusAnimation.color(LedStatus.ONE_VIEW, 250), StatusAnimation.color(LedStatus.ONE_VIEW, 1250))
        assertEquals(StatusAnimation.color(LedStatus.ONE_VIEW, 250), StatusAnimation.color(LedStatus.ONE_VIEW, 750))
        var prev = -1.0
        for (t in 0..500 step 25) {
            val l = luma(StatusAnimation.color(LedStatus.ONE_VIEW, t.toLong()))
            assertTrue(l >= prev - 1e-9)
            prev = l
        }
        // amber: red > green > blue
        val (r, g, b) = Triple(high shr 16 and 0xFF, high shr 8 and 0xFF, high and 0xFF)
        assertTrue(r > g && g > b)
    }

    @Test
    fun locatedIsDimSteadyGreen() {
        val c = (0..2000 step 37).map { StatusAnimation.color(LedStatus.LOCATED, it.toLong()) }.toSet()
        assertEquals(setOf(StatusAnimation.GREEN_DIM), c)
        val g = StatusAnimation.GREEN_DIM
        assertTrue((g shr 8 and 0xFF) > (g shr 16 and 0xFF))
        // dimmer than anything that still needs work at its brightest
        assertTrue(luma(g) < 0.3 * luma(StatusAnimation.RED))
    }

    @Test
    fun frameMapsEachLedByStatus() {
        val st = listOf(LedStatus.LOCATED, LedStatus.UNSEEN, LedStatus.ONE_VIEW)
        val f = StatusAnimation.frame(4, st, 500)
        assertEquals(StatusAnimation.GREEN_DIM, f[0])
        assertEquals(StatusAnimation.RED, f[1])
        assertEquals(StatusAnimation.AMBER, f[2])
        // LEDs without a status (shorter list) count as unseen
        assertEquals(StatusAnimation.RED, f[3])
    }
}
