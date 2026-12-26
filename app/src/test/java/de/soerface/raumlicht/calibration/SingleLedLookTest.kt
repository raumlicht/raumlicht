package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.CaptureSimSupport.Sim
import de.soerface.raumlicht.calibration.CaptureSimSupport.simulate
import de.soerface.raumlicht.calibration.DarkRoomTest.Companion.tremor
import de.soerface.raumlicht.calibration.sim.CameraPose
import de.soerface.raumlicht.calibration.sim.VirtualCamera
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.sim.LayoutShape
import de.soerface.raumlicht.wled.sim.VirtualLayout
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.time.Duration.Companion.minutes

/** The single-LED look for missed LEDs ([SingleLedLook], [SinglePlan], [SingleLedDetector]); issue #6. */
class SingleLedLookTest {
    /** A straight strip of [n] LEDs 10 px apart; [missed] estimated. */
    private fun line(n: Int, missed: Set<Int>) = (0 until n).map { DetectedLed(it, 20f + 10f * it, 100f, if (it in missed) 0f else 1f, it in missed) }

    /**
     * A coiled strip seen from above (anselm's picture in issue #6): [n] LEDs on a tight spiral
     * of [turns] turns whose rings lie [ringPx] apart, so LEDs of neighbouring rings overlap.
     */
    private fun coil(n: Int = 139, turns: Float = 5f, radius: Float = 50f, ringPx: Float = 1.5f, cx: Float = 240f, cy: Float = 320f): List<Pair<Float, Float>> =
        (0 until n).map { i ->
            val t = i / (n - 1f) * turns
            val a = 2 * PI * t
            val r = radius - ringPx * t
            (cx + r * cos(a)).toFloat() to (cy + r * sin(a)).toFloat()
        }

    private fun coilLeds(missed: Set<Int>) = coil().mapIndexed { i, (x, y) -> DetectedLed(i, x, y, if (i in missed) 0f else 1f, i in missed) }

    // --- which LEDs light per frame ---

    @Test
    fun scatteredMissedLedsWithNarrowRegionsShareFrames() {
        // single missed LEDs far apart along a straight strip: found neighbours on both sides
        val missed = setOf(10, 30, 50, 70, 90)
        val plan = SinglePlan.of(line(100, missed), 10f, emptyList(), RefineConfig())!!
        assertEquals(missed.toList(), plan.targets.sorted())
        // each region: around a found neighbour 1 LED away, (1.3 + 1) spacings
        for (t in missed) assertEquals(23f, plan.regions.getValue(t).r, 0.01f)
        // 5 LEDs, at most 4 per frame: 2 frames instead of 5
        assertEquals(2, plan.groups.size)
        assertEquals(5, plan.groups.sumOf { it.size })
        for (g in plan.groups) {
            for (a in g) for (b in g) if (a != b) {
                assertTrue(abs(a - b) >= SinglePlan.MIN_INDEX_GAP)
                val ra = plan.regions.getValue(a)
                val rb = plan.regions.getValue(b)
                assertTrue(hypot(ra.x - rb.x, ra.y - rb.y) > ra.r + rb.r)
            }
        }
        // the clock: found LEDs, not next to a missed one, spread out
        assertTrue(plan.markers.size >= 3)
        for (m in plan.markers) assertTrue(missed.none { abs(it - m) <= 2 })
    }

    @Test
    fun neighboursAlongTheStripOrInThePictureLightAlone() {
        // a gap of three: close along the strip and in the picture
        val plan = SinglePlan.of(line(100, setOf(40, 41, 42)), 10f, emptyList(), RefineConfig())!!
        assertEquals(3, plan.groups.size)
        assertTrue(plan.groups.all { it.size == 1 })
        // a coiled strip: LEDs far apart along the strip lie next to each other in the picture, so
        // where the found LEDs are says little about where a missed one is: one at a time
        val missed = (0 until 139).filter { it % 7 == 3 }.toSet()
        val leds = coilLeds(missed)
        assertTrue(SinglePlan.overlapping(leds, 10f))
        val coiled = SinglePlan.of(leds, 10f, emptyList(), RefineConfig())!!
        assertEquals(missed.size, coiled.targets.size)
        assertTrue(coiled.groups.all { it.size == 1 })
        assertTrue(!SinglePlan.overlapping(line(100, missed), 10f))
        // a long gap or the end of a strip: the region is too wide to share a frame
        val ends = SinglePlan.of(line(100, (0..9).toSet() + setOf(50)), 10f, emptyList(), RefineConfig())!!
        assertEquals(11, ends.targets.size)
        for (g in ends.groups) if (g.any { it < 6 }) assertEquals(1, g.size)
    }

