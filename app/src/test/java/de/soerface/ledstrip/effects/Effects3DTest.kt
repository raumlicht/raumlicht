package de.soerface.ledstrip.effects

import de.soerface.ledstrip.calibration.sim.Layout3DShape
import de.soerface.ledstrip.map.MapGeometry
import de.soerface.ledstrip.map.MapGeometry3D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.sqrt

class Effects3DTest {
    private fun lum(c: Int) = max((c shr 16) and 0xFF, max((c shr 8) and 0xFF, c and 0xFF))

    /** Per LED the effect time of its brightest frame over [from]..[to]. */
    private fun peakTimes(effect: Effect, s: EffectSpace, p: EffectParams, from: Double, to: Double, dt: Double = 0.01): DoubleArray {
        val best = IntArray(s.size) { -1 }
        val at = DoubleArray(s.size) { Double.NaN }
        val out = IntArray(s.size)
        var t = from
        while (t <= to) {
            effect.render(t, s, p, out)
            for (i in 0 until s.size) if (lum(out[i]) > best[i]) { best[i] = lum(out[i]); at[i] = t }
            t += dt
        }
        return at
    }

    @Test
    fun spaceIsNormalizedGravityUpAndTurnsWithTheFront() {
        val g = Scenes3D.shape(Layout3DShape.TREE)
        val s = Scenes3D.space(g)
        assertTrue(s.is3D)
        // longest side of the bounding box spans 0..1, centred on 0.5
        val ext = maxOf(s.x.max() - s.x.min(), s.y.max() - s.y.min(), s.z.max() - s.z.min())
        assertEquals(1f, ext, 1e-4f)
        assertEquals(0.5f, (s.y.max() + s.y.min()) / 2, 1e-4f)
        // y is up: the tree's top LED (the last) is the highest
        assertEquals(s.size - 1, (0 until s.size).maxBy { s.y[it] })
        // metres per unit: the tree is ~1.15 m tall or wide
        assertTrue(s.metresPerUnit in 0.8f..1.6f)

        // two LEDs: one at world +x, one at world +z. Front = +z (yaw 0): the +z one is in front.
        val pair = MapGeometry3D(floatArrayOf(1f, 0f), floatArrayOf(0f, 0f), floatArrayOf(0f, 1f))
        val s0 = Scenes3D.space(pair)
        assertTrue(s0.z[1] > s0.z[0])
        assertTrue(s0.x[0] > s0.x[1]) // +x is to the right seen from +z
        // front = +x (yaw 90°): now the +x LED is in front, and the +z one is on the left
        val s90 = Scenes3D.space(pair.withFront(PI / 2))
        assertTrue(s90.z[0] > s90.z[1])
        assertTrue(s90.x[0] > s90.x[1])
        assertEquals(s90.x[1], s90.x.min(), 0f)
    }

    @Test
    fun withoutA3DMapThe2DMapStandsUp() {
        val g = MapGeometry(floatArrayOf(0f, 10f, 20f), floatArrayOf(30f, 0f, 30f), 100f, 100f)
        val s = EffectSpace.of(g)
        assertFalse(s.is3D)
        for (i in 0 until 3) {
            assertEquals(s.u[i], s.x[i], 0f)
            assertEquals(1f - s.v[i], s.y[i], 0f)
            assertEquals(0.5f, s.z[i], 0f)
        }
        // metric scale from the LED spacing (median 31.6 px = 1/30 m)
        assertTrue(s.metresPerUnit > 0f)
        // and 3D effects run on it
        val out = IntArray(3)
        for (k in EffectKind.entries) k.create().render(1.0, s, k.defaults, out)
    }

    @Test
    fun riseLightsLedsInHeightOrder() {
        val s = Scenes3D.space(Scenes3D.shape(Layout3DShape.HELIX))
        val p = EffectKind.RISE.defaults.copy(size = 0.1f)
        // one pass of the band (no trail: it only glows below the band)
        val w = RiseEffect.bandWidth(p.size)
        val t = peakTimes(RiseEffect(), s, p, 0.0, RiseEffect.PERIOD - 0.01)
        val byHeight = (0 until s.size).sortedBy { s.y[it] }
        // the band's centre moves (1 + 2w) per period: one LED's peak is at most a step later than a lower one's
        val step = 0.011 * RiseEffect.PERIOD / (1 + 2 * w) + 0.02
        for (k in 1 until byHeight.size) {
            val lo = byHeight[k - 1]
            val hi = byHeight[k]
            assertTrue("LED $hi (higher) peaks at ${t[hi]}, before $lo at ${t[lo]}", t[hi] >= t[lo] - step)
        }
        // the lowest LED peaks early, the highest late, at the expected times
        val first = byHeight.first()
        val last = byHeight.last()
        assertEquals(w / (1 + 2 * w) * RiseEffect.PERIOD, t[first], 0.05)
        assertEquals((1 + w) / (1 + 2 * w) * RiseEffect.PERIOD, t[last], 0.05)

        // down: the other way round
        val d = peakTimes(RiseEffect(), s, p.copy(direction3D = Direction3D.DOWN), 0.0, RiseEffect.PERIOD - 0.01)
        assertTrue(d[last] < d[first])
    }

