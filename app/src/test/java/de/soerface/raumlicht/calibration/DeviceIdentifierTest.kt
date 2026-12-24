package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.sim.LaggyLedOutput
import de.soerface.raumlicht.calibration.sim.LedHistory
import de.soerface.raumlicht.calibration.sim.VirtualCamera
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.calibration.sim.VirtualFrameSource
import de.soerface.raumlicht.wled.LedOutput
import de.soerface.raumlicht.wled.sim.LayoutShape
import de.soerface.raumlicht.wled.sim.SimulatedRoomScene
import de.soerface.raumlicht.wled.sim.SimulatedWledDevice
import de.soerface.raumlicht.wled.sim.VirtualLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/**
 * Camera identify: several simulated devices blink their codes at once; the ones in view are
 * found where their LEDs are, the others reported as not seen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeviceIdentifierTest {
    private class Run(val result: IdentifyResult, val seconds: Double, val centres: List<Pair<Float, Float>>, val size: Pair<Int, Int>)

    private fun TestScope.identify(
        strips: List<Pair<LayoutShape, Int>>,
        hidden: Set<Int> = emptySet(),
        lags: List<LongRange?> = strips.map { null },
        seed: Long = 1,
        partlyHidden: Map<Int, Float> = emptyMap(),
    ): Run {
        val devices = strips.map { (shape, n) -> SimulatedWledDevice(VirtualLayout.create(shape, n), backgroundScope, SimulatedWledDevice.Transport.DIRECT) }
        val scene = SimulatedRoomScene(devices, backgroundScope)
        val offsets = strips.runningFold(0) { a, s -> a + s.second }
        val occluded = hidden.flatMap { d -> offsets[d] until offsets[d + 1] }.toSet() +
            partlyHidden.flatMap { (d, f) -> offsets[d] until offsets[d] + (f * strips[d].second).toInt() }
        val cam = VirtualCamera(scene.layout, VirtualCameraConfig(noise = 3f, seed = seed, occluded = occluded))
        val clock = { currentTime * 1_000_000 }
        val history = LedHistory(scene.leds.value, clock)
        backgroundScope.launch(Dispatchers.Unconfined) { scene.leds.collect { history.record(it) } }
        val source = VirtualFrameSource(cam, history, clock, fps = 30, latencyMillis = 75, exposureMillis = 25)
        val outputs: List<LedOutput> = devices.mapIndexed { i, d ->
            val direct = d.openOutput(strips[i].second)
            lags[i]?.let { LaggyLedOutput(direct, backgroundScope, clock, it.first, it.last, seed + i) } ?: direct
        }
        val identifier = DeviceIdentifier(outputs, source, clock)
        var run: Run? = null
        var error: Throwable? = null
        backgroundScope.launch {
            try {
                identifier.output.show(identifier.patterns.frame(PatternStep.AllOn))
                kotlinx.coroutines.delay(1_000)
                val start = currentTime
                val r = identifier.identify()
                // true centre of each device's visible LEDs in the picture
                val centres = strips.indices.map { d ->
                    val ids = (offsets[d] until offsets[d + 1]).filter { it !in occluded }
                    if (ids.isEmpty()) -1f to -1f
                    else ids.map { cam.positions[it].first }.average().toFloat() to ids.map { cam.positions[it].second }.average().toFloat()
                }
                run = Run(r, (currentTime - start) / 1000.0, centres, cam.config.width to cam.config.height)
            } catch (e: Throwable) {
                error = e
            }
        }
        testScheduler.advanceUntilIdle()
        while (run == null && error == null) {
            testScheduler.advanceTimeBy(100)
            testScheduler.runCurrent()
        }
        error?.let { throw it }
        return run!!
    }

    private fun Run.errorPx(d: Int): Float {
        val v = result.visible.first { it.device == d }
        val (cx, cy) = centres[d]
        return hypot(v.x * size.first - cx, v.y * size.second - cy)
    }

    private fun Run.report(label: String) = println(
        "%s: %d frames, %.1f s, visible %s, not seen %s, centre error %s px".format(
            label, result.frames, seconds, result.visible.map { it.device }, result.notSeen,
            result.visible.joinToString(" / ") { "%.1f".format(errorPx(it.device)) },
        ),
    )

    private val three = listOf(LayoutShape.FREEFORM to 80, LayoutShape.S_CURVE to 60, LayoutShape.ZIGZAG to 50)

    @Test
    fun threeDevicesOneOutOfView() = runTest {
        val r = identify(three, hidden = setOf(1))
        r.report("3 devices, #1 out of view")
        assertTrue(r.result.failure, r.result.success)
        assertEquals(setOf(0, 2), r.result.visible.map { it.device }.toSet())
        assertEquals(listOf(1), r.result.notSeen)
        for (d in listOf(0, 2)) assertTrue("device $d off by ${r.errorPx(d)} px", r.errorPx(d) < 6f)
        // all-on, all-off, 2 bits (4 codes: none + 3 devices), all-on again
        assertEquals(5, r.result.frames)
        assertTrue("took ${r.seconds} s", r.seconds < 3.0)
    }

    @Test
    fun allVisibleWithWifiLags() = runTest {
        val lags = listOf(20L..60L, 40L..120L, 70L..180L)
        for (seed in 1L..3L) {
            val r = identify(three, lags = lags, seed = seed)
            r.report("3 devices with Wi-Fi lags, seed $seed")
            assertEquals(setOf(0, 1, 2), r.result.visible.map { it.device }.toSet())
            for (d in 0..2) assertTrue("device $d off by ${r.errorPx(d)} px", r.errorPx(d) < 6f)
        }
    }

    @Test
    fun halfHiddenStripIsStillFoundAtItsVisiblePart() = runTest {
        val r = identify(three, partlyHidden = mapOf(0 to 0.5f))
        r.report("3 devices, half of #0 hidden")
        assertEquals(setOf(0, 1, 2), r.result.visible.map { it.device }.toSet())
        assertTrue(r.errorPx(0) < 6f)
    }

    @Test
    fun sevenDevices() = runTest {
        val shapes = listOf(LayoutShape.FREEFORM, LayoutShape.S_CURVE, LayoutShape.ZIGZAG)
        val strips = (0 until 7).map { shapes[it % 3] to 30 + 5 * it }
        val r = identify(strips, hidden = setOf(3, 5))
        r.report("7 devices, #3 and #5 out of view")
        assertEquals(setOf(0, 1, 2, 4, 6), r.result.visible.map { it.device }.toSet())
        assertEquals(listOf(3, 5), r.result.notSeen)
        // 3 bits for 8 codes
        assertEquals(6, r.result.frames)
    }

    @Test
    fun oneDevice() = runTest {
        val r = identify(listOf(LayoutShape.S_CURVE to 139))
        r.report("1 device")
        assertEquals(listOf(0), r.result.visible.map { it.device })
        val gone = identify(listOf(LayoutShape.S_CURVE to 139), hidden = setOf(0))
        gone.report("1 device out of view")
        assertTrue(gone.result.visible.isEmpty())
        assertEquals(listOf(0), gone.result.notSeen)
    }
}
