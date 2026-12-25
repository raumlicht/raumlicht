package de.soerface.raumlicht.ui.rooms

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.soerface.raumlicht.data.DemoRooms
import de.soerface.raumlicht.rooms.Room
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.ui.LocalNetworkPermission
import de.soerface.raumlicht.ui.theme.Amber
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import de.soerface.raumlicht.R
import de.soerface.raumlicht.ui.common.BannerKind
import de.soerface.raumlicht.ui.common.StatusBanner
import de.soerface.raumlicht.ui.common.friendlyError
import de.soerface.raumlicht.ui.theme.RlIcons
import kotlinx.coroutines.launch

/** Start screen: the rooms as cards (map, what plays), add a room, demo rooms, a mini player. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomsRoute(
    roomsViewModel: RoomsViewModel,
    deviceViewModel: DeviceViewModel,
    onRoomSetup: (String) -> Unit,
    onFinder: (String?) -> Unit,
    /** Back to the room that is open (and playing). */
    onOpenCurrent: () -> Unit = {},
    onSettings: () -> Unit = {},
) {
    val data by roomsViewModel.rooms.collectAsStateWithLifecycle()
    val maps by roomsViewModel.maps.collectAsStateWithLifecycle()
    val device by deviceViewModel.state.collectAsStateWithLifecycle()
    val playing by de.soerface.raumlicht.playlist.PlaybackBridge.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val (gate, denied) = rememberNetworkGate()
    var creating by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Room?>(null) }
    var deleting by remember { mutableStateOf<Room?>(null) }
    LaunchedEffect(data) { roomsViewModel.refreshMaps() }

    val open: (Room) -> Unit = { r ->
        if (device.session?.roomId == r.id && device.session?.soloDeviceId == null) onOpenCurrent()
        else if (r.devices.isEmpty()) onRoomSetup(r.id)
        else if (r.demo) deviceViewModel.openRoom(r.id)
        else gate { deviceViewModel.openRoom(r.id) }
    }
    val backup by roomsViewModel.backup.collectAsStateWithLifecycle()
    val rooms = data?.rooms.orEmpty()
    val empty = data != null && rooms.isEmpty()
    val now = playing?.takeIf { device.session != null }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    IconButton(onClick = onSettings) { Icon(RlIcons.Settings, contentDescription = stringResource(R.string.settings)) }
                },
            )
        },
        floatingActionButton = {
            if (!empty) ExtendedFloatingActionButton(
                onClick = { creating = true },
                icon = { Icon(RlIcons.Add, null) },
                text = { Text(stringResource(R.string.home_add_room)) },
            )
        },
        bottomBar = {
            if (now != null) MiniPlayer(
                title = now.title,
                room = device.session?.label.orEmpty(),
                onOpen = onOpenCurrent,
                onStop = { deviceViewModel.stopOutput(); deviceViewModel.disconnect() },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            backup.message?.let { msg ->
                StatusBanner(
                    if (backup.isError) BannerKind.ERROR else BannerKind.INFO,
                    title = msg,
                    action = stringResource(R.string.action_ok),
                    onAction = { roomsViewModel.clearBackupMessage() },
                )
            }
            device.error?.let { raw ->
                val e = friendlyError(raw)
                StatusBanner(
                    BannerKind.ERROR,
                    title = stringResource(e.title),
                    text = e.text?.let { stringResource(it) },
                    details = e.details,
                    action = if (denied || !LocalNetworkPermission.isGranted(context)) stringResource(R.string.action_app_settings) else null,
                    onAction = { LocalNetworkPermission.openAppSettings(context) },
                )
            }
            if (denied && device.error == null) {
                StatusBanner(
                    BannerKind.WARNING,
                    title = stringResource(R.string.err_permission),
                    text = stringResource(R.string.err_permission_hint),
                    action = stringResource(R.string.action_app_settings),
                    onAction = { LocalNetworkPermission.openAppSettings(context) },
                )
            }
            if (empty) {
                Welcome(onSetup = { creating = true }, onFinder = { gate { onFinder(null) } })
            }
            rooms.forEachIndexed { i, r ->
                RoomCard(
                    room = r,
                    label = roomLabel(r, i),
                    map = maps[r.id] ?: MapKind.NONE,
                    playing = now?.takeIf { device.session?.roomId == r.id }?.title,
                    opening = device.loading && device.openingRoomId == r.id,
                    onOpen = { open(r) },
                    onSetup = { onRoomSetup(r.id) },
                    onRename = { renaming = r },
                    onDelete = { deleting = r },
                )
            }
            if (!empty && data != null) {
                TextButton(onClick = { gate { onFinder(null) } }) {
                    Icon(RlIcons.Search, null, Modifier.size(18.dp))
                    Text(stringResource(R.string.home_find_devices), Modifier.padding(start = 8.dp))
                }
            }
            DemoSection(
                compact = !empty,
                enabled = !device.loading,
                loading = device.loading && device.openingRoomId in DemoRooms.all.map { it.id },
                onOpen = open,
            )
            Spacer(Modifier.height(if (empty) 16.dp else 88.dp)) // room for the FAB
        }
    }

    if (creating) {
        NameDialog(
            title = stringResource(R.string.home_new_room),
            initial = null,
            hint = stringResource(R.string.home_new_room_hint),
            confirmLabel = stringResource(R.string.action_create),
            onDismiss = { creating = false },
            onConfirm = { name ->
                creating = false
                scope.launch { onRoomSetup(roomsViewModel.createRoom(name)) }
            },
        )
    }
    renaming?.let { r ->
        NameDialog(
            title = stringResource(R.string.home_rename_room),
            initial = r.name,
            hint = roomLabel(r, rooms.indexOf(r)),
            onDismiss = { renaming = null },
            onConfirm = { name -> roomsViewModel.renameRoom(r.id, name); renaming = null },
        )
    }
    deleting?.let { r ->
        ConfirmDialog(
            title = stringResource(R.string.home_delete_room, roomLabel(r, rooms.indexOf(r))),
            text = stringResource(R.string.home_delete_room_text),
            confirmLabel = stringResource(R.string.action_delete),
            onDismiss = { deleting = null },
            onConfirm = { roomsViewModel.deleteRoom(r.id); deleting = null },
        )
    }
}