    @Test
    fun spinBeamFollowsItsAngle() {
        // a ring of LEDs around the axis (horizontal circle)
        val n = 72
        val g = MapGeometry3D(
            FloatArray(n) { kotlin.math.cos(2 * PI * it / n).toFloat() },
            FloatArray(n) { 0f },
            FloatArray(n) { kotlin.math.sin(2 * PI * it / n).toFloat() },
        )
        val s = Scenes3D.space(g)
        val p = EffectKind.SPIN.defaults.copy(size = 0f)
        val out = IntArray(n)
        for (dir in listOf(Direction3D.DOWN, Direction3D.UP)) {
            for (t in listOf(0.0, 0.4, 1.1, 2.3)) {
                SpinEffect().render(t, s, p.copy(direction3D = dir), out)
                val brightest = (0 until n).maxBy { lum(out[it]) }
                val phi = atan2(s.z[brightest] - 0.5f, s.x[brightest] - 0.5f)
                val theta = SpinEffect.beamAngle(t, dir)
                assertEquals("t=$t $dir", 0f, SpinEffect.wrapAngle(phi - theta), (2 * PI / n).toFloat() + 1e-3f)
            }
        }
        // clockwise seen from above: the beam turns from right (+x) towards the front (+z)
        assertEquals((PI / 2).toFloat(), SpinEffect.beamAngle(SpinEffect.PERIOD / 4, Direction3D.DOWN), 1e-5f)
        assertEquals((-PI / 2).toFloat(), SpinEffect.beamAngle(SpinEffect.PERIOD / 4, Direction3D.UP), 1e-5f)
        // and leaves an afterglow behind, nothing ahead
        SpinEffect().render(0.0, s, p.copy(size = 0f), out)
        val behind = (0 until n).first { abs(SpinEffect.wrapAngle(atan2(s.z[it] - 0.5f, s.x[it] - 0.5f) + 0.5f)) < 0.05f }
        val ahead = (0 until n).first { abs(SpinEffect.wrapAngle(atan2(s.z[it] - 0.5f, s.x[it] - 0.5f) - 0.5f)) < 0.05f }
        assertTrue(lum(out[behind]) > 0)
        assertEquals(0, lum(out[ahead]))
    }

    @Test
    fun sphereShellRadiusGrowsWithTime() {
        val s = Scenes3D.space(Scenes3D.room())
        val p = EffectKind.SPHERE.defaults.copy(size = 0f)
        // a single shell from the room centre (no repeats within the test)
        val t = peakTimes(SphereEffect(autoPeriod = 1000.0), s, p, 0.0, 3.5, dt = 0.005)
        var checked = 0
        for (i in 0 until s.size) {
            val d = sqrt((s.x[i] - 0.5f).let { it * it } + (s.y[i] - 0.5f).let { it * it } + (s.z[i] - 0.5f).let { it * it })
            val expected = d / SphereEffect.SPEED
            if (expected > 3.4) continue
            assertEquals("LED $i at ${"%.3f".format(d)}", expected.toDouble(), t[i], 0.02)
            checked++
        }
        assertTrue(checked > 300)
        assertEquals(0.7f, SphereEffect.radius(2.0), 1e-6f)
    }

    @Test
    fun sphereTapFiresAShellFromTheLed() {
        val g = Scenes3D.line(50, 0f, 0f, 0f, 2f, 0f, 0f)
        val s = Scenes3D.space(g)
        val e = SphereEffect(autoPeriod = 1000.0)
        val p = EffectKind.SPHERE.defaults.copy(size = 0f, origin3X = 100f) // auto shells far away
        e.tap3(s.x[0], s.y[0], s.z[0], 0.0)
        val out = IntArray(s.size)
        e.render(0.5, s, p, out)
        val brightest = (0 until s.size).maxBy { lum(out[it]) }
        assertEquals(0.5f * SphereEffect.SPEED, s.x[brightest] - s.x[0], 0.03f)
    }

