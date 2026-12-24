package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.CaptureSimSupport.Run
import de.soerface.raumlicht.calibration.CaptureSimSupport.Sim
import de.soerface.raumlicht.calibration.CaptureSimSupport.simulate
import de.soerface.raumlicht.calibration.DarkRoomTest.Companion.tremor
import de.soerface.raumlicht.calibration.sim.CameraPose
import de.soerface.raumlicht.calibration.sim.ColorCameraConfig
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.effects.Render3D
import de.soerface.raumlicht.wled.sim.LayoutShape
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.minutes

/**
 * Issue #6 "improved detection": the default capture against the experimental parts, through the
 * whole runner (virtual time), with partly hidden LEDs, bloom, strongly coloured room light and
 * camera shake. Modes: default (grayscale, 11 frames), colour patterns as before (grayscale
 * fallback only), colour with the two-channel stage, default + refine missing, colour with
 * two-channel stage + refine. Prints the table that is in the README and renders, per scene,
 * the default against the full experimental detection into app/build/effects3d/.
 *
 * By default two layouts; SIM_STUDY=1 runs all four (the README table).
 */
class DetectionComparisonTest {
    private val pxPerDegree = (MotionMonitor.pxPerRadian(MotionMonitor.DEFAULT_FOV_DEGREES, 640) * PI / 180).toFloat()

    /** Partly hidden LEDs (behind a cable or a leaf: 8-30 % of their light reaches the camera) and three fully hidden ones. */
    private val dim = mapOf(
        20 to 0.1f, 21 to 0.15f, 45 to 0.2f, 46 to 0.08f, 47 to 0.25f, 90 to 0.12f,
        110 to 0.3f, 111 to 0.1f, 130 to 0.18f, 131 to 0.2f, 132 to 0.12f,
    )
    private val hidden = setOf(60, 61, 62)
    private val visible = (0 until 150).toSet() - hidden
    private val rgb = ColorCameraConfig()

    private class Scene(val name: String, val file: String, val sim: (LayoutShape, CalibrationConfig) -> Sim, val visible: Set<Int>?)

    private val shake = { t: Double -> tremor(t) + CameraPose((pxPerDegree * t).toFloat(), (0.4 * pxPerDegree * t).toFloat()) }

    private val scenes = listOf(
        Scene("partly hidden", "partly-hidden", { s, c -> Sim(s, VirtualCameraConfig(noise = 4f, dimmed = dim, occluded = hidden, color = rgb), c) }, visible),
        Scene("partly hidden + bloom", "bloom", { s, c ->
            Sim(s, VirtualCameraConfig(ledBrightness = 800f, ledSigma = 2.0f, haloSigma = 6f, haloGain = 0.2f, noise = 5f, dimmed = dim, occluded = hidden, color = rgb), c)
        }, visible),
        Scene("partly hidden + shake", "shake", { s, c -> Sim(s, VirtualCameraConfig(noise = 4f, dimmed = dim, occluded = hidden, color = rgb), c, trace = shake) }, visible),
        Scene("red room light", "red-light", { s, c -> Sim(s, VirtualCameraConfig(ambient = 80f, texture = 30f, noise = 5f, color = ColorCameraConfig.RED_LIGHT), c) }, null),
        Scene("blue room light", "blue-light", { s, c -> Sim(s, VirtualCameraConfig(ambient = 80f, texture = 30f, noise = 5f, color = ColorCameraConfig.BLUE_LIGHT), c) }, null),
        Scene("red light + partly hidden + shake", "red-hidden-shake", { s, c ->
            Sim(s, VirtualCameraConfig(ambient = 80f, texture = 30f, noise = 5f, dimmed = dim, occluded = hidden, color = ColorCameraConfig.RED_LIGHT), c, trace = shake)
        }, visible),
    )

