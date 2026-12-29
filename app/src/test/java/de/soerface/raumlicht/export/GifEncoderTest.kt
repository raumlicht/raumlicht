package de.soerface.raumlicht.export

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random

class GifEncoderTest {
    private fun palette(n: Int) = GifPalette(IntArray(n) { it * 0x010305 and 0xFFFFFF })

    /** Writes [frames] and reads them back with the independent decoder. */
    private fun roundTrip(w: Int, h: Int, p: GifPalette, frames: List<IntArray>): List<GifReader.Frame> {
        val writer = GifWriter(w, h, p)
        frames.forEach { writer.add(it, 5) }
        val reader = GifReader(writer.finish())
        val back = reader.frames()
        assertEquals(w, reader.width)
        assertEquals(h, reader.height)
        assertTrue(reader.loops)
        return back
    }

    @Test
    fun noiseComesBackExactly() {
        // random pixels fill the LZW dictionary several times
        val r = Random(1)
        for ((w, h) in listOf(1 to 1, 100 to 1, 57 to 69, 160 to 40)) for (colors in listOf(2, 3, 4, 17, 128, 255)) {
            val p = palette(colors)
            val frames = List(6) { IntArray(w * h) { r.nextInt(colors) } }
            val back = roundTrip(w, h, p, frames)
            // a frame equal to the one before is merged into it (1 pixel, few colours)
            val shown = back.flatMap { f -> List(f.delayCs / 5) { f.pixels } }
            assertEquals(frames.size, shown.size)
            frames.forEachIndexed { k, f -> assertArrayEquals("$w x $h, $colors colours, frame $k", IntArray(f.size) { p.colors[f[it]] }, shown[k]) }
        }
    }

    @Test
    fun everyDictionarySizeComesBack() {
        // the code width changes at each power of two: stop at every length around those
        val r = Random(2)
        val p = palette(200)
        for (n in (1..700) + (3700..4200 step 7)) {
            val f = IntArray(n) { r.nextInt(200) }
            assertArrayEquals("$n pixels", IntArray(n) { p.colors[f[it]] }, roundTrip(n, 1, p, listOf(f))[0].pixels)
        }
    }

    @Test
    fun smallChangesAreSmall() {
        val p = palette(255)
        val a = IntArray(64 * 64) { (it * 7919) % 255 }
        val b = a.clone().also { it[2000] = 3; it[2001] = 5 }
        val one = GifWriter(64, 64, p).also { it.add(a, 5) }.finish().size
        val w = GifWriter(64, 64, p)
        w.add(a, 5)
        w.add(b, 5)
        val bytes = w.finish()
        assertTrue("${bytes.size - one} bytes for two pixels", bytes.size - one < 40)
        assertArrayEquals(IntArray(b.size) { p.colors[b[it]] }, GifReader(bytes).frames()[1].pixels)
    }

    @Test
    fun unchangedFramesOnlyLastLonger() {
        val p = palette(4)
        val a = IntArray(30) { it % 4 }
        val b = IntArray(30) { (it + 1) % 4 }
        val back = roundTrip(30, 1, p, listOf(a, a, a, b, b, a))
        assertEquals(listOf(15, 10, 5), back.map { it.delayCs })
    }

    @Test
    fun palettesPerFrame() {
        val w = GifWriter(10, 2, null)
        val p1 = GifPalette(intArrayOf(0x000000, 0xFF0000, 0x00FF00))
        // the same colours at other places, and new ones
        val p2 = GifPalette(intArrayOf(0x00FF00, 0x0000FF, 0x123456, 0xFF0000, 0x000000))
        val a = IntArray(20) { it % 3 }
        val b = IntArray(20) { it % 5 }
        w.add(a, 4, p1)
        w.add(b, 4, p2)
        val back = GifReader(w.finish()).frames()
        assertArrayEquals(IntArray(20) { p1.colors[a[it]] }, back[0].pixels)
        assertArrayEquals(IntArray(20) { p2.colors[b[it]] }, back[1].pixels)
    }

    @Test
    fun theLimitHolds() {
        val r = Random(3)
        val p = palette(255)
        val frames = List(40) { IntArray(500) { r.nextInt(255) } }
        val full = GifWriter(100, 5, p).also { w -> frames.forEach { w.add(it, 5) } }.finish().size
        assertEquals(full, GifWriter(100, 5, p, full).also { w -> frames.forEach { w.add(it, 5) } }.finish().size)
        val w = GifWriter(100, 5, p, full - 1)
        try {
            frames.forEach { w.add(it, 5) }
            fail("no exception")
        } catch (e: GifTooLargeException) {
            assertEquals(39, e.framesWritten)
            // what is there is still a complete file
            assertEquals(39, GifReader(w.finish()).frames().size)
        }
    }
}
