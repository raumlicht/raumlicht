package de.soerface.raumlicht.music

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * The tempo and a beat clock from an onset strength signal ([push], one value per analysis frame
 * at [fps]); it does not need each kick to be heard: it follows how periodic the onsets are.
 *
 * - **Tempo**, every [TEMPO_EVERY] frames: autocorrelation of the last [TEMPO_WINDOW] s of onset
 *   strength over lags of [MIN_BPM]..[MAX_BPM], plus half the correlation at twice the lag (the
 *   next bar line), weighted by a log-Gaussian prior around [PRIOR_BPM] (against octave errors:
 *   90 or 180?), smoothed over time, then the period refined to a tenth of a frame by fitting a
 *   comb to the onsets. The clock's tempo is kept while it scores at least [TEMPO_KEEP] of the best.
 * - **Phase**, every [PHASE_EVERY] frames: a comb with the period, decaying weights over the last
 *   [COMB_BEATS] beats, slid over the phase onset strength (without the highs: hi-hats often
 *   play on the off-beats, kicks and snares on the beats); its best offset is the last beat.
 * - **Clock**: a phase-locked loop moves it towards the measured beats, so it runs on smoothly,
 *   predicts the beats ahead and keeps going through breaks, quiet parts and missed kicks.
 *   Measurements far off the clock are ignored unless they stay so ([RELOCK_PHASE_SECONDS]: then
 *   it re-syncs); a new tempo is taken once it has held for [RELOCK_TEMPO_SECONDS] (an octave
 *   jump, e.g. 65 ↔ 130 BPM, [RELOCK_OCTAVE_SECONDS]).
 * - **Lock** (with hysteresis): once the measured beats have agreed with the clock
 *   ([consistency]) for [LOCK_SECONDS]; it stays locked until they disagree for
 *   [UNLOCK_SECONDS] or the music stops (silence).
 * - **Bars**: 4 beats; the first is where the accent (bass minus mids) is strongest.
 *
 * Allocates nothing per frame. Times are stream seconds (the frame times given to [push]).
 */
class BeatTracker(val fps: Double) {
    private val len = (WINDOW_SECONDS * fps).toInt()
    private val odf = FloatArray(len)
    private val phaseOdf = FloatArray(len)
    private val accent = FloatArray(len)
    private var frames = 0L
    private val lin = FloatArray(len)
    private val smooth = FloatArray(len)
    private var time = 0.0

    // --- tempo
    private val lagMin = floor(60.0 * fps / MAX_BPM).toInt()
    private val lagMax = ceil(60.0 * fps / MIN_BPM).toInt()
    private val acf = FloatArray(2 * lagMax + 3)
    private val tempoScore = FloatArray(lagMax + 2)
    private val prior = FloatArray(lagMax + 2) { l ->
        if (l < lagMin || l > lagMax) 0f else exp(-0.5 * (log2(60.0 * fps / l / PRIOR_BPM) / PRIOR_OCTAVES).pow(2)).toFloat()
    }
    private val phaseScore = FloatArray(lagMax + 2)

    /** The tempo estimate's period in frames (0: none yet). */
    var estimate = 0.0
        private set

    /** Autocorrelation of the onset strength at the tempo's lag (0..1): how periodic the music is. */
    var periodicity = 0f
        private set

    /** How well the measured beats agree with the clock (0..1, over the last ~[CONSISTENCY_SECONDS]). */
    var consistency = 0f
        private set

    /** The clock's beat period, s (0: none). */
    var period = 0.0
        private set
    /** A beat of the clock (stream s) and its index. */
    var anchor = 0.0
        private set
    var anchorIndex = 0L
        private set
    /** Changes when the clock starts over (a new tempo): beat indices of different epochs do not match. */
    var epoch = 0
        private set
    var locked = false
        private set
    /** Beat n starts a bar if (n - downbeat) mod 4 == 0. */
    var downbeat = 0
        private set

    /** 0..1: how sure the clock is (agreement of the beats, how periodic the music is). */
    val confidence: Float
        get() = if (period <= 0.0) 0f else consistency * (periodicity / FULL_PERIODICITY).coerceIn(0f, 1f)

    private var outlierSince = Double.NaN
    private var tempoChangeSince = Double.NaN
    private var goodSince = Double.NaN
    private var badSince = Double.NaN
    private val barAcc = FloatArray(4)
    private var lastBarBeat = Long.MIN_VALUE
    private val consistencyRate = (PHASE_EVERY / (CONSISTENCY_SECONDS * fps)).toFloat()