    private val modes = listOf(
        "default" to CalibrationConfig(),
        "colour (gray fallback only)" to CalibrationConfig(colorPatterns = true, colorRepair = false),
        "colour + 2-channel" to CalibrationConfig(colorPatterns = true),
        "default + refine" to CalibrationConfig(refineMissing = true),
        "colour + 2-channel + refine" to CalibrationConfig(colorPatterns = true, refineMissing = true),
    )

    private class Row(val found: Float, val wrong: Int, val counted: Int, val mean: Float, val frames: Int, val millis: Long, val ok: Boolean, val how: String)

    @Test
    fun experimentalAgainstDefault() = runTest(timeout = 120.minutes) {
        val full = System.getenv("SIM_STUDY") == "1"
        val layouts = if (full) LayoutShape.entries else listOf(LayoutShape.ZIGZAG, LayoutShape.SPIRAL)
        val table = StringBuilder()
        table.appendLine("| condition | mode | found % (min) | wrong % | mean err px | frames | time s | colour decoding |")
        table.appendLine("|---|---|---|---|---|---|---|---|")
        val rows = HashMap<Pair<String, String>, List<Row>>()
        for (scene in scenes) {
            val forImage = HashMap<String, Run>()
            for ((mode, config) in modes) {
                val r = layouts.map { shape ->
                    val run = simulate(scene.sim(shape, config), scene.visible)
                    // keep only what the image needs (a run holds all its frames)
                    if (shape == layouts.first() && mode in IMAGE_MODES) forImage[mode] = run
                    val a = run.accuracy
                    val counted = (scene.visible ?: (0 until 150).toSet()).size
                    val t = run.runner.timings
                    val how = when {
                        !config.colorPatterns -> ""
                        t.colorFallback -> "gray"
                        t.colorRepair >= 0 -> "2-ch (${CalibrationDecoder.CHANNEL_NAMES[t.colorRepair]})"
                        else -> "colour"
                    }
                    println("${scene.name} | $mode | $shape: ${a ?: run.result?.failure}, frames ${run.frames}, ${run.durationMillis} ms, $how ${run.refine?.summary() ?: ""}")
                    Row(a?.foundFraction ?: 0f, a?.wrongFound ?: 0, counted, a?.meanError ?: Float.NaN, run.frames, run.durationMillis, a != null, how)
                }
                rows[scene.name to mode] = r
                val hows = r.map { it.how }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount().entries.joinToString(", ") { "${it.key} ${it.value}/${r.size}" }
                table.appendLine(
                    "| %s | %s | %.1f (%.1f) | %.1f | %.2f | %.1f | %.1f | %s |".format(
                        scene.name, mode, 100 * r.map { it.found }.average(), 100 * r.minOf { it.found },
                        100.0 * r.sumOf { it.wrong } / r.sumOf { it.counted }, r.map { it.mean }.average(),
                        r.map { it.frames }.average(), r.map { it.millis }.average() / 1000, hows,
                    ),
                )
            }
            render(scene, layouts.first(), forImage.getValue("default"), forImage.getValue("colour + 2-channel + refine"))
        }
        println(table)
        for ((key, r) in rows) for (row in r) {
            assertTrue("$key failed", row.ok)
            assertTrue("$key wrong ${row.wrong}", row.wrong <= 2)
        }
        for (scene in scenes) {
            val def = rows.getValue(scene.name to "default")
            val refine = rows.getValue(scene.name to "default + refine")
            val all = rows.getValue(scene.name to "colour + 2-channel + refine")
            // the refine step never loses LEDs, and finds (almost) every partly hidden one
            assertTrue(scene.name, refine.map { it.found }.average() >= def.map { it.found }.average())
            if (scene.visible != null) {
                // the dense S-curve (LEDs 3.8 px apart) keeps one or two of three dim neighbours in a row
                for (r in listOf(refine, all)) {
                    assertTrue("${scene.name}: ${r.map { it.found }}", r.all { it.found >= 0.97f })
                    assertTrue("${scene.name}: ${r.map { it.found }}", r.map { it.found }.average() >= 0.99)
                }
            }
            // coloured light: the two-channel stage takes fewer frames than the grayscale fallback
            if (scene.name.endsWith("room light")) {
                val old = rows.getValue(scene.name to "colour (gray fallback only)")
                val new = rows.getValue(scene.name to "colour + 2-channel")
                assertTrue(scene.name, new.map { it.frames }.average() < old.map { it.frames }.average())
                assertTrue(scene.name, new.all { it.found >= 0.99f })
            }
        }
        // the default is the default: 11 frames where nothing clips
        assertEquals(11, rows.getValue("partly hidden" to "default").first().frames)
    }

