package de.soerface.ledstrip.ui.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import de.soerface.ledstrip.effects.EffectKind
import de.soerface.ledstrip.effects.EffectPalette
import de.soerface.ledstrip.effects.EffectParams
import de.soerface.ledstrip.effects.EffectSpace
import de.soerface.ledstrip.map.Viewport
import de.soerface.ledstrip.ui.EffectsUiState
import de.soerface.ledstrip.ui.Palette
import de.soerface.ledstrip.ui.theme.Amber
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
        EffectKind.entries.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { k ->
                    EffectCard(k, effects.params[k] ?: k.defaults, selected = k == kind, onClick = { onEffect(k) }, modifier = Modifier.weight(1f))
                }
            }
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
        if (kind.usesDirection) {
            LabeledSlider("Direction", p.angle, { a -> onParams { it.copy(angle = a) } }, 0f..360f, "${p.angle.roundToInt()}°")
        }
        LabeledSlider("Speed", p.speed, { v -> onParams { it.copy(speed = v) } }, 0f..1f, "%.2g×".format(p.speedFactor))
        LabeledSlider(kind.sizeLabel, p.size, { v -> onParams { it.copy(size = v) } }, 0f..1f, "${(p.size * 100).roundToInt()} %")
        if (kind.usesColor) {
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                (listOf(0xFFB547) + Palette.colors + 0xFFFFFF).forEach { c ->
                    Swatch(selected = p.color == c, onClick = { onParams { it.copy(color = c) } }) {
                        Box(Modifier.fillMaxSize().background(ledColor(c), CircleShape))
                    }
                }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                EffectPalette.entries.forEach { pal ->
                    PaletteChip(pal, selected = p.palette == pal, onClick = { onParams { it.copy(palette = pal) } }, modifier = Modifier.weight(1f))
                }
            }
        }
        BrightnessRow(brightness, onBrightness)
    }
}

private fun paletteBrush(palette: EffectPalette, cycles: Float = 1f): Brush =
    Brush.horizontalGradient((0..12).map { ledColor(palette.sample(it / 12f * cycles)) })

@Composable
private fun PaletteChip(palette: EffectPalette, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(17.dp))
            .border(2.dp, if (selected) Amber else Color.Transparent, RoundedCornerShape(17.dp))
            .clickable(onClick = onClick)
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
        Text(
            kind.label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) Amber else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

/** A small static picture of what the effect looks like. */
private fun DrawScope.drawPreview(kind: EffectKind, p: EffectParams) {
    drawRect(Color(0xFF0A0A0C))
    val c = ledColor(p.color)
    when (kind) {
        EffectKind.SWEEP -> drawRect(Brush.horizontalGradient(listOf(Color.Transparent, c, Color.Transparent), startX = size.width * 0.2f, endX = size.width * 0.8f))
        EffectKind.RIPPLE -> {
            val center = Offset(size.width * 0.3f, size.height / 2f)
            listOf(0.15f, 0.4f, 0.65f).forEachIndexed { i, r ->
                drawCircle(ledColor(p.palette.sample(i * 0.17f)), radius = size.width * r, center = center, style = Stroke(2.dp.toPx()), alpha = 1f - i * 0.25f)
            }
        }
        EffectKind.RAINBOW -> drawRect(paletteBrush(p.palette, 1.5f))
        EffectKind.PULSE -> drawRect(
            Brush.radialGradient(listOf(ledColor(p.palette.sample(0f)), ledColor(p.palette.sample(0.3f)).copy(alpha = 0.6f), Color.Transparent), radius = size.width * 0.45f),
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
    }
}

/** Effects mode overlay: the direction arrow and/or the origin of the selected effect. */
internal fun DrawScope.drawEffectOverlay(effects: EffectsUiState, space: EffectSpace, v: Viewport) {
    val p = effects.current
    val kind = effects.kind
    if (kind.usesDirection) {
        val cx = v.toScreenX(space.centerX)
        val cy = v.toScreenY(space.centerY)
        val len = min(size.width, size.height) * 0.22f
        val a = Math.toRadians(p.angle.toDouble())
        val dx = cos(a).toFloat()
        val dy = -sin(a).toFloat()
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
        val c = Offset(v.toScreenX(space.toMapX(p.originX)), v.toScreenY(space.toMapY(p.originY)))
        drawCircle(Color.Black.copy(alpha = 0.5f), radius = 13.dp.toPx(), center = c, style = Stroke(5.dp.toPx()))
        drawCircle(Amber.copy(alpha = 0.9f), radius = 13.dp.toPx(), center = c, style = Stroke(2.dp.toPx()))
        drawCircle(Amber, radius = 3.dp.toPx(), center = c)
    }
}
