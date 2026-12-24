package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.CalibrationTestSupport.accuracy
import de.soerface.raumlicht.calibration.CalibrationTestSupport.camera
import de.soerface.raumlicht.calibration.CalibrationTestSupport.capture
import de.soerface.raumlicht.calibration.sim.VirtualCamera
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.wled.sim.LayoutShape
import de.soerface.raumlicht.wled.sim.VirtualLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** End-to-end decoding of virtual camera frames, checked against the ground truth. */
class CalibrationPipelineTest {
    private fun run(cam: VirtualCamera, config: CalibrationConfig = CalibrationConfig()): Pair<CalibrationResult, Accuracy> {
        val (captures, refShift) = capture(cam, config)
        val result = CalibrationDecoder(cam.layout.size, config).decode(captures)
        val acc = if (result.success) accuracy(result, cam, refShift) else Accuracy(Float.NaN, Float.NaN, 0f, 0)
        return result to acc
    }

    @Test
    fun allLayoutsAndNoiseLevels() {
        val noiseLevels = listOf(1f, 4f, 8f)
        for (shape in LayoutShape.entries) for ((n, noise) in noiseLevels.withIndex()) {
            val cfg = VirtualCameraConfig(noise = noise, seed = 10L + n, width = if (n == 1) 640 else 480, height = if (n == 1) 480 else 640)
            val (result, acc) = run(camera(shape, cfg))
            println("$shape noise=$noise ${cfg.width}x${cfg.height}: %s, spacing %.1f px, outliers %d".format(acc, result.stats.medianSpacingPx, result.stats.outliersRemoved))
            assertNull("$shape noise $noise: ${result.failure}", result.failure)
            assertTrue("$shape noise $noise: $acc", acc.foundFraction >= 0.95f)
            assertEquals("$shape noise $noise: $acc", 0, acc.wrongFound)
            assertTrue("$shape noise $noise: $acc", acc.meanError < 0.5f)
            assertTrue("$shape noise $noise: $acc", acc.maxError < 1.5f)
        }
    }

    @Test
    fun harshConditions() {
        val cases = listOf(
            "bloom" to VirtualCameraConfig(ledBrightness = 800f, ledSigma = 2.0f, haloSigma = 6f, haloGain = 0.2f, noise = 5f),
            "bright room" to VirtualCameraConfig(ambient = 120f, texture = 40f, ledBrightness = 160f, noise = 6f),
            "low res" to VirtualCameraConfig(width = 270, height = 360, ledSigma = 1.0f, haloSigma = 3f, noise = 4f),
            "dark room + shake" to VirtualCameraConfig(ambient = 3f, texture = 0f, brightSpots = false, jitterPx = 1.5f, noise = 2f),
            "strong tilt" to VirtualCameraConfig(tiltX = 0.35f, tiltY = 0.25f, rotationDegrees = 35f, noise = 4f),
        )
        for (shape in LayoutShape.entries) for ((name, cfg) in cases) {
            val (result, acc) = run(camera(shape, cfg))
            println("$shape $name: %s, spacing %.1f px, outliers %d".format(acc, result.stats.medianSpacingPx, result.stats.outliersRemoved))
            assertNull("$shape $name: ${result.failure}", result.failure)
            assertTrue("$shape $name: $acc", acc.foundFraction >= 0.85f)
            // dense strips (S-curve: LEDs 3.7 px apart) under strong tilt: the fast sequence may misplace 2
            assertTrue("$shape $name: $acc", acc.wrongFound <= 2)
            assertTrue("$shape $name: $acc", acc.meanError < 1f)
        }
    }

    /** LEDs so overexposed that the strip is one saturated tube: degraded, but nothing wrong. */
    @Test
    fun extremeBloom() {
        val cfg = VirtualCameraConfig(ledBrightness = 1200f, ledSigma = 2.4f, haloSigma = 8f, haloGain = 0.3f, noise = 5f)
        for (shape in listOf(LayoutShape.FREEFORM, LayoutShape.SPIRAL)) {
            val (result, acc) = run(camera(shape, cfg))
            println("$shape extreme bloom: %s, saturation %.2f".format(acc, result.stats.saturation))
            assertNull(result.failure)
            assertTrue(acc.toString(), acc.foundFraction >= 0.7f)
            assertTrue(acc.toString(), acc.wrongFound <= 1)
            assertTrue(acc.toString(), acc.meanError < 1f)
            // the LED level was lowered until the LEDs (almost) stopped clipping
            assertTrue(result.stats.saturation < 0.2f)
        }
    }

