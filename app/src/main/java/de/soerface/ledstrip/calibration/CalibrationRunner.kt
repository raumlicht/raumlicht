package de.soerface.ledstrip.calibration

import de.soerface.ledstrip.wled.LedOutput
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** A camera frame, downscaled and upright, with the time it was taken ([System.nanoTime] base). */
class CameraFrame(val image: GrayImage, val timestampNanos: Long)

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
)

/**
 * Runs the capture: shows every pattern of [CalibrationPatterns] on [output], waits for it to be
 * visible ([CalibrationConfig.settleMillis], then the next camera frame taken after that) and
 * collects the frames. [decode] turns them into a [CalibrationResult].
 */
class CalibrationRunner(
    private val output: LedOutput,
    private val source: FrameSource,
    private val config: CalibrationConfig = CalibrationConfig(),
    private val clock: () -> Long = System::nanoTime,
) {
    val patterns = CalibrationPatterns(output.ledCount, config.ledLevel, config.refineEvery)
    val totalFrames: Int get() = patterns.steps.size

    suspend fun capture(onProgress: (CaptureProgress) -> Unit = {}): Map<PatternStep, GrayImage> {
        val result = LinkedHashMap<PatternStep, GrayImage>()
        var reference: GrayImage? = null
        var previous: GrayImage? = null
        var ledMask: LedMask? = null
        onProgress(CaptureProgress(0, totalFrames, null))
        patterns.steps.forEachIndexed { k, step ->
            val shownAt = clock()
            output.show(patterns.frame(step))
            delay(config.settleMillis)
            var frame = source.frameAfter(shownAt + config.settleMillis * 1_000_000)
            repeat(config.skipFrames) { frame = source.frameAfter(frame.timestampNanos + 1) }
            // If the frame still shows the previous pattern (WLED or the network were slow),
            // wait for further frames, up to settleExtensionMillis.
            val deadline = frame.timestampNanos + config.settleExtensionMillis * 1_000_000
            while (frame.timestampNanos < deadline) {
                val changed = when {
                    step == PatternStep.AllOff -> reference?.let { LedMask.of(it, frame.image) } != null
                    ledMask != null && previous != null -> ledMask!!.changed(previous!!, frame.image)
                    else -> true
                }
                if (changed) break
                frame = source.frameAfter(frame.timestampNanos + 1)
            }
            val image = frame.image
            result[step] = image
            if (step == PatternStep.AllOff) ledMask = reference?.let { LedMask.of(it, image) }
            previous = image
            val ref = reference
            val shift = if (ref == null) {
                reference = image
                Shift.ZERO
            } else if (ref.width == image.width && ref.height == image.height) {
                Registration.estimate(ref, image, max(2, (config.maxShiftFraction * max(image.width, image.height)).roundToInt()))
            } else {
                null
            }
            onProgress(CaptureProgress(k + 1, totalFrames, shift))
        }
        return result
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
                val idx = ArrayList<Int>()
                var sum = 0f
                for (p in d.data.indices) if (d.data[p] > t) {
                    idx += p
                    sum += d.data[p]
                }
                if (idx.size < 4) return null
                return LedMask(idx.toIntArray(), sum / idx.size)
            }
        }
    }

    fun decode(captures: Map<PatternStep, GrayImage>, createdAtMillis: Long = 0): CalibrationResult =
        CalibrationDecoder(output.ledCount, config).decode(captures, createdAtMillis)
}
