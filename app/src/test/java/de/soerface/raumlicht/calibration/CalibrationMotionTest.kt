package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.CalibrationTestSupport.accuracy
import de.soerface.raumlicht.calibration.CalibrationTestSupport.camera
import de.soerface.raumlicht.calibration.sim.CameraPose
import de.soerface.raumlicht.calibration.sim.LedHistory
import de.soerface.raumlicht.calibration.sim.SimulatedMotion
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.calibration.sim.VirtualFrameSource
import de.soerface.raumlicht.wled.sim.LayoutShape
import de.soerface.raumlicht.wled.sim.SimulatedWledDevice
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

    private fun TestScope.calibrate(
        gyro: Boolean = true,
        mc: MotionConfig = MotionConfig(),
        onRunner: (CalibrationRunner) -> Unit = {},
        trace: (Double) -> CameraPose,
    ): Run {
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
        onRunner(runner)
        val progress = ArrayList<CaptureProgress>()
        var run: Run? = null
        backgroundScope.launch {
            val outcome = runner.capture { progress += it }
            run = Run(outcome, (outcome as? CaptureOutcome.Completed)?.let { runner.decode(it) }, progress)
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
        val run = calibrate { tremor(it) + jerk(it, 1.0, 1.4, 20.0) }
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
        assertEquals(CaptureAbort.SHAKING, (outcome as CaptureOutcome.Aborted).reason)
        println("strong shaking: aborted at frame ${outcome.frame} after ${outcome.retakes} retakes: ${outcome.message}")
        assertTrue(outcome.message, outcome.message.contains("kept shaking") && outcome.message.contains("re-take above 150 px/s"))
    }

    /** Degrees of camera rotation as image px (the simulation's ~8 px per degree). */
    private val pxPerDegree = (MotionMonitor.pxPerRadian(MotionMonitor.DEFAULT_FOV_DEGREES, 640) * PI / 180).toFloat()

    @Test
    fun handHeldDriftSucceeds() = runTest {
        // a hand-held phone wanders slowly: ~1°/s on average, up to ~4.5° from the start, plus tremor
        val run = calibrate {
            tremor(it) + CameraPose(
                (4.0 * pxPerDegree * sin(2 * PI * it / 12)).toFloat(),
                (2.0 * pxPerDegree * sin(2 * PI * it / 9 + 0.5) - 2.0 * pxPerDegree * sin(0.5)).toFloat(),
            )
        }
        assertGoodMap(run, "hand-held drift")
        assertEquals(0, (run.outcome as CaptureOutcome.Completed).retakes)
    }

    @Test
    fun steadyOneDegreePerSecondDriftForFiveSecondsSucceeds() = runTest {
        // the owner's Pixel 8a case: ~2.3° in 4 s aborted with the old 3 % limit
        val run = calibrate { tremor(it) + CameraPose((pxPerDegree * minOf(it, 5.0)).toFloat(), (0.4 * pxPerDegree * minOf(it, 5.0)).toFloat()) }
        assertGoodMap(run, "1°/s drift for 5 s")
    }

    @Test
    fun panBeyondLimitAborts() = runTest {
        // a real pan, 4°/s: slow enough for every single frame, but 6° after ~1.5 s
        val run = calibrate { tremor(it) + CameraPose((4.0 * pxPerDegree * it).toFloat(), (1.0 * pxPerDegree * it).toFloat()) }
        val outcome = run.outcome
        assertTrue("$outcome", outcome is CaptureOutcome.Aborted)
        outcome as CaptureOutcome.Aborted
        assertEquals(CaptureAbort.DRIFT, outcome.reason)
        assertEquals(0, outcome.retakes)
        println("pan: ${outcome.message}")
        assertTrue(outcome.message, outcome.message.contains("drifted") && outcome.message.contains("limit 51 px"))
    }

    @Test
    fun smallRollIsCompensated() = runTest {
        // 1°/s around the lens axis: ~2-3° by the end; frames are rotated back by the gyro roll
        val runner = arrayOfNulls<CalibrationRunner>(1)
        val run = calibrate(onRunner = { runner[0] = it }) { tremor(it) + CameraPose(0f, 0f, (1.0 * PI / 180 * it).toFloat()) }
        assertGoodMap(run, "roll 1°/s")
        val t = runner[0]!!.timings
        println(t.summary())
        assertTrue(t.rollCompensated > 5)
    }

    @Test
    fun rollBeyondLimitAborts() = runTest {
        // 3°/s around the lens axis: over 5° after ~1.7 s
        val run = calibrate { CameraPose(0f, 0f, (3.0 * PI / 180 * it).toFloat()) }
        val outcome = run.outcome
        assertTrue("$outcome", outcome is CaptureOutcome.Aborted)
        outcome as CaptureOutcome.Aborted
        assertEquals(CaptureAbort.ROTATION, outcome.reason)
        assertTrue(outcome.message, outcome.message.contains("limit 5°"))
    }

    @Test
    fun withoutGyroStrongShakingIsSeenInTheImage() = runTest {
        val run = calibrate(gyro = false) { tremor(it) + shaking(it, 1.5, 12.0) }
        val outcome = run.outcome
        assertTrue("$outcome", outcome is CaptureOutcome.Aborted)
        assertEquals(CaptureAbort.SHAKING, (outcome as CaptureOutcome.Aborted).reason)
    }

    @Test
    fun withoutGyroShortJerkIsRetaken() = runTest {
        val run = calibrate(gyro = false) { tremor(it) + jerk(it, 1.0, 1.4, 20.0) }
        assertGoodMap(run, "jerk, no gyro")
        assertTrue((run.outcome as CaptureOutcome.Completed).retakes >= 1)
    }
}
