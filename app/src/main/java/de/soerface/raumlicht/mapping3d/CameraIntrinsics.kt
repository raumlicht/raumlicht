package de.soerface.raumlicht.mapping3d

import kotlinx.serialization.Serializable
import kotlin.math.max

/**
 * Pinhole camera with radial and tangential distortion (the model of Camera2's
 * `LENS_DISTORTION`, which is OpenCV's), in **analysis image pixels**: the upright, downscaled
 * frames the calibration decodes. Pixel coordinates use the decoder's convention: the centre of
 * pixel (0, 0) is at (0, 0) (see `DetectedLed`).
 *
 * Camera frame: x right, y down, z forward (into the scene).
 * Projection of a normalized point (x, y) = (X/Z, Y/Z):
 *   r² = x² + y²,  radial = 1 + k1 r² + k2 r⁴ + k3 r⁶
 *   xd = x radial + 2 p1 x y + p2 (r² + 2 x²),  yd = y radial + p1 (r² + 2 y²) + 2 p2 x y
 *   u = fx xd + cx,  v = fy yd + cy
 * Skew is ignored (it is 0 on phone cameras).
 */
@Serializable
data class CameraIntrinsics(
    val width: Int,
    val height: Int,
    val fx: Double,
    val fy: Double,
    val cx: Double,
    val cy: Double,
    val k1: Double = 0.0,
    val k2: Double = 0.0,
    val k3: Double = 0.0,
    val p1: Double = 0.0,
    val p2: Double = 0.0,
) {
    val hasDistortion: Boolean get() = k1 != 0.0 || k2 != 0.0 || k3 != 0.0 || p1 != 0.0 || p2 != 0.0

    /** The same camera with both focal lengths multiplied by [scale]. */
    fun scaled(scale: Double) = copy(fx = fx * scale, fy = fy * scale)

    /** Normalized, undistorted (x, y) to distorted normalized coordinates. */
    fun distort(x: Double, y: Double): Pair<Double, Double> {
        if (!hasDistortion) return x to y
        val r2 = x * x + y * y
        val radial = 1 + r2 * (k1 + r2 * (k2 + r2 * k3))
        return (x * radial + 2 * p1 * x * y + p2 * (r2 + 2 * x * x)) to (y * radial + p1 * (r2 + 2 * y * y) + 2 * p2 * x * y)
    }

    /** Pixel of the camera-frame point [p] (null if it is behind the camera). */
    fun project(p: Vec3): Pair<Double, Double>? {
        if (p.z <= 1e-9) return null
        val (xd, yd) = distort(p.x / p.z, p.y / p.z)
        return (fx * xd + cx) to (fy * yd + cy)
    }

    /** The normalized, undistorted image point (x, y) of pixel ([u], [v]), i.e. the ray (x, y, 1). */
    fun undistort(u: Double, v: Double): Pair<Double, Double> {
        val xd = (u - cx) / fx
        val yd = (v - cy) / fy
        if (!hasDistortion) return xd to yd
        // Newton iterations on distort(x, y) = (xd, yd), with a numeric Jacobian
        var x = xd
        var y = yd
        repeat(20) {
            val (fxv, fyv) = distort(x, y)
            val ex = fxv - xd
            val ey = fyv - yd
            if (ex * ex + ey * ey < 1e-24) return x to y
            val h = 1e-7
            val (ax, ay) = distort(x + h, y)
            val (bx, by) = distort(x, y + h)
            val j00 = (ax - fxv) / h
            val j10 = (ay - fyv) / h
            val j01 = (bx - fxv) / h
            val j11 = (by - fyv) / h
            val det = j00 * j11 - j01 * j10
            if (det == 0.0) return x to y
            x -= (j11 * ex - j01 * ey) / det
            y -= (-j10 * ex + j00 * ey) / det
        }
        return x to y
    }

    /** Unit ray in camera coordinates through pixel ([u], [v]). */
    fun ray(u: Double, v: Double): Vec3 {
        val (x, y) = undistort(u, v)
        return Vec3(x, y, 1.0).normalized()
    }

    companion object {
        /**
         * Maps Camera2 calibration values into analysis-image intrinsics, following exactly what
         * CameraCapture does to a frame: the output stream (the [cropRegion], centre-cropped to
         * the stream's aspect ratio, scaled to [streamWidth] x [streamHeight]), downscaled by the
         * integer factor ceil(max side / [maxSide]) (the remainder at the right and bottom is
         * dropped) and rotated clockwise by [rotationDegrees] (ImageProxy's rotation).
         *
         * @param calibration `LENS_INTRINSIC_CALIBRATION` [fx, fy, cx, cy, s] in coordinates of the
         *   pre-correction active array (API 28+), pixel centres at integers; s is ignored.
         * @param distortion `LENS_DISTORTION` [k1, k2, k3, p1, p2] or null.
         * @param preCorrectionArray `SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE` (pixel array coordinates).
         * @param activeArray `SENSOR_INFO_ACTIVE_ARRAY_SIZE` (pixel array coordinates).
         * @param cropRegion `SCALER_CROP_REGION` relative to the active array; null = the whole
         *   active array (zoom 1x).
         * @param distortionCorrected true if `DISTORTION_CORRECTION_MODE` is not OFF: the frames
         *   are already undistorted, so the distortion coefficients are dropped.
         * @param streamWidth width of the analysis ImageProxy as delivered (sensor orientation).
         */
        fun fromCamera2(
            calibration: FloatArray,
            distortion: FloatArray?,
            preCorrectionArray: SensorRect,
            activeArray: SensorRect,
            streamWidth: Int,
            streamHeight: Int,
            rotationDegrees: Int,
            maxSide: Int = 640,
            cropRegion: SensorRect? = null,
            distortionCorrected: Boolean = false,
        ): CameraIntrinsics {
            require(calibration.size >= 4) { "LENS_INTRINSIC_CALIBRATION needs 5 values" }
            // continuous coordinates with the pixel edge at 0, relative to the active array
            val ox = (activeArray.left - preCorrectionArray.left).toDouble()
            val oy = (activeArray.top - preCorrectionArray.top).toDouble()
            var fx = calibration[0].toDouble()
            var fy = calibration[1].toDouble()
            var cx = calibration[2] + 0.5 - ox
            var cy = calibration[3] + 0.5 - oy
            val d = if (distortion == null || distortionCorrected) DoubleArray(5) else DoubleArray(5) { distortion.getOrElse(it) { 0f }.toDouble() }

            // crop region, centre-cropped to the stream's aspect ratio
            val crop = cropRegion ?: SensorRect(0, 0, activeArray.width, activeArray.height)
            var cl = crop.left.toDouble()
            var ct = crop.top.toDouble()
            var cw = crop.width.toDouble()
            var ch = crop.height.toDouble()
            val streamAspect = streamWidth.toDouble() / streamHeight
            if (cw / ch > streamAspect) {
                val w = ch * streamAspect
                cl += (cw - w) / 2
                cw = w
            } else {
                val h = cw / streamAspect
                ct += (ch - h) / 2
                ch = h
            }
            val scale = streamWidth / cw
            // the integer downscale of GrayImage.fromLumaPlane
            val factor = max(1, (max(streamWidth, streamHeight) + maxSide - 1) / maxSide)
            val s = scale / factor
            fx *= s
            fy *= s
            cx = (cx - cl) * s
            cy = (cy - ct) * s
            val w = streamWidth / factor
            val h = streamHeight / factor
            val base = CameraIntrinsics(w, h, fx, fy, cx, cy, d[0], d[1], d[2], d[3], d[4])
            return base.rotatedEdgeBased(rotationDegrees).let { it.copy(cx = it.cx - 0.5, cy = it.cy - 0.5) }
        }

        /**
         * Fallback without `LENS_INTRINSIC_CALIBRATION`: focal length from `LENS_INFO_AVAILABLE_FOCAL_LENGTHS`
         * and `SENSOR_INFO_PHYSICAL_SIZE` (which covers [pixelArrayWidth] x [pixelArrayHeight],
         * `SENSOR_INFO_PIXEL_ARRAY_SIZE`), principal point at the centre of the active array, no distortion.
         */
        fun fromFocalLength(
            focalLengthMm: Float,
            sensorWidthMm: Float,
            sensorHeightMm: Float,
            pixelArrayWidth: Int,
            pixelArrayHeight: Int,
            activeArray: SensorRect,
            streamWidth: Int,
            streamHeight: Int,
            rotationDegrees: Int,
            maxSide: Int = 640,
            cropRegion: SensorRect? = null,
        ): CameraIntrinsics {
            val fx = focalLengthMm / sensorWidthMm * pixelArrayWidth
            val fy = focalLengthMm / sensorHeightMm * pixelArrayHeight
            val calibration = floatArrayOf(fx, fy, activeArray.width / 2f - 0.5f, activeArray.height / 2f - 0.5f, 0f)
            return fromCamera2(calibration, null, activeArray, activeArray, streamWidth, streamHeight, rotationDegrees, maxSide, cropRegion)
        }
    }

    /**
     * The intrinsics of this image rotated clockwise by [degrees] (as GrayImage.rotated), in
     * continuous coordinates with pixel edges at integers. The camera frame turns with the image,
     * which also permutes the tangential distortion coefficients.
     */
    private fun rotatedEdgeBased(degrees: Int): CameraIntrinsics = when (((degrees % 360) + 360) % 360) {
        0 -> this
        // x' = h - y, y' = x; normalized: x'n = -yn, y'n = xn
        90 -> CameraIntrinsics(height, width, fy, fx, height - cy, cx, k1, k2, k3, p2, -p1)
        180 -> CameraIntrinsics(width, height, fx, fy, width - cx, height - cy, k1, k2, k3, -p1, -p2)
        // x' = y, y' = w - x; normalized: x'n = yn, y'n = -xn
        270 -> CameraIntrinsics(height, width, fy, fx, cy, width - cx, k1, k2, k3, -p2, p1)
        else -> throw IllegalArgumentException("rotation $degrees")
    }
}

/** A sensor rectangle (android.graphics.Rect without the Android dependency): right/bottom exclusive. */
@Serializable
data class SensorRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}
