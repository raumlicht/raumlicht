package de.soerface.raumlicht.music

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/**
 * Synthetic test music, rendered once into a buffer: drums, bass line, chord stabs and noise on a
 * 16th-note grid, with tempo changes and a volume envelope, so beat detection can be measured
 * against exact kick times ([kicks]); snares ([snares]) count as acceptable beats too.
 */
class TestTrack(
    val seconds: Double,
    /** (start time s, BPM): the tempo from that time on (on the next 16th). */
    tempo: List<Pair<Double, Double>> = listOf(0.0 to 124.0),
    /** First note at this time (before: only the room noise). */
    val start: Double = 0.0,
    /** 16th steps (0..15) of a bar with a kick. */
    kick: Set<Int> = setOf(0, 4, 8, 12),
    snare: Set<Int> = setOf(4, 12),
    /** 16th steps with a closed hi-hat; [hatGain] its level (the kick peaks at ~0.8). */
    hats: Set<Int> = setOf(2, 6, 10, 14),
    hatGain: Double = 0.1,
    openHats: Set<Int> = emptySet(),
    /** 16th steps with a bass note; [bassGain] its level. */
    bass: Set<Int> = setOf(2, 6, 10, 14),
    bassGain: Double = 0.16,
    /** 16th steps with a chord stab (mid frequencies, sharp attack). */
    stabs: Set<Int> = emptySet(),
    stabGain: Double = 0.12,
    /** A soft kick (an 808-like sine drop, no click). */
    softKick: Boolean = false,
    /** White noise RMS (on top, not enveloped). */
    val noise: Double = 0.0,
    /** Room noise floor RMS (always). */
    val floor: Double = 0.0003,
    /** Gain in dB over time. */
    val gainDb: (Double) -> Double = { 0.0 },
    val sampleRate: Int = 48000,
) {
    val kicks = ArrayList<Double>()
    val snares = ArrayList<Double>()
    val buffer = FloatArray((seconds * sampleRate).toInt())

    init {
        var t = start
        var step = 0L
        val changes = tempo.sortedBy { it.first }
        fun bpmAt(x: Double) = changes.last { it.first <= x + 1e-9 }.second
        while (t < seconds) {
            val s = Math.floorMod(step, 16L).toInt()
            val bpm = bpmAt(t)
            val sixteenth = 60.0 / bpm / 4
            if (s in kick) { kicks += t; if (softKick) add(t, ::softKickAt) else add(t, ::kickAt) }
            if (s in snare) { snares += t; add(t, ::snareAt) }
            if (s in hats) add(t) { tau, i -> hatGain * exp(-tau / 0.025) * hp(i) }
            if (s in openHats) add(t) { tau, i -> hatGain * 0.8 * exp(-tau / 0.15) * hp(i) }
            if (s in bass) {
                val f = BASS_NOTES[Math.floorMod(step * 7 / 3, BASS_NOTES.size.toLong()).toInt()]
                add(t) { tau, _ -> bassGain * exp(-tau / 0.14) * (1 - exp(-tau / 0.005)) * sawish(f * tau) }
            }
            if (s in stabs) {
                val root = CHORDS[Math.floorMod(step / 16, CHORDS.size.toLong()).toInt()]
                add(t) { tau, _ ->
                    val env = stabGain * exp(-tau / 0.18) * (1 - exp(-tau / 0.003))
                    env * (sin(2 * PI * root * tau) + sin(2 * PI * root * 1.26 * tau) + sin(2 * PI * root * 1.5 * tau) + 0.5 * sin(4 * PI * root * tau)) / 2
                }
            }
            t += sixteenth
            step++
        }
        for (i in buffer.indices) {
            val x = i / sampleRate.toDouble()
            val g = 10.0.pow(gainDb(x) / 20)
            buffer[i] = (buffer[i] * g + noise * 3.464 * SyntheticBeat.hashNoise(i * 7L + 3) + floor * 3.464 * SyntheticBeat.hashNoise(i * 13L + 5)).toFloat()
        }
    }

    private fun add(at: Double, f: (Double, Long) -> Double) {
        val i0 = (at * sampleRate).toLong()
        val len = (0.6 * sampleRate).toInt()
        for (k in 0 until len) {
            val i = i0 + k
            if (i >= buffer.size) break
            val tau = (i - at * sampleRate) / sampleRate
            if (tau < 0) continue
            buffer[i.toInt()] += f(tau, i).toFloat()
        }
    }

    private fun kickAt(tau: Double, i: Long): Double {
        var x = 0.55 * exp(-tau / 0.22) * sin(2 * PI * (50 * tau + 100 * 0.03 * (1 - exp(-tau / 0.03))))
        if (tau < 0.002) x += 0.25 * (1 - tau / 0.002)
        return x
    }

    private fun softKickAt(tau: Double, i: Long): Double =
        0.6 * exp(-tau / 0.35) * (1 - exp(-tau / 0.004)) * sin(2 * PI * (45 * tau + 40 * 0.04 * (1 - exp(-tau / 0.04))))

    private fun snareAt(tau: Double, i: Long): Double =
        exp(-tau / 0.1) * (0.18 * SyntheticBeat.hashNoise(i * 3 + 1) + 0.12 * sin(2 * PI * 190 * tau))

    private fun hp(i: Long) = SyntheticBeat.hashNoise(i) - SyntheticBeat.hashNoise(i - 1)

    private fun sawish(cycles: Double): Double {
        val a = 2 * PI * cycles
        return sin(a) + 0.5 * sin(2 * a) + 0.33 * sin(3 * a)
    }

    companion object {
        val BASS_NOTES = doubleArrayOf(55.0, 41.2, 49.0, 55.0, 61.7, 73.4, 65.4)
        val CHORDS = doubleArrayOf(261.6, 220.0, 349.2, 293.7)
    }
}

