package de.soerface.ledstrip.calibration

import de.soerface.ledstrip.wled.LedOutput
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A camera frame, downscaled and upright. [timestampNanos]: when it arrived ([System.nanoTime]
 * base); [exposureNanos]: when its exposure started, on the same base, if the camera's sensor
 * timestamps could be converted (see CameraCapture), else null.
 */
class CameraFrame(val image: GrayImage, val timestampNanos: Long, val exposureNanos: Long? = null)

/** The camera delivered no frame for [CalibrationRunner.FRAME_TIMEOUT_MILLIS]. */
class NoCameraFramesException : Exception("The camera stopped delivering pictures. Try again.")

/** Where the calibration gets its camera frames from: the real camera or the virtual one. */
fun interface FrameSource {
    /** Suspends until a frame with a timestamp at or after [timeNanos] is available. */
    suspend fun frameAfter(timeNanos: Long): CameraFrame
}

/** A [FrameSource] fed by a stream of frames, e.g. from CameraX's image analysis. */
class StreamFrameSource : FrameSource {
    private val frames = MutableSharedFlow<CameraFrame>(replay = 1, extraBufferCapacity = 2)
    val latest: SharedFlow<CameraFrame> = frames.asSharedFlow()

    fun push(frame: CameraFrame) {
        frames.tryEmit(frame)
    }

    override suspend fun frameAfter(timeNanos: Long): CameraFrame = frames.first { it.timestampNanos >= timeNanos }
}

data class CaptureProgress(
    /** Frames captured so far. */
    val frame: Int,
    val total: Int,
    /** Shift of the last captured frame against the first reference, null before it. */
    val shift: Shift?,
    /** Frames taken again because the camera moved while they were exposed. */
    val retakes: Int = 0,
    /** The last frame was blurred by motion: waiting for the camera to be steady again. */
    val holdStill: Boolean = false,
    /** Image-based camera speed around the last frame (px/s), null if it could not be measured. */
    val imageSpeed: Float? = null,
)

enum class MotionAbort { SHAKING, DRIFT, ROTATION }

sealed interface CaptureOutcome {
    /** Every pattern was captured steadily. */
    class Completed(val captures: Map<PatternStep, GrayImage>, val retakes: Int) : CaptureOutcome {
        val reference: GrayImage get() = captures.getValue(PatternStep.AllOn)
    }

    /** The camera moved too much; nothing useful can be decoded. */
    class Aborted(val reason: MotionAbort, val message: String, val frame: Int, val retakes: Int) : CaptureOutcome
}

/**
 * Runs the capture: shows every pattern of [CalibrationPatterns] on [output], waits for it to be
 * visible ([CalibrationConfig.settleMillis], then the next camera frame taken after that) and
 * collects the frames. [decode] turns them into a [CalibrationResult].
 *
 * Motion ([MotionConfig]): for every frame the camera speed while it was exposed is measured by
 * the gyroscope ([motion], if available) and by registering it against the next camera frame.
 * A frame taken while the camera moved fast is not used: the runner reports `holdStill`, waits
 * until the camera has been steady for a moment and takes it again. If that does not succeed
 * within [MotionConfig.maxRetakeMillis], or the camera drifted or rolled further from the first
 * frame than registration can compensate, the capture is aborted. Small shifts are left to the
 * registration in [CalibrationDecoder].
 */
