package de.soerface.raumlicht.ui.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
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
import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.EffectPalette
import de.soerface.raumlicht.effects.EffectParams
import de.soerface.raumlicht.effects.paletteAt
import de.soerface.raumlicht.effects.EffectSpace
import de.soerface.raumlicht.effects.Direction3D
import de.soerface.raumlicht.effects.SweepEffect
import de.soerface.raumlicht.map.Viewport
import de.soerface.raumlicht.ui.EffectsUiState
import de.soerface.raumlicht.ui.theme.Amber
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Effects mode of the map screen: effect cards and the selected effect's parameters. */
@Composable
fun EffectsPanel(
    effects: EffectsUiState,
    brightness: Float,
    onEffect: (EffectKind) -> Unit,
    onParams: ((EffectParams) -> EffectParams) -> Unit,
    onReset: () -> Unit,
    onBrightness: (Float) -> Unit,
    /** The room has a 3D map: the 3D effects are offered. */
    has3D: Boolean = false,
    /** 3D view: the origin of the selected effect can be reset to the room centre. */
    onCentre: () -> Unit = {},
    /** The room's light paths, for the Path effect. */
    paths: de.soerface.raumlicht.ui.PathUiState? = null,
    pathActions: PathActions? = null,
    presets: de.soerface.raumlicht.ui.PresetsUiState? = null,
    presetActions: PresetActions? = null,
    music: de.soerface.raumlicht.ui.MusicUiState? = null,
    musicActions: MusicActions? = null,
    /** The app's custom colours and palettes, and how to change them. */
    colors: de.soerface.raumlicht.effects.SavedColors = de.soerface.raumlicht.effects.SavedColors(),
    colorActions: ColorActions? = null,
) {
    val kind = effects.kind
    val p = effects.current
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 400.dp)
            .verticalScroll(rememberScrollState())
            .padding(bottom = 8.dp),
    ) {
        if (presets != null && presetActions != null) PresetBar(presets, presetActions, kind.label)
        val kinds = EffectKind.entries.filter { has3D || !it.needs3D }
        kinds.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { k ->
                    EffectCard(k, effects.params[k] ?: k.defaults, selected = k == kind, onClick = { onEffect(k) }, modifier = Modifier.weight(1f))
                }
                // keep the cards of a short last row as wide as the others
                repeat(3 - row.size) { Box(Modifier.weight(1f)) }
            }
        }
        if (!has3D) {
            Text(
                "With a 3D map (menu › 3D map) the effects run through the room, and Spin, Rain and Fire join them.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                kind.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onReset) { Text("Reset") }
        }
        if (music != null && musicActions != null) MusicSection(music, musicActions, kind, p, onParams)
        if (kind == EffectKind.SPECTRUM) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            ) {
                FilterChip(selected = !p.alongStrip, onClick = { onParams { it.copy(alongStrip = false) } }, label = { Text("Along the direction") })
                FilterChip(selected = p.alongStrip, onClick = { onParams { it.copy(alongStrip = true) } }, label = { Text("Along the strip") })
                FilterChip(selected = !p.bars, onClick = { onParams { it.copy(bars = false) } }, label = { Text("Brightness") })
                FilterChip(selected = p.bars, onClick = { onParams { it.copy(bars = true) } }, label = { Text("Bars (height)") })
            }
            if (p.bars) {
                Text(
                    "Bars: each band's level is a height, measured up the room (or the map). Lay the bands out sideways (Right, or along the strip) for a classic analyser.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (kind == EffectKind.PATH && paths != null && pathActions != null) {
            PathPanel(paths, p, pathActions, onParams, colors.recent, colorActions) { c -> colorActions?.picked(c) }
        }
        if (kind.usesDirection && has3D) {
            // directions in the room: the presets (Up = the old Rise) or a swipe on the 3D view
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            ) {
                FilterChip(selected = !p.inSpace, onClick = { onParams { it.copy(inSpace = false) } }, label = { Text("Flat") })
                Direction3D.entries.forEach { d ->
                    val on = p.inSpace && p.dir3X == d.dx && p.dir3Y == d.dy && p.dir3Z == d.dz
                    FilterChip(
                        selected = on,
                        onClick = { onParams { it.copy(inSpace = true, dir3X = d.dx, dir3Y = d.dy, dir3Z = d.dz) } },
                        label = { Text(d.label) },
                    )
                }
            }
        }
        if (kind.usesDirection && !(kind == EffectKind.SPECTRUM && p.alongStrip) && has3D && p.inSpace) {
            Text(
                "Direction in space: ${describeDirection(p.dir3X, p.dir3Y, p.dir3Z)}. Swipe on the 3D view for any other.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (kind.usesDirection && !(kind == EffectKind.SPECTRUM && p.alongStrip)) {
            LabeledSlider("Direction", p.angle, { a -> onParams { it.copy(angle = a, inSpace = false) } }, 0f..360f, "${p.angle.roundToInt()}°")
            if (has3D) {
                Text(
                    "Flat: along the front view. Swipe on the 3D view (or pick a direction) for one in space.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (kind == EffectKind.SWEEP) {
            LabeledSlider(
                "Waves", p.waves, { v -> onParams { it.copy(waves = if (v < 1.15f) 1f else v) } }, 1f..SweepEffect.MAX_WAVES,
                if (p.waves <= 1f) "one band" else "%.1f".format(p.waves),
            )
            if (p.waves <= 1f) {
                LabeledSlider("Trail", p.trail, { v -> onParams { it.copy(trail = v) } }, 0f..1f, if (p.trail <= 0f) "none" else "${(p.trail * 100).roundToInt()} %")
            }
        }
        if (kind.directions3D.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            ) {
                kind.directions3D.forEach { (d, label) ->
                    FilterChip(selected = p.direction3D == d, onClick = { onParams { it.copy(direction3D = d) } }, label = { Text(label) })
                }
            }
        }
        if (kind.usesOrigin3D && has3D) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (kind == EffectKind.SPIN) "Axis: tap an LED in the 3D view." else "Centre: tap an LED (on the map or in the 3D view).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onCentre) { Text("Room centre") }
            }
        }
        LabeledSlider("Speed", p.speed, { v -> onParams { it.copy(speed = v) } }, 0f..1f, "%.2g×".format(p.speedFactor))
        LabeledSlider(
            kind.sizeLabel, p.size, { v -> onParams { it.copy(size = v) } }, 0f..1f,
            if (kind == EffectKind.PATH) "%.0f cm".format(de.soerface.raumlicht.effects.PathEffect.headRadiusM(p.size) * 100) else "${(p.size * 100).roundToInt()} %",
        )
        if (kind.usesColor) {
            ColorChoice(
                selected = p.color.takeIf { p.solid || !kind.colorOrPalette },
                recent = colors.recent,
                onPick = { c -> onParams { it.copy(color = c, solid = true) } },
                onCustom = { c -> colorActions?.picked(c); onParams { it.copy(color = c, solid = true) } },
                actions = colorActions,
            )
        }
        if ((!kind.usesColor || kind.colorOrPalette) && kind != EffectKind.PATH) {
            PaletteChoice(p, kind, colors, colorActions, onParams)
        }
        BrightnessRow(brightness, onBrightness)
    }
}

