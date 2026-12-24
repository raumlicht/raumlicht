package de.soerface.raumlicht.music

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Listens to audio (mono, any sample rate around 44.1/48 kHz) and follows the music: level,
 * bass, highs and [BANDS] spectrum bands (each normalized by a slow auto-gain, so a quiet room
 * and a party both use the whole range), onsets, the tempo and a beat clock that predicts the
 * upcoming beats.
 *
 * Pure Kotlin, fed block by block ([process]); it allocates nothing per block. Not thread safe:
 * one thread feeds it; [publish] copies the results for another thread (see [MusicState]).
 *
 * How:
 * - FFT of [fftSize] samples (Hann window) every [hop] samples (~5 ms at 48 kHz).
 * - Onset strength for the tempo ([BeatTracker]): the energy in [ODF_BANDS] log-spaced bands,
 *   each relative to its own recent average (adaptive whitening: the volume, the phone's gain
 *   control and the colour of speaker and microphone do not matter), log-compressed
 *   (ln(e / mean + [ODF_FLOOR])), its rise against [ODF_LAG] frames before, averaged over the bands.
 *   A steady noise (a crowd) barely rises; the beat does, in many bands at once.
 * - Tempo, beat clock and bars: [BeatTracker].
 * - Onsets ([onsets]): local maxima of the spectral flux above an adaptive threshold.
 * - Reactive beat triggers (the first beats, before the tempo is known): [BeatDetector].
 * - Silence: the level below [SILENCE_DB] dBFS for a second; then the beat unlocks.
 */
