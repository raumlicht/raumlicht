package de.soerface.ledstrip.calibration

import de.soerface.ledstrip.wled.LedFrame
import de.soerface.ledstrip.wled.rgb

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
}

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
) {
    constructor(ledCount: Int, config: CalibrationConfig) : this(ledCount, config.ledLevel, config.refineEvery, config.inverseFrames)

    val bits: Int = bitsFor(ledCount)

    val steps: List<PatternStep> = buildList {
        add(PatternStep.AllOn)
        add(PatternStep.AllOff)
        for (b in bitOrder(bits)) {
            add(PatternStep.Bit(b, inverse = false))
            if (inverse) add(PatternStep.Bit(b, inverse = true))
        }
        if (refineEvery >= 2) for (p in 0 until refineEvery) add(PatternStep.Sparse(p, refineEvery))
        add(PatternStep.AllOnAgain)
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
