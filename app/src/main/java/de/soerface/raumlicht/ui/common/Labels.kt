package de.soerface.raumlicht.ui.common

import androidx.annotation.StringRes
import de.soerface.raumlicht.R
import de.soerface.raumlicht.effects.Direction3D
import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.EffectPalette
import de.soerface.raumlicht.effects.MusicReaction
import de.soerface.raumlicht.effects.PathMode
import de.soerface.raumlicht.map.PaintTool
import de.soerface.raumlicht.ui.BrushMode3D
import de.soerface.raumlicht.ui.test.TestPattern

/*
 * The translated names of the app's enums. The enums keep their English `label` for logs and
 * tests; the UI shows these.
 */

@StringRes
fun EffectKind.labelRes(): Int = when (this) {
    EffectKind.SWEEP -> R.string.fx_sweep
    EffectKind.RIPPLE -> R.string.fx_ripple
    EffectKind.RAINBOW -> R.string.fx_rainbow
    EffectKind.PULSE -> R.string.fx_breathe
    EffectKind.PLASMA -> R.string.fx_plasma
    EffectKind.CHASE -> R.string.fx_chase
    EffectKind.PATH -> R.string.fx_path
    EffectKind.SPIN -> R.string.fx_spin
    EffectKind.RAIN -> R.string.fx_rain
    EffectKind.FIRE -> R.string.fx_fire
    EffectKind.SPECTRUM -> R.string.fx_spectrum
}

/** One line: what the effect does. */
@StringRes
fun EffectKind.shortRes(): Int = when (this) {
    EffectKind.SWEEP -> R.string.fx_sweep_short
    EffectKind.RIPPLE -> R.string.fx_ripple_short
    EffectKind.RAINBOW -> R.string.fx_rainbow_short
    EffectKind.PULSE -> R.string.fx_breathe_short
    EffectKind.PLASMA -> R.string.fx_plasma_short
    EffectKind.CHASE -> R.string.fx_chase_short
    EffectKind.PATH -> R.string.fx_path_short
    EffectKind.SPIN -> R.string.fx_spin_short
    EffectKind.RAIN -> R.string.fx_rain_short
    EffectKind.FIRE -> R.string.fx_fire_short
    EffectKind.SPECTRUM -> R.string.fx_spectrum_short
}

/** The longer explanation (in the effect settings). */
@StringRes
fun EffectKind.descRes(): Int = when (this) {
    EffectKind.SWEEP -> R.string.fx_sweep_desc
    EffectKind.RIPPLE -> R.string.fx_ripple_desc
    EffectKind.RAINBOW -> R.string.fx_rainbow_desc
    EffectKind.PULSE -> R.string.fx_breathe_desc
    EffectKind.PLASMA -> R.string.fx_plasma_desc
    EffectKind.CHASE -> R.string.fx_chase_desc
    EffectKind.PATH -> R.string.fx_path_desc
    EffectKind.SPIN -> R.string.fx_spin_desc
    EffectKind.RAIN -> R.string.fx_rain_desc
    EffectKind.FIRE -> R.string.fx_fire_desc
    EffectKind.SPECTRUM -> R.string.fx_spectrum_desc
}

/** What the effect's size slider means. */
@StringRes
fun EffectKind.sizeRes(): Int = when (this) {
    EffectKind.SWEEP -> R.string.fx_size_width
    EffectKind.RIPPLE -> R.string.fx_size_ring_width
    EffectKind.RAINBOW -> R.string.fx_size_scale
    EffectKind.PULSE -> R.string.fx_size_softness
    EffectKind.PLASMA -> R.string.fx_size_blob
    EffectKind.CHASE -> R.string.fx_size_tail
    EffectKind.PATH -> R.string.fx_size_head
    EffectKind.SPIN -> R.string.fx_size_beam
    EffectKind.RAIN -> R.string.fx_size_drops
    EffectKind.FIRE -> R.string.fx_size_flames
    EffectKind.SPECTRUM -> R.string.fx_size_smoothing
}

/** Labels of an effect's 3D direction choices (Spin: the turning sense). */
@StringRes
fun EffectKind.direction3DRes(d: Direction3D): Int = when {
    this == EffectKind.SPIN && d == Direction3D.DOWN -> R.string.fx_spin_clockwise
    this == EffectKind.SPIN -> R.string.fx_spin_counter
    else -> d.labelRes()
}

@StringRes
fun Direction3D.labelRes(): Int = when (this) {
    Direction3D.RIGHT -> R.string.dir_right
    Direction3D.LEFT -> R.string.dir_left
    Direction3D.UP -> R.string.dir_up
    Direction3D.DOWN -> R.string.dir_down
    Direction3D.FRONT -> R.string.dir_front
    Direction3D.BACK -> R.string.dir_back
}

