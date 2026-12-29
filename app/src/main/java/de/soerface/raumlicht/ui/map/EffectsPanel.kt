package de.soerface.raumlicht.ui.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.ui.res.stringResource
import de.soerface.raumlicht.R
import de.soerface.raumlicht.ui.common.descRes
import de.soerface.raumlicht.ui.common.direction3DRes
import de.soerface.raumlicht.ui.common.labelRes
import de.soerface.raumlicht.ui.common.sizeRes
import de.soerface.raumlicht.ui.theme.RlIcons
import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.EffectPalette
import de.soerface.raumlicht.effects.EffectParams
import de.soerface.raumlicht.effects.mapDegrees
import de.soerface.raumlicht.effects.roomDirection
import de.soerface.raumlicht.effects.withMapAngle
import de.soerface.raumlicht.effects.withRoomDirection
import de.soerface.raumlicht.effects.paletteAt
import de.soerface.raumlicht.effects.mapDirX
import de.soerface.raumlicht.effects.mapDirY
import de.soerface.raumlicht.effects.spaceOnMap
import de.soerface.raumlicht.effects.EffectSpace
import de.soerface.raumlicht.effects.Direction3D
import de.soerface.raumlicht.effects.SweepEffect
import de.soerface.raumlicht.map.Viewport
import de.soerface.raumlicht.ui.EffectsUiState
import de.soerface.raumlicht.ui.theme.Amber
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Effects under the pinned map, all in one scrolling column: what plays (playlist), the effect
 * carousel, the effect's name (a tap shows its description and tips) with Reset, its two main
 * sliders (Path: its path tools), all of the effect's settings (Look, Motion, Music) inline, so
 * every change shows on the map above at once, and "Save as scene" at the end.
 *
 * The column is the only vertical scroller here (no nested scrolling, no bottom sheet): a fling
 * ends in the column and never hands velocity to a sheet (see [EffectSettings]).
 */