/** First start: what the app does, one clear action; finding devices as a second way. */
@Composable
private fun Welcome(onSetup: () -> Unit, onFinder: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
        Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.welcome_text), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = onSetup, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Icon(RlIcons.Add, null, Modifier.size(18.dp))
            Text(stringResource(R.string.welcome_setup), Modifier.padding(start = 8.dp))
        }
        Text(
            stringResource(R.string.welcome_needs),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        TextButton(onClick = onFinder, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text(stringResource(R.string.welcome_find_first))
        }
    }
}

/** The demo rooms: a card with three buttons (on the first start) or a single row under the rooms. */
@Composable
private fun DemoSection(compact: Boolean, enabled: Boolean, loading: Boolean, onOpen: (Room) -> Unit) {
    var open by rememberSaveable { mutableStateOf(!compact) }
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(4.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable { open = !open }.padding(12.dp),
            ) {
                Icon(RlIcons.Labs, null, tint = Amber, modifier = Modifier.size(28.dp))
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(stringResource(R.string.demo_title), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.demo_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (loading) CircularProgressIndicator(Modifier.padding(end = 8.dp).size(20.dp))
                Icon(if (open) RlIcons.ExpandLess else RlIcons.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (open) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    DemoRooms.all.forEach { r ->
                        FilledTonalButton(onClick = { onOpen(r) }, enabled = enabled, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) {
                            if (r.id == DemoRooms.three.id) Icon(RlIcons.Cube, null, Modifier.size(16.dp).padding(end = 2.dp))
                            Text(
                                when {
                                    r.id == DemoRooms.three.id -> stringResource(R.string.demo_3d)
                                    else -> pluralStringResource(R.plurals.strips_count, r.devices.size, r.devices.size)
                                },
                                maxLines = 1,
                            )
                        }
                    }
                }
                Text(
                    stringResource(R.string.demo_3d_text),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
}

/** What plays, at the bottom of the start screen: open its room or stop it. */
@Composable
private fun MiniPlayer(title: String, room: String, onOpen: () -> Unit, onStop: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp).clickable(onClick = onOpen),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp)) {
                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(40.dp)) {
                    Box(contentAlignment = Alignment.Center) { Icon(RlIcons.Effects, null, tint = Amber) }
                }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(room, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onOpen) { Icon(RlIcons.OpenInFull, contentDescription = stringResource(R.string.action_open)) }
                IconButton(onClick = onStop) { Icon(RlIcons.Stop, contentDescription = stringResource(R.string.action_stop)) }
            }
        }
    }
}

/** Starts the app anew in a fresh process (after an import, everything in memory is stale). */
internal fun restartApp(context: android.content.Context) {
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
    context.startActivity(android.content.Intent.makeRestartActivityTask(intent.component))
    Runtime.getRuntime().exit(0)
}

@Composable
private fun RoomCard(
    room: Room,
    label: String,
    map: MapKind,
    playing: String?,
    opening: Boolean,
    onOpen: () -> Unit,
    onSetup: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onOpen),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(Modifier.padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.size(56.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        when (map) { MapKind.SPACE -> RlIcons.Cube; MapKind.FLAT -> RlIcons.Room; MapKind.NONE -> RlIcons.Strip },
                        null,
                        tint = if (playing != null) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            Column(Modifier.weight(1f).padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val n = room.devices.size
                Text(
                    if (n == 0) stringResource(R.string.home_room_no_devices)
                    else pluralStringResource(R.plurals.strips_count, n, n) + " · " + stringResource(
                        when (map) { MapKind.SPACE -> R.string.home_map_3d; MapKind.FLAT -> R.string.home_map_2d; MapKind.NONE -> R.string.home_map_none },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (playing != null) Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.padding(top = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)) {
                        Icon(RlIcons.Play, null, Modifier.size(14.dp), tint = Amber)
                        Text(playing, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp))
                    }
                }
            }
            if (opening) CircularProgressIndicator(Modifier.padding(end = 8.dp).size(24.dp)) // padding first: a square spinner turns around its centre
            Box {
                IconButton(onClick = { menu = true }) { Icon(RlIcons.More, contentDescription = stringResource(R.string.action_more)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.setup_edit_strips)) }, leadingIcon = { Icon(RlIcons.Strip, null) }, onClick = { menu = false; onSetup() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.action_rename)) }, leadingIcon = { Icon(RlIcons.Edit, null) }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.action_delete)) }, leadingIcon = { Icon(RlIcons.Delete, null) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}
