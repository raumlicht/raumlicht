package de.soerface.raumlicht.export

import de.soerface.raumlicht.effects.StripColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.pow

class GifColorsTest {
    /** The light of an LED (0..1) for [v] in the GIF, after WLED's gamma. */
    private fun played(v: Int, gamma: Double) = (v / 255.0).pow(gamma)

    @Test
    fun theLedsShineAsInTheLiveStream() {
        for (playGamma in listOf(1.0, 2.2, 2.8)) for (correction in listOf(true, false)) for (brightness in listOf(1f, 0.6f)) {
            val c = GifColors(correction, brightness, 1.0, playGamma)
            for (s in 0..255) {
                val live = (if (correction) StripColor.toLinear(s) else s / 255f) * brightness * brightness
                val px = intArrayOf(s shl 16 or (s shl 8) or s)
                c.perceived(px)
                val out = c.device(px[0])
                assertEquals("gamma $playGamma, correction $correction, $s", live.toDouble(), played(out and 0xFF, playGamma), 0.012)
                assertEquals(out and 0xFF, out shr 16)
            }
        }
    }

    @Test
    fun blackStaysBlack() {
        val c = GifColors(true, 1f)
        assertEquals(0, c.device(intArrayOf(0).also(c::perceived)[0]))
    }

    @Test
    fun fewColoursAreKeptExactly() {
        val colors = intArrayOf(0, 0xFF8000, 0x0000FF, 0x123456)
        val p = GifQuantizer().also { q -> repeat(50) { q.add(colors) } }.palette()
        assertEquals(colors.toSet(), p.toSet())
    }

    @Test
    fun aClearedQuantizerAndLookupStartOver() {
        val r = Random(6)
        val used = GifQuantizer()
        val nearest = NearestColor(IntArray(0))
        repeat(5) { round ->
            val px = IntArray(3000) { if (round % 2 == 0 && it == 0) 0 else 1 + r.nextInt(0xFFFFFF) }
            used.clear()
            used.add(px)
            val p = used.palette()
            assertTrue(GifQuantizer().also { it.add(px) }.palette().contentEquals(p))
            nearest.reset(p)
            val fresh = NearestColor(p)
            for (c in px) assertEquals(fresh.index(c), nearest.index(c))
        }
    }

    @Test
    fun thePaletteFollowsTheAnimation() {
        // only warm colours: all entries go there, and the error is far below that of a fixed palette
        val r = Random(4)
        val warm = IntArray(20_000) { val t = r.nextFloat(); (((120 + 135 * t).toInt()) shl 16) or ((90 * t * r.nextFloat()).toInt() shl 8) }
        val p = GifQuantizer().also { it.add(warm) }.palette()
        assertTrue(p.size <= 255)
        assertTrue(p.all { it and 0xFF < 8 })
        val fixed = (0 until 216).map { (it / 36 * 51 shl 16) or (it / 6 % 6 * 51 shl 8) or (it % 6 * 51) }.toIntArray()
        fun error(q: IntArray) = NearestColor(q).let { n -> GifLoop.rms(warm, IntArray(warm.size) { q[n.index(warm[it])] }) }
        assertTrue("${error(p)} against ${error(fixed)}", error(p) < 2.5 && error(p) < error(fixed) / 4)
    }

    @Test
    fun aSmallBrightLightKeepsItsColour() {
        val r = Random(5)
        // a noisy dark blue surface, and one LED in a thousand green
        val px = IntArray(100_000) { if (it % 1000 == 0) 0x20F040 else (r.nextInt(30) shl 8) or (40 + r.nextInt(60)) or (r.nextInt(20) shl 16) }
        val p = GifQuantizer().also { it.add(px) }.palette()
        val c = p[NearestColor(p).index(0x20F040)]
        assertTrue(c.toString(16), abs((c shr 16) - 0x20) < 6 && abs((c shr 8 and 0xFF) - 0xF0) < 6 && abs((c and 0xFF) - 0x40) < 6)
    }
}
