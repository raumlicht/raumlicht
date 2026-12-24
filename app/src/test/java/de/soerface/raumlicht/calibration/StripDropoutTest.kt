package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.CalibrationTestSupport.accuracy
import de.soerface.raumlicht.calibration.CalibrationTestSupport.camera
import de.soerface.raumlicht.calibration.CaptureSimSupport.simulate
import de.soerface.raumlicht.calibration.sim.LedHistory
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.calibration.sim.VirtualFrameSource
import de.soerface.raumlicht.wled.WledLinkMonitor
import de.soerface.raumlicht.wled.sim.LayoutShape
import de.soerface.raumlicht.wled.sim.SimulatedWledDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.minutes

/**
 * The strip stops following the stream mid-capture (lost UDP packets: WLED leaves realtime mode
 * after its 2.5 s timeout and plays its own effect). The capture must pause, wait for the strip
 * and retake what it took blindly, or stop with a clear message; never decode garbage.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StripDropoutTest {
    private class Run(
        val outcome: CaptureOutcome,
        val result: CalibrationResult?,
        val progress: List<CaptureProgress>,
        val runner: CalibrationRunner,
        val endMillis: Long,
    )

    /**
     * Calibrates while realtime packets are lost from [dropFrom] for [dropFor] ms (forever if
     * null). [unreachable]: HTTP fails during the outage, too. [withLink]: poll WLED's `live`.
     */
    private fun TestScope.calibrate(
        dropFrom: Long,
        dropFor: Long?,
        withLink: Boolean = true,
        unreachable: Boolean = false,
        dropRealtime: Boolean = true,
        config: CalibrationConfig = CalibrationConfig(),
    ): Run {
        val cam = camera(LayoutShape.SPIRAL, VirtualCameraConfig(noise = 3f))
        val device = SimulatedWledDevice(cam.layout, backgroundScope, SimulatedWledDevice.Transport.DIRECT)
        val clock = { currentTime * 1_000_000 }
        val history = LedHistory(device.leds.value, clock)
        backgroundScope.launch(Dispatchers.Unconfined) { device.leds.collect { history.record(it) } }
        val source = VirtualFrameSource(cam, history, clock, fps = 30, latencyMillis = 80)
        val link = if (withLink) WledLinkMonitor({ device.info() }, clock) else null
        link?.let { l -> backgroundScope.launch { l.run() } }
        backgroundScope.launch {
            delay(dropFrom)
            device.dropRealtime = dropRealtime
            device.unreachable = unreachable
            if (dropFor != null) {
                delay(dropFor)
                device.dropRealtime = false
                device.unreachable = false
            }
        }
        val output = device.openOutput(150)
        val runner = CalibrationRunner(output, source, config, clock, link = link)
        runner.timings.linkInfo = { link?.summary() ?: "" }
        val progress = ArrayList<CaptureProgress>()
        var run: Run? = null
        backgroundScope.launch {
            // like the app: the framing pattern was streaming before the capture
            output.show(runner.patterns.frame(PatternStep.AllOn))
            delay(1_500)
            val outcome = runner.capture { progress += it }
            run = Run(outcome, (outcome as? CaptureOutcome.Completed)?.let { runner.decode(it) }, progress, runner, currentTime)
        }
        testScheduler.advanceUntilIdle()
        while (run == null) {
            testScheduler.advanceTimeBy(100)
            testScheduler.runCurrent()
        }
        return run!!
    }

    private fun assertRecovered(run: Run, label: String) {
        println("$label:\n${run.runner.timings.summary()}")
        assertTrue("$label: ${run.outcome}", run.outcome is CaptureOutcome.Completed)
        assertTrue("paused", run.progress.any { it.stripLost })
        assertTrue("resumed", !run.progress.last().stripLost)
        assertTrue(run.runner.timings.dropouts >= 1)
        val result = run.result!!
        assertTrue(result.failure?.message, result.success)
        val acc = accuracy(result, camera(LayoutShape.SPIRAL), 0f to 0f)
        println("$label: $acc")
        assertTrue(acc.foundFraction > 0.95f)
        assertEquals(0, acc.wrongFound)
    }

    @Test
    fun threeSecondDropoutPausesAndRecovers() = runTest(timeout = 30.minutes) {
        assertRecovered(calibrate(dropFrom = 2_000, dropFor = 3_000), "3 s drop-out, WLED polled")
    }

    @Test
    fun dropoutIsSeenInTheImageWithoutPolling() = runTest(timeout = 30.minutes) {
        assertRecovered(calibrate(dropFrom = 2_000, dropFor = 3_000, withLink = false), "3 s drop-out, image only")
    }

    @Test
    fun wifiOutageWithHttpRecovers() = runTest(timeout = 30.minutes) {
        assertRecovered(calibrate(dropFrom = 2_000, dropFor = 5_000, unreachable = true), "5 s Wi-Fi outage")
    }

    @Test
    fun deviceSignalRetakesTheFramesSinceTheDropout() = runTest(timeout = 30.minutes) {
        // HTTP fails for 4 s, the image looks fine: the device signal alone pauses the capture,
        // and every frame of the last seconds is taken again (a slow capture, ~0.4 s per frame,
        // so that it still runs when the missing answers count: 3 s)
        val run = calibrate(dropFrom = 1_700, dropFor = 4_000, unreachable = true, dropRealtime = false, config = CalibrationConfig(settleMillis = 350))
        assertRecovered(run, "HTTP outage")
        assertTrue(run.runner.timings.framesRetakenAfterDropout > 3)
    }

    @Test
    fun stripThatNeverRecoversAborts() = runTest(timeout = 30.minutes) {
        val run = calibrate(dropFrom = 2_000, dropFor = null)
        val outcome = run.outcome
        assertTrue("$outcome", outcome is CaptureOutcome.Aborted)
        outcome as CaptureOutcome.Aborted
        assertEquals(CaptureAbort.STRIP_NOT_RESPONDING, outcome.reason)
        assertEquals(CalibrationRunner.STRIP_NOT_RESPONDING, outcome.message)
        println("never recovers: ${outcome.detail}\n${run.runner.timings.summary()}")
        // ~10 s of waiting, not forever
        assertTrue("took ${run.endMillis} ms", run.endMillis < 2_000 + 5_000 + 12_000)
    }

    @Test
    fun stripThatNeverRecoversAbortsWithoutPolling() = runTest(timeout = 30.minutes) {
        val run = calibrate(dropFrom = 2_000, dropFor = null, withLink = false)
        val outcome = run.outcome
        assertTrue("$outcome", outcome is CaptureOutcome.Aborted)
        assertEquals(CaptureAbort.STRIP_NOT_RESPONDING, (outcome as CaptureOutcome.Aborted).reason)
        assertEquals(CalibrationRunner.STRIP_NOT_RESPONDING, outcome.message)
    }

    /**
     * The phone drifts during the pause (hand-held, ~2.5° over the capture) and only part of the
     * strip is in view: the check that the strip responds again must still recognise its LEDs
     * (it compensates the drift and needs no full view).
     */
    @Test
    fun recoversWhileDriftingWithAPartialView() = runTest(timeout = 30.minutes) {
        val pxPerDegree = (MotionMonitor.pxPerRadian(MotionMonitor.DEFAULT_FOV_DEGREES, 640) * kotlin.math.PI / 180).toFloat()
        val visible = (30 until 75).toSet()
        for (withLink in listOf(true, false)) {
            val run = run {
                simulate(
                    CaptureSimSupport.Sim(
                        shape = LayoutShape.SPIRAL,
                        camera = VirtualCameraConfig(noise = 3f, occluded = (0 until 150).toSet() - visible),
                        config = CalibrationConfig(minFoundFraction = 0.05f),
                        // drifting from the start of the capture (1 s), so the truth is at the first frame
                        trace = { t ->
                            val d = maxOf(0.0, t - 1.0)
                            DarkRoomTest.tremor(t) + de.soerface.raumlicht.calibration.sim.CameraPose((0.6 * pxPerDegree * d).toFloat(), (0.3 * pxPerDegree * d).toFloat())
                        },
                        withLink = withLink,
                        dropoutAtMillis = 600,
                    ),
                    visible,
                )
            }
            println("drift + partial view, link $withLink: ${run.outcome}, ${run.accuracy}\n${run.runner.timings.summary()}")
            assertTrue("${run.outcome}", run.completed != null)
            assertTrue(run.runner.timings.dropouts >= 1)
            assertTrue("${run.accuracy}", run.accuracy!!.foundFraction > 0.9f)
            assertEquals(0, run.accuracy!!.wrongFound)
        }
    }
}
