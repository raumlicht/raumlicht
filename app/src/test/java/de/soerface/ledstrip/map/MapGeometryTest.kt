package de.soerface.ledstrip.map

import de.soerface.ledstrip.calibration.LedMap
import de.soerface.ledstrip.calibration.MappedLed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MapGeometryTest {
    /** 10 LEDs in a horizontal line, 10 units apart, at y = 50. */
    private val line = MapGeometry(FloatArray(10) { 10f + 10f * it }, FloatArray(10) { 50f }, 200f, 100f)

    @Test
    fun spacingAndBounds() {
        assertEquals(10f, line.spacing, 1e-4f)
        assertEquals(MapRect(10f - 15f, 50f - 15f, 100f + 15f, 50f + 15f), line.bounds)
    }

    @Test
    fun nearestLed() {
        assertEquals(3, line.nearest(41f, 52f))
        assertEquals(0, line.nearest(-100f, 50f))
        assertEquals(9, line.nearest(500f, 0f))
        // within a hit radius only
        assertEquals(3, line.nearest(40f, 56f, maxDistance = 7f))
        assertNull(line.nearest(40f, 60f, maxDistance = 7f))
        // exactly between two: the lower index
        assertEquals(3, line.nearest(45f, 50f))
    }

    @Test
    fun ledsWithinRadius() {
        assertEquals(listOf(2, 3, 4), line.within(40f, 50f, 10f))
        assertEquals(listOf(3), line.within(40f, 50f, 9.9f))
        assertEquals(emptyList<Int>(), line.within(40f, 70f, 10f))
        // radius reaching from above the line
        assertEquals(listOf(3, 4), line.within(45f, 56f, 8f))
    }

    @Test
    fun ledsAlongAFingerMove() {
        // a fast swipe from LED 1 to LED 6, slightly above the line: all LEDs in between
        assertEquals((1..6).toList(), line.withinSegment(20f, 48f, 70f, 48f, 3f))
        // a move parallel to the strip but too far away hits nothing
        assertEquals(emptyList<Int>(), line.withinSegment(20f, 40f, 70f, 40f, 3f))
        assertEquals(5f, MapGeometry.distanceToSegment(0f, 5f, -10f, 0f, 10f, 0f), 1e-5f)
        assertEquals(5f, MapGeometry.distanceToSegment(13f, 4f, -10f, 0f, 10f, 0f), 1e-5f)
    }

    @Test
    fun rangeInStripOrder() {
        assertEquals(3..7, MapGeometry.range(3, 7))
        assertEquals(3..7, MapGeometry.range(7, 3))
        assertEquals(5..5, MapGeometry.range(5, 5))
    }

    @Test
    fun fromLedMapUsesImagePixels() {
        val map = LedMap(
            ledCount = 3, imageWidth = 400, imageHeight = 200,
            leds = listOf(
                MappedLed(0, 0.25f, 0.5f, 1f, false),
                MappedLed(1, 0.5f, 0.5f, 1f, false),
                MappedLed(2, 0.5f, 0.5f, 0f, true),
            ),
        )
        val g = MapGeometry.of(map)
        assertEquals(100f, g.xs[0], 1e-4f)
        assertEquals(100f, g.ys[0], 1e-4f)
        assertEquals(200f, g.xs[1], 1e-4f)
        assertEquals(true, g.estimated[2])
        // the zero-length step to the piled-up estimate does not count
        assertEquals(100f, g.spacing, 1e-4f)
    }
}
