package de.soerface.raumlicht.ui.map

import de.soerface.raumlicht.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.effects.CustomPalette
import de.soerface.raumlicht.effects.LedColors
import de.soerface.raumlicht.effects.SavedColors
import de.soerface.raumlicht.ui.test.TestPatterns
import de.soerface.raumlicht.ui.theme.Amber

/** HSV (hue 0..360, saturation and value 0..1) of `0xRRGGBB`. */
internal fun rgbToHsv(rgb: Int): FloatArray {
    val r = ((rgb shr 16) and 0xFF) / 255f
    val g = ((rgb shr 8) and 0xFF) / 255f
    val b = (rgb and 0xFF) / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val d = max - min
    val h = when {
        d == 0f -> 0f
        max == r -> 60f * (((g - b) / d) % 6f)
        max == g -> 60f * ((b - r) / d + 2f)
        else -> 60f * ((r - g) / d + 4f)
    }.let { if (it < 0f) it + 360f else it }
    return floatArrayOf(h, if (max == 0f) 0f else d / max, max)
}

/** `0xRRGGBB` as "#RRGGBB". */
internal fun hex(rgb: Int) = "#%06X".format(rgb and 0xFFFFFF)

/** "#RRGGBB" / "RRGGBB" / "#RGB" to `0xRRGGBB`, null if it is not one. */
internal fun parseHex(text: String): Int? {
    val t = text.trim().removePrefix("#")
    val full = when (t.length) {
        3 -> t.map { "$it$it" }.joinToString("")
        6 -> t
        else -> return null
    }
    return full.toIntOrNull(16)
}

/**
 * A colour picker: hue, saturation and brightness sliders (each showing its range), a hex field,
 * the default colours and the recently picked ones. [onPick] with the colour on "Use".
 */
@Composable
fun ColorPickerDialog(initial: Int, recent: List<Int>, onDismiss: () -> Unit, onPick: (Int) -> Unit, title: String? = null) {
    val hsv0 = remember(initial) { rgbToHsv(initial) }
    var h by remember { mutableFloatStateOf(hsv0[0]) }
    var s by remember { mutableFloatStateOf(hsv0[1]) }
    var v by remember { mutableFloatStateOf(hsv0[2].coerceAtLeast(0.05f)) }
    var text by remember { mutableStateOf(hex(initial)) }
    val color = TestPatterns.hsv(h, s, v)
    fun set(rgb: Int) {
        val x = rgbToHsv(rgb)
        // keep the hue of greys (no hue of their own)
        if (x[1] > 0f) h = x[0]
        s = x[1]; v = x[2].coerceAtLeast(0.05f)
        text = hex(rgb)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title ?: stringResource(R.string.color)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(ledColor(color)).border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp)))
                    OutlinedTextField(
                        value = text,
                        onValueChange = { t -> text = t; parseHex(t)?.let { c -> val x = rgbToHsv(c); if (x[1] > 0f) h = x[0]; s = x[1]; v = x[2].coerceAtLeast(0.05f) } },
                        singleLine = true,
                        label = { Text("Hex") },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                        modifier = Modifier.weight(1f),
                    )
                }
                GradientSlider(stringResource(R.string.color_hue), h, 0f..360f, (0..6).map { ledColor(TestPatterns.hsv(it * 60f, 1f, 1f)) }, ledColor(TestPatterns.hsv(h, 1f, 1f))) { h = it; text = hex(TestPatterns.hsv(h, s, v)) }
                GradientSlider(stringResource(R.string.color_saturation), s, 0f..1f, listOf(ledColor(TestPatterns.hsv(h, 0f, v)), ledColor(TestPatterns.hsv(h, 1f, v))), ledColor(color)) { s = it; text = hex(TestPatterns.hsv(h, s, v)) }
                GradientSlider(stringResource(R.string.brightness), v, 0.05f..1f, listOf(Color.Black, ledColor(TestPatterns.hsv(h, s, 1f))), ledColor(color)) { v = it; text = hex(TestPatterns.hsv(h, s, v)) }
                SwatchStrip(LedColors.colors + recent.filter { it !in LedColors.colors }, selected = color, onPick = ::set)
                Text(
                    stringResource(R.string.color_strip_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onPick(color) }) { Text(stringResource(R.string.action_use)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** A slider over a gradient of its range, with a label above. */
@Composable
private fun GradientSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, track: List<Color>, thumb: Color, onChange: (Float) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp)
                    .height(10.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(Brush.horizontalGradient(track)),
            )
            Slider(
                value = value,
                onValueChange = onChange,
                valueRange = range,
                colors = SliderDefaults.colors(thumbColor = thumb, activeTrackColor = Color.Transparent, inactiveTrackColor = Color.Transparent),
            )
        }
    }
}

