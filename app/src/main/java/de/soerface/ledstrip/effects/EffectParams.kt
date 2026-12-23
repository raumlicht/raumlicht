package de.soerface.ledstrip.effects

import kotlinx.serialization.Serializable
import kotlin.math.pow

/**
 * Parameters of an effect. Every effect uses the ones its [EffectKind] says; the others are kept
 * so that switching effects back and forth keeps the settings.
 */
@Serializable
data class EffectParams(
    /** Direction in degrees, counter-clockwise on screen: 0 = right, 90 = up. */
    val angle: Float = 0f,
    /** 0..1; 0.5 is normal speed (see [speedFactor]). */
    val speed: Float = 0.5f,
    /** 0..1: band width, ring width, rainbow scale, noise scale or tail length. */
    val size: Float = 0.5f,
    /** `0xRRGGBB`, for the single-colour effects. */
    val color: Int = 0xFFB547,
    val palette: EffectPalette = EffectPalette.RAINBOW,
    /** Origin of the radial effects, in effect space (see [EffectSpace]). */
    val originX: Float = 0.5f,
    val originY: Float = 0.5f,
) {
    /** Effect time runs this much faster than real time: 0.25x .. 4x, 1x in the middle. */
    val speedFactor: Double get() = 4.0.pow(2.0 * speed.coerceIn(0f, 1f) - 1.0)
}

/** The available effects, with what they use and their defaults. */
enum class EffectKind(
    val label: String,
    val description: String,
    val usesDirection: Boolean,
    val usesOrigin: Boolean,
    /** True: one colour ([EffectParams.color]); false: a palette. */
    val usesColor: Boolean,
    val sizeLabel: String,
    val defaults: EffectParams,
) {
    SWEEP(
        "Sweep", "A soft band of light moves across the strip's shape. Drag on the map to set the direction.",
        usesDirection = true, usesOrigin = false, usesColor = true, sizeLabel = "Width",
        defaults = EffectParams(angle = 0f, size = 0.4f, color = 0xFFB547),
    ),
    RIPPLE(
        "Ripple", "Rings spread from a point. Tap the map to drop a new ring there.",
        usesDirection = false, usesOrigin = true, usesColor = false, sizeLabel = "Ring width",
        defaults = EffectParams(size = 0.35f, palette = EffectPalette.OCEAN),
    ),
    RAINBOW(
        "Rainbow", "Colours flow across the shape along a direction. Drag on the map to turn it.",
        usesDirection = true, usesOrigin = false, usesColor = false, sizeLabel = "Scale",
        defaults = EffectParams(angle = 0f, size = 0.3f, palette = EffectPalette.RAINBOW),
    ),
    PULSE(
        "Breathe", "Light breathes out from a centre and back. Tap or drag on the map to move the centre.",
        usesDirection = false, usesOrigin = true, usesColor = false, sizeLabel = "Softness",
        defaults = EffectParams(size = 0.5f, palette = EffectPalette.WARM),
    ),
    PLASMA(
        "Plasma", "Smooth noise flowing over the strip's shape.",
        usesDirection = false, usesOrigin = false, usesColor = false, sizeLabel = "Blob size",
        defaults = EffectParams(size = 0.5f, speed = 0.4f, palette = EffectPalette.OCEAN),
    ),
    CHASE(
        "Chase", "Classic: a light runs along the wiring order, ignoring the shape (for comparison).",
        usesDirection = false, usesOrigin = false, usesColor = true, sizeLabel = "Tail",
        defaults = EffectParams(size = 0.3f, color = 0xFFB547),
    ),
    ;

    fun create(): Effect = when (this) {
        SWEEP -> SweepEffect()
        RIPPLE -> RippleEffect()
        RAINBOW -> RainbowEffect()
        PULSE -> PulseEffect()
        PLASMA -> PlasmaEffect()
        CHASE -> ChaseEffect()
    }
}
