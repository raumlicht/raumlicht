package de.soerface.raumlicht.ui.rooms

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.soerface.raumlicht.BuildConfig
import de.soerface.raumlicht.data.DemoRooms
import de.soerface.raumlicht.rooms.Room
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.ui.LocalNetworkPermission
import de.soerface.raumlicht.ui.theme.Amber
import kotlinx.coroutines.launch

/** Start screen: the rooms, open one, create one, demo rooms. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomsRoute(
    roomsViewModel: RoomsViewModel,
    deviceViewModel: DeviceViewModel,
    onRoomSetup: (String) -> Unit,
    onFinder: (String?) -> Unit,
    /** Back to the room that is open (and playing). */
    onOpenCurrent: () -> Unit = {},
) {
    val data by roomsViewModel.rooms.collectAsStateWithLifecycle()
    val device by deviceViewModel.state.collectAsStateWithLifecycle()
    val playing by de.soerface.raumlicht.playlist.PlaybackBridge.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val (gate, denied) = rememberNetworkGate()
    var creating by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Room?>(null) }
    var deleting by remember { mutableStateOf<Room?>(null) }

    val open: (Room) -> Unit = { r ->
        if (device.session?.roomId == r.id && device.session?.soloDeviceId == null) onOpenCurrent()
        else if (r.devices.isEmpty()) onRoomSetup(r.id)
        else if (r.demo) deviceViewModel.openRoom(r.id)
        else gate { deviceViewModel.openRoom(r.id) }
    }

    val backup by roomsViewModel.backup.collectAsStateWithLifecycle()
    var backupMenu by remember { mutableStateOf(false) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) roomsViewModel.exportBackup(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) roomsViewModel.readBackup(uri)
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Raumlicht") },
            actions = {
                Box {
                    TextButton(onClick = { backupMenu = true }, enabled = !backup.busy) { Text("⋮", fontSize = 22.sp) }
                    DropdownMenu(expanded = backupMenu, onDismissRequest = { backupMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Export backup…") },
                            onClick = { backupMenu = false; exportLauncher.launch(roomsViewModel.backupFileName()) },
                        )
                        DropdownMenuItem(
                            text = { Text("Import backup…") },
                            onClick = { backupMenu = false; importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                        )
                    }
                }
            },
        )
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val rooms = data?.rooms.orEmpty()
            val now = playing
            if (now != null && device.session != null) {
                androidx.compose.material3.Surface(
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    androidx.compose.foundation.layout.Row(
                        Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Playing: ${now.title}", style = MaterialTheme.typography.titleSmall, maxLines = 1)
                            Text(device.session?.label ?: "", style = MaterialTheme.typography.bodySmall, maxLines = 1)
                        }
                        androidx.compose.material3.TextButton(onClick = onOpenCurrent) { Text("Open") }
                        androidx.compose.material3.TextButton(onClick = { deviceViewModel.stopOutput(); deviceViewModel.disconnect() }) { Text("Stop") }
                    }
                }
            }
            if (backup.busy) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp))
                Text("Backup…", style = MaterialTheme.typography.bodyMedium)
            }
            backup.message?.let { msg ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        msg,
                        color = if (backup.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { roomsViewModel.clearBackupMessage() }) { Text("OK") }
                }
            }
            if (data != null && rooms.isEmpty()) {
                Text("Welcome", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Group your WLED strips into rooms. A room's strips are mapped and played together; " +
                        "each strip can still be used on its own.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = { gate { onFinder(null) } }) { Text("Find WLED devices") }
            }
            rooms.forEachIndexed { i, r ->
                RoomCard(
                    room = r,
                    index = i,
                    last = data?.currentRoomId == r.id,
                    opening = device.loading && device.openingRoomId == r.id,
                    onOpen = { open(r) },
                    onSetup = { onRoomSetup(r.id) },
                    onRename = { renaming = r },
                    onDelete = { deleting = r },
                )
            }
            device.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (denied || (device.error != null && !LocalNetworkPermission.isGranted(context))) {
                Text(LocalNetworkPermission.DENIED, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { LocalNetworkPermission.openAppSettings(context) }) { Text("Open app settings") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { creating = true }) { Text("New room") }
                if (rooms.isNotEmpty()) OutlinedButton(onClick = { gate { onFinder(null) } }) { Text("Find devices") }
            }

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text("No strip at hand?", style = MaterialTheme.typography.titleMedium)
            Text(
                "Demo rooms simulate WLED strips inside the app, camera included.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                DemoRooms.all.forEach { r ->
                    OutlinedButton(onClick = { open(r) }, enabled = !device.loading) {
                        Text(
                            when {
                                r.id == DemoRooms.three.id -> "3D room"
                                r.devices.size == 1 -> "Demo: 1 strip"
                                else -> "Demo: ${r.devices.size} strips"
                            },
                        )
                    }
                }
            }
            Text(
                "The 3D room (a tree, a helix and a shelf) comes with a ready-made 3D map: try 3D effects and painting on the model.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (device.loading && device.openingRoomId in DemoRooms.all.map { it.id }) CircularProgressIndicator(Modifier.size(24.dp))
            Spacer(Modifier.size(24.dp))
            Text(
                "Version ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (creating) {
        NameDialog(
            title = "New room",
            initial = null,
            hint = "e.g. Living room",
            confirmLabel = "Create",
            onDismiss = { creating = false },
            onConfirm = { name ->
                creating = false
                scope.launch { onRoomSetup(roomsViewModel.createRoom(name)) }
            },
        )
    }
    renaming?.let { r ->
        NameDialog(
            title = "Rename room",
            initial = r.name,
            hint = r.label(),
            onDismiss = { renaming = null },
            onConfirm = { name -> roomsViewModel.renameRoom(r.id, name); renaming = null },
        )
    }
    backup.pending?.let { b ->
        val names = b.rooms?.rooms.orEmpty().mapIndexed { i, r -> r.label(i) }
        val date = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(b.manifest.createdAt))
        ConfirmDialog(
            title = "Import backup?",
            text = "Backup of $date (version ${b.manifest.appVersion.ifBlank { "?" }}): " +
                (if (names.isEmpty()) "no rooms" else "${names.size} room${if (names.size == 1) "" else "s"} (${names.joinToString(", ")})") +
                ", ${b.mapCount} calibrated map${if (b.mapCount == 1) "" else "s"}.\n\n" +
                "This replaces all rooms, maps, paintings, paths, presets, colours and settings in this app. " +
                "The app restarts afterwards.",
            confirmLabel = "Replace and restart",
            onDismiss = { roomsViewModel.cancelImport() },
            onConfirm = {
                deviceViewModel.stopOutput()
                deviceViewModel.disconnect()
                roomsViewModel.importBackup { restartApp(context) }
            },
        )
    }
    deleting?.let { r ->
        ConfirmDialog(
            title = "Delete ${r.label()}?",
            text = "The room, its list of devices, its map and its painting are deleted. The WLED devices themselves are not changed.",
            confirmLabel = "Delete",
            onDismiss = { deleting = null },
            onConfirm = { roomsViewModel.deleteRoom(r.id); deleting = null },
        )
    }
}

/** Starts the app anew in a fresh process (after an import, everything in memory is stale). */
private fun restartApp(context: android.content.Context) {
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
    context.startActivity(android.content.Intent.makeRestartActivityTask(intent.component))
    Runtime.getRuntime().exit(0)
}

@Composable
private fun RoomCard(
    room: Room,
    index: Int,
    last: Boolean,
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
        Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(room.label(index), style = MaterialTheme.typography.titleMedium, color = if (last) Amber else MaterialTheme.colorScheme.onSurface)
                val n = room.devices.size
                Text(
                    when (n) {
                        0 -> "No devices yet: tap to add"
                        1 -> "1 strip" + if (room.ledCount > 0) " · ${room.ledCount} LEDs" else ""
                        else -> "$n strips" + if (room.ledCount > 0) " · ${room.ledCount} LEDs" else ""
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (n > 0) Text(
                    room.devices.joinToString(", ") { it.label },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (opening) CircularProgressIndicator(Modifier.padding(end = 8.dp).size(24.dp)) // padding first: a square spinner turns around its centre
            Box {
                TextButton(onClick = { menu = true }) { Text("⋮", fontSize = 22.sp) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Strips") }, onClick = { menu = false; onSetup() })
                    DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}
