package de.soerface.raumlicht.music

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10

/**
 * Finds the beats as they happen ("reactive": no tempo needed, so the very first kick counts),
 * from a short spectrum (the newest [MusicAnalyzer.FAST_FFT] samples, ~11 ms) every hop.
 *
 * Per hop:
 * - **Low band** (up to [Tuning.lowTopHz]: kick drums), its level in dB, in the short spectrum and
 *   in the analyzer's long one (steadier for soft kicks): a kick scores where the level jumped by
 *   [Tuning.riseDb] against 10-25 ms ago, stands above the band's median by more than it usually
 *   varies (median + [Tuning.lowMads] · MAD: noise and a bass line fluctuate around it) and is
 *   near the band's peak of the last [Tuning.peakWindow] s. All relative, so the volume does not
 *   matter (a fade-in from -30 dB is followed from its first kick).
 * - **Mids** (up to [Tuning.midTopHz]: the click of a kick): spectral flux of the log-compressed
 *   magnitudes, counted as far as it is significant (above median + [Tuning.midMads] · MAD) and
 *   against its running peak.
 * - **Onset strength** 0..1: bass-weighted mix of both ([Tuning.bassWeight]), or the low band
 *   alone where both spectra see it ([Tuning.lowAlone]: a kick without a click).
 * - **Adaptive threshold**: median + [Tuning.kMad] · MAD of the last [Tuning.window] s, at least
 *   [Tuning.minContrast] above the median, at least [Tuning.relFloor] of the recent strongest
 *   onset ([strongest], falls with [Tuning.strongTau] s) and at least [Tuning.absFloor].
 * - **Trigger** on the rising edge (the hop where the strength first crosses the threshold, not
 *   its peak), re-armed when it falls below [Tuning.rearm] of the threshold, unless the last
 *   trigger is less than [refractory] s ago (0.1 s; with a locked tempo 0.3 beat).
 *
 * The defaults are tuned (random search) on the synthetic tracks of `BeatDetectionTest`.
 * Allocates nothing per hop.
 */