    @Test
    fun planLimitsAndThe3DRestriction() {
        val missed = (0..2).toSet() + setOf(10, 11) + (40..59).toSet() + (95..99).toSet()
        // 2D: every gap, however long, shortest first, up to singleMaxLeds
        val all = SinglePlan.of(line(100, missed), 10f, emptyList(), RefineConfig())!!
        assertEquals(missed, all.targets.toSet())
        val few = SinglePlan.of(line(100, missed), 10f, emptyList(), RefineConfig(singleMaxLeds = 5))!!
        assertEquals(listOf(10, 11, 0, 1, 2), few.targets.toList())
        // 3D: only LEDs that need work, preferred first, gaps limited as configured
        val walk = RefineConfig(singleMaxLeds = 3, singleMaxGap = 16, singleBeyondEnds = 4, only = setOf(0, 1, 2, 45, 97, 98), preferred = setOf(97))
        assertEquals(listOf(97, 0, 1), SinglePlan.of(line(100, missed), 10f, emptyList(), walk)!!.targets.toList())
        // nothing missed, or too few found for the clock
        assertNull(SinglePlan.of(line(100, emptySet()), 10f, emptyList(), RefineConfig()))
        assertNull(SinglePlan.of(line(5, setOf(0, 1, 2)), 10f, emptyList(), RefineConfig()))
        // frames announced at most: dark, clock, one per LED, the end, a second chance for a quarter
        assertEquals(2 + 15 + 1 + 4 + 1, RefineConfig(singleMaxLeds = 15).maxFrames)
    }

    @Test
    fun framesAvoidLightingATargetNextToAClockLedThatIsOff() {
        val leds = line(100, setOf(20, 60))
        val regions = mapOf(20 to SinglePlan.Region(210f, 100f, 23f), 60 to SinglePlan.Region(610f, 100f, 23f))
        // clock LED 0 near LED 60, clock 1 near LED 20, clock 2 far from both
        val clock = listOf(620f to 100f, 200f to 100f, 900f to 100f)
        val order = SinglePlan.order(listOf(intArrayOf(20), intArrayOf(60)), regions, leds, clock, 10f)
        // frame 0 lights clock 0: 60 would light clock 1? no: 20 is near clock 1, which is off: 60 is near clock 0 (on): 60 first
        assertEquals(listOf(60, 20), order.map { it[0] })
        // frame 1 lights clock 1, next to LED 20
    }

    @Test
    fun theClockTellsCleanFramesAndCountsFrames() {
        assertEquals(0, SingleLedLook.clockPhase(floatArrayOf(0.95f, 0.05f, 0.1f)))
        assertEquals(2, SingleLedLook.clockPhase(floatArrayOf(0.0f, 0.1f, 1.2f)))
        // exposed while switching from phase 0 to 1: both half on
        assertNull(SingleLedLook.clockPhase(floatArrayOf(0.5f, 0.5f, 0f)))
        assertNull(SingleLedLook.clockPhase(floatArrayOf(0.9f, 0.8f, 0f)))
        assertNull(SingleLedLook.clockPhase(floatArrayOf(0f, 0f, 0f)))
        // of two clean frames the one with less of the other clock LEDs is taken
        assertTrue(SingleLedLook.impurity(floatArrayOf(1f, 0.02f, 0f), 0) < SingleLedLook.impurity(floatArrayOf(0.9f, 0.15f, 0f), 0))
        // the clock goes 2 -> 0: the next frame; 0 -> 2: one frame was never seen cleanly
        assertEquals(0, SingleLedLook.advance(-1, 2, 0))
        assertEquals(5, SingleLedLook.advance(4, 1, 2))
        assertEquals(6, SingleLedLook.advance(4, 1, 0))
    }

