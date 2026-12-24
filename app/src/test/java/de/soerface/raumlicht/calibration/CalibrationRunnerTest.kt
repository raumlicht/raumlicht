package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.CalibrationTestSupport.accuracy
import de.soerface.raumlicht.calibration.CalibrationTestSupport.camera
import de.soerface.raumlicht.calibration.sim.LedHistory
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.calibration.sim.VirtualFrameSource
import de.soerface.raumlicht.wled.WledLinkMonitor
import de.soerface.raumlicht.wled.sim.LayoutShape
import de.soerface.raumlicht.wled.sim.SimulatedWledDevice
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
import kotlin.time.Duration.Companion.minutes

/** The full loop: patterns to a simulated device, frames from a lagging virtual camera. */
@OptIn(ExperimentalCoroutinesApi::class)
class CalibrationRunnerTest {
    private fun TestScope.calibrate(
        latencyMillis: Long,
        config: CalibrationConfig,
        reportExposure: Boolean = true,
        cameraConfig: VirtualCameraConfig = VirtualCameraConfig(noise = 3f),
        onRunner: (CalibrationRunner) -> Unit = {},
        withLink: Boolean = false,
    ): Pair<CalibrationResult?, List<CaptureProgress>> {
        val cam = camera(LayoutShape.SPIRAL, cameraConfig)
        val device = SimulatedWledDevice(cam.layout, backgroundScope, SimulatedWledDevice.Transport.DIRECT)
        val clock = { currentTime * 1_000_000 }
        val history = LedHistory(device.leds.value, clock)
        backgroundScope.launch(Dispatchers.Unconfined) { device.leds.collect { history.record(it) } }
        val source = VirtualFrameSource(cam, history, clock, fps = 30, latencyMillis = latencyMillis, reportExposure = reportExposure)
        val link = if (withLink) WledLinkMonitor({ device.info() }, clock).also { l -> backgroundScope.launch { l.run() } } else null
        val runner = CalibrationRunner(device.openOutput(150), source, config, clock, link = link)
        onRunner(runner)
        val progress = ArrayList<CaptureProgress>()
        var result: CalibrationResult? = null
        var done = false
        var error: Throwable? = null
        backgroundScope.launch {
            try {
                val outcome = runner.capture { progress += it }
                result = (outcome as? CaptureOutcome.Completed)?.let { runner.decode(it) }
            } catch (e: Throwable) {
                error = e
            } finally {
                done = true
            }
        }
        testScheduler.advanceUntilIdle()
        while (!done) {
            testScheduler.advanceTimeBy(100)
            testScheduler.runCurrent()
        }
        error?.let { throw it }
        return result to progress
    }

    @Test
    fun settleCoversLatency() = runTest(timeout = 30.minutes) {
        val (r, progress) = calibrate(latencyMillis = 120, config = CalibrationConfig(settleMillis = 200))
        val result = r!!
        assertTrue(result.failure?.message, result.success)
        assertEquals(11, progress.last().frame)
        assertEquals(11, progress.last().total)
        val cam = camera(LayoutShape.SPIRAL)
        val acc = accuracy(result, cam, 0f to 0f)
        println("runner, latency 120 ms, settle 200 ms: $acc")
        assertTrue(acc.foundFraction > 0.95f)
        assertEquals(0, acc.wrongFound)
    }

    @Test
    fun shortSettleTimeIsExtendedWhenFramesAreStale() = runTest(timeout = 30.minutes) {
        // the camera lags 150 ms but the app only waits 30 ms: the change detection must wait
        val (r, _) = calibrate(latencyMillis = 150, config = CalibrationConfig(settleMillis = 30))
        val result = r!!
        assertTrue(result.failure?.message, result.success)
        val acc = accuracy(result, camera(LayoutShape.SPIRAL), 0f to 0f)
        println("runner, latency 150 ms, settle 30 ms: $acc")
        assertTrue(acc.foundFraction > 0.95f)
        assertEquals(0, acc.wrongFound)
    }

    @Test
    fun withoutExtensionTooShortSettleTimeFails() = runTest(timeout = 30.minutes) {
        // a camera without exposure timestamps: the runner cannot skip the frames from before the show
        val (result, _) = calibrate(latencyMillis = 150, config = CalibrationConfig(settleMillis = 30, settleExtensionMillis = 0), reportExposure = false)
        // the camera always shows an older pattern: the capture stops (the strip "does not
        // respond"), or nothing decodes to a consistent strip
        val cam = camera(LayoutShape.SPIRAL)
        val acc = if (result?.success == true) accuracy(result, cam, 0f to 0f) else null
        println("runner, latency 150 ms, settle 30 ms, no extension: ${result?.failure ?: acc ?: "aborted"}")
        assertFalse(result != null && result.success && acc!!.foundFraction > 0.5f && acc.wrongFound == 0)
    }

    /**
     * Only a stretch of the strip is in view (the rest behind furniture, or a 3D view from the
     * side), in a lit and in a bright room. Some patterns change none of the visible LEDs: with
     * WLED's own signal (as in the app) that must not pause the capture or say "strip does not
     * respond"; image only, it may check the strip but must finish. The visible LEDs are found.
     */
    @Test
    fun partlyVisibleStripIsFollowed() = runTest(timeout = 30.minutes) {
        val rooms = listOf(
            "lit" to VirtualCameraConfig(noise = 3f),
            "bright" to VirtualCameraConfig(ambient = 120f, texture = 40f, ledBrightness = 160f, noise = 6f),
        )
        for ((room, cfg) in rooms) for (visible in listOf(0 until 12, 40 until 52, 100 until 110, 138 until 150, 70 until 75)) for (withLink in listOf(true, false)) {
            val hidden = (0 until 150).toSet() - visible.toSet()
            var runner: CalibrationRunner? = null
            // 5 LEDs are fewer than the 3D walk's 5 % of 150: here only the capture counts
            val (r, _) = calibrate(80, CalibrationConfig(minFoundFraction = 0.03f), cameraConfig = cfg.copy(occluded = hidden), onRunner = { runner = it }, withLink = withLink)
            val t = runner!!.timings
            val result = r ?: throw AssertionError("$room $visible link $withLink: stopped: ${t.stopped}\n${t.summary()}")
            val acc = if (result.success) accuracy(result, camera(LayoutShape.SPIRAL), 0f to 0f, visible.toSet()) else null
            println("$room, LEDs $visible visible, link $withLink: ${acc ?: result.failure}; unchanged ${t.unchangedFrames}, stale ${t.staleTimeouts}, drop-outs ${t.dropouts}, " + "%.1f s".format(t.totalSeconds()))
            if (withLink) {
                assertEquals("$room $visible", 0, t.staleTimeouts)
                assertEquals("$room $visible", 0, t.dropouts)
            }
            assertTrue("$room $visible: ${result.failure}", result.success)
            assertTrue("$room $visible: $acc", acc!!.foundFraction >= 0.9f)
            assertEquals(0, acc.wrongFound)
        }
    }
}
