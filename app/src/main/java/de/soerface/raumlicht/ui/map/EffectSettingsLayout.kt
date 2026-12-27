package de.soerface.raumlicht.ui.map

import de.soerface.raumlicht.effects.Direction3D
import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.EffectParams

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
    /** Flat / Up / Down … chips (a direction in the room). */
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
    val motion: Boolean get() = speed || alongStrip || directionsInRoom || directionInSpace || directionSlider || kindDirections || centre
}

/**
 * The controls for [kind] with [p]. [coreAbove]: Speed and Size are the main sliders above the
 * settings and are not repeated. [music]: the room offers music reaction.
 */
internal fun settingsControls(kind: EffectKind, p: EffectParams, has3D: Boolean, coreAbove: Boolean, music: Boolean): SettingsControls {
    val directional = kind.usesDirection && !(kind == EffectKind.SPECTRUM && p.alongStrip)
    val inSpace = directional && has3D && p.inSpace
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
        directionsInRoom = kind.usesDirection && has3D,
        directionInSpace = inSpace && Direction3D.entries.none { p.dir3X == it.dx && p.dir3Y == it.dy && p.dir3Z == it.dz },
        directionSlider = directional && !inSpace,
        kindDirections = kind.directions3D.isNotEmpty(),
        centre = kind.usesOrigin3D && has3D,
        music = music,
    )
}

/** Notes on how an effect is used, for its info popup (they used to stand between the settings). */
internal enum class EffectTip { MORE_WITH_3D, DIRECTION_FLAT, DIRECTION_FLAT_3D, DIRECTION_IN_SPACE, CENTRE, AXIS, SPECTRUM_BARS, MUSIC_SPECTRUM, MUSIC_SYNC }

/** The notes that apply to [kind] with [p], in the order they are shown. */
internal fun effectTips(kind: EffectKind, p: EffectParams, has3D: Boolean, musicOn: Boolean, roomHas3D: Boolean = has3D): List<EffectTip> = buildList {
    val directional = kind.usesDirection && !(kind == EffectKind.SPECTRUM && p.alongStrip)
    if (directional && has3D && p.inSpace) add(EffectTip.DIRECTION_IN_SPACE)
    else if (directional) add(if (has3D) EffectTip.DIRECTION_FLAT_3D else EffectTip.DIRECTION_FLAT)
    if (kind.usesOrigin3D && has3D) add(if (kind == EffectKind.SPIN) EffectTip.AXIS else EffectTip.CENTRE)
    if (kind == EffectKind.SPECTRUM && p.bars) add(EffectTip.SPECTRUM_BARS)
    if (kind == EffectKind.SPECTRUM && musicOn) add(EffectTip.MUSIC_SPECTRUM)
    if (musicOn) add(EffectTip.MUSIC_SYNC)
    if (!roomHas3D) add(EffectTip.MORE_WITH_3D)
}
