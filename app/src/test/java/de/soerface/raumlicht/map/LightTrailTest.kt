package de.soerface.raumlicht.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LightTrailTest {
    @Test
    fun fadesOutOverHalfASecond() {
        val t = LightTrail(3, fadeMillis = 500)
        t.touch(1, 1f, 0xFF0000, now = 1000)
        assertEquals(1f, t.value(1, 1000), 1e-5f)
        assertEquals(0f, t.value(0, 1000), 1e-5f)
        // ease-out: still bright early, half way at the middle, dark at the end
        assertTrue(t.value(1, 1100) > 0.85f)
        assertEquals(0.5f, t.value(1, 1250), 1e-5f)
        assertTrue(t.value(1, 1450) < 0.05f)
        assertEquals(0f, t.value(1, 1500), 1e-5f)
        assertEquals(0f, t.value(1, 5000), 1e-5f)
        // monotonic
        var last = 2f
        for (ms in 1000L..1500L step 10) {
            val v = t.value(1, ms)
            assertTrue(v <= last)
            last = v
        }
        assertTrue(t.isActive(1499))
        assertFalse(t.isActive(1500))
    }

    @Test
    fun touchingAgainRestartsTheFade() {
        val t = LightTrail(1, fadeMillis = 500)
        t.touch(0, 1f, 0x00FF00, now = 0)
        t.touch(0, 1f, 0x00FF00, now = 400)
        assertEquals(0.5f, t.value(0, 650), 1e-5f)
        assertTrue(t.isActive(899))
    }

    @Test
    fun aWeakerTouchDoesNotDimABrighterGlow() {
        val t = LightTrail(1, fadeMillis = 500)
        t.touch(0, 1f, 0xFF0000, now = 0)
        t.touch(0, 0.2f, 0x0000FF, now = 10)
        assertTrue(t.value(0, 10) > 0.9f)
        assertEquals(0xFF0000, t.color(0))
        // once faded below it, the weaker touch takes over
        t.touch(0, 0.2f, 0x0000FF, now = 480)
        assertEquals(0.2f, t.value(0, 480), 1e-5f)
        assertEquals(0x0000FF, t.color(0))
    }

    @Test
    fun softFalloff() {
        assertEquals(1f, LightTrail.falloff(0f, 10f), 1e-5f)
        assertEquals(0.5625f, LightTrail.falloff(5f, 10f), 1e-5f)
        assertEquals(0f, LightTrail.falloff(10f, 10f), 1e-5f)
        assertEquals(0f, LightTrail.falloff(12f, 10f), 1e-5f)
    }

    @Test
    fun clear() {
        val t = LightTrail(2)
        t.touch(0, 1f, 0xFFFFFF, now = 0)
        t.clear()
        assertEquals(0f, t.value(0, 0), 1e-5f)
        assertFalse(t.isActive(0))
    }
}
