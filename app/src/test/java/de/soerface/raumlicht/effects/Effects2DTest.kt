package de.soerface.raumlicht.effects

import de.soerface.raumlicht.map.MapGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Every effect runs on a 2D map too (issue #7: the former 3D-only Spin, Rain and Fire as well):
 * on any shape, with sizes from the LED spacing (30 LEDs/m), up being up on the map.
 */
class Effects2DTest {
    private fun lum(c: Int) = max((c shr 16) and 0xFF, max((c shr 8) and 0xFF, c and 0xFF))

    /** A 2D map from LED positions in map units (y down), 10 units between neighbours (so 300 units/m). */
    private fun map(xs: FloatArray, ys: FloatArray): EffectSpace {
        val w = (xs.max() - xs.min()).coerceAtLeast(1f)
        val h = (ys.max() - ys.min()).coerceAtLeast(1f)
        return EffectSpace.of(MapGeometry(xs, ys, w, h))
    }

    private fun straightAcross(n: Int = 60) = map(FloatArray(n) { it * 10f }, FloatArray(n) { 0f })
    private fun straightUp(n: Int = 60) = map(FloatArray(n) { 0f }, FloatArray(n) { (n - 1 - it) * 10f }) // LED 0 at the bottom
    private fun zigzag(rows: Int = 8, cols: Int = 16) = map(
        FloatArray(rows * cols) { i -> val r = i / cols; val c = i % cols; (if (r % 2 == 0) c else cols - 1 - c) * 10f },
        FloatArray(rows * cols) { i -> (i / cols) * 10f },
    )
    /** Rows wired left to right each (a matrix with return wires). */
    private fun matrix(rows: Int = 12, cols: Int = 12) = map(FloatArray(rows * cols) { (it % cols) * 10f }, FloatArray(rows * cols) { (it / cols) * 10f })
    /** A coil: a flat spiral, 3 turns. */
    private fun coil(n: Int = 120) = map(
        FloatArray(n) { val a = it * 0.157f; (20f + 4f * a) * cos(a) },
        FloatArray(n) { val a = it * 0.157f; (20f + 4f * a) * sin(a) },
    )
    /** A ring of LEDs (one turn). */
    private fun ring(n: Int = 72) = map(
        FloatArray(n) { 115f * cos(2 * PI * it / n).toFloat() },
        FloatArray(n) { 115f * sin(2 * PI * it / n).toFloat() },
    )

    private val layouts = listOf(
        "straight across" to straightAcross(),
        "straight up" to straightUp(),
        "zigzag" to zigzag(),
        "matrix" to matrix(),
        "coil" to coil(),
        "ring" to ring(),
    )

    private fun create(kind: EffectKind, n: Int): Effect = kind.create().also {
        if (it is PathEffect) it.spec = Scenes3D.examplePath(n, step = maxOf(4, n / 12))
    }

    @Test
    fun everyEffectRendersOnEvery2DLayout() {
        for ((name, s) in layouts) {
            assertFalse(s.is3D)
            for (kind in EffectKind.entries) {
                val e = create(kind, s.size)
                val out = IntArray(s.size)
                var lit = 0
                var t = 0.0
                while (t < 12.0) {
                    out.fill(-1)
                    e.render(t, s, kind.defaults, out)
                    for (c in out) {
                        assertTrue("$kind on $name: a colour per LED", c in 0..0xFFFFFF)
                        if (lum(c) > 20) lit++
                    }
                    t += 0.1
                }
                assertTrue("$kind on $name lights something", lit > 0)
            }
        }
    }

    /** Mean brightness per LED over [seconds] of effect time. */
    private fun mean(e: Effect, s: EffectSpace, p: EffectParams, seconds: Double = 20.0, dt: Double = 0.05): FloatArray {
        val sum = FloatArray(s.size)
        val out = IntArray(s.size)
        var t = 0.0
        var k = 0
        while (t < seconds) {
            e.render(t, s, p, out)
            for (i in 0 until s.size) sum[i] += lum(out[i]).toFloat()
            t += dt
            k++
        }
        return FloatArray(s.size) { sum[it] / k }
    }

    @Test
    fun fireBurnsUpTheMapFromItsLowestLeds() {
        // a strip standing up: the fire seen from the side, hot at the bottom
        val s = straightUp()
        val m = mean(FireEffect(), s, EffectKind.FIRE.defaults)
        val bottom = (0 until 15).map { m[it] }.average()
        val top = (45 until 60).map { m[it] }.average()
        assertTrue("bottom $bottom, top $top", bottom > 2 * top + 5)
        // a matrix: the bottom row (largest y on the map) burns, the top row less
        val mx = matrix()
        val mm = mean(FireEffect(), mx, EffectKind.FIRE.defaults)
        val bottomRow = (132 until 144).map { mm[it] }.average()
        val topRow = (0 until 12).map { mm[it] }.average()
        assertTrue("bottom row $bottomRow, top row $topRow", bottomRow > topRow + 5)
        // a strip lying flat is all at the bottom: it burns all along
        val across = mean(FireEffect(), straightAcross(), EffectKind.FIRE.defaults)
        assertTrue(across.count { it > 10f } > 50)
    }

    @Test
    fun fireHeightIsInMetresOnTheMap() {
        // 60 LEDs at 30/m: 2 m high. Small flames (25 cm) stay low, big ones (2 m) reach up.
        val s = straightUp()
        fun reach(size: Float): Int {
            val m = mean(FireEffect(), s, EffectKind.FIRE.defaults.copy(size = size))
            return (0 until s.size).last { m[it] > 12f }
        }
        val low = reach(0f)
        val high = reach(1f)
        assertTrue("small flames reach LED $low (of 60)", low in 2..20)
        assertTrue("big flames reach LED $high, small ones $low", high > low + 15)
    }

    @Test
    fun rainFallsDownTheMap() {
        // a strip standing up (LED 0 at the bottom): drops move to lower LED numbers
        val s = straightUp()
        val e = RainEffect()
        val p = EffectKind.RAIN.defaults
        val a = IntArray(s.size)
        val b = IntArray(s.size)
        var down = 0
        var up = 0
        var t = 0.0
        while (t < 20.0) {
            e.render(t, s, p, a)
            e.render(t + 0.05, s, p, b)
            // the shift that best matches the frame to the next one
            var best = 0
            var bestScore = 0f
            for (shift in -6..6) {
                var score = 0f
                for (i in 0 until s.size) {
                    val j = i + shift
                    if (j in 0 until s.size) score += lum(a[i]).toFloat() * lum(b[j])
                }
                if (score > bestScore) { bestScore = score; best = shift }
            }
            if (bestScore > 0f) { if (best < 0) down++ else if (best > 0) up++ }
            t += 0.1
        }
        assertTrue("moving down in $down frames, up in $up", down > 20 && down > 5 * up)
    }

    @Test
    fun rainColumnsStandSideBySideOnTheMap() {
        // a strip lying flat: drops pass through it in columns of the size setting, not all at once
        val s = straightAcross(90) // 3 m
        val out = IntArray(s.size)
        var partly = 0
        var t = 0.0
        while (t < 20.0) {
            RainEffect().render(t, s, EffectKind.RAIN.defaults.copy(size = 0f), out)
            val lit = out.count { lum(it) > 20 }
            if (lit in 1 until s.size / 2) partly++
            t += 0.1
        }
        assertTrue(partly > 20)
    }

    /** Per frame the angle (on the screen, y down: increasing = clockwise) of the brightest LED around the middle of [s]. */
    private fun beamTurns(s: EffectSpace, p: EffectParams): Pair<Int, Int> {
        val out = IntArray(s.size)
        var cw = 0
        var ccw = 0
        var last = Float.NaN
        var t = 0.0
        while (t < 6.0) {
            SpinEffect().render(t, s, p, out)
            val i = (0 until s.size).maxBy { lum(out[it]) }
            val a = atan2(s.v[i] - p.originY, s.u[i] - p.originX)
            if (!last.isNaN()) {
                val d = SpinEffect.wrapAngle(a - last)
                if (d > 1e-3f) cw++ else if (d < -1e-3f) ccw++
            }
            last = a
            t += 0.05
        }
        return cw to ccw
    }

    @Test
    fun spinTurnsInThePlaneOfTheMapAroundTheOrigin() {
        val s = ring()
        val (cw, ccw) = beamTurns(s, EffectKind.SPIN.defaults.copy(direction3D = Direction3D.DOWN))
        assertTrue("clockwise $cw, counter-clockwise $ccw", cw > 50 && ccw < 5)
        val (cw2, ccw2) = beamTurns(s, EffectKind.SPIN.defaults.copy(direction3D = Direction3D.UP))
        assertTrue("clockwise $cw2, counter-clockwise $ccw2", ccw2 > 50 && cw2 < 5)
        // one turn per period: after PERIOD the frame is the same (but for the slow colour turn)
        val a = IntArray(s.size)
        val b = IntArray(s.size)
        SpinEffect().render(0.4, s, EffectKind.SPIN.defaults, a)
        SpinEffect().render(0.4 + SpinEffect.PERIOD, s, EffectKind.SPIN.defaults, b)
        for (i in 0 until s.size) assertEquals(lum(a[i]) > 60, lum(b[i]) > 60)
    }

    @Test
    fun spinTurnsAroundThe2DOriginWhereverItIs() {
        // the axis at the left end of a straight strip: the beam sweeps along the whole strip only
        // while it points right, so every LED is lit at about the same time
        val s = straightAcross()
        val p = EffectKind.SPIN.defaults.copy(originX = s.u[0] - 0.2f, originY = s.v[0] + 0.02f, size = 0f)
        val out = IntArray(s.size)
        var allAtOnce = 0
        var t = 0.0
        while (t < SpinEffect.PERIOD) {
            SpinEffect().render(t, s, p, out)
            if ((1 until s.size).all { lum(out[it]) > 120 }) allAtOnce++
            t += 0.01
        }
        assertTrue(allAtOnce > 0)
        // around the middle instead, the two halves are lit half a turn apart
        val mid = p.copy(originX = 0.5f, originY = s.v[0] + 0.02f)
        t = 0.0
        allAtOnce = 0
        while (t < SpinEffect.PERIOD) {
            SpinEffect().render(t, s, mid, out)
            if ((0 until s.size).all { lum(out[it]) > 120 }) allAtOnce++
            t += 0.01
        }
        assertEquals(0, allAtOnce)
    }

    @Test
    fun the2DViewOfARoomWithA3DMapIsAMapLikeAnyOther() {
        // the room's 2D view runs the effects as a room with only that 2D map
        val g = Scenes3D.room()
        val room = Scenes3D.space(g)
        val only2D = EffectSpace.of(g.frontProjection())
        for (kind in EffectKind.entries) {
            val a = IntArray(room.size)
            val b = IntArray(room.size)
            for (t in listOf(0.3, 1.7, 4.2)) {
                create(kind, room.size).render(t, room.flat, kind.defaults, a)
                create(kind, room.size).render(t, only2D, kind.defaults, b)
                // the same up to rounding (the metric size comes from the 3D map's spacing there)
                for (i in 0 until room.size) {
                    for (sh in intArrayOf(16, 8, 0)) {
                        assertTrue("$kind at $t, LED $i", kotlin.math.abs(((a[i] shr sh) and 0xFF) - ((b[i] shr sh) and 0xFF)) <= 2)
                    }
                }
            }
        }
    }
}
