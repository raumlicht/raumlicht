package de.soerface.raumlicht.ui.rooms

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.soerface.raumlicht.R
import de.soerface.raumlicht.rooms.Mac
import de.soerface.raumlicht.rooms.MapSummary
import de.soerface.raumlicht.rooms.RoomAddressing
import de.soerface.raumlicht.rooms.RoomDevice
import de.soerface.raumlicht.ui.DeviceStatus
import de.soerface.raumlicht.ui.DeviceUiState
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.ui.Session
import de.soerface.raumlicht.ui.common.BannerKind
import de.soerface.raumlicht.ui.common.StatusBanner
import de.soerface.raumlicht.ui.common.friendlyError
import de.soerface.raumlicht.ui.common.labelRes
import de.soerface.raumlicht.ui.map.OnlineBadge
import de.soerface.raumlicht.ui.map.QualityBadge
import de.soerface.raumlicht.ui.map.SectionHeader
import de.soerface.raumlicht.ui.map.qualityOf
import de.soerface.raumlicht.ui.scan.ScanFold
import de.soerface.raumlicht.ui.test.LayoutPreview
import de.soerface.raumlicht.ui.test.StripPreview
import de.soerface.raumlicht.ui.test.TestPattern
import de.soerface.raumlicht.ui.theme.Amber
import de.soerface.raumlicht.ui.theme.RlIcons

