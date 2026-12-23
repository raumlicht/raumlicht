package de.soerface.ledstrip.map

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapPainterTest {
    private val red = 0xFF0000
    private val blue = 0x0000FF

    /** 10 LEDs in a line, 10 units apart. */
    private fun painter(initial: IntArray? = null) =
        MapPainter(MapGeometry(FloatArray(10) { 10f * it }, FloatArray(10) { 0f }, 100f, 10f), initial)

    @Test
    fun brushPaintsLedsWithinTheRadius() {
        val p = painter()
        assertTrue(p.brush(30f, 2f, 30f, 2f, 12f, red))
        assertArrayEquals(intArrayOf(0, 0, red, red, red, 0, 0, 0, 0, 0), p.painted())
        // painting the same again changes nothing
        assertFalse(p.brush(30f, 2f, 30f, 2f, 12f, red))
        // a stroke paints along the whole move; the eraser clears
        p.brush(50f, 0f, 90f, 0f, 1f, blue)
        p.brush(30f, 0f, 30f, 0f, 1f, 0)
        assertArrayEquals(intArrayOf(0, 0, red, 0, red, blue, blue, blue, blue, blue), p.painted())
    }

    @Test
    fun tapTogglesTheNearestLed() {
        val p = painter()
        assertEquals(4, p.toggle(42f, 3f, 8f, red))
        assertEquals(red, p[4])
        assertEquals(4, p.toggle(38f, -3f, 8f, blue))
        assertEquals(0, p[4])
        assertNull(p.toggle(45f, 30f, 8f, red))
        // tapping a lit LED with another colour switches it off; with the eraser too
        p.toggle(50f, 0f, 8f, red)
        p.toggle(50f, 0f, 8f, 0)
        assertEquals(0, p[5])
    }

    @Test
    fun rangeFillsBetweenTwoTapsInStripOrder() {
        val p = painter()
        assertNull(p.rangeTap(71f, 0f, 6f, red))
        assertEquals(7, p.rangeStart)
        assertEquals(2..7, p.rangeTap(19f, 1f, 6f, red))
        assertNull(p.rangeStart)
        assertArrayEquals(intArrayOf(0, 0, red, red, red, red, red, red, 0, 0), p.painted())
        // a miss is ignored, tapping the start again cancels
        p.rangeTap(0f, 0f, 6f, blue)
        assertNull(p.rangeTap(0f, 50f, 6f, blue))
        assertEquals(0, p.rangeStart)
        assertNull(p.rangeTap(1f, 0f, 6f, blue))
        assertNull(p.rangeStart)
        assertEquals(0, p[0])
    }

    @Test
    fun fillAndClear() {
        val p = painter()
        p.fillAll(blue)
        assertTrue(p.painted().all { it == blue })
        p.clearAll()
        assertTrue(p.painted().all { it == 0 })
    }

    @Test
    fun initialStateIsRestored() {
        val p = painter(IntArray(10) { if (it == 3) red else 0 })
        assertEquals(red, p[3])
        // a saved state of another length: missing LEDs are off
        assertEquals(red, painter(intArrayOf(red))[0])
    }

    @Test
    fun lightGlowsAndFadesWithoutPainting() {
        val p = painter(IntArray(10) { if (it == 9) blue else 0 })
        p.light(40f, 0f, 40f, 0f, 15f, red, now = 0)
        val shown = p.display(0)
        assertEquals(red, shown[4])
        // soft falloff: the neighbours glow dimmer
        val neighbour = (shown[3] shr 16) and 0xFF
        assertTrue("$neighbour", neighbour in 1..254)
        assertEquals(0, shown[0])
        assertEquals(blue, shown[9])
        // nothing painted
        assertEquals(0, p[4])
        // fades out after 0.5 s
        val half = (p.display(250)[4] shr 16) and 0xFF
        assertTrue("$half", half in 100..155)
        assertEquals(0, p.display(500)[4])
        // glowing over a painted LED blends into its colour
        p.light(90f, 0f, 90f, 0f, 15f, red, now = 1000)
        assertEquals(red, p.display(1000)[9])
        assertEquals(blue, p.display(1500)[9])
    }

    @Test
    fun brightnessScalesTheOutput() {
        val p = painter()
        p.fillAll(0xFF8040)
        assertEquals(0xFF8040, p.frame(0, 1f)[0])
        // the slider is squared: 0.5 -> 25 %
        assertEquals(0x402010, p.frame(0, 0.5f)[0])
        assertEquals(0, p.frame(0, 0f)[0])
        // the painted state itself is unchanged
        assertEquals(0xFF8040, p[0])
    }

    @Test
    fun blend() {
        assertEquals(0x808080, MapPainter.blend(0, 0xFFFFFF, 0.5f))
        assertEquals(0x00FF00, MapPainter.blend(0xFF0000, 0x00FF00, 1f))
        assertEquals(0xFF0000, MapPainter.blend(0xFF0000, 0x00FF00, 0f))
    }
}