    /** Forgets everything (the music stopped). */
    fun reset() {
        frames = 0
        tempoScore.fill(0f)
        estimate = 0.0
        periodicity = 0f
        consistency = 0f
        period = 0.0
        locked = false
        outlierSince = Double.NaN
        tempoChangeSince = Double.NaN
        goodSince = Double.NaN
        badSince = Double.NaN
    }

    /**
     * One frame: onset strength [v] (for the tempo) and [ph] (for the phase), bar accent [acc]
     * (bass minus mids), its stream time [t] and whether it is [silent].
     */
    fun push(v: Float, ph: Float, acc: Float, t: Double, silent: Boolean) {
        val slot = (frames % len).toInt()
        odf[slot] = v
        phaseOdf[slot] = ph
        accent[slot] = acc
        frames++
        time = t
        if (silent) {
            if (locked || period > 0.0) epoch++
            reset()
            return
        }
        if (frames % TEMPO_EVERY == 0L) updateTempo()
        if (frames % PHASE_EVERY == 0L) updatePhase()
    }

    /** Onset strength [back] frames before the newest. */
    private fun at(ring: FloatArray, back: Int): Float = ring[(((frames - 1 - back) % len + len) % len).toInt()]

    /** Copies [ring] in order into [lin] (newest at count - 1) and a lightly smoothed copy into [smooth]; returns count. */
    private fun linearize(ring: FloatArray): Int {
        val count = minOf(frames, len.toLong()).toInt()
        for (i in 0 until count) lin[i] = at(ring, count - 1 - i)
        for (i in 0 until count) {
            val a = lin[(i - 1).coerceAtLeast(0)]
            val c = lin[(i + 1).coerceAtMost(count - 1)]
            smooth[i] = 0.25f * a + 0.5f * lin[i] + 0.25f * c
        }
        return count
    }

    private fun updateTempo() {
        val count = linearize(odf)
        val w = minOf(count, (TEMPO_WINDOW * fps).toInt())
        if (w < 2 * lagMax + 8) return
        val start = count - w
        var mean = 0f
        for (i in start until count) mean += lin[i]
        mean /= w
        var zero = 0f
        for (i in start until count) zero += (lin[i] - mean) * (lin[i] - mean)
        if (zero <= 1e-12f) return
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
        if (best < 0 || bestScore <= 0f) return
        // the clock's tempo stays while it still scores nearly as well (a break, a fill, a vocal part:
        // another tempo may look better for a while), unless the other is an octave of it (decided by time)
        if (period > 0.0) {
            val cl = (period * fps).roundToLong().toInt()
            if (cl in lagMin..lagMax && cl != best) {
                val r = best / (period * fps)
                val octave = abs(r - 2) < 0.08 || abs(r - 0.5) < 0.04
                if (!octave && tempoScore[cl] >= TEMPO_KEEP * bestScore) best = cl
            }
        }
        periodicity = acf[best].coerceAtLeast(0f)
        // sub-frame: the comb over the last beats, periods within a frame of the best lag
        var p = best.toDouble()
        var pScore = -1f
        var q = best - 1.0
        while (q <= best + 1.0 + 1e-9) {
            val s = combBest(q, count, REFINE_BEATS)
            if (s > pScore) { pScore = s; p = q }
            q += 0.1
        }
        estimate = p
    }

    /** The best comb score over all offsets for period [p] (frames) with [beats] teeth. */
    private fun combBest(p: Double, count: Int, beats: Int): Float {
        var best = 0f
        val n = ceil(p).toInt()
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
        val p = estimate
        if (p <= 0.0) return
        val count = linearize(phaseOdf)
        if (count < p * 3) return
        val n = ceil(p).toInt()
        var best = 0
        for (phi in 0 until n) {
            phaseScore[phi] = comb(p, phi.toDouble(), count, COMB_BEATS)
            if (phaseScore[phi] > phaseScore[best]) best = phi
        }
        // parabola through the best offset and its neighbours (wrapping around the period)
        val a = phaseScore[(best - 1 + n) % n]
        val b = phaseScore[best]
        val c = phaseScore[(best + 1) % n]
        val den = a - 2f * b + c
        val off = if (abs(den) > 1e-12f) (0.5f * (a - c) / den).coerceIn(-0.5f, 0.5f) else 0f
        trackBeat(time - (best + off) / fps, p / fps)
    }

