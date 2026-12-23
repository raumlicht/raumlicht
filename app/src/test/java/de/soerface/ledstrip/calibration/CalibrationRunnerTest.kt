package de.soerface.ledstrip.calibration

import de.soerface.ledstrip.calibration.CalibrationTestSupport.accuracy
import de.soerface.ledstrip.calibration.CalibrationTestSupport.camera
import de.soerface.ledstrip.calibration.sim.LedHistory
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The full loop: patterns to a simulated device, frames from a lagging virtual camera. */
@OptIn(ExperimentalCoroutinesApi::class)
class CalibrationRunnerTest {
    private fun TestScope.calibrate(latencyMillis: Long, config: CalibrationConfig): Pair<CalibrationResult, List<CaptureProgress>> {
        val cam = camera(LayoutShape.SPIRAL, VirtualCameraConfig(noise = 3f))
        val device = SimulatedWledDevice(cam.layout, backgroundScope, SimulatedWledDevice.Transport.DIRECT)
        val clock = { currentTime * 1_000_000 }
        val history = LedHistory(device.leds.value, clock)
        backgroundScope.launch(Dispatchers.Unconfined) { device.leds.collect { history.record(it) } }
        val source = VirtualFrameSource(cam, history, clock, fps = 30, latencyMillis = latencyMillis)
        val runner = CalibrationRunner(device.openOutput(150), source, config, clock)
        val progress = ArrayList<CaptureProgress>()
        var result: CalibrationResult? = null
        backgroundScope.launch {
            val outcome = runner.capture { progress += it }
            result = runner.decode((outcome as CaptureOutcome.Completed).captures)
        }
        testScheduler.advanceUntilIdle()
        while (result == null) {
            testScheduler.advanceTimeBy(100)
            testScheduler.runCurrent()
        }
        return result!! to progress
    }

    @Test
    fun settleCoversLatency() = runTest {
        val (result, progress) = calibrate(latencyMillis = 120, config = CalibrationConfig(settleMillis = 200))
        assertTrue(result.failure?.message, result.success)
        assertEquals(23, progress.last().frame)
        assertEquals(23, progress.last().total)
        val cam = camera(LayoutShape.SPIRAL)
        val acc = accuracy(result, cam, 0f to 0f)
        println("runner, latency 120 ms, settle 200 ms: $acc")
        assertTrue(acc.foundFraction > 0.95f)
        assertEquals(0, acc.wrongFound)
    }

    @Test
    fun shortSettleTimeIsExtendedWhenFramesAreStale() = runTest {
        // the camera lags 150 ms but the app only waits 30 ms: the change detection must wait
        val (result, _) = calibrate(latencyMillis = 150, config = CalibrationConfig(settleMillis = 30))
        assertTrue(result.failure?.message, result.success)
        val acc = accuracy(result, camera(LayoutShape.SPIRAL), 0f to 0f)
        println("runner, latency 150 ms, settle 30 ms: $acc")
        assertTrue(acc.foundFraction > 0.95f)
        assertEquals(0, acc.wrongFound)
    }

    @Test
    fun withoutExtensionTooShortSettleTimeFails() = runTest {
        val (result, _) = calibrate(latencyMillis = 150, config = CalibrationConfig(settleMillis = 30, settleExtensionMillis = 0))
        // the camera always shows an older pattern: nothing decodes to a consistent strip
        val cam = camera(LayoutShape.SPIRAL)
        val acc = if (result.success) accuracy(result, cam, 0f to 0f) else null
        println("runner, latency 150 ms, settle 30 ms, no extension: ${result.failure ?: acc}")
        assertFalse(result.success && acc!!.foundFraction > 0.5f && acc.wrongFound == 0)
    }
}