@Composable
fun EffectsQuickPanel(
    effects: EffectsUiState,
    brightness: Float,
    onEffect: (EffectKind) -> Unit,
    onParams: ((EffectParams) -> EffectParams) -> Unit,
    onReset: () -> Unit,
    onBrightness: (Float) -> Unit,
    /** The effects run in 3D (the room has a 3D map and the view is 3D). */
    has3D: Boolean = false,
    /** The room has a 3D map (in either view). */
    roomHas3D: Boolean = has3D,
    onCentre: () -> Unit = {},
    paths: de.soerface.raumlicht.ui.PathUiState? = null,
    pathActions: PathActions? = null,
    presets: de.soerface.raumlicht.ui.PresetsUiState? = null,
    presetActions: PresetActions? = null,
    music: de.soerface.raumlicht.ui.MusicUiState? = null,
    musicActions: MusicActions? = null,
    colors: de.soerface.raumlicht.effects.SavedColors = de.soerface.raumlicht.effects.SavedColors(),
    colorActions: ColorActions? = null,
    onScenes: () -> Unit = {},
    /** "Save on WLED", null: not offered here. */
    onSaveOnWled: (() -> Unit)? = null,
    /** Why it is not possible with this WLED (then the button is off). */
    saveOnWledProblem: de.soerface.raumlicht.export.GifProblem? = null,
    modifier: Modifier = Modifier,
) {
    val kind = effects.kind
    val p = effects.current
    var saving by remember { mutableStateOf(false) }
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (presets != null && presetActions != null && presets.playing) PlayingRow(presets, presetActions)
        val kinds = EffectKind.entries
        val listState = rememberLazyListState(initialFirstVisibleItemIndex = kinds.indexOf(kind).coerceAtLeast(0))
        LazyRow(state = listState, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            items(kinds) { k ->
                EffectCard(k, effects.params[k] ?: k.defaults, selected = k == kind, onClick = { onEffect(k) }, modifier = Modifier.width(96.dp))
            }
        }
        EffectHeader(kind, p, has3D = has3D, roomHas3D = roomHas3D, musicOn = music?.on == true, onReset = onReset)
        if (kind == EffectKind.PATH && paths != null && pathActions != null) {
            PathPanel(paths, p, pathActions, onParams, colors.recent, colorActions) { c -> colorActions?.picked(c) }
        } else {
            LabeledSlider(stringResource(R.string.fx_speed), p.speed, { v -> onParams { it.copy(speed = v) } }, 0f..1f, "%.2g×".format(p.speedFactor))
            LabeledSlider(
                stringResource(kind.sizeRes()), p.size, { v -> onParams { it.copy(size = v) } }, 0f..1f,
                "${(p.size * 100).roundToInt()} %",
            )
        }
        EffectSettings(
            effects = effects, brightness = brightness, onParams = onParams, onBrightness = onBrightness,
            has3D = has3D, onCentre = onCentre, music = music, musicActions = musicActions, colors = colors, colorActions = colorActions,
            coreAbove = coreSlidersShown(kind, paths != null && pathActions != null),
        )
        if (presetActions != null) {
            FilledTonalButton(onClick = { saving = true }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Icon(RlIcons.Bookmark, null, Modifier.size(18.dp))
                Text(stringResource(R.string.scene_save), Modifier.padding(start = 8.dp), maxLines = 1)
            }
        }
        if (onSaveOnWled != null) {
            FilledTonalButton(onClick = onSaveOnWled, enabled = saveOnWledProblem == null, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.gif_save), maxLines = 1)
            }
            Text(
                stringResource(saveOnWledProblem?.textRes() ?: R.string.gif_save_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (saving && presetActions != null) {
        PresetNameDialog(
            title = stringResource(R.string.scene_save),
            initial = "",
            placeholder = stringResource(kind.labelRes()),
            onDone = { presetActions.save(it); saving = false },
            onDismiss = { saving = false },
        )
    }
}

/**
 * Whether the panel shows the core sliders (Speed, Size) above the settings, so that the settings
 * leave them out: every effect but Path, whose place there holds its path tools (when it has them).
 */
internal fun coreSlidersShown(kind: EffectKind, pathTools: Boolean): Boolean = !(kind == EffectKind.PATH && pathTools)

/**
 * The effect's name with an info icon (a tap on either shows its description and the tips that
 * apply, which used to stand between the settings) and Reset.
 */
@Composable
private fun EffectHeader(kind: EffectKind, p: EffectParams, has3D: Boolean, roomHas3D: Boolean, musicOn: Boolean, onReset: () -> Unit) {
    var info by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable { info = true }.padding(vertical = 6.dp),
        ) {
            Text(stringResource(kind.labelRes()), style = MaterialTheme.typography.titleMedium, maxLines = 1)
            Icon(
                RlIcons.Info,
                contentDescription = stringResource(R.string.fx_about, stringResource(kind.labelRes())),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 6.dp).size(18.dp),
            )
            if (musicOn) {
                Text(
                    "♪ " + stringResource(R.string.music_on_short),
                    style = MaterialTheme.typography.bodySmall,
                    color = Amber,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 10.dp),
                )
            }
        }
        TextButton(onClick = onReset) { Text(stringResource(R.string.action_reset)) }
    }
    if (info) {
        AlertDialog(
            onDismissRequest = { info = false },
            title = { Text(stringResource(kind.labelRes())) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(kind.descRes()), style = MaterialTheme.typography.bodyMedium)
                    effectTips(kind, p, has3D = has3D, musicOn = musicOn, roomHas3D = roomHas3D).forEach { t ->
                        Text(tipText(t, p), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { info = false }) { Text(stringResource(R.string.action_close)) } },
        )
    }
}

