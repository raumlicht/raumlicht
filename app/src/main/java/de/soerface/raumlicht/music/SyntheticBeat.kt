package de.soerface.raumlicht.music

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sin

/**
 * A synthetic dance beat (generated, no recording): kick on every beat, snare on 2 and 4, hi-hats
 * on the eighths (the off-beat ones delayed by [swing]), an off-beat bass note and a quiet pad,
 * plus white [noise]. For the demo rooms (music reaction without a microphone) and the tests.
 *
 * Stateless per sample ([render] can start anywhere), so the true beat times are known exactly:
 * [beatTime]. Optionally the tempo changes to [bpm2] at [changeAt] s (on a beat), and [silences]
 * (start, end in s) are quiet but for a faint noise floor.
 */
class SyntheticBeat(
    val sampleRate: Int = 48000,
    val bpm: Double = 124.0,
    val swing: Double = 0.0,
    /** Noise amplitude (RMS of the white noise; the beat peaks at about 0.8). */
    val noise: Double = 0.0,
    val changeAt: Double = Double.NaN,
    val bpm2: Double = bpm,
    val silences: List<Pair<Double, Double>> = emptyList(),
    /** Overall gain (a quiet room or a party). */
    val gain: Double = 1.0,
    /** Breakdowns (start, end in s; from the beat at or after start): no kick, snare or bass, only hi-hats and the pad. */
    val breaks: List<Pair<Double, Double>> = emptyList(),
) {
    private val period = 60.0 / bpm
    private val period2 = 60.0 / bpm2
    /** The tempo change, moved onto the first beat at or after [changeAt]. */
    private val changeBeat: Long = if (changeAt.isNaN()) Long.MAX_VALUE else kotlin.math.ceil(changeAt / period - 1e-9).toLong()
    private val changeTime = if (changeAt.isNaN()) Double.POSITIVE_INFINITY else changeBeat * period

    /** Time of beat [n] (beat 0 at 0 s), s. */
    fun beatTime(n: Long): Double = if (n <= changeBeat) n * period else changeTime + (n - changeBeat) * period2

    /** Index of the last beat at or before [t]. */
    fun beatAt(t: Double): Long = if (t < changeTime) floor(t / period).toLong() else changeBeat + floor((t - changeTime) / period2).toLong()

    /** Beat period at [t], s. */
    fun periodAt(t: Double): Double = if (t < changeTime) period else period2

    /** True beat times in [from, to). */
    fun beats(from: Double, to: Double): List<Double> {
        val out = ArrayList<Double>()
        var n = beatAt(from).coerceAtLeast(0)
        while (true) {
            val t = beatTime(n)
            if (t >= to) break
            if (t >= from && !isSilent(t)) out.add(t)
            n++
        }
        return out
    }

    fun isSilent(t: Double): Boolean = silences.any { t >= it.first && t < it.second }

    /** Writes [count] samples starting at sample [start] into [out] from [offset]. */
    fun render(out: FloatArray, offset: Int, start: Long, count: Int) {
        for (i in 0 until count) out[offset + i] = sample(start + i)
    }

    /** 16-bit PCM version of [render] (clipped). */
    fun render(out: ShortArray, offset: Int, start: Long, count: Int) {
        for (i in 0 until count) out[offset + i] = (sample(start + i) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
    }

    fun sample(index: Long): Float {
        val t = index / sampleRate.toDouble()
        val nz = noise * hashNoise(index * 7 + 3) * 3.464
        if (isSilent(t)) return (0.0005 * hashNoise(index)).toFloat()
        val n = beatAt(t)
        val b = beatTime(n)
        val p = periodAt(t)
        val tau = t - b
        var x = 0.0
        // sections change on beats (what was playing at the beat plays to its end)
        val drums = breaks.none { b + 1e-9 >= it.first && b < it.second }
        // kick: a sine falling from 150 to 50 Hz with a click
        if (drums) x += 0.55 * exp(-tau / 0.22) * sin(2 * PI * (50 * tau + 100 * 0.03 * (1 - exp(-tau / 0.03))))
        if (drums && tau < 0.002) x += 0.25 * (1 - tau / 0.002)
        // snare on 2 and 4
        if (drums && Math.floorMod(n, 2L) == 1L) {
            x += exp(-tau / 0.1) * (0.18 * hashNoise(index * 3 + 1) + 0.12 * sin(2 * PI * 190 * tau))
        }
        // hi-hats on the eighths, the off-beat ones swung (a third of the way to the next sixteenth at swing 1)
        val off = p / 2 * (1 + swing / 3)
        val hatTau = if (tau >= off) tau - off else tau
        x += 0.1 * exp(-hatTau / 0.025) * (hashNoise(index) - hashNoise(index - 1))
        // bass: an off-beat note (A1)
        if (drums && tau >= off) {
            val bt = tau - off
            x += 0.16 * exp(-bt / 0.14) * (1 - exp(-bt / 0.005)) * sawish(55.0 * bt)
        }
        // pad: a quiet A major chord, swelling over two bars
        val swell = 0.5 + 0.5 * sin(2 * PI * t / (8 * p))
        x += 0.03 * swell * (sin(2 * PI * 220 * t) + sin(2 * PI * 277.18 * t) + sin(2 * PI * 329.63 * t))
        return ((x * gain) + nz).toFloat()
    }

    /** A soft saw (first three harmonics) of phase [cycles]. */
    private fun sawish(cycles: Double): Double {
        val a = 2 * PI * cycles
        return sin(a) + 0.5 * sin(2 * a) + 0.33 * sin(3 * a)
    }

    companion object {
        /** Deterministic white noise, uniform in -0.5..0.5 (RMS 0.29), per sample index. */
        fun hashNoise(i: Long): Double {
            var h = i * -7046029254386353131L
            h = h xor (h ushr 29)
            h *= -4658895280553007687L
            h = h xor (h ushr 32)
            return ((h ushr 11).toDouble() / (1L shl 53).toDouble()) - 0.5
        }
    }
}
