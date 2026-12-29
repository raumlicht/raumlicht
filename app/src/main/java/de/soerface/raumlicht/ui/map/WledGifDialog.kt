package de.soerface.raumlicht.ui.map

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import de.soerface.raumlicht.R
import de.soerface.raumlicht.export.GifExportState
import de.soerface.raumlicht.export.GifProblem
import de.soerface.raumlicht.export.StartPreset
import de.soerface.raumlicht.export.WledGif
import de.soerface.raumlicht.rooms.RoomDevice
import de.soerface.raumlicht.ui.Session
import de.soerface.raumlicht.ui.common.friendlyError
import kotlin.math.roundToInt

/** Why the open view cannot save on its WLED, from what the app knows already; null: offer it. */
internal fun saveOnWledProblem(session: Session): GifProblem? {
    val d = session.devices.singleOrNull() ?: return GifProblem.SEVERAL_DEVICES
    val info = d.info
    return when {
        d.simulated || d.host == RoomDevice.USB_HOST || info == null -> GifProblem.NO_NETWORK
        else -> WledGif.unsupported(info)
    }
}

@StringRes
internal fun GifProblem.textRes(): Int = when (this) {
    GifProblem.SEVERAL_DEVICES -> R.string.gif_err_several
    GifProblem.NO_NETWORK -> R.string.gif_err_network
    GifProblem.NOT_ESP32 -> R.string.gif_err_esp32
    GifProblem.TOO_OLD -> R.string.gif_err_version
    GifProblem.NO_IMAGE_EFFECT -> R.string.gif_err_no_effect
    GifProblem.NEEDS_MUSIC -> R.string.gif_err_music
    GifProblem.NOTHING_TO_SHOW -> R.string.gif_err_path
    GifProblem.LED_COUNT -> R.string.gif_err_led_count
    GifProblem.MATRIX -> R.string.gif_err_matrix
    GifProblem.REALTIME_ORDER -> R.string.gif_err_realtime
    GifProblem.PIN -> R.string.gif_err_pin
    GifProblem.NO_SPACE -> R.string.gif_err_space
    GifProblem.NO_FREE_PRESET -> R.string.gif_err_presets
    GifProblem.UPLOAD_FAILED -> R.string.gif_err_upload
    GifProblem.NOT_PLAYING -> R.string.gif_err_play
    GifProblem.PRESET_NOT_SAVED -> R.string.gif_err_preset
    GifProblem.PRESET_CHANGED -> R.string.gif_err_preset_changed
}

/** "Save on WLED": what is saved where, the progress (can be cancelled) and the result. */
@Composable
fun WledGifDialog(state: GifExportState, defaultName: String, onStart: (String, Int?, Boolean) -> Unit, onClose: () -> Unit) {
    var name by remember { mutableStateOf("") }
    // a new preset unless the user picks one to replace
    var replace by remember { mutableStateOf<Int?>(null) }
    // on unless the WLED starts with a preset of the user's own: that is only replaced if asked to
    val bootFree = (state as? GifExportState.Ready)?.bootFree
    var boot by remember(bootFree) { mutableStateOf(bootFree ?: true) }
    val saving = state is GifExportState.Saving
    val working = state is GifExportState.Rendering || state is GifExportState.Uploading || saving
    AlertDialog(
        onDismissRequest = { if (!working) onClose() },
        properties = DialogProperties(dismissOnClickOutside = !working, dismissOnBackPress = !working),
        title = { Text(stringResource(R.string.gif_save)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (state) {
                    GifExportState.Checking -> Progress(stringResource(R.string.gif_checking), null)
                    is GifExportState.Rendering -> Progress(stringResource(R.string.gif_rendering), state.progress)
                    is GifExportState.Uploading -> Progress(stringResource(R.string.gif_uploading), state.progress)
                    GifExportState.Saving -> Progress(stringResource(R.string.gif_uploading), null)
                    is GifExportState.Ready -> {
                        Text(stringResource(R.string.gif_about), style = MaterialTheme.typography.bodyMedium)
                        OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.gif_name)) }, placeholder = { Text(defaultName) }, singleLine = true)
                        if (state.own.isNotEmpty()) {
                            if (state.canAdd) {
                                Choice(stringResource(R.string.gif_new), state.budgets[null], replace == null) { replace = null }
                            } else {
                                Text(stringResource(R.string.gif_err_presets), style = MaterialTheme.typography.bodySmall)
                            }
                            state.own.forEach { o ->
                                Choice(stringResource(R.string.gif_replace, o.name), state.budgets[o.id], replace == o.id) { replace = o.id }
                            }
                            if (replace != null) Text(stringResource(R.string.gif_replace_note), style = MaterialTheme.typography.bodySmall)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { boot = !boot }) {
                            Checkbox(checked = boot, onCheckedChange = { boot = it })
                            Text(stringResource(R.string.gif_boot), style = MaterialTheme.typography.bodyMedium)
                        }
                        val current = state.boot
                        if (!state.bootFree && current != null && current > 0) {
                            Text(stringResource(R.string.gif_boot_current, current, state.bootName ?: ""), style = MaterialTheme.typography.bodySmall)
                        }
                        if (state.whiteLeds) Text(stringResource(R.string.gif_white), style = MaterialTheme.typography.bodySmall)
                    }
                    is GifExportState.Done -> {
                        Text(stringResource(R.string.gif_done, state.preset))
                        Text(
                            stringResource(if (state.exact) R.string.gif_result_loop else R.string.gif_result_fade, "%.1f".format(state.seconds), state.fps.roundToInt(), (state.bytes + 999) / 1000),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(startText(state.start), style = MaterialTheme.typography.bodySmall)
                    }
                    is GifExportState.Failed -> {
                        val p = state.problem
                        if (p != null) {
                            Text(stringResource(p.textRes()))
                        } else {
                            val e = friendlyError(state.detail ?: "")
                            Text(stringResource(e.title))
                            e.text?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
                        }
                        if (state.oldRemoved) Text(stringResource(R.string.gif_old_removed))
                        state.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        },
        confirmButton = {
            if (state is GifExportState.Ready) {
                TextButton(onClick = { onStart(name.ifBlank { defaultName }, replace, boot) }, enabled = (replace != null || state.canAdd) && (state.budgets[replace] ?: 0) > 0) { Text(stringResource(R.string.action_save)) }
            }
        },
        dismissButton = {
            val open = working || state is GifExportState.Ready || state is GifExportState.Checking
            TextButton(onClick = onClose, enabled = !saving) { Text(stringResource(if (open) R.string.action_cancel else R.string.action_close)) }
        },
    )
}

/** Whether the saved animation plays when the WLED starts. */
@Composable
private fun startText(start: StartPreset): String = when (start) {
    StartPreset.Set -> stringResource(R.string.gif_boot_set)
    is StartPreset.Other -> when {
        start.boot == null -> stringResource(R.string.gif_boot_not_set)
        start.name == null -> stringResource(R.string.gif_boot_none)
        else -> stringResource(R.string.gif_boot_other, start.boot, start.name)
    }
    is StartPreset.Kept ->
        if (start.name == null) stringResource(R.string.gif_boot_refused) else stringResource(R.string.gif_boot_kept, start.boot, start.name)
    is StartPreset.Failed -> stringResource(R.string.gif_boot_failed, start.detail)
}

@Composable
private fun Progress(text: String, value: Float?) {
    Text(text)
    if (value == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator(progress = { value }, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun Choice(text: String, bytes: Int?, selected: Boolean, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        RadioButton(selected = selected, onClick = onClick)
        Column {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.gif_space, (bytes ?: 0) / 1000), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