@Composable
private fun tipText(t: EffectTip, p: EffectParams): String = when (t) {
    EffectTip.MORE_WITH_3D -> stringResource(R.string.fx_more_with_3d)
    EffectTip.DIRECTION_FLAT -> stringResource(R.string.fx_direction_flat_help)
    EffectTip.DIRECTION_IN_SPACE -> stringResource(R.string.fx_direction_in_space, p.roomDirection().let { (x, y, z) -> describeDirection(x, y, z) })
    EffectTip.CENTRE -> stringResource(R.string.fx_centre_help)
    EffectTip.AXIS -> stringResource(R.string.fx_axis_help)
    EffectTip.SPECTRUM_BARS -> stringResource(R.string.fx_spectrum_bars_help)
    EffectTip.MUSIC_SPECTRUM -> stringResource(R.string.music_spectrum_help)
    EffectTip.MUSIC_SYNC -> stringResource(R.string.music_sync_help)
}

@Composable
private fun SectionLabel(text: String) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelMedium, color = Amber, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
}

/**
 * The effect's settings, inline under the main sliders: Look, Motion, Music, in this order; the
 * effect's long description first. With [coreAbove], Speed and Size are left out (they are the
 * main sliders right above).
 *
 * They used to be a bottom sheet (ModalBottomSheet, half and full height) with its own scrolling
 * column. A fling that reached the column's top handed its leftover velocity to the sheet, which
 * then moved towards its half-height anchor and snapped back, and the music status line (one or
 * two lines, by beat confidence) changed the sheet's height and so its anchors while it moved:
 * the sheet and the column bounced up and down (issue #7).
 */
@Composable
fun EffectSettings(
    effects: EffectsUiState,
    brightness: Float,
    onParams: ((EffectParams) -> EffectParams) -> Unit,
    onBrightness: (Float) -> Unit,
    has3D: Boolean = false,
    onCentre: () -> Unit = {},
    music: de.soerface.raumlicht.ui.MusicUiState? = null,
    musicActions: MusicActions? = null,
    colors: de.soerface.raumlicht.effects.SavedColors = de.soerface.raumlicht.effects.SavedColors(),
    colorActions: ColorActions? = null,
    coreAbove: Boolean = false,
) {
    val kind = effects.kind
    val p = effects.current
    val c = settingsControls(kind, p, has3D = has3D, coreAbove = coreAbove, music = music != null && musicActions != null)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        if (c.look) SectionLabel(stringResource(R.string.fx_section_look))
        if (c.color) {
            ColorChoice(
                selected = p.color.takeIf { p.solid || !kind.colorOrPalette },
                recent = colors.recent,
                onPick = { c -> onParams { it.copy(color = c, solid = true) } },
                onCustom = { c -> colorActions?.picked(c); onParams { it.copy(color = c, solid = true) } },
                actions = colorActions,
            )
        }
        if (c.palette) {
            PaletteChoice(p, kind, colors, colorActions, onParams)
        }
        if (c.size) LabeledSlider(
            stringResource(kind.sizeRes()), p.size, { v -> onParams { it.copy(size = v) } }, 0f..1f,
            if (kind == EffectKind.PATH) "%.0f cm".format(de.soerface.raumlicht.effects.PathEffect.headRadiusM(p.size) * 100) else "${(p.size * 100).roundToInt()} %",
        )
        if (c.waves) {
            LabeledSlider(
                stringResource(R.string.fx_waves), p.waves, { v -> onParams { it.copy(waves = if (v < 1.15f) 1f else v) } }, 1f..SweepEffect.MAX_WAVES,
                if (p.waves <= 1f) stringResource(R.string.fx_waves_one) else "%.1f".format(p.waves),
            )
        }
        if (c.trail) {
            LabeledSlider(stringResource(R.string.fx_trail), p.trail, { v -> onParams { it.copy(trail = v) } }, 0f..1f, if (p.trail <= 0f) stringResource(R.string.fx_trail_none) else "${(p.trail * 100).roundToInt()} %")
        }
        if (c.spectrumMode) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                FilterChip(selected = !p.bars, onClick = { onParams { it.copy(bars = false) } }, label = { Text(stringResource(R.string.fx_spectrum_brightness)) })
                FilterChip(selected = p.bars, onClick = { onParams { it.copy(bars = true) } }, label = { Text(stringResource(R.string.fx_spectrum_bars)) })
            }
        }
        if (c.brightness) BrightnessRow(brightness, onBrightness)

        if (c.motion) SectionLabel(stringResource(R.string.fx_section_motion))
        if (c.speed) LabeledSlider(stringResource(R.string.fx_speed), p.speed, { v -> onParams { it.copy(speed = v) } }, 0f..1f, "%.2g×".format(p.speedFactor))
        if (c.alongStrip) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                FilterChip(selected = !p.alongStrip, onClick = { onParams { it.copy(alongStrip = false) } }, label = { Text(stringResource(R.string.fx_along_direction)) })
                FilterChip(selected = p.alongStrip, onClick = { onParams { it.copy(alongStrip = true) } }, label = { Text(stringResource(R.string.fx_along_strip)) })
            }
        }
        if (c.directionsOnMap) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            ) {
                MAP_DIRECTIONS.forEach { (d, deg) ->
                    FilterChip(selected = isMapDirection(p, deg), onClick = { onParams { it.withMapAngle(deg) } }, label = { Text(stringResource(d.labelRes())) })
                }
            }
        }
        if (c.directionsInRoom) {
            // directions in the room: the presets (Up = the old Rise) or a swipe on the 3D view
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            ) {
                Direction3D.entries.forEach { d ->
                    val on = d.isRoomDirectionOf(p)
                    FilterChip(
                        selected = on,
                        onClick = { onParams { it.withRoomDirection(d.dx, d.dy, d.dz) } },
                        label = { Text(stringResource(d.labelRes())) },
                    )
                }
            }
        }
        if (c.directionInSpace) {
            // swiped on the 3D view: none of the chips, so say which way
            Text(
                stringResource(R.string.fx_direction_value, p.roomDirection().let { (x, y, z) -> describeDirection(x, y, z) }),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (c.directionSlider) {
            val deg = p.mapDegrees()
            LabeledSlider(stringResource(R.string.fx_direction), deg, { a -> onParams { it.withMapAngle(a) } }, 0f..359f, "${deg.roundToInt()}°")
        }
        if (c.kindDirections) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                kind.directions3D.forEach { (d, _) ->
                    FilterChip(selected = p.direction3D == d, onClick = { onParams { it.copy(direction3D = d) } }, label = { Text(stringResource(kind.direction3DRes(d))) })
                }
            }
        }
        if (c.centre) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(if (kind == EffectKind.SPIN) R.string.fx_axis else R.string.fx_centre),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onCentre) { Text(stringResource(if (has3D) R.string.fx_room_centre else R.string.fx_map_centre)) }
            }
        }

        if (c.music && music != null && musicActions != null) {
            SectionLabel(stringResource(R.string.fx_section_music))
            MusicSection(music, musicActions, kind, p, onParams)
        }
    }
}