/** A scrolling row of small colour dots. */
@Composable
internal fun SwatchStrip(colors: List<Int>, selected: Int?, onPick: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        colors.forEach { c ->
            Swatch(selected = selected == c, onClick = { onPick(c) }, size = 34) {
                Box(Modifier.fillMaxSize().background(ledColor(c), CircleShape))
            }
        }
    }
}

/**
 * The colour row used wherever one colour is chosen: the default colours ([LedColors]), the
 * recently picked custom ones and a rainbow dot that opens the [ColorPickerDialog]. [extra]
 * (e.g. the eraser) comes last. Scrolls sideways when it does not fit. With [actions], a long
 * press on a recent colour edits or deletes it; on a default colour it offers a copy to edit.
 */
@Composable
fun ColorChoice(
    selected: Int?,
    recent: List<Int>,
    onPick: (Int) -> Unit,
    /** A custom colour was chosen in the picker (to remember it). */
    onCustom: (Int) -> Unit = onPick,
    actions: ColorActions? = null,
    extra: (@Composable () -> Unit)? = null,
) {
    var picker by remember { mutableStateOf(false) }
    /** The swatch long-pressed (its menu), and the colour being edited (null: none). */
    var menuFor by remember { mutableStateOf<Int?>(null) }
    var editFor by remember { mutableStateOf<Int?>(null) }
    val shownRecent = recent.filter { it !in LedColors.colors }.take(4)
    val custom = selected != null && selected != 0 && selected !in LedColors.colors && selected !in shownRecent
    Row(
        horizontalArrangement = Arrangement.spacedBy(0.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
    ) {
        (LedColors.colors + shownRecent).forEach { c ->
            Swatch(selected = selected == c, onClick = { onPick(c) }, size = 36, onLongClick = if (actions != null) ({ menuFor = c }) else null) {
                Box(Modifier.fillMaxSize().background(ledColor(c), CircleShape))
            }
        }
        Swatch(selected = custom, onClick = { picker = true }, size = 36) {
            Box(
                Modifier.fillMaxSize().background(
                    if (custom) Brush.linearGradient(listOf(ledColor(selected), ledColor(selected))) else Brush.sweepGradient((0..6).map { ledColor(TestPatterns.hsv(it * 60f, 1f, 1f)) }),
                    CircleShape,
                ),
                contentAlignment = Alignment.Center,
            ) { Text("+", style = MaterialTheme.typography.labelLarge, color = Color.White) }
        }
        extra?.invoke()
    }
    if (picker) {
        ColorPickerDialog(
            initial = selected?.takeIf { it != 0 } ?: LedColors.DEFAULT,
            recent = recent,
            onDismiss = { picker = false },
            onPick = { picker = false; onCustom(it) },
        )
    }
    val m = menuFor
    if (m != null && actions != null) {
        val builtIn = m in LedColors.colors
        AlertDialog(
            onDismissRequest = { menuFor = null },
            title = { Text(stringResource(if (builtIn) R.string.color_default else R.string.color_yours)) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(36.dp).background(ledColor(m), CircleShape))
                    Text(
                        if (builtIn) hex(m) + " · " + stringResource(R.string.color_default_help) else hex(m),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = { TextButton(onClick = { menuFor = null; editFor = m }) { Text(stringResource(if (builtIn) R.string.color_duplicate_edit else R.string.action_edit)) } },
            dismissButton = {
                Row {
                    if (!builtIn) TextButton(onClick = { menuFor = null; actions.deleteRecent(m) }) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { menuFor = null }) { Text(stringResource(R.string.action_cancel)) }
                }
            },
        )
    }
    val ed = editFor
    if (ed != null) {
        val builtIn = ed in LedColors.colors
        ColorPickerDialog(
            initial = ed,
            recent = recent,
            title = stringResource(if (builtIn) R.string.color_new else R.string.color_edit),
            onDismiss = { editFor = null },
            onPick = { c ->
                editFor = null
                if (builtIn) onCustom(c) else { actions?.replaceRecent(ed, c); onPick(c) }
            },
        )
    }
}

/** What the palette editor needs (implemented by the ViewModel). */
interface ColorActions {
    /** A custom colour was picked (it joins the recent ones). */
    fun picked(rgb: Int)
    fun savePalette(p: CustomPalette)
    fun deletePalette(id: String)
    /** A recent custom colour was edited ([old] → [new], in its place) … */
    fun replaceRecent(old: Int, new: Int) {}
    /** … or deleted. */
    fun deleteRecent(rgb: Int) {}
}

/**
 * Makes or edits a palette of 2-5 colours: name, the colours (tap one to change it, ✕ to remove
 * it, + to add one), and how it blends (OKLab, cyclic). [onSave] / [onDelete] (existing only).
 */
@Composable
fun PaletteEditorDialog(
    initial: CustomPalette,
    isNew: Boolean,
    colors: SavedColors,
    actions: ColorActions,
    onDismiss: () -> Unit,
    onSaved: (CustomPalette) -> Unit,
) {
    var name by remember { mutableStateOf(initial.name) }
    var stops by remember { mutableStateOf(initial.stops) }
    var editing by remember { mutableStateOf(-1) }
    val preview = CustomPalette(initial.id, name, stops)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (isNew) R.string.palette_new else R.string.palette_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text(stringResource(R.string.name)) }, modifier = Modifier.fillMaxWidth())
                Box(
                    Modifier.fillMaxWidth().height(28.dp).clip(RoundedCornerShape(8.dp))
                        .background(Brush.horizontalGradient((0..32).map { ledColor(preview.sample(it / 32f)) })),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    stops.forEachIndexed { i, c ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Swatch(selected = editing == i, onClick = { editing = i }, size = 40) {
                                Box(Modifier.fillMaxSize().background(ledColor(c), CircleShape))
                            }
                            if (stops.size > CustomPalette.MIN_STOPS) {
                                Text(
                                    "✕",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.clickable { stops = stops.filterIndexed { k, _ -> k != i } }.padding(4.dp),
                                )
                            }
                        }
                    }
                    if (stops.size < CustomPalette.MAX_STOPS) {
                        TextButton(onClick = { stops = stops + (colors.recent.firstOrNull { it !in stops } ?: LedColors.colors.first { it !in stops }) }) { Text(stringResource(R.string.palette_add_color)) }
                    }
                }
                Text(
                    stringResource(R.string.palette_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!isNew) {
                    TextButton(onClick = { actions.deletePalette(initial.id); onDismiss() }) { Text(stringResource(R.string.palette_delete), color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val p = CustomPalette(initial.id, name.trim().ifEmpty { initial.name }, stops)
                actions.savePalette(p)
                onSaved(p)
            }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
    if (editing >= 0) {
        val i = editing
        ColorPickerDialog(
            initial = stops.getOrElse(i) { LedColors.DEFAULT },
            recent = colors.recent,
            title = stringResource(R.string.color_n, i + 1),
            onDismiss = { editing = -1 },
            onPick = { c ->
                stops = stops.mapIndexed { k, x -> if (k == i) c else x }
                actions.picked(c)
                editing = -1
            },
        )
    }
}

/** A chip for a custom palette (like the built-in ones' chips). */
@Composable
internal fun CustomPaletteChip(p: CustomPalette, selected: Boolean, onClick: () -> Unit, onLongClick: (() -> Unit)? = null) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(96.dp)
            .height(34.dp)
            .clip(RoundedCornerShape(17.dp))
            .border(2.dp, if (selected) Amber else Color.Transparent, RoundedCornerShape(17.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(3.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Brush.horizontalGradient((0..12).map { ledColor(p.sample(it / 12f)) })),
    ) {
        Text(
            p.name,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            maxLines = 1,
            modifier = Modifier.background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(6.dp)).padding(horizontal = 4.dp),
        )
    }
}
