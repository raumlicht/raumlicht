package de.soerface.raumlicht.effects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class EffectsTest {
    /** An 11 x 11 grid of LEDs in map coordinates 0..100 (wiring order: rows). */
    private fun grid(): EffectSpace {
        val xs = FloatArray(121) { (it % 11) * 10f }
        val ys = FloatArray(121) { (it / 11) * 10f }
        return EffectSpace(xs, ys)
    }

    private fun lum(c: Int) = max((c shr 16) and 0xFF, max((c shr 8) and 0xFF, c and 0xFF))

    private fun hue(c: Int): Float {
        val r = ((c shr 16) and 0xFF) / 255f
        val g = ((c shr 8) and 0xFF) / 255f
        val b = (c and 0xFF) / 255f
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val d = mx - mn
        if (d == 0f) return 0f
        val h = when (mx) {
            r -> ((g - b) / d).let { if (it < 0) it + 6 else it }
            g -> (b - r) / d + 2
            else -> (r - g) / d + 4
        }
        return h * 60f
    }

    @Test
    fun spaceKeepsAspectAndSpansTheStrip() {
        // a 200 x 50 strip somewhere in the image
        val s = EffectSpace(floatArrayOf(100f, 300f, 200f), floatArrayOf(400f, 450f, 425f))
        assertEquals(0f, s.u[0], 1e-6f)
        assertEquals(1f, s.u[1], 1e-6f)
        assertEquals(0.5f, s.u[2], 1e-6f)
        assertEquals(0.375f, s.v[0], 1e-6f)
        assertEquals(0.625f, s.v[1], 1e-6f)
        assertEquals(300f, s.toMapX(1f), 1e-4f)
        assertEquals(0.5f, s.toEffectY(425f), 1e-6f)
        // all LEDs in one spot (still on the reel): no division by zero
        val pile = EffectSpace(FloatArray(5) { 7f }, FloatArray(5) { 7f })
        assertTrue(pile.u.all { it == 0.5f })
    }

    @Test
    fun sweepLightsTheBandAndHonoursDirection() {
        val s = grid()
        val out = IntArray(s.size)
        val p = EffectParams(angle = 0f, size = 0.2f, color = 0xFFFFFF)
        val w = SweepEffect.bandWidth(p.size)
        // pick t so that the band's centre is at u = 0.5
        val t = (0.5f - (0f - w)) / (1f + 2 * w) * SweepEffect.PERIOD
        SweepEffect().render(t.toDouble(), s, p, out)
        for (i in 0 until s.size) {
            val u = s.u[i]
            when {
                abs(u - 0.5f) < 1e-4f -> assertEquals("LED $i on the band", 255, lum(out[i]))
                abs(u - 0.5f) >= w -> assertEquals("LED $i far away", 0, lum(out[i]))
            }
        }
        // the band is perpendicular to the direction: equal along columns
        for (i in 0 until s.size) assertEquals(out[i % 11], out[i])
        // and moves towards +u a bit later
        val later = IntArray(s.size)
        SweepEffect().render(t + 0.2, s, p, later)
        assertTrue(lum(later[6]) > lum(later[4]))

        // 90° = up: equal along rows, the band moves upwards (towards small v)
        val up = IntArray(s.size)
        val pu = p.copy(angle = 90f)
        SweepEffect().render(t.toDouble(), s, pu, up)
        for (i in 0 until s.size) assertEquals(up[(i / 11) * 11], up[i])
        assertEquals(255, lum(up[5 * 11]))
        val upLater = IntArray(s.size)
        SweepEffect().render(t + 0.2, s, pu, upLater)
        assertTrue(lum(upLater[4 * 11]) > lum(upLater[6 * 11]))
    }

    @Test
    fun rippleRingGrowsOverTime() {
        val s = grid()
        val out = IntArray(s.size)
        val p = EffectParams(size = 0.2f, palette = EffectPalette.WARM)
        val ripple = RippleEffect(autoPeriod = 0.0) // only tapped rings
        ripple.render(0.0, s, p, out)
        assertTrue(out.all { it == 0 })
        ripple.tap(0.5f, 0.5f, 1.0)
        assertEquals(0f, RippleEffect.radius(0.0))
        for (r in listOf(0.2f, 0.4f)) {
            val t = 1.0 + r / RippleEffect.RING_SPEED
            assertEquals(r, RippleEffect.radius(t - 1.0), 1e-5f)
            ripple.render(t, s, p, out)
            // the brightest LEDs are those at distance r from the tap
            val brightest = (0 until s.size).maxBy { lum(out[it]) }
            val d = hypot(s.u[brightest] - 0.5f, s.v[brightest] - 0.5f)
            assertEquals(r, d, 0.05f)
            // the centre is dark once the ring has passed
            assertEquals(0, lum(out[60]))
        }
        // two rings overlap
        ripple.tap(0f, 0f, 1.5)
        ripple.render(2.0, s, p, out)
        assertTrue(lum(out[2]) > 0) // (0.2, 0): only the second ring reaches it
        // and they end
        ripple.render(100.0, s, p, out)
        assertTrue(out.all { it == 0 })
    }

    @Test
    fun rippleRepeatsFromTheOrigin() {
        val s = grid()
        val out = IntArray(s.size)
        val p = EffectParams(size = 0.2f, originX = 0f, originY = 0f, palette = EffectPalette.WARM)
        val ripple = RippleEffect(autoPeriod = 2.0)
        ripple.render(2.0, s, p, out)
        assertTrue(lum(out[0]) > 200) // a new ring starts at the origin
        ripple.render(2.0 + 0.5 / RippleEffect.RING_SPEED, s, p, out)
        assertEquals(0, lum(out[0]))
        assertTrue(lum(out[5]) > 150) // (0.5, 0), a bit fainter further out
    }

    @Test
    fun rainbowHueIsMonotonicAlongTheAxis() {
        val s = grid()
        val out = IntArray(s.size)
        for (angle in listOf(0f, 90f, 30f, 225f)) {
            val p = EffectParams(angle = angle, size = 0.1f, palette = EffectPalette.RAINBOW)
            RainbowEffect().render(0.0, s, p, out)
            val dx = dirX(angle)
            val dy = dirY(angle)
            val order = (0 until s.size).sortedBy { s.u[it] * dx + s.v[it] * dy }
            var prev = -1f
            for (i in order) {
                val h = hue(out[i])
                assertTrue("angle $angle: hue $h after $prev", h >= prev - 1.5f)
                prev = h
            }
            assertTrue(prev > 100f) // it spans a good part of the hue circle
        }
        // and it scrolls: a later frame differs
        val a = IntArray(s.size)
        RainbowEffect().render(0.5, s, EffectParams(), a)
        RainbowEffect().render(0.0, s, EffectParams(), out)
        assertTrue(!a.contentEquals(out))
    }

    @Test
    fun pulseIsBrightAtTheOriginAtFullBreath() {
        val s = grid()
        val out = IntArray(s.size)
        val p = EffectParams(originX = 0f, originY = 0f, size = 0.2f, palette = EffectPalette.WARM)
        PulseEffect().render(PulseEffect.PERIOD / 2, s, p, out)
        assertTrue(out.all { lum(it) > 0 })
        PulseEffect().render(0.0, s, p, out)
        assertTrue(lum(out[0]) > 0)
        assertEquals(0, lum(out[120])) // the far corner is dark when breathed in
    }

    @Test
    fun plasmaIsSmoothAndMoves() {
        for (k in 0 until 50) {
            val x = k * 0.37f
            assertTrue(abs(PlasmaEffect.noise(x, 1.3f) - PlasmaEffect.noise(x + 0.01f, 1.3f)) < 0.05f)
            assertTrue(PlasmaEffect.noise(x, x * 0.7f) in 0f..1f)
        }
        val s = grid()
        val a = IntArray(s.size)
        val b = IntArray(s.size)
        PlasmaEffect().render(0.0, s, EffectParams(), a)
        PlasmaEffect().render(1.0, s, EffectParams(), b)
        assertTrue(!a.contentEquals(b))
        assertTrue(a.all { it != 0 })
    }

    @Test
    fun chaseFollowsTheIndexNotThePosition() {
        val s = grid()
        val out = IntArray(s.size)
        val p = EffectParams(size = 0f, color = 0xFF0000)
        ChaseEffect().render(10 / ChaseEffect.LEDS_PER_SECOND, s, p, out)
        assertEquals(0xFF0000, out[10])
        assertTrue(lum(out[9]) in 1..254)
        assertEquals(0, out[11])
        assertEquals(0, out[50])
    }

    @Test
    fun palettesWrap() {
        for (pal in EffectPalette.entries) {
            assertEquals(pal.sample(0f), pal.sample(1f))
            assertEquals(pal.sample(0.25f), pal.sample(-0.75f))
        }
        assertEquals(0xFF0000, EffectPalette.RAINBOW.sample(0f))
    }

    @Test
    fun everyEffectRendersEveryLed() {
        val s = grid()
        for (kind in EffectKind.entries) {
            val out = IntArray(s.size) { -1 }
            kind.create().render(1.234, s, kind.defaults, out)
            assertTrue(kind.name, out.all { it in 0..0xFFFFFF })
        }
    }
}