    // --- finding a lit LED against the dark frame ---

    private fun blob(img: GrayImage, x: Float, y: Float, peak: Float, sigma: Float = 1.4f) {
        for (yy in 0 until img.height) for (xx in 0 until img.width) {
            val d2 = (xx - x) * (xx - x) + (yy - y) * (yy - y)
            img.data[yy * img.width + xx] += peak * exp(-d2 / (2 * sigma * sigma))
        }
    }

    private fun noisy(w: Int, h: Int, seed: Int): GrayImage {
        val r = java.util.Random(seed.toLong())
        return GrayImage(w, h, FloatArray(w * h) { 20f + 2f * r.nextGaussian().toFloat() })
    }

    @Test
    fun aSingleLitLedIsFoundEvenOnTopOfOverlappingNeighbours() {
        // the dark frame has the whole coil off; the lit LED sits 2 px from where other LEDs (now dark) are
        val dark = noisy(120, 100, 1)
        val frame = noisy(120, 100, 2)
        blob(frame, 61.3f, 40.6f, 120f)
        val diff = SingleLedDetector.difference(frame, dark, 0, 0)
        val r = SingleLedDetector.single(diff, 15f, 6f)
        r as SingleLedDetector.Single.Found
        assertTrue("${r.blob.x}, ${r.blob.y}", hypot(r.blob.x - 61.3f, r.blob.y - 40.6f) < 0.3f)
        // nothing lit: dark
        assertEquals(SingleLedDetector.Single.Dark, SingleLedDetector.single(SingleLedDetector.difference(noisy(120, 100, 3), dark, 0, 0), 15f, 6f))
        // a second spot nearly as bright far away (a reflection, a LED that should be off): ambiguous
        blob(frame, 20f, 80f, 90f)
        assertEquals(SingleLedDetector.Single.Ambiguous, SingleLedDetector.single(SingleLedDetector.difference(frame, dark, 0, 0), 15f, 6f))
    }

    @Test
    fun theLitClockLedsGlowAndADriftAreTakenOut() {
        val dark = noisy(120, 100, 1)
        // the clock LED's glow as in the clock frame, at (30, 30)
        val clockFrame = dark.copy().also { blob(it, 30f, 30f, 150f) }
        val d = clockFrame - dark
        val px = ArrayList<Int>()
        val vs = ArrayList<Float>()
        for (y in 20..40) for (x in 20..40) {
            px += y * 120 + x
            vs += d[x, y]
        }
        val glow = SingleLedDetector.Patch(px.toIntArray(), vs.toFloatArray())
        // the view drifted by (3, -2): the clock LED and the target moved with it; the background too
        val frame = noisy(120, 100, 5).also { blob(it, 33f, 28f, 150f); blob(it, 37f, 33f, 60f) }
        val diff = SingleLedDetector.difference(frame, dark, 3, -2, listOf(glow to 1f))
        val r = SingleLedDetector.single(diff, 12f, 6f) as SingleLedDetector.Single.Found
        assertTrue("${r.blob.x}, ${r.blob.y}", hypot(r.blob.x - 37f, r.blob.y - 33f) < 0.5f)
    }

    @Test
    fun severalLitLedsAreFoundInTheirOwnRegions() {
        val dark = noisy(200, 100, 1)
        val frame = noisy(200, 100, 2).also { blob(it, 30f, 50f, 100f); blob(it, 150f, 52f, 40f) }
        val diff = SingleLedDetector.difference(frame, dark, 0, 0)
        val a = SingleLedDetector.near(diff, 28f, 50f, 20f, 12f, 8f)!!
        val b = SingleLedDetector.near(diff, 140f, 50f, 20f, 12f, 8f)!!
        assertTrue(hypot(a.x - 30f, a.y - 50f) < 0.3f)
        assertTrue(hypot(b.x - 150f, b.y - 52f) < 0.5f)
        assertNull(SingleLedDetector.near(diff, 90f, 50f, 20f, 12f, 8f))
    }

