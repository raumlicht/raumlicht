package de.soerface.raumlicht.music

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Real recordings for the music tests, kept outside the repository (copyrighted audio is never
 * committed): a folder with `<name>.wav` (16-bit PCM, mono, 48 kHz) and `<name>.beats.txt` (one
 * reference beat time in s per line, from an offline beat tracker). The folder comes from the
 * system property `raumlicht.testAudio` or the environment variable `RAUMLICHT_TEST_AUDIO`;
 * without it the tests that need it are skipped.
 */
object RealAudio {
    fun dir(): File? {
        val p = System.getProperty("raumlicht.testAudio") ?: System.getenv("RAUMLICHT_TEST_AUDIO") ?: return null
        return File(p).takeIf { it.isDirectory }
    }

    class Track(val name: String, val sampleRate: Int, val samples: ShortArray, val beats: DoubleArray) {
        val seconds: Double get() = samples.size / sampleRate.toDouble()

        /** The reference tempo around [t] (median beat interval within ±4 s), NaN where there are too few beats. */
        fun tempoAt(t: Double): Double {
            var lo = beats.binarySearch(t - 4.0).let { if (it < 0) -it - 1 else it }
            val hi = beats.binarySearch(t + 4.0).let { if (it < 0) -it - 1 else it }
            if (hi - lo < 5) return Double.NaN
            val ibi = DoubleArray(hi - lo - 1) { beats[lo + it + 1] - beats[lo + it] }
            ibi.sort()
            lo = 0
            return 60.0 / ibi[ibi.size / 2]
        }
    }

    /** The tracks of [dir] that have reference beats, sorted by name ([only]: names to keep, if given). */
    fun tracks(dir: File, only: Set<String>? = null): List<String> =
        (dir.listFiles() ?: emptyArray()).filter { it.name.endsWith(".wav") && File(dir, it.name.removeSuffix(".wav") + ".beats.txt").isFile }
            .map { it.name.removeSuffix(".wav") }.filter { only == null || it in only }.sorted()

    fun load(dir: File, name: String): Track {
        val (sr, pcm) = readWav(File(dir, "$name.wav"))
        val beats = File(dir, "$name.beats.txt").readLines().mapNotNull { it.trim().toDoubleOrNull() }.toDoubleArray()
        return Track(name, sr, pcm, beats)
    }

    fun writeWav(f: File, sr: Int, pcm: ShortArray) {
        val bb = ByteBuffer.allocate(44 + pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + pcm.size * 2).put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(sr).putInt(sr * 2).putShort(2).putShort(16)
        bb.put("data".toByteArray()).putInt(pcm.size * 2)
        for (s in pcm) bb.putShort(s)
        f.writeBytes(bb.array())
    }

    /** 16-bit PCM WAV (mono, or the first channel). */
    fun readWav(f: File): Pair<Int, ShortArray> {
        RandomAccessFile(f, "r").use { raf ->
            val bytes = ByteArray(raf.length().toInt())
            raf.readFully(bytes)
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE") { "$f: not a WAV" }
            var pos = 12
            var sr = 0
            var channels = 1
            var bits = 16
            while (pos + 8 <= bytes.size) {
                val id = String(bytes, pos, 4)
                val len = bb.getInt(pos + 4)
                val body = pos + 8
                when (id) {
                    "fmt " -> {
                        channels = bb.getShort(body + 2).toInt()
                        sr = bb.getInt(body + 4)
                        bits = bb.getShort(body + 14).toInt()
                    }
                    "data" -> {
                        require(bits == 16) { "$f: $bits bit" }
                        val n = minOf(len, bytes.size - body) / (2 * channels)
                        val out = ShortArray(n) { bb.getShort(body + it * 2 * channels) }
                        return sr to out
                    }
                }
                pos = body + len + (len and 1)
            }
            error("$f: no data")
        }
    }
}

