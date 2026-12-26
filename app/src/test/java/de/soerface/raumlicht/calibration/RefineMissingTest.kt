package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.CaptureSimSupport.Sim
import de.soerface.raumlicht.calibration.CaptureSimSupport.simulate
import de.soerface.raumlicht.calibration.DarkRoomTest.Companion.tremor
import de.soerface.raumlicht.calibration.sim.CameraPose
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.wled.sim.LayoutShape
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.min
import kotlin.time.Duration.Companion.minutes

/** The coded "refine missing LEDs" step ([RefineMissing], [RefineMode.CODED]); the default single-LED look: [SingleLedLookTest]. */
class RefineMissingTest {
    private val CODED = RefineConfig(mode = RefineMode.CODED)

    /** A straight strip of [n] LEDs 10 px apart; [missed] estimated. */
    private fun leds(n: Int, missed: Set<Int>) = (0 until n).map { DetectedLed(it, 20f + 10f * it, 100f, if (it in missed) 0f else 1f, it in missed) }

    @Test
    fun planLooksIntoShortGapsAndTheEndsShortestFirst() {
        val config = RefineConfig(maxLeds = 30, maxGap = 16, beyondEnds = 4)
        // 0..2 before the first found, a gap of 2 (10, 11), a gap of 20 (40..59, too long), 95..99 after the last found
        val missed = (0..2).toSet() + setOf(10, 11) + (40..59).toSet() + (95..99).toSet()
        val plan = RefinePlan.of(leds(100, missed), 10f, emptyList(), config)!!
        assertEquals(listOf(0, 1, 2, 10, 11, 95, 96, 97, 98), plan.leds.toList())
        // at most maxLeds: the shortest gaps first
        val small = RefinePlan.of(leds(100, missed), 10f, emptyList(), config.copy(maxLeds = 4))!!
        assertEquals(listOf(10, 11), small.leds.toList())
        // codes 1..n, all different, never 0
        val codes = plan.leds.indices.map { plan.code(it) }
        assertEquals(codes.size, codes.toSet().size)
        assertTrue(codes.all { it in 1 until (1 shl plan.bits) })
        assertEquals(4, plan.bits) // 9 LEDs: codes 1..9
        // anchors: found, spread out, at least 4 spacings from every missed LED
        assertTrue(plan.anchors.size in 2..6)
        for (a in plan.anchors) {
            assertTrue(a !in missed)
            assertTrue(plan.leds.all { kotlin.math.abs(it - a) >= 4 })
        }
        // nothing missed: no plan; several strips: a strip that is not in view at all is skipped
        assertNull(RefinePlan.of(leds(100, emptySet()), 10f, emptyList(), config))
        val other = RefinePlan.of(leds(100, (50 until 100).toSet() + setOf(20)), 10f, listOf(50), config)!!
        assertEquals(listOf(20), other.leds.toList())
    }

    /** The 3D walk: only LEDs that still need work, those not seen in any view first, capped. */
    @Test
    fun planRestrictedToLedsThatNeedWork() {
        val missed = (0..2).toSet() + setOf(10, 11) + (40..59).toSet() + (95..99).toSet()
        // 10, 11 are located from other views; 97 has never been seen; 0, 1, 2, 98 were seen once
        val config = RefineConfig(mode = RefineMode.CODED, maxLeds = 3, only = setOf(0, 1, 2, 97, 98), preferred = setOf(97))
        val plan = RefinePlan.of(leds(100, missed), 10f, emptyList(), config)!!
        // 97 first, then the (shorter) end gap before the first found LED: 0..2 (3 LEDs) beats 95..98 (4)
        assertEquals(listOf(0, 1, 97), plan.leds.toList())
        assertEquals(2 + 4, config.copy(maxLeds = 15).maxFrames)
        assertNull(RefinePlan.of(leds(100, missed), 10f, emptyList(), config.copy(only = setOf(50, 70))))
    }

    @Test
    fun patternsLightOnlyTheMissedLedsAndDimAnchors() {
        val plan = RefinePlan(intArrayOf(5, 6, 30), intArrayOf(15, 60))
        val p = RefinePatterns(80, plan, 200, RefineConfig().anchorRgb)
        assertEquals(2 + 2, p.steps.size) // codes 1..3: 2 bits
        val on = p.frame(RefineStep.On)
        val off = p.frame(RefineStep.Off)
        for (i in 0 until 80) {
            when (i) {
                5, 6, 30 -> { assertEquals(0xC8C8C8, on[i]); assertEquals(0, off[i]) }
                15, 60 -> { assertEquals(on[i], off[i]); assertTrue(on[i] != 0 && (on[i] shr 16) == 0) } // dim blue, no red
                else -> { assertEquals(0, on[i]); assertEquals(0, off[i]) }
            }
        }
        for (b in 0 until plan.bits) {
            val f = p.frame(RefineStep.Bit(b))
            plan.leds.forEachIndexed { j, i -> assertEquals((plan.code(j) shr b) and 1 == 1, f[i] != 0) }
            assertEquals(off[15], f[15])
        }
    }

    private val dim = mapOf(20 to 0.1f, 21 to 0.15f, 45 to 0.2f, 46 to 0.08f, 47 to 0.25f, 90 to 0.12f, 110 to 0.3f, 111 to 0.1f, 130 to 0.18f, 131 to 0.2f, 132 to 0.12f)
    private val hidden = setOf(60, 61, 62)
    private val visible = (0 until 150).toSet() - hidden

