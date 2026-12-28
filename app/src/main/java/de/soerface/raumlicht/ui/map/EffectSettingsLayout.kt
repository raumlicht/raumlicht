package de.soerface.raumlicht.ui.map

import de.soerface.raumlicht.effects.Direction3D
import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.EffectParams
import de.soerface.raumlicht.effects.mapDegrees
import de.soerface.raumlicht.effects.roomDirection
import kotlin.math.abs

/**
 * Which controls the inline effect settings show for an effect, and so which sections (Look,
 * Motion, Music) have anything in them: a section without controls is left out, header and all.
 * Pure, so that the Effects tab and its tests agree.
 */
internal data class SettingsControls(
    // Look
    val color: Boolean,
    val palette: Boolean,
    val size: Boolean,
    val waves: Boolean,
    val trail: Boolean,
    val spectrumMode: Boolean,
    val brightness: Boolean,
    // Motion
    val speed: Boolean,
    val alongStrip: Boolean,
    /** 2D: Right / Left / Up / Down chips (a direction on the map). */
    val directionsOnMap: Boolean,
    /** 3D: the same and To front / To back (a direction in the room). */
    val directionsInRoom: Boolean,
    /** The direction in space, as text: only when it is none of the chips (swiped on the 3D view). */
    val directionInSpace: Boolean,
    val directionSlider: Boolean,
    /** The effect's own 3D directions (e.g. Rain falls down or up). */
    val kindDirections: Boolean,
    /** Centre or axis: "Room centre". */
    val centre: Boolean,
    // Music
    val music: Boolean,
) {
    val look: Boolean get() = color || palette || size || waves || trail || spectrumMode || brightness
    val motion: Boolean get() = speed || alongStrip || directionsOnMap || directionsInRoom || directionInSpace || directionSlider || kindDirections || centre
}

/**
 * The controls for [kind] with [p]. [coreAbove]: Speed and Size are the main sliders above the
 * settings and are not repeated. [music]: the room offers music reaction.
 */
internal fun settingsControls(kind: EffectKind, p: EffectParams, has3D: Boolean, coreAbove: Boolean, music: Boolean): SettingsControls {
    val directional = kind.usesDirection && !(kind == EffectKind.SPECTRUM && p.alongStrip)
    return SettingsControls(
        color = kind.usesColor,
        palette = (!kind.usesColor || kind.colorOrPalette) && kind != EffectKind.PATH,
        size = !coreAbove,
        waves = kind == EffectKind.SWEEP,
        trail = kind == EffectKind.SWEEP && p.waves <= 1f,
        spectrumMode = kind == EffectKind.SPECTRUM,
        brightness = true,
        speed = !coreAbove,
        alongStrip = kind == EffectKind.SPECTRUM,
        directionsOnMap = directional && !has3D,
        directionsInRoom = kind.usesDirection && has3D,
        directionInSpace = directional && has3D && Direction3D.entries.none { it.isRoomDirectionOf(p) },
        directionSlider = directional && !has3D,
        kindDirections = kind.directions3D.isNotEmpty(),
        centre = if (has3D) kind.usesOrigin3D else kind.usesOrigin,
        music = music,
    )
}

/** The directions on the 2D map, with their angles (degrees, 0 = right, 90 = up). */
internal val MAP_DIRECTIONS = listOf(Direction3D.RIGHT to 0f, Direction3D.LEFT to 180f, Direction3D.UP to 90f, Direction3D.DOWN to 270f)

/** Whether [p] runs this way on the 2D map, for the angle [deg] of a chip. */
internal fun isMapDirection(p: EffectParams, deg: Float): Boolean = abs((p.mapDegrees() - deg + 540f) % 360f - 180f) < 0.5f

/** Whether [p] runs this way in the 3D view (also a flat direction of an older scene that is the same one). */
internal fun Direction3D.isRoomDirectionOf(p: EffectParams): Boolean =
    p.roomDirection().let { (x, y, z) -> abs(x - dx) < 0.01f && abs(y - dy) < 0.01f && abs(z - dz) < 0.01f }

/** Notes on how an effect is used, for its info popup (they used to stand between the settings). */
internal enum class EffectTip { MORE_WITH_3D, DIRECTION_FLAT, DIRECTION_IN_SPACE, CENTRE, AXIS, SPECTRUM_BARS, MUSIC_SPECTRUM, MUSIC_SYNC }

/** The notes that apply to [kind] with [p], in the order they are shown. */
internal fun effectTips(kind: EffectKind, p: EffectParams, has3D: Boolean, musicOn: Boolean, roomHas3D: Boolean = has3D): List<EffectTip> = buildList {
    val directional = kind.usesDirection && !(kind == EffectKind.SPECTRUM && p.alongStrip)
    if (directional) add(if (has3D) EffectTip.DIRECTION_IN_SPACE else EffectTip.DIRECTION_FLAT)
    if (if (has3D) kind.usesOrigin3D else kind.usesOrigin) add(if (kind == EffectKind.SPIN) EffectTip.AXIS else EffectTip.CENTRE)
    if (kind == EffectKind.SPECTRUM && p.bars) add(EffectTip.SPECTRUM_BARS)
    if (kind == EffectKind.SPECTRUM && musicOn) add(EffectTip.MUSIC_SPECTRUM)
    if (musicOn) add(EffectTip.MUSIC_SYNC)
    if (!roomHas3D) add(EffectTip.MORE_WITH_3D)
}
