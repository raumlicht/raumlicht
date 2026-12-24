package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.CaptureSimSupport.Sim
import de.soerface.raumlicht.calibration.CaptureSimSupport.simulate
import de.soerface.raumlicht.calibration.DarkRoomTest.Companion.tremor
import de.soerface.raumlicht.calibration.sim.CameraPose
import de.soerface.raumlicht.calibration.sim.ColorCameraConfig
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.wled.sim.LayoutShape
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.time.Duration.Companion.minutes

/**
 * The experimental colour patterns against the fast grayscale sequence, through the whole
 * runner, every layout, with a camera that sees colour: overlapping filters (crosstalk), green
 * most sensitive, LEDs that differ in colour, chromatic bloom; plus warm room light, a coloured
 * background and a wrong white balance. Prints the table that is in the README.
 */
class ColorCaptureTest {
    private val pxPerDegree = (MotionMonitor.pxPerRadian(MotionMonitor.DEFAULT_FOV_DEGREES, 640) * PI / 180).toFloat()

    private class Case(val name: String, val sim: (LayoutShape, CalibrationConfig) -> Sim, val visible: Set<Int>? = null)

    private val rgb = ColorCameraConfig()
    private val hidden = setOf(10, 11, 12, 70, 71, 72, 73, 74, 149)
    private val cases = listOf(
        Case("noise 8", { s, c -> Sim(s, VirtualCameraConfig(noise = 8f, color = rgb), c) }),
        Case("bloom", { s, c -> Sim(s, VirtualCameraConfig(ledBrightness = 800f, ledSigma = 2.0f, haloSigma = 6f, haloGain = 0.2f, noise = 5f, color = rgb), c) }),
        Case("bright room", { s, c -> Sim(s, VirtualCameraConfig(ambient = 120f, texture = 40f, ledBrightness = 160f, noise = 6f, color = rgb), c) }),
        Case("dark room", { s, c -> Sim(s, VirtualCameraConfig(ambient = 0f, texture = 0f, brightSpots = false, noise = 8f, color = rgb), c, exposureMillis = 33, trace = { tremor(it) }) }),
        Case("shake + drift", { s, c ->
            Sim(s, VirtualCameraConfig(noise = 4f, color = rgb), c, trace = { t -> tremor(t) + CameraPose((pxPerDegree * t).toFloat(), (0.4 * pxPerDegree * t).toFloat()) })
        }),
        Case("occlusion", { s, c -> Sim(s, VirtualCameraConfig(noise = 3f, occluded = hidden, color = rgb), c) }, (0 until 150).toSet() - hidden),
        Case("LED lag 60-250 ms", { s, c -> Sim(s, VirtualCameraConfig(noise = 3f, color = rgb), c, ledLag = 60L..250L) }),
        Case("flickering LEDs", { s, c -> Sim(s, VirtualCameraConfig(noise = 3f, flicker = setOf(20, 77, 78, 130), color = rgb), c) }),
        Case("warm room light", { s, c -> Sim(s, VirtualCameraConfig(ambient = 70f, texture = 25f, noise = 5f, color = ColorCameraConfig.WARM), c) }),
        Case("coloured background", { s, c -> Sim(s, VirtualCameraConfig(ambient = 60f, texture = 30f, noise = 5f, color = ColorCameraConfig.COLOURED), c) }),
        Case("white balance off", { s, c -> Sim(s, VirtualCameraConfig(noise = 5f, color = rgb.copy(whiteBalance = listOf(1.4f, 1f, 0.6f))), c) }),
        Case("LED colours vary 20 %", { s, c -> Sim(s, VirtualCameraConfig(noise = 5f, color = rgb.copy(ledVariation = 0.2f)), c) }),
    )

    private class Row(val found: Float, val mean: Float, val max: Float, val wrong: Int, val frames: Int, val millis: Long, val ok: Boolean, val fallback: Boolean)