/** A room-frame direction in words: its largest components ("right, a bit up"). */
@Composable
internal fun describeDirection(x: Float, y: Float, z: Float): String {
    val parts = listOf(
        kotlin.math.abs(x) to stringResource(if (x >= 0) R.string.dir_w_right else R.string.dir_w_left),
        kotlin.math.abs(y) to stringResource(if (y >= 0) R.string.dir_w_up else R.string.dir_w_down),
        kotlin.math.abs(z) to stringResource(if (z >= 0) R.string.dir_w_front else R.string.dir_w_back),
    ).sortedByDescending { it.first }
    val main = parts[0].second
    val second = parts[1].takeIf { it.first > 0.3f }
    return when {
        second == null -> main
        second.first > 0.6f -> stringResource(R.string.dir_w_and, main, second.second)
        else -> stringResource(R.string.dir_w_a_bit, main, second.second)
    }
}

/** The built-in palettes, the user's own (with "+ Palette" to make one and "Edit" for the selected one). */
@Composable
private fun PaletteChoice(
    p: EffectParams,
    kind: EffectKind,
    colors: de.soerface.raumlicht.effects.SavedColors,
    colorActions: ColorActions?,
    onParams: ((EffectParams) -> EffectParams) -> Unit,
) {
    val usesPalette = !kind.colorOrPalette || !p.solid
    val resources = androidx.compose.ui.platform.LocalResources.current
    var editing by remember { mutableStateOf<de.soerface.raumlicht.effects.CustomPalette?>(null) }
    var isNew by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        EffectPalette.entries.forEach { pal ->
            val on = p.custom == null && p.palette == pal && usesPalette
            PaletteChip(
                pal, selected = on, onClick = { onParams { it.copy(palette = pal, custom = null, solid = false) } }, modifier = Modifier.weight(1f),
                // long press on a built-in palette: a copy of it to edit (the built-in ones stay as they are)
                onLongClick = if (colorActions != null) ({
                    isNew = true
                    editing = de.soerface.raumlicht.effects.CustomPalette(
                        java.util.UUID.randomUUID().toString(),
                        resources.getString(R.string.palette_mine, resources.getString(pal.labelRes())),
                        (0 until 4).map { pal.sample(it / 4f) and 0xFFFFFF },
                    )
                }) else null,
            )
        }
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
    ) {
        colors.palettes.forEach { cp ->
            // the effect keeps a copy: the saved one (maybe edited since) counts as the same by its id
            val on = usesPalette && p.custom?.id == cp.id
            // long press: edit or delete it
            CustomPaletteChip(
                cp, selected = on, onClick = { onParams { it.copy(custom = cp, solid = false) } },
                onLongClick = if (colorActions != null) ({ isNew = false; editing = cp }) else null,
            )
        }
        // a palette from a preset that is no longer in the app's list
        p.custom?.takeIf { c -> colors.palettes.none { it.id == c.id } }?.let { cp ->
            CustomPaletteChip(
                cp, selected = usesPalette, onClick = { onParams { it.copy(custom = cp, solid = false) } },
                onLongClick = if (colorActions != null) ({ isNew = true; editing = cp }) else null,
            )
        }
        if (colorActions != null) {
            TextButton(onClick = {
                isNew = true
                editing = de.soerface.raumlicht.effects.CustomPalette(
                    java.util.UUID.randomUUID().toString(),
                    de.soerface.raumlicht.effects.SavedColors.newName(colors.palettes),
                    p.custom?.stops ?: de.soerface.raumlicht.effects.CustomPalette.NEW_STOPS,
                )
            }) { Text(stringResource(R.string.palette_add)) }
            val cur = p.custom
            if (cur != null && usesPalette) {
                TextButton(onClick = { isNew = colors.palettes.none { it.id == cur.id }; editing = colors.palettes.firstOrNull { it.id == cur.id } ?: cur }) { Text(stringResource(R.string.action_edit)) }
            }
        }
    }
    val e = editing
    if (e != null && colorActions != null) {
        PaletteEditorDialog(
            initial = e,
            isNew = isNew,
            colors = colors,
            actions = colorActions,
            onDismiss = { editing = null },
            onSaved = { saved -> editing = null; onParams { it.copy(custom = saved, solid = false) } },
        )
    }
}

