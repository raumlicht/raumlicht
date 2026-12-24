package de.soerface.raumlicht.music

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToLong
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
 * - Onset strength: spectral flux of the log-compressed magnitudes, averaged per region and
 *   weighted towards the low end (kick 1, snare/mids 0.6, hi-hats 0.3), so that hi-hats on the
 *   off-beats do not outweigh the beat; minus its recent average, rectified.
 * - Onsets: local maxima above an adaptive threshold (mean + 1.5 mean deviation of the last 0.4 s).
 * - Tempo, every 0.25 s: autocorrelation of the last [TEMPO_WINDOW] s of onset strength, lags of
 *   [MIN_BPM]..[MAX_BPM], plus half the correlation at twice the lag (the next bar line), weighted
 *   by a log-Gaussian prior around [PRIOR_BPM] (this resolves most octave errors: 90 or 180?),
 *   smoothed over time (hysteresis), then the period refined to a tenth of a frame by fitting a
 *   comb to the onsets.
 * - Beat phase: a comb with the period, decaying weights over the last ~8 beats, slid over the
 *   onset strength; its best offset is the last beat. A phase-locked loop moves the beat clock
 *   towards it, so the clock runs on smoothly and predicts beats into the future ([MusicState.nextBeat]).
 *   Frame times are taken at the window's centre plus [ONSET_DELAY] (where the flux of an attack
 *   peaks), so the clock is in true time of the sound.
 * - Bars: 4 beats; the first is where bass minus mids is strongest (a kick without a snare).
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
    /** Recent trigger times (stream s), for the agreement with the beat clock. */
    private val recentTriggers = DoubleArray(8) { Double.NEGATIVE_INFINITY }
    private var recentPos = 0
    /** How well the triggers agree with the beat clock (0..1, see [MusicState.agreement]). */
    private var agreement = 0f
    private var agreeBeat = Long.MIN_VALUE
    private var agreeEpoch = -1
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

    init {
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

    // --- onset strength history (ring), with the low/mid parts for the bar detection
    private val odfLen = (ODF_SECONDS * fps).toInt()
    private val odf = FloatArray(odfLen)
    private val accentRing = FloatArray(odfLen)
    private var frames: Long = 0
    private var odfMean = 0f
    /** The onset strength in order, oldest first (scratch for the tempo and phase). */
    private val lin = FloatArray(odfLen)
    private val smooth = FloatArray(odfLen)

    // --- onsets
    private val thrLen = (0.4 * fps).toInt().coerceAtLeast(4)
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

    // --- tempo
    private val lagMin = floor(60.0 * fps / MAX_BPM).toInt()
    private val lagMax = kotlin.math.ceil(60.0 * fps / MIN_BPM).toInt()
    private val acf = FloatArray(2 * lagMax + 3)
    private val tempoScore = FloatArray(lagMax + 2)
    private val prior = FloatArray(lagMax + 2) { l ->
        if (l < lagMin || l > lagMax) 0f else {
            val bpm = 60.0 * fps / l
            exp(-0.5 * (log2(bpm / PRIOR_BPM) / PRIOR_OCTAVES).pow(2)).toFloat()
        }
    }
    private val phaseScore = FloatArray(lagMax + 2)
    /** Tempo period in frames (0: none yet). */
    private var periodFrames = 0.0
    /** Autocorrelation of the onset strength at the tempo's lag (0..1): how periodic the music is. */
    private var tempoStrength = 0f

    // --- beat clock (stream seconds)
    private var clockPeriod = 0.0
    private var anchor = 0.0
    /** Global index of the beat at [anchor]. */
    private var anchorIndex = 0L
    private var epoch = 0
    private var confidence = 0f
    private var outlierSince = Double.NaN
    private var tempoChangeSince = Double.NaN
    private var confidentSince = Double.NaN
    private var doubtSince = Double.NaN
    private var locked = false
    private val barAcc = FloatArray(4)
    private var lastBarBeat = Long.MIN_VALUE
    private var downbeat = 0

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

        // --- onset strength, detrended
        val raw = LOW_WEIGHT * lowF + MID_WEIGHT * midF + HIGH_WEIGHT * highF
        val v = (raw - odfMean).coerceAtLeast(0f)
        odfMean += (raw - odfMean) * ODF_MEAN_RATE
        val slot = (frames % odfLen).toInt()
        odf[slot] = v
        accentRing[slot] = lowF - 0.5f * midF
        frames++
        detectOnset(v)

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

        // --- tempo and beat
        if (frames % TEMPO_EVERY == 0L) updateTempo()
        if (frames % PHASE_EVERY == 0L) updatePhase()

        // --- reactive beat triggers, from the newest samples only (less delay than the long window)
        val off = fftSize - fastN
        for (i in 0 until fastN) {
            fastRe[i] = ring[(ringPos + off + i) % fftSize] * fastWindow[i]
            fastIm[i] = 0f
        }
        fastFft.forward(fastRe, fastIm)
        val fastNorm = 4f / fastN
        for (k in fastMag.indices) fastMag[k] = sqrt(fastRe[k] * fastRe[k] + fastIm[k] * fastIm[k]) * fastNorm
        detector.refractory = if (locked && clockPeriod > 0.0) maxOf(BeatDetector.MIN_REFRACTORY, REFRACTORY_BEATS * clockPeriod) else BeatDetector.MIN_REFRACTORY
        val now = samples / sampleRate.toDouble()
        var lowE = 0f
        for (k in 1..lowTop) lowE += power[k]
        if (detector.process(fastMag, lowE, now, levelDb < SILENCE_DB)) {
            recentTriggers[recentPos] = now
            recentPos = (recentPos + 1) % recentTriggers.size
        }
        updateAgreement()
    }

    /** Each beat of the clock, once it has passed: was there a trigger near it? (an average over the last beats). */
    private fun updateAgreement() {
        if (clockPeriod <= 0.0) { agreement = 0f; return }
        if (epoch != agreeEpoch) {
            agreeEpoch = epoch
            agreeBeat = Long.MIN_VALUE
            agreement = 0f
        }
        val now = samples / sampleRate.toDouble()
        val due = anchorIndex + floor((now - AGREE_WINDOW - anchor) / clockPeriod).toLong()
        if (agreeBeat == Long.MIN_VALUE) { agreeBeat = due; return }
        while (agreeBeat < due) {
            agreeBeat++
            val at = anchor + (agreeBeat - anchorIndex) * clockPeriod
            var hit = false
            for (t in recentTriggers) if (abs(t - at) <= AGREE_WINDOW) hit = true
            if (!silent) agreement += ((if (hit) 1f else 0f) - agreement) * AGREE_RATE
        }
        if (silent) agreement = 0f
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

    /** Copies the onset strength in order into [lin] (newest at [count] - 1), and a lightly smoothed copy; returns count. */
    private fun linearize(): Int {
        val count = minOf(frames, odfLen.toLong()).toInt()
        for (i in 0 until count) lin[i] = odfAt(count - 1 - i)
        for (i in 0 until count) {
            val a = lin[(i - 1).coerceAtLeast(0)]
            val c = lin[(i + 1).coerceAtMost(count - 1)]
            smooth[i] = 0.25f * a + 0.5f * lin[i] + 0.25f * c
        }
        return count
    }

    private fun updateTempo() {
        val count = linearize()
        val w = minOf(count, (TEMPO_WINDOW * fps).toInt())
        if (w < 2 * lagMax + 8 || silent) return
        val start = count - w
        var mean = 0f
        for (i in start until count) mean += lin[i]
        mean /= w
        var zero = 0f
        for (i in start until count) zero += (lin[i] - mean) * (lin[i] - mean)
        if (zero <= 1e-9f) return
        for (lag in 1 until acf.size) {
            var s = 0f
            for (i in start + lag until count) s += (lin[i] - mean) * (lin[i - lag] - mean)
            acf[lag] = s / (w - lag) / (zero / w)
        }
        var best = -1
        var bestScore = -Float.MAX_VALUE
        for (lag in lagMin..lagMax) {
            val sc = prior[lag] * (acf[lag] + 0.5f * acf[2 * lag]).coerceAtLeast(0f)
            tempoScore[lag] = tempoScore[lag] * TEMPO_MEMORY + sc * (1f - TEMPO_MEMORY)
            if (tempoScore[lag] > bestScore) { bestScore = tempoScore[lag]; best = lag }
        }
        tempoStrength = acf[best].coerceAtLeast(0f)
        if (best < 0 || bestScore <= 0f) return
        // sub-frame: the comb over the last seconds, periods within a frame of the best lag
        var p = best.toDouble()
        var pScore = -1f
        var q = best - 1.0
        while (q <= best + 1.0 + 1e-9) {
            val s = combBest(q, count, (COMB_BEATS * 1.5).toInt())
            if (s > pScore) { pScore = s; p = q }
            q += 0.1
        }
        periodFrames = p
    }

    /** The best comb score over all offsets for period [p] (frames) with [beats] teeth. */
    private fun combBest(p: Double, count: Int, beats: Int): Float {
        var best = 0f
        val n = kotlin.math.ceil(p).toInt()
        for (phi in 0 until n) {
            val s = comb(p, phi.toDouble(), count, beats)
            if (s > best) best = s
        }
        return best
    }

    /** Comb score: the smoothed onset strength at the newest - [phi] - k [p] frames, weights decaying with k. */
    private fun comb(p: Double, phi: Double, count: Int, beats: Int): Float {
        var s = 0f
        // the newest tooth counts half: its beat may be a single, maybe stray, onset
        var wt = 0.5f
        for (k in 0 until beats) {
            val pos = count - 1 - phi - k * p
            if (pos < 0) break
            val i = pos.toInt()
            val f = (pos - i).toFloat()
            val a = smooth[i]
            val b = if (i + 1 < count) smooth[i + 1] else a
            s += wt * (a + (b - a) * f)
            wt = if (k == 0) COMB_DECAY else wt * COMB_DECAY
        }
        return s
    }

    private fun updatePhase() {
        val p = periodFrames
        if (p <= 0.0) return
        val count = linearize()
        if (count < p * 3) return
        val n = kotlin.math.ceil(p).toInt()
        var best = 0
        var sum = 0f
        for (phi in 0 until n) {
            val s = comb(p, phi.toDouble(), count, COMB_BEATS)
            phaseScore[phi] = s
            sum += s
            if (s > phaseScore[best]) best = phi
        }
        val mean = sum / n
        confidence = if (mean > 1e-9f) (phaseScore[best] - mean) / mean else 0f
        // parabola through the best offset and its neighbours (wrapping around the period)
        val a = phaseScore[(best - 1 + n) % n]
        val b = phaseScore[best]
        val c = phaseScore[(best + 1) % n]
        val den = a - 2f * b + c
        val off = if (abs(den) > 1e-9f) (0.5f * (a - c) / den).coerceIn(-0.5f, 0.5f) else 0f
        val measured = frameTime - (best + off) / fps
        val period = p / fps
        trackBeat(measured, period)
    }

    private fun trackBeat(measured: Double, period: Double) {
        val now = frameTime
        // a new tempo: start over once it has held for a moment (not on a glitch where the music changes)
        val changed = clockPeriod > 0.0 && abs(period - clockPeriod) / clockPeriod > RELOCK_TEMPO_CHANGE
        if (changed) { if (tempoChangeSince.isNaN()) tempoChangeSince = now } else tempoChangeSince = Double.NaN
        if (clockPeriod <= 0.0 || (changed && now - tempoChangeSince > RELOCK_TEMPO_SECONDS)) {
            tempoChangeSince = Double.NaN
            clockPeriod = period
            anchor = measured
            anchorIndex = 0
            epoch++
            barAcc.fill(0f)
            lastBarBeat = Long.MIN_VALUE
        } else {
            val k = ((measured - anchor) / clockPeriod).roundToLong()
            val err = measured - (anchor + k * clockPeriod)
            // keep the anchor at the latest beat, so the period's error does not add up
            anchor += k * clockPeriod
            anchorIndex += k
            if (abs(err) <= OUTLIER * clockPeriod) {
                anchor += PHASE_GAIN * err
                // the period follows the tempo estimate only while the beats agree with the clock
                if (confidence > LOCK_CONFIDENCE && tempoStrength > STEADY_PERIODICITY) clockPeriod += (period - clockPeriod) * PERIOD_GAIN
                outlierSince = Double.NaN
            } else {
                // off the clock (off-beats in a breakdown?): run on, unless it stays so for long
                if (outlierSince.isNaN()) outlierSince = now
                if (now - outlierSince > RELOCK_PHASE_SECONDS) {
                    anchor = measured
                    outlierSince = Double.NaN
                }
            }
        }
        // lock with hysteresis
        if (confidence > LOCK_CONFIDENCE && tempoStrength > LOCK_PERIODICITY && !silent) {
            doubtSince = Double.NaN
            if (confidentSince.isNaN()) confidentSince = now
            if (now - confidentSince > LOCK_SECONDS) locked = true
        } else {
            confidentSince = Double.NaN
            if (doubtSince.isNaN()) doubtSince = now
            if (silent || now - doubtSince > UNLOCK_SECONDS) locked = false
        }
        // bars: accumulate bass minus mids at each beat (once per beat, when it has passed)
        val last = anchorIndex + floor((now - 0.05 - anchor) / clockPeriod).toLong()
        if (last > lastBarBeat) {
            lastBarBeat = last
            val at = anchor + (last - anchorIndex) * clockPeriod
            val back = ((frameTime - at) * fps).toInt()
            var acc = -Float.MAX_VALUE
            for (d in back - 3..back + 3) {
                if (d < 0 || d >= minOf(frames, odfLen.toLong()) - 1) continue
                acc = maxOf(acc, accentRing[(((frames - 1 - d) % odfLen + odfLen) % odfLen).toInt()])
            }
            if (acc > -Float.MAX_VALUE) {
                val slot = Math.floorMod(last, 4L).toInt()
                for (s in 0 until 4) barAcc[s] *= 0.97f
                barAcc[slot] += acc
                var bestSlot = 0
                for (s in 1 until 4) if (barAcc[s] > barAcc[bestSlot] * 1.1f) bestSlot = s
                if (barAcc[bestSlot] > barAcc[downbeat] * 1.15f) downbeat = bestSlot
            }
        }
    }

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
        out.locked = locked && clockPeriod > 0.0
        out.period = clockPeriod
        out.bpm = if (clockPeriod > 0.0) (60.0 / clockPeriod).toFloat() else 0f
        out.anchor = anchor
        out.anchorIndex = anchorIndex
        out.epoch = epoch
        out.confidence = confidence
        out.periodicity = tempoStrength
        out.downbeat = downbeat
        out.triggers = detector.triggers
        out.lastTrigger = detector.lastTrigger
        out.triggerStrength = detector.lastTriggerStrength
        out.agreement = agreement
        bandsOut.copyInto(out.bands)
    }

    /** Onset strength, threshold and strongest of the beat triggers' last hop (for plots and tests). */
    val triggerStrength: Float get() = detector.strength
    val triggerThreshold: Float get() = detector.threshold
    val triggerBass: Float get() = detector.bassPart
    val triggerFull: Float get() = detector.fullPart
    val triggers: Long get() = detector.triggers
    internal val beatDetector: BeatDetector get() = detector
    val lastTrigger: Double get() = detector.lastTrigger

    companion object {
        /** Samples of the short spectrum for the beat triggers. */
        const val FAST_FFT = 512
        /** With a tempo, triggers are at least this part of a beat apart. */
        const val REFRACTORY_BEATS = 0.3
        /** A trigger this close to a clock beat (s) agrees with it. */
        const val AGREE_WINDOW = 0.07
        /** Per beat, how fast [MusicState.agreement] follows. */
        const val AGREE_RATE = 0.15f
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
        const val ODF_SECONDS = 8.0

        /** Where the flux of an attack peaks relative to the window centre, s (measured on synthetic attacks). */
        const val ONSET_DELAY = 0.003

        const val MIN_ONSET_GAP = 0.06
        /** Onsets reach at least this part of the recent maximum onset strength. */
        const val ONSET_FLOOR = 0.15f
        const val MIN_BPM = 70.0
        const val MAX_BPM = 180.0
        const val PRIOR_BPM = 120.0
        const val PRIOR_OCTAVES = 0.6
        const val TEMPO_WINDOW = 6.0
        const val TEMPO_MEMORY = 0.75f
        const val TEMPO_EVERY = 48L
        const val PHASE_EVERY = 2L
        const val COMB_BEATS = 8
        const val COMB_DECAY = 0.85f
        const val PHASE_GAIN = 0.08
        const val PERIOD_GAIN = 0.01
        /** The period follows the tempo estimate only while the onsets are at least this periodic (not while the music changes). */
        const val STEADY_PERIODICITY = 0.3f
        const val RELOCK_TEMPO_CHANGE = 0.04
        const val RELOCK_TEMPO_SECONDS = 0.75
        /** Phase measurements further off the clock than this part of a beat are not followed … */
        const val OUTLIER = 0.2
        /** … unless they stay so for this long (then the clock jumps to them). */
        const val RELOCK_PHASE_SECONDS = 4.0
        const val LOCK_CONFIDENCE = 0.8f
        const val LOCK_PERIODICITY = 0.25f
        const val LOCK_SECONDS = 1.0
        const val UNLOCK_SECONDS = 2.5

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
    /** How many of the last clock beats had a trigger near them (0..1, ~ the last 6 beats). */
    var agreement = 0f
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
        triggers = o.triggers; lastTrigger = o.lastTrigger; triggerStrength = o.triggerStrength; agreement = o.agreement
        o.bands.copyInto(bands)
    }
}