    @Test
    fun rainFallsAtItsRealSpeed() {
        // a vertical line of LEDs 1 m high: one rain column
        val g = Scenes3D.line(31, 0f, 0f, 0f, 0f, 1f, 0f)
        val s = Scenes3D.space(g)
        val p = EffectKind.RAIN.defaults.copy(palette = EffectPalette.RAINBOW)
        val out = IntArray(s.size)
        // follow one drop: find a time where the top LED is at its brightest, then watch it go down
        var t0 = Double.NaN
        var t = 0.0
        while (t < 20 && t0.isNaN()) {
            RainEffect().render(t, s, p, out)
            if (lum(out[30]) > 240) t0 = t
            t += 0.002
        }
        assertFalse("no drop in 20 s", t0.isNaN())
        val tMid = peakTimes(RainEffect(), s, p, t0, t0 + 0.4, dt = 0.002)[15]
        // 50 cm lower, 1.6 m/s: 0.31 s later
        assertEquals(0.5 / RainEffect.FALL_SPEED_M, tMid - t0, 0.02)
    }

    @Test
    fun fireBurnsAtTheBottom() {
        val s = Scenes3D.space(Scenes3D.shape(Layout3DShape.TREE))
        val p = EffectKind.FIRE.defaults.copy(size = 0.2f)
        val out = IntArray(s.size)
        val low = (0 until s.size).sortedBy { s.y[it] }.take(30)
        val high = (0 until s.size).sortedBy { s.y[it] }.takeLast(30)
        var lowSum = 0L
        var highSum = 0L
        var t = 0.0
        while (t < 10) {
            FireEffect().render(t, s, p, out)
            lowSum += low.sumOf { lum(out[it]) }
            highSum += high.sumOf { lum(out[it]) }
            t += 0.1
        }
        assertTrue("low $lowSum high $highSum", lowSum > 3 * highSum + 1)
        assertTrue(lowSum > 0)
    }

    @Test
    fun waveTravelsAlongItsDirection() {
        val g = Scenes3D.line(100, 0f, 0f, 0f, 2f, 0f, 0f)
        val s = Scenes3D.space(g)
        val p = EffectKind.WAVE.defaults.copy(palette = EffectPalette.RAINBOW)
        fun crest(t: Double, dir: Direction3D): Float {
            val out = IntArray(s.size)
            WaveEffect().render(t, s, p.copy(direction3D = dir), out)
            // the crest nearest to the middle
            return (0 until s.size).filter { lum(out[it]) > 250 }.map { s.x[it] }.minBy { abs(it - 0.5f) }
        }
        val dt = 0.2
        val move = (WaveEffect.SPEED * dt).toFloat()
        assertEquals(move, crest(1.0 + dt, Direction3D.RIGHT) - crest(1.0, Direction3D.RIGHT), 0.025f)
        assertEquals(-move, crest(1.0 + dt, Direction3D.LEFT) - crest(1.0, Direction3D.LEFT), 0.025f)
        // up on a horizontal line: everything has the same phase
        val out = IntArray(s.size)
        WaveEffect().render(1.0, s, p.copy(direction3D = Direction3D.UP), out)
        assertTrue(out.all { it == out[0] })
    }

    @Test
    fun noise3IsSmoothAndInRange() {
        var prev = noise3(0f, 0f, 1.3f)
        var x = 0f
        while (x < 10f) {
            val v = noise3(x, 0.37f * x, 1.3f)
            assertTrue(v in 0f..1f)
            assertTrue(abs(v - prev) < 0.05f)
            prev = v
            x += 0.01f
        }
    }

    @Test
    fun everyEffectRendersOnEveryScene() {
        for ((name, g) in Scenes3D.all()) {
            val s = Scenes3D.space(g)
            val out = IntArray(s.size)
            for (k in EffectKind.entries) {
                val e = Scenes3D.create(k, s.size)
                var lit = 0
                for (f in 0 until 20) {
                    e.render(f * 0.17, s, k.defaults, out)
                    for (c in out) {
                        assertTrue(c in 0..0xFFFFFF)
                        if (lum(c) > 20) lit++
                    }
                }
                assertTrue("$k on $name lights nothing", lit > 0)
            }
        }
    }

    @Test
    fun ledTapsGoTo2DAnd3DEffects() {
        val s = Scenes3D.space(Scenes3D.room())
        val e = object : Effect {
            var tap2: Pair<Float, Float>? = null
            var tap3: Triple<Float, Float, Float>? = null
            override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {}
            override fun tap(u: Float, v: Float, t: Double) { tap2 = u to v }
            override fun tap3(x: Float, y: Float, z: Float, t: Double) { tap3 = Triple(x, y, z) }
        }
        val out = object : de.soerface.ledstrip.wled.LedOutput {
            override val ledCount = s.size
            override val lastFrame = kotlinx.coroutines.flow.MutableStateFlow(de.soerface.ledstrip.wled.LedFrame.black(s.size))
            override suspend fun show(frame: de.soerface.ledstrip.wled.LedFrame) {}
            override fun release() {}
            override fun close() {}
        }
        val player = EffectPlayer(s, out, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
        player.effect = e
        player.tapLed(200)
        assertEquals(s.u[200] to s.v[200], e.tap2)
        assertEquals(Triple(s.x[200], s.y[200], s.z[200]), e.tap3)
    }
}