    private fun trackBeat(measured: Double, est: Double) {
        val now = time
        // a new tempo: start over once it has held for a moment (longer for an octave jump)
        val ratio = if (period > 0.0) est / period else 1.0
        val changed = period > 0.0 && abs(ratio - 1) > RELOCK_TEMPO_CHANGE
        val octave = abs(ratio - 2) < 0.08 || abs(ratio - 0.5) < 0.04
        if (changed) { if (tempoChangeSince.isNaN()) tempoChangeSince = now } else tempoChangeSince = Double.NaN
        val hold = if (octave) RELOCK_OCTAVE_SECONDS else RELOCK_TEMPO_SECONDS
        var err = 0.0
        if (period <= 0.0 || (changed && now - tempoChangeSince > hold)) {
            tempoChangeSince = Double.NaN
            outlierSince = Double.NaN
            period = est
            anchor = measured
            anchorIndex = 0
            epoch++
            barAcc.fill(0f)
            lastBarBeat = Long.MIN_VALUE
        } else {
            val k = ((measured - anchor) / period).roundToLong()
            err = measured - (anchor + k * period)
            // keep the anchor at the latest beat, so the period's error does not add up
            anchor += k * period
            anchorIndex += k
            if (abs(err) <= OUTLIER * period) {
                anchor += PHASE_GAIN * err
                // the period follows the tempo estimate (while it is the same tempo) and the phase error
                if (!changed) period += (est - period) * PERIOD_GAIN
                period += err * PERIOD_FROM_PHASE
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
        val agree = (1.0 - abs(err) / (AGREE_BEATS * period)).coerceIn(0.0, 1.0).toFloat()
        consistency += (agree - consistency) * consistencyRate
        // lock with hysteresis
        if (consistency > LOCK_CONSISTENCY && periodicity > LOCK_PERIODICITY) {
            badSince = Double.NaN
            if (goodSince.isNaN()) goodSince = now
            if (now - goodSince > LOCK_SECONDS) locked = true
        } else {
            goodSince = Double.NaN
            if (badSince.isNaN()) badSince = now
            if (now - badSince > UNLOCK_SECONDS) locked = false
        }
        updateBars(now)
    }

    /** Bars: the accent at each beat (once, when it has passed), summed per place in the bar. */
    private fun updateBars(now: Double) {
        val last = anchorIndex + floor((now - 0.05 - anchor) / period).toLong()
        if (last <= lastBarBeat) return
        lastBarBeat = last
        val at = anchor + (last - anchorIndex) * period
        val back = ((now - at) * fps).toInt()
        val have = minOf(frames, len.toLong()) - 1
        var acc = -Float.MAX_VALUE
        for (d in back - 3..back + 3) if (d in 0 until have) acc = maxOf(acc, at(accent, d))
        if (acc == -Float.MAX_VALUE) return
        val slot = Math.floorMod(last, 4L).toInt()
        for (s in 0 until 4) barAcc[s] *= 0.97f
        barAcc[slot] += acc
        var bestSlot = 0
        for (s in 1 until 4) if (barAcc[s] > barAcc[bestSlot] * 1.1f) bestSlot = s
        if (barAcc[bestSlot] > barAcc[downbeat] * 1.15f) downbeat = bestSlot
    }

    companion object {
        /** Onset strength kept, s. */
        const val WINDOW_SECONDS = 10.0
        const val MIN_BPM = 60.0
        const val MAX_BPM = 190.0
        const val PRIOR_BPM = 120.0
        const val PRIOR_OCTAVES = 0.6
        const val TEMPO_WINDOW = 8.0
        const val TEMPO_MEMORY = 0.75f
        /** The clock keeps its tempo while that scores at least this part of the best (other than its octaves). */
        const val TEMPO_KEEP = 0.6f
        const val TEMPO_EVERY = 48L
        const val PHASE_EVERY = 2L
        const val COMB_BEATS = 8
        const val REFINE_BEATS = 12
        const val COMB_DECAY = 0.85f
        const val PHASE_GAIN = 0.08
        const val PERIOD_GAIN = 0.01
        /** The period also follows the phase error (a second-order loop: slow drifts in tempo). */
        const val PERIOD_FROM_PHASE = 0.002
        const val RELOCK_TEMPO_CHANGE = 0.04
        const val RELOCK_TEMPO_SECONDS = 2.0
        const val RELOCK_OCTAVE_SECONDS = 6.0
        /** Phase measurements further off the clock than this part of a beat are not followed … */
        const val OUTLIER = 0.2
        /** … unless they stay so for this long (then the clock jumps to them). */
        const val RELOCK_PHASE_SECONDS = 3.0
        /** A measured beat this part of a beat off the clock agrees with it not at all (linear in between). */
        const val AGREE_BEATS = 0.12
        const val CONSISTENCY_SECONDS = 1.5
        const val LOCK_CONSISTENCY = 0.6f
        const val LOCK_PERIODICITY = 0.05f
        /** Periodicity at which [confidence] is full. */
        const val FULL_PERIODICITY = 0.25f
        const val LOCK_SECONDS = 1.0
        const val UNLOCK_SECONDS = 8.0
    }
}
