package de.soerface.raumlicht.calibration

import kotlin.math.abs
import kotlin.math.max

/** Decides, per pixel, the code bits of the LED that lights it (see [CalibrationDecoder]). */
internal interface BitDecider {
    /** All-on minus all-off (luma), lightly blurred: where the LEDs are. */
    val d: GrayImage
    val noise: Float
    /** Pixels above this in [d] are lit by an LED. */
    val threshold: Float
    /** Signed margin per bit of the last [decide]d pixel: > 0 set, < 0 clear, 1 = clean. */
    val r: FloatArray
    /** Decides the bits of pixel [p] into [r]; false if no LED lights it. */
    fun decide(p: Int): Boolean
}

/**
 * Colour patterns ([CalibrationPatterns.color]): each colour frame carries three bits, one per
 * LED channel. Per pixel, the camera's RGB (minus all-off) is unmixed with the inverse of the
 * crosstalk matrix M (how the camera's R, G, B respond to the LED's red, green and blue: they
 * overlap, green the most), and divided by the unmixed white of all-on at that pixel: that
 * cancels a white-balance tint and the colour differences between LEDs. A channel is set if its
 * share is above one half; its margin is |2 share - 1|. Channels the white barely shows (a
 * pixel lit by one LED's blue only, say) count as undecided, so the pixel does not vote.
 *
 * M comes from the three primary frames (every LED lit in one colour), summed over the LED core
 * pixels, each column scaled to its largest entry; or from [CalibrationConfig.colorMatrix].
 */
