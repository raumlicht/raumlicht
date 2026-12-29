package de.soerface.raumlicht.ui.rooms

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.soerface.raumlicht.R
import de.soerface.raumlicht.data.DemoRooms
import de.soerface.raumlicht.rooms.Room
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.ui.LocalNetworkPermission
import de.soerface.raumlicht.ui.common.BannerKind
import de.soerface.raumlicht.ui.common.StatusBanner
import de.soerface.raumlicht.ui.common.friendlyError
import de.soerface.raumlicht.ui.theme.Amber
import de.soerface.raumlicht.ui.theme.RlIcons

/** Start: the rooms as cards (their strips, what plays, their 2D and 3D areas), "+", the demo rooms. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomsRoute(
    roomsViewModel: RoomsViewModel,
    deviceViewModel: DeviceViewModel,
    /** Local network access was refused. */
    denied: Boolean,
    /** The room's page. */
    onRoom: (String) -> Unit,
    onNewRoom: () -> Unit,
    /** The room's 2D or 3D area. */
    onArea: (roomId: String, in3D: Boolean) -> Unit,
    onScan: (roomId: String, in3D: Boolean) -> Unit,
) {
    val data by roomsViewModel.rooms.collectAsStateWithLifecycle()
    val maps by roomsViewModel.maps.collectAsStateWithLifecycle()
    val device by deviceViewModel.state.collectAsStateWithLifecycle()
    val playing by de.soerface.raumlicht.playlist.PlaybackBridge.status.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(data, device.session?.id) { roomsViewModel.refreshMaps() }

    val backup by roomsViewModel.backup.collectAsStateWithLifecycle()
    val rooms = data?.rooms.orEmpty()
    val empty = data != null && rooms.isEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.nav_rooms)) },
                actions = {
                    if (!empty) IconButton(onClick = onNewRoom) { Icon(RlIcons.Add, contentDescription = stringResource(R.string.home_add_room)) }
                },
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
            if (empty) Welcome(onNewRoom)
            rooms.forEachIndexed { i, r ->
                val session = device.session?.takeIf { it.roomId == r.id }
                val kinds = maps[r.id] ?: MapKinds()
                RoomCard(
                    room = r,
                    label = roomLabel(r, i),
                    maps = if (session != null && session.soloDeviceId == null) MapKinds(device.ledMap != null, device.ledMap3D != null) else kinds,
                    active = session != null,
                    playing = playing?.takeIf { session != null }?.title,
                    opening = device.loading && device.openingRoomId == r.id,
                    onRoom = { onRoom(r.id) },
                    onArea = { in3D -> onArea(r.id, in3D) },
                    onScan = { in3D -> onScan(r.id, in3D) },
                )
            }
            DemoSection(
                compact = !empty,
                enabled = !device.loading,
                loading = device.loading && device.openingRoomId in DemoRooms.all.map { it.id },
                onOpen = { r -> onArea(r.id, r.id == DemoRooms.three.id) },
            )
        }
    }
}

/** First start: what the app does and one clear action. */
@Composable
private fun Welcome(onSetup: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(vertical = 8.dp)) {
        Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.headlineMedium)
        Button(onClick = onSetup, modifier = Modifier.fillMaxWidth().height(56.dp)) {
            Icon(RlIcons.Add, null, Modifier.size(18.dp))
            Text(stringResource(R.string.welcome_setup), Modifier.padding(start = 8.dp))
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

/** Starts the app anew in a fresh process (after an import, everything in memory is stale). */
internal fun restartApp(context: android.content.Context) {
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
    context.startActivity(android.content.Intent.makeRestartActivityTask(intent.component))
    Runtime.getRuntime().exit(0)
}

/** A room: a tap opens its page, the buttons its areas (or the scan that is still missing). */
@Composable
private fun RoomCard(
    room: Room,
    label: String,
    maps: MapKinds,
    /** This room is connected. */
    active: Boolean,
    playing: String?,
    opening: Boolean,
    onRoom: () -> Unit,
    onArea: (Boolean) -> Unit,
    onScan: (Boolean) -> Unit,
) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onRoom),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(start = 16.dp, top = 14.dp, bottom = 8.dp, end = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val n = room.devices.size
                    Text(
                        playing ?: if (n == 0) stringResource(R.string.home_room_no_devices) else pluralStringResource(R.plurals.strips_count, n, n),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (playing != null) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (opening) CircularProgressIndicator(Modifier.padding(horizontal = 8.dp).size(24.dp))
                else if (active) ActiveBadge()
                Icon(RlIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
            }
            if (room.devices.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                // (with only a 3D map, 2D shows that one from the front)
                AreaButton(false, maps.flat || maps.space, maps.flat || maps.space, onArea, onScan, Modifier.weight(1f))
                AreaButton(true, maps.space, maps.flat || maps.space, onArea, onScan, Modifier.weight(1f))
            }
        }
    }
}

/** The way into an area, or to its scan while the map is missing (outlined once the room has the other one). */
@Composable
private fun AreaButton(in3D: Boolean, scanned: Boolean, anyMap: Boolean, onArea: (Boolean) -> Unit, onScan: (Boolean) -> Unit, modifier: Modifier) {
    val content: @Composable () -> Unit = {
        Icon(if (!scanned) RlIcons.Camera else if (in3D) RlIcons.Cube else RlIcons.Image, null, Modifier.size(18.dp))
        Text(
            stringResource(if (scanned) (if (in3D) R.string.nav_3d else R.string.nav_2d) else if (in3D) R.string.scan_3d else R.string.scan_2d),
            maxLines = 1,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
    val padding = PaddingValues(horizontal = 8.dp)
    if (scanned || !anyMap) FilledTonalButton(onClick = { if (scanned) onArea(in3D) else onScan(in3D) }, modifier = modifier, contentPadding = padding) { content() }
    else androidx.compose.material3.OutlinedButton(onClick = { onScan(in3D) }, modifier = modifier, contentPadding = padding) { content() }
}

/** The room is connected. */
@Composable
internal fun ActiveBadge() {
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        Text(stringResource(R.string.room_active), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
    }
}