class MusicAnalyzer(
    val sampleRate: Int,
    val fftSize: Int = 1024,
    val hop: Int = if (sampleRate > 30000) 256 else 128,
    tuning: BeatDetector.Tuning = BeatDetector.Tuning(),
) {
    /** Analysis frames per second. */
    val fps: Double = sampleRate.toDouble() / hop

    private val fft = Fft(fftSize)
    private val window = FloatArray(fftSize) { (0.5 - 0.5 * cos(2.0 * PI * it / fftSize)).toFloat() }
    private val ring = FloatArray(fftSize)
    private var ringPos = 0
    private var pending = 0
    /** Samples consumed so far. */
    var samples: Long = 0
        private set
    private val re = FloatArray(fftSize)
    private val im = FloatArray(fftSize)
    // --- the short spectrum for the beat triggers (newest FAST_FFT samples)
    private val fastN = minOf(FAST_FFT, fftSize)
    private val fastFft = Fft(fastN)
    private val fastWindow = FloatArray(fastN) { (0.5 - 0.5 * cos(2.0 * PI * it / fastN)).toFloat() }
    private val fastRe = FloatArray(fastN)
    private val fastIm = FloatArray(fastN)
    private val fastMag = FloatArray(fastN / 2 + 1)
    /** Reactive beat triggers (see [BeatDetector]). */
    private val detector = BeatDetector(sampleRate.toDouble() / hop, sampleRate.toFloat() / fastN, fastN / 2 + 1, tuning)
    /** Tempo, beat clock, bars. */
    private val tracker = BeatTracker(fps)
    private val nBins = fftSize / 2 + 1
    private val logMag = FloatArray(nBins)
    private val prevLog = FloatArray(nBins)
    private val power = FloatArray(nBins)
    private val binHz = sampleRate.toFloat() / fftSize

    private val bassLo = binOf(BASS_LO_HZ).coerceAtLeast(1)
    private val bassHi = binOf(BASS_HI_HZ).coerceAtLeast(bassLo + 1)
    private val midHi = binOf(MID_HI_HZ)
    private val highHi = binOf(HIGH_HI_HZ).coerceAtMost(nBins)
    private val lowFluxHi = binOf(LOW_FLUX_HZ).coerceAtLeast(bassLo + 1)
    /** Top bin of the beat triggers' low (kick) band in the long spectrum. */
    private val lowTop = ((140f / binHz).toInt()).coerceAtLeast(1)

    /** Spectrum bands: bins [bandLo], [bandHi) per band, log-spaced, at least one bin each. */
    private val bandLo = IntArray(BANDS)
    private val bandHi = IntArray(BANDS)

    /** Onset strength bands (for the tempo): bins [odfLo], [odfHi), their slow mean and last log levels. */
    private val odfLo = IntArray(ODF_BANDS)
    private val odfHi = IntArray(ODF_BANDS)
    private val odfRef = FloatArray(ODF_BANDS)
    private val odfLog = Array(ODF_LAG + 1) { FloatArray(ODF_BANDS) }
    private var odfFrames = 0L
    /** The bands below [PHASE_TOP_HZ], and their onset strength (for the beat phase). */
    private val phaseBands = (0 until ODF_BANDS).count { b -> ODF_LO_HZ * (ODF_HI_HZ / ODF_LO_HZ).pow((b + 0.5f) / ODF_BANDS) < PHASE_TOP_HZ }
    private var phaseOnset = 0f
    private val odfRefRate = (1.0 / (ODF_REF_SECONDS * sampleRate / hop)).toFloat()

    init {
        var prevBin = 0
        for (b in 0 until ODF_BANDS) {
            val lo = maxOf(binOf(ODF_LO_HZ * (ODF_HI_HZ / ODF_LO_HZ).pow(b.toFloat() / ODF_BANDS)), 1, prevBin)
            val hi = maxOf(binOf(ODF_LO_HZ * (ODF_HI_HZ / ODF_LO_HZ).pow((b + 1f) / ODF_BANDS)), lo + 1).coerceAtMost(nBins)
            odfLo[b] = lo
            odfHi[b] = hi
            prevBin = hi
        }
        var prev = 1
        for (b in 0 until BANDS) {
            val hiHz = SPECTRUM_LO_HZ * (SPECTRUM_HI_HZ / SPECTRUM_LO_HZ).pow((b + 1f) / BANDS)
            val lo = prev
            val hi = binOf(hiHz).coerceAtLeast(lo + 1).coerceAtMost(nBins)
            bandLo[b] = lo
            bandHi[b] = hi
            prev = hi
        }
    }

    private fun binOf(hz: Float): Int = (hz / binHz + 0.5f).toInt()

    // --- spectral flux history (ring) for the onsets
    private val thrLen = (0.4 * fps).toInt().coerceAtLeast(4)
    private val odfLen = thrLen + 4
    private val odf = FloatArray(odfLen)
    private var frames: Long = 0
    private var odfMean = 0f
    private var onsetNow = 0f

    // --- onsets
    var onsets: Long = 0
        private set
    /** Stream time of the last onset, s. */
    var lastOnset: Double = Double.NEGATIVE_INFINITY
        private set
    private var odfPrev = 0f
    /** Slowly falling maximum of the onset strength: onsets must reach a part of it. */
    private var odfPeak = 0f
    private var odfPrev2 = 0f

    // --- levels (dB) and their auto-gain references
    private var levelDb = -120f
    private var slowDb = -120f
    private var levelRef = REF_FLOOR_DB
    private var bassRef = REF_FLOOR_DB
    private var highRef = 1e-3f
    private val bandRef = FloatArray(BANDS) { REF_FLOOR_DB }
    private val bandDb = FloatArray(BANDS)
    private var quietSince = 0.0
    private var levelOut = 0f
    private var bassOut = 0f
    private var highsOut = 0f
    private val bandsOut = FloatArray(BANDS)
    var silent: Boolean = true
        private set

    /** Stream time of the latest frame (s): the centre of its window. */
    private var frameTime = 0.0

    /** Feeds 16-bit PCM ([count] samples from [offset]). */
    fun process(pcm: ShortArray, offset: Int, count: Int) {
        for (i in offset until offset + count) push(pcm[i] / 32768f)
    }

    /** Feeds float samples in -1..1. */
    fun process(pcm: FloatArray, offset: Int, count: Int) {
        for (i in offset until offset + count) push(pcm[i])
    }

    private fun push(x: Float) {
        ring[ringPos] = x
        ringPos = (ringPos + 1) % fftSize
        samples++
        if (++pending >= hop && samples >= fftSize) {
            pending = 0
            frame()
        }
    }

    private fun frame() {
        frameTime = (samples - fftSize / 2) / sampleRate.toDouble() + ONSET_DELAY
        val dt = 1f / fps.toFloat()
        // windowed copy, oldest sample first; the level of the newest hop
        var sq = 0.0
        for (i in 0 until fftSize) {
            val x = ring[(ringPos + i) % fftSize]
            re[i] = x * window[i]
            im[i] = 0f
            if (i >= fftSize - hop) sq += x * x
        }
        fft.forward(re, im)
        // magnitudes normalized to ~1 for a full-scale sine
        val norm = 4f / fftSize
        var bassPow = 0f
        var lowF = 0f
        var midF = 0f
        var highF = 0f
        for (k in 1 until highHi) {
            val m = sqrt(re[k] * re[k] + im[k] * im[k]) * norm
            power[k] = m * m
            val l = ln(1f + LOG_GAIN * m)
            val d = l - prevLog[k]
            prevLog[k] = l
            logMag[k] = l
            if (d > 0f) {
                when {
                    k < lowFluxHi -> lowF += d
                    k < midHi -> midF += d
                    else -> highF += d
                }
            }
            if (k in bassLo until bassHi) bassPow += m * m
        }
        lowF /= (lowFluxHi - 1).coerceAtLeast(1)
        midF /= (midHi - lowFluxHi).coerceAtLeast(1)
        highF /= (highHi - midHi).coerceAtLeast(1)

        // --- spectral flux (onsets), detrended
        val raw = LOW_WEIGHT * lowF + MID_WEIGHT * midF + HIGH_WEIGHT * highF
        val v = (raw - odfMean).coerceAtLeast(0f)
        odfMean += (raw - odfMean) * ODF_MEAN_RATE
        odf[(frames % odfLen).toInt()] = v
        frames++
        detectOnset(v)
        val tempoOnset = onsetStrength()

        // --- levels
        val rms = sqrt(sq / hop).toFloat()
        levelDb = 20f * log10(rms + 1e-7f)
        slowDb += (levelDb - slowDb) * (dt / 0.3f).coerceAtMost(1f)
        levelRef = follow(levelRef, levelDb, dt)
        levelOut = ((levelDb - levelRef + LEVEL_RANGE_DB) / LEVEL_RANGE_DB).coerceIn(0f, 1f)
        val bDb = 10f * log10(bassPow + 1e-12f)
        bassRef = follow(bassRef, bDb, dt)
        val b = ((bDb - bassRef + BASS_RANGE_DB) / BASS_RANGE_DB).coerceIn(0f, 1f).let { it * it }
        bassOut = if (b > bassOut) b else bassOut * exp(-dt / BASS_RELEASE)
        highRef = if (highF > highRef) highF else (highRef * exp(-dt / 4f)).coerceAtLeast(1e-3f)
        val h = (highF / highRef).coerceIn(0f, 1f).let { it * it }
        highsOut = if (h > highsOut) h else highsOut * exp(-dt / HIGHS_RELEASE)
        // each band against its own reference, but not more than BAND_SPREAD_DB below the loudest
        // band's (a quiet pad does not light up as much as the kick)
        var loudest = REF_FLOOR_DB
        for (band in 0 until BANDS) loudest = maxOf(loudest, bandRef[band])
        for (band in 0 until BANDS) {
            var p = 0f
            for (k in bandLo[band] until bandHi[band]) p += power[k]
            val db = 10f * log10(p + 1e-12f)
            bandDb[band] = db
            bandRef[band] = follow(bandRef[band], db, dt)
            val ref = maxOf(bandRef[band], loudest - BAND_SPREAD_DB)
            val target = ((db - ref + BAND_RANGE_DB) / BAND_RANGE_DB).coerceIn(0f, 1f)
            bandsOut[band] = if (target > bandsOut[band]) target else bandsOut[band] + (target - bandsOut[band]) * (dt / 0.08f).coerceAtMost(1f)
        }

        // --- silence
        if (slowDb < SILENCE_DB) {
            if (!silent && frameTime - quietSince > SILENCE_SECONDS) silent = true
        } else {
            quietSince = frameTime
            if (slowDb > SILENCE_DB + 3f) silent = false
        }

        // --- tempo and beat (the accent for the bars: bass minus mids)
        tracker.push(tempoOnset, phaseOnset, lowF - 0.5f * midF, frameTime - ONSET_DELAY + TEMPO_ONSET_DELAY, silent)

        // --- reactive beat triggers, from the newest samples only (less delay than the long window)
        val off = fftSize - fastN
        for (i in 0 until fastN) {
            fastRe[i] = ring[(ringPos + off + i) % fftSize] * fastWindow[i]
            fastIm[i] = 0f
        }
        fastFft.forward(fastRe, fastIm)
        val fastNorm = 4f / fastN
        for (k in fastMag.indices) fastMag[k] = sqrt(fastRe[k] * fastRe[k] + fastIm[k] * fastIm[k]) * fastNorm
        val now = samples / sampleRate.toDouble()
        var lowE = 0f
        for (k in 1..lowTop) lowE += power[k]
        detector.process(fastMag, lowE, now, levelDb < SILENCE_DB)
    }

    /**
     * The onset strength for the tempo: per band the energy against its slow mean, log-compressed,
     * its rise over [ODF_LAG] frames (rectified), averaged over the bands.
     */
    private fun onsetStrength(): Float {
        val cur = odfLog[(odfFrames % (ODF_LAG + 1)).toInt()]
        val old = odfLog[((odfFrames + 1) % (ODF_LAG + 1)).toInt()]
        var sum = 0f
        var below = 0f
        for (b in 0 until ODF_BANDS) {
            var e = 0f
            for (k in odfLo[b] until odfHi[b]) e += power[k]
            val ref = if (odfFrames == 0L) e else odfRef[b] + (e - odfRef[b]) * odfRefRate
            odfRef[b] = ref
            val l = ln(e / (ref + 1e-12f) + ODF_FLOOR)
            cur[b] = l
            if (odfFrames >= ODF_LAG) {
                val d = (l - old[b]).coerceAtLeast(0f)
                sum += d
                if (b < phaseBands) below += d
            }
        }
        odfFrames++
        onsetNow = sum / ODF_BANDS
        phaseOnset = below / phaseBands
        return onsetNow
    }

    /** Auto-gain reference: jumps up to the level, sinks slowly ([REF_RELEASE_DB] dB/s), not below [REF_FLOOR_DB]. */
    private fun follow(ref: Float, db: Float, dt: Float): Float =
        if (db > ref) ref + (db - ref) * 0.5f else maxOf(ref - REF_RELEASE_DB * dt, REF_FLOOR_DB, db)

    private fun detectOnset(v: Float) {
        // the previous frame is an onset if it is a local maximum above the adaptive threshold
        if (frames >= thrLen + 2) {
            var mean = 0f
            for (k in 2 until thrLen + 2) mean += odfAt(k)
            mean /= thrLen
            var dev = 0f
            for (k in 2 until thrLen + 2) dev += abs(odfAt(k) - mean)
            dev /= thrLen
            val thr = maxOf(mean + 1.5f * dev, ONSET_FLOOR * odfPeak) + 1e-3f
            val t = frameTime - 1.0 / fps
            if (odfPrev > thr && odfPrev > odfPrev2 && odfPrev >= v && t - lastOnset > MIN_ONSET_GAP) {
                onsets++
                lastOnset = t
            }
        }
        odfPrev2 = odfPrev
        odfPrev = v
        odfPeak = if (v > odfPeak) v else odfPeak * PEAK_DECAY_PER_FRAME
    }

    private val PEAK_DECAY_PER_FRAME = exp(-1.0 / (2.0 * fps)).toFloat()

    /** Onset strength [back] frames before the newest. */
    private fun odfAt(back: Int): Float = odf[(((frames - 1 - back) % odfLen + odfLen) % odfLen).toInt()]

    /** Copies the current results into [out]. */
    fun publish(out: MusicState) {
        out.streamTime = frameTime
        out.level = levelOut
        out.bass = bassOut
        out.highs = highsOut
        out.levelDb = levelDb
        out.silent = silent
        out.onsets = onsets
        out.lastOnset = lastOnset
        val t = tracker
        out.locked = t.locked && t.period > 0.0
        out.period = t.period
        out.bpm = if (t.period > 0.0) (60.0 / t.period).toFloat() else 0f
        out.anchor = t.anchor
        out.anchorIndex = t.anchorIndex
        out.epoch = t.epoch
        out.confidence = t.confidence
        out.periodicity = t.periodicity
        out.downbeat = t.downbeat
        out.triggers = detector.triggers
        out.lastTrigger = detector.lastTrigger
        out.triggerStrength = detector.lastTriggerStrength
        bandsOut.copyInto(out.bands)
    }

    /** Onset strength, threshold and strongest of the beat triggers' last hop (for plots and tests). */
    val triggerStrength: Float get() = detector.strength
    val triggerThreshold: Float get() = detector.threshold
    val triggerBass: Float get() = detector.bassPart
    val triggerFull: Float get() = detector.fullPart
    val triggers: Long get() = detector.triggers
    internal val beatDetector: BeatDetector get() = detector
    /** The tempo tracker's onset strength of the last hop (for plots). */
    internal val onsetStrength: Float get() = onsetNow
    val lastTrigger: Double get() = detector.lastTrigger

    companion object {
        /** Samples of the short spectrum for the beat triggers. */
        const val FAST_FFT = 512
        const val BANDS = 16
        const val SPECTRUM_LO_HZ = 45f
        const val SPECTRUM_HI_HZ = 14000f
        const val BASS_LO_HZ = 40f
        const val BASS_HI_HZ = 150f
        const val LOW_FLUX_HZ = 200f
        const val MID_HI_HZ = 2000f
        const val HIGH_HI_HZ = 11000f
        const val LOG_GAIN = 1000f
        const val LOW_WEIGHT = 1f
        const val MID_WEIGHT = 0.6f
        const val HIGH_WEIGHT = 0.3f
        const val ODF_MEAN_RATE = 0.1f
        /** Onset strength for the tempo: bands, their range, how long their mean is, the floor of the log and the lag of the rise. */
        const val ODF_BANDS = 24
        const val ODF_LO_HZ = 40f
        const val ODF_HI_HZ = 11000f
        const val ODF_REF_SECONDS = 3.0
        const val ODF_FLOOR = 2f
        const val ODF_LAG = 2
        /** The beat phase listens below this: hi-hats often play on the off-beats. */
        const val PHASE_TOP_HZ = 4000f

        /** Where the flux of an attack peaks relative to the window centre, s (measured on synthetic attacks). */
        const val ONSET_DELAY = 0.003

        /** Where the tempo's onset strength peaks relative to the window centre, s (measured on synthetic beats). */
        const val TEMPO_ONSET_DELAY = 0.0

        const val MIN_ONSET_GAP = 0.06
        /** Onsets reach at least this part of the recent maximum onset strength. */
        const val ONSET_FLOOR = 0.15f
        const val SILENCE_DB = -56f
        const val SILENCE_SECONDS = 1.0
        const val REF_FLOOR_DB = -56f
        const val REF_RELEASE_DB = 2f
        const val LEVEL_RANGE_DB = 20f
        const val BASS_RANGE_DB = 18f
        const val BAND_RANGE_DB = 15f
        const val BAND_SPREAD_DB = 18f
        const val BASS_RELEASE = 0.18f
        const val HIGHS_RELEASE = 0.08f
    }
}

