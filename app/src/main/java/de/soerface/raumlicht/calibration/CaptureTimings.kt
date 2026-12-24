package de.soerface.raumlicht.calibration

import kotlin.math.max

/**
 * Where the time of a capture went, per pattern step (diagnostics: shown as "Details" on the
 * Check step and on abort, so slow devices can be compared). Times in milliseconds.
 *
 * - wait: from showing the pattern to the first camera frame after the minimum wait
 * - change: further frames waited for until the LEDs showed the new pattern
 * - retake: time lost in attempts that were taken again (motion) incl. waiting until steady
 * - process: the next frame (image speed), registration and drift checks
 */
class CaptureTimings(
    private val retakeSpeed: Float = MotionConfig().retakeSpeed,
    private val maxRollLimit: Float = MotionConfig().maxRollDegrees,
) {
    private class Stat {
        var sum = 0.0
        var max = 0.0
        fun add(ms: Double) {
            sum += ms
            max = max(max, ms)
        }
    }

    private val wait = Stat()
    private val stale = Stat()
    private val retake = Stat()
    private val process = Stat()
    private val total = Stat()
    private val gyroSpeeds = ArrayList<Float>()

    var steps = 0
        private set
    var retakes = 0
    var retakesByGyro = 0
    var retakesByImage = 0
    /** Steps where the stale-frame wait ran into its limit (the change was never seen). */
    var staleTimeouts = 0
    /** Times the strip stopped following (paused and waited), their total time and the frames taken again. */
    var dropouts = 0
        private set
    private var dropoutMs = 0.0
    var framesRetakenAfterDropout = 0
    /** Extra diagnostics of the LED link (DDP send errors, WLED polls), set by the caller. */
    @Volatile var linkInfo: (() -> String)? = null

    @Synchronized
    fun addDropout(ms: Double) {
        dropouts++
        dropoutMs += ms
    }

    /** Frames taken without a visible change (the pattern changed none of the visible LEDs). */
    var unchangedFrames = 0
    /** Frames that showed the pattern change only partly (exposed while the LEDs switched): the next one was taken. */
    var partialFrames = 0
    /** Several devices: largest time between the first and the last device showing a pattern, ms (null: one device). */
    var deviceSpreadMs: Double? = null
    /** Image motion estimates above the retake speed that were not trusted (see CalibrationRunner.ImageMotion). */
    var imageIgnored = 0
    private val brightness = ArrayList<String>()
    /** Frames of the sequence used (it grows if the LEDs clip). */
    @Volatile var sequenceFrames = 0

    /** Colour patterns: core pixels with an undecided channel, margins per channel; fallback taken. */
    @Volatile var colorUndecided: Float? = null
    @Volatile var colorMargins: FloatArray? = null
    @Volatile var colorFallback = false
    /** Colour patterns, two-channel stage: the channel whose bits were shown again in the other two, -1 none. */
    @Volatile var colorRepair = -1
    @Volatile var colorUndecidedWithout: FloatArray? = null
    /** Colour patterns with a matrix from an earlier capture: its white check ([CalibrationConfig.colorWhite]), null if none. */
    @Volatile var colorWhiteDiff: Float? = null
    /** The white check failed: the primaries were measured in this capture after all. */
    @Volatile var colorRemeasured = false

    @Volatile private var colorDecoding: String? = null

    /** Colour patterns, after decoding: how, from how many frames, the crosstalk matrix and the channel margins. */
    fun noteColorDecoding(mode: String, frames: Int, matrix: List<Float>?, margins: List<Float>?) {
        colorDecoding = buildString {
            append("Colour decoding: $mode, $frames frames")
            matrix?.let { m -> append(", crosstalk (rows camera R/G/B) " + Mat3f.format(m.toFloatArray())) }
            margins?.let { ms -> append(", min channel margins R/G/B " + ms.joinToString("/") { "%.2f".format(it) }) }
        }
    }

    fun noteColor(undecided: Float?, margins: FloatArray?, without: FloatArray? = null) {
        colorUndecided = undecided
        colorMargins = margins
        colorUndecidedWithout = without
    }

    /** All-on measured at LED [level]: [saturation] = fraction of clipped LED pixels. */
    @Synchronized
    fun noteBrightness(level: Int, saturation: Float) {
        brightness += "level %d: %.0f %% clipped".format(level, 100 * saturation)
    }

    /** Frames rotated back by the gyro roll before registration. */
    var rollCompensated = 0
    /** Why the capture stopped (which check, measured value vs. limit); null if it did not. */
    @Volatile var stopped: String? = null

    private var maxDriftPx = -1f
    private var driftLimitPx = 0f
    private var maxRollDegrees = -1f

    /** Drift (registration against the first frame) of an accepted frame, and its limit. */
    @Synchronized
    fun noteDrift(px: Float, limitPx: Float) {
        maxDriftPx = max(maxDriftPx, px)
        driftLimitPx = limitPx
    }

    /** Gyro roll since the first frame, in degrees. */
    @Synchronized
    fun noteRoll(degrees: Float) {
        maxRollDegrees = max(maxRollDegrees, degrees)
    }

    @Synchronized
    fun addStep(waitMs: Double, staleMs: Double, retakeMs: Double, processMs: Double) {
        steps++
        wait.add(waitMs)
        stale.add(staleMs)
        retake.add(retakeMs)
        process.add(processMs)
        total.add(waitMs + staleMs + retakeMs + processMs)
    }

    /** Total of all accepted steps' times, in seconds. */
    @Synchronized
    fun totalSeconds(): Double = total.sum / 1000

    /** Gyro speed (px/s) measured over an accepted (i.e. steady) frame. */
    @Synchronized
    fun addGyroSpeed(pxPerSecond: Float) {
        gyroSpeeds += pxPerSecond
    }

    /** Median gyro speed over the accepted frames (px/s), null without gyro samples. */
    @Synchronized
    fun gyroAtRest(): Float? = gyroSpeeds.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }

    @Synchronized
    fun summary(): String {
        val n = max(steps, 1)
        fun line(name: String, s: Stat) = "%-8s avg %5.0f  max %5.0f ms".format(name, s.sum / n, s.max)
        return buildString {
            appendLine("Per frame ($steps frames):")
            appendLine(line("total", total))
            appendLine(line("wait", wait))
            appendLine(line("change", stale))
            appendLine(line("retake", retake))
            appendLine(line("process", process))
            if (sequenceFrames > 0) appendLine("Sequence: $sequenceFrames frames" + if (brightness.isEmpty()) "" else " (${brightness.joinToString(" -> ")})")
            if (colorUndecided != null || colorFallback || colorRepair >= 0) {
                val m = colorMargins?.let { ms -> " margins R/G/B " + ms.joinToString("/") { "%.2f".format(it) } } ?: ""
                val u = colorUndecided?.let { "%.0f %% of LED pixels with an undecided channel".format(100 * it) } ?: "no colour frames"
                val wo = colorUndecidedWithout?.let { w -> ", without R/G/B " + w.joinToString("/") { "%.0f %%".format(100 * it) } } ?: ""
                val then = buildString {
                    if (colorRepair >= 0) append(" -> ${CalibrationDecoder.CHANNEL_NAMES[colorRepair]} bits repeated in the other channels")
                    if (colorFallback) append(" -> grayscale bit frames added")
                }
                appendLine("Colour patterns: $u$m$wo$then")
            }
            if (colorWhiteDiff != null || colorRemeasured) {
                appendLine(
                    "Colour matrix: from an earlier view, white check " + (colorWhiteDiff?.let { "%.3f".format(it) } ?: "not possible") +
                        if (colorRemeasured) " -> primaries measured again" else " -> reused (3 frames saved)",
                )
            }
            colorDecoding?.let { appendLine(it) }
            appendLine("Retakes $retakes (gyro $retakesByGyro, image $retakesByImage), stale timeouts $staleTimeouts, unchanged $unchangedFrames, partial frames $partialFrames")
            deviceSpreadMs?.let { appendLine("Devices: largest switch time spread %.0f ms".format(it)) }
            if (imageIgnored > 0) appendLine("Image motion not trusted $imageIgnored times (no texture or weak match, gyro decides)")
            gyroAtRest()?.let { appendLine("Gyro while steady: median %.0f px/s (retake above %.0f)".format(it, retakeSpeed)) }
            if (maxDriftPx >= 0f) appendLine("Drift from first frame: max %.0f px (limit %.0f)".format(maxDriftPx, driftLimitPx))
            if (maxRollDegrees >= 0f) appendLine("Roll from first frame: max %.1f° (limit %.0f°), %d frames rotated back".format(maxRollDegrees, maxRollLimit, rollCompensated))
            if (dropouts > 0) appendLine("Strip drop-outs $dropouts (%.1f s paused), %d frames retaken".format(dropoutMs / 1000, framesRetakenAfterDropout))
            linkInfo?.let { f -> runCatching(f).getOrNull()?.takeIf { it.isNotBlank() }?.let { appendLine(it) } }
            stopped?.let { appendLine(it) }
        }.trimEnd()
    }
}
