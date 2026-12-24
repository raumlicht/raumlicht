package de.soerface.raumlicht.effects

import kotlin.math.exp
import kotlin.math.floor

/**
 * What the music does to one playing effect (the [EffectPlayer] has one for the current effect
 * and one for the effect fading out), per frame from the [ModInputs]:
 *
 * - **Beat** ([MusicReaction.BEAT]): on each beat (every 1, 2 or 4 beats), [BeatMode.TRIGGER]
 *   effects get [Effect.trigger] (and are told they are beat-driven, so Ripple drops its timed
 *   rings); [BeatMode.STEP] effects move their effect time in steps: one beat's worth of time,
 *   eased in over [STEP_EASE], then they stand still until the next beat.
 * - **Tempo** ([MusicReaction.TEMPO]): the effect's round ([Effect.cycleSeconds]) takes 1, 2, 4
 *   or 8 beats, and its phase is pulled towards the beat count (a Spin turn starts on the bar);
 *   effects without a round run at bpm/120 times their speed.
 * - **Bass/volume → size** via [Modulations.apply]; **→ brightness** via [brightness].
 * - **Highs → sparkle** ([sparkle]): single LEDs flash white with the hi-hats, fading in 80 ms.
 * - **Palette per bar**: the palette steps on every 1, 2 or 4 bars.
 *
 * All of it fades with [ModInputs.live]; beats act while they come ([ModInputs.beating]), the
 * tempo only while the beat clock is locked.
 * Allocates nothing per frame (except the modulated [EffectParams] copy).
 */
internal class MusicLayer(n: Int) {
    private var kind: EffectKind? = null
    private var seenBeats = Long.MIN_VALUE
    private var stepTarget = Double.NaN
    private var paletteShift = 0
    private var mods: List<Modulation> = emptyList()
    private val spark = FloatArray(n)
    private var rng = 0x2545F491

    fun reset(effect: Effect) {
        kind = EffectKind.of(effect)
        seenBeats = Long.MIN_VALUE
        stepTarget = Double.NaN
        paletteShift = 0
        spark.fill(0f)
    }

    /** The parameters of this frame: [base] with its (effective) modulations and palette steps. */
    fun params(base: EffectParams, effect: Effect, inputs: ModInputs): EffectParams {
        if (kind == null) kind = EffectKind.of(effect)
        mods = Modulations.effective(base, kind)
        return Modulations.apply(base, inputs, mods, paletteShift)
    }

    fun brightness(base: EffectParams, inputs: ModInputs): Float = Modulations.brightness(base, inputs, mods)

