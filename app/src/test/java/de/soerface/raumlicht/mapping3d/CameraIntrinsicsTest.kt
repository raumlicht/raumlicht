package de.soerface.raumlicht.mapping3d

import de.soerface.raumlicht.calibration.GrayImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.exp
import kotlin.math.floor

class CameraIntrinsicsTest {
    // A 12 MP sensor: pixel array 4048x3040, pre-correction array inset by 8, active array inset by 16.
    private val preCorrection = SensorRect(8, 8, 4040, 3032)
    private val active = SensorRect(16, 16, 4032, 3024)
    // in pre-correction coordinates, pixel centres at integers; principal point a bit off-centre
    private val calibration = floatArrayOf(3100f, 3090f, 2031.5f, 1498.0f, 0f)
    private val distortion = floatArrayOf(0.08f, -0.05f, 0.01f, 0.0015f, -0.002f)

    /** Projects a sensor-frame camera point with the original Camera2 model into active-array continuous coordinates (edge at 0). */
    private fun sensorPixel(p: Vec3): Pair<Double, Double> {
        val k = CameraIntrinsics(0, 0, 3100.0, 3090.0, 2031.5, 1498.0, 0.08, -0.05, 0.01, 0.0015, -0.002)
        val (u, v) = k.project(p)!!
        val ox = active.left - preCorrection.left
        val oy = active.top - preCorrection.top
        return (u + 0.5 - ox) to (v + 0.5 - oy)
    }

    /**
     * Renders a small blob at sensor position (u, v) into a stream buffer exactly as the camera
     * would deliver it (crop region centre-cropped to the stream aspect, scaled), converts it with
     * GrayImage.fromLumaPlane like CameraCapture, and returns the blob centroid in the analysis
     * image (pixel-centre coordinates).
     */
    private fun analysisCentroid(u: Double, v: Double, streamW: Int, streamH: Int, rotation: Int, crop: SensorRect): Pair<Double, Double> {
        var cl = crop.left.toDouble()
        var ct = crop.top.toDouble()
        var cw = crop.width.toDouble()
        var ch = crop.height.toDouble()
        val aspect = streamW.toDouble() / streamH
        if (cw / ch > aspect) { val w = ch * aspect; cl += (cw - w) / 2; cw = w } else { val h = cw / aspect; ct += (ch - h) / 2; ch = h }
        val s = streamW / cw
        val su = (u - cl) * s
        val sv = (v - ct) * s
        val buf = ByteBuffer.allocate(streamW * streamH)
        val sigma = 3.0
        for (y in maxOf(0, floor(sv - 12).toInt())..minOf(streamH - 1, (sv + 12).toInt())) {
            for (x in maxOf(0, floor(su - 12).toInt())..minOf(streamW - 1, (su + 12).toInt())) {
                // pixel (x, y) covers [x, x+1): its centre is x + 0.5
                val dx = x + 0.5 - su
                val dy = y + 0.5 - sv
                buf.put(y * streamW + x, (200 * exp(-(dx * dx + dy * dy) / (2 * sigma * sigma))).toInt().toByte())
            }
        }
        val img = GrayImage.fromLumaPlane(buf, streamW, streamH, streamW, 1, rotation, 640)
        var sx = 0.0
        var sy = 0.0
        var sw = 0.0
        for (y in 0 until img.height) for (x in 0 until img.width) {
            val w = img[x, y].toDouble()
            sx += w * x; sy += w * y; sw += w
        }
        return (sx / sw) to (sy / sw)
    }

    /** The camera frame of the rotated image: x'n = -yn, y'n = xn for 90° etc. */
    private fun rotate(p: Vec3, rotation: Int) = when (rotation) {
        0 -> p
        90 -> Vec3(-p.y, p.x, p.z)
        180 -> Vec3(-p.x, -p.y, p.z)
        270 -> Vec3(p.y, -p.x, p.z)
        else -> error(rotation)
    }

