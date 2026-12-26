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

    /**
     * A reflection beside the LED (on the surface the strip lies on) widens its glow to one side:
     * the position is the LED's bright core, not the centroid of the whole glow, and the spot
     * is flagged (#6, anselm: "some LEDs were found further out than they really are").
     */
    @Test
    fun aReflectionHaloToOneSideDoesNotPullThePositionOutwards() {
        val dark = noisy(120, 100, 1)
        val frame = noisy(120, 100, 2).also {
            blob(it, 60f, 50f, 120f)
            // the reflection: wide and dimmer, 5 px to the right
            blob(it, 65f, 50f, 55f, sigma = 3.5f)
        }
        val diff = SingleLedDetector.difference(frame, dark, 0, 0)
        val r = SingleLedDetector.single(diff, 15f, 6f) as SingleLedDetector.Single.Found
        assertTrue("${r.blob.x}, ${r.blob.y}", hypot(r.blob.x - 60f, r.blob.y - 50f) < 1f)
        // the whole glow's centroid lies well to the right: flagged
        assertTrue("${r.blob.halo}", r.blob.halo > maxOf(1.5f, SingleLedDetector.HALO_FLAG * 6f))
        val wide = CalibrationDecoder.glowCentroid(diff, 60f, 50f, 0.7f * 6f, 15f)!!
        assertTrue("the old centroid ${wide[0]}", wide[0] - 60f > r.blob.x - 60f + 0.5f)
        // a clean LED: no halo
        val clean = SingleLedDetector.single(SingleLedDetector.difference(noisy(120, 100, 4).also { blob(it, 60f, 50f, 120f) }, dark, 0, 0), 15f, 6f) as SingleLedDetector.Single.Found
        assertTrue("${clean.blob.halo}", clean.blob.halo < 1f)
    }

    /** A found LED must fit between its strip neighbours: a spot on the surface beside the strip does not. */
    @Test
    fun aSpotBesideTheStripDoesNotFitBetweenItsNeighbours() {
        val leds = line(30, setOf(10, 11, 12))
        // 11 between 9 and 13 (40 px apart): on the line fits, 3 spacings beside it does not
        assertTrue(SingleLedLook.fitsNeighbours(leds, 11, 130f, 101f, 9, 13, 10f))
        assertTrue(SingleLedLook.fitsNeighbours(leds, 11, 131f, 108f, 9, 13, 10f))
        assertTrue(!SingleLedLook.fitsNeighbours(leds, 11, 130f, 130f, 9, 13, 10f))
        // beyond the end of the gap, along the strip: not between them either
        assertTrue(!SingleLedLook.fitsNeighbours(leds, 11, 175f, 100f, 9, 13, 10f))
        // far from both: no
        assertTrue(!SingleLedLook.fitsNeighbours(leds, 11, 300f, 100f, 9, 13, 10f))
        // one neighbour only (the strip's end): near it is enough
        assertTrue(SingleLedLook.fitsNeighbours(leds, 11, 130f, 120f, 9, null, 10f))
        // the strip runs looser here than the median spacing (its loose end around a reel): its own spacing counts
        val loose = (0 until 10).map { DetectedLed(it, 20f + 40f * it, 100f, 1f, it == 5) }
        assertTrue(SingleLedLook.fitsNeighbours(loose, 5, 222f, 103f, 4, 6, 10f))
        assertTrue(!SingleLedLook.fitsNeighbours(loose, 5, 220f, 160f, 4, 6, 10f))
    }

    // --- the clock ---

    @Test
    fun clockCandidatesAreIsolatedFoundLeds() {
        // a line with a second strip piece crossing near LED 25 (another found LED within 2 spacings of it)
        val base = line(40, setOf(5, 6))
        val leds = base.map { if (it.index >= 30) DetectedLed(it.index, 20f + 10f * 25 + 3f, 100f + 8f + 10f * (it.index - 30), 1f, false) else it }
        val found = BooleanArray(leds.size) { !leds[it].estimated }
        val crowd = SinglePlan.crowding(leds, found, leds.indices.filter { found[it] }, 10f)
        assertEquals(0, crowd.getValue(15))
        assertTrue(crowd.getValue(25) > 0)
        // unsure: counts as crowded
        val unsure = leds.mapIndexed { i, l -> if (i == 15) DetectedLed(i, l.x, l.y, 0.3f, false) else l }
        assertEquals(1, SinglePlan.crowding(unsure, found, listOf(15), 10f).getValue(15))
        val m = SinglePlan.markers(leds, found, listOf(5, 6), emptyMap(), 10f)
        assertTrue(m.joinToString(), m.size >= 3)
        // the isolated ones come first (among those lit first)
        val lit = m.take(SinglePlan.MARKER_CANDIDATES)
        val firstCrowded = lit.indexOfFirst { crowd.getValue(it) > 0 }
        assertTrue(m.joinToString(), firstCrowded == -1 || lit.drop(firstCrowded).all { crowd.getValue(it) > 0 })
    }

    @Test
    fun theViewIsFittedFromTheClockLedsThatAgree() {
        // a re-aimed phone: shifted (30, -20), turned 4°, 5 % nearer; two clock LEDs the capture placed a spacing off
        val truth = ViewFit(1.05f * cos(Math.toRadians(4.0)).toFloat(), 1.05f * sin(Math.toRadians(4.0)).toFloat(), 30f, -20f)
        val p = listOf(100f to 100f, 300f to 120f, 200f to 300f, 120f to 260f, 280f to 280f, 200f to 180f)
        val q = p.mapIndexed { k, (x, y) -> (truth.x(x, y) + if (k == 1) 8f else 0f) to (truth.y(x, y) + if (k == 4) -9f else 0f) }
        val (fit, agree) = ViewFit.robust(p, q, 3f)!!
        assertEquals(listOf(0, 2, 3, 5), agree)
        assertEquals(4f, fit.degrees, 0.05f)
        assertEquals(1.05f, fit.scale, 0.002f)
        val (bx, by) = fit.inverse(truth.x(150f, 220f), truth.y(150f, 220f))
        assertEquals(150f, bx, 0.05f)
        assertEquals(220f, by, 0.05f)
        // a plain shift stays a plain shift
        val (shift, all) = ViewFit.robust(p, p.map { (x, y) -> (x + 5f) to (y - 2f) }, 3f)!!
        assertEquals(6, all.size)
        assertEquals(0f, shift.degrees, 0.01f)
        assertEquals(5f, shift.tx, 0.01f)
        // composed views: first g, then f
        val g = ViewFit(0.6f, 0f, 40f, -10f)
        val f = ViewFit(cos(0.1).toFloat(), sin(0.1).toFloat(), 5f, 7f)
        val h = f.after(g)
        assertEquals(f.x(g.x(120f, 80f), g.y(120f, 80f)), h.x(120f, 80f), 0.01f)
        assertEquals(f.y(g.x(120f, 80f), g.y(120f, 80f)), h.y(120f, 80f), 0.01f)
                // no three agree: no view
        assertNull(ViewFit.robust(p.take(4), listOf(0f to 0f, 50f to 0f, 0f to 70f, 33f to 33f), 3f))
    }

    /** In a coil the capture may put a short run of LEDs at the spot of the next winding: they do not fit the strip. */
    @Test
    fun foundLedsThatJumpAwayFromTheStripAreSuspects() {
        val leds = line(40, setOf()).map { if (it.index in 20..22) DetectedLed(it.index, it.x, it.y + 60f, 1f, false) else it }
        assertEquals(setOf(20, 21, 22), SinglePlan.suspects(leds, 10f, emptyList()))
        // a strip that just bends is fine
        val bend = line(40, setOf()).map { if (it.index >= 20) DetectedLed(it.index, 20f + 10f * 20, 100f + 10f * (it.index - 20), 1f, false) else it }
        assertTrue(SinglePlan.suspects(bend, 10f, emptyList()).isEmpty())
        // a long run is not a misplaced few (which side is wrong cannot be told)
        val long = line(40, setOf()).map { if (it.index in 10..25) DetectedLed(it.index, it.x, it.y + 60f, 1f, false) else it }
        assertTrue(SinglePlan.suspects(long, 10f, emptyList()).isEmpty())
        // across a strip break: not compared
        assertTrue(SinglePlan.suspects(leds, 10f, listOf(20)).isEmpty())
    }

    /**
     * Found LEDs much farther from their found neighbours than the strip's spacing (the strip
     * runs loose there, or the capture placed them on a reflection): poor clock LEDs, and
     * looked at alone again (#6).
     */
    @Test
    fun ledsFarFromTheirNeighboursAreLoose() {
        // LEDs 0..9 on a wide ring (8 spacings apart), the rest a tight line
        val leds = (0 until 40).map { i ->
            if (i < 10) DetectedLed(i, 200f + 160f * cos(i * 0.5).toFloat(), 200f + 160f * sin(i * 0.5).toFloat(), 1f, false)
            else DetectedLed(i, 100f + 10f * i, 380f, 1f, false)
        }
        val loose = SinglePlan.looseLeds(leds, 10f)
        assertEquals((0 until 10).toSet(), loose)
        val found = BooleanArray(leds.size) { true }
        val crowd = SinglePlan.crowding(leds, found, leds.indices.toList(), 10f)
        assertTrue(crowd.getValue(3) >= SinglePlan.LOOSE_PENALTY)
        assertEquals(0, crowd.getValue(25))
        // the clock candidates come from the tight part first
        val m = SinglePlan.markers(leds, found, listOf(30), emptyMap(), 10f)
        assertTrue(m.joinToString(), m.first() >= 10)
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
        // (a found LED that did not fit the strip may even be put right)
        assertTrue("before $before, after $after", after.wrongFound <= before.wrongFound)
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

    /**
     * anselm's first run (#6): a coiled strip, phone steady, yet "the clock LEDs moved against
     * each other" after 2 frames. In a coil the capture's position of a clock LED can be its
     * neighbour's glow: here four of the clock candidates sit a spacing off where the capture
     * put them. The steady gyroscope says the phone did not turn: they are dropped (or the shift
     * left as it was), and the look runs.
     */
    @Test
    fun clockLedsPlacedWronglyInACoilDoNotStopTheLook() = runTest(timeout = 10.minutes) {
        fun cam() = coilCamera(VirtualCameraConfig(noise = 3f, dimmed = coilDim))
        val contaminated = ArrayList<Int>()
        val contaminate = { r: CalibrationResult ->
            val spacing = r.stats.medianSpacingPx
            val plan = SinglePlan.of(r.leds, spacing, emptyList(), RefineConfig())!!
            val bad = plan.markers.take(4)
            contaminated += bad
            val leds = r.leds.map { l ->
                if (l.index !in bad) return@map l
                // a spacing off, each its own way (away from its nearest found LED in another
                // ring, so that it stays a clock candidate)
                val o = r.leds.filter { !it.estimated && abs(it.index - l.index) > 2 }.minBy { hypot(it.x - l.x, it.y - l.y) }
                val d = hypot(o.x - l.x, o.y - l.y)
                DetectedLed(l.index, l.x - (o.x - l.x) / d * spacing, l.y - (o.y - l.y) / d * spacing, l.confidence, false)
            }
            CalibrationResult(r.map, r.failure, r.stats, leds, r.reference, r.shifts)
        }
        val run = simulate(Sim(virtual = cam(), config = CalibrationConfig(refineMissing = true), beforeRefine = contaminate))
        val r = run.refine!!
        println("contaminated clock $contaminated: ${r.summary()}; before ${run.beforeAccuracy}, after ${run.accuracy}")
        assertTrue(r.summary(), r.issue != RefineIssue.MOVED)
        // the clock candidates were the misplaced ones, and they disagreed
        assertTrue(r.summary(), Regex("disagreement ([0-9.]+) px").find(r.summary())!!.groupValues[1].toFloat() > 3f)
        assertTrue(r.summary(), r.frames > 2)
        assertTrue(r.summary(), r.recovered >= 0.8f * r.tried)
        // the details name the clock LEDs and how far they disagreed
        assertTrue(r.summary(), r.summary().contains("clock LEDs") && r.summary().contains("disagreement"))
    }

    /**
     * "Look again" after aiming the phone again (anselm, #6: the button did nothing when he did
     * not find the same spot): shifted, turned. The clock LEDs give the view, and what is found
     * is mapped back into the capture's picture.
     */
    @Test
    fun aPhoneAimedAgainIsFitted() = runTest(timeout = 10.minutes) {
        val cam = VirtualCameraConfig(noise = 4f, dimmed = dim, occluded = hidden)
        for (gyro in listOf(true, false)) {
            val trace = { t: Double ->
                val u = ((t - 3.1) / 0.4).coerceIn(0.0, 1.0)
                CameraPose((25.0 * u).toFloat(), (-15.0 * u).toFloat(), (Math.toRadians(4.0) * u).toFloat())
            }
            val run = simulate(Sim(LayoutShape.SPIRAL, cam, CalibrationConfig(refineMissing = true), trace = trace, gyro = gyro, refineDelayMillis = 1_000), visible)
            val r = run.refine!!
            println("aimed again (gyro $gyro): ${r.summary()}; ${run.accuracy}")
            assertNull(r.summary(), r.issue)
            assertTrue(r.summary(), r.recovered >= 0.7f * r.tried)
            assertTrue(r.summary(), r.summary().contains("turned"))
            assertEquals(r.summary(), 0, run.accuracy!!.wrongFound)
            assertTrue("${run.accuracy}", run.accuracy!!.maxError < 2f)
        }
    }

    /** "Look again" from farther away or nearer than the capture (with a shift and a small turn): the scale is found too. */
    @Test
    fun nearerOrFartherIsFitted() = runTest(timeout = 10.minutes) {
        val cam = VirtualCameraConfig(noise = 4f, dimmed = dim, occluded = hidden)
        for (scale in floatArrayOf(0.6f, 1.7f)) {
            val trace = { t: Double ->
                val u = ((t - 3.1) / 0.4).coerceIn(0.0, 1.0).toFloat()
                CameraPose(10f * u, -6f * u, (Math.toRadians(2.0) * u).toFloat(), 1f + (scale - 1f) * u)
            }
            val run = simulate(Sim(LayoutShape.ZIGZAG, cam, CalibrationConfig(refineMissing = true), trace = trace, refineDelayMillis = 1_000), visible)
            val r = run.refine!!
            println("scale $scale: ${r.summary()}; ${run.accuracy}")
            assertNull(r.summary(), r.issue)
            assertTrue(r.summary(), r.recovered >= 0.6f * r.tried)
            assertTrue(r.summary(), Regex("scale ([0-9.]+)").find(r.summary())!!.groupValues[1].toFloat().let { abs(it - scale) < 0.03f })
            assertEquals(r.summary(), 0, run.accuracy!!.wrongFound)
            assertTrue("${run.accuracy}", run.accuracy!!.maxError < 2f)
        }
    }

    /** Far too far away: nothing merged, and the Check step says to go nearer. */
    @Test
    fun farTooFarSaysGoNearer() = runTest(timeout = 10.minutes) {
        val cam = VirtualCameraConfig(noise = 4f, dimmed = dim, occluded = hidden)
        val trace = { t: Double -> CameraPose(0f, 0f, 0f, 1f - 0.75f * ((t - 3.1) / 0.4).coerceIn(0.0, 1.0).toFloat()) }
        val run = simulate(Sim(LayoutShape.ZIGZAG, cam, CalibrationConfig(refineMissing = true), trace = trace, refineDelayMillis = 1_000), visible)
        val r = run.refine!!
        println("far: ${r.summary()}")
        assertEquals(r.summary(), RefineIssue.TOO_FAR, r.issue)
        assertEquals(run.before!!.leds, run.result!!.leds)
    }

    /** Pointed elsewhere: the clock LEDs are not where they could be; nothing is merged, and the Check step says so. */
    @Test
    fun aPhonePointedElsewhereMergesNothing() = runTest(timeout = 10.minutes) {
        val cam = VirtualCameraConfig(noise = 4f, dimmed = dim, occluded = hidden)
        val trace = { t: Double ->
            val u = ((t - 3.1) / 0.4).coerceIn(0.0, 1.0)
            CameraPose((260.0 * u).toFloat(), 0f)
        }
        val run = simulate(Sim(LayoutShape.SPIRAL, cam, CalibrationConfig(refineMissing = true), trace = trace, refineDelayMillis = 1_000), visible)
        val r = run.refine!!
        println("elsewhere: ${r.summary()}")
        assertEquals(r.summary(), 0, r.recovered)
        assertEquals(r.summary(), RefineIssue.MOVED, r.issue)
        assertEquals(RefineIssue.MOVED, r.issueShown)
        assertEquals(run.before!!.leds, run.result!!.leds)
    }

    /**
     * anselm's quadrants (#6): in a coil the capture put a few LEDs at the spot of the next
     * winding. They do not fit the strip, are looked for alone and put right.
     */
    @Test
    fun ledsPlacedInTheWrongWindingArePutRight() = runTest(timeout = 10.minutes) {
        fun cam() = coilCamera(VirtualCameraConfig(noise = 3f, dimmed = coilDim))
        val truth = coil()
        val moved = 40..42
        val misplace = { r: CalibrationResult ->
            // onto the other side of the coil (half a winding further, another quadrant)
            val leds = r.leds.map { l -> if (l.index in moved) DetectedLed(l.index, truth[l.index + 14].first + 0.5f, truth[l.index + 14].second, 1f, false) else l }
            CalibrationResult(r.map, r.failure, r.stats, leds, r.reference, r.shifts)
        }
        val run = simulate(Sim(virtual = cam(), config = CalibrationConfig(refineMissing = true), beforeRefine = misplace))
        val r = run.refine!!
        println("misplaced: ${r.summary()}; ${run.accuracy}")
        assertTrue(r.summary(), r.suspects >= moved.count())
        assertTrue(r.summary(), r.relocated >= moved.count() - 1)
        // seen again where they are, or (not seen alone) estimated from their neighbours: no longer in the other quadrant
        // (half a winding, ~100 px, away; the rings lie 1.5 px apart, so a few px is the coil's own accuracy)
        for (i in moved) {
            val l = run.result!!.leds[i]
            assertTrue("$i at ${l.x}, ${l.y} (estimated ${l.estimated}), truth ${truth[i]}", hypot(l.x - truth[i].first, l.y - truth[i].second) < 4f)
        }
        assertEquals(r.relocated, run.result!!.stats.relocated)
    }

    /**
     * "Look again" (#6, reported twice as "does nothing"): all clock LEDs seen, yet no 3 agree,
     * because the capture placed the first candidates a spacing and a half off, each its own
     * way; the phone was aimed again (no steady gyroscope to fall back on). It looks at more
     * frames and more clock LEDs before giving up.
     */
    @Test
    fun cleanClockLedsAreFoundAmongWrongOnes() = runTest(timeout = 10.minutes) {
        fun cam() = coilCamera(VirtualCameraConfig(noise = 3f, dimmed = coilDim))
        val bad = ArrayList<Int>()
        val contaminate = { r: CalibrationResult ->
            val spacing = r.stats.medianSpacingPx
            // until every first candidate is one of them: each a spacing and a half off, its own way
            var leds = r.leds
            repeat(8) {
                val plan = SinglePlan.of(leds, spacing, emptyList(), RefineConfig())!!
                val fresh = plan.markers.take(SinglePlan.MARKER_CANDIDATES).filter { it !in bad }
                if (fresh.isEmpty()) return@repeat
                for (i in fresh) bad += i
                leds = leds.map { l ->
                    val k = bad.indexOf(l.index)
                    if (l.index !in fresh) l else DetectedLed(l.index, l.x + 1.5f * spacing * cos(k * 1.3).toFloat(), l.y + 1.5f * spacing * sin(k * 1.3).toFloat(), l.confidence, false)
                }
            }
            CalibrationResult(r.map, r.failure, r.stats, leds, r.reference, r.shifts)
        }
        val trace = { t: Double ->
            val u = ((t - 3.1) / 0.4).coerceIn(0.0, 1.0)
            CameraPose((12.0 * u).toFloat(), (6.0 * u).toFloat())
        }
        val run = simulate(Sim(virtual = cam(), config = CalibrationConfig(refineMissing = true), trace = trace, gyro = false, refineDelayMillis = 1_000, beforeRefine = contaminate))
        val r = run.refine!!
        println("wrong clocks $bad: ${r.summary()}; ${run.accuracy}")
        // the first clock LEDs were all wrong: it took more of them
        assertTrue(r.summary(), r.summary().contains("looked"))
        assertNull(r.summary(), r.issue)
        assertTrue(r.summary(), r.recovered >= 0.8f * r.tried)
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
