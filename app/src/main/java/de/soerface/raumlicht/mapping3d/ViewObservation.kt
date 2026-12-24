package de.soerface.raumlicht.mapping3d

import de.soerface.raumlicht.calibration.CalibrationResult
import de.soerface.raumlicht.calibration.GrayImage
import kotlinx.serialization.Serializable
import kotlin.math.sqrt

/** One LED seen in one view: pixel position in the analysis image and the decoder's confidence. */
@Serializable
data class Detection(val index: Int, val x: Double, val y: Double, val confidence: Double = 1.0)

/**
 * Everything the reconstruction needs from one captured view.
 *
 * @param id caller-chosen id (e.g. a counter); reported back in updates and in [LedMap3D.views].
 * @param detections only LEDs the decoder actually found (never 2D-interpolated ones).
 * @param gravityCam unit vector pointing **down** (the direction gravity pulls), in camera
 *   coordinates (x right, y down, z forward of the upright analysis image). Null if unknown:
 *   the view is then only linked with a weak prior (see the design doc).
 * @param orientation rotation-vector quaternion of the camera (camera to world, see
 *   [cameraOrientation]); only used for guidance (angles between views), never for geometry.
 * @param reference the all-on frame, kept for display only.
 */
class ViewObservation(
    val id: Int,
    val intrinsics: CameraIntrinsics,
    val detections: List<Detection>,
    val gravityCam: Vec3?,
    val orientation: Quaternion? = null,
    val reference: GrayImage? = null,
) {
    val detectedIndices: Set<Int> by lazy { detections.mapTo(HashSet()) { it.index } }

    companion object {
        /**
         * Builds a view from a successful 2D calibration ([CalibrationResult.leds] are in the
         * pixel coordinates of the analysis image [intrinsics] describes). Estimated LEDs are
         * dropped.
         */
        fun fromCalibration(
            id: Int,
            result: CalibrationResult,
            intrinsics: CameraIntrinsics,
            gravityCam: Vec3?,
            orientation: Quaternion? = null,
        ): ViewObservation {
            require(result.reference.width == intrinsics.width && result.reference.height == intrinsics.height) {
                "intrinsics are for ${intrinsics.width}x${intrinsics.height}, image is ${result.reference.width}x${result.reference.height}"
            }
            val detections = result.leds.filter { !it.estimated }.map { Detection(it.index, it.x.toDouble(), it.y.toDouble(), it.confidence.toDouble()) }
            return ViewObservation(id, intrinsics, detections, gravityCam?.normalized(), orientation, result.reference)
        }

        /**
         * Gravity (down) in camera coordinates from an averaged accelerometer reading
         * ([ax], [ay], [az] in Android device coordinates: x right, y up, z out of the screen in
         * the natural orientation; at rest it reads +g "up"), for the back camera, with the
         * analysis image upright for a display rotated by [displayRotationDegrees]
         * (Surface.ROTATION_* in degrees: 0 for a portrait phone).
         */
        fun gravityFromAccelerometer(ax: Float, ay: Float, az: Float, displayRotationDegrees: Int = 0): Vec3? {
            val n = sqrt(ax * ax + ay * ay + az * az)
            if (n < 1e-3f) return null
            // device axes as seen on the (possibly rotated) display: x right, y up
            val (dx, dy) = when (((displayRotationDegrees % 360) + 360) % 360) {
                0 -> ax to ay
                90 -> -ay to ax
                180 -> -ax to -ay
                270 -> ay to -ax
                else -> throw IllegalArgumentException("rotation $displayRotationDegrees")
            }
            // camera: x = display right, y = display down, z = out of the back = -device z.
            // down = -reading.
            return Vec3(-dx.toDouble(), dy.toDouble(), az.toDouble()) / n.toDouble()
        }

        /**
         * Camera-to-world rotation of the back camera from a rotation vector quaternion
         * (`SensorManager.getQuaternionFromVector`: device to East-North-Up world), with the
         * analysis image upright for display rotation [displayRotationDegrees]. World: x east,
         * y north, z up.
         */
        fun cameraOrientation(deviceToWorld: Quaternion, displayRotationDegrees: Int = 0): Mat3 {
            val r = deviceToWorld.toMatrix()
            val cos = when (((displayRotationDegrees % 360) + 360) % 360) { 0 -> 1.0; 180 -> -1.0; else -> 0.0 }
            val sin = when (((displayRotationDegrees % 360) + 360) % 360) { 90 -> 1.0; 270 -> -1.0; else -> 0.0 }
            // display x/y in device coordinates
            val displayX = Vec3(cos, -sin, 0.0)
            val displayY = Vec3(sin, cos, 0.0)
            // camera axes in device coordinates: x = display right, y = display down, z = -device z
            val camToDevice = Mat3.fromCols(displayX, -displayY, Vec3(0.0, 0.0, -1.0))
            return r * camToDevice
        }

        /** Angle in degrees between the viewing directions of two camera-to-world orientations. */
        fun viewAngleDegrees(a: Mat3, b: Mat3): Double = Math.toDegrees(Vec3.angle(a.col(2), b.col(2)))
    }
}
