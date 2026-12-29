package de.soerface.raumlicht.ui.rooms

import de.soerface.raumlicht.ui.common.BannerKind
import de.soerface.raumlicht.ui.common.StatusBanner
import de.soerface.raumlicht.ui.common.friendlyError
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.core.net.toUri
import android.widget.Toast
import androidx.compose.material3.IconButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.Icon
import de.soerface.raumlicht.ui.theme.RlIcons
import de.soerface.raumlicht.R
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.soerface.raumlicht.discovery.FoundVia
import de.soerface.raumlicht.discovery.NetKind
import de.soerface.raumlicht.discovery.RangeInput
import de.soerface.raumlicht.discovery.ScanPlan
import de.soerface.raumlicht.discovery.VpnHint
import de.soerface.raumlicht.rooms.Mac
import de.soerface.raumlicht.ui.DeviceStatus
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.ui.theme.Amber

/**
 * The WLED finder: searches the phone's networks (mDNS and a sweep of each), lists everything found, adds
 * the chosen ones to room [roomId] (null: a new room is created with the first one).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FinderRoute(
    roomId: String?,
    /** Name of the room that is created with the first device ([roomId] null). */
    newName: String?,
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
    // a WLED access point the finder connected to stays while the finder shows (and a little longer)
    DisposableEffect(Unit) {
        roomsViewModel.apHoldFinder()
        onDispose { roomsViewModel.apReleaseFinder() }
    }
    val room = target?.let { data?.room(it) }
    val add: (String, de.soerface.raumlicht.wled.WledInfo?) -> Unit = { h, info ->
        roomsViewModel.addDevice(target, h, info, newName = newName) { id ->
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
                        Text(stringResource(R.string.home_find_devices))
                        Text(
                            stringResource(R.string.finder_adding_to, room?.let { roomLabel(it, data?.rooms?.indexOf(it) ?: 0) } ?: newName ?: stringResource(R.string.finder_new_room)),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    if (finder.scanning) TextButton(onClick = roomsViewModel::stopScan) { Text(stringResource(R.string.action_stop)) }
                    else TextButton(onClick = roomsViewModel::scan) { Icon(RlIcons.Refresh, null, Modifier.size(18.dp)); Text(stringResource(R.string.finder_scan_again), Modifier.padding(start = 6.dp)) }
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
            Text(
                when {
                    finder.scanning -> pluralStringResource(R.plurals.finder_searching, finder.total, finder.total)
                    finder.found.isEmpty() -> stringResource(R.string.finder_none)
                    else -> pluralStringResource(R.plurals.finder_found, finder.found.size, finder.found.size)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // one block per network: its row (range, progress, hints), directly under it what was found there
            val blocks = FinderBlocks.of(finder) { f -> roomsViewModel.savedAs(data, f)?.second?.label ?: f.info.name }
            val onAddUsb: (de.soerface.raumlicht.wled.WledInfo, String?) -> Unit = { info, roomId ->
                roomsViewModel.addUsbDevice(roomId ?: target, info, newName) { id -> if (target == null) { target = id; onRoomCreated(id) } }
            }
            blocks.forEach { b ->
                BlockCard {
                    when (b) {
                        is FinderBlock.Network -> {
                            b.rows.forEach { n -> NetworkRow(n, finder.scanning) }
                            b.hint?.let { h -> VpnHintRow(h) }
                            b.devices.forEach { f -> FoundRow(f, finder, roomsViewModel, deviceViewModel, data, busy, blinkingHost, device.blinking, add) }
                        }
                        FinderBlock.Usb -> UsbFinderSection(roomsViewModel, deviceViewModel, data, busy, onAddUsb)
                        is FinderBlock.Other -> {
                            Text(stringResource(R.string.finder_other_devices), style = MaterialTheme.typography.labelMedium)
                            b.devices.forEach { f -> FoundRow(f, finder, roomsViewModel, deviceViewModel, data, busy, blinkingHost, device.blinking, add) }
                        }
                    }
                }
            }
            finder.error?.let { Text(it, color = Amber, style = MaterialTheme.typography.bodySmall) }

            if (finder.found.isNotEmpty()) {
                Text(
                    stringResource(R.string.finder_which_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = { roomsViewModel.stopScan(); onIdentify(target) },
                    enabled = finder.found.any { it.info.leds.count > 0 },
                    modifier = Modifier.fillMaxWidth(),
                ) { Icon(RlIcons.Camera, null, Modifier.size(18.dp)); Text(stringResource(R.string.roomsetup_identify), Modifier.padding(start = 8.dp)) }
            }

            WledApSection(roomsViewModel, joined = finder.wledAp, expandedAtFirst = !finder.scanning && finder.found.isEmpty())

            if (!finder.scanning) {
                SearchFurther(
                    finder.more,
                    expandedAtFirst = finder.found.isEmpty() || finder.vpnHints.any { !it.overMobileData },
                    suggestion = finder.vpnHints.firstOrNull { !it.overMobileData }?.suggestion,
                    onMore = roomsViewModel::scanMore, onRange = roomsViewModel::scanRange)
            }

            Text(stringResource(R.string.finder_enter_address), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text(stringResource(R.string.roomsetup_host)) },
                    placeholder = { Text("192.168.1.50") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add(host, null) }),
                    modifier = Modifier.weight(1f).keepInViewWithKeyboard(),
                )
                Button(onClick = { add(host, null) }, enabled = host.isNotBlank() && !busy) {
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
                        onAction = {
                            m.retryHost?.let { h -> roomsViewModel.addDevice(target, h, evenIfOffline = true, newName = newName) { id -> if (target == null) { target = id; onRoomCreated(id) } } }
                        },
                    )
                } else Text(m.text, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (room != null) {
                TextButton(onClick = { roomsViewModel.stopScan(); onBack() }) { Text(stringResource(R.string.action_done)) }
            }
        }
    }
}

/** A block of the finder: a network (or USB) and what was found there. */
@Composable
private fun BlockCard(content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            content()
        }
    }
}

