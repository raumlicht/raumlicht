package de.soerface.ledstrip.calibration

import de.soerface.ledstrip.wled.LedOutput
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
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
        onProgress(CaptureProgress(0, totalFrames, null))
        patterns.steps.forEachIndexed { k, step ->
            val shownAt = clock()
            output.show(patterns.frame(step))
            delay(config.settleMillis)
            var frame = source.frameAfter(shownAt + config.settleMillis * 1_000_000)
            repeat(config.skipFrames) { frame = source.frameAfter(frame.timestampNanos + 1) }
            val image = frame.image
            result[step] = image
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

    fun decode(captures: Map<PatternStep, GrayImage>, createdAtMillis: Long = 0): CalibrationResult =
        CalibrationDecoder(output.ledCount, config).decode(captures, createdAtMillis)
}
