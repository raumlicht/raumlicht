package de.soerface.raumlicht.calibration

import java.nio.ByteBuffer
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A grayscale (luma) image, values roughly 0..255, row-major. Plain Kotlin so the calibration can
 * be unit-tested on the JVM; the camera's Y plane is converted into this.
 */
class GrayImage(val width: Int, val height: Int, val data: FloatArray = FloatArray(width * height)) {
    init {
        require(data.size == width * height) { "data size ${data.size} != $width x $height" }
    }

    operator fun get(x: Int, y: Int): Float = data[y * width + x]
    operator fun set(x: Int, y: Int, v: Float) {
        data[y * width + x] = v
    }

    /** Bilinear sample; coordinates outside the image are clamped to the border. */
    fun sample(x: Float, y: Float): Float {
        val cx = x.coerceIn(0f, (width - 1).toFloat())
        val cy = y.coerceIn(0f, (height - 1).toFloat())
        val x0 = floor(cx).toInt()
        val y0 = floor(cy).toInt()
        val x1 = min(x0 + 1, width - 1)
        val y1 = min(y0 + 1, height - 1)
        val fx = cx - x0
        val fy = cy - y0
        val a = data[y0 * width + x0] * (1 - fx) + data[y0 * width + x1] * fx
        val b = data[y1 * width + x0] * (1 - fx) + data[y1 * width + x1] * fx
        return a * (1 - fy) + b * fy
    }

    /**
     * The image content moved by (-dx, -dy): result(x, y) = this(x + dx, y + dy). If this frame is
     * shifted by (dx, dy) relative to a reference, the result is aligned with the reference.
     */
    fun shifted(dx: Float, dy: Float): GrayImage {
        if (dx == 0f && dy == 0f) return this
        val out = GrayImage(width, height)
        for (y in 0 until height) for (x in 0 until width) out.data[y * width + x] = sample(x + dx, y + dy)
        return out
    }

    /**
     * Undoes a roll of [radians] around the image center: if this frame shows the scene rotated by
     * [radians] (image coordinates, y down) against a reference, the result is aligned with it
     * (up to a translation). result(p) = this(R(radians) (p - c) + c).
     */
    fun unrolled(radians: Float): GrayImage {
        if (radians == 0f) return this
        val out = GrayImage(width, height)
        val c = kotlin.math.cos(radians)
        val s = kotlin.math.sin(radians)
        val cx = width / 2f
        val cy = height / 2f
        for (y in 0 until height) {
            val uy = y - cy
            for (x in 0 until width) {
                val ux = x - cx
                out.data[y * width + x] = sample(c * ux - s * uy + cx, s * ux + c * uy + cy)
            }
        }
        return out
    }

    operator fun minus(o: GrayImage): GrayImage {
        require(o.width == width && o.height == height)
        return GrayImage(width, height, FloatArray(data.size) { data[it] - o.data[it] })
    }

    operator fun plus(o: GrayImage): GrayImage {
        require(o.width == width && o.height == height)
        return GrayImage(width, height, FloatArray(data.size) { data[it] + o.data[it] })
    }

    /** Separable gaussian blur. */
    fun blurred(sigma: Float): GrayImage {
        if (sigma <= 0f) return this
        val r = max(1, (sigma * 2.5f).roundToInt())
        val k = FloatArray(2 * r + 1) { i -> exp(-((i - r) * (i - r)) / (2f * sigma * sigma)) }
        val ks = k.sum()
        for (i in k.indices) k[i] /= ks
        val tmp = FloatArray(data.size)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                var s = 0f
                for (i in -r..r) s += k[i + r] * data[row + (x + i).coerceIn(0, width - 1)]
                tmp[row + x] = s
            }
        }
        val out = FloatArray(data.size)
        for (y in 0 until height) for (x in 0 until width) {
            var s = 0f
            for (i in -r..r) s += k[i + r] * tmp[(y + i).coerceIn(0, height - 1) * width + x]
            out[y * width + x] = s
        }
        return GrayImage(width, height, out)
    }

    /** Area-averaging downscale by an integer [factor] (the remainder at the edges is dropped). */
    fun downscaled(factor: Int): GrayImage {
        if (factor <= 1) return this
        val w = width / factor
        val h = height / factor
        val out = GrayImage(w, h)
        val inv = 1f / (factor * factor)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            for (yy in 0 until factor) {
                val row = (y * factor + yy) * width + x * factor
                for (xx in 0 until factor) s += data[row + xx]
            }
            out.data[y * w + x] = s * inv
        }
        return out
    }

    fun copy(): GrayImage = GrayImage(width, height, data.copyOf())

    companion object {
        /**
         * Converts a camera luma plane (one byte per pixel, [rowStride] bytes per row, e.g. the Y
         * plane of a YUV_420_888 image) into an upright [GrayImage]: rotated clockwise by
         * [rotationDegrees] (0, 90, 180, 270) and area-downscaled so that the longer side is at
         * most [maxSide] pixels (by an integer factor).
         */
        fun fromLumaPlane(
            buffer: ByteBuffer,
            width: Int,
            height: Int,
            rowStride: Int,
            pixelStride: Int = 1,
            rotationDegrees: Int = 0,
            maxSide: Int = 640,
        ): GrayImage {
            val factor = max(1, (max(width, height) + maxSide - 1) / maxSide)
            val w = width / factor
            val h = height / factor
            val src = FloatArray(w * h)
            val inv = 1f / (factor * factor)
            // Bulk-copy each source row once: a ByteBuffer.get(index) per pixel is slow when
            // the code is not compiled yet.
            val b = buffer.duplicate()
            val base = b.position()
            val rowLen = (w * factor - 1) * pixelStride + 1
            val row = ByteArray(rowLen)
            val sums = IntArray(w)
            for (y in 0 until h) {
                sums.fill(0)
                for (yy in 0 until factor) {
                    val start = base + (y * factor + yy) * rowStride
                    b.position(start)
                    b.get(row, 0, minOf(rowLen, b.limit() - start))
                    var i = 0
                    for (x in 0 until w) {
                        var s = 0
                        for (xx in 0 until factor) {
                            s += row[i].toInt() and 0xFF
                            i += pixelStride
                        }
                        sums[x] += s
                    }
                }
                val o = y * w
                for (x in 0 until w) src[o + x] = sums[x] * inv
            }
            return GrayImage(w, h, src).rotated(rotationDegrees)
        }
    }

    /** Rotated clockwise by [degrees] (a multiple of 90). */
    fun rotated(degrees: Int): GrayImage = when (((degrees % 360) + 360) % 360) {
        0 -> this
        90 -> GrayImage(height, width).also { o ->
            for (y in 0 until height) for (x in 0 until width) o.data[x * height + (height - 1 - y)] = data[y * width + x]
        }
        180 -> GrayImage(width, height, FloatArray(data.size) { data[data.size - 1 - it] })
        270 -> GrayImage(height, width).also { o ->
            for (y in 0 until height) for (x in 0 until width) o.data[(width - 1 - x) * height + y] = data[y * width + x]
        }
        else -> throw IllegalArgumentException("rotation $degrees")
    }
}