    @Test
    fun colourAgainstGrayscale() = runTest(timeout = 60.minutes) {
        val modes = listOf("fast gray" to CalibrationConfig(), "colour" to CalibrationConfig(colorPatterns = true))
        val table = StringBuilder()
        table.appendLine("| condition | mode | found % (min) | mean err px | max err px | wrong | frames | time s | gray fallback |")
        table.appendLine("|---|---|---|---|---|---|---|---|---|")
        val summary = HashMap<String, MutableList<Row>>()
        for (case in cases) for ((mode, config) in modes) {
            val rows = LayoutShape.entries.map { shape ->
                val run = simulate(case.sim(shape, config), case.visible)
                val a = run.accuracy
                val t = run.runner.timings
                println("${case.name} $mode $shape: ${run.outcome} ${a ?: run.result?.failure}, frames ${run.frames}, ${run.durationMillis} ms\n${t.summary()}")
                Row(a?.foundFraction ?: 0f, a?.meanError ?: Float.NaN, a?.maxError ?: Float.NaN, a?.wrongFound ?: 0, run.frames, run.durationMillis, a != null, t.colorFallback)
            }
            summary.getOrPut(mode) { ArrayList() } += rows
            table.appendLine(
                "| %s | %s | %.1f (%.1f) | %.2f | %.2f | %d | %.1f | %.1f | %s |".format(
                    case.name, mode, 100 * rows.map { it.found }.average(), 100 * rows.minOf { it.found },
                    rows.map { it.mean }.average(), rows.maxOf { it.max }, rows.sumOf { it.wrong },
                    rows.map { it.frames }.average(), rows.map { it.millis }.average() / 1000,
                    if (mode == "colour") "${rows.count { it.fallback }}/${rows.size}" else "",
                ),
            )
        }
        println(table)
        for ((mode, rows) in summary) {
            println("all $mode: %.2f s, %.1f frames, mean err %.2f px, found %.1f %%, wrong %d, fallbacks %d".format(
                rows.map { it.millis }.average() / 1000, rows.map { it.frames }.average(), rows.map { it.mean }.average(),
                100 * rows.map { it.found }.average(), rows.sumOf { it.wrong }, rows.count { it.fallback },
            ))
        }
        // every capture succeeds, colour or not (with the grayscale fallback where colour fails)
        for ((mode, rows) in summary) for (r in rows) {
            assertTrue("$mode failed", r.ok)
            assertTrue("$mode found ${r.found}", r.found >= 0.9f)
            assertTrue("$mode wrong ${r.wrong}", r.wrong <= 2)
        }
        val colour = summary.getValue("colour")
        val gray = summary.getValue("fast gray")
        // colour is faster where it does not fall back
        assertTrue(colour.filter { !it.fallback }.map { it.frames }.average() < gray.map { it.frames }.average())
    }

    @Test
    fun colourFramesAreFewer() {
        val p = CalibrationPatterns(150, CalibrationConfig(colorPatterns = true))
        assertEquals(8, p.steps.size)
        assertEquals(5, CalibrationPatterns(150, CalibrationConfig(colorPatterns = true, colorMatrix = Mat3f.identity().toList())).steps.size)
        // every code bit is in exactly one channel of one colour frame
        val bits = (0 until p.colorFrames).flatMap { f -> (0 until 3).map { p.colorBit(f, it) } }.filter { it >= 0 }
        assertEquals((0 until p.bits).toList(), bits.sorted())
        // the fallback adds the grayscale bit frames
        assertEquals(8 + p.bits, p.with(grayFallback = true).steps.size)
    }

    @Test
    fun repairFramesRepeatOneChannelsBitsInTheOtherTwo() {
        val p = CalibrationPatterns(150, CalibrationConfig(colorPatterns = true))
        for (bad in 0 until 3) {
            val r = p.with(repairChannel = bad)
            val badBits = (0 until r.colorFrames).map { r.colorBit(it, bad) }.filter { it >= 0 }
            assertEquals(badBits, r.repairBits)
            // two bits per frame: 3 bits in a channel for 150 LEDs -> 2 frames, 10 in all
            assertEquals((badBits.size + 1) / 2, r.repairFrames)
            assertEquals(8 + r.repairFrames, r.steps.size)
            val shown = (0 until r.repairFrames).flatMap { f -> (0 until 3).map { r.repairBit(f, it) } }.filter { it >= 0 }
            assertEquals(badBits.sorted(), shown.sorted())
            // the repaired channel is dark in the repair frames; the others carry its bits
            for (f in 0 until r.repairFrames) {
                assertEquals(-1, r.repairBit(f, bad))
                val frame = r.frame(PatternStep.ColorRepair(f, bad))
                for (i in 0 until 150) {
                    val c = frame[i]
                    assertEquals(0, (c shr (8 * (2 - bad))) and 0xFF)
                    for (ch in 0 until 3) {
                        val b = r.repairBit(f, ch)
                        if (b < 0) continue
                        val lit = (c shr (8 * (2 - ch))) and 0xFF != 0
                        assertEquals(((CalibrationPatterns.gray(i) shr b) and 1) == 1, lit)
                    }
                }
            }
        }
    }

    /**
     * A strongly coloured room light makes one channel useless (red: it clips; blue: noisy):
     * without the two-channel stage the capture takes all 8 grayscale frames (16), with it only
     * the bits of that channel again in the other two (10 frames), and finds every LED.
     */
    @Test
    fun colouredRoomLightRepeatsOneChannelInsteadOfTheGrayscaleFrames() = runTest(timeout = 20.minutes) {
        for (light in listOf(ColorCameraConfig.RED_LIGHT, ColorCameraConfig.BLUE_LIGHT)) {
            val cam = VirtualCameraConfig(ambient = 80f, texture = 30f, noise = 5f, color = light)
            val old = simulate(Sim(LayoutShape.SPIRAL, cam, CalibrationConfig(colorPatterns = true, colorRepair = false)))
            val new = simulate(Sim(LayoutShape.SPIRAL, cam, CalibrationConfig(colorPatterns = true)))
            assertTrue(old.runner.timings.colorFallback)
            assertEquals(16, old.frames)
            val bad = if (light === ColorCameraConfig.RED_LIGHT) 0 else 2
            assertEquals(bad, new.runner.timings.colorRepair)
            assertTrue(!new.runner.timings.colorFallback)
            assertTrue("frames ${new.frames}", new.frames <= 10)
            val a = new.accuracy!!
            assertEquals(1f, a.foundFraction)
            assertEquals(0, a.wrongFound)
            assertTrue(new.result!!.stats.colorMode!!.contains("repeated"))
        }
    }
}
