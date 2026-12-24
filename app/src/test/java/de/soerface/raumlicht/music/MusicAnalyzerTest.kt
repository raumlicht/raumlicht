package de.soerface.raumlicht.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

class MusicAnalyzerTest {
    private val sr = 48000

    /** Runs [signal] (sample index → value) for [seconds] through a new analyzer; [each] after every 10 ms block. */
    private fun run(seconds: Double, signal: (Long) -> Float, each: (MusicAnalyzer, Double) -> Unit = { _, _ -> }): MusicAnalyzer {
        val a = MusicAnalyzer(sr)
        val buf = FloatArray(480)
        var pos = 0L
        while (pos < seconds * sr) {
            for (i in buf.indices) buf[i] = signal(pos + i)
            a.process(buf, 0, buf.size)
            pos += buf.size
            each(a, pos / sr.toDouble())
        }
        return a
    }

    @Test
    fun fftFindsASine() {
        val n = 1024
        val f = Fft(n)
        val re = FloatArray(n) { sin(2 * PI * 37 * it / n).toFloat() }
        val im = FloatArray(n)
        f.forward(re, im)
        val mags = (0..n / 2).map { kotlin.math.hypot(re[it], im[it]) }
        assertEquals(37, mags.indices.maxByOrNull { mags[it] })
        assertEquals(n / 2.0, mags[37].toDouble(), 1e-2)
    }

    @Test
    fun onsetsAtIrregularTimes() {
        // short noise bursts at irregular times over a quiet tone
        val times = listOf(0.5, 0.83, 1.4, 1.52, 2.3, 2.71, 3.05, 3.9, 4.2, 4.33)
        val found = ArrayList<Double>()
        var seen = 0L
        run(5.0, { i ->
            val t = i / sr.toDouble()
            var x = 0.02 * sin(2 * PI * 330 * t)
            for (h in times) if (t >= h) x += 0.5 * exp(-(t - h) / 0.03) * SyntheticBeat.hashNoise(i) * 2
            x.toFloat()
        }) { a, _ ->
            if (a.onsets > seen) { seen = a.onsets; found.add(a.lastOnset) }
        }
        println("onsets: true $times, found ${found.map { "%.3f".format(it) }}")
        assertEquals(times.size, found.size)
        for ((t, f) in times.zip(found)) assertEquals(t, f, 0.015)
    }

    @Test
    fun bandEnergies() {
        val st = MusicState()
        // 80 Hz with a quiet 6 kHz tone: bass high, highs (onsets in the highs) low, the 80 Hz band on top
        run(3.0, { i -> (0.5 * sin(2 * PI * 80 * i / sr) + 0.01 * sin(2 * PI * 6000 * i / sr)).toFloat() }) { a, _ -> a.publish(st) }
        val low = st.bands.indices.maxByOrNull { st.bands[it] }!!
        println("80 Hz: bass ${st.bass}, level ${st.level}, bands ${st.bands.joinToString { "%.2f".format(it) }}")
        assertTrue(low <= 2)
        assertTrue(st.bass > 0.5f)
        assertTrue(st.level > 0.8f)
        // a tone sweeping up: the band on top moves up
        val tops = ArrayList<Int>()
        run(4.0, { i ->
            val t = i / sr.toDouble()
            val f = 60.0 * Math.pow(2.0, t * 2.0)
            (0.3 * sin(2 * PI * 60.0 * (Math.pow(2.0, t * 2.0) - 1) / (2.0 * Math.log(2.0)))).toFloat().also { _ -> f }
        }) { a, t ->
            if ((t * 100).toLong() % 25 == 0L) {
                a.publish(st)
                tops.add(st.bands.indices.maxByOrNull { st.bands[it] }!!)
            }
        }
        println("sweep: top band every 0.25 s: $tops")
        assertTrue(tops.zipWithNext().count { (x, y) -> y < x - 1 } == 0)
        assertTrue(tops.last() >= MusicAnalyzer.BANDS - 4)
    }

    @Test
    fun autoGainUsesTheRangeInAQuietRoomAndAtAParty() {
        val quiet = MusicState()
        val loud = MusicState()
        val maxQuiet = FloatArray(1)
        val maxLoud = FloatArray(1)
        run(12.0, { i -> SyntheticBeat(gain = 0.04).sample(i) }) { a, t -> a.publish(quiet); if (t > 8) maxQuiet[0] = maxOf(maxQuiet[0], quiet.bass) }
        run(12.0, { i -> SyntheticBeat(gain = 1.0).sample(i) }) { a, t -> a.publish(loud); if (t > 8) maxLoud[0] = maxOf(maxLoud[0], loud.bass) }
        println("bass peaks: quiet ${maxQuiet[0]}, loud ${maxLoud[0]}; levels dB ${quiet.levelDb} / ${loud.levelDb}")
        assertTrue(maxQuiet[0] > 0.8f && maxLoud[0] > 0.8f)
        assertTrue(!quiet.silent && !loud.silent)
    }

    @Test
    fun allocatesNothingPerBlock() {
        val beat = SyntheticBeat()
        val a = MusicAnalyzer(sr)
        val st = MusicState()
        val buf = ShortArray(480)
        var pos = 0L
        fun feed(seconds: Int) {
            repeat(seconds * 100) {
                beat.render(buf, 0, pos, buf.size)
                a.process(buf, 0, buf.size)
                a.publish(st)
                pos += buf.size
            }
        }
        feed(10) // warm up (JIT)
        val mx = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val id = Thread.currentThread().id
        val before = mx.getThreadAllocatedBytes(id)
        val t0 = System.nanoTime()
        feed(30)
        val ms = (System.nanoTime() - t0) / 1e6
        val bytes = mx.getThreadAllocatedBytes(id) - before
        // checksum, so nothing is optimized away
        println("30 s of audio analysed in %.0f ms (%.1f%% of real time), %d bytes allocated, checksum %.3f".format(ms, ms / 300, bytes, st.bpm + st.bass + st.bands.sum()))
        assertTrue("allocated $bytes bytes", bytes < 4096)
        assertTrue(abs(st.bpm - 124f) < 1f)
    }
}