private fun paletteBrush(palette: EffectPalette, cycles: Float = 1f): Brush =
    Brush.horizontalGradient((0..12).map { ledColor(palette.sample(it / 12f * cycles)) })

@Composable
private fun PaletteChip(palette: EffectPalette, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(17.dp))
            .border(2.dp, if (selected) Amber else Color.Transparent, RoundedCornerShape(17.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(3.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(paletteBrush(palette)),
    ) {
        Text(
            stringResource(palette.labelRes()),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            modifier = Modifier
                .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                .padding(horizontal = 4.dp),
            maxLines = 1,
        )
    }
}

@Composable
internal fun EffectCard(kind: EffectKind, params: EffectParams, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.5.dp, if (selected) Amber else MaterialTheme.colorScheme.outlineVariant, shape)
            .clickable(onClick = onClick)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Canvas(Modifier.fillMaxWidth().height(22.dp).clip(RoundedCornerShape(6.dp))) { drawEffectPreview(kind, params) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(kind.labelRes()),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) Amber else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}

/** A small static picture of what the effect looks like. */
internal fun DrawScope.drawEffectPreview(kind: EffectKind, p: EffectParams) {
    drawRect(Color(0xFF0A0A0C))
    val c = ledColor(p.color)
    when (kind) {
        EffectKind.SWEEP -> if (p.waves > 1f) {
            drawRect(Brush.horizontalGradient((0..16).map { k ->
                val ph = k / 16f * minOf(p.waves, 4f)
                val crest = 0.5f + 0.5f * cos(2f * Math.PI.toFloat() * ph)
                (if (p.solid) c else ledColor(p.paletteAt(ph * 0.2f))).copy(alpha = crest * crest)
            }))
        } else {
            val col = if (p.solid) c else ledColor(p.paletteAt(0f))
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent, col.copy(alpha = 0.35f * p.trail), col, Color.Transparent), startX = size.width * 0.05f, endX = size.width * 0.8f))
        }
        EffectKind.RIPPLE -> {
            val center = Offset(size.width * 0.3f, size.height / 2f)
            listOf(0.15f, 0.4f, 0.65f).forEachIndexed { i, r ->
                drawCircle(ledColor(p.paletteAt(i * 0.17f)), radius = size.width * r, center = center, style = Stroke(2.dp.toPx()), alpha = 1f - i * 0.25f)
            }
        }
        EffectKind.RAINBOW -> drawRect(paletteBrush(p.palette, 1.5f))
        EffectKind.PULSE -> drawRect(
            Brush.radialGradient(listOf(ledColor(p.paletteAt(0f)), ledColor(p.paletteAt(0.3f)).copy(alpha = 0.6f), Color.Transparent), radius = size.width * 0.45f),
        )
        EffectKind.PLASMA -> {
            drawRect(paletteBrush(p.palette, 0.85f), alpha = 0.85f)
            drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.4f), Color.Transparent, Color.Black.copy(alpha = 0.4f))))
        }
        EffectKind.CHASE -> {
            val n = 12
            for (i in 0 until n) {
                val k = i - 6
                val a = if (k in 0..4) 1f - k / 5f else 0.12f
                drawCircle(c, radius = 2.5.dp.toPx(), center = Offset(size.width * (n - i - 0.5f) / n, size.height / 2f), alpha = a)
            }
        }
        EffectKind.PATH -> {
            // a wavy path with a comet on it, its colour changing along the way
            val n = 14
            val cols = listOf(0xFF8C10, 0xFF2060, 0x4060FF)
            for (i in 0 until n) {
                val f = i / (n - 1f)
                val x = size.width * (0.06f + 0.88f * f)
                val y = size.height * (0.5f - 0.3f * kotlin.math.sin(f * 2f * Math.PI.toFloat()))
                val k = f * (cols.size - 1)
                val c = de.soerface.raumlicht.effects.OkLab.mix(cols[k.toInt().coerceAtMost(cols.size - 2)], cols[(k.toInt() + 1).coerceAtMost(cols.size - 1)], k - k.toInt().coerceAtMost(cols.size - 2))
                val a = if (f > 0.75f) 0.12f else (f / 0.75f).let { it * it }.coerceAtLeast(0.08f)
                drawCircle(ledColor(c), radius = 2.5.dp.toPx(), center = Offset(x, y), alpha = a)
            }
        }
        EffectKind.SPIN -> {
            val center = Offset(size.width / 2f, size.height * 1.1f)
            val col = ledColor(p.paletteAt(0.1f))
            drawArc(Brush.sweepGradient(listOf(Color.Transparent, col.copy(alpha = 0.5f), col), center = center), 200f, 70f, true, topLeft = Offset(center.x - size.width, center.y - size.width), size = androidx.compose.ui.geometry.Size(size.width * 2, size.width * 2))
        }
        EffectKind.RAIN -> {
            val xs = listOf(0.12f, 0.3f, 0.47f, 0.63f, 0.8f, 0.92f)
            val ys = listOf(0.2f, 0.65f, 0.35f, 0.8f, 0.15f, 0.55f)
            xs.forEachIndexed { i, x ->
                val col = ledColor(p.paletteAt(0.15f + 0.1f * i))
                val y = size.height * ys[i]
                drawLine(Brush.verticalGradient(listOf(Color.Transparent, col), startY = y - 9.dp.toPx(), endY = y), Offset(size.width * x, y - 9.dp.toPx()), Offset(size.width * x, y), 2.dp.toPx(), StrokeCap.Round)
            }
        }
        EffectKind.SPECTRUM -> {
            // bars from bass to highs
            val h = listOf(0.9f, 0.75f, 0.85f, 0.55f, 0.6f, 0.4f, 0.45f, 0.3f, 0.35f, 0.2f)
            val w = size.width / h.size
            h.forEachIndexed { i, v ->
                drawRect(ledColor(p.paletteAt(i / h.size.toFloat() * 0.8f)), topLeft = Offset(i * w + 1.dp.toPx(), size.height * (1f - v)), size = androidx.compose.ui.geometry.Size(w - 2.dp.toPx(), size.height * v))
            }
        }
        EffectKind.FIRE -> {
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, ledColor(p.paletteAt(0.6f)), ledColor(p.paletteAt(0.25f)))))
            drawRect(Brush.horizontalGradient((0..8).map { if (it % 2 == 0) Color.Black.copy(alpha = 0.55f) else Color.Transparent }), size = androidx.compose.ui.geometry.Size(size.width, size.height * 0.55f))
        }
    }
}