class BeatDetector(
    private val fps: Double,
    private val binHz: Float,
    private val nBins: Int,
    private val t: Tuning = Tuning(),
) {
    /** Low band: bins 0..[lowTop] (DC half weighted: a 50 Hz kick leaks into it in a short window). */
    private val lowTop = ((t.lowTopHz / binHz).toInt()).coerceIn(1, nBins - 2)
    private val midTop = ((t.midTopHz / binHz).toInt()).coerceIn(lowTop + 2, nBins)
    private val prev = FloatArray(nBins)

    private val winLen = (t.window * fps).toInt().coerceAtLeast(8)
    private val hist = FloatArray(winLen)
    private val scratch = FloatArray(winLen)
    private var count = 0L

    /** The low band from the short spectrum (fast), and from the analyzer's long one (steadier for soft, clickless kicks). */
    private val fastLow = LowBand()
    private val slowLow = LowBand()
    /** Mid flux over the threshold window. */
    private val midWin = FloatArray(winLen)
    private var midPeak = 0f
    private val peakDecay = exp(-1.0 / (t.peakTau * fps)).toFloat()
    private val strongDecay = exp(-1.0 / (t.strongTau * fps)).toFloat()
    private var armed = true

    /** Seconds after a trigger in which no other fires (set from the tempo, see [MusicAnalyzer]). */
    var refractory: Double = MIN_REFRACTORY

    /** Combined onset strength of the last hop, about 0..1. */
    var strength = 0f
        private set
    /** The threshold the last hop was compared with. */
    var threshold = 0f
        private set
    /** Recent strongest onset strength (falls slowly). */
    var strongest = 0f
        private set
    /** Low (kick) and mid parts of [strength] (each 0..1), for plots. */
    var bassPart = 0f
        private set
    var fullPart = 0f
        private set

    /** The low band's level, rise, height above its median and below its peak (dB), for plots and tuning. */

    /** Triggers so far. */
    var triggers = 0L
        private set
    /** Stream time of the last trigger, s. */
    var lastTrigger = Double.NEGATIVE_INFINITY
        private set
    /** Strength of the last trigger relative to [strongest] (0..1). */
    var lastTriggerStrength = 0f
        private set

    /**
     * One hop: [mag] are the magnitudes (bins 0 until nBins, ~1 for a full-scale sine), [time]
     * the stream time of the newest sample; [silent]: the level is below the silence floor (no
     * triggers). True if a trigger fired.
     */
    fun process(mag: FloatArray, slowEnergy: Float, time: Double, silent: Boolean): Boolean {
        var e = 0.5f * mag[0] * mag[0]
        for (k in 1..lowTop) e += mag[k] * mag[k]
        val fast = fastLow.score(e)
        val slow = if (slowEnergy >= 0f) slowLow.score(slowEnergy) else fast
        val low = maxOf(fast, t.slowWeight * slow)
        // alone (no click in the mids), the low band counts where both spectra see it: noise fluctuates in one at a time
        val lowOnly = minOf(fast, slow)
        // mids: spectral flux of the log magnitudes (the click of a kick, a snare), against its running peak
        var flux = 0f
        for (k in lowTop + 1 until midTop) {
            val l = ln(1f + LOG_GAIN * mag[k])
            val d = l - prev[k]
            prev[k] = l
            if (d > 0f) flux += d
        }
        flux /= (midTop - lowTop - 1)
        // significance: how far above its usual level (median + MADs of the window), and against its running peak
        val fMed = median(midWin)
        val fMad = mad(midWin, fMed)
        midWin[(count % winLen).toInt()] = flux
        midPeak = maxOf(flux, midPeak * peakDecay, t.midFloor)
        val sig = ((flux - fMed) / (t.midMads * fMad + 1e-6f)).coerceIn(0f, 1f)
        val mid = sig * (flux / midPeak)
        bassPart = low
        fullPart = mid
        val s = maxOf(t.lowAlone * lowOnly, t.bassWeight * low + (1f - t.bassWeight) * mid)

        // threshold from the window before this hop
        val n = minOf(count, winLen.toLong()).toInt()
        var thr: Float
        if (n >= 4) {
            for (i in 0 until n) scratch[i] = hist[i]
            val med = select(scratch, n, n / 2)
            for (i in 0 until n) scratch[i] = kotlin.math.abs(hist[i] - med)
            val mad = select(scratch, n, n / 2)
            thr = maxOf(med + t.kMad * mad, med + t.minContrast)
        } else {
            thr = t.minContrast
        }
        thr = maxOf(thr, t.relFloor * strongest, t.absFloor)
        threshold = thr
        strength = s
        hist[(count % winLen).toInt()] = s
        count++

        var fired = false
        // re-arm once the strength fell back (one trigger per onset)
        if (s < thr * t.rearm) armed = true
        if (!silent && armed && s >= thr && time - lastTrigger >= refractory) {
            triggers++
            lastTrigger = time
            lastTriggerStrength = if (strongest > 0f) (s / strongest).coerceAtMost(1f) else 1f
            fired = true
        }
        if (s >= thr) armed = false
        strongest = maxOf(s, strongest * strongDecay)
        return fired
    }

    /**
     * The kick evidence of a low band, 0..1: its level now against its level 10-25 ms ago (a kick
     * jumps up), above its median by more than it usually varies (noise fluctuates around it,
     * kicks stand out) and near its recent peak (a kick is the loudest low thing).
     */
    private inner class LowBand {
        private val hist = FloatArray(8) { SILENT_DB }
        private var pos = 0
        private val long = FloatArray((t.peakWindow * fps).toInt().coerceAtLeast(8)) { SILENT_DB }
        private var longPos = 0
        private val win = FloatArray(winLen) { SILENT_DB }
        private var winPos = 0

        fun score(energy: Float): Float {
            val d = maxOf(10f * log10(energy + 1e-12f), SILENT_DB)
            var ref = 0f
            for (back in 2..4) ref += hist[(pos - back + 8 * 4) % 8]
            ref /= 3f
            pos = (pos + 1) % 8
            hist[pos] = d
            long[longPos] = d
            longPos = (longPos + 1) % long.size
            var peak = SILENT_DB
            for (v in long) if (v > peak) peak = v
            val med = median(win)
            val dev = mad(win, med)
            win[winPos] = d
            winPos = (winPos + 1) % winLen
            val a = ((d - med - t.aboveMinDb - t.lowMads * dev) / t.aboveRangeDb).coerceIn(0f, 1f)
            val r = ((d - ref) / t.riseDb).coerceIn(0f, 1f)
            val n = (1f + (d - peak) / t.nearPeakDb).coerceIn(0f, 1f)
            return r * n * a
        }
    }

    private fun median(a: FloatArray): Float {
        for (i in a.indices) scratch[i] = a[i]
        return select(scratch, a.size, a.size / 2)
    }

    private fun mad(a: FloatArray, med: Float): Float {
        for (i in a.indices) scratch[i] = kotlin.math.abs(a[i] - med)
        return select(scratch, a.size, a.size / 2)
    }

    /** The [k]-th smallest of the first [n] values of [a] (reorders [a]; no allocation). */
    private fun select(a: FloatArray, n: Int, k: Int): Float {
        var lo = 0
        var hi = n - 1
        while (lo < hi) {
            val pivot = a[(lo + hi) ushr 1]
            var i = lo
            var j = hi
            while (i <= j) {
                while (a[i] < pivot) i++
                while (a[j] > pivot) j--
                if (i <= j) {
                    val tmp = a[i]; a[i] = a[j]; a[j] = tmp
                    i++; j--
                }
            }
            if (k <= j) hi = j else if (k >= i) lo = i else return a[k]
        }
        return a[k]
    }

    /** The detector's settings (see the class comment); one place, so they can be tuned. */
    data class Tuning(
        val lowTopHz: Float = 90f,
        val midTopHz: Float = 2490f,
        val riseDb: Float = 18.32f,
        val nearPeakDb: Float = 16.2f,
        val peakWindow: Double = 1.33,
        val aboveMinDb: Float = 1.52f,
        val lowMads: Float = 0.952f,
        val aboveRangeDb: Float = 6.89f,
        val bassWeight: Float = 0.548f,
        val peakTau: Double = 2.5,
        val midFloor: Float = 0.03f,
        val midMads: Float = 8.73f,
        val window: Double = 0.301,
        val kMad: Float = 8.27f,
        val minContrast: Float = 0.098f,
        val relFloor: Float = 0.369f,
        val absFloor: Float = 0.431f,
        val strongTau: Double = 2.0,
        val rearm: Float = 0.8f,
        /** Weight of the slow low band (the long spectrum) next to the fast one (0: not used). */
        val slowWeight: Float = 1f,
        /** How strongly the low band alone counts (a kick without a click). */
        val lowAlone: Float = 0.8f,
    )

    companion object {
        const val LOG_GAIN = 1000f
        /** Low band levels below this count as this (silence has no rise), dB. */
        const val SILENT_DB = -80f
        /** Shortest time between triggers, s (the analyzer raises it to a part of a beat with a tempo). */
        const val MIN_REFRACTORY = 0.1
    }
}
