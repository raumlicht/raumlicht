package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
import de.soerface.raumlicht.wled.StripLink
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A camera frame, downscaled and upright. [timestampNanos]: when it arrived ([System.nanoTime]
 * base); [exposureNanos]: when its exposure started, on the same base, if the camera's sensor
 * timestamps could be converted (see CameraCapture), else null.
 */
class CameraFrame(
    val image: GrayImage,
    val timestampNanos: Long,
    val exposureNanos: Long? = null,
    /** The same frame in colour (only while colour patterns are captured), else null. */
    val color: ColorImage? = null,
)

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
        /** Colour patterns: the frames in colour (those the camera delivered in colour). */
        val colors: Map<PatternStep, ColorImage> = emptyMap(),
        /** When the last frame was taken (the runner's clock), null if unknown. */
        val endNanos: Long? = null,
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
 * Runs the capture: shows every pattern on [output], takes the first camera frame in which the
 * LEDs show it, and collects the frames. [decode] turns them into a [CalibrationResult].
 *
 * Timing: a pattern change reaches the camera after the network, WLED and the camera pipeline
 * (~100-250 ms on phones, varying). No frame from before (show + [CalibrationConfig.settleMillis])
 * is looked at, nor one whose exposure started before the show (if the camera tells). From then
 * on every frame is compared with the previous pattern's frame on the LED pixels (tolerating a
 * pixel or two of motion) and the first one that changed is taken; if it differs from the frame
 * after it, it was exposed while the LEDs switched, and that next frame is taken instead. As soon
 * as a frame is accepted the next pattern is shown, and the frame is processed meanwhile.
 *
 * Brightness: after all-on and all-off the runner measures how many LED pixels clip. Above
 * [DIM_ABOVE_SATURATION] it halves the LED level (down to [MIN_LEVEL]) and takes the two again;
 * if they still clip it adds the sparse refinement frames, and above [ROBUST_ABOVE_SATURATION]
 * the inverse frames too (overexposed LEDs bloom into each other, which only those resolve).
 *
 * Motion ([MotionConfig]): for every frame the camera speed while it was exposed is measured by
 * the gyroscope ([motion], if available) and by registering it against the next camera frame
 * (which shows the same LEDs). A frame taken while the camera moved fast is not used: the runner
 * reports `holdStill`, waits until the camera has been steady for a moment and takes it again.
 * If that does not succeed within [MotionConfig.maxRetakeMillis], or the camera drifted or rolled
 * further from the first frame than registration can compensate, the capture is aborted. Small
 * shifts are left to the registration in [CalibrationDecoder].
 *
 * Image motion is only trusted where it can be: without background texture (a dark room, where
 * the strip is the only light) the frames show nothing but LEDs, and with a gyroscope such image
 * estimates never stop the capture (see [ImageMotion.counts]).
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
    /** The patterns at the current LED level (lowered during the capture if the LEDs clip). */
    var patterns = CalibrationPatterns(output.ledCount, config)
        private set

    /** The current sequence: [CalibrationPatterns.steps], extended if the LEDs clip. */
    private var steps: List<PatternStep> = patterns.steps

    /** Frames of the current sequence (it may grow once the brightness of the LEDs is known). */
    val totalFrames: Int get() = steps.size

    /** Slowest time from showing a pattern to the camera frame that showed it, in the last [capture]. */
    var maxLatencyNanos = 0L
        private set

    /** Where the time went (diagnostics), filled by [capture]. */
    val timings = CaptureTimings(motionConfig.retakeSpeed, motionConfig.maxRollDegrees)

    /** [FrameSource.frameAfter], bounded: a camera that stopped delivering ends the capture. */
    private suspend fun frameAfter(timeNanos: Long): CameraFrame =
        withTimeoutOrNull(FRAME_TIMEOUT_MILLIS) { source.frameAfter(timeNanos) } ?: throw NoCameraFramesException()

    private fun ms(fromNanos: Long, toNanos: Long): Double = (toNanos - fromNanos) / 1e6

    /** Everything the capture keeps per accepted frame, indexed by step (for roll-backs). */
    private class Accepted(val raw: GrayImage, val image: GrayImage, val time: Long, val shift: Shift?, val roll: Float, val color: ColorImage? = null)

    private enum class LossCause { IMAGE, DEVICE }

    suspend fun capture(onProgress: (CaptureProgress) -> Unit = {}): CaptureOutcome {
        patterns = CalibrationPatterns(output.ledCount, config)
        steps = patterns.steps
        maxLatencyNanos = 0L
        var accepted = arrayOfNulls<Accepted>(steps.size)
        var reference: GrayImage? = null
        var referenceTime = 0L
        var previous: GrayImage? = null
        /** [previous] in colour (colour patterns), else null. */
        var previousColor: ColorImage? = null
        var ledMask: LedMask? = null
        var retakes = 0
        var lastShift: Shift? = null
        /** Roll (radians) the last accepted frame was rotated back by, 0 if not. */
        var lastRoll = 0f
        // speeds that made the last attempt shaky (for the abort message)
        var shakeGyro: Float? = null
        var shakeImage: Float? = null
        var recoveries = 0
        /** Step index and time at which its pattern was already shown (right after the step before was accepted). */
        var preShown: Pair<Int, Long>? = null
        val gyro = motion?.takeIf { it.available } != null
        timings.sequenceFrames = steps.size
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
            preShown = null
        }
        onProgress(CaptureProgress(0, totalFrames, null))
        var k = 0
        // the step whose stale frame was already retaken once after the strip proved to respond
        var staleRetried = -1
        // accepted steps in a row (just before k) whose frame showed no change
        var unchangedRun = 0
        // slowest time from showing a pattern to the frame that showed it, so far
        var maxLatency = 0L
        // several devices: largest time between the first and the last device showing a pattern (-1: not measured)
        var deviceSpread = -1L
        steps@ while (k < steps.size) {
            val step = steps[k]
            var firstFailure: Long? = null
            val stepStart = clock()
            while (true) {
                val pre = preShown?.takeIf { it.first == k }
                preShown = null
                val shownAt: Long
                if (pre != null) {
                    shownAt = pre.second
                } else {
                    if (firstFailure != null && clock() > firstFailure + motionConfig.maxRetakeMillis * 1_000_000) {
                        // steady again in between, but every attempt was blurred: give up
                        return shakingAbort(k)
                    }
                    output.show(patterns.frame(step))
                    // shown once it left the phone (USB: written to the cable)
                    output.awaitSent()
                    shownAt = clock()
                }
                val earliest = shownAt + config.settleMillis * 1_000_000
                val wait = (earliest - clock()) / 1_000_000
                if (wait > 0) delay(wait)
                var frame = frameAfter(earliest)
                // a frame exposed before the pattern was shown cannot show it
                while (frame.exposureNanos != null && frame.exposureNanos < shownAt) frame = frameAfter(frame.timestampNanos + 1)
                repeat(config.skipFrames) { frame = frameAfter(frame.timestampNanos + 1) }
                val gotFrame = clock()
                // Wait for the first frame that shows the change (the network, WLED and the
                // camera lag vary), up to settleExtensionMillis.
                // Until the latency is known, wait up to settleExtensionMillis; then a few times the
                // slowest change seen so far: a pattern may legitimately change none of the visible
                // LEDs (only a few of them in view), and that must not cost the full time.
                val extension = if (maxLatency == 0L) config.settleExtensionMillis * 1_000_000
                else (2 * maxLatency + UNCHANGED_MARGIN_NANOS).coerceAtLeast(MIN_UNCHANGED_WAIT_NANOS).coerceAtMost(config.settleExtensionMillis * 1_000_000)
                val deadline = max(frame.timestampNanos, shownAt + extension)
                var changed: Boolean
                while (true) {
                    changed = changed(step, frame.image, reference, previous, ledMask, lastShift ?: Shift.ZERO, lastRoll, previousColor, frame.color)
                    if (changed || frame.timestampNanos >= deadline) break
                    frame = frameAfter(frame.timestampNanos + 1)
                }
                val staleDone = clock()

                // Is the strip still following? (a) the image never showed the new pattern (or
                // all-on minus all-off collapsed), (b) the device left realtime mode or stopped
                // answering. Never keep such a frame: pause, wait for the strip, retake.
                val cause = when {
                    link?.following() == false -> LossCause.DEVICE
                    // All-off must darken the strip and all-on again must look like the first all-on.
                    // A bit pattern may leave the visible LEDs as they were (few of them in view),
                    // but not three in a row: a strip that froze on its last frame (packets lost;
                    // WLED holds it for 2.5 s before it even leaves realtime mode) looks like that.
                    !changed && k > 0 && staleRetried != k &&
                        (step == PatternStep.AllOff || step == PatternStep.AllOnAgain || unchangedRun >= MAX_UNCHANGED_RUN) -> LossCause.IMAGE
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
                    val probe = recoverStrip(step, accepted, lastShift ?: Shift.ZERO)
                    val pausedMs = ms(lostAt, clock())
                    timings.addDropout(pausedMs)
                    if (probe == null) {
                        val linkDown = link?.following() == false
                        val detail = "The strip did not respond for %.0f s (%s).".format(
                            pausedMs / 1000.0,
                            if (linkDown) link.describe() else "the camera saw no pattern change",
                        )
                        return abort(CaptureAbort.STRIP_NOT_RESPONDING, k, detail, if (linkDown || link == null) STRIP_NOT_RESPONDING else STRIP_NOT_SEEN)
                    }
                    // retake what may have been taken blindly: by the image, only this frame
                    // (the earlier ones showed their change); by the device, everything since
                    // the strip may have stopped following
                    val from = if (cause == LossCause.IMAGE) {
                        staleRetried = k
                        k - unchangedRun
                    } else {
                        val since = lostAt - config.stripRollbackMillis * 1_000_000
                        (0 until k).firstOrNull { accepted[it]!!.time >= since } ?: k
                    }
                    timings.framesRetakenAfterDropout += k - from + 1
                    rollBack(from)
                    unchangedRun = 0
                    // the phone may have drifted during the pause: registration starts from where the
                    // probe found the LEDs, not from before the pause (a periodic strip has local
                    // optima a few LEDs apart)
                    if (from > 0) lastShift = probe.shift
                    // the probe's last frame is what the strip shows now: the next pattern must differ from it
                    previous = probe.image
                    previousColor = null
                    k = from
                    onProgress(CaptureProgress(k, totalFrames, lastShift, retakes, false, null, stripLost = false))
                    continue@steps
                }

                // The frame in which the change first shows may have been exposed while the LEDs
                // switched: if the next frame differs, it shows only the new pattern; take that.
                // Either way the frame and the one after it show the same LEDs, so registering
                // them against each other measures motion, not the pattern change.
                var next = frameAfter(frame.timestampNanos + 1)
                if (changed && !sameLeds(step, frame.image, next.image, reference, previous, ledMask, lastShift ?: Shift.ZERO, lastRoll, frame.color, next.color, previousColor)) {
                    frame = next
                    next = frameAfter(frame.timestampNanos + 1)
                    timings.partialFrames++
                }
                if (changed && config.waitForSlowestDevice && previous != null) {
                    // Several devices switch at different times (each its own Wi-Fi path): the
                    // first change may be one device only. Watch the frames after it: at least
                    // the largest spread between the devices seen so far (until that is measured
                    // on frames that show all LEDs, SPREAD_PROBE_NANOS), and take the first one
                    // after that which no longer changes.
                    val firstChange = frame.timestampNanos
                    val known = ledMask != null && deviceSpread >= 0
                    val minEnd = firstChange + if (known) deviceSpread + SPREAD_MARGIN_NANOS else SPREAD_PROBE_NANOS
                    val limit = firstChange + config.settleExtensionMillis * 1_000_000
                    val window = arrayListOf(frame)
                    while (next.timestampNanos < limit) {
                        if (next.timestampNanos >= minEnd &&
                            sameLeds(step, frame.image, next.image, reference, previous, ledMask, lastShift ?: Shift.ZERO, lastRoll, frame.color, next.color, previousColor)
                        ) break
                        frame = next
                        window += frame
                        next = frameAfter(frame.timestampNanos + 1)
                    }
                    // When did the last device switch? The window's frames against its last one,
                    // on the LED pixels (before all-on/all-off are known: those that changed from
                    // the previous pattern to the last frame, which by now shows every device).
                    val last = frame.image
                    val prev = previous
                    val mask = ledMask ?: if (step == PatternStep.AllOff) LedMask.of(prev, last) else LedMask.of(last, prev)
                    if (mask != null) {
                        val sh = if (mask === ledMask) lastShift ?: Shift.ZERO else Shift.ZERO
                        val ro = if (mask === ledMask) lastRoll else 0f
                        var settled = firstChange
                        for (w in 0 until window.size - 1) {
                            if ((mask.difference(window[w].image, last, sh, ro, 1) ?: 0f) >= SAME) settled = window[w + 1].timestampNanos
                        }
                        deviceSpread = max(deviceSpread, settled - firstChange)
                        timings.deviceSpreadMs = deviceSpread / 1e6
                    }
                }
                val image = imageMotion(frame, next)
                val gyroSpeed = motion?.takeIf { it.available }?.let { m ->
                    // over the exposure if the camera tells when that was, else a window before arrival
                    val from = frame.exposureNanos?.let { it - EXPOSURE_MARGIN_NANOS } ?: (frame.timestampNanos - motionConfig.exposureWindowMillis * 1_000_000)
                    val to = next.exposureNanos ?: next.timestampNanos
                    if (to > from) m.pathPx(from, to) / ((to - from) / 1e9f) else 0f
                }
                val gyroShaky = (gyroSpeed ?: 0f) > motionConfig.retakeSpeed
                val imageCounts = image?.counts(gyroSpeed != null) == true
                val imageShaky = imageCounts && image.speed > motionConfig.retakeSpeed
                if (image != null && !imageCounts && image.speed > motionConfig.retakeSpeed) timings.imageIgnored++
                val reportedSpeed = image?.takeIf { it.counts(false) }?.speed

                if (!gyroShaky && !imageShaky) {
                    val raw = frame.image
                    if (step == PatternStep.AllOff && reference != null) {
                        // how bright are the LEDs? (all-on minus all-off, clipped pixels)
                        val saturation = CalibrationDecoder.saturation(reference!!, raw)
                        timings.noteBrightness(patterns.level, saturation)
                        val adapted = adaptBrightness(patterns, saturation, config)
                        if (adapted?.dimmed == true) {
                            rollBack(0)
                            patterns = adapted.patterns
                            steps = patterns.steps
                            accepted = arrayOfNulls(steps.size)
                            // what the strip shows now: all off; all-on must differ from it
                            previous = raw
                            previousColor = frame.color
                            k = 0
                            onProgress(CaptureProgress(0, totalFrames, null, retakes))
                            continue@steps
                        }
                        if (adapted != null) {
                            patterns = adapted.patterns
                            steps = patterns.steps
                            accepted = accepted.copyOf(steps.size)
                        }
                        // colour patterns with a matrix from an earlier capture: is the white still
                        // the same (white balance, exposure)? Else measure the primaries after all.
                        if (patterns.color && !patterns.primaries) {
                            val diff = whiteCheck(accepted[0]?.color, frame.color, reference!!, raw)
                            timings.colorWhiteDiff = diff
                            if (diff == null || diff > config.colorWhiteTolerance) {
                                patterns = patterns.with(primaries = true)
                                steps = patterns.steps
                                accepted = accepted.copyOf(steps.size)
                                timings.colorRemeasured = true
                            }
                        }
                        timings.sequenceFrames = steps.size
                    }
                    // show the next pattern now: the camera sees it only after its lag, and the
                    // registration below runs meanwhile
                    if (k + 1 < steps.size) {
                        output.show(patterns.frame(steps[k + 1]))
                        output.awaitSent()
                        preShown = (k + 1) to clock()
                    }
                    var image2 = raw
                    var color2 = frame.color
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
                        register(ref, raw, lastShift)
                    } else {
                        null
                    }
                    // small rolls: rotate the frame back (registration only handles translation);
                    // kept only if it registers better, so a wrong sign or a gyro bias cannot hurt
                    if (ref != null && shift != null && roll != null && abs(roll) > motionConfig.compensateRollDegrees) {
                        val rad = Math.toRadians(roll.toDouble()).toFloat()
                        val unrolled = raw.unrolled(rad)
                        val s2 = register(ref, unrolled, lastShift)
                        if (s2.score > shift.score) {
                            image2 = unrolled
                            color2 = frame.color?.unrolled(rad)
                            appliedRoll = rad
                            shift = s2
                            timings.rollCompensated++
                        }
                    }
                    if (ref != null) driftAbort(shift, image2, referenceTime, time)?.let { detail ->
                        return abort(CaptureAbort.DRIFT, k, detail)
                    }
                    if (ref == null) {
                        reference = image2
                        referenceTime = time
                    }
                    accepted[k] = Accepted(raw, image2, time, shift, appliedRoll, color2)
                    if (step == PatternStep.AllOff) ledMask = reference?.let { LedMask.of(it, image2) }
                    previous = raw
                    previousColor = frame.color
                    val lastColorCode = step is PatternStep.ColorCode && step.frame == patterns.colorFrames - 1 && patterns.repairChannel < 0
                    val lastRepair = step is PatternStep.ColorRepair && step.frame == patterns.repairFrames - 1
                    if ((lastColorCode || lastRepair) && !patterns.grayFallback) {
                        // Can the camera tell the colours apart? If one channel is the trouble
                        // (coloured room light, a clipping or noisy channel), show its bits again in
                        // the other two (a few frames); else, or if that did not help either, add
                        // the grayscale bit frames.
                        val info = colorQuality(accepted, steps)
                        timings.noteColor(info?.undecidedFraction, info?.margins, info?.undecidedWithout)
                        if (info == null || info.undecidedFraction > config.colorFallbackFraction) {
                            val repair = if (lastColorCode && config.colorRepair && info != null) info.repairChannel(config.colorRepairMaxUndecided) else -1
                            patterns = if (repair >= 0) patterns.with(repairChannel = repair) else patterns.with(grayFallback = true)
                            steps = patterns.steps
                            accepted = accepted.copyOf(steps.size)
                            timings.sequenceFrames = steps.size
                            if (repair >= 0) timings.colorRepair = repair else timings.colorFallback = true
                            preShown = null
                        }
                    }
                    lastShift = shift?.takeIf { it.score >= config.minRegistrationScore } ?: lastShift
                    lastRoll = appliedRoll
                    if (!changed && k > 0) timings.unchangedFrames++
                    unchangedRun = if (!changed && k > 0) unchangedRun + 1 else 0
                    if (changed && k > 0) maxLatency = max(maxLatency, frame.timestampNanos - shownAt)
                    maxLatencyNanos = maxLatency
                    gyroSpeed?.let { timings.addGyroSpeed(it) }
                    timings.addStep(
                        waitMs = ms(shownAt, gotFrame),
                        staleMs = ms(gotFrame, staleDone),
                        retakeMs = ms(stepStart, shownAt),
                        processMs = ms(staleDone, clock()),
                    )
                    onProgress(CaptureProgress(k + 1, totalFrames, shift, retakes, false, reportedSpeed))
                    break
                }

                // blurred by motion: wait until steady, then show the same pattern again
                retakes++
                timings.retakes = retakes
                if (gyroShaky) timings.retakesByGyro++
                if (imageShaky) timings.retakesByImage++
                shakeGyro = gyroSpeed
                shakeImage = image?.takeIf { imageCounts }?.speed
                val failedAt = firstFailure ?: frame.timestampNanos.also { firstFailure = it }
                onProgress(CaptureProgress(k, totalFrames, lastShift, retakes, true, reportedSpeed))
                if (!waitUntilSteady(failedAt + motionConfig.maxRetakeMillis * 1_000_000)) {
                    return shakingAbort(k)
                }
                onProgress(CaptureProgress(k, totalFrames, lastShift, retakes, false, null))
            }
            k++
        }
        val captures = LinkedHashMap<PatternStep, GrayImage>()
        val shifts = HashMap<PatternStep, Shift>()
        val colors = LinkedHashMap<PatternStep, ColorImage>()
        steps.forEachIndexed { i, st ->
            val a = accepted[i]!!
            captures[st] = a.image
            shifts[st] = a.shift ?: Shift(0f, 0f, 0f)
            a.color?.let { colors[st] = it }
        }
        return CaptureOutcome.Completed(captures, retakes, shifts, colors, clock())
    }

    /**
     * Whether [image] shows the pattern of [step] rather than the one before ([previous], the
     * last accepted frame). On the LED pixels ([mask], from all-on and all-off) with a tolerance
     * of [CHANGE_TOLERANCE_PX] (hand-held drift since the previous frame must not look like a
     * change). Before the mask exists: all-off by darkening against the all-on [reference],
     * all-on (after a pause or a brightness change) by brightening against [previous].
     */
    private fun changed(
        step: PatternStep, image: GrayImage, reference: GrayImage?, previous: GrayImage?,
        mask: LedMask?, shift: Shift, roll: Float,
        previousColor: ColorImage? = null, color: ColorImage? = null,
    ): Boolean {
        val tol = CHANGE_TOLERANCE_PX
        // colour patterns: a change of colour at the same brightness shows in the channels
        if (mask != null && previousColor != null && color != null && step.isColor) {
            return (mask.colorDifference(previousColor, color, shift, roll, tol) ?: 1f) >= CHANGED
        }
        return when {
            step == PatternStep.AllOff -> {
                val ref = reference ?: return true
                val m = LedMask.of(ref, image) ?: return false
                (m.difference(ref, image, tolerance = tol) ?: 1f) >= CHANGED
            }
            mask != null && previous != null -> {
                if ((mask.difference(previous, image, shift, roll, tol) ?: 1f) >= CHANGED) return true
                // all on again: no change is needed where the visible LEDs were all lit in the
                // last pattern; it must look like the first all-on frame (if the camera held still)
                step == PatternStep.AllOnAgain && reference != null && roll == 0f && shift.magnitude < 1.5f &&
                    (mask.difference(reference, image, tolerance = tol) ?: 1f) < SAME
            }
            previous != null && step == PatternStep.AllOn -> {
                val m = LedMask.of(image, previous) ?: return false
                (m.difference(previous, image, tolerance = tol) ?: 1f) >= CHANGED
            }
            else -> true
        }
    }

    /** Whether two consecutive frames show the same LEDs (see [changed]); true if it cannot tell. */
    private fun sameLeds(
        step: PatternStep, a: GrayImage, b: GrayImage, reference: GrayImage?, previous: GrayImage?,
        mask: LedMask?, shift: Shift, roll: Float,
        colorA: ColorImage? = null, colorB: ColorImage? = null, previousColor: ColorImage? = null,
    ): Boolean {
        if (mask != null && colorA != null && colorB != null && step.isColor) {
            val next = mask.colorDifference(colorA, colorB, shift, roll, 1) ?: return true
            // colour frames: a frame exposed partly before the switch is unmixed into wrong
            // channels; it differs from the next one by a fair part of its own change
            val change = previousColor?.let { mask.colorDifference(it, colorA, shift, roll, 1) } ?: 0f
            return next < SAME && next < PARTIAL_COLOR_FRACTION * change
        }
        val m = when {
            step == PatternStep.AllOff -> reference?.let { LedMask.of(it, a) }
            mask != null -> mask
            step == PatternStep.AllOn && previous != null -> LedMask.of(a, previous)
            else -> null
        } ?: return true
        val s = if (m === mask) shift else Shift.ZERO
        val r = if (m === mask) roll else 0f
        return (m.difference(a, b, s, r, 1) ?: 0f) < SAME
    }

    /**
     * The strip stopped following: keeps sending, waits for the device to be live again (if
     * [link] can tell) and checks with the camera that it shows all-on and all-off again (and,
     * once known, the same LEDs as in the first frames). Returns the last probe frame (what the
     * strip shows now) and where the LEDs are now, or null after [CalibrationConfig.stripRecoverMillis].
     */
    private class Probe(val image: GrayImage, val shift: Shift)

    private suspend fun recoverStrip(step: PatternStep, accepted: Array<Accepted?>, lastShift: Shift): Probe? {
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
            output.show(second)
            output.awaitSent()
            val shownAt = clock()
            delay(probeSettle)
            var b = frameAfter(shownAt + probeSettle * 1_000_000)
            val until = b.timestampNanos + config.settleExtensionMillis * 1_000_000
            while (true) {
                val (onImg, offImg) = if (nextIsAllOn) a.image to b.image else b.image to a.image
                val shift = stripResponds(onImg, offImg, refD, lastShift)
                if (shift != null) {
                    // Once more back to the first pattern: a strip that froze on some pattern and
                    // then switched to its own effect (WLED after 2.5 s without packets: often all
                    // LEDs lit) passes one switch, not the switch back.
                    val c = showAndTake(first) ?: break
                    val (on2, off2) = if (nextIsAllOn) c.image to b.image else b.image to c.image
                    if (stripResponds(on2, off2, refD, lastShift) == null) break
                    output.show(second)
                    delay(probeSettle)
                    return Probe(frameAfter(clock()).image, shift)
                }
                if (b.timestampNanos >= until || clock() >= deadline) break
                b = frameAfter(b.timestampNanos + 1)
            }
        }
        return null
    }

    private suspend fun showAndTake(frame: LedFrame): CameraFrame? {
        output.show(frame)
        output.awaitSent()
        val shownAt = clock()
        delay(probeSettle)
        return frameAfter(shownAt + probeSettle * 1_000_000)
    }

    /** The probe after a drop-out waits a fixed, generous time per pattern (it has no LED mask to wait for the change). */
    private val probeSettle: Long get() = max(config.settleMillis, PROBE_SETTLE_MILLIS)

    /**
     * All-on minus all-off shows LEDs, and (if the first frames are known) the same LEDs as then:
     * a strip playing its own effect does not pass, nor does one that stays dark. Returns where
     * the LEDs are now relative to the first frame (registered), or null.
     */
    private fun stripResponds(on: GrayImage, off: GrayImage, refD: GrayImage?, lastShift: Shift): Shift? {
        LedMask.of(on, off) ?: return null
        if (refD == null || refD.width != on.width || refD.height != on.height) return lastShift
        val mask = LedMask.of(refD) ?: return lastShift
        val d = on - off
        // where the LEDs are now: the phone may have drifted during the pause, so register (near
        // the last known shift); a strip playing its own effect does not match anyway
        val s = register(refD, d, lastShift).takeIf { it.score >= PROBE_REGISTER_SCORE } ?: lastShift
        return s.takeIf { mask.lit(d, s) >= PROBE_MIN_LIT }
    }

    /** When the frame was taken: its exposure start if known, else its arrival. */
    private fun frameTime(f: CameraFrame): Long = f.exposureNanos ?: f.timestampNanos

    private fun register(ref: GrayImage, image: GrayImage, prior: Shift? = null): Shift =
        Registration.estimate(ref, image, max(2, (config.maxShiftFraction * max(image.width, image.height)).roundToInt()), prior ?: Shift.ZERO)

    /**
     * Null if registration can still align the frame with the first one, else why not (measured
     * value and limit). By the image if it registers reliably, else by the gyroscope. With a
     * gyroscope, a frame without background texture (only LEDs: a dark room) is not reliable:
     * a frame lighting other LEDs than all-on can match it shifted along the strip.
     */
    private fun driftAbort(shift: Shift?, image: GrayImage, referenceTime: Long, time: Long): String? {
        val side = max(image.width, image.height)
        val limit = motionConfig.maxDriftFraction * side
        val m = motion?.takeIf { it.available }
        val reliable = shift != null && shift.score >= config.minRegistrationScore && (m == null || textured(image))
        if (reliable) {
            timings.noteDrift(shift.magnitude, limit)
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
     * [MotionConfig.steadyHoldMillis] (by the gyroscope if available, and by the image where it
     * [ImageMotion.counts]).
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
            val image = imageMotion(prev, cur)
            val imageOk = image == null || !image.counts(gyro != null) || image.speed < c.steadySpeed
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
     * Image motion between two camera frames that show the same LEDs: speed (px/s, by
     * registering them at half resolution), the registration's NCC [score] and whether the frame
     * has background [textured] beyond the LEDs.
     */
    class ImageMotion(val speed: Float, val score: Float, val textured: Boolean) {
        /**
         * Whether this estimate may make the capture retake a frame (or wait). Without a
         * gyroscope it is all there is: if the frames register at all. With one, only a confident
         * estimate on a textured frame: on a nearly black frame with nothing but LEDs (a dark
         * room) the noise and the LED pattern decide the match, not the camera's motion.
         */
        fun counts(gyro: Boolean): Boolean = if (gyro) textured && score >= CONFIDENT_SCORE else score >= IMAGE_SPEED_MIN_SCORE
    }

    /** [ImageMotion] from [a] to [b]; null if they are too far apart in time or size differs. */
    private fun imageMotion(a: CameraFrame, b: CameraFrame): ImageMotion? {
        val dt = (b.timestampNanos - a.timestampNanos) / 1e9f
        if (dt <= 0f || dt > 0.5f) return null
        if (a.image.width != b.image.width || a.image.height != b.image.height) return null
        val factor = if (max(a.image.width, a.image.height) >= 320) 2 else 1
        val sa = if (factor > 1) a.image.downscaled(factor) else a.image
        val sb = if (factor > 1) b.image.downscaled(factor) else b.image
        val maxShift = max(4, (config.maxShiftFraction * max(sa.width, sa.height)).roundToInt())
        // prior zero: a far match that is barely better (an LED pattern matching itself one LED
        // further along the strip) is not motion
        val s = Registration.estimate(sa, sb, maxShift, Shift.ZERO)
        return ImageMotion(s.magnitude * factor / dt, s.score, textured(a.image))
    }

    /**
     * Whether the frame shows more than LEDs on black: the spread (MAD) of a heavily downscaled
     * copy, so sensor noise averages out and the few LED pixels do not count.
     */
    private fun textured(image: GrayImage): Boolean {
        val small = image.downscaled(max(1, max(image.width, image.height) / 80))
        return CalibrationDecoder.robustSigma(small.data) >= MIN_TEXTURE
    }

    /**
     * The pixels where LEDs are (from all-on minus all-off), to tell whether a frame shows a new
     * pattern: consecutive patterns always switch at least a quarter of the LEDs.
     */
    internal class LedMask(private val width: Int, private val pixels: IntArray, private val meanD: Float) {
        /**
         * How much the LED pixels changed from [previous] to [current], as a fraction of the mean
         * LED brightness; null if the LEDs left the picture. A pixel counts only as far as it is
         * outside the range of [previous] within [tolerance] pixels around it, so a shift of up to
         * that much is no change. The mask is in the coordinates of the first frame; [shift] and
         * [roll] (the latest frame's registration, see [GrayImage.unrolled]) move it to where the
         * LEDs are now.
         */
        fun difference(previous: GrayImage, current: GrayImage, shift: Shift = Shift.ZERO, roll: Float = 0f, tolerance: Int = 1): Float? {
            if (previous.width != current.width || previous.height != current.height) return null
            val w = current.width
            val h = current.height
            val identity = abs(shift.dx) < 0.5f && abs(shift.dy) < 0.5f && roll == 0f && w == width
            val c = kotlin.math.cos(roll)
            val sn = kotlin.math.sin(roll)
            val cx = w / 2f
            val cy = h / 2f
            val qs = IntArray(pixels.size)
            var n = 0
            for (p in pixels) {
                qs[n++] = if (identity) p else {
                    val ux = p % width + shift.dx - cx
                    val uy = p / width + shift.dy - cy
                    val x = (c * ux - sn * uy + cx).roundToInt()
                    val y = (sn * ux + c * uy + cy).roundToInt()
                    if (x < 0 || y < 0 || x >= w || y >= h) continue
                    y * w + x
                }
            }
            if (n < 4) return null // the LEDs left the picture: cannot tell
            return differenceAt(previous, current, qs, n, tolerance)
        }

        /** [difference] in each colour channel; the largest. */
        fun colorDifference(previous: ColorImage, current: ColorImage, shift: Shift = Shift.ZERO, roll: Float = 0f, tolerance: Int = 1): Float? {
            var best: Float? = null
            for (c in 0 until 3) {
                val d = difference(previous.plane(c), current.plane(c), shift, roll, tolerance) ?: continue
                best = max(best ?: d, d)
            }
            return best
        }

        private fun differenceAt(previous: GrayImage, current: GrayImage, qs: IntArray, n: Int, tolerance: Int): Float {
            val w = current.width
            val h = current.height
            val pd = previous.data
            var sum = 0f
            for (i in 0 until n) {
                val q = qs[i]
                val qx = q % w
                val qy = q / w
                var lo = Float.MAX_VALUE
                var hi = -Float.MAX_VALUE
                for (y in max(0, qy - tolerance)..min(h - 1, qy + tolerance)) {
                    val row = y * w
                    for (x in max(0, qx - tolerance)..min(w - 1, qx + tolerance)) {
                        val v = pd[row + x]
                        if (v < lo) lo = v
                        if (v > hi) hi = v
                    }
                }
                if (lo > hi) continue
                val v = current.data[q]
                sum += max(0f, v - hi) + max(0f, lo - v)
            }
            return sum / n / meanD
        }

        /**
         * How clearly the LEDs of this mask are lit in the difference image [d] (all-on minus
         * all-off, taken now): the mean over the mask pixels (moved by [shift]) of the brightest
         * value within a pixel, relative to the mask's own brightness, counting pixels that got
         * clearly darker against it. About 1 for the same LEDs lit as when the mask was made,
         * however few of them are in view; about 0 for a dark strip or one playing its own
         * animation (which makes the difference positive and negative alike).
         */
        fun lit(d: GrayImage, shift: Shift): Float {
            val w = d.width
            val h = d.height
            var sum = 0f
            var n = 0
            for (p in pixels) {
                val x = (p % width + shift.dx).roundToInt()
                val y = (p / width + shift.dy).roundToInt()
                if (x < 0 || y < 0 || x >= w || y >= h) continue
                var hi = -Float.MAX_VALUE
                var lo = Float.MAX_VALUE
                for (yy in max(0, y - 1)..min(h - 1, y + 1)) for (xx in max(0, x - 1)..min(w - 1, x + 1)) {
                    val v = d.data[yy * w + xx]
                    if (v > hi) hi = v
                    if (v < lo) lo = v
                }
                sum += hi.coerceAtMost(meanD) + min(0f, lo)
                n++
            }
            return if (n < 4) 0f else sum / n / meanD
        }

        companion object {
            /** The LED pixels of an all-on minus all-off difference [d], null if it shows none. */
            fun of(d: GrayImage): LedMask? = fromDifference(d)

            /** Null if there is no clear difference between [on] and [off] (stale frame). */
            fun of(on: GrayImage, off: GrayImage): LedMask? {
                if (on.width != off.width || on.height != off.height) return null
                return fromDifference(on - off)
            }

            private fun fromDifference(d: GrayImage): LedMask? {
                val sigma = CalibrationDecoder.robustSigma(d.data)
                // the peak from the brightest few pixels, not a percentile: a handful of small
                // LEDs in view are far fewer than 0.1 % of the pixels
                val peak = largest(d.data, PEAK_PIXELS)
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
                return LedMask(d.width, idx, sum / count)
            }
        }
    }

    /**
     * Experimental: looks again for the LEDs [result] (decoded from [outcome]) missed, one at a
     * time ([SingleLedLook]) or with a short code of their own ([RefineMissing], see
     * [RefineConfig.mode]); the camera must still point where it did.
     */
    suspend fun refineMissing(outcome: CaptureOutcome.Completed, result: CalibrationResult, onProgress: (frame: Int, total: Int) -> Unit = { _, _ -> }): RefineOutcome =
        RefineMissing(output, source, config, clock, motion, motionConfig, ((timings.deviceSpreadMs ?: 0.0) * 1e6).toLong())
            .run(outcome, result, patterns.level, maxLatencyNanos, onProgress)

    fun decode(captures: Map<PatternStep, GrayImage>, createdAtMillis: Long = 0, hints: Map<PatternStep, Shift>? = null): CalibrationResult =
        CalibrationDecoder(output.ledCount, config).decode(captures, createdAtMillis, hints)

    /** Decodes a completed capture, using the shifts measured while capturing. */
    fun decode(outcome: CaptureOutcome.Completed, createdAtMillis: Long = 0): CalibrationResult =
        CalibrationDecoder(output.ledCount, config).decode(outcome.captures, createdAtMillis, outcome.shifts, outcome.colors.takeIf { it.isNotEmpty() })
            .also { r -> r.stats.colorMode?.let { timings.noteColorDecoding(it, outcome.captures.size, r.stats.colorMatrix, r.stats.colorMargins) } }

    /**
     * Colour patterns, after the last colour frame: how well the channels can be told apart on
     * the LED core pixels (frames aligned by their measured shifts). Null if a frame is missing
     * in colour (the camera delivered no colour).
     */
    private fun colorQuality(accepted: Array<Accepted?>, steps: List<PatternStep>): ColorBits.Info? {
        val gray = HashMap<PatternStep, GrayImage>()
        val colors = HashMap<PatternStep, ColorImage>()
        for ((i, st) in steps.withIndex()) {
            val a = accepted.getOrNull(i) ?: continue
            if (st != PatternStep.AllOn && st != PatternStep.AllOff && !st.isColor) continue
            val c = a.color ?: return null
            val s = a.shift?.takeIf { it.score >= config.minRegistrationScore && it.magnitude > 0.05f }
            gray[st] = if (s == null) a.image else a.image.shifted(s.dx, s.dy)
            colors[st] = if (s == null) c else c.shifted(s.dx, s.dy)
        }
        if (PatternStep.AllOn !in colors || PatternStep.AllOff !in colors) return null
        return try {
            ColorBits(patterns, config, gray, colors).info(config.minMargin)
        } catch (e: NoSuchElementException) {
            null
        }
    }

    /**
     * Colour patterns with a known matrix: how far the unmixed white of this capture's all-on /
     * all-off is from [CalibrationConfig.colorWhite] (largest channel difference); null if it
     * cannot be told (no colour, nothing lit, no reference white).
     */
    private fun whiteCheck(on: ColorImage?, off: ColorImage?, onGray: GrayImage, offGray: GrayImage): Float? {
        val ref = config.colorWhite ?: return null
        val m = config.colorMatrix ?: return null
        if (on == null || off == null) return null
        val d = (onGray - offGray).blurred(0.8f)
        val noise = CalibrationDecoder.robustSigma(d.data)
        val w = ColorBits.unmixedWhite(m.toFloatArray(), off, on, d, CalibrationDecoder.ledThreshold(d, noise)) ?: return null
        return ColorBits.whiteDifference(ref, w)
    }

    /** A change of the sequence: [dimmed] = lower LED level, all-on and all-off are taken again. */
    class Adaptation(val patterns: CalibrationPatterns, val dimmed: Boolean)

    companion object {
        /**
         * What to do after all-on and all-off showed [saturation] (fraction of clipped LED
         * pixels) at [current]: halve the LED level (down to [MIN_LEVEL]); at the lowest level
         * add the sparse refinement frames, and above [ROBUST_ABOVE_SATURATION] the inverse frames
         * as well. Null: keep the sequence.
         */
        fun adaptBrightness(current: CalibrationPatterns, saturation: Float, config: CalibrationConfig): Adaptation? {
            if (!config.adaptiveBrightness || saturation < DIM_ABOVE_SATURATION) return null
            val p = current
            if (p.level / 2 >= MIN_LEVEL) return Adaptation(p.with(level = p.level / 2), true)
            // colour patterns: clipped channels cannot be unmixed; take the grayscale bit frames too
            if (p.color && !p.grayFallback) return Adaptation(p.with(grayFallback = true), false)
            val refine = if (p.refineEvery >= 2) p.refineEvery else CalibrationPatterns.DEFAULT_REFINE_EVERY
            val inverse = p.inverse || saturation >= ROBUST_ABOVE_SATURATION
            if (refine == p.refineEvery && inverse == p.inverse) return null
            return Adaptation(p.with(refineEvery = refine, inverse = inverse), false)
        }

        const val STRIP_NOT_RESPONDING =
            "The LED strip stopped responding (Wi-Fi?). Check that it is powered and on the same network, then retry."
        const val STRIP_NOT_SEEN =
            "The camera does not see the LED strip respond, although it is connected. Check that the strip is in view and lit, then retry."
        private const val IMAGE_SPEED_MIN_SCORE = 0.4f
        /** With a gyroscope, image motion counts only from this NCC score on (and with texture). */
        private const val CONFIDENT_SCORE = 0.5f
        /** Spread (luma) of a downscaled frame from which it has background texture. */
        private const val MIN_TEXTURE = 2.5f
        /** A frame shows the new pattern if its LED pixels changed by this fraction of their brightness. */
        private const val CHANGED = 0.07f
        /** Colour frames: the next frame differs by this fraction of the change before: partial. */
        private const val PARTIAL_COLOR_FRACTION = 0.12f
        /** Two frames show the same LEDs if they differ by less than this (else one is partial). */
        private const val SAME = 0.04f
        /** Hand-held drift between two patterns' frames that must not look like a pattern change. */
        private const val CHANGE_TOLERANCE_PX = 1
        /** After the first changes: wait for a change at most 2x the slowest one so far plus this. */
        private const val UNCHANGED_MARGIN_NANOS = 100_000_000L
        /** Several devices, spread not measured yet: watch this long after the first change. */
        private const val SPREAD_PROBE_NANOS = 300_000_000L
        /** Several devices: wait this much longer than the largest spread measured. */
        private const val SPREAD_MARGIN_NANOS = 40_000_000L
        private const val MIN_UNCHANGED_WAIT_NANOS = 350_000_000L
        /** Bit frames in a row that may show no change before the strip counts as frozen. */
        private const val MAX_UNCHANGED_RUN = 2
        /** The LED peak brightness is the PEAK_PIXELS-th brightest pixel of a difference image. */
        private const val PEAK_PIXELS = 12

        /** The [k]-th largest value (k >= 1). */
        internal fun largest(values: FloatArray, k: Int): Float {
            val top = FloatArray(k) { -Float.MAX_VALUE }
            for (v in values) {
                if (v <= top[k - 1]) continue
                var i = k - 1
                while (i > 0 && top[i - 1] < v) {
                    top[i] = top[i - 1]
                    i--
                }
                top[i] = v
            }
            return top[k - 1]
        }

        /** Fraction of clipped LED pixels in all-on from which the LED level is halved. */
        const val DIM_ABOVE_SATURATION = 0.15f
        /** Still that clipped at [MIN_LEVEL]: add sparse frames; from this fraction on the inverse frames too. */
        const val ROBUST_ABOVE_SATURATION = 0.35f
        /** Lowest LED level the brightness adaptation goes to. */
        const val MIN_LEVEL = 32
        /** The probe's all-on minus all-off must light the capture's LED pixels at least this much (see [LedMask.lit]). */
        private const val PROBE_MIN_LIT = 0.5f
        /** The probe's registration is used from this NCC score on (else the last known shift). */
        private const val PROBE_REGISTER_SCORE = 0.2f
        private const val PROBE_SETTLE_MILLIS = 300L
        /** While the device is not live: re-send the current pattern this often. */
        private const val RESEND_MILLIS = 250L
        /** Longest wait for a single camera frame. */
        const val FRAME_TIMEOUT_MILLIS = 3_000L
        /** Gyro window starts this long before the exposure (sensor/camera clock jitter). */
        private const val EXPOSURE_MARGIN_NANOS = 20_000_000L
    }
}
