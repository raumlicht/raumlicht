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
class CaptureTimings(private val retakeSpeed: Float = MotionConfig().retakeSpeed) {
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
            gyroAtRest()?.let { append("Gyro while steady: median %.0f px/s (retake above %.0f)".format(it, retakeSpeed)) }
        }.trimEnd()
    }
}
