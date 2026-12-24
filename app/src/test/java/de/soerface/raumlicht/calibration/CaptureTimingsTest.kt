package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.CalibrationTestSupport.camera
import de.soerface.raumlicht.calibration.sim.LedHistory
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.calibration.sim.VirtualFrameSource
import de.soerface.raumlicht.wled.sim.LayoutShape
import de.soerface.raumlicht.wled.sim.SimulatedWledDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The capture's diagnostics and that none of its waits can hang. */
@OptIn(ExperimentalCoroutinesApi::class)
class CaptureTimingsTest {
    private class Setup(val runner: CalibrationRunner)

    private fun TestScope.setup(
        latencyMillis: Long = 80,
        config: CalibrationConfig = CalibrationConfig(),
        motion: MotionProbe? = null,
        source: FrameSource? = null,
        reportExposure: Boolean = true,
    ): Setup {
        val cam = camera(LayoutShape.SPIRAL, VirtualCameraConfig(noise = 3f))
        val device = SimulatedWledDevice(cam.layout, backgroundScope, SimulatedWledDevice.Transport.DIRECT)
        val clock = { currentTime * 1_000_000 }
        val history = LedHistory(device.leds.value, clock)
        backgroundScope.launch(Dispatchers.Unconfined) { device.leds.collect { history.record(it) } }
        val frames = source ?: VirtualFrameSource(cam, history, clock, fps = 30, latencyMillis = latencyMillis, reportExposure = reportExposure)
        return Setup(CalibrationRunner(device.openOutput(150), frames, config, clock, motion))
    }

    private fun TestScope.capture(runner: CalibrationRunner): Result<CaptureOutcome> {
        var outcome: Result<CaptureOutcome>? = null
        backgroundScope.launch { outcome = runCatching { runner.capture() } }
        testScheduler.advanceUntilIdle()
        while (outcome == null) {
            testScheduler.advanceTimeBy(100)
            testScheduler.runCurrent()
        }
        return outcome!!
    }

    @Test
    fun timingsCoverEveryFrame() = runTest {
        val s = setup()
        val outcome = capture(s.runner).getOrThrow()
        assertTrue(outcome is CaptureOutcome.Completed)
        val t = s.runner.timings
        assertEquals(s.runner.totalFrames, t.steps)
        assertEquals(0, t.retakes)
        assertEquals(0, t.staleTimeouts)
        val summary = t.summary()
        println(summary)
        assertTrue(summary, summary.contains("Per frame (11 frames)"))
    }

    @Test
    fun staleFramesShowUpAsStaleWait() = runTest {
        // the camera lags 150 ms (no exposure timestamps), the app waits only 30 ms: frames are
        // stale and waited for until the change shows
        val s = setup(latencyMillis = 150, config = CalibrationConfig(settleMillis = 30), reportExposure = false)
        capture(s.runner).getOrThrow()
        val summary = s.runner.timings.summary()
        println(summary)
        val staleAvg = Regex("change\\s+avg\\s+(\\d+)").find(summary)!!.groupValues[1].toInt()
        assertTrue(summary, staleAvg >= 50)
    }

    @Test
    fun cameraWithoutFramesEndsTheCapture() = runTest {
        val s = setup(source = FrameSource { awaitCancellation() })
        val outcome = capture(s.runner)
        assertTrue(outcome.exceptionOrNull() is NoCameraFramesException)
    }

    @Test
    fun retakesAreBoundedEvenIfTheCameraLooksSteadyInBetween() = runTest {
        // reports fast motion over the capture window (> 120 ms) but none over the 100 ms
        // "is it steady" window: every attempt fails, every wait succeeds
        val probe = object : MotionProbe {
            override val available = true
            override fun speed() = 0f
            override fun pathPx(fromNanos: Long, toNanos: Long) = if (toNanos - fromNanos > 120_000_000) 1_000f else 0f
            override fun netShiftPx(fromNanos: Long, toNanos: Long) = 0f
            override fun rollRad(fromNanos: Long, toNanos: Long) = 0f
        }
        val s = setup(motion = probe, reportExposure = false)
        val start = currentTime
        val outcome = capture(s.runner).getOrThrow()
        assertTrue(outcome is CaptureOutcome.Aborted)
        assertEquals(CaptureAbort.SHAKING, (outcome as CaptureOutcome.Aborted).reason)
        assertTrue("took ${currentTime - start} ms", currentTime - start < 6_000)
        assertTrue(s.runner.timings.retakesByGyro > 0)
    }
}
