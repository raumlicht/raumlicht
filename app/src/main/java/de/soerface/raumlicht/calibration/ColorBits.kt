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

    private val off = colors.getValue(PatternStep.AllOff)
    private val white = (colors.getValue(PatternStep.AllOn) - off).blurred(BLUR)
    private val codes = (0 until patterns.colorFrames).map { (colors.getValue(PatternStep.ColorCode(it)) - off).blurred(BLUR) }

    val matrix: FloatArray = config.colorMatrix?.toFloatArray()
        ?: crosstalk(off, (0 until 3).map { colors[PatternStep.Primary(it)] }, d, threshold)
        ?: Mat3f.identity()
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
                val bit = patterns.colorBit(f, ch)
                if (bit < 0) continue
                val m = if (wu[ch] < WEAK_CHANNEL * strongest) 0f else (2f * cu[ch] / wu[ch] - 1f).coerceIn(-2f, 2f)
                r[bit] = m
                val a = abs(m)
                if (channelMargin[ch].isNaN() || a < channelMargin[ch]) channelMargin[ch] = a
            }
        }
        return true
    }

    class Info(val matrix: FloatArray, val margins: FloatArray, val undecidedFraction: Float)

    /**
     * The matrix, per channel the 10th percentile of the margins of the LED core pixels, and the
     * fraction of core pixels with a channel below [minMargin].
     */
    fun info(minMargin: Float = DEFAULT_MIN_MARGIN): Info {
        val cores = cores()
        val per = Array(3) { ArrayList<Float>(cores.size) }
        var undecided = 0
        for (p in cores) {
            if (!decide(p)) continue
            var low = false
            for (ch in 0 until 3) {
                val m = channelMargin[ch]
                if (m.isNaN()) continue
                per[ch] += m
                if (m < minMargin) low = true
            }
            if (low) undecided++
        }
        val margins = FloatArray(3) { ch ->
            val l = per[ch].sorted()
            if (l.isEmpty()) Float.NaN else l[l.size / 10]
        }
        return Info(matrix, margins, if (cores.isEmpty()) 1f else undecided.toFloat() / cores.size)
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
    }
}
