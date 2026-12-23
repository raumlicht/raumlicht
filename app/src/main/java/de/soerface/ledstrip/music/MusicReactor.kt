package de.soerface.ledstrip.music

import de.soerface.ledstrip.effects.ModInputs
import kotlin.math.exp

/**
 * Turns the analyzer's [MusicState] into the effects' [ModInputs] at render time, on the render
 * thread, without allocating.
 *
 * Beats are taken from the beat clock, not from the sound just heard: a beat fires when the
 * clock says it is [latency] seconds away, so that the light, which reaches the LEDs that much
 * later (DDP, WLED, the strip), shows on the beat. Stream times are mapped to the monotonic
 * clock with [MusicState.clockOffset]. Beats more than [MAX_LATE] late (a clock jump) are skipped.
 *
 * [ModInputs.live] fades in and out over [FADE] s: 1 while music is on and not silent.
 */
class MusicReactor {
    val inputs = ModInputs()

    /** Total output latency to compensate, s (the "Latency offset" setting). */
    var latency: Double = DEFAULT_LATENCY

    /** Called on each new bar (with the bar count) from [update]. */
    var onBar: ((Long) -> Unit)? = null

    private var epoch = Int.MIN_VALUE
    private var lastBeat = Long.MIN_VALUE
    private var lastBeatTime = Double.NEGATIVE_INFINITY
    private var lastNow = Double.NaN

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
        if (on && s.locked && s.period > 0.0) {
            // the stream time whose beat should light up now (half a frame ahead: frames are 20 ms apart, the nearest one fires)
            val ref = now + latency + FRAME_LEAD - s.clockOffset
            val n = s.beatAt(ref)
            if (s.epoch != epoch) {
                // a new clock: its indices do not continue the old ones
                epoch = s.epoch
                lastBeat = n
            }
            if (n > lastBeat) {
                lastBeat = n
                val bt = s.beatTime(n)
                if (ref - bt < MAX_LATE) {
                    lastBeatTime = bt
                    i.beats++
                    i.beatInBar = Math.floorMod(n - s.downbeat, 4L).toInt()
                    if (i.beatInBar == 0) {
                        i.bars++
                        onBar?.invoke(i.bars)
                    }
                }
            }
            i.locked = true
            i.bpm = s.bpm
            i.beatPeriod = s.period
            i.beatPhase = ((ref - s.beatTime(n)) / s.period).toFloat().coerceIn(0f, 1f)
            i.beat = exp(-(ref - lastBeatTime).coerceAtLeast(0.0) / PULSE_DECAY).toFloat()
        } else {
            i.locked = false
            i.beat *= exp(-dt / PULSE_DECAY).toFloat()
            i.beatPhase = 0f
        }
        return i
    }

    companion object {
        const val DEFAULT_LATENCY = 0.06
        const val MAX_LATE = 0.12
        /** Half the player's frame interval (20 ms). */
        const val FRAME_LEAD = 0.01
        const val FADE = 0.5
        /** Decay of the beat pulse, s. */
        const val PULSE_DECAY = 0.12
        /** How fast the held spectrum peaks fall, per second. */
        const val PEAK_FALL = 0.6
    }
}
