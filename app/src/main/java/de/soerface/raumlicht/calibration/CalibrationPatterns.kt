package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.rgb

/** What one calibration frame shows. */
sealed interface PatternStep {
    /** All LEDs on: the reference for blob detection and frame registration. */
    data object AllOn : PatternStep

    /** All LEDs off: the ambient light. */
    data object AllOff : PatternStep

    /**
     * LEDs whose code has bit [bit] set are on (or, if [inverse], those where it is clear). The
     * inverse frames are only part of the robust sequence ([CalibrationConfig.inverseFrames]).
     */
    data class Bit(val bit: Int, val inverse: Boolean) : PatternStep

    /** Every [every]-th LED on, starting at [phase]: isolated LEDs to refine the positions. */
    data class Sparse(val phase: Int, val every: Int) : PatternStep

    /** All LEDs on again at the end, to detect if the camera moved during the capture. */
    data object AllOnAgain : PatternStep

    /**
     * Colour patterns (experimental): all LEDs in one primary colour (0 red, 1 green, 2 blue) at
     * the LED level, to measure how the camera mixes the LED colours (the crosstalk matrix).
     */
    data class Primary(val channel: Int) : PatternStep

    /**
     * Colour patterns (experimental): three code bits in one frame, one per colour channel
     * ([CalibrationPatterns.colorBit]): LED i is red if its first bit is set, green for the
     * second, blue for the third, mixed for several.
     */
    data class ColorCode(val frame: Int) : PatternStep

    /**
     * Colour patterns, two-channel stage: the camera could not tell colour [channel] apart (a
     * strongly coloured room light, a clipping or noisy channel), so the code bits it carried in
     * the [ColorCode] frames are shown again in the other two channels
     * ([CalibrationPatterns.repairBit]): ceil(bits in that channel / 2) frames, instead of all
     * grayscale bit frames.
     */
    data class ColorRepair(val frame: Int, val channel: Int) : PatternStep
}

/** A frame whose information is in its colour (decoded from the RGB frames). */
val PatternStep.isColor: Boolean
    get() = this is PatternStep.Primary || this is PatternStep.ColorCode || this is PatternStep.ColorRepair

/**
 * The structured-light sequence: all on, all off, then for every bit of the LED code the pattern
 * (and, if [inverse], its inverse), then (optionally) every k-th LED for k phases, then all on
 * again. Fast (default): 2 + bits + 1 frames, 11 for 150 LEDs; robust with inverses and
 * refinement: 2 + 2 bits + 4 + 1 = 23.
 *
 * LED i is identified by the reflected binary Gray code of i, not by i itself: neighbouring
 * LEDs on the strip then differ in exactly one bit, so a camera pixel that sees the glow of two
 * neighbours decodes to one of them instead of to some unrelated index.
 */
