package de.soerface.raumlicht.diag

/**
 * Frame times of a stream over the last [windowMillis]: how many frames a second went out and
 * the longest gap between two (a stalled sender shows as a long gap even when the rate is fine).
 */
class StreamMeter(private val windowMillis: Long = 5_000) {
    private val times = ArrayDeque<Long>()

    data class Snapshot(
        /** Frames a second over the window (0 with fewer than two frames). */
        val framesPerSecond: Float,
        /** Longest time between two frames in the window, ms. */
        val maxGapMillis: Long,
        /** Frames in the window. */
        val frames: Int,
    ) {
        override fun toString(): String = "%.1f/s, longest gap %d ms".format(java.util.Locale.ROOT, framesPerSecond, maxGapMillis)
    }

    /** A frame went out at [nowMillis]. */
    fun record(nowMillis: Long) = synchronized(this) {
        times.addLast(nowMillis)
        trim(nowMillis)
    }

    /** The window up to [nowMillis]; a stream that stopped counts the gap since its last frame. */
    fun snapshot(nowMillis: Long): Snapshot = synchronized(this) {
        trim(nowMillis)
        if (times.isEmpty()) return Snapshot(0f, 0, 0)
        var maxGap = 0L
        var prev = times.first()
        for (t in times) {
            maxGap = maxOf(maxGap, t - prev)
            prev = t
        }
        val span = times.last() - times.first()
        val fps = if (times.size < 2 || span <= 0) 0f else (times.size - 1) * 1000f / span
        Snapshot(fps, maxGap, times.size)
    }

    private fun trim(now: Long) {
        while (times.isNotEmpty() && times.first() < now - windowMillis) times.removeFirst()
    }
}