    @Test
    fun mapIsNormalizedAndComplete() {
        val cam = camera(LayoutShape.FREEFORM)
        val (result, _) = run(cam)
        val map = assertNotNull(result.map).let { result.map!! }
        assertEquals(150, map.leds.size)
        assertEquals(cam.config.width, map.imageWidth)
        map.leds.forEachIndexed { i, led ->
            assertEquals(i, led.index)
            assertTrue(led.x in 0f..1f && led.y in 0f..1f)
            if (!led.estimated) assertTrue("conf ${led.confidence}", led.confidence > 0.3f)
        }
        // normalized coordinates map back to pixels
        val led = result.leds[42]
        assertEquals((led.x + 0.5f) / map.imageWidth, map[42].x, 1e-5f)
    }

    @Test
    fun occludedLedsAreEstimatedFromNeighbours() {
        val hidden = setOf(10, 11, 12, 70, 71, 72, 73, 74, 149)
        val cam = camera(LayoutShape.S_CURVE, VirtualCameraConfig(occluded = hidden, noise = 3f))
        val (captures, refShift) = capture(cam)
        val result = CalibrationDecoder(150).decode(captures)
        assertTrue(result.success)
        val estimated = result.leds.filter { it.estimated }.map { it.index }.toSet()
        assertEquals(hidden, estimated)
        val acc = accuracy(result, cam, refShift)
        println("occluded: $acc")
        assertEquals(0, acc.wrongFound)
        // interpolated positions land near the truth (within ~1.5 LED spacings; the strip curves)
        val spacing = result.stats.medianSpacingPx
        for (i in hidden) {
            val led = result.leds[i]
            assertEquals(0f, led.confidence)
            val (tx, ty) = cam.positions[i]
            val err = hypot(led.x - tx - refShift.first, led.y - ty - refShift.second)
            println("estimated LED $i off by %.1f px (spacing %.1f)".format(err, spacing))
            assertTrue("LED $i off by $err", err < 1.5f * spacing)
        }
        assertEquals(hidden.size, result.map!!.estimatedCount)
    }

    /**
     * The end of the strip is hidden (e.g. still on its reel): the hidden LEDs must not be
     * extrapolated far out into the picture, only a few LED spacings past the last found one.
     */
    @Test
    fun occludedStripEndIsExtrapolatedConservatively() {
        for (shape in listOf(LayoutShape.S_CURVE, LayoutShape.FREEFORM)) {
            val hiddenEnd = (130 until 150).toSet()
            val hiddenStart = (0 until 6).toSet()
            val cam = camera(shape, VirtualCameraConfig(occluded = hiddenEnd + hiddenStart, noise = 3f))
            val (captures, refShift) = capture(cam)
            val result = CalibrationDecoder(150).decode(captures)
            assertTrue(result.success)
            assertEquals(0, accuracy(result, cam, refShift).wrongFound)
            val spacing = result.stats.medianSpacingPx
            val leds = result.leds
            assertEquals(hiddenEnd + hiddenStart, leds.filter { it.estimated }.map { it.index }.toSet())
            fun dist(a: DetectedLed, b: DetectedLed) = hypot(a.x - b.x, a.y - b.y)
            val last = leds[129]
            val first = leds[6]
            for (i in hiddenEnd) {
                val k = minOf(i - 129, CalibrationDecoder.MAX_EXTRAPOLATED)
                assertTrue("$shape LED $i: ${dist(leds[i], last)} px from the last found", dist(leds[i], last) <= k * spacing * 1.05f + 0.5f)
            }
            for (i in hiddenStart) {
                val k = minOf(6 - i, CalibrationDecoder.MAX_EXTRAPOLATED)
                assertTrue("$shape LED $i: ${dist(leds[i], first)} px from the first found", dist(leds[i], first) <= k * spacing * 1.05f + 0.5f)
            }
            // all further LEDs pile up at the last extrapolated position
            assertEquals(leds[132].x, leds[149].x, 1e-3f)
            assertEquals(leds[132].y, leds[149].y, 1e-3f)
            for (led in leds) assertTrue(led.x in 0f..cam.config.width - 1f && led.y in 0f..cam.config.height - 1f)
        }
    }

