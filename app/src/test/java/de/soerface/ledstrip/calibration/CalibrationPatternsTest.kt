package de.soerface.ledstrip.calibration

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
        val p = CalibrationPatterns(150)
        assertEquals(8, p.bits)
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
}