@StringRes
fun TestPattern.labelRes(): Int = when (this) {
    TestPattern.OFF -> R.string.pattern_off
    TestPattern.WHITE -> R.string.pattern_white
    TestPattern.RAINBOW -> R.string.pattern_rainbow
    TestPattern.CHASE -> R.string.pattern_chase
}

@StringRes
fun PaintTool.labelRes(): Int = when (this) {
    PaintTool.BRUSH -> R.string.tool_brush
    PaintTool.TAP -> R.string.tool_tap
    PaintTool.LIGHT -> R.string.tool_light
}

@StringRes
fun BrushMode3D.labelRes(): Int = when (this) {
    BrushMode3D.VISIBLE -> R.string.reach_visible
    BrushMode3D.THROUGH -> R.string.reach_through
}

@StringRes
fun PathMode.labelRes(): Int = when (this) {
    PathMode.LOOP -> R.string.path_loop
    PathMode.PING_PONG -> R.string.path_ping_pong
    PathMode.ONCE -> R.string.path_once
}

@StringRes
fun EffectPalette.labelRes(): Int = when (this) {
    EffectPalette.RAINBOW -> R.string.palette_rainbow
    EffectPalette.WARM -> R.string.palette_warm
    EffectPalette.OCEAN -> R.string.palette_ocean
    EffectPalette.FIRE -> R.string.palette_fire
    EffectPalette.NEON -> R.string.palette_neon
}

@StringRes
fun MusicReaction.labelRes(): Int = when (this) {
    MusicReaction.BEAT -> R.string.react_beat
    MusicReaction.TEMPO -> R.string.react_tempo
    MusicReaction.BASS_BRIGHTNESS -> R.string.react_bass_light
    MusicReaction.BASS_SIZE -> R.string.react_bass_size
    MusicReaction.LEVEL_BRIGHTNESS -> R.string.react_level_light
    MusicReaction.LEVEL_SIZE -> R.string.react_level_size
    MusicReaction.SPARKLE -> R.string.react_sparkle
    MusicReaction.PALETTE -> R.string.react_palette
}

@StringRes
fun MusicReaction.helpRes(): Int = when (this) {
    MusicReaction.BEAT -> R.string.react_beat_help
    MusicReaction.TEMPO -> R.string.react_tempo_help
    MusicReaction.BASS_BRIGHTNESS -> R.string.react_bass_light_help
    MusicReaction.BASS_SIZE -> R.string.react_bass_size_help
    MusicReaction.LEVEL_BRIGHTNESS -> R.string.react_level_light_help
    MusicReaction.LEVEL_SIZE -> R.string.react_level_size_help
    MusicReaction.SPARKLE -> R.string.react_sparkle_help
    MusicReaction.PALETTE -> R.string.react_palette_help
}

/** What a reaction's [amount] means, for its slider ("every 2 beats", "70 %"). */
@androidx.compose.runtime.Composable
fun de.soerface.raumlicht.effects.MusicReaction.describeText(amount: Float): String {
    val m = de.soerface.raumlicht.effects.Modulations
    return when (this) {
        de.soerface.raumlicht.effects.MusicReaction.BEAT -> when (m.beatDivision(amount)) {
            1 -> androidx.compose.ui.res.stringResource(R.string.rate_every_beat)
            2 -> androidx.compose.ui.res.stringResource(R.string.rate_every_2_beats)
            else -> androidx.compose.ui.res.stringResource(R.string.rate_every_bar)
        }
        de.soerface.raumlicht.effects.MusicReaction.TEMPO -> when (m.tempoBeats(amount)) {
            4.0 -> androidx.compose.ui.res.stringResource(R.string.rate_round_per_bar)
            2.0 -> androidx.compose.ui.res.stringResource(R.string.rate_per_2_beats)
            1.0 -> androidx.compose.ui.res.stringResource(R.string.rate_per_beat)
            0.5 -> androidx.compose.ui.res.stringResource(R.string.rate_2_per_beat)
            else -> androidx.compose.ui.res.stringResource(R.string.rate_4_per_beat)
        }
        de.soerface.raumlicht.effects.MusicReaction.PALETTE -> when (m.paletteBars(amount)) {
            1 -> androidx.compose.ui.res.stringResource(R.string.rate_every_bar)
            2 -> androidx.compose.ui.res.stringResource(R.string.rate_every_2_bars)
            else -> androidx.compose.ui.res.stringResource(R.string.rate_every_4_bars)
        }
        else -> describe(amount)
    }
}
