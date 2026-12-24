package de.soerface.raumlicht.ui.calibration

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.common.util.concurrent.ListenableFuture
import de.soerface.raumlicht.calibration.CameraFrame
import de.soerface.raumlicht.calibration.ColorImage
import de.soerface.raumlicht.calibration.GrayImage
import de.soerface.raumlicht.calibration.StabilityMeter
import de.soerface.raumlicht.calibration.StreamFrameSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.atan
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The real camera for calibration (CameraX): a [Preview] for the screen and an [ImageAnalysis]
 * whose luma plane is downscaled into [GrayImage]s and pushed into [source]. The analysis and the
 * preview both use 4:3, so the preview (FIT_CENTER) shows exactly what is analysed.
 *
 * Exposure: during framing, exposure compensation is turned down so the LEDs don't bloom; for the
 * capture, focus, exposure and white balance are locked (best effort, via Camera2 interop).
 */
class CameraCapture(
    private val context: Context,
    private val maxSide: Int = 640,
    /** Where the frames go (the 3D walk passes its own, which outlives this camera). */
    val source: StreamFrameSource = StreamFrameSource(),
) {
    private val stabilityMeter = StabilityMeter()
    private val _imageSpeed = MutableStateFlow(0f)
    /** Smoothed image-based camera speed in px/s (stability indicator without motion sensor). */
    val imageSpeed: StateFlow<Float> = _imageSpeed.asStateFlow()

    /** Field of view along the longer image side, from the bound camera's lens and sensor. */
    var fieldOfViewDegrees: Float? = null
        private set

    /**
     * Experimental colour patterns: convert the chroma planes too (YUV to RGB at the analysis
     * resolution) and deliver colour frames. Set it before [lock], which then also lowers the
     * exposure a little more (saturated channels cannot be unmixed).
     */
    @Volatile var colorFrames: Boolean = false

    /** CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE of the bound camera (null: unknown). */
    @Volatile private var timestampSource: Int? = null
    private val stats = FrameStats()

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private var camera: Camera? = null
    private var provider: ProcessCameraProvider? = null

    /** Size (as delivered, before rotation) and rotation of the last analysis frame; null before the first. */
    @Volatile var streamInfo: StreamInfo? = null
        private set

    data class StreamInfo(val width: Int, val height: Int, val rotationDegrees: Int)

    /** The bound camera (for Camera2 characteristics), or null. */
    val boundCamera: Camera? get() = camera

    /**
     * Binds preview and analysis to [owner]. [configure] can add Camera2 options to both use
     * cases before they are built (the 3D walk turns distortion correction off).
     */
    suspend fun bind(
        owner: LifecycleOwner,
        preview: Preview.SurfaceProvider,
        configure: ((ImageAnalysis.Builder, Preview.Builder) -> Unit)? = null,
    ) {
        val p = ProcessCameraProvider.getInstance(context).awaitQuietly() ?: throw IllegalStateException("no camera provider")
        provider = p
        val selector4x3 = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()
        val previewBuilder = Preview.Builder().setResolutionSelector(selector4x3)
        val analysisBuilder = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                    )
                    .build(),
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        configure?.invoke(analysisBuilder, previewBuilder)
        val previewUse = previewBuilder.build()
        previewUse.surfaceProvider = preview
        val analysis = analysisBuilder.build()
        analysis.setAnalyzer(executor) { image ->
            try {
                val arrived = System.nanoTime()
                val exposure = exposureTime(image.imageInfo.timestamp, arrived)
                val plane = image.planes[0]
                streamInfo.let { info ->
                    if (info == null || info.width != image.width || info.height != image.height || info.rotationDegrees != image.imageInfo.rotationDegrees) {
                        streamInfo = StreamInfo(image.width, image.height, image.imageInfo.rotationDegrees)
                    }
                }
                val planes = image.planes
                val (gray, color) = if (colorFrames && planes.size >= 3) {
                    ColorImage.fromYuv(
                        plane.buffer, planes[1].buffer, planes[2].buffer, image.width, image.height,
                        plane.rowStride, plane.pixelStride, planes[1].rowStride, planes[1].pixelStride,
                        image.imageInfo.rotationDegrees, maxSide,
                    )
                } else {
                    GrayImage.fromLumaPlane(
                        plane.buffer, image.width, image.height, plane.rowStride, plane.pixelStride,
                        image.imageInfo.rotationDegrees, maxSide,
                    ) to null
                }
                source.push(CameraFrame(gray, arrived, exposure, color))
                _imageSpeed.value = stabilityMeter.feed(gray, arrived)
                stats.add(arrived, exposure, System.nanoTime())
            } catch (e: Exception) {
                Log.w(TAG, "frame conversion failed", e)
            } finally {
                image.close()
            }
        }
        p.unbindAll()
        stabilityMeter.reset()
        val cam = p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, previewUse, analysis)
        camera = cam
        fieldOfViewDegrees = fieldOfView(cam)
        timestampSource = timestampSource(cam)
        lowerExposure()
    }

    @SuppressLint("UnsafeOptInUsageError")
    @OptIn(ExperimentalCamera2Interop::class)
    private fun fieldOfView(cam: Camera): Float? = try {
        val info = Camera2CameraInfo.from(cam.cameraInfo)
        val focal = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        val size = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        if (focal == null || size == null || focal <= 0f) null
        else Math.toDegrees(2.0 * atan(max(size.width, size.height) / 2.0 / focal)).toFloat().takeIf { it in 20f..140f }
    } catch (e: Exception) {
        Log.w(TAG, "no field of view", e)
        null
    }

    @SuppressLint("UnsafeOptInUsageError")
    @OptIn(ExperimentalCamera2Interop::class)
    private fun timestampSource(cam: Camera): Int? = try {
        Camera2CameraInfo.from(cam.cameraInfo).getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
    } catch (e: Exception) {
        null
    }

    /**
     * The start of the frame's exposure on the [System.nanoTime] base, from the sensor timestamp:
     * REALTIME timestamps are on the elapsedRealtimeNanos base (like the motion sensors); UNKNOWN
     * ones are usually CLOCK_MONOTONIC, i.e. System.nanoTime. Null if the result is not plausible
     * (not within 1 s before the frame arrived): then only the arrival time is used.
     */
    private fun exposureTime(sensorTimestamp: Long, arrived: Long): Long? {
        if (sensorTimestamp <= 0L) return null
        val t = if (timestampSource == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME) {
            sensorTimestamp + (System.nanoTime() - SystemClock.elapsedRealtimeNanos())
        } else {
            sensorTimestamp
        }
        return t.takeIf { arrived - it in 0L..1_000_000_000L }
    }

    fun resetDiagnostics() = stats.reset()

    /** Camera lines for the calibration details. */
    fun diagnostics(): String {
        val source = when (timestampSource) {
            CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME -> "REALTIME"
            CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN -> "UNKNOWN"
            null -> "?"
            else -> timestampSource.toString()
        }
        return "Camera: timestamps $source, " + stats.summary()
    }

    /** Frame interval, pipeline lag (exposure to arrival) and conversion time, for diagnostics. */
    private class FrameStats {
        private var frames = 0
        private var lastArrived = 0L
        private var intervalSum = 0.0
        private var intervalMax = 0.0
        private var lagCount = 0
        private var lagSum = 0.0
        private var lagMax = 0.0
        private var convertSum = 0.0

        @Synchronized
        fun add(arrived: Long, exposure: Long?, converted: Long) {
            if (frames > 0) {
                val d = (arrived - lastArrived) / 1e6
                intervalSum += d
                intervalMax = max(intervalMax, d)
            }
            frames++
            lastArrived = arrived
            convertSum += (converted - arrived) / 1e6
            if (exposure != null) {
                val lag = (arrived - exposure) / 1e6
                lagCount++
                lagSum += lag
                lagMax = max(lagMax, lag)
            }
        }

        @Synchronized
        fun reset() {
            frames = 0
            intervalSum = 0.0
            intervalMax = 0.0
            lagCount = 0
            lagSum = 0.0
            lagMax = 0.0
            convertSum = 0.0
        }

        @Synchronized
        fun summary(): String {
            if (frames < 2) return "no frames"
            val lag = if (lagCount == 0) "lag n/a (timestamps not usable)"
            else "lag avg %.0f max %.0f ms (%d/%d frames)".format(lagSum / lagCount, lagMax, lagCount, frames)
            return "frame interval avg %.0f max %.0f ms, %s, analysis avg %.0f ms".format(
                intervalSum / (frames - 1), intervalMax, lag, convertSum / frames,
            )
        }
    }

    /** Stops preview and analysis (the capture is done); [bind] starts them again. */
    fun unbind() {
        provider?.unbindAll()
        camera = null
    }

    /** About -1.5 EV, so the LEDs are not blown out (-2 EV for colour patterns). */
    private fun lowerExposure(ev: Float = -1.5f) {
        val cam = camera ?: return
        val state = cam.cameraInfo.exposureState
        if (!state.isExposureCompensationSupported) return
        val step = state.exposureCompensationStep.toFloat()
        if (step <= 0f) return
        val index = (ev / step).roundToInt().coerceIn(state.exposureCompensationRange.lower, state.exposureCompensationRange.upper)
        cam.cameraControl.setExposureCompensationIndex(index)
    }

    /** Locks focus (on the center), exposure and white balance for the capture. Best effort. */
    @SuppressLint("UnsafeOptInUsageError")
    @OptIn(ExperimentalCamera2Interop::class)
    suspend fun lock() {
        val cam = camera ?: return
        if (colorFrames) {
            lowerExposure(-2f)
            // let the exposure settle at the lower value before it is locked
            kotlinx.coroutines.delay(300)
        }
        try {
            val point = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.5f, 0.5f)
            val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF)
                .disableAutoCancel()
                .build()
            withTimeoutOrNull(2_000) { cam.cameraControl.startFocusAndMetering(action).awaitQuietly() }
        } catch (e: Exception) {
            Log.w(TAG, "focus lock failed", e)
        }
        try {
            Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(
                CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
                    .build(),
            ).awaitQuietly()
        } catch (e: Exception) {
            Log.w(TAG, "AE/AWB lock failed", e)
        }
    }

    @SuppressLint("UnsafeOptInUsageError")
    @OptIn(ExperimentalCamera2Interop::class)
    fun unlock() {
        val cam = camera ?: return
        try {
            cam.cameraControl.cancelFocusAndMetering()
            Camera2CameraControl.from(cam.cameraControl).clearCaptureRequestOptions()
            lowerExposure()
        } catch (e: Exception) {
            Log.w(TAG, "unlock failed", e)
        }
    }

    fun close() {
        provider?.unbindAll()
        camera = null
        executor.shutdown()
    }

    private suspend fun <T> ListenableFuture<T>.awaitQuietly(): T? = suspendCancellableCoroutine { cont ->
        addListener({
            cont.resume(runCatching { get() }.getOrNull())
        }, ContextCompat.getMainExecutor(context))
    }

    private companion object {
        const val TAG = "CameraCapture"
    }
}
