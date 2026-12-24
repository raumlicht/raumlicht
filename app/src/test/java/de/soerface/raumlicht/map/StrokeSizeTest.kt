package de.soerface.raumlicht.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StrokeSizeTest {
    @Test
    fun sliderCoversTheRangeLogarithmically() {
        assertEquals(StrokeSize.MIN, StrokeSize.fromSlider(0f), 1e-5f)
        assertEquals(StrokeSize.MAX, StrokeSize.fromSlider(1f), 1e-4f)
        // the middle of the slider is the geometric mean (~1.7 spacings), not 3.25
        assertEquals(1.732f, StrokeSize.fromSlider(0.5f), 1e-3f)
        for (size in listOf(0.5f, 1f, StrokeSize.DEFAULT_BRUSH, StrokeSize.DEFAULT_LIGHT, 4f, 6f)) {
            assertEquals(size, StrokeSize.fromSlider(StrokeSize.toSlider(size)), 1e-4f)
        }
        assertEquals(StrokeSize.MAX, StrokeSize.clamp(50f))
        assertEquals(StrokeSize.MIN, StrokeSize.clamp(0f))
    }

    @Test
    fun radiusScalesWithTheSizeAndKeepsTheDefault() {
        // LEDs far apart on screen: radius = size × spacing
        assertEquals(45f, StrokeSize.radiusPx(1.5f, 30f, 1.5f, 36f), 1e-4f)
        assertEquals(180f, StrokeSize.radiusPx(6f, 30f, 1.5f, 36f), 1e-4f)
        // zoomed out (spacing 4 px): the fingertip floor applies at the default size as before
        assertEquals(36f, StrokeSize.radiusPx(1.5f, 4f, 1.5f, 36f), 1e-4f)
        // and scales with the size, so smaller and larger strokes still differ
        assertEquals(12f, StrokeSize.radiusPx(0.5f, 4f, 1.5f, 36f), 1e-4f)
        assertEquals(144f, StrokeSize.radiusPx(6f, 4f, 1.5f, 36f), 1e-4f)
    }

    @Test
    fun largerBrushPaintsMoreLeds() {
        // 10 LEDs 10 units apart (spacing 10)
        val geometry = MapGeometry(FloatArray(10) { 10f * it }, FloatArray(10) { 0f }, 100f, 10f)
        fun painted(size: Float): Int {
            val p = MapPainter(geometry)
            p.brush(45f, 0f, 45f, 0f, size * geometry.spacing, 0xFF0000)
            return p.painted().count { it != 0 }
        }
        assertEquals(2, painted(0.5f))
        assertEquals(4, painted(StrokeSize.DEFAULT_BRUSH))
        assertEquals(10, painted(6f))
    }

    @Test
    fun lightFalloffScalesWithTheRadius() {
        // the same relative distance gives the same glow, whatever the size
        val small = LightTrail.falloff(5f, 10f)
        val large = LightTrail.falloff(30f, 60f)
        assertEquals(small, large, 1e-6f)
        assertTrue(LightTrail.falloff(30f, 60f) > LightTrail.falloff(30f, 40f))
    }
}