    /** Effect time after [dt] real seconds from [time]; fires beats into [effect]. */
    fun advance(dt: Double, time: Double, effect: Effect, space: EffectSpace, p: EffectParams, inputs: ModInputs): Double {
        val live = inputs.live.coerceIn(0f, 1f)
        val clock = inputs.locked && live > 0f && inputs.beatPeriod > 0.0
        var rate = p.speedFactor
        val tempo = Modulations.find(mods, ModSource.TEMPO, ModTarget.SPEED)
        if (tempo != null && clock) {
            val cycle = effect.cycleSeconds(space, p)
            val per = Modulations.tempoBeats(tempo.amount)
            if (cycle.isFinite() && cycle > 0.0) {
                val lockedRate = cycle / (per * inputs.beatPeriod)
                // where in its round the beat count says it should be, and where it is
                val beatInCycle = if (per <= 4) Math.floorMod(inputs.beatInBar, per) else (Math.floorMod(inputs.bars, 2L) * 4 + inputs.beatInBar).toInt()
                val want = (beatInCycle + inputs.beatPhase) / per.toDouble()
                val have = time / cycle - floor(time / cycle)
                var err = want - have
                err -= floor(err + 0.5)
                val pull = (1.0 + (err * PHASE_PULL).coerceIn(-0.5, 0.5))
                rate += (lockedRate * pull - rate) * live
            } else {
                rate *= 1.0 + (inputs.bpm / 120.0 - 1.0) * live
            }
        }
        val beat = Modulations.find(mods, ModSource.BEAT, ModTarget.TRIGGER)
        val mode = if (beat != null) effect.beatMode(p) else BeatMode.NONE
        // beats fire as they are heard: effects follow them while they come (no tempo needed)
        val driven = inputs.beating && live > 0.5f && inputs.beatPeriod > 0.0
        effect.setBeatDriven(driven && mode == BeatMode.TRIGGER)
        // a new beat?
        val newBeat = seenBeats != Long.MIN_VALUE && inputs.beats != seenBeats
        seenBeats = inputs.beats
        if (newBeat && driven) {
            if (beat != null && fires(beat.amount, inputs)) {
                when (mode) {
                    BeatMode.TRIGGER -> effect.trigger(time)
                    BeatMode.STEP -> {
                        val div = Modulations.beatDivision(beat.amount)
                        stepTarget = maxOf(if (stepTarget.isNaN()) time else stepTarget, time) + inputs.beatPeriod * div * rate
                    }
                    BeatMode.NONE -> {}
                }
            }
            val pal = Modulations.find(mods, ModSource.BAR, ModTarget.PALETTE)
            if (pal != null && inputs.beatInBar == 0 && Math.floorMod(inputs.bars, Modulations.paletteBars(pal.amount).toLong()) == 0L) paletteShift++
        }
        if (mode == BeatMode.STEP && driven) {
            if (stepTarget.isNaN()) stepTarget = time
            return time + (stepTarget - time) * (1.0 - exp(-dt / STEP_EASE))
        }
        stepTarget = Double.NaN
        return time + dt * rate
    }

    /** True if a beat reaction with [amount] fires on the beat in [inputs]. */
    private fun fires(amount: Float, inputs: ModInputs): Boolean = when (Modulations.beatDivision(amount)) {
        1 -> true
        2 -> inputs.beatInBar % 2 == 0
        else -> inputs.beatInBar == 0
    }

    /** Adds the sparkles ([MusicReaction.SPARKLE]) to [out]: new ones with the highs, all fading. */
    fun sparkle(out: IntArray, inputs: ModInputs) {
        val m = Modulations.find(mods, ModSource.HIGHS, ModTarget.SPARKLE)
        val n = minOf(out.size, spark.size)
        if (m == null || inputs.live <= 0f) {
            if (spark[0] != 0f || spark[n / 2] != 0f) spark.fill(0f)
            return
        }
        // new sparkles: about amount * highs * 4 % of the LEDs per frame
        val want = inputs.highs * inputs.highs * m.amount.coerceIn(0f, 1f) * inputs.live * n * SPARKLE_SHARE
        var count = want.toInt() + if (nextRandom() < want - want.toInt()) 1 else 0
        while (count-- > 0) spark[(nextRandom() * n).toInt().coerceIn(0, n - 1)] = 1f
        for (i in 0 until n) {
            val s = spark[i]
            if (s <= 0.01f) { spark[i] = 0f; continue }
            out[i] = blendTowardsWhite(out[i], s)
            spark[i] = s * SPARKLE_DECAY
        }
    }

    private fun blendTowardsWhite(c: Int, k: Float): Int {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return ((r + ((255 - r) * k).toInt()) shl 16) or ((g + ((255 - g) * k).toInt()) shl 8) or (b + ((255 - b) * k).toInt())
    }

    private fun nextRandom(): Float {
        var x = rng
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        rng = x
        return (x ushr 8) / 16777216f
    }

    companion object {
        /** Seconds over which a step eases in. */
        const val STEP_EASE = 0.045
        /** How strongly the tempo lock pulls the phase (rate change per round of error). */
        const val PHASE_PULL = 1.5
        /** Share of the LEDs that sparkle per frame at full highs and amount. */
        const val SPARKLE_SHARE = 0.04f
        /** A sparkle's level per frame (50 fps: about 80 ms to fade). */
        const val SPARKLE_DECAY = 0.78f
    }
}