    /**
     * A single LED of a far-off index lit up in the middle of another part of the strip (as when
     * overlapping coils of a reel mix their light) with its own neighbours not visible: the strip
     * prior must reject it, so it ends up estimated instead of found at a wrong place.
     */
    @Test
    fun singleFarOffLedIsRejected() {
        for (offsetSpacings in listOf(0.5f, 4f)) {
            val base = VirtualLayout.create(LayoutShape.S_CURVE, 150)
            val p = base.positions.toMutableList()
            // LED 140 sits next to LED 40, perpendicular to the strip there
            val dx = p[41].x - p[39].x
            val dy = p[41].y - p[39].y
            val len = hypot(dx, dy)
            val off = offsetSpacings * base.spacingCm
            p[140] = VirtualLayout.Point(p[40].x - dy / len * off, p[40].y + dx / len * off)
            val layout = VirtualLayout(LayoutShape.S_CURVE, p, base.spacingCm)
            val hidden = (134 until 150).toSet() - 140
            val cam = VirtualCamera(layout, VirtualCameraConfig(occluded = hidden, noise = 3f))
            val (captures, refShift) = capture(cam)
            val result = CalibrationDecoder(150).decode(captures)
            assertTrue(result.success)
            println("far-off LED at $offsetSpacings spacings: outliers ${result.stats.outliersRemoved}, ${accuracy(result, cam, refShift, (0 until 134).toSet())}")
            assertTrue("LED 140 must not count as found", result.leds[140].estimated)
            assertEquals(0, accuracy(result, cam, refShift, (0 until 134).toSet()).wrongFound)
            // and it is placed near the end of the visible strip, not next to LED 40
            val d = hypot(result.leds[140].x - result.leds[133].x, result.leds[140].y - result.leds[133].y)
            assertTrue("LED 140 $d px from LED 133", d <= CalibrationDecoder.MAX_EXTRAPOLATED * result.stats.medianSpacingPx * 1.05f + 0.5f)
        }
    }

    @Test
    fun smallHandShakeIsCompensated() {
        for (shape in listOf(LayoutShape.FREEFORM, LayoutShape.ZIGZAG)) {
            val cam = camera(shape, VirtualCameraConfig(jitterPx = 2f, noise = 3f, seed = 7))
            val (result, acc) = run(cam)
            println("$shape jitter 2px: %s, max shift %.1f".format(acc, result.stats.maxShiftPx))
            assertNull(result.failure)
            assertTrue(acc.toString(), acc.foundFraction >= 0.95f)
            assertEquals(0, acc.wrongFound)
            assertTrue(acc.toString(), acc.meanError < 0.6f)
        }
    }

    @Test
    fun strongMotionFails() {
        val cam = camera(LayoutShape.FREEFORM)
        // camera moves steadily: 7 px per frame, 70+ px by the end
        var k = 0
        val (captures, _) = capture(cam) { val s = 7f * k++; s to s * 0.3f }
        val result = CalibrationDecoder(150).decode(captures)
        assertFalse(result.success)
        assertEquals(FailureReason.MOTION, result.failure?.reason)
    }

    @Test
    fun movedAtTheEndFails() {
        val cam = camera(LayoutShape.SPIRAL)
        val (captures, _) = capture(cam) { if (it == PatternStep.AllOnAgain) 60f to -40f else 0f to 0f }
        val result = CalibrationDecoder(150).decode(captures)
        assertEquals(FailureReason.MOTION, result.failure?.reason)
    }

    @Test
    fun steadyModeRejectsSmallShake() {
        val cam = camera(LayoutShape.FREEFORM, VirtualCameraConfig(jitterPx = 3f, seed = 3))
        val config = CalibrationConfig(tolerateShake = false)
        val (captures, _) = capture(cam, config)
        val result = CalibrationDecoder(150, config).decode(captures)
        assertEquals(FailureReason.MOTION, result.failure?.reason)
    }

    @Test
    fun stripNotInViewFails() {
        val cam = camera(LayoutShape.FREEFORM, VirtualCameraConfig(occluded = (0 until 150).toSet()))
        val (captures, _) = capture(cam)
        val result = CalibrationDecoder(150).decode(captures)
        assertEquals(FailureReason.NOT_ENOUGH_LEDS, result.failure?.reason)
    }

    @Test
    fun registrationFindsKnownShift() {
        val cam = camera(LayoutShape.FREEFORM, VirtualCameraConfig(noise = 3f))
        val patterns = CalibrationPatterns(150)
        val ref = cam.render(patterns.frame(PatternStep.AllOn), 0f, 0f).image
        for ((dx, dy) in listOf(0f to 0f, 3.4f to -1.2f, -12f to 7.5f, 20f to 18f)) {
            // a frame showing only half the LEDs, moved
            val moved = cam.render(patterns.frame(PatternStep.Bit(3, false)), dx, dy).image
            val s = Registration.estimate(ref, moved, 26)
            println("shift ($dx, $dy) -> (%.2f, %.2f) score %.2f".format(s.dx, s.dy, s.score))
            assertEquals(dx, s.dx, 0.35f)
            assertEquals(dy, s.dy, 0.35f)
        }
    }
}
