package de.soerface.ledstrip.effects

import kotlinx.serialization.Serializable

/**
 * Hook for live inputs (planned: "react to music" from the microphone). A [Modulation] scales one
 * parameter of an effect per frame by a live input; beats additionally reach the effect as
 * [Effect.trigger] (Ripple fires a ring). Nothing produces inputs yet: with [ModInputs.NONE] (or
 * no modulations) the parameters are used as they are.
 *
 * They are part of [EffectParams], so presets keep them, and the effects need no change to
 * support them: [Modulations.apply] runs in the player before rendering.
 */
@Serializable
data class Modulation(
    val source: ModSource,
    val target: ModTarget,
    /** 0..1: how far the input moves the target (0 = not at all). */
    val amount: Float = 0.5f,
)

@Serializable
enum class ModSource { LEVEL, BASS, BEAT }

@Serializable
enum class ModTarget { BRIGHTNESS, SIZE, SPEED }

/** The live inputs of a frame, each 0..1 ([beat]: 1 on a beat, decaying). */
class ModInputs(var level: Float = 0f, var bass: Float = 0f, var beat: Float = 0f) {
    fun of(source: ModSource): Float = when (source) {
        ModSource.LEVEL -> level
        ModSource.BASS -> bass
        ModSource.BEAT -> beat
    }

    companion object {
        val NONE = ModInputs()
    }
}

object Modulations {
    /** [base] with its modulations applied for [inputs] (the same object without modulations). */
    fun apply(base: EffectParams, inputs: ModInputs): EffectParams {
        if (base.modulations.isEmpty()) return base
        var size = base.size
        var speed = base.speed
        for (m in base.modulations) {
            val k = inputs.of(m.source) * m.amount.coerceIn(0f, 1f)
            when (m.target) {
                ModTarget.SIZE -> size += (1f - size) * k
                ModTarget.SPEED -> speed += (1f - speed) * k
                ModTarget.BRIGHTNESS -> {}
            }
        }
        return if (size == base.size && speed == base.speed) base else base.copy(size = size, speed = speed)
    }

    /** Brightness factor 0..1 of [params] for [inputs]: 1 - amount + amount * input (1 without such modulations). */
    fun brightness(params: EffectParams, inputs: ModInputs): Float {
        var f = 1f
        for (m in params.modulations) {
            if (m.target != ModTarget.BRIGHTNESS) continue
            val a = m.amount.coerceIn(0f, 1f)
            f *= 1f - a + a * inputs.of(m.source)
        }
        return f
    }
}