/** Effects mode overlay: the direction arrow and/or the origin of the selected effect. */
internal fun DrawScope.drawEffectOverlay(effects: EffectsUiState, space: EffectSpace, v: Viewport) {
    val p = effects.current
    val kind = effects.kind
    if (kind.usesDirection) {
        val cx = v.toScreenX(space.centerX)
        val cy = v.toScreenY(space.centerY)
        // the direction the effect runs along on the map: a direction in space as seen from the
        // front (shorter when it points to or from the viewer), else the angle
        val dx = p.mapDirX()
        val dy = p.mapDirY()
        val f = if (p.spaceOnMap()) kotlin.math.hypot(p.dir3X, p.dir3Y).coerceIn(0.15f, 1f) else 1f
        val len = min(size.width, size.height) * 0.22f * f
        val start = Offset(cx - dx * len, cy - dy * len)
        val end = Offset(cx + dx * len, cy + dy * len)
        val head = 14.dp.toPx()
        val path = Path().apply {
            moveTo(end.x, end.y)
            lineTo(end.x - dx * head - dy * head * 0.6f, end.y - dy * head + dx * head * 0.6f)
            moveTo(end.x, end.y)
            lineTo(end.x - dx * head + dy * head * 0.6f, end.y - dy * head - dx * head * 0.6f)
        }
        val shadow = Color.Black.copy(alpha = 0.5f)
        drawLine(shadow, start, end, 6.dp.toPx(), StrokeCap.Round)
        drawPath(path, shadow, style = Stroke(6.dp.toPx(), cap = StrokeCap.Round))
        drawLine(Amber.copy(alpha = 0.9f), start, end, 2.5.dp.toPx(), StrokeCap.Round)
        drawPath(path, Amber.copy(alpha = 0.9f), style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
    }
    if (kind.usesOrigin) {
        // with a 3D map the origin is in space: shown at the LED nearest to it
        val i = if (space.is3D && kind.usesOrigin3D) space.nearest3D(p.origin3X, p.origin3Y, p.origin3Z) else -1
        val ou = if (i >= 0) space.u[i] else p.originX
        val ov = if (i >= 0) space.v[i] else p.originY
        val c = Offset(v.toScreenX(space.toMapX(ou)), v.toScreenY(space.toMapY(ov)))
        drawCircle(Color.Black.copy(alpha = 0.5f), radius = 13.dp.toPx(), center = c, style = Stroke(5.dp.toPx()))
        drawCircle(Amber.copy(alpha = 0.9f), radius = 13.dp.toPx(), center = c, style = Stroke(2.dp.toPx()))
        drawCircle(Amber, radius = 3.dp.toPx(), center = c)
    }
}
