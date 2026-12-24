package de.soerface.raumlicht.music

import de.soerface.raumlicht.effects.ModInputs
import kotlin.math.exp

/**
 * Turns the analyzer's [MusicState] into the effects' [ModInputs] at render time, on the render
 * thread, without allocating.
 *
 * Two sources of beats:
 * - **Triggers** (before the tempo is known): every new trigger of the analyzer's [BeatDetector]
 *   fires a beat in the next frame, from the very first kick on, as it is heard.
 * - **The beat clock** (once it is locked, see [BeatTracker]): its beats fire, [latency] s early
 *   (the "latency" setting, default 0; they are predicted, so they can come on time), steady
 *   through missed kicks, noise and breaks; triggers are then ignored.
 * The clock also gives the bars (the downbeat), the tempo and the phase for the Tempo and Palette
 * reactions. Two beats are at least [MIN_GAP] s (or [GAP_BEATS] of a beat) apart: a trigger right
 * before the clock takes over is the same beat as its first one.
 *
 * [ModInputs.live] fades in and out over [FADE] s: 1 while music is on and not silent.
 */
class MusicReactor {
    val inputs = ModInputs()

    /** Clock beats fire this much early (s), to make up for the way to the LEDs (the "latency" setting). */
    var latency: Double = DEFAULT_LATENCY

    /** Called on each new bar (with the bar count) from [update]. */
    var onBar: ((Long) -> Unit)? = null

    private var epoch = Int.MIN_VALUE
    private var lastClockBeat = Long.MIN_VALUE
    private var seenTriggers = -1L
    /** Monotonic time of the last beat fired, s. */
    private var lastFire = Double.NEGATIVE_INFINITY
    /** Clock beat index of the last beat fired (Long.MIN_VALUE: none, or not locked). */
    private var lastFireBeat = Long.MIN_VALUE
    /** Beats fired while not locked (their place in a bar is counted). */
    private var freeCount = 0L
    /** Interval between the last fired beats (s), for the phase without a clock. */
    private var lastInterval = DEFAULT_PERIOD
    private var lastNow = Double.NaN

    /** Beats fired by a trigger, and by the clock (fill-in), for tests and the status. */
    var triggerBeats = 0L
        private set
    var clockBeats = 0L
        private set

    /** Updates [inputs] for monotonic clock time [now] (s) from [s]; [on]: music reaction is on and [s] is fresh. */
    fun update(now: Double, s: MusicState, on: Boolean): ModInputs {
        val dt = if (lastNow.isNaN()) 0.0 else (now - lastNow).coerceIn(0.0, 0.2)
        lastNow = now
        val i = inputs
        val target = if (on && !s.silent) 1f else 0f
        val step = (dt / FADE).toFloat()
        i.live = if (i.live < target) minOf(target, i.live + step) else maxOf(target, i.live - step)
        i.level = s.level
        i.bass = s.bass
        i.highs = s.highs
        val fall = (dt * PEAK_FALL).toFloat()
        for (b in 0 until ModInputs.BANDS) {
            val v = if (on) s.bands[b] else 0f
            i.bands[b] = v
            i.peaks[b] = maxOf(v, i.peaks[b] - fall)
        }
        if (!on) {
            seenTriggers = -1L
            i.locked = false
            i.beating = false
            i.beat *= exp(-dt / PULSE_DECAY).toFloat()
            i.beatPhase = 0f
            return i
        }
        val clock = s.locked && s.period > 0.0
        val gap = if (clock) maxOf(MIN_GAP, GAP_BEATS * s.period) else MIN_GAP
        val ref = now + latency + FRAME_LEAD - s.clockOffset
        if (clock && s.epoch != epoch) {
            // a new clock: its indices do not continue the old ones
            epoch = s.epoch
            lastClockBeat = s.beatAt(ref)
            lastFireBeat = Long.MIN_VALUE
        }

        // a trigger heard since the last frame: a beat now (only while there is no clock)
        if (seenTriggers < 0 || s.triggers < seenTriggers) seenTriggers = s.triggers
        if (s.triggers > seenTriggers) {
            seenTriggers = s.triggers
            val heard = s.lastTrigger + s.clockOffset
            if (!clock && now - lastFire >= gap && now - heard < MAX_LATE) {
                fire(now, Long.MIN_VALUE, s, false)
                triggerBeats++
            }
        }

        // the clock: its beats, as they come
        if (clock) {
            val n = s.beatAt(ref)
            if (n > lastClockBeat) {
                lastClockBeat = n
                val bt = s.beatTime(n)
                if (ref - bt < MAX_LATE && n != lastFireBeat && now - lastFire >= gap) {
                    fire(now, n, s, true)
                    clockBeats++
                }
            }
        }

        i.locked = clock
        i.bpm = if (clock) s.bpm else 0f
        i.beatPeriod = when {
            s.period > 0.0 -> s.period
            else -> lastInterval
        }
        i.beating = clock || now - lastFire < BEATING_SECONDS
        i.beatPhase = if (clock) ((ref - s.beatTime(s.beatAt(ref))) / s.period).toFloat().coerceIn(0f, 1f)
        else ((now - lastFire) / i.beatPeriod).toFloat().coerceIn(0f, 1f)
        i.beat = exp(-(now - lastFire).coerceAtLeast(0.0) / PULSE_DECAY).toFloat()
        return i
    }

    /** Fires a beat at [now]; [n]: its clock beat index (with a [clock]), for its place in the bar. */
    private fun fire(now: Double, n: Long, s: MusicState, clock: Boolean) {
        val i = inputs
        val since = now - lastFire
        if (since in 0.2..1.5) lastInterval = since
        lastFire = now
        i.beats++
        val sameBeat = clock && n == lastFireBeat
        val inBar = if (clock) Math.floorMod(n - s.downbeat, 4L).toInt() else Math.floorMod(freeCount++, 4L).toInt()
        lastFireBeat = if (clock) n else Long.MIN_VALUE
        i.beatInBar = inBar
        if (inBar == 0 && !sameBeat) {
            i.bars++
            onBar?.invoke(i.bars)
        }
    }

    companion object {
        const val DEFAULT_LATENCY = 0.0
        /** A trigger or clock beat older than this is dropped (a stall), s. */
        const val MAX_LATE = 0.12
        /** Half the player's frame interval (20 ms). */
        const val FRAME_LEAD = 0.01
        const val FADE = 0.5
        /** Decay of the beat pulse, s. */
        const val PULSE_DECAY = 0.12
        /** How fast the held spectrum peaks fall, per second. */
        const val PEAK_FALL = 0.6
        /** Beats are at least this far apart, s … */
        const val MIN_GAP = 0.1
        /** … and with a tempo at least this part of a beat. */
        const val GAP_BEATS = 0.3
        /** "Beating" (effects follow beats, e.g. Ripple drops its own rings) this long after a beat, s. */
        const val BEATING_SECONDS = 2.5
        /** Beat period assumed before any tempo or interval is known, s. */
        const val DEFAULT_PERIOD = 0.5
    }
}