/**
 * A room's page: its strips (status, blink; unfolded: rename, order, details, remove), its 2D and
 * 3D maps (open, scan, delete) and, while connected, the tests. It connects only on "Connect".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomRoute(
    roomId: String,
    roomsViewModel: RoomsViewModel,
    deviceViewModel: DeviceViewModel,
    /** Runs network actions with the local network permission. */
    gate: (() -> Unit) -> Unit,
    onBack: () -> Unit,
    onFinder: (String) -> Unit,
    /** Camera identify over the room's devices. */
    onIdentify: (String) -> Unit,
    onConnect: () -> Unit,
    onArea: (in3D: Boolean) -> Unit,
    onScan: (in3D: Boolean) -> Unit,
    /** The saved 3D map with its figures. */
    onMap3D: () -> Unit,
) {
    val data by roomsViewModel.rooms.collectAsStateWithLifecycle()
    val statuses by roomsViewModel.statuses.collectAsStateWithLifecycle()
    val summaries by roomsViewModel.summaries.collectAsStateWithLifecycle()
    val message by roomsViewModel.message.collectAsStateWithLifecycle()
    val blinkingHost by roomsViewModel.blinking.collectAsStateWithLifecycle()
    val device by deviceViewModel.state.collectAsStateWithLifecycle()
    val room = data?.room(roomId) ?: roomsViewModel.room(roomId)
    val session = device.session?.takeIf { it.roomId == roomId }
    DisposableEffect(roomId) {
        // what the finder says about adding to this room stays until the page is left
        roomsViewModel.clearMessage(keepFor = roomId)
        onDispose { roomsViewModel.clearMessage() }
    }
    val live = session?.devices.orEmpty().map { it.deviceId }.toSet()
    DisposableEffect(roomId, live) {
        if (room?.demo != true) gate { roomsViewModel.watch(roomId, except = live) }
        onDispose { roomsViewModel.unwatch() }
    }
    LaunchedEffect(room, session?.id) { roomsViewModel.loadSummaries(roomId) }
    if (room == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val index = data?.rooms?.indexOf(room)?.coerceAtLeast(0) ?: 0
    var renaming by remember { mutableStateOf<RoomDevice?>(null) }
    var removing by remember { mutableStateOf<RoomDevice?>(null) }
    var renamingRoom by remember { mutableStateOf(false) }
    var deletingRoom by remember { mutableStateOf(false) }
    var deletingMap by remember { mutableStateOf<Boolean?>(null) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(RlIcons.Back, contentDescription = stringResource(R.string.action_back)) } },
                title = {
                    Column {
                        Text(roomLabel(room, index), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            pluralStringResource(R.plurals.strips_count, room.devices.size, room.devices.size) + if (room.ledCount > 0) " · " + stringResource(R.string.leds_count, room.ledCount) else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    when {
                        device.loading && device.openingRoomId == roomId -> CircularProgressIndicator(Modifier.padding(horizontal = 16.dp).size(24.dp))
                        session != null -> OutlinedButton(onClick = deviceViewModel::disconnect) { Text(stringResource(R.string.room_disconnect)) }
                        room.devices.isNotEmpty() -> FilledTonalButton(onClick = onConnect) { Text(stringResource(R.string.room_connect)) }
                    }
                    if (!room.demo) IconButton(onClick = { renamingRoom = true }) { Icon(RlIcons.Edit, contentDescription = stringResource(R.string.home_rename_room)) }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            device.error?.takeIf { session == null }?.let { raw ->
                val e = friendlyError(raw)
                StatusBanner(BannerKind.ERROR, title = stringResource(e.title), text = e.text?.let { stringResource(it) }, details = e.details)
            }
            message?.let { m -> if (m.isError) StatusBanner(BannerKind.ERROR, title = m.text) }

            SectionHeader(stringResource(R.string.setup_strips), Modifier.padding(top = 0.dp))
            if (room.devices.isNotEmpty()) Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                room.devices.forEachIndexed { i, d ->
                    val polled = statuses[d.id]
                    val live = session?.devices?.firstOrNull { it.deviceId == d.id }
                    val st = (live ?: polled ?: DeviceStatus(
                        deviceId = d.id, label = d.label, host = d.address, online = if (d.simulated) true else null,
                        ledCount = d.ledCount, rgbw = d.rgbw, simulated = d.simulated,
                    )).copy(label = d.label, online = live?.online ?: polled?.online ?: if (d.simulated) true else null)
                    val streamed = session != null && deviceViewModel.isStreamingTo(d.id)
                    val blinking = device.blinking == d.id || blinkingHost == RoomsViewModel.blinkKey(d)
                    StripItem(
                        number = i + 1, device = d, status = st, version = (live?.info ?: polled?.info)?.ver, demo = room.demo,
                        open = open == d.id, first = i == 0, last = i == room.devices.size - 1, blinking = blinking,
                        canBlink = !blinking && (streamed || (!d.simulated && st.ledCount > 0)),
                        onOpen = { open = if (open == d.id) null else d.id },
                        onBlink = { if (streamed) deviceViewModel.blink(d.id) else gate { roomsViewModel.blink(d, st.ledCount, st.rgbw) } },
                        onRename = { renaming = d },
                        onMove = { by -> roomsViewModel.moveDevice(d.id, by) },
                        onRemove = { removing = d },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!room.demo) OutlinedButton(onClick = { onFinder(room.id) }, modifier = Modifier.weight(1f)) {
                    Icon(RlIcons.Add, null, Modifier.size(18.dp)); Text(stringResource(R.string.action_add), Modifier.padding(start = 6.dp), maxLines = 1)
                }
                if (room.devices.size > 1 && room.devices.any { it.ledCount > 0 }) OutlinedButton(
                    onClick = { if (room.demo) onIdentify(room.id) else gate { onIdentify(room.id) } },
                    modifier = Modifier.weight(1f),
                ) { Icon(RlIcons.Camera, null, Modifier.size(18.dp)); Text(stringResource(R.string.room_which_where), Modifier.padding(start = 6.dp), maxLines = 1) }
            }

            if (room.devices.isNotEmpty()) {
                SectionHeader(stringResource(R.string.room_maps))
                val whole = session != null && session.soloDeviceId == null
                val saved = summaries?.takeIf { it.roomId == room.id }
                val now = RoomAddressing.of(room.devices.filter { it.ledCount > 0 })
                // the open room's maps are newer than what was read from the files
                val flat = device.ledMap?.takeIf { whole }?.let { MapSummary.of(it, now) } ?: saved?.flat
                val space = device.ledMap3D?.takeIf { whole }?.let { MapSummary.of(it, now) } ?: saved?.space
                // (not drawn before the files are read: nothing jumps)
                if (whole || saved != null) listOf(false to flat, true to space).forEach { (in3D, map) ->
                    MapCard(
                        in3D = in3D,
                        map = map,
                        // no map at all: scanning is the next step
                        next = flat == null && space == null,
                        nameOf = { id -> room.device(id)?.label ?: id },
                        onOpen = { onArea(in3D) },
                        onScan = { onScan(in3D) },
                        onShow = if (in3D && whole && device.ledMap3D != null) onMap3D else null,
                        onDelete = { deletingMap = in3D },
                    )
                }
            }

            if (room.devices.isNotEmpty()) {
                SectionHeader(stringResource(R.string.room_test))
                if (session == null) OutlinedButton(onClick = onConnect, enabled = !device.loading, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.room_connect)) }
                else TestSection(device, session, deviceViewModel)
            }
            if (!room.demo) TextButton(onClick = { deletingRoom = true }, modifier = Modifier.padding(top = 16.dp)) {
                Icon(RlIcons.Delete, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                Text(stringResource(R.string.room_delete), Modifier.padding(start = 8.dp), color = MaterialTheme.colorScheme.error)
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
    if (renamingRoom) NameDialog(
        title = stringResource(R.string.home_rename_room),
        initial = room.name,
        hint = roomLabel(room, index),
        onDismiss = { renamingRoom = false },
        onConfirm = { name -> roomsViewModel.renameRoom(room.id, name); renamingRoom = false },
    )
    if (deletingRoom) ConfirmDialog(
        title = stringResource(R.string.home_delete_room, roomLabel(room, index)),
        text = stringResource(R.string.home_delete_room_text),
        confirmLabel = stringResource(R.string.action_delete),
        onDismiss = { deletingRoom = false },
        onConfirm = {
            deletingRoom = false
            // the open room would go on streaming and save its painting again
            if (session != null) deviceViewModel.disconnect()
            roomsViewModel.deleteRoom(room.id)
            onBack()
        },
    )
    deletingMap?.let { in3D ->
        ConfirmDialog(
            title = stringResource(if (in3D) R.string.map_delete_3d else R.string.map_delete_2d),
            text = stringResource(R.string.map_delete_text),
            confirmLabel = stringResource(R.string.action_delete),
            onDismiss = { deletingMap = null },
            onConfirm = {
                deletingMap = null
                roomsViewModel.forgetSummary(in3D)
                when {
                    session == null || session.soloDeviceId != null -> {
                        if (session != null) deviceViewModel.disconnect()
                        roomsViewModel.deleteMap(room, in3D)
                    }
                    in3D -> deviceViewModel.delete3D()
                    else -> deviceViewModel.deleteMap()
                }
            },
        )
    }
}

/** One strip: its number, name, state and Blink; unfolded what can be changed and its details. */
@Composable
private fun StripItem(
    number: Int,
    device: RoomDevice,
    status: DeviceStatus,
    version: String?,
    demo: Boolean,
    open: Boolean,
    first: Boolean,
    last: Boolean,
    blinking: Boolean,
    canBlink: Boolean,
    onOpen: () -> Unit,
    onBlink: () -> Unit,
    onRename: () -> Unit,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 14.dp, end = 12.dp, top = 6.dp, bottom = 6.dp)) {
            Text("$number", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(status.label, style = MaterialTheme.typography.bodyLarge, color = if (blinking) Amber else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (status.ledCount > 0) stringResource(R.string.leds_count, status.ledCount) else stringResource(R.string.leds_unknown),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OnlineBadge(status.online)
            IconButton(onClick = onBlink, enabled = canBlink) { Icon(RlIcons.Blink, contentDescription = stringResource(R.string.action_blink_strip, status.label), tint = if (canBlink || blinking) Amber else MaterialTheme.colorScheme.outline) }
            Icon(if (open) RlIcons.ExpandLess else RlIcons.ExpandMore, contentDescription = stringResource(R.string.action_details), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open) Column(Modifier.padding(start = 36.dp, end = 12.dp, bottom = 8.dp)) {
            Text(
                listOfNotNull(
                    status.summary(),
                    version?.takeIf { it.isNotBlank() }?.let { "WLED $it" },
                    device.mac?.let { stringResource(R.string.mac_address, Mac.pretty(it)) },
                    // reached on the WLED's own access point: which one
                    if (device.viaAp) device.ap?.ssid?.let { stringResource(R.string.ap_device, it) } ?: stringResource(R.string.ap_device_unknown) else null,
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!demo) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = onRename) { Text(stringResource(R.string.action_rename)) }
                if (!first) IconButton(onClick = { onMove(-1) }) { Icon(RlIcons.ArrowUp, contentDescription = stringResource(R.string.action_move_up)) }
                if (!last) IconButton(onClick = { onMove(1) }) { Icon(RlIcons.ArrowDown, contentDescription = stringResource(R.string.action_move_down)) }
                TextButton(onClick = onRemove) { Text(stringResource(R.string.action_remove), color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

/** What shows that the strips work: power, what is sent right now, the test patterns. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TestSection(device: DeviceUiState, session: Session, viewModel: DeviceViewModel) {
    val frame by viewModel.preview.collectAsStateWithLifecycle()
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth().toggleable(session.on == true, enabled = session.on != null, role = Role.Switch, onValueChange = viewModel::setOn),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.test_power), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(checked = session.on == true, onCheckedChange = null, enabled = session.on != null)
            }
            Text(stringResource(if (session.demo) R.string.test_preview_demo else R.string.test_preview_sent), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            StripPreview(frame)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TestPattern.entries.forEach { p ->
                    FilterChip(selected = device.pattern == p, onClick = { viewModel.setPattern(p.takeIf { device.pattern != p }) }, label = { Text(stringResource(p.labelRes())) })
                }
            }
            OutlinedButton(onClick = { viewModel.setPattern(null) }, enabled = device.pattern != null, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.test_stop_streaming)) }
            session.layout?.let { layout ->
                ScanFold(stringResource(R.string.test_layout)) { LayoutPreview(layout, frame) }
            }
        }
    }
}

/** The 2D or the 3D map: the scan as the next step while there is none, else open, scan again, delete. */
@Composable
private fun MapCard(
    in3D: Boolean,
    /** Null: not scanned. */
    map: MapSummary?,
    /** The room has no map at all: scanning is the next step. */
    next: Boolean,
    nameOf: (deviceId: String) -> String,
    onOpen: () -> Unit,
    onScan: () -> Unit,
    onShow: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        border = if (next || map?.fits == false) androidx.compose.foundation.BorderStroke(1.dp, Amber) else null,
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (in3D) RlIcons.Cube else RlIcons.Image, null, tint = if (next) Amber else MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                    Text(stringResource(if (in3D) R.string.nav_3d else R.string.nav_2d), style = MaterialTheme.typography.titleMedium)
                    val text = when {
                        map == null -> stringResource(if (in3D) R.string.scan_what_3d else R.string.scan_what_2d)
                        map.missing.isNotEmpty() -> stringResource(R.string.map_missing, map.missing.joinToString { nameOf(it) })
                        !map.fits -> stringResource(R.string.map_other_strips)
                        else -> stringResource(R.string.setup_map_found, map.found, map.total) +
                            if (map.views > 0) " · " + pluralStringResource(R.plurals.map3d_views, map.views, map.views) else ""
                    }
                    Text(text, style = MaterialTheme.typography.bodySmall, color = if (map?.fits == false) Amber else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (map?.fits == true) QualityBadge(qualityOf(map.found, map.total))
                if (map != null) IconButton(onClick = onDelete) { Icon(RlIcons.Delete, contentDescription = stringResource(if (in3D) R.string.map_delete_3d else R.string.map_delete_2d), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (map?.fits == true) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = onOpen, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.action_open), maxLines = 1) }
                    OutlinedButton(onClick = onScan, modifier = Modifier.weight(1f)) { Text(stringResource(if (in3D) R.string.scan_more_3d else R.string.scan_again_2d), maxLines = 1) }
                }
                onShow?.let { TextButton(onClick = it) { Text(stringResource(R.string.map_details_3d)) } }
            } else {
                val label: @Composable () -> Unit = {
                    Icon(RlIcons.Camera, null, Modifier.size(18.dp))
                    Text(stringResource(if (in3D) R.string.scan_3d else R.string.scan_2d), Modifier.padding(start = 8.dp))
                }
                if (next || map != null) Button(onClick = onScan, modifier = Modifier.fillMaxWidth()) { label() }
                else OutlinedButton(onClick = onScan, modifier = Modifier.fillMaxWidth()) { label() }
            }
        }
    }
}
