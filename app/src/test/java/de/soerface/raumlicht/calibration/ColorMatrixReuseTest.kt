package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.CaptureSimSupport.Sim
import de.soerface.raumlicht.calibration.CaptureSimSupport.simulate
import de.soerface.raumlicht.calibration.DarkRoomTest.Companion.tremor
import de.soerface.raumlicht.calibration.sim.CameraPose
import de.soerface.raumlicht.calibration.sim.ColorCameraConfig
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.wled.sim.LayoutShape
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.time.Duration.Companion.minutes

/**
 * Issue #6, "can't more frames be saved by clever computation?": the colour patterns measure the
 * camera's crosstalk matrix with three primary frames in every capture. The 3D walk measures it
 * once and reuses it ([CalibrationConfig.colorMatrix]); each capture checks the LEDs' white
 * against the one measured with it ([CalibrationConfig.colorWhite]) and measures again if it
 * changed. Here: the matrix is measured in one view (another layout, other LEDs: like an earlier
 * view of the walk), then each scene is captured measuring as before and reusing it.
 * Prints the table that is in docs/3d-mapping.md.
 */
class ColorMatrixReuseTest {
    private val pxPerDegree = (MotionMonitor.pxPerRadian(MotionMonitor.DEFAULT_FOV_DEGREES, 640) * PI / 180).toFloat()
    private val dim = mapOf(
        20 to 0.1f, 21 to 0.15f, 45 to 0.2f, 46 to 0.08f, 47 to 0.25f, 90 to 0.12f,
        110 to 0.3f, 111 to 0.1f, 130 to 0.18f, 131 to 0.2f, 132 to 0.12f,
    )
    private val hidden = setOf(60, 61, 62)
    private val visible = (0 until 150).toSet() - hidden
    private val rgb = ColorCameraConfig()
    private val shake = { t: Double -> tremor(t) + CameraPose((pxPerDegree * t).toFloat(), (0.4 * pxPerDegree * t).toFloat()) }

    /** [measure]: the view the matrix was measured in (null: the scene's camera on the other layout). */
    private class Scene(val name: String, val camera: VirtualCameraConfig, val visible: Set<Int>?, val trace: ((Double) -> CameraPose)? = null, val measure: VirtualCameraConfig? = null)

    private val scenes = listOf(
        Scene("plain", VirtualCameraConfig(noise = 4f, color = rgb), null),
        Scene("partly hidden", VirtualCameraConfig(noise = 4f, dimmed = dim, occluded = hidden, color = rgb), visible),
        Scene("partly hidden + bloom", VirtualCameraConfig(ledBrightness = 800f, ledSigma = 2.0f, haloSigma = 6f, haloGain = 0.2f, noise = 5f, dimmed = dim, occluded = hidden, color = rgb), visible),
        Scene("partly hidden + shake", VirtualCameraConfig(noise = 4f, dimmed = dim, occluded = hidden, color = rgb), visible, shake),
        Scene("red room light", VirtualCameraConfig(ambient = 80f, texture = 30f, noise = 5f, color = ColorCameraConfig.RED_LIGHT), null),
        Scene("blue room light", VirtualCameraConfig(ambient = 80f, texture = 30f, noise = 5f, color = ColorCameraConfig.BLUE_LIGHT), null),
        Scene("LED colours vary 20 %", VirtualCameraConfig(noise = 4f, color = rgb.copy(ledVariation = 0.2f)), null),
        Scene(
            "room light turned red since", VirtualCameraConfig(ambient = 80f, texture = 30f, noise = 5f, color = ColorCameraConfig.RED_LIGHT), null,
            measure = VirtualCameraConfig(noise = 4f, color = rgb),
        ),
        Scene(
            "white balance changed since", VirtualCameraConfig(noise = 4f, color = rgb.copy(whiteBalance = listOf(1.35f, 1f, 0.7f))), null,
            measure = VirtualCameraConfig(noise = 4f, color = rgb),
        ),
        Scene(
            "exposure changed since", VirtualCameraConfig(ledBrightness = 250f, noise = 4f, color = rgb), null,
            measure = VirtualCameraConfig(noise = 4f, color = rgb),
        ),
    )

    private companion object {
        const val NO_CHECK = "reused, no white check"
    }

    private class Row(val found: Float, val wrong: Int, val counted: Int, val frames: Int, val remeasured: Boolean)

    @Test
    fun reuseTheCrosstalkMatrix() = runTest(timeout = 60.minutes) {
        val layouts = listOf(LayoutShape.ZIGZAG, LayoutShape.SPIRAL)
        val colour = CalibrationConfig(colorPatterns = true)
        val table = StringBuilder()
        table.appendLine("| condition | mode | found % (min) | wrong % | frames | primaries measured again |")
        table.appendLine("|---|---|---|---|---|---|")
        val failures = ArrayList<String>()
        for (scene in scenes) {
            val rows = HashMap<String, List<Row>>()
            // where the conditions changed since the matrix was measured: also without the white check
            val modes = listOf("measured every view", "matrix reused") + if (scene.measure != null) listOf(NO_CHECK) else emptyList()
            for (mode in modes) {
                rows[mode] = layouts.map { shape ->
                    val config = if (mode != "measured every view") {
                        // measured in an earlier view: the other layout (other LEDs, other spot)
                        val other = layouts.first { it != shape }
                        val m = simulate(Sim(other, scene.measure ?: scene.camera.copy(dimmed = emptyMap(), occluded = emptySet()), colour)).result!!.stats
                        assertTrue("measuring view: ${m.colorMode}", m.colorMatrixMeasured && m.colorWhite != null)
                        colour.copy(colorMatrix = m.colorMatrix, colorWhite = m.colorWhite, colorWhiteTolerance = if (mode == NO_CHECK) 10f else colour.colorWhiteTolerance)
                    } else colour
                    val run = simulate(Sim(shape, scene.camera, config, trace = scene.trace), scene.visible)
                    val a = run.accuracy
                    val t = run.runner.timings
                    println("${scene.name} | $mode | $shape: $a, frames ${run.frames}, white diff ${t.colorWhiteDiff}, remeasured ${t.colorRemeasured}, ${run.result?.stats?.colorMode}")
                    Row(a?.foundFraction ?: 0f, a?.wrongFound ?: 0, (scene.visible ?: (0 until 150).toSet()).size, run.frames, t.colorRemeasured)
                }
            }
            for ((mode, r) in rows) {
                table.appendLine(
                    "| %s | %s | %.1f (%.1f) | %.2f | %.1f | %s |".format(
                        scene.name, mode, 100 * r.map { it.found }.average(), 100 * r.minOf { it.found },
                        100.0 * r.sumOf { it.wrong } / r.sumOf { it.counted }, r.map { it.frames }.average(),
                        if (mode != "measured every view") "${r.count { it.remeasured }}/${r.size}" else "",
                    ),
                )
            }
            val measured = rows.getValue("measured every view")
            val reused = rows.getValue("matrix reused")
            val wrongPct = 100.0 * reused.sumOf { it.wrong } / reused.sumOf { it.counted }
            if (wrongPct > 0.2) failures += "${scene.name}: wrong $wrongPct %"
            if (reused.map { it.found }.average() < measured.map { it.found }.average() - 1e-4) failures += "${scene.name}: found ${reused.map { it.found }} < ${measured.map { it.found }}"
        }
        println(table)
        println("(\"$NO_CHECK\" only for comparison: what the white check prevents)")
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