/**
 * How a phone hears music at a party: [phone] adds a small speaker's and the room's colour
 * (high-pass ~120 Hz, low-pass ~8 kHz, a presence bump), reverb and the phone's automatic gain
 * control; [snrDb] crowd noise (pink noise, babble, claps and clinks) at that signal-to-noise
 * ratio; [volume] slow (±10 dB, 41 s) and abrupt (steps every 17 s, -16..+10 dB) volume changes;
 * [clip] drives the input into clipping.
 */
data class Degradation(
    val name: String,
    val phone: Boolean = false,
    val snrDb: Double = Double.POSITIVE_INFINITY,
    val volume: Boolean = false,
    val clip: Boolean = false,
) {
    companion object {
        val ALL = listOf(
            Degradation("clean"),
            Degradation("phone", phone = true),
            Degradation("phone+20dB", phone = true, snrDb = 20.0),
            Degradation("phone+10dB", phone = true, snrDb = 10.0),
            Degradation("phone+5dB", phone = true, snrDb = 5.0),
            Degradation("phone+0dB", phone = true, snrDb = 0.0),
            /** The "moderate party": 10 dB SNR, volume changes, clipping. */
            Degradation("party", phone = true, snrDb = 10.0, volume = true, clip = true),
        )
    }
}

/** Streams a [Degradation] of a track: [render] writes 16-bit samples like a microphone would. */
class PhoneMic(private val track: RealAudio.Track, private val d: Degradation, seed: Long = 1) {
    private val sr = track.sampleRate
    private val noiseGain: Double
    private val musicGain: Double
    private var chain = Chain(sr, d, seed)

    init {
        // pass 1: the levels of the coloured music and of the crowd, for the SNR and the base level
        var m = 0.0
        var n = 0.0
        val c = Chain(sr, d, seed)
        for (s in track.samples) {
            val x = c.music(s / 32768.0)
            m += x * x
            if (d.snrDb.isFinite()) { val y = c.crowd(); n += y * y }
        }
        val count = track.samples.size.coerceAtLeast(1)
        val mRms = sqrt(m / count)
        val nRms = sqrt(n / count)
        // music at -20 dBFS RMS (plus the noise), before volume changes and gain control
        val target = 0.1
        if (d.snrDb.isFinite() && nRms > 0) {
            val nTarget = mRms * 10.0.pow(-d.snrDb / 20)
            val total = sqrt(mRms * mRms + nTarget * nTarget)
            musicGain = target / total
            noiseGain = nTarget / nRms * musicGain
        } else {
            musicGain = if (mRms > 0) target / mRms else 1.0
            noiseGain = 0.0
        }
    }

