package de.soerface.raumlicht.calibration

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max

/**
 * An RGB camera frame as three [GrayImage] planes (0..255 each), at the analysis resolution of
 * the luma image it belongs to. Used by the experimental colour patterns
 * ([CalibrationConfig.colorPatterns]).
 */
class ColorImage(val r: GrayImage, val g: GrayImage, val b: GrayImage) {
    init {
        require(r.width == g.width && g.width == b.width && r.height == g.height && g.height == b.height)
    }

    val width: Int get() = r.width
    val height: Int get() = r.height

    fun plane(channel: Int): GrayImage = when (channel) {
        0 -> r
        1 -> g
        2 -> b
        else -> throw IllegalArgumentException("channel $channel")
    }

    /** Luma (BT.601), as the camera's Y plane. */
    fun luma(): GrayImage = GrayImage(width, height, FloatArray(width * height) { 0.299f * r.data[it] + 0.587f * g.data[it] + 0.114f * b.data[it] })

    fun shifted(dx: Float, dy: Float) = ColorImage(r.shifted(dx, dy), g.shifted(dx, dy), b.shifted(dx, dy))
    fun unrolled(radians: Float) = ColorImage(r.unrolled(radians), g.unrolled(radians), b.unrolled(radians))
    operator fun minus(o: ColorImage) = ColorImage(r - o.r, g - o.g, b - o.b)
    fun blurred(sigma: Float) = ColorImage(r.blurred(sigma), g.blurred(sigma), b.blurred(sigma))

    companion object {
        /**
         * A YUV_420_888 image (CameraX analysis) as luma and RGB, both downscaled like
         * [GrayImage.fromLumaPlane] (box filter on Y; chroma, which has half the resolution, is
         * sampled at each output pixel's centre) and rotated by [rotationDegrees]. Allocates only
         * the output planes and one row buffer per plane, nothing per pixel.
         */
        fun fromYuv(
            y: ByteBuffer, u: ByteBuffer, v: ByteBuffer,
            width: Int, height: Int,
            yRowStride: Int, yPixelStride: Int,
            uvRowStride: Int, uvPixelStride: Int,
            rotationDegrees: Int = 0,
            maxSide: Int = 640,
        ): Pair<GrayImage, ColorImage> {
            val luma = GrayImage.fromLumaPlane(y, width, height, yRowStride, yPixelStride, 0, maxSide)
            val factor = max(1, (max(width, height) + maxSide - 1) / maxSide)
            val w = luma.width
            val h = luma.height
            val rr = FloatArray(w * h)
            val gg = FloatArray(w * h)
            val bb = FloatArray(w * h)
            val ub = u.duplicate()
            val vb = v.duplicate()
            val uBase = ub.position()
            val vBase = vb.position()
            val cw = (width + 1) / 2
            val ch = (height + 1) / 2
            val rowLen = (cw - 1) * uvPixelStride + 1
            val uRow = ByteArray(rowLen)
            val vRow = ByteArray(rowLen)
            var lastCy = -1
            for (oy in 0 until h) {
                val cy = ((oy * factor + factor / 2) / 2).coerceAtMost(ch - 1)
                if (cy != lastCy) {
                    val us = uBase + cy * uvRowStride
                    ub.position(us)
                    ub.get(uRow, 0, minOf(rowLen, ub.limit() - us))
                    val vs = vBase + cy * uvRowStride
                    vb.position(vs)
                    vb.get(vRow, 0, minOf(rowLen, vb.limit() - vs))
                    lastCy = cy
                }
                val o = oy * w
                for (ox in 0 until w) {
                    val cx = ((ox * factor + factor / 2) / 2).coerceAtMost(cw - 1)
                    val uu = (uRow[cx * uvPixelStride].toInt() and 0xFF) - 128f
                    val vv = (vRow[cx * uvPixelStride].toInt() and 0xFF) - 128f
                    val yy = luma.data[o + ox]
                    rr[o + ox] = (yy + 1.402f * vv).coerceIn(0f, 255f)
                    gg[o + ox] = (yy - 0.344136f * uu - 0.714136f * vv).coerceIn(0f, 255f)
                    bb[o + ox] = (yy + 1.772f * uu).coerceIn(0f, 255f)
                }
            }
            val color = ColorImage(GrayImage(w, h, rr), GrayImage(w, h, gg), GrayImage(w, h, bb))
            return luma.rotated(rotationDegrees) to color.rotated(rotationDegrees)
        }
    }

    fun rotated(degrees: Int) = if (degrees % 360 == 0) this else ColorImage(r.rotated(degrees), g.rotated(degrees), b.rotated(degrees))
}

/** 3x3 matrices, row-major, as 9 floats (the colour crosstalk matrix). */
object Mat3f {
    fun identity() = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)

    /** The inverse, or null if (nearly) singular. */
    fun inverse(m: FloatArray): FloatArray? {
        val a = m[0]; val b = m[1]; val c = m[2]
        val d = m[3]; val e = m[4]; val f = m[5]
        val g = m[6]; val h = m[7]; val i = m[8]
        val A = e * i - f * h
        val B = -(d * i - f * g)
        val C = d * h - e * g
        val det = a * A + b * B + c * C
        val scale = m.maxOf { abs(it) }
        if (abs(det) < 1e-6f * scale * scale * scale) return null
        val inv = 1f / det
        return floatArrayOf(
            A * inv, -(b * i - c * h) * inv, (b * f - c * e) * inv,
            B * inv, (a * i - c * g) * inv, -(a * f - c * d) * inv,
            C * inv, -(a * h - b * g) * inv, (a * e - b * d) * inv,
        )
    }

    /** m · (x, y, z) into [out]. */
    fun apply(m: FloatArray, x: Float, y: Float, z: Float, out: FloatArray) {
        out[0] = m[0] * x + m[1] * y + m[2] * z
        out[1] = m[3] * x + m[4] * y + m[5] * z
        out[2] = m[6] * x + m[7] * y + m[8] * z
    }

    fun format(m: FloatArray): String = (0 until 3).joinToString(" / ") { r -> (0 until 3).joinToString(" ") { "%.2f".format(m[r * 3 + it]) } }
}