/** Beat detection measured on a [TestTrack]. */
class DetectionResult(
    val name: String,
    /** True kicks considered. */
    val kicks: Int,
    /** Detection delay of each kick found (trigger time - kick time), s. */
    val delays: List<Double>,
    /** Triggers near neither a kick nor a snare. */
    val falseTriggers: Int,
    /** Triggers on a snare without a kick. */
    val snareTriggers: Int,
    /** Delay of the first kick's trigger, s (NaN if missed). */
    val firstDelay: Double,
    val triggers: List<Double>,
) {
    val recall: Double get() = if (kicks == 0) 1.0 else delays.size.toDouble() / kicks
    val meanDelay: Double get() = delays.average()
    val maxDelay: Double get() = delays.maxOrNull() ?: Double.NaN
    override fun toString() = "%-34s recall %5.1f %% (%d/%d), false %d, on snares %d, delay mean %.1f ms max %.1f ms, first kick %s"
        .format(name, recall * 100, delays.size, kicks, falseTriggers, snareTriggers, meanDelay * 1000, maxDelay * 1000,
            if (firstDelay.isNaN()) "missed" else "%.1f ms".format(firstDelay * 1000))

    companion object {
        /** A trigger in [kick - EARLY, kick + LATE] finds the kick. */
        const val EARLY = 0.02
        const val LATE = 0.05

        /**
         * Feeds [track] to a new analyzer in 10 ms blocks; [from]..[to]: kicks counted in this time.
         * [each] after every block, with the analyzer and the time.
         */
        fun run(name: String, track: TestTrack, from: Double = 0.0, to: Double = track.seconds, each: (MusicAnalyzer, Double) -> Unit = { _, _ -> }): DetectionResult {
            val a = MusicAnalyzer(track.sampleRate)
            val block = track.sampleRate / 100
            val triggers = ArrayList<Double>()
            var seen = 0L
            var pos = 0
            while (pos + block <= track.buffer.size) {
                a.process(track.buffer, pos, block)
                pos += block
                if (a.triggers != seen) { seen = a.triggers; triggers += a.lastTrigger }
                each(a, pos / track.sampleRate.toDouble())
            }
            return evaluate(name, track.kicks, track.snares, triggers, from, to)
        }

        fun evaluate(name: String, kicks: List<Double>, snares: List<Double>, triggers: List<Double>, from: Double, to: Double): DetectionResult {
            val ks = kicks.filter { it >= from && it < to - LATE }
            val delays = ArrayList<Double>()
            var first = Double.NaN
            for ((n, k) in ks.withIndex()) {
                val t = triggers.firstOrNull { it >= k - EARLY && it <= k + LATE } ?: continue
                delays += t - k
                if (n == 0) first = t - k
            }
            var falseT = 0
            var snareT = 0
            for (t in triggers) {
                if (t < from || t >= to) continue
                if (kicks.any { t >= it - EARLY && t <= it + LATE }) continue
                if (snares.any { t >= it - EARLY && t <= it + LATE }) snareT++ else falseT++
            }
            return DetectionResult(name, ks.size, delays, falseT, snareT, first, triggers)
        }
    }
}