class CalibrationPatterns(
    val ledCount: Int,
    val level: Int = DEFAULT_LEVEL,
    val refineEvery: Int = 0,
    val inverse: Boolean = false,
    /**
     * Experimental colour patterns: three bits per frame in the red, green and blue channels.
     * Sequence: all on (white), all off, the three primaries (unless [primaries] is false: the
     * crosstalk matrix is known), ceil(bits / 3) colour frames; no all-on again. 8 frames for
     * 150 LEDs (5 without the primaries).
     */
    val color: Boolean = false,
    val primaries: Boolean = true,
    /** Colour patterns whose channels could not be told apart: the grayscale bit frames as well. */
    val grayFallback: Boolean = false,
    /**
     * Colour patterns: the channel (0 red, 1 green, 2 blue) the camera could not tell apart, whose
     * bits are repeated in the other two ([PatternStep.ColorRepair]); -1 = none.
     */
    val repairChannel: Int = -1,
) {
    constructor(ledCount: Int, config: CalibrationConfig) : this(
        ledCount, config.ledLevel, config.refineEvery, config.inverseFrames,
        color = config.colorPatterns, primaries = config.colorMatrix == null,
    )

    val bits: Int = bitsFor(ledCount)

    /** Colour frames: three bits each. */
    val colorFrames: Int = if (color) (bits + 2) / 3 else 0

    private val order = bitOrder(bits)

    /**
     * The code bit that colour frame [frame] shows in [channel] (0 red, 1 green, 2 blue), or -1.
     * In the alternating fine/coarse [bitOrder]: every colour frame has a fine bit, so its change
     * shows wherever a few LEDs are in view.
     */
    fun colorBit(frame: Int, channel: Int): Int = order.getOrElse(3 * frame + channel) { -1 }

    /** The code bits the colour frames carry in [repairChannel], in frame order (empty without). */
    val repairBits: List<Int> =
        if (color && repairChannel in 0..2) (0 until colorFrames).map { colorBit(it, repairChannel) }.filter { it >= 0 } else emptyList()

    /** The two channels the repair frames use. */
    private val repairChannels = (0 until 3).filter { it != repairChannel }

    /** Repair frames: two bits each. */
    val repairFrames: Int = (repairBits.size + 1) / 2

    /** The code bit repair frame [frame] shows in [channel], or -1 (the repaired channel itself is dark). */
    fun repairBit(frame: Int, channel: Int): Int {
        val slot = repairChannels.indexOf(channel)
        if (slot < 0 || repairBits.isEmpty()) return -1
        return repairBits.getOrElse(2 * frame + slot) { -1 }
    }

    /** The same sequence with other parameters (the brightness adaptation). */
    fun with(
        level: Int = this.level,
        refineEvery: Int = this.refineEvery,
        inverse: Boolean = this.inverse,
        grayFallback: Boolean = this.grayFallback,
        repairChannel: Int = this.repairChannel,
        primaries: Boolean = this.primaries,
    ) = CalibrationPatterns(ledCount, level, refineEvery, inverse, color, primaries, grayFallback, repairChannel)

    val steps: List<PatternStep> = buildList {
        add(PatternStep.AllOn)
        add(PatternStep.AllOff)
        if (color) {
            if (primaries) for (c in 0 until 3) add(PatternStep.Primary(c))
            for (f in 0 until colorFrames) add(PatternStep.ColorCode(f))
            for (f in 0 until repairFrames) add(PatternStep.ColorRepair(f, repairChannel))
        }
        if (!color || grayFallback) {
            for (b in order) {
                add(PatternStep.Bit(b, inverse = false))
                if (inverse) add(PatternStep.Bit(b, inverse = true))
            }
        }
        if (refineEvery >= 2) for (p in 0 until refineEvery) add(PatternStep.Sparse(p, refineEvery))
        if (!color) add(PatternStep.AllOnAgain)
    }

    private val on = rgb(level, level, level)

    fun frame(step: PatternStep): LedFrame = when (step) {
        PatternStep.AllOn, PatternStep.AllOnAgain -> LedFrame.solid(ledCount, on)
        PatternStep.AllOff -> LedFrame.black(ledCount)
        is PatternStep.Bit -> LedFrame(ledCount) { i ->
            val set = (gray(i) shr step.bit) and 1 == 1
            if (set != step.inverse) on else 0
        }
        is PatternStep.Sparse -> LedFrame(ledCount) { i -> if (i % step.every == step.phase) on else 0 }
        is PatternStep.Primary -> LedFrame.solid(ledCount, channel(step.channel))
        is PatternStep.ColorCode -> LedFrame(ledCount) { i ->
            val code = gray(i)
            var c = 0
            for (ch in 0 until 3) {
                val b = colorBit(step.frame, ch)
                if (b >= 0 && (code shr b) and 1 == 1) c = c or channel(ch)
            }
            c
        }
        is PatternStep.ColorRepair -> LedFrame(ledCount) { i ->
            val code = gray(i)
            var c = 0
            for (ch in 0 until 3) {
                val b = repairBit(step.frame, ch)
                if (b >= 0 && (code shr b) and 1 == 1) c = c or channel(ch)
            }
            c
        }
    }

    private fun channel(c: Int): Int = when (c) {
        0 -> rgb(level, 0, 0)
        1 -> rgb(0, level, 0)
        else -> rgb(0, 0, level)
    }

    companion object {
        /** White level of a lit LED (0..255); low, so the LEDs don't bloom in the camera. */
        const val DEFAULT_LEVEL = 128

        /** Refinement frames (robust mode) light every 4th LED, so each glow is isolated. */
        const val DEFAULT_REFINE_EVERY = 4

        /**
         * The order in which the bits are shown: fine and coarse bits alternate (0, 7, 1, 6, 2, 5,
         * 3, 4 for 8 bits). Bit b of the Gray code changes
         * every 2^(b+1) LEDs, so a fine bit differs from any other pattern within every few
         * LEDs: each pattern change is visible wherever the camera sees a handful of the strip's
         * LEDs (a partly visible strip, a 3D view from the side). Two coarse bits in a row (the
         * plain order 6, 7) may not change a single LED in the visible part.
         */
        fun bitOrder(bits: Int): List<Int> {
            val out = ArrayList<Int>(bits)
            var lo = 0
            var hi = bits - 1
            while (lo <= hi) {
                out += lo++
                if (lo <= hi) out += hi--
            }
            return out
        }

        fun bitsFor(ledCount: Int): Int {
            var b = 1
            while ((1 shl b) < ledCount) b++
            return b
        }

        fun gray(i: Int): Int = i xor (i ushr 1)

        fun fromGray(g: Int): Int {
            var v = g
            var s = g ushr 1
            while (s != 0) {
                v = v xor s
                s = s ushr 1
            }
            return v
        }
    }
}
