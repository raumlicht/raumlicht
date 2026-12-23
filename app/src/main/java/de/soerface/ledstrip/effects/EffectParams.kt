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
    /** Direction of the 3D effects (Rise: up or down, Spin: [Direction3D.DOWN] clockwise seen from above, Wave: any). */
    val direction3D: Direction3D = Direction3D.UP,
    /** Origin of the 3D effects (Sphere's centre, Spin's axis), in normalized 3D effect space (see [EffectSpace]). */
    val origin3X: Float = 0.5f,
    val origin3Y: Float = 0.5f,
    val origin3Z: Float = 0.5f,
    /**
     * Sweep / Rainbow: true if the direction was set in space (a swipe on the 3D view): then
     * [dir3X], [dir3Y], [dir3Z] (a unit vector in the room frame: right, up, front) is used
     * instead of [angle], if the room has a 3D map.
     */
    val inSpace: Boolean = false,
    val dir3X: Float = 1f,
    val dir3Y: Float = 0f,
    val dir3Z: Float = 0f,
    /** Path: tail length 0..1 (see [PathEffect.tailM]). */
    val tail: Float = 0.4f,
    /** Path: scales every point's width, 0..1 (see [PathEffect.widthScale]; 0.5 = 1x). */
    val width: Float = 0.5f,
    val pathMode: PathMode = PathMode.LOOP,
) {
    /** Effect time runs this much faster than real time: 0.25x .. 4x, 1x in the middle. */
    val speedFactor: Double get() = 4.0.pow(2.0 * speed.coerceIn(0f, 1f) - 1.0)
}

/** Directions in the room frame (as seen from the front). */
@Serializable
enum class Direction3D(val label: String, val dx: Float, val dy: Float, val dz: Float) {
    RIGHT("Right", 1f, 0f, 0f),
    LEFT("Left", -1f, 0f, 0f),
    UP("Up", 0f, 1f, 0f),
    DOWN("Down", 0f, -1f, 0f),
    /** Towards the viewer standing in front. */
    FRONT("To front", 0f, 0f, 1f),
    BACK("To back", 0f, 0f, -1f),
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
    /** Needs a 3D map (offered only with one). */
    val needs3D: Boolean = false,
    /** The 3D directions to choose from, with their labels (empty: none). */
    val directions3D: List<Pair<Direction3D, String>> = emptyList(),
    /** Uses the 3D origin (tap an LED in the 3D view to move it). */
    val usesOrigin3D: Boolean = false,
) {
    SWEEP(
        "Sweep", "A soft band of light moves across the strip's shape. Drag on the map to set the direction, or swipe on the 3D view: then a plane sweeps through the room.",
        usesDirection = true, usesOrigin = false, usesColor = true, sizeLabel = "Width",
        defaults = EffectParams(angle = 0f, size = 0.4f, color = 0xFFB547),
    ),
    RIPPLE(
        "Ripple", "Rings spread from a point. Tap the map to drop a new ring there.",
        usesDirection = false, usesOrigin = true, usesColor = false, sizeLabel = "Ring width",
        defaults = EffectParams(size = 0.35f, palette = EffectPalette.OCEAN),
    ),
    RAINBOW(
        "Rainbow", "Colours flow across the shape along a direction. Drag on the map to turn it, or swipe on the 3D view for a direction in space.",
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
    PATH(
        "Path", "A light travels along a path you draw on the map, with a colour and a speed at each of its points.",
        usesDirection = false, usesOrigin = false, usesColor = false, sizeLabel = "Head",
        defaults = EffectParams(size = 0.25f, speed = 0.5f, tail = 0.4f, width = 0.5f),
    ),
    RISE(
        "Rise", "Bands of light rise through the room along gravity (or sink).",
        usesDirection = false, usesOrigin = false, usesColor = false, sizeLabel = "Band",
        defaults = EffectParams(size = 0.35f, palette = EffectPalette.WARM, direction3D = Direction3D.UP),
        needs3D = true, directions3D = listOf(Direction3D.UP to "Up", Direction3D.DOWN to "Down"),
    ),
    SPHERE(
        "Sphere", "Shells of light expand through space from a point. Tap an LED in the 3D view to move the centre.",
        usesDirection = false, usesOrigin = false, usesColor = false, sizeLabel = "Shell width",
        defaults = EffectParams(size = 0.35f, palette = EffectPalette.NEON),
        needs3D = true, usesOrigin3D = true,
    ),
    SPIN(
        "Spin", "A lighthouse beam turns around a vertical axis. Tap an LED in the 3D view to move the axis.",
        usesDirection = false, usesOrigin = false, usesColor = false, sizeLabel = "Beam",
        defaults = EffectParams(size = 0.3f, palette = EffectPalette.RAINBOW, direction3D = Direction3D.DOWN),
        needs3D = true, usesOrigin3D = true,
        directions3D = listOf(Direction3D.DOWN to "Clockwise", Direction3D.UP to "Counter-clockwise"),
    ),
    RAIN(
        "Rain", "Drops fall down through the room at their real height.",
        usesDirection = false, usesOrigin = false, usesColor = false, sizeLabel = "Drop spread",
        defaults = EffectParams(size = 0.4f, palette = EffectPalette.OCEAN),
        needs3D = true,
    ),
    FIRE(
        "Fire", "Flames rise from the lowest LEDs; size sets how high they reach.",
        usesDirection = false, usesOrigin = false, usesColor = false, sizeLabel = "Flame height",
        defaults = EffectParams(size = 0.55f, palette = EffectPalette.FIRE, speed = 0.55f),
        needs3D = true,
    ),
    PLASMA3D(
        "Nebula", "3D noise drifting through the room: like Plasma, but in space.",
        usesDirection = false, usesOrigin = false, usesColor = false, sizeLabel = "Blob size",
        defaults = EffectParams(size = 0.5f, speed = 0.4f, palette = EffectPalette.NEON),
        needs3D = true,
    ),
    WAVE(
        "Wave", "A wave travels through the room in one direction.",
        usesDirection = false, usesOrigin = false, usesColor = false, sizeLabel = "Wavelength",
        defaults = EffectParams(size = 0.4f, palette = EffectPalette.OCEAN, direction3D = Direction3D.RIGHT),
        needs3D = true,
        directions3D = listOf(
            Direction3D.RIGHT to "Right", Direction3D.LEFT to "Left", Direction3D.UP to "Up",
            Direction3D.DOWN to "Down", Direction3D.FRONT to "To front", Direction3D.BACK to "To back",
        ),
    ),
    ;

    fun create(): Effect = when (this) {
        SWEEP -> SweepEffect()
        RIPPLE -> RippleEffect()
        RAINBOW -> RainbowEffect()
        PULSE -> PulseEffect()
        PLASMA -> PlasmaEffect()
        CHASE -> ChaseEffect()
        PATH -> PathEffect()
        RISE -> RiseEffect()
        SPHERE -> SphereEffect()
        SPIN -> SpinEffect()
        RAIN -> RainEffect()
        FIRE -> FireEffect()
        PLASMA3D -> Plasma3DEffect()
        WAVE -> WaveEffect()
    }
}
