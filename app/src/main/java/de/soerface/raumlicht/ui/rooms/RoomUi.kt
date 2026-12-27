package de.soerface.raumlicht.ui.rooms

import de.soerface.raumlicht.R
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.Layout
import de.soerface.raumlicht.ui.DeviceStatus
import de.soerface.raumlicht.ui.LocalNetworkPermission
import de.soerface.raumlicht.ui.theme.Amber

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
fun DeviceStatus.summary(): String = listOfNotNull(
    if (ledCount > 0) stringResource(R.string.leds_count, ledCount) else stringResource(R.string.leds_unknown),
    if (rgbw) "RGBW" else "RGB",
    when {
        simulated -> stringResource(R.string.simulated)
        online == false -> stringResource(R.string.status_not_reachable)
        live -> stringResource(R.string.status_live)
        else -> null
    },
    host.takeIf { !simulated },
).joinToString(" · ")

/**
 * One device: status dot, name, details, and actions on the right ([actions]: Blink, menu ...).
 * If the actions leave too little room for the name and address (narrow screen, large font),
 * they go on a line of their own below, at the right, and the name gets the full width.
 */
@Composable
fun DeviceRow(status: DeviceStatus, modifier: Modifier = Modifier, highlight: Boolean = false, actions: @Composable () -> Unit = {}) {
    Layout(
        content = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(status.online)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(
                        status.label,
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (highlight) Amber else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        status.summary(),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (status.online == false) OfflineRed else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(0.dp), verticalAlignment = Alignment.CenterVertically) { actions() }
        },
        modifier = modifier.fillMaxWidth().padding(vertical = 6.dp),
    ) { (info, acts), c ->
        val width = c.maxWidth
        val actsWidth = acts.maxIntrinsicWidth(c.maxHeight)
        // the room name and address need: what they take, at most ~ an IP address in large type
        val infoNeeds = minOf(info.maxIntrinsicWidth(c.maxHeight), DEVICE_INFO_MIN.roundToPx())
        if (actsWidth == 0 || actsWidth + infoNeeds <= width) {
            val a = acts.measure(c.copy(minWidth = 0, minHeight = 0))
            val i = info.measure(c.copy(minWidth = width - a.width, maxWidth = width - a.width, minHeight = 0))
            val h = maxOf(a.height, i.height)
            layout(width, h) {
                i.placeRelative(0, (h - i.height) / 2)
                a.placeRelative(width - a.width, (h - a.height) / 2)
            }
        } else {
            val i = info.measure(c.copy(minWidth = width, maxWidth = width, minHeight = 0))
            val a = acts.measure(c.copy(minWidth = 0, minHeight = 0))
            layout(width, i.height + a.height) {
                i.placeRelative(0, 0)
                a.placeRelative(width - a.width, i.height)
            }
        }
    }
}

/** Room a device's name and address keep next to its actions before these go on their own line. */
private val DEVICE_INFO_MIN = 150.sp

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

/**
 * For rooms with several strips: use the whole room or one strip on its own (chips), and a hint
 * if a strip does not answer.
 */
@Composable
fun RoomViewBar(
    session: de.soerface.raumlicht.ui.Session,
    roomDevices: List<de.soerface.raumlicht.rooms.RoomDevice>,
    onSelect: (String?) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (roomDevices.size > 1) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(selected = session.soloDeviceId == null, onClick = { if (session.soloDeviceId != null) onSelect(null) }, label = { Text(stringResource(R.string.room_all_strips)) })
                roomDevices.forEach { d ->
                    FilterChip(
                        selected = session.soloDeviceId == d.id,
                        onClick = { if (session.soloDeviceId != d.id) onSelect(d.id) },
                        label = { Text(d.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
        }
        val offline = session.offline
        if (offline.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(false)
                Text(
                    (if (offline.size == 1) stringResource(R.string.room_strip_offline, offline[0].label) else stringResource(R.string.room_strips_offline, offline.joinToString { it.label })) +
                        if (offline.size < session.devices.size) ". " + stringResource(R.string.room_others_keep_playing) else ".",
                    style = MaterialTheme.typography.bodySmall,
                    color = OfflineRed,
                    modifier = Modifier.weight(1f).padding(start = 8.dp),
                )
                TextButton(onClick = onRetry) { Text(stringResource(R.string.action_reconnect)) }
            }
        }
    }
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