/** A device found on the network: Blink, Add (or "use over network"), and where it is. */
@Composable
private fun FoundRow(
    f: de.soerface.raumlicht.discovery.FoundDevice,
    finder: FinderState,
    roomsViewModel: RoomsViewModel,
    deviceViewModel: DeviceViewModel,
    data: de.soerface.raumlicht.rooms.RoomsData?,
    busy: Boolean,
    blinkingHost: String?,
    sessionBlinking: String?,
    add: (String, de.soerface.raumlicht.wled.WledInfo?) -> Unit,
) {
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
    DeviceRow(status, highlight = blinking || sessionBlinking == saved?.second?.id) {
        IconButton(
            onClick = {
                if (inSession) deviceViewModel.blink(saved.second.id)
                else roomsViewModel.blink(f.host, f.info.leds.count, f.info.leds.rgbw)
            },
            enabled = !blinking && blinkingHost == null,
        ) { Icon(RlIcons.Blink, contentDescription = stringResource(R.string.action_blink_strip, status.label), tint = if (blinking) Amber else androidx.compose.ui.graphics.Color.Unspecified) }
        // a WLED on an access point: only while the phone's default network is that AP. The
        // browser cannot use the app's own request, and elsewhere 4.3.2.1 is on the internet
        val apOwn by roomsViewModel.apState.collectAsStateWithLifecycle()
        val reachable = remember(apOwn, f, finder.scanning) { roomsViewModel.webUiReachable(f) }
        val webUi = de.soerface.raumlicht.wled.WledWebUi.url(f.host)?.takeIf { reachable }
        webUi?.let { url ->
            val context = LocalContext.current
            IconButton(onClick = {
                // the network may have changed since
                if (!roomsViewModel.webUiReachable(f)) {
                    Toast.makeText(context, R.string.finder_web_ui_ap, Toast.LENGTH_LONG).show()
                    return@IconButton
                }
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(context, R.string.finder_no_browser, Toast.LENGTH_SHORT).show()
                }
            }) { Icon(RlIcons.OpenInNew, contentDescription = stringResource(R.string.finder_open_web_ui, status.label)) }
        }
        if (saved == null) {
            TextButton(onClick = { add(f.host, f.info) }, enabled = !busy) { Text(stringResource(R.string.action_add)) }
        } else if (saved.second.usb) {
            TextButton(onClick = { roomsViewModel.useNetwork(saved.second.id, f.host) }, enabled = !busy) { Text(stringResource(R.string.finder_use_network)) }
        } else if (!saved.second.viaAp && de.soerface.raumlicht.discovery.WledAp.isApHost(f.host)) {
            // saved with its home address, found on its own AP: the address stays unless the user switches
            TextButton(onClick = { roomsViewModel.useNetwork(saved.second.id, f.host) }, enabled = !busy) { Text(stringResource(R.string.finder_use_ap)) }
        }
    }
    Text(
        listOfNotNull(
            saved?.let { (r, _) -> stringResource(R.string.finder_in_room, roomLabel(r, data?.rooms?.indexOf(r) ?: 0)) },
            f.mac?.let { stringResource(R.string.mac_address, Mac.pretty(it)) },
            stringResource(R.string.finder_via, f.via.map { it.label() }.joinToString()),
            finder.networkOf(f.network)?.let { n -> stringResource(R.string.finder_found_on, stringResource(R.string.finder_net, n.kind.label(), n.range)) },
            f.info.ver.takeIf { it.isNotBlank() }?.let { "WLED $it" },
        ).joinToString(" · "),
        style = MaterialTheme.typography.labelSmall,
        color = if (saved != null) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 22.dp, bottom = 4.dp),
    )
    finder.routeWarnings[f.key]?.let { w ->
        Text(
            if (w.kind != null && w.range != null) stringResource(R.string.finder_route_elsewhere, f.host, stringResource(R.string.finder_net, w.kind.label(), w.range))
            else stringResource(R.string.finder_route_elsewhere_unknown, f.host),
            style = MaterialTheme.typography.labelSmall,
            color = Amber,
            modifier = Modifier.padding(start = 22.dp, bottom = 4.dp),
        )
    }
}

