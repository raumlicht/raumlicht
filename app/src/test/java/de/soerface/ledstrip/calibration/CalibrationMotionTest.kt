package de.soerface.ledstrip.calibration

import de.soerface.ledstrip.calibration.CalibrationTestSupport.accuracy
import de.soerface.ledstrip.calibration.CalibrationTestSupport.camera
import de.soerface.ledstrip.calibration.sim.CameraPose
import de.soerface.ledstrip.calibration.sim.LedHistory
import de.soerface.ledstrip.calibration.sim.SimulatedMotion
import de.soerface.ledstrip.calibration.sim.VirtualCameraConfig
import de.soerface.ledstrip.calibration.sim.VirtualFrameSource
import de.soerface.ledstrip.wled.sim.LayoutShape
import de.soerface.ledstrip.wled.sim.SimulatedWledDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * The capture under simulated hand motion: the virtual camera follows a motion trace (shifted
 * and motion-blurred frames) and, unless [gyro] is false, a simulated gyroscope reports it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CalibrationMotionTest {
    private class Run(val outcome: CaptureOutcome, val result: CalibrationResult?, val progress: List<CaptureProgress>)

    private fun TestScope.calibrate(gyro: Boolean = true, mc: MotionConfig = MotionConfig(), trace: (Double) -> CameraPose): Run {
        val cam = camera(LayoutShape.SPIRAL, VirtualCameraConfig(noise = 3f))
        val device = SimulatedWledDevice(cam.layout, backgroundScope, SimulatedWledDevice.Transport.DIRECT)
        val clock = { currentTime * 1_000_000 }
        val motion = SimulatedMotion { trace(it / 1e9) }
        val history = LedHistory(device.leds.value, clock)
        backgroundScope.launch(Dispatchers.Unconfined) { device.leds.collect { history.record(it) } }
        val monitor = MotionMonitor(motion.pxPerRad)
        if (gyro) backgroundScope.launch { motion.feed(monitor, clock) }
        val source = VirtualFrameSource(cam, history, clock, fps = 30, latencyMillis = 80, motion = motion)
        val runner = CalibrationRunner(device.openOutput(150), source, CalibrationConfig(), clock, if (gyro) monitor else null, mc)
        val progress = ArrayList<CaptureProgress>()
        var run: Run? = null
        backgroundScope.launch {
            val outcome = runner.capture { progress += it }
            run = Run(outcome, (outcome as? CaptureOutcome.Completed)?.let { runner.decode(it.captures) }, progress)
        }
        testScheduler.advanceUntilIdle()
        while (run == null) {
            testScheduler.advanceTimeBy(100)
            testScheduler.runCurrent()
        }
        return run!!
    }

    private fun tremor(t: Double) = CameraPose(
        (0.8 * sin(2 * PI * 7 * t) + 0.5 * sin(2 * PI * 2.3 * t)).toFloat(),
        (0.6 * sin(2 * PI * 5.5 * t + 1)).toFloat(),
    )

    /** One strong back-and-forth jerk of [amplitude] px between [from] and [to] seconds. */
    private fun jerk(t: Double, from: Double, to: Double, amplitude: Double): CameraPose {
        if (t <= from || t >= to) return CameraPose.ZERO
        val u = (t - from) / (to - from)
        return CameraPose((amplitude * sin(PI * u) * sin(4 * PI * u)).toFloat(), (0.5 * amplitude * sin(2 * PI * u)).toFloat())
    }

    private fun shaking(t: Double, from: Double, amplitude: Double): CameraPose =
        if (t < from) CameraPose.ZERO
        else CameraPose((amplitude * sin(2 * PI * 6 * t)).toFloat(), (0.7 * amplitude * sin(2 * PI * 4.3 * t + 1)).toFloat())

    private fun assertGoodMap(run: Run, label: String) {
        assertTrue("$label: ${run.outcome}", run.outcome is CaptureOutcome.Completed)
        val result = run.result!!
        assertTrue(result.failure?.message, result.success)
        val acc = accuracy(result, camera(LayoutShape.SPIRAL), 0f to 0f)
        println("$label: $acc, retakes ${(run.outcome as CaptureOutcome.Completed).retakes}, max shift ${"%.1f".format(result.stats.maxShiftPx)}")
        assertTrue(acc.foundFraction > 0.9f)
        assertEquals(0, acc.wrongFound)
    }

    @Test
    fun smallShakeSucceedsWithoutRetakes() = runTest {
        val run = calibrate { tremor(it) }
        assertGoodMap(run, "small shake")
        assertEquals(0, (run.outcome as CaptureOutcome.Completed).retakes)
    }

    @Test
    fun shortJerkIsRetaken() = runTest {
        val run = calibrate { tremor(it) + jerk(it, 2.5, 2.9, 20.0) }
        assertGoodMap(run, "jerk")
        assertTrue((run.outcome as CaptureOutcome.Completed).retakes >= 1)
        assertTrue(run.progress.any { it.holdStill })
        assertTrue(!run.progress.last().holdStill)
    }

    @Test
    fun continuousStrongShakingAborts() = runTest {
        val run = calibrate { tremor(it) + shaking(it, 1.5, 12.0) }
        val outcome = run.outcome
        assertTrue("$outcome", outcome is CaptureOutcome.Aborted)
        assertEquals(MotionAbort.SHAKING, (outcome as CaptureOutcome.Aborted).reason)
        println("strong shaking: aborted at frame ${outcome.frame} after ${outcome.retakes} retakes")
    }

    @Test
    fun slowDriftBeyondLimitAborts() = runTest {
        // 7 px/s: slow enough for every single frame, but ~20 px after 3 s
        val run = calibrate { tremor(it) + CameraPose((6.0 * it).toFloat(), (3.5 * it).toFloat()) }
        val outcome = run.outcome
        assertTrue("$outcome", outcome is CaptureOutcome.Aborted)
        assertEquals(MotionAbort.DRIFT, (outcome as CaptureOutcome.Aborted).reason)
        assertEquals(0, outcome.retakes)
    }

    @Test
    fun rollBeyondLimitAborts() = runTest {
        // 0.6°/s around the lens axis: registration (translation only) cannot follow
        val run = calibrate { CameraPose(0f, 0f, (0.6 * PI / 180 * it).toFloat()) }
        val outcome = run.outcome
        assertTrue("$outcome", outcome is CaptureOutcome.Aborted)
        assertEquals(MotionAbort.ROTATION, (outcome as CaptureOutcome.Aborted).reason)
    }

    @Test
    fun withoutGyroStrongShakingIsSeenInTheImage() = runTest {
        val run = calibrate(gyro = false) { tremor(it) + shaking(it, 1.5, 12.0) }
        val outcome = run.outcome
        assertTrue("$outcome", outcome is CaptureOutcome.Aborted)
        assertEquals(MotionAbort.SHAKING, (outcome as CaptureOutcome.Aborted).reason)
    }

    @Test
    fun withoutGyroShortJerkIsRetaken() = runTest {
        val run = calibrate(gyro = false) { tremor(it) + jerk(it, 2.5, 2.9, 20.0) }
        assertGoodMap(run, "jerk, no gyro")
        assertTrue((run.outcome as CaptureOutcome.Completed).retakes >= 1)
    }
}
