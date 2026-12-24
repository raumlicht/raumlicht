package de.soerface.raumlicht.calibration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class CalibrationPatternsTest {
    @Test
    fun grayCodeRoundTripAndAdjacency() {
        for (i in 0 until 1024) {
            assertEquals(i, CalibrationPatterns.fromGray(CalibrationPatterns.gray(i)))
            if (i > 0) assertEquals(1, Integer.bitCount(CalibrationPatterns.gray(i) xor CalibrationPatterns.gray(i - 1)))
        }
    }

    @Test
    fun stepsFor150Leds() {
        val fast = CalibrationPatterns(150)
        assertEquals(8, fast.bits)
        assertEquals(2 + 8 + 1, fast.steps.size)
        assertEquals(listOf(0, 7, 1, 6, 2, 5, 3, 4), fast.steps.filterIsInstance<PatternStep.Bit>().map { it.bit })
        val p = CalibrationPatterns(150, CalibrationConfig().robust())
        assertEquals(2 + 16 + 4 + 1, p.steps.size)
        assertEquals(PatternStep.AllOn, p.steps.first())
        assertEquals(PatternStep.AllOnAgain, p.steps.last())
        // every LED is lit in exactly one of pattern / inverse
        for (b in 0 until p.bits) {
            val a = p.frame(PatternStep.Bit(b, false))
            val n = p.frame(PatternStep.Bit(b, true))
            for (i in 0 until 150) assertTrue((a[i] == 0) != (n[i] == 0))
        }
        assertEquals(1, CalibrationPatterns.bitsFor(2))
        assertEquals(1, CalibrationPatterns.bitsFor(1))
        assertEquals(9, CalibrationPatterns.bitsFor(300))
    }

    @Test
    fun lumaPlaneRotationAndDownscale() {
        // 4x2 image with row stride 6, values = x + 10*y
        val w = 4
        val h = 2
        val buf = ByteBuffer.allocate(6 * h)
        for (y in 0 until h) for (x in 0 until w) buf.put(y * 6 + x, (x + 10 * y).toByte())
        val img = GrayImage.fromLumaPlane(buf, w, h, rowStride = 6, rotationDegrees = 90, maxSide = 640)
        assertEquals(2, img.width)
        assertEquals(4, img.height)
        // rotated clockwise: the top row of the result is the left column, bottom-up
        assertEquals(10f, img[0, 0])
        assertEquals(0f, img[1, 0])
        assertEquals(13f, img[0, 3])
        val r270 = GrayImage.fromLumaPlane(buf, w, h, rowStride = 6, rotationDegrees = 270)
        assertEquals(3f, r270[0, 0])
        assertEquals(10f, r270[1, 3])
        val small = GrayImage.fromLumaPlane(buf, w, h, rowStride = 6, maxSide = 2)
        assertEquals(2, small.width)
        assertEquals(1, small.height)
        assertEquals((0 + 1 + 10 + 11) / 4f, small[0, 0])
    }

    @Test
    fun lumaPlanePixelStrideAndShortLastRow() {
        // 6x4 image, pixel stride 2, row stride 14, the last row ends right after its last pixel
        // (as camera buffers do), buffer position not at 0
        val w = 6
        val h = 4
        val offset = 3
        val buf = ByteBuffer.allocate(offset + 14 * (h - 1) + (w - 1) * 2 + 1)
        for (y in 0 until h) for (x in 0 until w) buf.put(offset + y * 14 + x * 2, (x + 10 * y + 100).toByte())
        buf.position(offset)
        val full = GrayImage.fromLumaPlane(buf, w, h, rowStride = 14, pixelStride = 2)
        for (y in 0 until h) for (x in 0 until w) assertEquals((x + 10 * y + 100).toFloat(), full[x, y])
        assertEquals(offset, buf.position())
        val half = GrayImage.fromLumaPlane(buf, w, h, rowStride = 14, pixelStride = 2, maxSide = 3)
        assertEquals(3, half.width)
        assertEquals(2, half.height)
        assertEquals((4 + 5 + 14 + 15 + 400) / 4f, half[2, 0])
        assertEquals((20 + 21 + 30 + 31 + 400) / 4f, half[0, 1])
    }
}