    // --- merging ---

    @Test
    fun recoveredLedsBecomeSeenAndTheRestIsInterpolatedAgain() {
        val missed = setOf(10, 11, 12)
        val leds = line(30, missed)
        val ref = GrayImage(400, 200)
        val map = LedMap(ledCount = 30, imageWidth = 400, imageHeight = 200, leds = leds.map { MappedLed(it.index, (it.x + 0.5f) / 400, (it.y + 0.5f) / 200, it.confidence, it.estimated) })
        val stats = CalibrationStats(30, 27, 3, 0, 0f, 0f, 10f)
        val result = CalibrationResult(map, null, stats, leds, ref, emptyMap())
        val merged = RefineMissing.merge(result, mapOf(11 to floatArrayOf(131f, 104f, 0.5f)), 3, CalibrationConfig())
        assertTrue(!merged.leds[11].estimated)
        assertEquals(131f, merged.leds[11].x, 0.01f)
        assertTrue(merged.leds[10].estimated && merged.leds[12].estimated)
        assertEquals(28, merged.stats.found)
        assertEquals(1, merged.stats.recovered)
        assertEquals(3, merged.stats.refineTried)
        assertTrue(!merged.map!!.leds[11].estimated)
    }

    // --- end to end, in the simulation ---

    /** A coiled strip in the picture (from [coil]): the capture misses a good part of it. */
    private fun coilCamera(config: VirtualCameraConfig): VirtualCamera {
        val pts = coil()
        return VirtualCamera(VirtualLayout(LayoutShape.SPIRAL, pts.map { VirtualLayout.Point(it.first, it.second) }, 3.3f), config, pts)
    }

    /** The inner rings of the coil lie under the outer ones: partly hidden. */
    private val coilDim = (0 until 139).filter { it >= 70 && it % 3 != 0 }.associateWith { 0.1f + 0.05f * (it % 4) }

    /**
     * Issue #6: in a coil the coded second look had nothing to do ("no missed LED near found
     * ones": no found LED is far enough from every missed one to serve as an anchor), so "Look
     * again" did nothing; the single-LED look finds nearly all of them.
     */
    @Test
    fun aCoiledStripGetsItsMissedLedsOneByOne() = runTest(timeout = 10.minutes) {
        fun cam() = coilCamera(VirtualCameraConfig(noise = 3f, dimmed = coilDim))
        val base = simulate(Sim(virtual = cam(), config = CalibrationConfig()))
        val coded = simulate(Sim(virtual = cam(), config = CalibrationConfig(refineMissing = true, refine = RefineConfig(mode = RefineMode.CODED))))
        println("coded: ${coded.refine!!.summary()}")
        assertEquals(RefineIssue.NOTHING_TO_LOOK_FOR, coded.refine!!.issue)
        assertEquals(0, coded.refine!!.frames)
        val run = simulate(Sim(virtual = cam(), config = CalibrationConfig(refineMissing = true)))
        val before = run.beforeAccuracy!!
        val after = run.accuracy!!
        val r = run.refine!!
        println("coil: default ${base.accuracy}, before $before, after $after; ${r.summary()}")
        assertEquals(base.accuracy!!.foundFraction, before.foundFraction)
        assertTrue("before $before", before.foundFraction < 0.95f)
        assertTrue(r.summary(), r.recovered >= 0.85f * r.tried)
        assertTrue("after $after", after.foundFraction >= before.foundFraction + 0.8f * r.tried / 139f - 0.001f)
        assertEquals(before.wrongFound, after.wrongFound)
        // about 0.1 s per missed LED (30 fps, 3 camera frames each), plus the dark and clock frames
        assertTrue(r.summary(), r.millis < 1_000 + 130.0 * r.tried)
    }

    private val dim = mapOf(20 to 0.1f, 21 to 0.15f, 45 to 0.2f, 46 to 0.08f, 47 to 0.25f, 90 to 0.12f, 110 to 0.3f, 111 to 0.1f, 130 to 0.18f, 131 to 0.2f, 132 to 0.12f)
    private val hidden = setOf(60, 61, 62)
    private val visible = (0 until 150).toSet() - hidden

