package de.soerface.raumlicht.map

/**
 * When a touch on the map may start painting. The first finger of a pinch lands a moment before
 * the second, so painting right at the first touch left a dot wherever the user zoomed. A stroke
 * starts only once the touch is known to be a one-finger gesture: the finger moved beyond the
 * touch slop, stayed down for [DELAY_MILLIS], or lifted (a tap paints a dot). A second finger
 * before that makes it a pinch, which never paints.
 */
object StrokeStart {
    /** How long one finger must be alone on the map before it paints without moving. */
    const val DELAY_MILLIS = 120L

    enum class Decision {
        /** Not known yet: wait for the next pointer event (or the delay). */
        WAIT,
        /** One finger: paint from where it went down. */
        PAINT,
        /** Lifted before the delay: a tap, paint a dot. */
        TAP,
        /** A second finger arrived: zoom and pan, never paint. */
        PINCH,
    }

    /**
     * [pressed] fingers down now, the first one [distance] px from where it went down,
     * [elapsedMillis] after it went down.
     */
    fun decide(pressed: Int, distance: Float, slop: Float, elapsedMillis: Long, delayMillis: Long = DELAY_MILLIS): Decision =
        when {
            pressed >= 2 -> Decision.PINCH
            pressed == 0 -> Decision.TAP
            distance > slop || elapsedMillis >= delayMillis -> Decision.PAINT
            else -> Decision.WAIT
        }
}
