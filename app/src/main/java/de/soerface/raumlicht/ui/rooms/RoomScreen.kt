package de.soerface.raumlicht.ui.rooms

import de.soerface.raumlicht.ui.common.BannerKind
import de.soerface.raumlicht.ui.common.StatusBanner
import de.soerface.raumlicht.ui.common.friendlyError
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import de.soerface.raumlicht.ui.theme.RlIcons
import de.soerface.raumlicht.R
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import de.soerface.raumlicht.ui.common.keepInViewWithKeyboard
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.soerface.raumlicht.rooms.Mac
import de.soerface.raumlicht.rooms.RoomDevice
import de.soerface.raumlicht.ui.DeviceStatus
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.ui.theme.Amber

/** A room's devices: status, blink, rename, reorder, remove, add (finder or IP), open the room. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomRoute(
    roomId: String,
    roomsViewModel: RoomsViewModel,
    deviceViewModel: DeviceViewModel,
    onBack: () -> Unit,
    onFinder: (String) -> Unit,
    /** Camera identify over the room's devices. */
    onIdentify: (String) -> Unit,
    /** The room is open already (came from its map): back goes there. */
    openAlready: Boolean,
) {
    val data by roomsViewModel.rooms.collectAsStateWithLifecycle()
    val statuses by roomsViewModel.statuses.collectAsStateWithLifecycle()
    val message by roomsViewModel.message.collectAsStateWithLifecycle()
    val busy by roomsViewModel.busy.collectAsStateWithLifecycle()
    val blinkingHost by roomsViewModel.blinking.collectAsStateWithLifecycle()
    val device by deviceViewModel.state.collectAsStateWithLifecycle()
    val (gate, _) = rememberNetworkGate()
    BackHandler(onBack = onBack)
    val room = data?.room(roomId) ?: roomsViewModel.room(roomId)
    DisposableEffect(roomId) {
        roomsViewModel.clearMessage()
        if (room?.demo != true) gate { roomsViewModel.watch(roomId) }
        onDispose { roomsViewModel.unwatch() }
    }
    if (room == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val session = device.session?.takeIf { it.roomId == roomId }
    var renaming by remember { mutableStateOf<RoomDevice?>(null) }
    var removing by remember { mutableStateOf<RoomDevice?>(null) }
    var renamingRoom by remember { mutableStateOf(false) }
    var host by rememberSaveable { mutableStateOf("") }
    // the device order changed while the room is open: the open room still uses the old order
    val orderChanged = session != null && session.soloDeviceId == null &&
        session.devices.map { it.deviceId } != room.devices.map { it.id }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(roomLabel(room))
                        Text(
                            pluralStringResource(R.plurals.strips_count, room.devices.size, room.devices.size) + if (room.ledCount > 0) " · " + stringResource(R.string.leds_count, room.ledCount) else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    if (!room.demo) IconButton(onClick = { renamingRoom = true }) { Icon(RlIcons.Edit, contentDescription = stringResource(R.string.home_rename_room)) }
                },
            )
        },
    ) { padding ->
        Column(
            // the keyboard (IME) shrinks the scroll area, so a focused field can be scrolled into view;
            // consumeWindowInsets: the navigation bar in [padding] is not counted again under the IME
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (room.devices.isEmpty()) {
                Text(
                    stringResource(R.string.roomsetup_empty),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        room.devices.forEachIndexed { i, d ->
                            val st = session?.devices?.firstOrNull { it.deviceId == d.id }?.let { s ->
                                statuses[d.id]?.let { p -> s.copy(online = p.online, live = p.live) } ?: s
                            } ?: statuses[d.id] ?: DeviceStatus(
                                deviceId = d.id, label = d.label, host = d.address,
                                online = if (d.simulated) true else null, ledCount = d.ledCount, rgbw = d.rgbw, simulated = d.simulated,
                            )
                            val inSession = session != null && deviceViewModel.isStreamingTo(d.id)
                            val blinking = device.blinking == d.id || blinkingHost == RoomsViewModel.blinkKey(d)
                            DeviceRow(st.copy(label = d.label), highlight = blinking) {
                                IconButton(
                                    onClick = {
                                        if (inSession) deviceViewModel.blink(d.id)
                                        else gate { roomsViewModel.blink(d, st.ledCount, st.rgbw) }
                                    },
                                    enabled = !blinking && (inSession || (!d.simulated && st.ledCount > 0)),
                                ) { Icon(RlIcons.Blink, contentDescription = stringResource(R.string.action_blink_strip, d.label), tint = if (blinking) Amber else androidx.compose.ui.graphics.Color.Unspecified) }
                                if (!room.demo) DeviceMenu(
                                    first = i == 0,
                                    last = i == room.devices.size - 1,
                                    onRename = { renaming = d },
                                    onUp = { roomsViewModel.moveDevice(d.id, -1) },
                                    onDown = { roomsViewModel.moveDevice(d.id, 1) },
                                    onRemove = { removing = d },
                                )
                            }
                            listOfNotNull(
                                d.mac?.let { stringResource(R.string.mac_address, Mac.pretty(it)) },
                                // reached on the WLED's own access point: which one
                                if (d.viaAp) d.ap?.ssid?.let { stringResource(R.string.ap_device, it) } ?: stringResource(R.string.ap_device_unknown) else null,
                            ).joinToString(" · ").ifEmpty { null }?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 22.dp, bottom = 4.dp),
                                )
                            }
                        }
                    }
                }
                Text(
                    stringResource(R.string.roomsetup_order_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (room.devices.any { it.ledCount > 0 }) {
                OutlinedButton(
                    onClick = { if (room.demo) onIdentify(room.id) else gate { onIdentify(room.id) } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Icon(RlIcons.Camera, null, Modifier.size(18.dp)); Text(stringResource(R.string.roomsetup_identify), Modifier.padding(start = 8.dp)) }
            }

            if (orderChanged) {
                Text(stringResource(R.string.roomsetup_changed), color = Amber, style = MaterialTheme.typography.bodyMedium)
            }
            val openLabel = when {
                session != null && orderChanged -> stringResource(R.string.roomsetup_reopen)
                session != null -> stringResource(R.string.roomsetup_back_to_room)
                else -> stringResource(R.string.roomsetup_open)
            }
            Button(
                onClick = {
                    if (session != null && !orderChanged && openAlready) onBack()
                    else if (room.demo) deviceViewModel.openRoom(room.id)
                    else gate { deviceViewModel.openRoom(room.id) }
                },
                enabled = room.devices.isNotEmpty() && !device.loading,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (device.loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(openLabel)
            }
            device.error?.takeIf { session == null }?.let { raw ->
                val e = friendlyError(raw)
                StatusBanner(BannerKind.ERROR, title = stringResource(e.title), text = e.text?.let { stringResource(it) }, details = e.details)
            }

            if (!room.demo) {
                Text(stringResource(R.string.roomsetup_add_device), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
                OutlinedButton(onClick = { gate { onFinder(room.id) } }, modifier = Modifier.fillMaxWidth()) { Icon(RlIcons.Search, null, Modifier.size(18.dp)); Text(stringResource(R.string.roomsetup_find), Modifier.padding(start = 8.dp)) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = { Text(stringResource(R.string.roomsetup_host)) },
                        placeholder = { Text("192.168.1.50") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { gate { roomsViewModel.addDevice(room.id, host) { host = "" } } }),
                        modifier = Modifier.weight(1f).keepInViewWithKeyboard(),
                    )
                    Button(onClick = { gate { roomsViewModel.addDevice(room.id, host) { host = "" } } }, enabled = host.isNotBlank() && !busy) {
                        if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.action_add))
                    }
                }
                message?.let { m ->
                    if (m.isError) {
                        val e = friendlyError(m.text)
                        StatusBanner(
                            BannerKind.ERROR,
                            title = stringResource(e.title),
                            text = e.text?.let { stringResource(it) },
                            details = e.details,
                            action = m.retryHost?.let { stringResource(R.string.roomsetup_add_anyway) },
                            onAction = { m.retryHost?.let { h -> roomsViewModel.addDevice(room.id, h, evenIfOffline = true) { host = "" } } },
                        )
                    } else Text(m.text, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Text(
                    stringResource(R.string.roomsetup_demo),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    renaming?.let { d ->
        NameDialog(
            title = stringResource(R.string.roomsetup_rename_strip),
            initial = d.name,
            hint = d.wledName ?: d.address,
            onDismiss = { renaming = null },
            onConfirm = { name -> roomsViewModel.renameDevice(d.id, name); renaming = null },
        )
    }
    removing?.let { d ->
        ConfirmDialog(
            title = stringResource(R.string.roomsetup_remove_title, d.label),
            text = stringResource(R.string.roomsetup_remove_text),
            confirmLabel = stringResource(R.string.action_remove),
            onDismiss = { removing = null },
            onConfirm = { roomsViewModel.removeDevice(d.id); removing = null },
        )
    }
    if (renamingRoom) {
        NameDialog(
            title = stringResource(R.string.home_rename_room),
            initial = room.name,
            hint = room.label(),
            onDismiss = { renamingRoom = false },
            onConfirm = { name -> roomsViewModel.renameRoom(room.id, name); renamingRoom = false },
        )
    }
}

@Composable
private fun DeviceMenu(first: Boolean, last: Boolean, onRename: () -> Unit, onUp: () -> Unit, onDown: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { menu = true }) { Text("⋮", fontSize = 20.sp) }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.action_rename)) }, onClick = { menu = false; onRename() })
            if (!first) DropdownMenuItem(text = { Text(stringResource(R.string.action_move_up)) }, onClick = { menu = false; onUp() })
            if (!last) DropdownMenuItem(text = { Text(stringResource(R.string.action_move_down)) }, onClick = { menu = false; onDown() })
            DropdownMenuItem(text = { Text(stringResource(R.string.roomsetup_remove)) }, onClick = { menu = false; onRemove() })
        }
    }
}
