package de.soerface.raumlicht.effects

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
    val color: Int = LedColors.DEFAULT,
    val palette: EffectPalette = EffectPalette.RAINBOW,
    /** A palette of the user's own (a copy of it), used instead of [palette] when set (see [paletteAt]). */
    val custom: CustomPalette? = null,
    /** Origin of the radial effects, in effect space (see [EffectSpace]). */
    val originX: Float = 0.5f,
    val originY: Float = 0.5f,
    /** Direction of Spin: [Direction3D.DOWN] clockwise seen from above (in 2D: on the map), else counter-clockwise. */
    val direction3D: Direction3D = Direction3D.UP,
    /** Origin in 3D (Ripple's and Breathe's centre, Spin's axis), in normalized 3D effect space (see [EffectSpace]); used with a 3D map. */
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
    /**
     * Sweep: how many bands are in the room at once. 1 (or less): a single band crosses the
     * shape, then the next one starts; more: a wave train with a wavelength of 1/[waves] effect
     * units (so about this many crests along the longer side), moving at [SweepEffect.TRAIN_SPEED].
     */
    val waves: Float = 1f,
    /** Sweep: true = one colour ([color]); false = the [palette] (one colour per band, or along the train). */
    val solid: Boolean = true,
    /** Sweep with a single band: the glow it leaves behind, 0 (none) .. 1 (four band widths long). */
    val trail: Float = 0f,
    /**
     * Reactions to the music (see [Modulation]): each moves one thing per frame from a live input.
     * Used only once [reactionsSet]; before, the kind's defaults ([EffectKind.musicDefaults]).
     */
    val modulations: List<Modulation> = emptyList(),
    /** The user picked the reactions ([modulations], maybe none); false: the kind's defaults. */
    val reactionsSet: Boolean = false,
    /** Spectrum: bands along the wiring order instead of a direction. */
    val alongStrip: Boolean = false,
    /** Spectrum: bars (each band's level is a height, measured up) instead of brightness. */
    val bars: Boolean = false,
    /**
     * The 2D map's own direction, degrees like [angle]; null (never set there): the direction in
     * space as seen from the front ([spaceOnMap]), else [angle]. Setting the direction in one
     * view leaves the other's alone, see [withMapAngle] and [withRoomDirection].
     */
    val mapAngle: Float? = null,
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
    /** Uses an origin: on the 2D map ([EffectParams.originX]) and, with a 3D map, in space ([EffectParams.origin3X]). */
    val usesOrigin: Boolean,
    /** True: one colour ([EffectParams.color]); false: a palette. */
    val usesColor: Boolean,
    val sizeLabel: String,
    val defaults: EffectParams,
    /** The 3D directions to choose from, with their labels (empty: none). */
    val directions3D: List<Pair<Direction3D, String>> = emptyList(),
    /** Uses the 3D origin (tap an LED in the 3D view to move it). */
    val usesOrigin3D: Boolean = false,
    /** Offers both: one colour or a palette ([EffectParams.solid]). */
    val colorOrPalette: Boolean = false,
    /** How it follows beats (the "Beat" reaction is offered unless [BeatMode.NONE]). */
    val beatMode: BeatMode = BeatMode.NONE,
    /** Its reactions to the music until the user picks others. */
    val musicDefaults: List<Modulation> = emptyList(),
) {
    SWEEP(
        "Sweep", "Bands of light move across the shape: one at a time or a whole train of waves. Drag on the map to set the direction, or swipe on the 3D view (or pick Up, Down …): then planes sweep through the room.",
        usesDirection = true, usesOrigin = false, usesColor = true, sizeLabel = "Width",
        defaults = EffectParams(angle = 0f, size = 0.4f, palette = EffectPalette.OCEAN),
        colorOrPalette = true,
        beatMode = BeatMode.TRIGGER,
        musicDefaults = listOf(MusicReaction.BEAT.of(0.5f), MusicReaction.BASS_BRIGHTNESS.of(0.4f)),
    ),
    RIPPLE(
        "Ripple", "Rings spread from a point, spherical shells through the room with a 3D map. Tap to move the centre and fire one there.",
        usesDirection = false, usesOrigin = true, usesColor = false, sizeLabel = "Ring width",
        defaults = EffectParams(size = 0.35f, palette = EffectPalette.OCEAN),
        usesOrigin3D = true,
        beatMode = BeatMode.TRIGGER,
        musicDefaults = listOf(MusicReaction.BEAT.of(1f), MusicReaction.BASS_SIZE.of(0.3f)),
    ),
    RAINBOW(
        "Rainbow", "Colours flow across the shape along a direction. Drag on the map to turn it, or swipe on the 3D view for a direction in space.",
        usesDirection = true, usesOrigin = false, usesColor = false, sizeLabel = "Scale",
        defaults = EffectParams(angle = 0f, size = 0.3f, palette = EffectPalette.RAINBOW),
        beatMode = BeatMode.STEP,
        musicDefaults = listOf(MusicReaction.TEMPO.of(0.1f), MusicReaction.BASS_BRIGHTNESS.of(0.5f)),
    ),
    PULSE(
        "Breathe", "Light breathes out from a centre and back (a ball in the room with a 3D map). Tap to move the centre.",
        usesDirection = false, usesOrigin = true, usesColor = false, sizeLabel = "Softness",
        defaults = EffectParams(size = 0.5f, palette = EffectPalette.WARM),
        usesOrigin3D = true,
        musicDefaults = listOf(MusicReaction.TEMPO.of(0.3f), MusicReaction.BASS_BRIGHTNESS.of(0.6f)),
    ),
    PLASMA(
        "Plasma", "Smooth noise flowing over the shape, through the room with a 3D map.",
        usesDirection = false, usesOrigin = false, usesColor = false, sizeLabel = "Blob size",
        defaults = EffectParams(size = 0.5f, speed = 0.4f, palette = EffectPalette.OCEAN),
        musicDefaults = listOf(MusicReaction.TEMPO.of(0.5f), MusicReaction.LEVEL_BRIGHTNESS.of(0.5f), MusicReaction.SPARKLE.of(0.4f)),
    ),
    CHASE(
        "Chase", "Classic: a light runs along the wiring order, ignoring the shape (for comparison).",
        usesDirection = false, usesOrigin = false, usesColor = true, sizeLabel = "Tail",
        defaults = EffectParams(size = 0.3f, ),
        beatMode = BeatMode.STEP,
        musicDefaults = listOf(MusicReaction.BEAT.of(1f), MusicReaction.BASS_BRIGHTNESS.of(0.4f)),
    ),
    PATH(
        "Path", "A light travels along a path you draw on the map, with a colour and a speed at each of its points.",
        usesDirection = false, usesOrigin = false, usesColor = false, sizeLabel = "Head",
        defaults = EffectParams(size = 0.25f, speed = 0.5f, tail = 0.4f, width = 0.5f),
        beatMode = BeatMode.TRIGGER,
        musicDefaults = listOf(MusicReaction.BEAT.of(0f), MusicReaction.LEVEL_BRIGHTNESS.of(0.3f)),
    ),
    SPIN(
        "Spin", "A lighthouse beam turns around an axis: a vertical one in the room in 3D, in the plane of the map in 2D. Tap an LED to move the axis.",
        usesDirection = false, usesOrigin = true, usesColor = false, sizeLabel = "Beam",
        defaults = EffectParams(size = 0.3f, palette = EffectPalette.RAINBOW, direction3D = Direction3D.DOWN),
        usesOrigin3D = true,
        directions3D = listOf(Direction3D.DOWN to "Clockwise", Direction3D.UP to "Counter-clockwise"),
        beatMode = BeatMode.STEP,
        musicDefaults = listOf(MusicReaction.BEAT.of(1f), MusicReaction.TEMPO.of(0.1f)),
    ),
    RAIN(
        "Rain", "Drops fall down through the room at their real height (in 2D: down the map).",
        usesDirection = false, usesOrigin = false, usesColor = false, sizeLabel = "Drop spread",
        defaults = EffectParams(size = 0.4f, palette = EffectPalette.OCEAN),
        musicDefaults = listOf(MusicReaction.TEMPO.of(0.5f), MusicReaction.BASS_BRIGHTNESS.of(0.4f), MusicReaction.SPARKLE.of(0.3f)),
    ),
    FIRE(
        "Fire", "Flames rise from the lowest LEDs (in 2D: up the map); size sets how high they reach.",
        usesDirection = false, usesOrigin = false, usesColor = false, sizeLabel = "Flame height",
        defaults = EffectParams(size = 0.55f, palette = EffectPalette.FIRE, speed = 0.55f),
        musicDefaults = listOf(MusicReaction.LEVEL_SIZE.of(0.6f), MusicReaction.BASS_BRIGHTNESS.of(0.4f)),
    ),
    SPECTRUM(
        "Spectrum", "The music's frequencies along a direction: bass at one end, highs at the other, each as bright as it is loud (needs \"React to music\"). With a 3D map: bass at the bottom by default.",
        usesDirection = true, usesOrigin = false, usesColor = false, sizeLabel = "Smoothing",
        defaults = EffectParams(angle = 90f, size = 0.3f, palette = EffectPalette.RAINBOW, inSpace = true, dir3X = 0f, dir3Y = 1f, dir3Z = 0f),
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
        SPIN -> SpinEffect()
        RAIN -> RainEffect()
        FIRE -> FireEffect()
        SPECTRUM -> SpectrumEffect()
    }

    companion object {
        /** The kind of [effect] (null for effects made elsewhere, e.g. in tests). */
        fun of(effect: Effect): EffectKind? = when (effect) {
            is SweepEffect -> SWEEP
            is RippleEffect -> RIPPLE
            is RainbowEffect -> RAINBOW
            is PulseEffect -> PULSE
            is PlasmaEffect -> PLASMA
            is ChaseEffect -> CHASE
            is PathEffect -> PATH
            is SpinEffect -> SPIN
            is RainEffect -> RAIN
            is FireEffect -> FIRE
            is SpectrumEffect -> SPECTRUM
            else -> null
        }

        /** The kind saved as [name] (also the old, merged ones: see [EffectMigration]), or null. */
        fun fromSaved(name: String?): EffectKind? =
            entries.firstOrNull { it.name == name } ?: EffectMigration.MERGED[name]
    }
}
