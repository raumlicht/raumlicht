package de.soerface.raumlicht.export

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class GifBuilderTest {
    private val plain = GifColors(colorCorrection = false, brightness = 1f, liveGamma = 1.0, playGamma = 1.0)

    private fun wave(x: Double) = (127.5 + 127.5 * sin(2 * PI * x)).toInt()

    /** A coloured wave that repeats after [period] effect seconds. */
    private fun periodic(n: Int, period: Double, cycle: Double = period, speed: Double = 1.0) = GifSource(n, cycle, speed) { t, out ->
        for (i in out.indices) out[i] = (wave(i / 40.0 - t / period) shl 16) or (wave(i / 25.0 + t / period) shl 8) or 40
    }

    /** Never the same again. */
    private fun drifting(n: Int, cycle: Double = Double.NaN) = GifSource(n, cycle, 1.0) { t, out ->
        for (i in out.indices) out[i] = (wave(i / 40.0 - t * 0.31) shl 16) or (wave(i / 23.0 + t * 0.4142) shl 8) or wave(i / 61.0 + t * 0.0271)
    }

    private fun seconds(gif: ByteArray) = GifReader(gif).frames().sumOf { it.delayCs } / 100.0

    /** Mean difference between neighbouring frames inside the GIF, and between its last and first frame. */
    private fun steps(gif: ByteArray): Pair<Double, Double> {
        val f = GifReader(gif).frames().map { it.pixels }
        return f.zipWithNext { a, b -> GifLoop.rms(a, b) }.average() to GifLoop.rms(f.last(), f.first())
    }

    @Test
    fun findsTheRealPeriod() {
        assertEquals(3.7, GifLoop.exactLength(periodic(100, 3.7), 60.0)!!, 1e-9)
        // the hint is only one part of it: here everything repeats after three cycles
        assertEquals(6.0, GifLoop.exactLength(periodic(100, 6.0, cycle = 2.0), 60.0)!!, 1e-9)
        assertNull(GifLoop.exactLength(drifting(100, cycle = 2.0), 60.0))
        assertNull(GifLoop.exactLength(drifting(100), 60.0))
        assertNull(GifLoop.exactLength(periodic(100, 90.0), 60.0))
    }

    @Test
    fun aPeriodicAnimationIsOneRound() {
        val r = GifBuilder(periodic(100, 3.7, speed = 0.5), GifLayout.strip(100), plain, 800_000).build()!!
        assertTrue(r.exact)
        // half speed: a round takes 7.4 s
        assertEquals(7.4, r.seconds, 0.03)
        assertEquals(r.seconds, seconds(r.bytes), 1e-9)
        val (inside, seam) = steps(r.bytes)
        assertTrue("seam $seam, inside $inside", seam < inside * 1.5)
    }

    @Test
    fun aShortRoundIsRepeated() {
        val r = GifBuilder(periodic(60, 0.7), GifLayout.strip(60), plain, 800_000).build()!!
        assertTrue(r.exact)
        assertEquals(2.1, r.seconds, 0.03)
    }

    @Test
    fun othersFadeIntoTheirStart() {
        val r = GifBuilder(drifting(100), GifLayout.strip(100), plain, 200_000).build()!!
        assertFalse(r.exact)
        val (inside, seam) = steps(r.bytes)
        assertTrue("seam $seam, inside $inside", seam < inside * 2)
    }

    @Test
    fun theBudgetIsUsedButNeverExceeded() {
        for ((n, budget) in listOf(100 to 60_000, 500 to 60_000, 500 to 400_000, 1500 to 500_000)) {
            val r = GifBuilder(drifting(n), GifLayout.strip(n), plain, budget).build()!!
            println("GIF $n LEDs, $budget bytes: ${r.bytes.size} bytes, ${r.seconds} s, ${r.fps} fps, error ${r.colorError}")
            assertTrue("$n LEDs: ${r.bytes.size} of $budget", r.bytes.size <= budget)
            assertTrue("$n LEDs: ${r.bytes.size} of $budget, ${r.seconds} s", r.bytes.size > budget * 0.7 || r.seconds > GifBuilder.MAX_SECONDS * 0.7)
            assertTrue(r.seconds in GifBuilder.MIN_FADE_SECONDS..GifBuilder.MAX_SECONDS + 0.2)
        }
    }

    @Test
    fun fewerLedsGiveALongerAnimation() {
        val lengths = listOf(150, 600, 2400).map { n -> GifBuilder(drifting(n), GifLayout.strip(n), plain, 300_000).build()!!.seconds }
        assertTrue("$lengths", lengths[0] > lengths[1] && lengths[1] > lengths[2])
    }

    @Test
    fun aLongPeriodGetsSlowerFramesBeforeItIsCut() {
        fun build(budget: Int) = GifBuilder(periodic(1000, 40.0), GifLayout.strip(1000), plain, budget).build()!!.also { assertTrue(it.bytes.size <= budget) }
        val results = listOf(1_000_000, 500_000, 250_000, 120_000, 60_000).map(::build)
        println("GIF 40 s period: " + results.map { "${it.exact} ${it.seconds} s ${it.fps} fps ${it.bytes.size}" })
        assertTrue(results.first().exact)
        assertTrue(results.zipWithNext().all { (a, b) -> !a.exact && !b.exact || b.fps <= a.fps || !b.exact })
        for (r in results.filter { it.exact }) {
            assertEquals(40.0, r.seconds, 0.1)
            assertTrue("${r.fps}", r.fps >= 10)
        }
        assertFalse(results.last().exact)
    }

    @Test
    fun tooLittleSpaceGivesNothing() {
        assertNull(GifBuilder(drifting(2000), GifLayout.strip(2000), plain, 5_000).build())
        assertNull(GifBuilder(drifting(100), GifLayout.strip(100), plain, 0).build())
        assertNull(GifBuilder(periodic(2000, 3.0), GifLayout.strip(2000), plain, 2_000).build())
    }

    @Test
    fun aStillPictureWorks() {
        val r = GifBuilder(GifSource(50, Double.NaN, 1.0) { _, out -> out.fill(0x804020) }, GifLayout.strip(50), plain, 100_000).build()!!
        val frames = GifReader(r.bytes).frames()
        assertEquals(1, frames.size)
        // up to rounding through the perceived values
        assertTrue("%06x".format(frames[0].pixels[0]), frames[0].pixels.all { GifLoop.rms(intArrayOf(it), intArrayOf(0x804020)) < 1.5 })
        val dark = GifBuilder(GifSource(50, 2.0, 1.0) { _, out -> out.fill(0) }, GifLayout.strip(50), plain, 100_000).build()
        assertNotNull(dark)
        assertTrue(GifReader(dark!!.bytes).frames().all { f -> f.pixels.all { it == 0 } })
    }

    @Test
    fun cancelsWhileWorking() {
        class Stop : Exception()
        var calls = 0
        val e = runCatching { GifBuilder(drifting(500), GifLayout.strip(500), plain, 500_000) { if (++calls == 50) throw Stop() }.build() }.exceptionOrNull()
        assertTrue("$e", e is Stop)
        assertEquals(50, calls)
    }

    /** What WLED's callbacks (image_loader.cpp) make of a GIF's pixels on a strip of [n] LEDs. */
    private fun playedOnStrip(l: GifLayout, pixels: IntArray, n: Int): IntArray {
        val out = IntArray(n) { -1 }
        val total = l.width * l.height
        if (total == n || total == n + 1) {
            for (i in pixels.indices) if (i < n) out[i] = pixels[i]
            return out
        }
        val per = (n + total - 1) / total
        var last = -1
        for (i in pixels.indices) {
            val s = (i.toLong() * n / total).toInt()
            if (s == last) continue
            last = s
            for (k in 0 until per) if (s + k < n) out[s + k] = pixels[i]
        }
        return out
    }

    @Test
    fun everyLedOfAStripGetsItsColour() {
        for (n in (1..400) + listOf(499, 500, 997, 1009, 1500, 2003, 3933, 4099)) {
            val l = GifLayout.strip(n)
            assertEquals(l.width * l.height, l.led.size)
            assertTrue("$n: ${l.width}", l.width <= GifLayout.MAX_STRIP_WIDTH)
            val leds = IntArray(n) { it + 1 }
            val pixels = IntArray(l.led.size) { if (l.led[it] >= 0) leds[l.led[it]] else 0 }
            assertArrayEquals("$n LEDs as ${l.width} x ${l.height}", leds, playedOnStrip(l, pixels, n))
            assertTrue("$n LEDs as ${l.led.size} pixels", l.led.size <= n * 1.1 + 1)
        }
    }

    @Test
    fun aMatrixIsRowByRow() {
        val l = GifLayout.matrix(57, 69, 3933)
        assertEquals(57, l.width)
        assertEquals(69, l.height)
        assertArrayEquals(IntArray(3933) { it }, l.led)
        // LEDs the room does not have stay dark
        assertEquals(-1, GifLayout.matrix(16, 16, 200).led[200])
    }
}