    /** The default capture against the full experimental detection, on the first frame of each. */
    private fun render(scene: Scene, shape: LayoutShape, default: Run, experimental: Run) {
        val panels = listOf("default" to default, "experimental (colour + 2-channel + refine)" to experimental)
        val w = 480
        val h = 640
        val top = 28
        val img = BufferedImage(2 * w + 8, h + top + 26, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = Color(24, 24, 24)
        g.fillRect(0, 0, img.width, img.height)
        val truth = CalibrationTestSupport.camera(shape, VirtualCameraConfig()).positions
        for ((k, p) in panels.withIndex()) {
            val (label, run) = p
            val result = run.result ?: continue
            val ref = result.reference
            val x0 = k * (w + 8)
            for (y in 0 until ref.height) for (x in 0 until ref.width) {
                val v = (ref[x, y] * 0.6f).roundToInt().coerceIn(0, 255)
                img.setRGB(x0 + x, top + y, (v shl 16) or (v shl 8) or v)
            }
            val off = offset(result, truth)
            val spacing = (0 until truth.size - 1).map { hypot(truth[it].first - truth[it + 1].first, truth[it].second - truth[it + 1].second) }.sorted()[truth.size / 2]
            val before = run.before?.leds
            var found = 0
            var recovered = 0
            var missed = 0
            var wrong = 0
            g.stroke = BasicStroke(1.5f)
            for (led in result.leds) {
                val i = led.index
                if (scene.visible != null && i !in scene.visible) continue
                val tx = x0 + truth[i].first + off.first
                val ty = top + truth[i].second + off.second
                if (led.estimated) {
                    missed++
                    g.color = Color(255, 60, 60)
                    g.drawOval((tx - 5).roundToInt(), (ty - 5).roundToInt(), 10, 10)
                    continue
                }
                val err = hypot(led.x + x0 - tx, led.y + top - ty)
                val isNew = run.refine != null && before != null && before[i].estimated
                when {
                    err > spacing / 2 -> { wrong++; g.color = Color(255, 0, 255) }
                    isNew -> { recovered++; g.color = Color(40, 220, 255) }
                    else -> { found++; g.color = Color(80, 220, 80) }
                }
                val r = if (isNew) 4 else 2
                g.fillOval((led.x + x0 - r).roundToInt(), (led.y + top - r).roundToInt(), 2 * r, 2 * r)
            }
            Render3D.label(g, label, x0 + 6, 19, Color(255, 200, 80))
            Render3D.label(
                g, "found $found" + (if (run.refine != null) " + recovered $recovered" else "") + ", missed $missed, wrong $wrong, ${run.frames} frames",
                x0 + 6, top + h + 18,
            )
        }
        g.dispose()
        val f = File("build/effects3d/detection-${scene.file}.png")
        Render3D.write(img, f)
        println("detection image: ${f.absolutePath}")
    }

    private companion object {
        val IMAGE_MODES = setOf("default", "colour + 2-channel + refine")
    }

    /** The median offset of the found LEDs from the truth (the first frame was taken wherever the camera pointed). */
    private fun offset(r: CalibrationResult, truth: List<Pair<Float, Float>>): Pair<Float, Float> {
        val found = r.leds.filter { !it.estimated }
        if (found.isEmpty()) return 0f to 0f
        val dx = found.map { it.x - truth[it.index].first }.sorted()
        val dy = found.map { it.y - truth[it.index].second }.sorted()
        return dx[dx.size / 2] to dy[dy.size / 2]
    }
}
