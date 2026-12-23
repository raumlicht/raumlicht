package de.soerface.ledstrip.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.soerface.ledstrip.effects.EffectParams
import de.soerface.ledstrip.effects.PathEffect
import de.soerface.ledstrip.effects.PathMode
import de.soerface.ledstrip.rooms.LightPaths
import de.soerface.ledstrip.ui.Palette
import de.soerface.ledstrip.ui.PathUiState
import de.soerface.ledstrip.ui.test.TestPatterns

/** What the Path effect's panel can do with the room's paths. */
interface PathActions {
    fun select(id: String)
    fun create()
    fun rename(name: String)
    fun delete()
    fun setEditing(on: Boolean)
    fun setClosed(closed: Boolean)
    fun selectPoint(index: Int)
    fun deletePoint(index: Int)
    fun pointColor(color: Int)
    fun pointSpeed(speed: Float)
    fun pointWidth(width: Float)
    /** Moves the selected free point in space nearer to the viewer (positive metres) or farther. */
    fun nudgeDepth(deltaM: Float)
}

/** The Path effect's controls: which path, editing it, the selected point's colour and speed, and how the light runs. */
@Composable
fun PathPanel(state: PathUiState, params: EffectParams, actions: PathActions, onParams: ((EffectParams) -> EffectParams) -> Unit) {
    val path = state.current
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.weight(1f)) {
                OutlinedButton(onClick = { menu = true }, modifier = Modifier.fillMaxWidth()) {
                    Text((path?.name ?: "No path yet") + "  ▾", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    state.saved.paths.forEach { p ->
                        DropdownMenuItem(
                            text = { Text(p.name + if (p.id == path?.id) "  ✓" else "") },
                            onClick = { menu = false; actions.select(p.id) },
                        )
                    }
                    DropdownMenuItem(text = { Text("New path") }, onClick = { menu = false; actions.create() })
                    if (path != null) {
                        DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = true })
                        DropdownMenuItem(text = { Text("Delete this path") }, onClick = { menu = false; actions.delete() })
                    }
                }
            }
            FilterChip(selected = state.editing, onClick = { actions.setEditing(!state.editing) }, label = { Text("Edit path") })
            FilterChip(selected = path?.closed == true, onClick = { actions.setClosed(path?.closed != true) }, label = { Text("Closed") })
        }
        val n = path?.points?.size ?: 0
        val sel = state.selectedPoint.takeIf { it in 0 until n }
        when {
            state.editing && sel != null -> PointEditor(state, sel, actions)
            state.editing -> Hint(
                if (n < 2) "Tap LEDs on the map to add points, or empty space for a free point (3D: in space, at the depth of the selected point). The light runs from point 1 along a smooth curve through them."
                else "Tap an LED or empty space to add a point · drag a point to move it · tap a point for its colour, speed and width · long press deletes it.",
            )
            n < 2 -> Hint("This path has ${if (n == 0) "no points" else "one point"} yet: tap \"Edit path\", then tap LEDs on the map.")
            else -> Hint("$n points. A tap on the map runs it again from the start.")
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        ) {
            PathMode.entries.forEach { m ->
                FilterChip(selected = params.pathMode == m, onClick = { onParams { it.copy(pathMode = m) } }, label = { Text(m.label) })
            }
        }
        LabeledSlider("Tail", params.tail, { v -> onParams { it.copy(tail = v) } }, 0f..1f, "%.0f cm".format(PathEffect.tailM(params.tail) * 100))
        LabeledSlider("Width", params.width, { v -> onParams { it.copy(width = v) } }, 0f..1f, "%.2g×".format(PathEffect.widthScale(params.width)))
    }
    if (renaming && path != null) {
        var name by remember(path.id) { mutableStateOf(path.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename path") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { actions.rename(name); renaming = false }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The selected point: its colour (swatches or a hue) and its speed. */
@Composable
private fun PointEditor(state: PathUiState, index: Int, actions: PathActions) {
    val p = state.current?.points?.getOrNull(index) ?: return
    var customHue by remember(index) { mutableStateOf<Float?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Point ${index + 1} of ${state.current?.points?.size}" + when {
                p.snapped -> ""
                p.free3D -> " (in space)"
                else -> " (on the 2D map)"
            },
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { actions.selectPoint(-1) }) { Text("Done") }
        TextButton(onClick = { actions.deletePoint(index) }) { Text("Delete point") }
    }
    val swatches = listOf(0xFFB547) + Palette.colors + 0xFFFFFF
    Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        swatches.forEach { c ->
            Swatch(selected = customHue == null && p.color == c, onClick = { customHue = null; actions.pointColor(c) }) {
                Box(Modifier.fillMaxSize().background(ledColor(c), CircleShape))
            }
        }
        Swatch(selected = customHue != null || p.color !in swatches, onClick = { customHue = customHue ?: 200f; actions.pointColor(TestPatterns.hsv(customHue ?: 200f, 1f, 1f)) }) {
            Box(Modifier.size(40.dp).background(Brush.sweepGradient((0..6).map { ledColor(TestPatterns.hsv(it * 60f, 1f, 1f)) }), CircleShape))
        }
    }
    customHue?.let { h ->
        HueSlider(h) { v ->
            customHue = v
            actions.pointColor(TestPatterns.hsv(v, 1f, 1f))
        }
    }
    LabeledSlider(
        "Speed m/s",
        p.speed,
        { actions.pointSpeed(it) },
        LightPaths.MIN_SPEED..LightPaths.MAX_SPEED,
        "%.2f".format(p.speed),
    )
    LabeledSlider(
        "Width here",
        p.width,
        { actions.pointWidth(it) },
        LightPaths.MIN_WIDTH..LightPaths.MAX_WIDTH,
        "%.0f cm".format(p.width * 100),
    )
    if (p.free3D) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Distance", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { actions.nudgeDepth(-0.1f) }) { Text("Farther") }
            OutlinedButton(onClick = { actions.nudgeDepth(0.1f) }) { Text("Nearer") }
        }
        Hint("Drag the point to move it across the view; turn the model and drag again to change its depth, or use Farther / Nearer (10 cm, as seen in the 3D view).")
    }
}
