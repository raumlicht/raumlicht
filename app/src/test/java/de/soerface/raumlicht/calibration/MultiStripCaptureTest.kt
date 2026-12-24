package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.sim.LaggyLedOutput
import de.soerface.raumlicht.calibration.sim.LedHistory
import de.soerface.raumlicht.calibration.sim.SimulatedMotion
import de.soerface.raumlicht.calibration.sim.VirtualCamera
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.calibration.sim.VirtualFrameSource
import de.soerface.raumlicht.rooms.MapSegment
import de.soerface.raumlicht.rooms.RoomAddressing
import de.soerface.raumlicht.wled.LedOutput
import de.soerface.raumlicht.wled.RoomLinkMonitor
import de.soerface.raumlicht.wled.RoomOutput
import de.soerface.raumlicht.wled.WledLinkMonitor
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
 * Joint 2D calibration of a room: several simulated strips side by side in one camera view, one
 * Gray-code sequence over the room-global LED index, each device with its own network lag.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MultiStripCaptureTest {
    class Strip(val shape: LayoutShape, val leds: Int, val lagMillis: LongRange?)

    class RoomRun(
        val result: CalibrationResult?,
        val outcome: CaptureOutcome,
        val accuracy: Accuracy?,
        /** Per strip: found fraction, mean error of the estimated LEDs to the truth (px). */
        val perStrip: List<Pair<Float, Float>>,
        val frames: Int,
        val seconds: Double,
        val spreadMs: Double?,
        val truth: List<Pair<Float, Float>>,
    )

    private fun TestScope.simulateRoom(strips: List<Strip>, config: CalibrationConfig, seed: Long = 1, occluded: Set<Int> = emptySet(), offsets: List<VirtualLayout.Point>? = null): RoomRun {
        val devices = strips.map { SimulatedWledDevice(VirtualLayout.create(it.shape, it.leds), backgroundScope, SimulatedWledDevice.Transport.DIRECT) }
        val scene = SimulatedRoomScene(devices, backgroundScope, offsets)
        val cam = VirtualCamera(scene.layout, VirtualCameraConfig(noise = 3f, seed = seed, occluded = occluded))
        val clock = { currentTime * 1_000_000 }
        val history = LedHistory(scene.leds.value, clock)
        backgroundScope.launch(Dispatchers.Unconfined) { scene.leds.collect { history.record(it) } }
        val monitor = MotionMonitor(MotionMonitor.pxPerRadian(MotionMonitor.DEFAULT_FOV_DEGREES, 640))
        val motion = SimulatedMotion()
        backgroundScope.launch { motion.feed(monitor, clock) }
        val source = VirtualFrameSource(cam, history, clock, fps = 30, latencyMillis = 75, exposureMillis = 25)
        val addressing = RoomAddressing(strips.mapIndexed { i, s -> MapSegment("d$i", s.leds) })
        val outputs: List<LedOutput> = devices.mapIndexed { i, d ->
            val direct = d.openOutput(strips[i].leds)
            strips[i].lagMillis?.let { LaggyLedOutput(direct, backgroundScope, clock, it.first, it.last, seed + i) } ?: direct
        }
        val room = RoomOutput(addressing, outputs)
        val link = RoomLinkMonitor(devices.mapIndexed { i, d -> "d$i" to WledLinkMonitor({ d.info() }, clock) })
        backgroundScope.launch { link.run() }
        val runner = CalibrationRunner(room, source, config, clock, monitor, link = link)
        var run: RoomRun? = null
        var error: Throwable? = null
        backgroundScope.launch {
            try {
                room.show(runner.patterns.frame(PatternStep.AllOn))
                kotlinx.coroutines.delay(1_000)
                val start = currentTime
                val outcome = runner.capture { }
                val seconds = (currentTime - start) / 1000.0
                val result = (outcome as? CaptureOutcome.Completed)?.let { runner.decode(it) }
                val ok = result?.takeIf { it.success }
                val acc = ok?.let { CalibrationTestSupport.accuracy(it, cam, 0f to 0f) }
                val perStrip = (0 until addressing.size).map { d ->
                    val r = addressing.range(d)
                    val leds = ok?.leds?.filter { it.index in r }.orEmpty()
                    val found = leds.count { !it.estimated }.toFloat() / r.count()
                    val est = leds.filter { it.estimated }.map { hypot(it.x - cam.positions[it.index].first, it.y - cam.positions[it.index].second) }
                    found to (if (est.isEmpty()) 0f else est.average().toFloat())
                }
                run = RoomRun(result, outcome, acc, perStrip, runner.timings.steps, seconds, runner.timings.deviceSpreadMs, cam.positions)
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

    private val threeStrips = listOf(
        Strip(LayoutShape.FREEFORM, 80, 20L..40L),
        Strip(LayoutShape.S_CURVE, 60, 90L..140L),
        Strip(LayoutShape.ZIGZAG, 50, 160L..240L),
    )

    private fun room(strips: List<Strip>) = RoomAddressing(strips.mapIndexed { i, s -> MapSegment("d$i", s.leds) })

    /** Lags as on a busy Wi-Fi: each device its own path, overlapping ranges. */
    private val wifiStrips = listOf(
        Strip(LayoutShape.FREEFORM, 80, 20L..60L),
        Strip(LayoutShape.S_CURVE, 60, 40L..120L),
        Strip(LayoutShape.ZIGZAG, 50, 70L..180L),
    )

    private fun compare(name: String, strips: List<Strip>, configs: List<Pair<String, CalibrationConfig>>, runs: Int, sim: (List<Strip>, CalibrationConfig, Long) -> RoomRun): List<List<RoomRun>> {
        println("$name (${strips.joinToString { "${it.leds} LEDs, lag ${it.lagMillis} ms" }}), $runs runs each:")
        println("| config | found % | mean err px | wrong | est. err A/B/C px | frames | time s | spread ms |")
        println("|---|---|---|---|---|---|---|---|")
        return configs.map { (label, cfg) ->
            val rs = (1L..runs).map { sim(strips, cfg, it) }
            println(
                "| %s | %.1f | %.2f | %d | %s | %.1f | %.1f | %s |".format(
                    label,
                    rs.mapNotNull { it.accuracy?.foundFraction }.average() * 100,
                    rs.mapNotNull { it.accuracy?.meanError }.average(),
                    rs.sumOf { it.accuracy?.wrongFound ?: 999 },
                    (0 until strips.size).joinToString("/") { d -> "%.0f".format(rs.map { it.perStrip[d].second }.average()) },
                    rs.map { it.frames }.average(),
                    rs.map { it.seconds }.average(),
                    rs.mapNotNull { it.spreadMs }.maxOrNull()?.let { "%.0f".format(it) } ?: "-",
                ),
            )
            rs
        }
    }

    private fun configs(strips: List<Strip>): List<Pair<String, CalibrationConfig>> {
        val breaks = room(strips).breaks.toList()
        return listOf(
            "one strip prior, no wait" to CalibrationConfig(),
            "strip breaks, no wait" to CalibrationConfig(stripBreaks = breaks),
            "strip breaks + wait for slowest" to CalibrationConfig(stripBreaks = breaks, waitForSlowestDevice = true),
        )
    }

    @Test
    fun threeStripsWithDifferentLagsInOneView() = runTest(timeout = kotlin.time.Duration.parse("10m")) {
        val sim = { st: List<Strip>, c: CalibrationConfig, seed: Long -> simulateRoom(st, c, seed) }
        val wifi = compare("Wi-Fi lags", wifiStrips, configs(wifiStrips), 4, sim).last()
        for (r in wifi) {
            val a = r.accuracy!!
            assertTrue("found ${a.foundFraction}", a.foundFraction >= 0.97f)
            assertEquals(0, a.wrongFound)
            assertTrue("mean ${a.meanError}", a.meanError < 0.5f)
            assertTrue("every strip found: ${r.perStrip}", r.perStrip.all { it.first >= 0.9f })
            assertTrue("spread measured: ${r.spreadMs}", (r.spreadMs ?: 0.0) >= 30.0)
        }
        // one device far behind the others (20 against 240 ms): slower, still nearly perfect
        val far = compare("Far apart", threeStrips, configs(threeStrips).takeLast(1), 4, sim).last()
        for (r in far) {
            assertTrue(r.accuracy!!.foundFraction >= 0.97f)
            assertTrue(r.accuracy.wrongFound <= 1)
        }
    }

    @Test
    fun hiddenStripEndsAreNotPulledToTheNextStrip() = runTest(timeout = kotlin.time.Duration.parse("5m")) {
        val strips = wifiStrips.map { Strip(it.shape, it.leds, null) }
        // the last 8 LEDs of A and the first 8 of B behind furniture; B hangs below A, so the
        // straight line from A's last visible LED to B's first one crosses empty wall
        val hidden = (72 until 88).toSet()
        val layouts = strips.map { VirtualLayout.create(it.shape, it.leds) }
        val offsets = listOf(
            VirtualLayout.Point(-layouts[0].minX, -layouts[0].minY),
            VirtualLayout.Point(-layouts[1].minX + layouts[0].width * 0.5f, -layouts[1].minY + layouts[0].height + 60f),
            VirtualLayout.Point(-layouts[2].minX + layouts[0].width + 30f, -layouts[2].minY),
        )
        val sim = { st: List<Strip>, c: CalibrationConfig, seed: Long -> simulateRoom(st, c, seed, hidden, offsets) }
        val rows = compare("End of A and start of B hidden, no lag", strips, configs(strips).take(2), 2, sim)
        val without = rows[0].map { it.perStrip[0].second + it.perStrip[1].second }.average()
        val with = rows[1].map { it.perStrip[0].second + it.perStrip[1].second }.average()
        assertTrue("estimates with breaks $with px, without $without px", with < without)
    }

    @Test
    fun oneDeviceRoomIsUnchanged() = runTest {
        // the room output passes one device's frames through: same frames as before rooms
        val strips = listOf(Strip(LayoutShape.SPIRAL, 150, null))
        val r = simulateRoom(strips, CalibrationConfig(stripBreaks = room(strips).breaks.toList()))
        assertEquals(11, r.frames)
        assertTrue(r.accuracy!!.foundFraction >= 0.99f)
        assertEquals(0, r.accuracy.wrongFound)
    }
}