    /** Samples [from] until [from] + [count] into [out] (call in order, from 0). */
    fun render(out: ShortArray, from: Int, count: Int) {
        for (k in 0 until count) {
            val i = from + k
            val t = i / sr.toDouble()
            var y = musicGain * chain.music(track.samples[i] / 32768.0)
            if (noiseGain > 0) y += noiseGain * chain.crowd()
            if (d.volume) y *= 10.0.pow(volumeDb(t) / 20)
            if (d.phone) y = chain.agc(y)
            if (d.clip) y = (y * 2.0).coerceIn(-0.3, 0.3)
            out[k] = (y * 32767).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    companion object {
        private val STEPS = doubleArrayOf(0.0, -10.0, 6.0, -16.0, 2.0, -6.0, 10.0, -12.0)

        /** Slow (±10 dB, 41 s) plus abrupt (every 17 s) volume changes, dB. */
        fun volumeDb(t: Double): Double = 10 * sin(2 * PI * t / 41) + STEPS[((t / 17).toInt()) % STEPS.size]
    }

    /** The filters and generators (state), one per pass. */
    private class Chain(val sr: Int, val d: Degradation, seed: Long) {
        val rnd = Random(seed)
        // small speaker + phone mic: 4th-order high-pass at 120 Hz, 2nd-order low-pass at 8 kHz, +4 dB at 2.5 kHz
        val hp1 = Biquad.highpass(sr, 120.0, 0.54)
        val hp2 = Biquad.highpass(sr, 120.0, 1.31)
        val lp = Biquad.lowpass(sr, 8000.0, 0.707)
        val presence = Biquad.peaking(sr, 2500.0, 1.0, 4.0)
        val reverb = Reverb(sr)

        fun music(x: Double): Double {
            if (!d.phone) return x
            val c = presence.p(lp.p(hp2.p(hp1.p(x))))
            return c + 0.35 * reverb.p(c)
        }

        // --- crowd noise
        private var b0 = 0.0; private var b1 = 0.0; private var b2 = 0.0; private var b3 = 0.0; private var b4 = 0.0; private var b5 = 0.0; private var b6 = 0.0
        private val voices = List(6) { Voice(sr, rnd) }
        private val clapHp = Biquad.highpass(sr, 900.0, 0.7)
        private var clapLeft = 0
        private var clapAmp = 0.0
        private var clapLen = 1

        fun crowd(): Double {
            val w = rnd.nextGaussian()
            // pink noise (Paul Kellet's filter)
            b0 = 0.99886 * b0 + w * 0.0555179; b1 = 0.99332 * b1 + w * 0.0750759; b2 = 0.96900 * b2 + w * 0.1538520
            b3 = 0.86650 * b3 + w * 0.3104856; b4 = 0.55000 * b4 + w * 0.5329522; b5 = -0.7616 * b5 - w * 0.0168980
            val pink = (b0 + b1 + b2 + b3 + b4 + b5 + b6 + w * 0.5362) * 0.11
            b6 = w * 0.115926
            var babble = 0.0
            for (v in voices) babble += v.next()
            // claps, clinks: short bursts at random times (~0.7 per second)
            if (clapLeft <= 0 && rnd.nextDouble() < 0.7 / sr) {
                clapLen = (sr * (0.005 + 0.02 * rnd.nextDouble())).toInt()
                clapLeft = clapLen
                clapAmp = 0.5 + 2.0 * rnd.nextDouble()
            }
            var clap = 0.0
            if (clapLeft > 0) {
                clap = clapHp.p(rnd.nextGaussian() * clapAmp * clapLeft / clapLen)
                clapLeft--
            } else clapHp.p(0.0)
            return 0.6 * pink + 0.5 * babble + 0.4 * clap
        }

        // --- the phone's automatic gain control: towards -20 dBFS, fast attack, slow release, -10..+30 dB
        private var env = 0.01
        private var gain = 1.0
        private val att = exp(-1.0 / (0.005 * sr))
        private val rel = exp(-1.0 / (0.6 * sr))
        private val gainRate = 1 - exp(-1.0 / (0.03 * sr))

        fun agc(x: Double): Double {
            val p = x * x
            env = if (p > env) p + (env - p) * att else p + (env - p) * rel
            val want = (0.1 / sqrt(env + 1e-12)).coerceIn(10.0.pow(-10.0 / 20), 10.0.pow(30.0 / 20))
            gain += (want - gain) * gainRate
            return x * gain
        }
    }

    /** One talking voice: a buzz (100-240 Hz) and breath through two formants, in syllables and pauses. */
    private class Voice(val sr: Int, val rnd: Random) {
        val f0 = 100 + 140 * rnd.nextDouble()
        var phase = 0.0
        var left = 0
        var on = false
        var amp = 0.0
        val f1 = Biquad.bandpass(sr, 700.0, 4.0)
        val f2 = Biquad.bandpass(sr, 1800.0, 6.0)
        val ampRate = 1 - exp(-1.0 / (0.012 * sr))
        var vib = rnd.nextDouble() * 2 * PI

        fun next(): Double {
            if (--left <= 0) {
                on = !on
                left = (sr * if (on) 0.08 + 0.22 * rnd.nextDouble() else 0.04 + 0.35 * rnd.nextDouble()).toInt()
                if (on) {
                    f1.set(Biquad.bandpass(sr, 400.0 + 500 * rnd.nextDouble(), 4.0))
                    f2.set(Biquad.bandpass(sr, 1000.0 + 1500 * rnd.nextDouble(), 6.0))
                }
            }
            amp += ((if (on) 1.0 else 0.0) - amp) * ampRate
            vib += 2 * PI * 5.0 / sr
            phase += f0 * (1 + 0.03 * sin(vib)) / sr
            phase -= kotlin.math.floor(phase)
            val src = 0.7 * (2 * phase - 1) + 0.3 * rnd.nextGaussian()
            return (f1.p(src) + 0.6 * f2.p(src)) * amp
        }
    }
}

/** A biquad (RBJ cookbook), transposed direct form II. */
class Biquad(var b0: Double, var b1: Double, var b2: Double, var a1: Double, var a2: Double) {
    private var z1 = 0.0
    private var z2 = 0.0

    fun p(x: Double): Double {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }

    fun set(o: Biquad) { b0 = o.b0; b1 = o.b1; b2 = o.b2; a1 = o.a1; a2 = o.a2 }

    companion object {
        private fun make(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) = Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)

        fun lowpass(sr: Int, f: Double, q: Double): Biquad {
            val w = 2 * PI * f / sr; val al = sin(w) / (2 * q); val c = cos(w)
            return make((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + al, -2 * c, 1 - al)
        }

        fun highpass(sr: Int, f: Double, q: Double): Biquad {
            val w = 2 * PI * f / sr; val al = sin(w) / (2 * q); val c = cos(w)
            return make((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al)
        }

        /** Band-pass with 0 dB peak gain. */
        fun bandpass(sr: Int, f: Double, q: Double): Biquad {
            val w = 2 * PI * f / sr; val al = sin(w) / (2 * q); val c = cos(w)
            return make(al, 0.0, -al, 1 + al, -2 * c, 1 - al)
        }

        fun peaking(sr: Int, f: Double, q: Double, db: Double): Biquad {
            val a = 10.0.pow(db / 40); val w = 2 * PI * f / sr; val al = sin(w) / (2 * q); val c = cos(w)
            return make(1 + al * a, -2 * c, 1 - al * a, 1 + al / a, -2 * c, 1 - al / a)
        }
    }
}

/** A small room (Schroeder: four damped combs, two all-passes, RT60 ~0.7 s), wet signal only. */
class Reverb(sr: Int) {
    private val combs = doubleArrayOf(0.0297, 0.0371, 0.0411, 0.0437).map { Comb((it * sr).toInt(), 10.0.pow(-3 * it / 0.7)) }
    private val aps = doubleArrayOf(0.005, 0.0017).map { AllPass((it * sr).toInt(), 0.7) }
    private val pre = DoubleArray((0.012 * sr).toInt())
    private var prePos = 0

    fun p(x: Double): Double {
        val d = pre[prePos]
        pre[prePos] = x
        prePos = (prePos + 1) % pre.size
        var y = 0.0
        for (c in combs) y += c.p(d)
        y *= 0.25
        for (a in aps) y = a.p(y)
        return y
    }

    private class Comb(n: Int, val g: Double) {
        val buf = DoubleArray(n); var pos = 0; var lp = 0.0
        fun p(x: Double): Double {
            val y = buf[pos]
            lp = 0.6 * y + 0.4 * lp
            buf[pos] = x + g * lp
            pos = (pos + 1) % buf.size
            return y
        }
    }

    private class AllPass(n: Int, val g: Double) {
        val buf = DoubleArray(n); var pos = 0
        fun p(x: Double): Double {
            val b = buf[pos]
            val y = -x + b
            buf[pos] = x + g * b
            pos = (pos + 1) % buf.size
            return y
        }
    }
}