    /** Partly hidden LEDs the capture misses are found by the refine step; fully hidden ones stay estimated. */
    @Test
    fun findsPartlyHiddenLeds() = runTest(timeout = 10.minutes) {
        val cam = VirtualCameraConfig(noise = 4f, dimmed = dim, occluded = hidden)
        val base = simulate(Sim(LayoutShape.ZIGZAG, cam, CalibrationConfig()), visible)
        val run = simulate(Sim(LayoutShape.ZIGZAG, cam, CalibrationConfig(refineMissing = true, refine = CODED)), visible)
        val before = run.beforeAccuracy!!
        val after = run.accuracy!!
        // the default is unchanged by the switch, and misses most dim LEDs
        assertEquals(base.accuracy!!.foundFraction, before.foundFraction)
        assertEquals(11, base.frames)
        assertTrue("before $before", before.foundFraction < 0.95f)
        val r = run.refine!!
        assertTrue(r.summary(), r.tried >= 10)
        assertEquals(1f, after.foundFraction)
        assertEquals(0, after.wrongFound)
        assertTrue("after $after", after.maxError < 1f)
        // frames: on, off, ceil(log2(n + 1)) bits
        assertEquals(2 + CalibrationPatterns.bitsFor(r.tried + 1), r.frames)
        // fully hidden LEDs are not "found" somewhere
        for (i in hidden) assertTrue(run.result!!.leds[i].estimated)
        assertEquals(run.result!!.stats.recovered, r.recovered)
        assertEquals(r.recovered, run.result!!.leds.count { !it.estimated } - run.before!!.leds.count { !it.estimated })
    }

    /** The phone moved by several pixels between the capture and the refine step: the anchors show it, and it is compensated. */
    @Test
    fun compensatesAShiftSinceTheCapture() = runTest(timeout = 10.minutes) {
        val cam = VirtualCameraConfig(noise = 4f, dimmed = dim, occluded = hidden)
        // capture ~1.0-2.9 s, decoding 1 s, refine from ~3.9 s; the view moves 7 px at 3.1-3.5 s
        val trace = { t: Double ->
            val u = ((t - 3.1) / 0.4).coerceIn(0.0, 1.0)
            tremor(t) + CameraPose((6.0 * u).toFloat(), (-3.5 * u).toFloat())
        }
        val run = simulate(Sim(LayoutShape.SPIRAL, cam, CalibrationConfig(refineMissing = true, refine = CODED), trace = trace, refineDelayMillis = 1_000), visible)
        val r = run.refine!!
        assertNotNull(r.summary(), r.shift)
        assertTrue(r.summary(), hypot(r.shift!!.dx - 6f, r.shift!!.dy + 3.5f) < 1f)
        assertEquals(r.summary(), 1f, run.accuracy!!.foundFraction)
        assertEquals(0, run.accuracy!!.wrongFound)
    }

    /** The phone turned (rolled) before the refine step: the anchors disagree, nothing is merged. */
    @Test
    fun aTurnedPhoneMergesNothing() = runTest(timeout = 10.minutes) {
        val cam = VirtualCameraConfig(noise = 4f, dimmed = dim, occluded = hidden)
        val trace = { t: Double ->
            val u = ((t - 3.1) / 0.4).coerceIn(0.0, 1.0)
            CameraPose(0f, 0f, (Math.toRadians(4.0) * u).toFloat())
        }
        val run = simulate(Sim(LayoutShape.SPIRAL, cam, CalibrationConfig(refineMissing = true, refine = CODED), trace = trace, refineDelayMillis = 1_000), visible)
        val r = run.refine!!
        assertEquals(r.summary(), 0, r.recovered)
        assertTrue(r.summary(), r.message!!.contains("moved or turned"))
        // tried twice
        assertEquals(2 * (2 + CalibrationPatterns.bitsFor(r.tried + 1)), r.frames)
        assertEquals(run.before!!.leds, run.result!!.leds)
    }

    /** Nothing missed: the refine step shows nothing and costs nothing. */
    @Test
    fun nothingMissedNothingShown() = runTest(timeout = 10.minutes) {
        val run = simulate(Sim(LayoutShape.ZIGZAG, VirtualCameraConfig(noise = 3f), CalibrationConfig(refineMissing = true, refine = CODED)))
        val r = run.refine!!
        assertEquals(0, r.tried)
        assertEquals(0, r.frames)
        assertEquals(11, run.frames)
        assertFalse(run.result!!.leds.any { it.estimated })
    }

    /** With colour patterns too (and the dim LEDs a colour capture misses as well). */
    @Test
    fun worksAfterAColourCapture() = runTest(timeout = 10.minutes) {
        val cam = VirtualCameraConfig(noise = 4f, dimmed = dim, occluded = hidden, color = de.soerface.raumlicht.calibration.sim.ColorCameraConfig())
        val run = simulate(Sim(LayoutShape.FREEFORM, cam, CalibrationConfig(colorPatterns = true, refineMissing = true, refine = CODED)), visible)
        assertTrue(run.refine!!.summary(), run.refine!!.recovered >= 8)
        assertTrue(run.accuracy!!.foundFraction >= min(1f, run.beforeAccuracy!!.foundFraction + 0.05f))
        assertEquals(0, run.accuracy!!.wrongFound)
    }
}