/** One network of the search: what, how far, and a progress bar while it is swept. */
@Composable
private fun NetworkRow(n: NetworkProgress, scanning: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                stringResource(R.string.finder_net, n.kind.label(), n.range),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
            )
            if (n.blockedBy == null) Text(
                if (n.of != null) stringResource(R.string.finder_net_count_partial, n.probed, n.total, n.of)
                else stringResource(R.string.finder_net_count, n.probed, n.total),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        n.blockedBy?.let { b ->
            Text(
                when {
                    b.kind == NetKind.VPN -> stringResource(R.string.finder_net_blocked_vpn)
                    b.kind != null && b.range != null -> stringResource(R.string.finder_net_blocked, stringResource(R.string.finder_net, b.kind.label(), b.range))
                    else -> stringResource(R.string.finder_net_blocked_unknown)
                },
                style = MaterialTheme.typography.labelSmall,
                color = Amber,
            )
        }
        if (scanning && n.blockedBy == null && n.probed < n.total) {
            LinearProgressIndicator(progress = { if (n.total > 0) n.probed.toFloat() / n.total else 0f }, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** A connected VPN that is not swept: its address and what to do. */
@Composable
private fun VpnHintRow(h: VpnHint) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            stringResource(R.string.finder_net, stringResource(R.string.finder_kind_vpn), h.address ?: h.iface.orEmpty()),
            style = MaterialTheme.typography.labelMedium,
        )
        Text(
            stringResource(if (h.overMobileData) R.string.finder_vpn_mobile else R.string.finder_vpn_enter_range),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * "Search further": the rest of networks that were swept only in part, and a range of one's own
 * (CIDR or from-to). Open at once when nothing was found, else behind a button.
 */
@Composable
private fun SearchFurther(
    more: List<MoreOption>,
    expandedAtFirst: Boolean,
    /** Prefills the range field (a VPN's /24). */
    suggestion: String?,
    onMore: (String) -> Unit,
    onRange: (String) -> RangeInput.Result,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var range by rememberSaveable(suggestion) { mutableStateOf(suggestion.orEmpty()) }
    var error by remember { mutableStateOf<RangeInput.Result?>(null) }
    if (!expanded && !expandedAtFirst) {
        TextButton(onClick = { expanded = true }) { Text(stringResource(R.string.finder_more_open)) }
        return
    }
    Text(stringResource(R.string.finder_more_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
    Text(stringResource(R.string.finder_more_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    more.forEach { m ->
        OutlinedButton(onClick = { onMore(m.id) }, modifier = Modifier.fillMaxWidth()) {
            Text(pluralStringResource(R.plurals.finder_more_network, m.count, stringResource(R.string.finder_net, m.kind.label(), m.range), m.count))
        }
    }
    val submit = {
        val r = onRange(range)
        error = r.takeIf { it !is RangeInput.Ok }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = range,
            onValueChange = { range = it; error = null },
            label = { Text(stringResource(R.string.finder_range)) },
            placeholder = { Text("192.168.2.0/24") },
            singleLine = true,
            isError = error != null,
            supportingText = {
                Text(
                    when (val e = error) {
                        is RangeInput.TooLarge -> stringResource(R.string.finder_range_too_large, e.size, ScanPlan.CUSTOM_LIMIT)
                        RangeInput.Invalid -> stringResource(R.string.finder_range_invalid)
                        RangeInput.NoNetwork -> stringResource(R.string.finder_range_no_network)
                        else -> stringResource(R.string.finder_range_hint)
                    },
                )
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }),
            modifier = Modifier.weight(1f).keepInViewWithKeyboard(),
        )
        Button(onClick = submit, enabled = range.isNotBlank()) { Text(stringResource(R.string.finder_range_search)) }
    }
}

@Composable
private fun NetKind.label(): String = stringResource(
    when (this) {
        NetKind.WIFI -> R.string.finder_kind_wifi
        NetKind.ETHERNET -> R.string.finder_kind_ethernet
        NetKind.VPN -> R.string.finder_kind_vpn
        NetKind.HOTSPOT -> R.string.finder_kind_hotspot
        NetKind.TETHERING -> R.string.finder_kind_tethering
        NetKind.CUSTOM -> R.string.finder_kind_custom
        NetKind.WLED_AP -> R.string.finder_kind_wled_ap
    },
)

@Composable
private fun FoundVia.label(): String = when (this) {
    FoundVia.MDNS -> "mDNS"
    FoundVia.SWEEP -> stringResource(R.string.finder_via_scan)
    FoundVia.NODES -> stringResource(R.string.finder_via_nodes)
    FoundVia.MANUAL -> stringResource(R.string.finder_via_address)
}
