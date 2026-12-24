package de.soerface.raumlicht.calibration

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

class ColorImageTest {
    /** A YUV_420_888 image as CameraX delivers it, from RGB per pixel (chroma: 2x2 average). */
    private class Yuv(val w: Int, val h: Int, val y: ByteBuffer, val u: ByteBuffer, val v: ByteBuffer, val uvRowStride: Int, val uvPixelStride: Int)

    private fun encode(w: Int, h: Int, interleaved: Boolean, rgb: (Int, Int) -> Triple<Int, Int, Int>): Yuv {
        val yb = ByteArray(w * h)
        val cw = w / 2
        val ch = h / 2
        val pixelStride = if (interleaved) 2 else 1
        val rowStride = cw * pixelStride
        val ub = ByteArray(rowStride * ch)
        val vb = ByteArray(rowStride * ch)
        for (y in 0 until h) for (x in 0 until w) {
            val (r, g, b) = rgb(x, y)
            yb[y * w + x] = (0.299 * r + 0.587 * g + 0.114 * b).toInt().coerceIn(0, 255).toByte()
        }
        for (cy in 0 until ch) for (cx in 0 until cw) {
            var su = 0.0
            var sv = 0.0
            for (dy in 0..1) for (dx in 0..1) {
                val (r, g, b) = rgb(2 * cx + dx, 2 * cy + dy)
                val yy = 0.299 * r + 0.587 * g + 0.114 * b
                su += (b - yy) / 1.772 + 128
                sv += (r - yy) / 1.402 + 128
            }
            ub[cy * rowStride + cx * pixelStride] = (su / 4).toInt().coerceIn(0, 255).toByte()
            vb[cy * rowStride + cx * pixelStride] = (sv / 4).toInt().coerceIn(0, 255).toByte()
        }
        return Yuv(w, h, ByteBuffer.wrap(yb), ByteBuffer.wrap(ub), ByteBuffer.wrap(vb), rowStride, pixelStride)
    }

    @Test
    fun yuvToRgbRoundTrip() {
        // 8x8 blocks of solid colours: red, green, blue, white, dark, orange
        val colours = listOf(Triple(200, 20, 20), Triple(20, 200, 30), Triple(30, 40, 210), Triple(180, 180, 180), Triple(10, 10, 10), Triple(230, 140, 20))
        fun colour(x: Int, y: Int) = colours[((x / 8) + 3 * (y / 8)) % colours.size]
        for (interleaved in listOf(false, true)) {
            val img = encode(24, 16, interleaved) { x, y -> colour(x, y) }
            val (luma, c) = ColorImage.fromYuv(img.y, img.u, img.v, 24, 16, 24, 1, img.uvRowStride, img.uvPixelStride, 0, 640)
            assertEquals(24, luma.width)
            for (y in 0 until 16) for (x in 0 until 24) {
                // block interiors (chroma is half resolution, so block edges blend)
                if (x % 8 in 2..5 && y % 8 in 2..5) {
                    val (r, g, b) = colour(x, y)
                    assertEquals("r at $x,$y", r.toFloat(), c.r[x, y], 4f)
                    assertEquals("g at $x,$y", g.toFloat(), c.g[x, y], 4f)
                    assertEquals("b at $x,$y", b.toFloat(), c.b[x, y], 4f)
                }
            }
        }
    }

    @Test
    fun downscalesAndRotatesLikeTheLuma() {
        val img = encode(32, 16, true) { x, _ -> if (x < 16) Triple(220, 30, 30) else Triple(30, 30, 220) }
        val (luma, c) = ColorImage.fromYuv(img.y, img.u, img.v, 32, 16, 32, 1, img.uvRowStride, img.uvPixelStride, 90, 16)
        val plain = GrayImage.fromLumaPlane(img.y.duplicate(), 32, 16, 32, 1, 90, 16)
        assertEquals(plain.width, c.width)
        assertEquals(plain.height, c.height)
        assertArrayEquals(plain.data, luma.data, 0f)
        // rotated 90° clockwise: the left (red) half is now at the top
        assertEquals(220f, c.r[c.width / 2, 1], 6f)
        assertEquals(220f, c.b[c.width / 2, c.height - 2], 6f)
    }

    @Test
    fun matrixInverse() {
        val m = floatArrayOf(0.9f, 0.2f, 0.04f, 0.15f, 1.3f, 0.25f, 0.03f, 0.22f, 0.85f)
        val inv = Mat3f.inverse(m)!!
        val out = FloatArray(3)
        Mat3f.apply(m, 0.3f, 0.6f, 0.9f, out)
        val back = FloatArray(3)
        Mat3f.apply(inv, out[0], out[1], out[2], back)
        assertEquals(0.3f, back[0], 1e-4f)
        assertEquals(0.6f, back[1], 1e-4f)
        assertEquals(0.9f, back[2], 1e-4f)
        assertEquals(null, Mat3f.inverse(floatArrayOf(1f, 2f, 3f, 2f, 4f, 6f, 0f, 0f, 1f)))
    }
}