    @Test
    fun camera2ValuesMapIntoAnalysisPixels() {
        val random = Random(4)
        val cases = listOf(
            Triple(1600, 1200, null), // 4:3 stream, factor 3
            Triple(640, 480, null), // exactly 640, factor 1
            Triple(1920, 1080, null), // 16:9: top and bottom cropped, factor 3
            Triple(1280, 960, SensorRect(1008, 756, 3024, 2268)), // 2x zoom crop region
        )
        for ((w, h, crop) in cases) for (rotation in listOf(0, 90, 180, 270)) {
            val k = CameraIntrinsics.fromCamera2(calibration, distortion, preCorrection, active, w, h, rotation, 640, crop)
            val c = crop ?: SensorRect(0, 0, active.width, active.height)
            var worst = 0.0
            repeat(12) {
                // a point that lands inside the (cropped) stream
                val u = c.left + c.width * (0.25 + 0.5 * random.nextDouble())
                val v = c.top + c.height * (0.3 + 0.4 * random.nextDouble())
                // find the camera ray for that sensor pixel (invert by search on the original model)
                val k0 = CameraIntrinsics(0, 0, 3100.0, 3090.0, 2031.5, 1498.0, 0.08, -0.05, 0.01, 0.0015, -0.002)
                val (xn, yn) = k0.undistort(u - 0.5 + (active.left - preCorrection.left), v - 0.5 + (active.top - preCorrection.top))
                val p = Vec3(xn, yn, 1.0) * 2.0
                val (su, sv) = sensorPixel(p)
                assertEquals(u, su, 1e-6)
                assertEquals(v, sv, 1e-6)
                val (ax, ay) = analysisCentroid(u, v, w, h, rotation, c)
                val (px, py) = k.project(rotate(p, rotation))!!
                worst = maxOf(worst, kotlin.math.hypot(ax - px, ay - py))
            }
            println("stream ${w}x$h crop $crop rotation $rotation -> ${k.width}x${k.height} fx %.1f cx %.1f cy %.1f, worst %.3f px".format(k.fx, k.cx, k.cy, worst))
            assertTrue("stream ${w}x$h rotation $rotation: $worst px", worst < 0.1)
        }
    }

    @Test
    fun sizesFollowTheAnalysisImage() {
        val k = CameraIntrinsics.fromCamera2(calibration, distortion, preCorrection, active, 1600, 1200, 90, 640)
        assertEquals(400, k.width)
        assertEquals(533, k.height)
        // the 4016x3008 active array is a little wider than 4:3: the stream covers 4010.7x3008 of it
        assertEquals(3100.0 * 1600 / (3008 * 4.0 / 3) / 3, k.fy, 1e-6)
        assertEquals(3090.0 * 1600 / (3008 * 4.0 / 3) / 3, k.fx, 1e-6)
    }

    @Test
    fun undistortInvertsDistort() {
        val k = CameraIntrinsics(480, 640, 500.0, 505.0, 241.0, 318.0, 0.08, -0.05, 0.01, 0.0015, -0.002)
        val random = Random(2)
        repeat(100) {
            val x = random.nextDouble() * 0.9 - 0.45
            val y = random.nextDouble() * 1.2 - 0.6
            val (u, v) = k.project(Vec3(x, y, 1.0))!!
            val (bx, by) = k.undistort(u, v)
            assertEquals(x, bx, 1e-9)
            assertEquals(y, by, 1e-9)
        }
    }

    @Test
    fun fallbackFromFocalLength() {
        // 6.9 mm lens on a 8.0 x 6.0 mm sensor of 4048x3040 pixels
        val k = CameraIntrinsics.fromFocalLength(6.9f, 8.0f, 6.0f, 4048, 3040, active, 1600, 1200, 90, 640)
        assertEquals(6.9 / 8.0 * 4048 * 1600 / (3008 * 4.0 / 3) / 3, k.fy, 1e-3)
        assertEquals(k.width / 2.0 - 0.5, k.cx, 0.2)
        assertEquals(k.height / 2.0 - 0.5, k.cy, 0.2)
        assertTrue(!k.hasDistortion)
    }
}
