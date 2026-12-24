package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.sim.VirtualCamera
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.wled.sim.LayoutShape
import de.soerface.raumlicht.wled.sim.VirtualLayout
import kotlin.math.hypot

/** Accuracy of a calibration against the virtual camera's ground truth, in pixels. */
data class Accuracy(val meanError: Float, val maxError: Float, val foundFraction: Float, val wrongFound: Int) {
    override fun toString() = "found %.1f%%, mean %.2f px, max %.2f px, wrong %d".format(foundFraction * 100, meanError, maxError, wrongFound)
}

object CalibrationTestSupport {
    /**
     * Renders every pattern step with [camera]; [shiftFor] can force a camera shift per step
     * (null = the camera's own jitter). Returns the captures and the shift of the all-on frame.
     * Like the runner, it lowers the LED level and extends the sequence if all-on clips
     * ([CalibrationRunner.adaptBrightness]).
     */
    fun capture(
        camera: VirtualCamera,
        config: CalibrationConfig = CalibrationConfig(),
        shiftFor: (PatternStep) -> Pair<Float, Float>? = { null },
    ): Pair<Map<PatternStep, GrayImage>, Pair<Float, Float>> {
        var patterns = CalibrationPatterns(camera.layout.size, config)
        while (true) {
            val on = camera.render(patterns.frame(PatternStep.AllOn), 0f, 0f).image
            val off = camera.render(patterns.frame(PatternStep.AllOff), 0f, 0f).image
            val a = CalibrationRunner.adaptBrightness(patterns, CalibrationDecoder.saturation(on, off), config) ?: break
            patterns = a.patterns
            if (!a.dimmed) break
        }
        var refShift = 0f to 0f
        val captures = patterns.steps.associateWith { step ->
            val s = shiftFor(step)
            val r = camera.render(patterns.frame(step), s?.first, s?.second)
            if (step == PatternStep.AllOn) refShift = r.dx to r.dy
            r.image
        }
        return captures to refShift
    }

    /** Errors of found (not estimated) LEDs; "wrong" = more than half an LED spacing off. */
    fun accuracy(result: CalibrationResult, camera: VirtualCamera, refShift: Pair<Float, Float>, onlyIndices: Set<Int>? = null): Accuracy {
        val truth = camera.positions
        val spacing = (0 until truth.size - 1).map { hypot(truth[it].first - truth[it + 1].first, truth[it].second - truth[it + 1].second) }.sorted()[truth.size / 2]
        val errors = ArrayList<Float>()
        var wrong = 0
        val considered = result.leds.filter { onlyIndices == null || it.index in onlyIndices }
        for (led in considered) {
            if (led.estimated) continue
            val (tx, ty) = truth[led.index]
            val e = hypot(led.x - (tx + refShift.first), led.y - (ty + refShift.second))
            if (e > spacing / 2) wrong++ else errors += e
        }
        val found = considered.count { !it.estimated }
        return Accuracy(
            if (errors.isEmpty()) Float.NaN else errors.average().toFloat(),
            errors.maxOrNull() ?: Float.NaN,
            found.toFloat() / considered.size,
            wrong,
        )
    }

    fun camera(shape: LayoutShape, config: VirtualCameraConfig = VirtualCameraConfig(), leds: Int = 150) =
        VirtualCamera(VirtualLayout.create(shape, leds), config)
}