    /** Partly hidden LEDs on a flat strip: found one by one (or a few at a time); fully hidden ones stay estimated. */
    @Test
    fun findsPartlyHiddenLeds() = runTest(timeout = 10.minutes) {
        val cam = VirtualCameraConfig(noise = 4f, dimmed = dim, occluded = hidden)
        val run = simulate(Sim(LayoutShape.ZIGZAG, cam, CalibrationConfig(refineMissing = true)), visible)
        val r = run.refine!!
        println("zigzag: before ${run.beforeAccuracy}, after ${run.accuracy}; ${r.summary()}")
        assertTrue(r.summary(), r.tried >= 10)
        assertEquals(r.summary(), 1f, run.accuracy!!.foundFraction)
        assertEquals(0, run.accuracy!!.wrongFound)
        assertTrue("${run.accuracy}", run.accuracy!!.maxError < 1f)
        for (i in hidden) assertTrue(run.result!!.leds[i].estimated)
        assertEquals(run.result!!.stats.recovered, r.recovered)
        // the frames: dark, clock, the groups, the end (none needed a second chance)
        assertTrue(r.summary(), r.frames <= 3 + r.tried)
    }

    /** The phone moved by several pixels between the capture and the look: the clock LEDs show it, and it is compensated. */
    @Test
    fun compensatesAShiftSinceTheCapture() = runTest(timeout = 10.minutes) {
        val cam = VirtualCameraConfig(noise = 4f, dimmed = dim, occluded = hidden)
        val trace = { t: Double ->
            val u = ((t - 3.1) / 0.4).coerceIn(0.0, 1.0)
            tremor(t) + CameraPose((6.0 * u).toFloat(), (-3.5 * u).toFloat())
        }
        val run = simulate(Sim(LayoutShape.SPIRAL, cam, CalibrationConfig(refineMissing = true), trace = trace, refineDelayMillis = 1_000), visible)
        val r = run.refine!!
        println("shift: ${r.summary()}, ${run.accuracy}, ${r.shift}")
        assertNotNull(r.summary(), r.shift)
        // since the capture's first frame: the 7 px move plus the hand's tremor
        assertTrue(r.summary(), hypot(r.shift!!.dx - 6f, r.shift!!.dy + 3.5f) < 2.5f)
        assertEquals(r.summary(), 1f, run.accuracy!!.foundFraction)
        assertEquals(0, run.accuracy!!.wrongFound)
    }

    /** The phone turned (rolled) before the look: the clock LEDs disagree, nothing is merged. */
    @Test
    fun aTurnedPhoneMergesNothing() = runTest(timeout = 10.minutes) {
        val cam = VirtualCameraConfig(noise = 4f, dimmed = dim, occluded = hidden)
        val trace = { t: Double ->
            val u = ((t - 3.1) / 0.4).coerceIn(0.0, 1.0)
            CameraPose(0f, 0f, (Math.toRadians(4.0) * u).toFloat())
        }
        val run = simulate(Sim(LayoutShape.SPIRAL, cam, CalibrationConfig(refineMissing = true), trace = trace, refineDelayMillis = 1_000), visible)
        val r = run.refine!!
        println("turned: ${r.summary()}")
        assertEquals(r.summary(), 0, r.recovered)
        assertEquals(r.summary(), RefineIssue.MOVED, r.issue)
        assertEquals(RefineIssue.MOVED, r.issueShown)
        assertEquals(run.before!!.leds, run.result!!.leds)
    }

    /** Nothing missed: the look shows nothing and costs nothing. */
    @Test
    fun nothingMissedNothingShown() = runTest(timeout = 10.minutes) {
        val run = simulate(Sim(LayoutShape.ZIGZAG, VirtualCameraConfig(noise = 3f), CalibrationConfig(refineMissing = true)))
        val r = run.refine!!
        assertEquals(0, r.tried)
        assertEquals(0, r.frames)
        assertEquals(RefineIssue.NOTHING_MISSED, r.issue)
        assertEquals(11, run.frames)
    }
}
