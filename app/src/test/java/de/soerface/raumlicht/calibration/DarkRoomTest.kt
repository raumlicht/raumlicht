package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.CalibrationTestSupport.camera
import de.soerface.raumlicht.calibration.CaptureSimSupport.Sim
import de.soerface.raumlicht.calibration.CaptureSimSupport.simulate
import de.soerface.raumlicht.calibration.sim.CameraPose
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.wled.sim.LayoutShape
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.math.PI
import kotlin.math.sin

/**
 * The strip as the only light source (owner's report: "moved too fast" all the time in the dark,
 * fine with room light). Black background, no ambient light, strong sensor noise, a long
 * exposure (so frames often catch the LEDs switching) and a laggy strip.
 */
class DarkRoomTest {
    private val dark = VirtualCameraConfig(ambient = 0f, texture = 0f, brightSpots = false, noise = 8f)

    /**
     * The cause: the image speed registered the taken frame against the next one. When the
     * taken frame was exposed while the LEDs switched, or the pattern changed in between, the two
     * show different LEDs. With room light the background pins the match at the true (zero)
     * shift; in the dark only the LEDs are there, and one LED pattern matches another best
     * shifted along the strip: a false shift of pixels in 33 ms, hundreds of px/s.
     */
    @Test
    fun differentLedsOnBlackRegisterAtAFalseShift() {
        // the sequence of 0.1.44-0.1.47: pattern, inverse, ..., every 4th LED in 4 phases
        val patterns = CalibrationPatterns(150, CalibrationConfig().robust())
        val steps = patterns.steps.filter { it is PatternStep.Bit || it is PatternStep.Sparse }
        for ((room, cfg) in listOf("dark" to dark, "lit" to VirtualCameraConfig(noise = 8f))) {
            val cam = camera(LayoutShape.ZIGZAG, cfg)
            var worstOld = 0f
            var worstNew = 0f
            for (i in 0 until steps.size - 1) {
                // a frame exposed while step i switched to step i+1 (mostly still i), and the next
                // frame (only i+1): a pattern and its inverse, or two sparse phases, are the same
                // LED pattern shifted along the strip
                val a = cam.renderMix(listOf(
                    Triple(patterns.frame(steps[i]), CameraPose.ZERO, 0.7f),
                    Triple(patterns.frame(steps[i + 1]), CameraPose.ZERO, 0.3f),
                ))
                val b = cam.render(patterns.frame(steps[i + 1]), 0f, 0f).image
                val sa = a.downscaled(2)
                val sb = b.downscaled(2)
                val old = Registration.estimate(sa, sb, 32)
                val new = Registration.estimate(sa, sb, 32, Shift.ZERO)
                if (old.score >= 0.4f) worstOld = maxOf(worstOld, old.magnitude * 2 * 30)
                if (new.score >= 0.4f) worstNew = maxOf(worstNew, new.magnitude * 2 * 30)
            }
            println("$room: worst false speed from a partly switched frame: without prior %.0f px/s, with prior 0 %.0f px/s".format(worstOld, worstNew))
            if (room == "dark") assertTrue("the old estimate should show the false speed", worstOld > MotionConfig().retakeSpeed)
        }
    }

    @Test
    fun stillPhoneInTheDarkNeedsNoRetakes() = runTest(timeout = 30.minutes) {
        for (shape in LayoutShape.entries) for (gyro in listOf(true, false)) {
            val run = simulate(Sim(shape = shape, camera = dark, exposureMillis = 33, ledLag = 40L..200L, gyro = gyro, trace = { tremor(it) }))
            val t = run.runner.timings
            println("dark $shape gyro $gyro: ${run.outcome}, ${run.accuracy}, retakes ${t.retakes}, image ignored ${t.imageIgnored}, partial ${t.partialFrames}, ${run.durationMillis} ms\n${t.summary()}")
            assertTrue("$shape: ${run.outcome}", run.completed != null)
            assertEquals("$shape gyro $gyro: retakes", 0, run.completed!!.retakes)
            assertTrue("$shape: ${run.accuracy}", run.accuracy!!.foundFraction >= 0.95f)
            assertEquals(0, run.accuracy!!.wrongFound)
        }
    }

    @Test
    fun shakingInTheDarkIsCaughtByTheGyro() = runTest(timeout = 30.minutes) {
        // the phone jerks hard ~0.4 s into the capture
        val run = simulate(Sim(shape = LayoutShape.FREEFORM, camera = dark, exposureMillis = 33, ledLag = 40L..200L, trace = { tremor(it) + jerk(it - 1.0, 0.4, 0.8, 20.0) }))
        val t = run.runner.timings
        println("dark, jerk: ${run.outcome}, retakes ${t.retakes} (gyro ${t.retakesByGyro}), ${run.accuracy}\n${t.summary()}\nshifts ${run.completed?.shifts}")
        assertTrue(t.retakesByGyro >= 1)
        assertTrue("${run.outcome}", run.completed != null)
        assertEquals(0, run.accuracy!!.wrongFound)
        val strong = simulate(Sim(shape = LayoutShape.FREEFORM, camera = dark, exposureMillis = 33, trace = { t -> if (t < 1.2) tremor(t) else CameraPose((12 * sin(2 * PI * 6 * t)).toFloat(), (8 * sin(2 * PI * 4.3 * t + 1)).toFloat()) }))
        println("dark, continuous shaking: ${strong.outcome}")
        assertEquals(CaptureAbort.SHAKING, (strong.outcome as CaptureOutcome.Aborted).reason)
    }

    companion object {
        fun tremor(t: Double) = CameraPose(
            (0.8 * sin(2 * PI * 7 * t) + 0.5 * sin(2 * PI * 2.3 * t)).toFloat(),
            (0.6 * sin(2 * PI * 5.5 * t + 1)).toFloat(),
        )

        fun jerk(t: Double, from: Double, to: Double, amplitude: Double): CameraPose {
            if (t <= from || t >= to) return CameraPose.ZERO
            val u = (t - from) / (to - from)
            return CameraPose((amplitude * sin(PI * u) * sin(4 * PI * u)).toFloat(), (0.5 * amplitude * sin(2 * PI * u)).toFloat())
        }
    }
}
