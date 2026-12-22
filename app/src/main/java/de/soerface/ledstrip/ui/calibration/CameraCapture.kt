package de.soerface.ledstrip.ui.calibration

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CaptureRequest
import android.util.Log
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraControl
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
import de.soerface.ledstrip.calibration.CameraFrame
import de.soerface.ledstrip.calibration.GrayImage
import de.soerface.ledstrip.calibration.StabilityMeter
import de.soerface.ledstrip.calibration.StreamFrameSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * The real camera for calibration (CameraX): a [Preview] for the screen and an [ImageAnalysis]
 * whose luma plane is downscaled into [GrayImage]s and pushed into [source]. The analysis and the
 * preview both use 4:3, so the preview (FIT_CENTER) shows exactly what is analysed.
 *
 * Exposure: during framing, exposure compensation is turned down so the LEDs don't bloom; for the
 * capture, focus, exposure and white balance are locked (best effort, via Camera2 interop).
 */
class CameraCapture(private val context: Context, private val maxSide: Int = 640) {
    val source = StreamFrameSource()
    private val stabilityMeter = StabilityMeter()
    private val _motion = MutableStateFlow(0f)
    /** Smoothed frame-to-frame motion in pixels (for the stability indicator). */
    val motion: StateFlow<Float> = _motion.asStateFlow()

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private var camera: Camera? = null
    private var provider: ProcessCameraProvider? = null

    suspend fun bind(owner: LifecycleOwner, preview: Preview.SurfaceProvider) {
        val p = ProcessCameraProvider.getInstance(context).awaitQuietly() ?: throw IllegalStateException("no camera provider")
        provider = p
        val selector4x3 = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()
        val previewUse = Preview.Builder().setResolutionSelector(selector4x3).build()
        previewUse.surfaceProvider = preview
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                    )
                    .build(),
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        analysis.setAnalyzer(executor) { image ->
            try {
                val arrived = System.nanoTime()
                val plane = image.planes[0]
                val gray = GrayImage.fromLumaPlane(
                    plane.buffer, image.width, image.height, plane.rowStride, plane.pixelStride,
                    image.imageInfo.rotationDegrees, maxSide,
                )
                source.push(CameraFrame(gray, arrived))
                _motion.value = stabilityMeter.feed(gray)
            } catch (e: Exception) {
                Log.w(TAG, "frame conversion failed", e)
            } finally {
                image.close()
            }
        }
        p.unbindAll()
        camera = p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, previewUse, analysis)
        lowerExposure()
    }

    /** About -1.5 EV, so the LEDs are not blown out. */
    private fun lowerExposure() {
        val cam = camera ?: return
        val state = cam.cameraInfo.exposureState
        if (!state.isExposureCompensationSupported) return
        val step = state.exposureCompensationStep.toFloat()
        if (step <= 0f) return
        val index = (-1.5f / step).roundToInt().coerceIn(state.exposureCompensationRange.lower, state.exposureCompensationRange.upper)
        cam.cameraControl.setExposureCompensationIndex(index)
    }

    /** Locks focus (on the center), exposure and white balance for the capture. Best effort. */
    @SuppressLint("UnsafeOptInUsageError")
    @OptIn(ExperimentalCamera2Interop::class)
    suspend fun lock() {
        val cam = camera ?: return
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
