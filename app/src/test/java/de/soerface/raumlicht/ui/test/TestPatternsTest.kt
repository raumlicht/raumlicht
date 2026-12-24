package de.soerface.raumlicht.ui.test

import org.junit.Assert.assertEquals
import org.junit.Test

class TestPatternsTest {
    @Test
    fun hsv() {
        assertEquals(0xFF0000, TestPatterns.hsv(0f, 1f, 1f))
        assertEquals(0x00FF00, TestPatterns.hsv(120f, 1f, 1f))
        assertEquals(0x0000FF, TestPatterns.hsv(240f, 1f, 1f))
        assertEquals(0x808080, TestPatterns.hsv(77f, 0f, 0.5f))
    }

    @Test
    fun rainbowStartsRedAndCyclesOnce() {
        val f = TestPatterns.rainbow(150, value = 1f)
        assertEquals(0xFF0000, f[0])
        assertEquals(0x00FFFF, f[75])
    }

    @Test
    fun chaseLightsExactlyOneLed() {
        val f = TestPatterns.chase(150, 152)
        assertEquals(1, (0 until 150).count { f[it] != 0 })
        assertEquals(TestPatterns.CHASE_COLOR, f[2])
    }
}
