package de.soerface.raumlicht.ui.rooms

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.soerface.raumlicht.discovery.FoundVia
import de.soerface.raumlicht.rooms.Mac
import de.soerface.raumlicht.ui.DeviceStatus
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.ui.theme.Amber

/**
 * The WLED finder: scans the current Wi-Fi (mDNS and the own /24), lists everything found, adds
 * the chosen ones to room [roomId] (null: a new room is created with the first one).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FinderRoute(
    roomId: String?,
    roomsViewModel: RoomsViewModel,
    deviceViewModel: DeviceViewModel,
    onBack: () -> Unit,
    /** A device was added to a room that did not exist before. */
    onRoomCreated: (String) -> Unit,
    /** Camera identify over the found devices, adding to room (the argument, null: a new one). */
    onIdentify: (String?) -> Unit,
) {
    val finder by roomsViewModel.finderState.collectAsStateWithLifecycle()
    val data by roomsViewModel.rooms.collectAsStateWithLifecycle()
    val message by roomsViewModel.message.collectAsStateWithLifecycle()
    val busy by roomsViewModel.busy.collectAsStateWithLifecycle()
    val blinkingHost by roomsViewModel.blinking.collectAsStateWithLifecycle()
    val device by deviceViewModel.state.collectAsStateWithLifecycle()
    var target by rememberSaveable { mutableStateOf(roomId) }
    var host by rememberSaveable { mutableStateOf("") }
    BackHandler {
        roomsViewModel.stopScan()
        onBack()
    }
    LaunchedEffect(Unit) {
        roomsViewModel.clearMessage()
        roomsViewModel.scan()
    }
    val room = target?.let { data?.room(it) }
    val add: (String, de.soerface.raumlicht.wled.WledInfo?) -> Unit = { h, info ->
        roomsViewModel.addDevice(target, h, info) { id ->
            if (target == null) {
                target = id
                onRoomCreated(id)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Find WLED devices")
                        Text(
                            "Adding to " + (room?.label(data?.rooms?.indexOf(room) ?: 0) ?: "a new room"),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    if (finder.scanning) TextButton(onClick = roomsViewModel::stopScan) { Text("Stop") }
                    else TextButton(onClick = roomsViewModel::scan) { Text("Scan again") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (finder.scanning) {
                LinearProgressIndicator(
                    progress = { if (finder.total > 0) finder.probed.toFloat() / finder.total else 0f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(
                when {
                    finder.scanning -> "Searching ${finder.network ?: "the network"} (mDNS and ${finder.total} addresses)…"
                    finder.found.isEmpty() -> "No WLED found on ${finder.network ?: "this network"}. Is the phone on the same Wi-Fi?"
                    else -> "Found ${finder.found.size} WLED device${if (finder.found.size == 1) "" else "s"} on ${finder.network ?: "this network"}."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            finder.error?.let { Text(it, color = Amber, style = MaterialTheme.typography.bodySmall) }

            if (finder.found.isNotEmpty()) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        finder.found.forEach { f ->
                            val saved = roomsViewModel.savedAs(data, f)
                            val status = DeviceStatus(
                                deviceId = f.key,
                                label = saved?.second?.label ?: f.info.name.ifBlank { f.host },
                                host = f.host,
                                online = true,
                                info = f.info,
                                ledCount = f.info.leds.count,
                                rgbw = f.info.leds.rgbw,
                                live = f.info.live,
                            )
                            val blinking = blinkingHost == f.host
                            val inSession = saved != null && deviceViewModel.isStreamingTo(saved.second.id)
                            DeviceRow(status, highlight = blinking || device.blinking == saved?.second?.id) {
                                TextButton(
                                    onClick = {
                                        if (inSession) deviceViewModel.blink(saved!!.second.id)
                                        else roomsViewModel.blink(f.host, f.info.leds.count, f.info.leds.rgbw)
                                    },
                                    enabled = !blinking && blinkingHost == null,
                                ) { Text("Blink") }
                                if (saved == null) {
                                    TextButton(onClick = { add(f.host, f.info) }, enabled = !busy) { Text("Add") }
                                }
                            }
                            Text(
                                listOfNotNull(
                                    saved?.let { (r, _) -> "In ${r.label(data?.rooms?.indexOf(r) ?: 0)}" },
                                    f.mac?.let { "MAC ${Mac.pretty(it)}" },
                                    "via " + f.via.joinToString { it.label() },
                                    f.info.ver.takeIf { it.isNotBlank() }?.let { "WLED $it" },
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (saved != null) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 22.dp, bottom = 4.dp),
                            )
                        }
                    }
                }
                Text(
                    "Not sure which is which? Tap Blink and watch the strips, or let the camera tell them apart.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = { roomsViewModel.stopScan(); onIdentify(target) },
                    enabled = finder.found.any { it.info.leds.count > 0 },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Which is where? (camera)") }
            }

            Text("Or enter an address", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Host or IP") },
                    placeholder = { Text("192.168.1.50") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add(host, null) }),
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { add(host, null) }, enabled = host.isNotBlank() && !busy) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Add")
                }
            }
            message?.let { m ->
                Text(m.text, color = if (m.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                m.retryHost?.let { h ->
                    TextButton(onClick = {
                        roomsViewModel.addDevice(target, h, evenIfOffline = true) { id -> if (target == null) { target = id; onRoomCreated(id) } }
                    }) { Text("Add anyway") }
                }
            }
            if (room != null) {
                TextButton(onClick = { roomsViewModel.stopScan(); onBack() }) { Text("Done") }
            }
        }
    }
}

private fun FoundVia.label(): String = when (this) {
    FoundVia.MDNS -> "mDNS"
    FoundVia.SWEEP -> "scan"
    FoundVia.NODES -> "WLED node list"
    FoundVia.MANUAL -> "address"
}
