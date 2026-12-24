package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.CaptureSimSupport.Sim
import de.soerface.raumlicht.calibration.CaptureSimSupport.simulate
import de.soerface.raumlicht.calibration.DarkRoomTest.Companion.tremor
import de.soerface.raumlicht.calibration.sim.CameraPose
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.wled.sim.LayoutShape
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.math.PI

/**
 * Fast (default: 11 frames, change-triggered) against robust (inverse and sparse frames, 23)
 * through the whole runner, every layout, under the conditions of the owner's real captures.
 * Prints the table that is in the README.
 */
class CaptureModeComparisonTest {
    private val pxPerDegree = (MotionMonitor.pxPerRadian(MotionMonitor.DEFAULT_FOV_DEGREES, 640) * PI / 180).toFloat()

    private class Case(val name: String, val sim: (LayoutShape, CalibrationConfig) -> Sim, val visible: Set<Int>? = null)

    private val hidden = setOf(10, 11, 12, 70, 71, 72, 73, 74, 149)
    private val cases = listOf(
        Case("noise 8", { s, c -> Sim(s, VirtualCameraConfig(noise = 8f), c) }),
        Case("bloom", { s, c -> Sim(s, VirtualCameraConfig(ledBrightness = 800f, ledSigma = 2.0f, haloSigma = 6f, haloGain = 0.2f, noise = 5f), c) }),
        Case("bright room", { s, c -> Sim(s, VirtualCameraConfig(ambient = 120f, texture = 40f, ledBrightness = 160f, noise = 6f), c) }),
        Case("dark room", { s, c -> Sim(s, VirtualCameraConfig(ambient = 0f, texture = 0f, brightSpots = false, noise = 8f), c, exposureMillis = 33, trace = { tremor(it) }) }),
        Case("shake + drift", { s, c ->
            Sim(s, VirtualCameraConfig(noise = 4f), c, trace = { t -> tremor(t) + CameraPose((pxPerDegree * t).toFloat(), (0.4 * pxPerDegree * t).toFloat()) })
        }),
        Case("occlusion", { s, c -> Sim(s, VirtualCameraConfig(noise = 3f, occluded = hidden), c) }, (0 until 150).toSet() - hidden),
        Case("LED lag 60-250 ms", { s, c -> Sim(s, VirtualCameraConfig(noise = 3f), c, ledLag = 60L..250L) }),
        Case("flickering LEDs", { s, c -> Sim(s, VirtualCameraConfig(noise = 3f, flicker = setOf(20, 77, 78, 130)), c) }),
    )

    private class Row(val found: Float, val mean: Float, val max: Float, val wrong: Int, val frames: Int, val millis: Long, val ok: Boolean)

    @Test
    fun fastAgainstRobust() = runTest(timeout = 30.minutes) {
        val modes = listOf("fast" to CalibrationConfig(), "robust" to CalibrationConfig().robust())
        val table = StringBuilder()
        table.appendLine("| condition | mode | found % (min) | mean err px | max err px | wrong | frames | time s |")
        table.appendLine("|---|---|---|---|---|---|---|---|")
        val summary = HashMap<String, MutableList<Row>>()
        for (case in cases) for ((mode, config) in modes) {
            val rows = LayoutShape.entries.map { shape ->
                val run = simulate(case.sim(shape, config), case.visible)
                val a = run.accuracy
                println("${case.name} $mode $shape: ${run.outcome} ${a ?: run.result?.failure}, frames ${run.frames}, ${run.durationMillis} ms\n${run.runner.timings.summary()}")
                Row(a?.foundFraction ?: 0f, a?.meanError ?: Float.NaN, a?.maxError ?: Float.NaN, a?.wrongFound ?: 0, run.frames, run.durationMillis, a != null)
            }
            summary.getOrPut(mode) { ArrayList() } += rows
            table.appendLine(
                "| %s | %s | %.1f (%.1f) | %.2f | %.2f | %d | %.1f | %.1f |".format(
                    case.name, mode, 100 * rows.map { it.found }.average(), 100 * rows.minOf { it.found },
                    rows.map { it.mean }.average(), rows.maxOf { it.max }, rows.sumOf { it.wrong },
                    rows.map { it.frames }.average(), rows.map { it.millis }.average() / 1000,
                ),
            )
            for (r in rows) {
                assertTrue("${case.name} $mode failed", r.ok)
                assertTrue("${case.name} $mode found ${r.found}", r.found >= 0.9f)
                assertTrue("${case.name} $mode wrong ${r.wrong}", r.wrong <= 1)
            }
        }
        println(table)
        val fast = summary.getValue("fast")
        val robust = summary.getValue("robust")
        println("all: fast %.2f s, %.1f frames, mean err %.2f px; robust %.2f s, %.1f frames, mean err %.2f px".format(
            fast.map { it.millis }.average() / 1000, fast.map { it.frames }.average(), fast.map { it.mean }.average(),
            robust.map { it.millis }.average() / 1000, robust.map { it.frames }.average(), robust.map { it.mean }.average(),
        ))
        assertTrue(fast.map { it.mean }.average() < robust.map { it.mean }.average() + 0.15)
        assertTrue(fast.map { it.millis }.average() < 0.6 * robust.map { it.millis }.average())
    }
}