internal class ColorBits(
    private val patterns: CalibrationPatterns,
    config: CalibrationConfig,
    aligned: Map<PatternStep, GrayImage>,
    colors: Map<PatternStep, ColorImage>,
) : BitDecider {
    override val d: GrayImage = (aligned.getValue(PatternStep.AllOn) - aligned.getValue(PatternStep.AllOff)).blurred(BLUR)
    override val noise = CalibrationDecoder.robustSigma(d.data)
    override val threshold = CalibrationDecoder.ledThreshold(d, noise)
    override val r = FloatArray(patterns.bits)

    private val colors0 = colors
    private val off = colors.getValue(PatternStep.AllOff)
    private val white = (colors.getValue(PatternStep.AllOn) - off).blurred(BLUR)
    private val codes = (0 until patterns.colorFrames).map { (colors.getValue(PatternStep.ColorCode(it)) - off).blurred(BLUR) }
    /** Two-channel stage: the bits of [CalibrationPatterns.repairChannel], from the repair frames. */
    private val repairs = (0 until patterns.repairFrames).map { (colors.getValue(PatternStep.ColorRepair(it, patterns.repairChannel)) - off).blurred(BLUR) }

    /** Measured from the primary frames if they were taken (also when the runner re-measured a known matrix). */
    private val measuredMatrix: FloatArray? = crosstalk(off, (0 until 3).map { colors[PatternStep.Primary(it)] }, d, threshold)
    val measured: Boolean = measuredMatrix != null
    val matrix: FloatArray = measuredMatrix ?: config.colorMatrix?.toFloatArray() ?: Mat3f.identity()
    private val inverse = Mat3f.inverse(matrix) ?: Mat3f.identity()
    private val wu = FloatArray(3)
    private val cu = FloatArray(3)

    /** Per channel (R, G, B): the margin of the last [decide]d pixel, NaN if not decided. */
    val channelMargin = FloatArray(3)

    override fun decide(p: Int): Boolean {
        if (d.data[p] <= threshold) return false
        Mat3f.apply(inverse, white.r.data[p], white.g.data[p], white.b.data[p], wu)
        val strongest = max(wu[0], max(wu[1], wu[2]))
        if (strongest <= 0f) return false
        for (ch in 0 until 3) channelMargin[ch] = Float.NaN
        for ((f, c) in codes.withIndex()) {
            Mat3f.apply(inverse, c.r.data[p], c.g.data[p], c.b.data[p], cu)
            for (ch in 0 until 3) {
                // the repaired channel's bits come from the repair frames
                if (ch == patterns.repairChannel) continue
                channel(patterns.colorBit(f, ch), ch, strongest)
            }
        }
        for ((f, c) in repairs.withIndex()) {
            Mat3f.apply(inverse, c.r.data[p], c.g.data[p], c.b.data[p], cu)
            for (ch in 0 until 3) channel(patterns.repairBit(f, ch), ch, strongest)
        }
        return true
    }

    /** Decides [bit] from channel [ch] of the unmixed code [cu] against the unmixed white [wu]. */
    private fun channel(bit: Int, ch: Int, strongest: Float) {
        if (bit < 0) return
        val m = if (wu[ch] < WEAK_CHANNEL * strongest) 0f else (2f * cu[ch] / wu[ch] - 1f).coerceIn(-2f, 2f)
        r[bit] = m
        val a = abs(m)
        if (channelMargin[ch].isNaN() || a < channelMargin[ch]) channelMargin[ch] = a
    }

    class Info(
        val matrix: FloatArray,
        val margins: FloatArray,
        val undecidedFraction: Float,
        /**
         * Per channel c: the fraction of core pixels that would still be undecided if channel c
         * were not used (its bits shown again in the other two, [PatternStep.ColorRepair]).
         */
        val undecidedWithout: FloatArray = FloatArray(3) { undecidedFraction },
        /** The matrix was measured in this capture. */
        val measured: Boolean = false,
        /** The LEDs' white unmixed with [matrix] ([unmixedWhite]). */
        val white: FloatArray? = null,
    ) {
        /**
         * The channel whose bits to repeat in the other two (the two-channel stage), or -1 if
         * dropping one channel does not bring the undecided pixels to [maxUndecided] or below.
         */
        fun repairChannel(maxUndecided: Float): Int {
            val c = (0 until 3).minByOrNull { undecidedWithout[it] } ?: return -1
            return if (undecidedWithout[c] <= maxUndecided) c else -1
        }
    }

    /**
     * The matrix, per channel the 10th percentile of the margins of the LED core pixels, and the
     * fraction of core pixels with a channel below [minMargin].
     */
    fun info(minMargin: Float = DEFAULT_MIN_MARGIN): Info {
        val cores = cores()
        val per = Array(3) { ArrayList<Float>(cores.size) }
        var undecided = 0
        val without = IntArray(3)
        val low = BooleanArray(3)
        for (p in cores) {
            if (!decide(p)) continue
            for (ch in 0 until 3) {
                val m = channelMargin[ch]
                low[ch] = !m.isNaN() && m < minMargin
                if (!m.isNaN()) per[ch] += m
            }
            if (low[0] || low[1] || low[2]) undecided++
            for (c in 0 until 3) if ((0 until 3).any { it != c && low[it] }) without[c]++
        }
        val margins = FloatArray(3) { ch ->
            val l = per[ch].sorted()
            if (l.isEmpty()) Float.NaN else l[l.size / 10]
        }
        val n = cores.size
        return Info(
            matrix, margins, if (n == 0) 1f else undecided.toFloat() / n,
            FloatArray(3) { if (n == 0) 1f else without[it].toFloat() / n },
            measured, unmixedWhite(matrix, off, colors0.getValue(PatternStep.AllOn), d, threshold),
        )
    }

    /** The LED core pixels: clearly lit in [d] (the bright half of an LED's glow). */
    private fun cores(): IntArray = coreIndices(d, threshold)

    companion object {
        private const val BLUR = 0.8f
        /** A channel the unmixed white shows below this fraction of its strongest one is not decided. */
        private const val WEAK_CHANNEL = 0.25f
        private const val DEFAULT_MIN_MARGIN = 0.3f

        fun coreIndices(d: GrayImage, threshold: Float): IntArray {
            val lit = ArrayList<Float>()
            for (v in d.data) if (v > threshold) lit += v
            if (lit.isEmpty()) return IntArray(0)
            lit.sort()
            val peak = lit[(lit.size * 0.98).toInt().coerceAtMost(lit.size - 1)]
            val t = max(threshold, 0.4f * peak)
            var n = 0
            for (v in d.data) if (v > t) n++
            val out = IntArray(n)
            n = 0
            for (i in d.data.indices) if (d.data[i] > t) out[n++] = i
            return out
        }

        /**
         * The crosstalk matrix from the primary frames: column c = the camera's R, G, B summed
         * over the LED core pixels of primary c (minus all-off; clipped pixels left out), scaled
         * to its largest entry. Null if a primary is missing or shows nothing.
         */
        fun crosstalk(off: ColorImage, primaries: List<ColorImage?>, d: GrayImage, threshold: Float): FloatArray? {
            val cores = coreIndices(d, threshold)
            if (cores.isEmpty()) return null
            val m = FloatArray(9)
            for (c in 0 until 3) {
                val p = primaries[c] ?: return null
                var sr = 0f
                var sg = 0f
                var sb = 0f
                for (i in cores) {
                    val pr = p.r.data[i]
                    val pg = p.g.data[i]
                    val pb = p.b.data[i]
                    if (pr >= CLIPPED || pg >= CLIPPED || pb >= CLIPPED) continue
                    sr += pr - off.r.data[i]
                    sg += pg - off.g.data[i]
                    sb += pb - off.b.data[i]
                }
                val top = max(sr, max(sg, sb))
                if (top <= 0f) return null
                m[c] = sr / top
                m[3 + c] = sg / top
                m[6 + c] = sb / top
            }
            return m
        }

        private const val CLIPPED = 250f

        /**
         * The LEDs' white (all-on minus all-off, summed over the LED core pixels, clipped ones
         * left out) unmixed with [matrix], scaled to its largest channel; null if nothing is lit.
         * With the same camera settings it stays the same from view to view (the LEDs' own white);
         * a changed white balance or exposure (or a wrong matrix) changes it.
         */
        fun unmixedWhite(matrix: FloatArray, off: ColorImage, on: ColorImage, d: GrayImage, threshold: Float): FloatArray? {
            val inverse = Mat3f.inverse(matrix) ?: return null
            val cores = coreIndices(d, threshold)
            var sr = 0f
            var sg = 0f
            var sb = 0f
            for (i in cores) {
                val r = on.r.data[i]
                val g = on.g.data[i]
                val b = on.b.data[i]
                if (r >= CLIPPED || g >= CLIPPED || b >= CLIPPED) continue
                sr += r - off.r.data[i]
                sg += g - off.g.data[i]
                sb += b - off.b.data[i]
            }
            val u = FloatArray(3)
            Mat3f.apply(inverse, sr, sg, sb, u)
            val top = max(u[0], max(u[1], u[2]))
            if (top <= 0f) return null
            return FloatArray(3) { u[it] / top }
        }

        /** Largest per-channel difference of two [unmixedWhite]s. */
        fun whiteDifference(a: List<Float>, b: FloatArray): Float = (0 until 3).maxOf { abs(a[it] - b[it]) }
    }
}
