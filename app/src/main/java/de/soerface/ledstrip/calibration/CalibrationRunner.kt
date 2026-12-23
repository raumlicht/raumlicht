package de.soerface.ledstrip.calibration

import de.soerface.ledstrip.wled.LedFrame
import de.soerface.ledstrip.wled.LedOutput
import de.soerface.ledstrip.wled.StripLink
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
    /** The strip stopped following the stream: paused, waiting for it to respond again. */
    val stripLost: Boolean = false,
)

enum class CaptureAbort { SHAKING, DRIFT, ROTATION, STRIP_NOT_RESPONDING }

sealed interface CaptureOutcome {
    /** Every pattern was captured steadily. */
    class Completed(
        val captures: Map<PatternStep, GrayImage>,
        val retakes: Int,
        /** Each frame's shift against the first (all-on) frame, as measured during the capture. */
        val shifts: Map<PatternStep, Shift> = emptyMap(),
    ) : CaptureOutcome {
        val reference: GrayImage get() = captures.getValue(PatternStep.AllOn)
    }

    /**
     * The camera moved too much; nothing useful can be decoded. [detail]: which check fired, with
     * the measured value and the limit (also in [CaptureTimings.summary]).
     */
    class Aborted(val reason: CaptureAbort, val message: String, val frame: Int, val retakes: Int, val detail: String = "") : CaptureOutcome {
        override fun toString() = "Aborted($reason at frame $frame, $detail)"
    }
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
    /** Whether the device itself says it follows the stream (WLED's `live`); null: image only. */
    private val link: StripLink? = null,
) {
    val patterns = CalibrationPatterns(output.ledCount, config.ledLevel, config.refineEvery)
    val totalFrames: Int get() = patterns.steps.size

    /** Where the time went (diagnostics), filled by [capture]. */
    val timings = CaptureTimings(motionConfig.retakeSpeed, motionConfig.maxRollDegrees)

    /** [FrameSource.frameAfter], bounded: a camera that stopped delivering ends the capture. */
    private suspend fun frameAfter(timeNanos: Long): CameraFrame =
        withTimeoutOrNull(FRAME_TIMEOUT_MILLIS) { source.frameAfter(timeNanos) } ?: throw NoCameraFramesException()

    private fun ms(fromNanos: Long, toNanos: Long): Double = (toNanos - fromNanos) / 1e6

    /** Everything the capture keeps per accepted frame, indexed by step (for roll-backs). */
    private class Accepted(val raw: GrayImage, val image: GrayImage, val time: Long, val shift: Shift?, val roll: Float)

    private enum class LossCause { IMAGE, DEVICE }

    suspend fun capture(onProgress: (CaptureProgress) -> Unit = {}): CaptureOutcome {
        val steps = patterns.steps
        val accepted = arrayOfNulls<Accepted>(steps.size)
        var reference: GrayImage? = null
        var referenceTime = 0L
        var previous: GrayImage? = null
        var ledMask: LedMask? = null
        var retakes = 0
        var lastShift: Shift? = null
        /** Roll (radians) the last accepted frame was rotated back by, 0 if not. */
        var lastRoll = 0f
        // speeds that made the last attempt shaky (for the abort message)
        var shakeGyro: Float? = null
        var shakeImage: Float? = null
        var recoveries = 0
        fun abort(reason: CaptureAbort, k: Int, detail: String, message: String = "$detail ${reasonHint(reason)}"): CaptureOutcome.Aborted {
            timings.stopped = "Stopped at frame ${k + 1}/$totalFrames: $detail"
            return CaptureOutcome.Aborted(reason, message, k, retakes, detail)
        }
        fun shakingAbort(k: Int) = abort(
            CaptureAbort.SHAKING, k,
            "The phone kept shaking: frame ${k + 1} could not be taken steadily within %.0f s (%s; re-take above %.0f px/s).".format(
                motionConfig.maxRetakeMillis / 1000.0, describeSpeeds(shakeGyro, shakeImage), motionConfig.retakeSpeed,
            ),
        )
        /** Forgets the frames from step [from] on and restores the state after step from - 1. */
        fun rollBack(from: Int) {
            for (j in from until steps.size) accepted[j] = null
            if (from == 0) reference = null
            if (from <= 1) ledMask = null
            val last = (from - 1).takeIf { it >= 0 }?.let { accepted[it] }
            lastShift = last?.shift
            lastRoll = last?.roll ?: 0f
        }
        onProgress(CaptureProgress(0, totalFrames, null))
        var k = 0
        // the step whose stale frame was already retaken once after the strip proved to respond
        var staleRetried = -1
        steps@ while (k < steps.size) {
            val step = steps[k]
            var firstFailure: Long? = null
            val stepStart = clock()
            while (true) {
                val shownAt = clock()
                if (firstFailure != null && shownAt > firstFailure!! + motionConfig.maxRetakeMillis * 1_000_000) {
                    // steady again in between, but every attempt was blurred: give up
                    return shakingAbort(k)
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
                        // the mask is where the LEDs were in the first frame: follow the camera's drift
                        ledMask != null && previous != null -> ledMask!!.changed(previous!!, frame.image, lastShift ?: Shift.ZERO, lastRoll)
                        else -> true
                    }
                    if (changed || frame.timestampNanos >= deadline) break
                    frame = frameAfter(frame.timestampNanos + 1)
                }
                val staleDone = clock()

                // Is the strip still following? (a) the image never showed the new pattern (or
                // all-on minus all-off collapsed), (b) the device left realtime mode or stopped
                // answering. Never keep such a frame: pause, wait for the strip, retake.
                val cause = when {
                    link?.following() == false -> LossCause.DEVICE
                    !changed && k > 0 && staleRetried != k -> LossCause.IMAGE
                    else -> null
                }
                if (cause != null) {
                    if (cause == LossCause.IMAGE) timings.staleTimeouts++
                    val lostAt = clock()
                    recoveries++
                    if (recoveries > config.maxStripRecoveries) {
                        return abort(CaptureAbort.STRIP_NOT_RESPONDING, k, "The strip dropped out $recoveries times.", STRIP_NOT_RESPONDING)
                    }
                    onProgress(CaptureProgress(k, totalFrames, lastShift, retakes, false, null, stripLost = true))
                    val probe = recoverStrip(step, accepted)
                    val pausedMs = ms(lostAt, clock())
                    timings.addDropout(pausedMs)
                    if (probe == null) {
                        val linkDown = link?.following() == false
                        val detail = "The strip did not respond for %.0f s (%s).".format(
                            pausedMs / 1000.0,
                            if (linkDown) link!!.describe() else "the camera saw no pattern change",
                        )
                        return abort(CaptureAbort.STRIP_NOT_RESPONDING, k, detail, if (linkDown || link == null) STRIP_NOT_RESPONDING else STRIP_NOT_SEEN)
                    }
                    // retake what may have been taken blindly: by the image, only this frame
                    // (the earlier ones showed their change); by the device, everything since
                    // the strip may have stopped following
                    val from = if (cause == LossCause.IMAGE) {
                        staleRetried = k
                        k
                    } else {
                        val since = lostAt - config.stripRollbackMillis * 1_000_000
                        (0 until k).firstOrNull { accepted[it]!!.time >= since } ?: k
                    }
                    timings.framesRetakenAfterDropout += k - from + 1
                    rollBack(from)
                    // the probe's last frame is what the strip shows now: the next pattern must differ from it
                    previous = probe
                    k = from
                    onProgress(CaptureProgress(k, totalFrames, lastShift, retakes, false, null, stripLost = false))
                    continue@steps
                }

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
                    val raw = frame.image
                    var image = raw
                    var appliedRoll = 0f
                    val ref = reference
                    val time = frameTime(frame)
                    // roll around the lens axis since the first frame (gyro), in degrees
                    val roll = if (ref == null) null else motion?.takeIf { it.available }?.let { Math.toDegrees(it.rollRad(referenceTime, time).toDouble()).toFloat() }
                    if (roll != null) {
                        timings.noteRoll(abs(roll))
                        if (abs(roll) > motionConfig.maxRollDegrees) {
                            return abort(
                                CaptureAbort.ROTATION, k,
                                "The phone turned around the lens axis by %.1f° since the first frame (limit %.0f°).".format(abs(roll), motionConfig.maxRollDegrees),
                            )
                        }
                    }
                    var shift = if (ref == null) {
                        Shift.ZERO
                    } else if (ref.width == raw.width && ref.height == raw.height) {
                        register(ref, raw)
                    } else {
                        null
                    }
                    // small rolls: rotate the frame back (registration only handles translation);
                    // kept only if it registers better, so a wrong sign or a gyro bias cannot hurt
                    if (ref != null && shift != null && roll != null && abs(roll) > motionConfig.compensateRollDegrees) {
                        val rad = Math.toRadians(roll.toDouble()).toFloat()
                        val unrolled = raw.unrolled(rad)
                        val s2 = register(ref, unrolled)
                        if (s2.score > shift.score) {
                            image = unrolled
                            appliedRoll = rad
                            shift = s2
                            timings.rollCompensated++
                        }
                    }
                    if (ref != null) driftAbort(shift, image, referenceTime, time)?.let { detail ->
                        return abort(CaptureAbort.DRIFT, k, detail)
                    }
                    if (ref == null) {
                        reference = image
                        referenceTime = time
                    }
                    accepted[k] = Accepted(raw, image, time, shift, appliedRoll)
                    if (step == PatternStep.AllOff) ledMask = reference?.let { LedMask.of(it, image) }
                    previous = raw
                    lastShift = shift?.takeIf { it.score >= config.minRegistrationScore } ?: lastShift
                    lastRoll = appliedRoll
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
                shakeGyro = gyroSpeed
                shakeImage = imageSpeed
                val failedAt = firstFailure ?: frame.timestampNanos.also { firstFailure = it }
                onProgress(CaptureProgress(k, totalFrames, lastShift, retakes, true, imageSpeed))
                if (!waitUntilSteady(failedAt + motionConfig.maxRetakeMillis * 1_000_000)) {
                    return shakingAbort(k)
                }
                onProgress(CaptureProgress(k, totalFrames, lastShift, retakes, false, null))
            }
            k++
        }
        val captures = LinkedHashMap<PatternStep, GrayImage>()
        val shifts = HashMap<PatternStep, Shift>()
        steps.forEachIndexed { i, st ->
            val a = accepted[i]!!
            captures[st] = a.image
            shifts[st] = a.shift ?: Shift(0f, 0f, 0f)
        }
        return CaptureOutcome.Completed(captures, retakes, shifts)
    }

    /**
     * The strip stopped following: keeps sending, waits for the device to be live again (if
     * [link] can tell) and checks with the camera that it shows all-on and all-off again (and,
     * once known, the same LEDs as in the first frames). Returns the last probe frame (what the
     * strip shows now), or null after [CalibrationConfig.stripRecoverMillis].
     */
    private suspend fun recoverStrip(step: PatternStep, accepted: Array<Accepted?>): GrayImage? {
        val deadline = clock() + config.stripRecoverMillis * 1_000_000
        val on = patterns.frame(PatternStep.AllOn)
        val off = patterns.frame(PatternStep.AllOff)
        // end on the opposite of the pattern that comes next, so its change can be seen
        val nextIsAllOn = step == PatternStep.AllOn || step == PatternStep.AllOnAgain
        val refD = accepted[0]?.let { a0 -> accepted[1]?.let { a1 -> a0.image - a1.image } }
        while (clock() < deadline) {
            if (link?.following() == false) {
                // keep the stream going so WLED can pick it up again as soon as packets arrive
                output.show(patterns.frame(step))
                delay(RESEND_MILLIS)
                continue
            }
            val first = if (nextIsAllOn) on else off
            val second = if (nextIsAllOn) off else on
            val a = showAndTake(first) ?: continue
            val shownAt = clock()
            output.show(second)
            delay(config.settleMillis)
            var b = frameAfter(shownAt + config.settleMillis * 1_000_000)
            val until = b.timestampNanos + config.settleExtensionMillis * 1_000_000
            while (true) {
                val (onImg, offImg) = if (nextIsAllOn) a.image to b.image else b.image to a.image
                if (stripResponds(onImg, offImg, refD)) return b.image
                if (b.timestampNanos >= until || clock() >= deadline) break
                b = frameAfter(b.timestampNanos + 1)
            }
        }
        return null
    }

    private suspend fun showAndTake(frame: LedFrame): CameraFrame? {
        val shownAt = clock()
        output.show(frame)
        delay(config.settleMillis)
        return frameAfter(shownAt + config.settleMillis * 1_000_000)
    }

    /**
     * All-on minus all-off shows LEDs, and (if the first frames are known) the same LEDs as then:
     * a strip playing its own effect does not pass, nor does one that stays dark.
     */
    private fun stripResponds(on: GrayImage, off: GrayImage, refD: GrayImage?): Boolean {
        LedMask.of(on, off) ?: return false
        if (refD == null || refD.width != on.width || refD.height != on.height) return true
        return register(refD, on - off).score >= PROBE_MIN_SCORE
    }

    /** When the frame was taken: its exposure start if known, else its arrival. */
    private fun frameTime(f: CameraFrame): Long = f.exposureNanos ?: f.timestampNanos

    private fun register(ref: GrayImage, image: GrayImage): Shift =
        Registration.estimate(ref, image, max(2, (config.maxShiftFraction * max(image.width, image.height)).roundToInt()))

    /**
     * Null if registration can still align the frame with the first one, else why not (measured
     * value and limit). By the image if it registers reliably, else by the gyroscope.
     */
    private fun driftAbort(shift: Shift?, image: GrayImage, referenceTime: Long, time: Long): String? {
        val side = max(image.width, image.height)
        val limit = motionConfig.maxDriftFraction * side
        val reliable = shift != null && shift.score >= config.minRegistrationScore
        val m = motion?.takeIf { it.available }
        if (reliable) {
            timings.noteDrift(shift!!.magnitude, limit)
            if (shift.magnitude > limit) {
                return "The phone drifted %.0f px (%.1f %% of the image) from where it started (limit %.0f px, %.0f %%).".format(
                    shift.magnitude, 100f * shift.magnitude / side, limit, 100f * motionConfig.maxDriftFraction,
                )
            }
            return null
        }
        m ?: return null
        // the gyro integrates a small bias, so it only decides when the image cannot
        val net = m.netShiftPx(referenceTime, time)
        if (net > 2f * limit) {
            return "The phone turned away from where it started: %.0f px by the gyroscope, the picture no longer matches the first one (limit %.0f px).".format(net, 2f * limit)
        }
        return null
    }

    private fun describeSpeeds(gyro: Float?, image: Float?): String =
        listOfNotNull(gyro?.let { "gyro %.0f px/s".format(it) }, image?.let { "image %.0f px/s".format(it) })
            .ifEmpty { listOf("speed not measured") }.joinToString(", ")

    private fun reasonHint(reason: CaptureAbort): String = when (reason) {
        CaptureAbort.SHAKING -> "Prop the phone up or hold it steadier, then try again."
        CaptureAbort.DRIFT, CaptureAbort.ROTATION -> "Keep the phone pointed the same way during the capture (or prop it up), then try again."
        CaptureAbort.STRIP_NOT_RESPONDING -> ""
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
    private class LedMask(private val width: Int, private val pixels: IntArray, private val meanD: Float) {
        /**
         * Whether the LED pixels changed between two raw frames. The mask is in the coordinates
         * of the first frame; [shift] and [roll] (the latest frame's registration, see
         * [GrayImage.unrolled]) move it to where the LEDs are now.
         */
        fun changed(previous: GrayImage, current: GrayImage, shift: Shift = Shift.ZERO, roll: Float = 0f): Boolean {
            if (previous.width != current.width || previous.height != current.height) return true
            val w = current.width
            val h = current.height
            val identity = abs(shift.dx) < 0.5f && abs(shift.dy) < 0.5f && roll == 0f && w == width
            val c = kotlin.math.cos(roll)
            val sn = kotlin.math.sin(roll)
            val cx = w / 2f
            val cy = h / 2f
            var sum = 0f
            var n = 0
            for (p in pixels) {
                val q = if (identity) p else {
                    val ux = p % width + shift.dx - cx
                    val uy = p / width + shift.dy - cy
                    val x = (c * ux - sn * uy + cx).roundToInt()
                    val y = (sn * ux + c * uy + cy).roundToInt()
                    if (x < 0 || y < 0 || x >= w || y >= h) continue
                    y * w + x
                }
                sum += abs(current.data[q] - previous.data[q])
                n++
            }
            if (n < 4) return true // the LEDs left the picture: cannot tell, do not wait
            return sum / n >= 0.2f * meanD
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
                return LedMask(on.width, idx, sum / count)
            }
        }
    }

    fun decode(captures: Map<PatternStep, GrayImage>, createdAtMillis: Long = 0, hints: Map<PatternStep, Shift>? = null): CalibrationResult =
        CalibrationDecoder(output.ledCount, config).decode(captures, createdAtMillis, hints)

    /** Decodes a completed capture, using the shifts measured while capturing. */
    fun decode(outcome: CaptureOutcome.Completed, createdAtMillis: Long = 0): CalibrationResult =
        decode(outcome.captures, createdAtMillis, outcome.shifts)

    companion object {
        const val STRIP_NOT_RESPONDING =
            "The LED strip stopped responding (Wi-Fi?). Check that it is powered and on the same network, then retry."
        const val STRIP_NOT_SEEN =
            "The camera does not see the LED strip respond, although it is connected. Check that the strip is in view and lit, then retry."
        private const val IMAGE_SPEED_MIN_SCORE = 0.4f
        /** The probe's all-on minus all-off must match the capture's at least this well (NCC). */
        private const val PROBE_MIN_SCORE = 0.4f
        /** While the device is not live: re-send the current pattern this often. */
        private const val RESEND_MILLIS = 250L
        /** Longest wait for a single camera frame. */
        const val FRAME_TIMEOUT_MILLIS = 3_000L
        /** Gyro window starts this long before the exposure (sensor/camera clock jitter). */
        private const val EXPOSURE_MARGIN_NANOS = 20_000_000L
    }
}
