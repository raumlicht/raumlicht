package de.soerface.raumlicht.ui.rooms

import de.soerface.raumlicht.R
import de.soerface.raumlicht.wled.DeviceIdentity
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.ui.DeviceStatus
import de.soerface.raumlicht.ui.LocalNetworkPermission

val OnlineGreen = Color(0xFF3FB56E)
val OfflineRed = Color(0xFFE5484D)

/** A small status dot: green online, red offline, grey unknown. */
@Composable
fun StatusDot(online: Boolean?, modifier: Modifier = Modifier) {
    val c = when (online) {
        true -> OnlineGreen
        false -> OfflineRed
        null -> Color(0xFF6B6863)
    }
    Box(modifier.size(10.dp).background(c, CircleShape))
}

/** "139 LEDs · RGB · live · 192.168.1.50" */
@Composable
fun DeviceStatus.summary(): String = summaryWith(
    when {
        simulated -> stringResource(R.string.simulated)
        // another WLED at its address on a WLED access point (wled/DeviceIdentity)
        online == false && DeviceIdentity.otherName(error) != null -> stringResource(R.string.err_ap_other_device, DeviceIdentity.otherName(error)!!)
        online == false -> stringResource(R.string.status_not_reachable)
        live -> stringResource(R.string.status_live)
        else -> null
    },
)

/** The detail line with [state] ("live", "not reachable", …) in the middle. */
@Composable
private fun DeviceStatus.summaryWith(state: String?): String = listOfNotNull(
    if (ledCount > 0) stringResource(R.string.leds_count, ledCount) else stringResource(R.string.leds_unknown),
    if (rgbw) "RGBW" else "RGB",
    state,
    host.takeIf { !simulated },
).joinToString(" · ")

/** A dialog asking for an optional name. */
@Composable
fun NameDialog(title: String, initial: String?, hint: String, onDismiss: () -> Unit, onConfirm: (String?) -> Unit, confirmLabel: String? = null) {
    var text by remember { mutableStateOf(initial.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                placeholder = { Text(hint) },
                label = { Text(stringResource(R.string.name_optional)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(text.trim().ifEmpty { null }) }) { Text(confirmLabel ?: stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
fun ConfirmDialog(title: String, text: String, confirmLabel: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/**
 * Runs network actions only with the local network permission (Android 17+): asks for it first
 * if needed. Returns the runner and whether the permission was denied (to show the hint).
 */
@Composable
fun rememberNetworkGate(): Pair<(() -> Unit) -> Unit, Boolean> {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    var denied by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        denied = !ok
        if (ok) pending?.invoke()
        pending = null
    }
    val run: (() -> Unit) -> Unit = { action ->
        if (LocalNetworkPermission.isGranted(context)) {
            denied = false
            action()
        } else {
            pending = action
            launcher.launch(LocalNetworkPermission.PERMISSION)
        }
    }
    return run to denied
}

/** The room's name, or "Room 2" / "Demo room" in the app's language. */
@Composable
fun roomLabel(room: de.soerface.raumlicht.rooms.Room, index: Int = 0): String =
    (if (room.demo) demoRoomName(room.id) else null)
        ?: room.name?.takeIf { it.isNotBlank() }
        ?: if (room.demo) androidx.compose.ui.res.stringResource(de.soerface.raumlicht.R.string.room_demo)
        else androidx.compose.ui.res.stringResource(de.soerface.raumlicht.R.string.room_n, index + 1)

/** The built-in demo rooms' names in the app's language (their saved names are English). */
@Composable
fun demoRoomName(roomId: String?): String? = when (roomId) {
    de.soerface.raumlicht.data.DemoRooms.one.id -> androidx.compose.ui.res.stringResource(de.soerface.raumlicht.R.string.demo_room_1)
    de.soerface.raumlicht.data.DemoRooms.two.id -> androidx.compose.ui.res.stringResource(de.soerface.raumlicht.R.string.demo_room_2)
    de.soerface.raumlicht.data.DemoRooms.three.id -> androidx.compose.ui.res.stringResource(de.soerface.raumlicht.R.string.demo_room_3d)
    else -> null
}