class CalibrationRunner(
    private val output: LedOutput,
    private val source: FrameSource,
    private val config: CalibrationConfig = CalibrationConfig(),
    private val clock: () -> Long = System::nanoTime,
    private val motion: MotionProbe? = null,
    private val motionConfig: MotionConfig = MotionConfig(),
) {
    val patterns = CalibrationPatterns(output.ledCount, config.ledLevel, config.refineEvery)
    val totalFrames: Int get() = patterns.steps.size

    /** Where the time went (diagnostics), filled by [capture]. */
    val timings = CaptureTimings(motionConfig.retakeSpeed)

    /** [FrameSource.frameAfter], bounded: a camera that stopped delivering ends the capture. */
    private suspend fun frameAfter(timeNanos: Long): CameraFrame =
        withTimeoutOrNull(FRAME_TIMEOUT_MILLIS) { source.frameAfter(timeNanos) } ?: throw NoCameraFramesException()

    private fun ms(fromNanos: Long, toNanos: Long): Double = (toNanos - fromNanos) / 1e6

    suspend fun capture(onProgress: (CaptureProgress) -> Unit = {}): CaptureOutcome {
        val result = LinkedHashMap<PatternStep, GrayImage>()
        var reference: GrayImage? = null
        var referenceTime = 0L
        var previous: GrayImage? = null
        var ledMask: LedMask? = null
        var retakes = 0
        var lastShift: Shift? = null
        onProgress(CaptureProgress(0, totalFrames, null))
        patterns.steps.forEachIndexed { k, step ->
            var firstFailure: Long? = null
            val stepStart = clock()
            while (true) {
                val shownAt = clock()
                if (firstFailure != null && shownAt > firstFailure!! + motionConfig.maxRetakeMillis * 1_000_000) {
                    // steady again in between, but every attempt was blurred: give up
                    return CaptureOutcome.Aborted(MotionAbort.SHAKING, MOVED_TOO_MUCH, k, retakes)
                }
                output.show(patterns.frame(step))
                delay(config.settleMillis)
                var frame = frameAfter(shownAt + config.settleMillis * 1_000_000)
                repeat(config.skipFrames) { frame = frameAfter(frame.timestampNanos + 1) }
                val gotFrame = clock()
                // If the frame still shows the previous pattern (WLED or the network were slow),
                // wait for further frames, up to settleExtensionMillis.
                val deadline = frame.timestampNanos + config.settleExtensionMillis * 1_000_000
                var changed = false
                while (true) {
                    changed = when {
                        step == PatternStep.AllOff -> reference?.let { LedMask.of(it, frame.image) } != null
                        ledMask != null && previous != null -> ledMask!!.changed(previous!!, frame.image)
                        else -> true
                    }
                    if (changed || frame.timestampNanos >= deadline) break
                    frame = frameAfter(frame.timestampNanos + 1)
                }
                val staleDone = clock()
                // the next camera frame shows the same pattern: how far did the image move?
                val next = frameAfter(frame.timestampNanos + 1)
                val imageSpeed = imageSpeed(frame, next)
                val gyroSpeed = motion?.takeIf { it.available }?.let { m ->
                    // over the exposure if the camera tells when that was, else a window before arrival
                    val from = frame.exposureNanos?.let { it - EXPOSURE_MARGIN_NANOS } ?: (frame.timestampNanos - motionConfig.exposureWindowMillis * 1_000_000)
                    val to = next.exposureNanos ?: next.timestampNanos
                    if (to > from) m.pathPx(from, to) / ((to - from) / 1e9f) else 0f
                }
                val gyroShaky = (gyroSpeed ?: 0f) > motionConfig.retakeSpeed
                val imageShaky = (imageSpeed ?: 0f) > motionConfig.retakeSpeed

                if (!gyroShaky && !imageShaky) {
                    val image = frame.image
                    val ref = reference
                    val shift = if (ref == null) {
                        Shift.ZERO
                    } else if (ref.width == image.width && ref.height == image.height) {
                        Registration.estimate(ref, image, max(2, (config.maxShiftFraction * max(image.width, image.height)).roundToInt()))
                    } else {
                        null
                    }
                    if (ref != null) driftAbort(shift, image, referenceTime, frame.timestampNanos)?.let { reason ->
                        return CaptureOutcome.Aborted(reason, MOVED_TOO_MUCH, k, retakes)
                    }
                    if (ref == null) {
                        reference = image
                        referenceTime = frame.timestampNanos
                    }
                    result[step] = image
                    if (step == PatternStep.AllOff) ledMask = reference?.let { LedMask.of(it, image) }
                    previous = image
                    lastShift = shift
                    if (!changed && k > 0) timings.staleTimeouts++
                    gyroSpeed?.let { timings.addGyroSpeed(it) }
                    timings.addStep(
                        waitMs = ms(shownAt, gotFrame),
                        staleMs = ms(gotFrame, staleDone),
                        retakeMs = ms(stepStart, shownAt),
                        processMs = ms(staleDone, clock()),
                    )
                    onProgress(CaptureProgress(k + 1, totalFrames, shift, retakes, false, imageSpeed))
                    break
                }

                // blurred by motion: wait until steady, then show the same pattern again
                retakes++
                timings.retakes = retakes
                if (gyroShaky) timings.retakesByGyro++
                if (imageShaky) timings.retakesByImage++
                val failedAt = firstFailure ?: frame.timestampNanos.also { firstFailure = it }
                onProgress(CaptureProgress(k, totalFrames, lastShift, retakes, true, imageSpeed))
                if (!waitUntilSteady(failedAt + motionConfig.maxRetakeMillis * 1_000_000)) {
                    return CaptureOutcome.Aborted(MotionAbort.SHAKING, MOVED_TOO_MUCH, k, retakes)
                }
                onProgress(CaptureProgress(k, totalFrames, lastShift, retakes, false, null))
            }
        }
        return CaptureOutcome.Completed(result, retakes)
    }

    /** Whether the camera is now further from the first frame than registration can handle. */
    private fun driftAbort(shift: Shift?, image: GrayImage, referenceTime: Long, time: Long): MotionAbort? {
        val limit = motionConfig.maxDriftFraction * max(image.width, image.height)
        val reliable = shift != null && shift.score >= config.minRegistrationScore
        if (reliable && shift!!.magnitude > limit) return MotionAbort.DRIFT
        val m = motion?.takeIf { it.available } ?: return null
        if (Math.toDegrees(abs(m.rollRad(referenceTime, time)).toDouble()) > motionConfig.maxRollDegrees) return MotionAbort.ROTATION
        // the gyro integrates a small bias, so it only decides when the image cannot
        if (!reliable && m.netShiftPx(referenceTime, time) > 2f * limit) return MotionAbort.DRIFT
        return null
    }

    /**
     * Waits until the camera has been slower than [MotionConfig.steadySpeed] for
     * [MotionConfig.steadyHoldMillis] (by the gyroscope if available, and by the image).
     * False if that did not happen before [deadlineNanos].
     */
    private suspend fun waitUntilSteady(deadlineNanos: Long): Boolean {
        val c = motionConfig
        var steadySince: Long? = null
        var prev = frameAfter(clock())
        while (true) {
            val cur = frameAfter(prev.timestampNanos + 1)
            val t = cur.timestampNanos
            val gyro = motion?.takeIf { it.available }
            val window = 100_000_000L
            val gyroOk = gyro == null || gyro.pathPx(t - window, t) / (window / 1e9f) < c.steadySpeed
            val imageOk = (imageSpeed(prev, cur) ?: 0f) < c.steadySpeed
            if (gyroOk && imageOk) {
                val since = steadySince ?: t.also { steadySince = it }
                if (t - since >= c.steadyHoldMillis * 1_000_000) return true
            } else {
                steadySince = null
            }
            if (t > deadlineNanos) return false
            prev = cur
        }
    }

    /**
     * Speed of the image between two camera frames (px/s), by registering them at half
     * resolution; null if they do not register reliably (dark, noisy) or are too far apart.
     */
    private fun imageSpeed(a: CameraFrame, b: CameraFrame): Float? {
        val dt = (b.timestampNanos - a.timestampNanos) / 1e9f
        if (dt <= 0f || dt > 0.5f) return null
        if (a.image.width != b.image.width || a.image.height != b.image.height) return null
        val factor = if (max(a.image.width, a.image.height) >= 320) 2 else 1
        val sa = if (factor > 1) a.image.downscaled(factor) else a.image
        val sb = if (factor > 1) b.image.downscaled(factor) else b.image
        val maxShift = max(4, (config.maxShiftFraction * max(sa.width, sa.height)).roundToInt())
        val s = Registration.estimate(sa, sb, maxShift)
        if (s.score < IMAGE_SPEED_MIN_SCORE) return null
        return s.magnitude * factor / dt
    }

    /**
     * The pixels where LEDs are (from all-on minus all-off), to tell whether a frame shows a new
     * pattern: consecutive patterns always switch at least a quarter of the LEDs.
     */
    private class LedMask(private val pixels: IntArray, private val meanD: Float) {
        fun changed(previous: GrayImage, current: GrayImage): Boolean {
            if (previous.width != current.width || previous.height != current.height) return true
            var sum = 0f
            for (p in pixels) sum += abs(current.data[p] - previous.data[p])
            return sum / pixels.size >= 0.2f * meanD
        }

        companion object {
            /** Null if there is no clear difference between [on] and [off] (stale frame). */
            fun of(on: GrayImage, off: GrayImage): LedMask? {
                if (on.width != off.width || on.height != off.height) return null
                val d = on - off
                val sigma = CalibrationDecoder.robustSigma(d.data)
                val peak = CalibrationDecoder.percentile(d.data, 0.999f)
                if (peak < max(8f * sigma, 10f)) return null
                val t = max(6f * sigma, 0.2f * peak)
                var count = 0
                for (v in d.data) if (v > t) count++
                if (count < 4) return null
                val idx = IntArray(count)
                var n = 0
                var sum = 0f
                for (p in d.data.indices) if (d.data[p] > t) {
                    idx[n++] = p
                    sum += d.data[p]
                }
                return LedMask(idx, sum / count)
            }
        }
    }

    fun decode(captures: Map<PatternStep, GrayImage>, createdAtMillis: Long = 0): CalibrationResult =
        CalibrationDecoder(output.ledCount, config).decode(captures, createdAtMillis)

    companion object {
        const val MOVED_TOO_MUCH = "The phone moved too much. Prop it up or hold it steadier, then try again."
        private const val IMAGE_SPEED_MIN_SCORE = 0.4f
        /** Longest wait for a single camera frame. */
        const val FRAME_TIMEOUT_MILLIS = 3_000L
        /** Gyro window starts this long before the exposure (sensor/camera clock jitter). */
        private const val EXPOSURE_MARGIN_NANOS = 20_000_000L
    }
}
