package de.soerface.raumlicht.ui.calibration3d

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import de.soerface.raumlicht.calibration.GrayImage
import de.soerface.raumlicht.mapping3d.CameraIntrinsics
import de.soerface.raumlicht.mapping3d.SensorRect
import de.soerface.raumlicht.ui.calibration.CameraCapture
import kotlin.math.max
import kotlin.math.tan

/**
 * Camera2 details for the 3D walk on top of [CameraCapture]:
 * - turns lens distortion correction OFF where the camera allows it ([configure]), so the frames
 *   match the raw lens model of `LENS_DISTORTION`;
 * - watches the capture results for the crop region and distortion mode really applied;
 * - computes the [CameraIntrinsics] of an analysis frame from `LENS_INTRINSIC_CALIBRATION` and
 *   `LENS_DISTORTION` through crop, scale and rotation ([intrinsics]).
 */
@OptIn(ExperimentalCamera2Interop::class)
class Camera3D(private val context: Context, private val capture: CameraCapture, private val maxSide: Int = 640) {
    @Volatile private var cropRegion: SensorRect? = null
    @Volatile private var distortionMode: Int? = null
    /** OFF was requested for this session. */
    private var requestedOff = false
    /** Camera supports distortion correction (some mode other than OFF). */
    private var correctionAvailable = false

    private val callback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            result.get(CaptureResult.SCALER_CROP_REGION)?.let { r ->
                val c = cropRegion
                if (c == null || c.left != r.left || c.top != r.top || c.right != r.right || c.bottom != r.bottom) {
                    cropRegion = SensorRect(r.left, r.top, r.right, r.bottom)
                }
            }
            if (Build.VERSION.SDK_INT >= 28) result.get(CaptureResult.DISTORTION_CORRECTION_MODE)?.let { distortionMode = it }
        }
    }

    /** For [CameraCapture.bind]: distortion correction off (if supported) and the result callback. */
    fun configure(analysis: ImageAnalysis.Builder, preview: Preview.Builder) {
        val modes = if (Build.VERSION.SDK_INT >= 28) backCharacteristics()?.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES) else null
        correctionAvailable = modes?.any { it != CameraMetadata.DISTORTION_CORRECTION_MODE_OFF } == true
        requestedOff = Build.VERSION.SDK_INT >= 28 && modes?.contains(CameraMetadata.DISTORTION_CORRECTION_MODE_OFF) == true && correctionAvailable
        val a = Camera2Interop.Extender(analysis)
        a.setSessionCaptureCallback(callback)
        if (requestedOff && Build.VERSION.SDK_INT >= 28) {
            a.setCaptureRequestOption(CaptureRequest.DISTORTION_CORRECTION_MODE, CameraMetadata.DISTORTION_CORRECTION_MODE_OFF)
            Camera2Interop.Extender(preview).setCaptureRequestOption(CaptureRequest.DISTORTION_CORRECTION_MODE, CameraMetadata.DISTORTION_CORRECTION_MODE_OFF)
        }
    }

    /** The characteristics of the first back camera (what CameraX's default back camera is), before binding. */
    private fun backCharacteristics(): CameraCharacteristics? = try {
        val m = context.getSystemService(CameraManager::class.java)
        m.cameraIdList.asSequence().map { m.getCameraCharacteristics(it) }
            .firstOrNull { it.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
    } catch (e: Exception) {
        null
    }

    @SuppressLint("UnsafeOptInUsageError")
    private fun <T> characteristic(key: CameraCharacteristics.Key<T>): T? = try {
        capture.boundCamera?.let { Camera2CameraInfo.from(it.cameraInfo).getCameraCharacteristic(key) }
    } catch (e: Exception) {
        null
    }

    /** Whether the frames are distortion-corrected by the camera (as the results report, else as requested). */
    private val corrected: Boolean
        get() = when (val m = distortionMode) {
            null -> correctionAvailable && !requestedOff
            else -> m != CameraMetadata.DISTORTION_CORRECTION_MODE_OFF
        }

    /**
     * Display rotation (degrees) the analysis frames are upright for: CameraX rotates them by
     * `rotationDegrees` = sensor orientation − display rotation (back camera).
     */
    fun displayRotationDegrees(): Int {
        val info = capture.streamInfo ?: return 0
        val sensor = characteristic(CameraCharacteristics.SENSOR_ORIENTATION) ?: return 0
        return ((sensor - info.rotationDegrees) % 360 + 360) % 360
    }

    /** How the intrinsics were obtained (details readout). */
    @Volatile var source: String = "?"
        private set

    /** Intrinsics of [image] (an analysis frame as the capture delivered it). */
    fun intrinsics(image: GrayImage): CameraIntrinsics {
        val k = try {
            fromCharacteristics()
        } catch (e: Exception) {
            Log.w(TAG, "intrinsics failed", e)
            null
        } ?: fallback(image).also { source = "fallback 70° field of view" }
        return if (k.width == image.width && k.height == image.height) k else k.resizedTo(image.width, image.height)
    }

    private fun fromCharacteristics(): CameraIntrinsics? {
        val info = capture.streamInfo ?: return null
        val active = characteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let { SensorRect(it.left, it.top, it.right, it.bottom) } ?: return null
        val crop = cropRegion
        if (Build.VERSION.SDK_INT >= 28) {
            val calibration = characteristic(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
            val pre = characteristic(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)?.let { SensorRect(it.left, it.top, it.right, it.bottom) } ?: active
            if (calibration != null && calibration.size >= 4 && calibration[0] > 0f && calibration[1] > 0f) {
                val distortion = characteristic(CameraCharacteristics.LENS_DISTORTION)
                val c = corrected
                source = "LENS_INTRINSIC_CALIBRATION" + (if (distortion != null && !c) " + LENS_DISTORTION" else "") +
                    (if (c) ", distortion corrected by the camera" else if (requestedOff) ", correction off" else "") +
                    (crop?.let { ", crop ${it.width}x${it.height}" } ?: "")
                return CameraIntrinsics.fromCamera2(
                    calibration, distortion, pre, active, info.width, info.height, info.rotationDegrees, maxSide, crop, distortionCorrected = c,
                )
            }
        }
        val focal = characteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
        val size = characteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val pixels = characteristic(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE) ?: return null
        if (focal <= 0f || size.width <= 0f) return null
        source = "focal length and sensor size (no lens calibration)"
        return CameraIntrinsics.fromFocalLength(focal, size.width, size.height, pixels.width, pixels.height, active, info.width, info.height, info.rotationDegrees, maxSide, crop)
    }

    private fun fallback(image: GrayImage): CameraIntrinsics {
        val f = max(image.width, image.height) / 2.0 / tan(Math.toRadians(35.0))
        return CameraIntrinsics(image.width, image.height, f, f, (image.width - 1) / 2.0, (image.height - 1) / 2.0)
    }

    fun diagnostics(): String = "Intrinsics: $source"

    private companion object {
        const val TAG = "Camera3D"
    }
}

/** The same camera for an image of [w] x [h] (pixel centres at integers). */
fun CameraIntrinsics.resizedTo(w: Int, h: Int): CameraIntrinsics {
    val sx = w.toDouble() / width
    val sy = h.toDouble() / height
    return copy(width = w, height = h, fx = fx * sx, fy = fy * sy, cx = (cx + 0.5) * sx - 0.5, cy = (cy + 0.5) * sy - 0.5)
}
