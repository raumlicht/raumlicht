package de.soerface.ledstrip.calibration

import kotlin.math.max

/**
 * Where the time of a capture went, per pattern step (diagnostics: shown as "Details" on the
 * Check step and on abort, so slow devices can be compared). Times in milliseconds.
 *
 * - wait: from showing the pattern to the first camera frame after the settle time
 * - stale: extra frames waited for because the frame still showed the previous pattern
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
            appendLine(line("stale", stale))
            appendLine(line("retake", retake))
            appendLine(line("process", process))
            appendLine("Retakes $retakes (gyro $retakesByGyro, image $retakesByImage), stale timeouts $staleTimeouts")
            gyroAtRest()?.let { appendLine("Gyro while steady: median %.0f px/s (retake above %.0f)".format(it, retakeSpeed)) }
            if (maxDriftPx >= 0f) appendLine("Drift from first frame: max %.0f px (limit %.0f)".format(maxDriftPx, driftLimitPx))
            if (maxRollDegrees >= 0f) appendLine("Roll from first frame: max %.1f° (limit %.0f°), %d frames rotated back".format(maxRollDegrees, maxRollLimit, rollCompensated))
            if (dropouts > 0) appendLine("Strip drop-outs $dropouts (%.1f s paused), %d frames retaken".format(dropoutMs / 1000, framesRetakenAfterDropout))
            linkInfo?.let { f -> runCatching(f).getOrNull()?.takeIf { it.isNotBlank() }?.let { appendLine(it) } }
            stopped?.let { appendLine(it) }
        }.trimEnd()
    }
}
