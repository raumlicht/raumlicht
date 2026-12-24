package de.soerface.raumlicht.playlist

import kotlin.random.Random

/**
 * The timing of a playlist: which entry plays and when the next starts. Pure (time is passed in,
 * seconds of any monotonic clock), so it is tested without coroutines.
 *
 * Entries play for their duration each, in order or, with [shuffle], in a new random order every
 * round (never the same entry twice in a row across rounds). The crossfade to the next entry
 * starts when an entry's time is up, so it overlaps the beginning of the next one. Switches are
 * scheduled from the previous one (no drift); if the clock jumped far ahead (the phone slept
 * without the service) the next entry starts from now.
 */
class PlaylistRunner(
    durations: List<Double>,
    private val shuffle: Boolean,
    private val random: Random = Random.Default,
) {
    private val durations = durations.map { it.coerceAtLeast(MIN_SECONDS) }
    val size: Int get() = durations.size

    private var order = IntArray(0)
    private var pos = 0

    /** When the current entry started. */
    var startedAt: Double = 0.0
        private set

    /** Index (into the durations) of the entry playing, -1 before [start] or without entries. */
    var current: Int = -1
        private set

    /** Starts with the first entry (of a shuffled round) at [now]; returns it (-1 without entries). */
    fun start(now: Double, first: Int? = null): Int {
        if (size == 0) return -1
        order = newOrder(-1, first)
        pos = 0
        pausedAt = Double.NaN
        startedAt = now
        current = order[0]
        return current
    }

    /** When [paused] was set (its clock time), NaN while running. */
    private var pausedAt: Double = Double.NaN

    /** True while the entry's time is stopped ([pause]): it plays on until [resume] or [next]. */
    val paused: Boolean get() = !pausedAt.isNaN()

    /**
     * Stops the current entry's time at [now] (the "Hold" button, or switching by bars of music
     * instead): [update] switches nothing and [remaining] stays, until [resume] or [next].
     */
    fun pause(now: Double) {
        if (!paused) pausedAt = now
    }

    /** Lets the entry's time run on from where [pause] stopped it (its remaining time is kept). */
    fun resume(now: Double) {
        if (!paused) return
        startedAt += (now - pausedAt).coerceAtLeast(0.0)
        pausedAt = Double.NaN
    }

    /** Seconds left of the current entry at [now] (frozen while [paused]). */
    fun remaining(now: Double): Double {
        if (current < 0) return 0.0
        val at = if (paused) pausedAt else now
        return (startedAt + durations[current] - at).coerceAtLeast(0.0)
    }

    /**
     * The entry to switch to at [now] if the current one's time is up, else -1. Several entries
     * whose time all passed are skipped over, unless the clock jumped (then the next starts now).
     */
    fun update(now: Double): Int {
        if (current < 0 || paused) return -1
        if (now < startedAt + durations[current]) return -1
        var at = startedAt + durations[current]
        advance()
        // the clock jumped (more than an entry late): start this one now instead of skipping on
        if (now - at > durations[current]) at = now
        startedAt = at
        return current
    }

    /** Skips to the next entry at [now]; returns it. Ends a [pause]. */
    fun next(now: Double): Int {
        if (current < 0) return -1
        pausedAt = Double.NaN
        advance()
        startedAt = now
        return current
    }

    private fun advance() {
        pos++
        if (pos >= order.size) {
            order = newOrder(current, null)
            pos = 0
        }
        current = order[pos]
    }

    /** The order of a round: 0, 1, … or shuffled, not starting with [last] (if there is a choice), or with [first]. */
    private fun newOrder(last: Int, first: Int?): IntArray {
        if (!shuffle) {
            // in order, from [first] on
            val f = first?.takeIf { it in 0 until size } ?: 0
            return IntArray(size) { (f + it) % size }
        }
        val o = IntArray(size) { it }
        run {
            for (i in size - 1 downTo 1) {
                val j = random.nextInt(i + 1)
                val t = o[i]; o[i] = o[j]; o[j] = t
            }
            if (size > 1 && o[0] == last) {
                val j = 1 + random.nextInt(size - 1)
                val t = o[0]; o[0] = o[j]; o[j] = t
            }
        }
        if (first != null && first in 0 until size) {
            val k = o.indexOf(first)
            val t = o[0]; o[0] = o[k]; o[k] = t
        }
        return o
    }

    companion object {
        const val MIN_SECONDS = 1.0
    }
}
