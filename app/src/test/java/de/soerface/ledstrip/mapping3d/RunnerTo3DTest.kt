package de.soerface.ledstrip.mapping3d

import de.soerface.ledstrip.calibration.CalibrationConfig
import de.soerface.ledstrip.calibration.CalibrationResult
import de.soerface.ledstrip.calibration.CalibrationRunner
import de.soerface.ledstrip.calibration.CaptureOutcome
import de.soerface.ledstrip.calibration.sim.CameraPose3D
import de.soerface.ledstrip.calibration.sim.Layout3DShape
import de.soerface.ledstrip.calibration.sim.LedHistory
import de.soerface.ledstrip.calibration.sim.VirtualCamera3D
import de.soerface.ledstrip.calibration.sim.VirtualFrameSource
import de.soerface.ledstrip.wled.sim.SimulatedWledDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * The full loop per view as the app will run it: CalibrationRunner shows the patterns on a
 * simulated WLED device, a lagging virtual 3D camera films them, the decoder finds the LEDs and
 * the views go into the Reconstructor.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RunnerTo3DTest {
    private fun TestScope.capture(cam: VirtualCamera3D): CalibrationResult {
        val device = SimulatedWledDevice(cam.camera.layout, backgroundScope, SimulatedWledDevice.Transport.DIRECT)
        val clock = { testScheduler.currentTime * 1_000_000 }
        val history = LedHistory(device.leds.value, clock)
        backgroundScope.launch(Dispatchers.Unconfined) { device.leds.collect { history.record(it) } }
        val source = VirtualFrameSource(cam.camera, history, clock, fps = 30, latencyMillis = 80)
        val runner = CalibrationRunner(device.openOutput(cam.layout.size), source, CalibrationConfig(minFoundFraction = 0.05f), clock)
        var result: CalibrationResult? = null
        backgroundScope.launch {
            val outcome = runner.capture()
            result = runner.decode((outcome as CaptureOutcome.Completed).captures)
        }
        testScheduler.advanceUntilIdle()
        while (result == null) {
            testScheduler.advanceTimeBy(100)
            testScheduler.runCurrent()
        }
        return requireNotNull(result)
    }

    @Test
    fun treeThroughTheRunner() = runTest {
        val lay = Mapping3DTestSupport.layout(Layout3DShape.TREE)
        val c = lay.centroid
        val rec = Reconstructor(lay.size)
        val random = Random(1)
        var last: ReconstructionUpdate? = null
        for (k in 0 until 6) {
            val cam = VirtualCamera3D(lay, CameraPose3D.orbit(c, 200.0, k * 60.0, c.y + 60, target = c), Mapping3DTestSupport.INTRINSICS)
            val result = capture(cam)
            assertTrue(result.failure?.message, result.success)
            last = rec.addView(ViewObservation.fromCalibration(k, result, Mapping3DTestSupport.INTRINSICS, cam.gravity(random, 0.5)))
        }
        val acc = Mapping3DTestSupport.accuracy(rec.result(), lay)
        println("runner -> 3D: " + acc.toString())
        assertEquals(6, last!!.linkedViews.size)
        assertTrue(acc.toString(), acc.meanCm < 1.0 && acc.maxCm < 3.0)
    }
}
