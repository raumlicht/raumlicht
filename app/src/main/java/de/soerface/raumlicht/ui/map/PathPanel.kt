package de.soerface.raumlicht.ui.map

import de.soerface.raumlicht.R
import androidx.compose.ui.res.stringResource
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
import de.soerface.raumlicht.effects.EffectParams
import de.soerface.raumlicht.effects.PathEffect
import de.soerface.raumlicht.effects.PathMode
import de.soerface.raumlicht.rooms.LightPaths
import de.soerface.raumlicht.ui.Palette
import de.soerface.raumlicht.ui.PathUiState
import de.soerface.raumlicht.ui.test.TestPatterns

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
fun PathPanel(state: PathUiState, params: EffectParams, actions: PathActions, onParams: ((EffectParams) -> EffectParams) -> Unit, recent: List<Int> = emptyList(), colorActions: ColorActions? = null, onCustomColor: (Int) -> Unit = {}) {
    val path = state.current
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.weight(1f)) {
                OutlinedButton(onClick = { menu = true }, modifier = Modifier.fillMaxWidth()) {
                    Text((path?.name ?: stringResource(R.string.path_none)) + "  ▾", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    state.saved.paths.forEach { p ->
                        DropdownMenuItem(
                            text = { Text(p.name + if (p.id == path?.id) "  ✓" else "") },
                            onClick = { menu = false; actions.select(p.id) },
                        )
                    }
                    DropdownMenuItem(text = { Text(stringResource(R.string.path_new)) }, onClick = { menu = false; actions.create() })
                    if (path != null) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.action_rename)) }, onClick = { menu = false; renaming = true })
                        DropdownMenuItem(text = { Text(stringResource(R.string.path_delete)) }, onClick = { menu = false; actions.delete() })
                    }
                }
            }
            FilterChip(selected = state.editing, onClick = { actions.setEditing(!state.editing) }, label = { Text(stringResource(R.string.path_edit)) })
            FilterChip(selected = path?.closed == true, onClick = { actions.setClosed(path?.closed != true) }, label = { Text(stringResource(R.string.path_closed)) })
        }
        val n = path?.points?.size ?: 0
        val sel = state.selectedPoint.takeIf { it in 0 until n }
        when {
            state.editing && sel != null -> PointEditor(state, sel, actions, recent, colorActions, onCustomColor)
            state.editing -> Hint(
                if (n < 2) stringResource(R.string.path_help_start)
                else stringResource(R.string.path_help_edit),
            )
            n < 2 -> Hint(stringResource(if (n == 0) R.string.path_no_points else R.string.path_one_point))
            else -> Hint(stringResource(R.string.path_points, n))
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        ) {
            PathMode.entries.forEach { m ->
                FilterChip(selected = params.pathMode == m, onClick = { onParams { it.copy(pathMode = m) } }, label = { Text(m.label) })
            }
        }
        LabeledSlider(stringResource(R.string.fx_size_tail), params.tail, { v -> onParams { it.copy(tail = v) } }, 0f..1f, "%.0f cm".format(PathEffect.tailM(params.tail) * 100))
        LabeledSlider(stringResource(R.string.fx_size_width), params.width, { v -> onParams { it.copy(width = v) } }, 0f..1f, "%.2g×".format(PathEffect.widthScale(params.width)))
    }
    if (renaming && path != null) {
        var name by remember(path.id) { mutableStateOf(path.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.path_rename)) },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { actions.rename(name); renaming = false }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The selected point: its colour (swatches or a hue) and its speed. */
@Composable
private fun PointEditor(state: PathUiState, index: Int, actions: PathActions, recent: List<Int>, colorActions: ColorActions?, onCustomColor: (Int) -> Unit) {
    val p = state.current?.points?.getOrNull(index) ?: return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.path_point_of, index + 1, state.current?.points?.size ?: 0) + when {
                p.snapped -> ""
                p.free3D -> " " + stringResource(R.string.path_point_space)
                else -> " " + stringResource(R.string.path_point_flat)
            },
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { actions.selectPoint(-1) }) { Text(stringResource(R.string.action_done)) }
        TextButton(onClick = { actions.deletePoint(index) }) { Text(stringResource(R.string.path_delete_point)) }
    }
    ColorChoice(
        selected = p.color,
        recent = recent,
        onPick = { actions.pointColor(it) },
        onCustom = { onCustomColor(it); actions.pointColor(it) },
        actions = colorActions,
    )
    LabeledSlider(
        stringResource(R.string.path_speed),
        p.speed,
        { actions.pointSpeed(it) },
        LightPaths.MIN_SPEED..LightPaths.MAX_SPEED,
        "%.2f".format(p.speed),
    )
    LabeledSlider(
        stringResource(R.string.path_width_here),
        p.width,
        { actions.pointWidth(it) },
        LightPaths.MIN_WIDTH..LightPaths.MAX_WIDTH,
        "%.0f cm".format(p.width * 100),
    )
    if (p.free3D) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.path_distance), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { actions.nudgeDepth(-0.1f) }) { Text(stringResource(R.string.path_farther)) }
            OutlinedButton(onClick = { actions.nudgeDepth(0.1f) }) { Text(stringResource(R.string.path_nearer)) }
        }
        Hint(stringResource(R.string.path_depth_help))
    }
}