/** A room-frame direction in words: its largest components ("right, a bit up"). */
internal fun describeDirection(x: Float, y: Float, z: Float): String {
    val parts = listOf(
        kotlin.math.abs(x) to if (x >= 0) "right" else "left",
        kotlin.math.abs(y) to if (y >= 0) "up" else "down",
        kotlin.math.abs(z) to if (z >= 0) "to the front" else "to the back",
    ).sortedByDescending { it.first }
    val main = parts[0].second
    val second = parts[1].takeIf { it.first > 0.3f }?.let { (if (it.first > 0.6f) ", " else ", a bit ") + it.second } ?: ""
    return main + second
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
                        "${pal.label} (mine)",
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
            }) { Text("+ Palette") }
            val cur = p.custom
            if (cur != null && usesPalette) {
                TextButton(onClick = { isNew = colors.palettes.none { it.id == cur.id }; editing = colors.palettes.firstOrNull { it.id == cur.id } ?: cur }) { Text("Edit") }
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
            palette.label,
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
private fun EffectCard(kind: EffectKind, params: EffectParams, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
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
        Canvas(Modifier.fillMaxWidth().height(22.dp).clip(RoundedCornerShape(6.dp))) { drawPreview(kind, params) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                kind.label,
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
private fun DrawScope.drawPreview(kind: EffectKind, p: EffectParams) {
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
internal fun DrawScope.drawEffectOverlay(effects: EffectsUiState, space: EffectSpace, v: Viewport, has3D: Boolean = false) {
    val p = effects.current
    val kind = effects.kind
    if (kind.usesDirection) {
        val cx = v.toScreenX(space.centerX)
        val cy = v.toScreenY(space.centerY)
        val a = Math.toRadians(p.angle.toDouble())
        var dx = cos(a).toFloat()
        var dy = -sin(a).toFloat()
        // a direction in space: as seen from the front (shorter when it points to or from the viewer)
        var f = 1f
        if (has3D && p.inSpace) {
            f = kotlin.math.hypot(p.dir3X, p.dir3Y).coerceIn(0.15f, 1f)
            val l = kotlin.math.hypot(p.dir3X, p.dir3Y)
            if (l > 1e-3f) { dx = p.dir3X / l; dy = -p.dir3Y / l }
        }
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