/**
 * What the [MusicAnalyzer] found, copied out for the render thread (see [MusicAnalyzer.publish]).
 * Times are stream seconds (samples / rate); [clockOffset] maps them to the monotonic clock.
 */
class MusicState {
    var streamTime = 0.0
    /** Monotonic clock seconds minus stream seconds (set by the audio source). */
    var clockOffset = 0.0
    var level = 0f
    var bass = 0f
    var highs = 0f
    var levelDb = -120f
    var silent = true
    var onsets = 0L
    var lastOnset = Double.NEGATIVE_INFINITY
    var locked = false
    var period = 0.0
    var bpm = 0f
    /** A beat (stream time) and its global index; beat n is at anchor + (n - anchorIndex) period. */
    var anchor = 0.0
    var anchorIndex = 0L
    /** Changes when the clock starts over (a new tempo): beat indices of different epochs do not match. */
    var epoch = 0
    /** How sure the beat clock is, 0..1 (see [BeatTracker.confidence]). */
    var confidence = 0f
    /** How periodic the onsets are at the tempo (0..1). */
    var periodicity = 0f
    /** Beat n starts a bar if (n - downbeat) mod 4 == 0. */
    var downbeat = 0
    /** Reactive beat triggers so far ([BeatDetector]): a new value = a beat heard just now. */
    var triggers = 0L
    /** Stream time the last trigger was detected, s. */
    var lastTrigger = Double.NEGATIVE_INFINITY
    /** The last trigger's strength relative to the recent strongest (0..1). */
    var triggerStrength = 0f
    val bands = FloatArray(MusicAnalyzer.BANDS)

    /** Stream time of beat [n]. */
    fun beatTime(n: Long): Double = anchor + (n - anchorIndex) * period

    /** Index of the last beat at or before stream time [t]. */
    fun beatAt(t: Double): Long = anchorIndex + floor((t - anchor) / period).toLong()

    /** Stream time of the first beat after [t] (NaN without a tempo). */
    fun nextBeat(t: Double): Double = if (period <= 0.0) Double.NaN else beatTime(beatAt(t) + 1)

    fun copyFrom(o: MusicState) {
        streamTime = o.streamTime; clockOffset = o.clockOffset
        level = o.level; bass = o.bass; highs = o.highs; levelDb = o.levelDb; silent = o.silent
        onsets = o.onsets; lastOnset = o.lastOnset; locked = o.locked; period = o.period; bpm = o.bpm
        anchor = o.anchor; anchorIndex = o.anchorIndex; epoch = o.epoch; confidence = o.confidence
        periodicity = o.periodicity
        downbeat = o.downbeat
        triggers = o.triggers; lastTrigger = o.lastTrigger; triggerStrength = o.triggerStrength
        o.bands.copyInto(bands)
    }
}
