package de.soerface.raumlicht.ui.rooms

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.soerface.raumlicht.R
import de.soerface.raumlicht.discovery.FoundDevice
import de.soerface.raumlicht.discovery.FoundVia
import de.soerface.raumlicht.discovery.NetKind
import de.soerface.raumlicht.discovery.RangeInput
import de.soerface.raumlicht.discovery.ScanPlan
import de.soerface.raumlicht.discovery.VpnHint
import de.soerface.raumlicht.discovery.WledAp
import de.soerface.raumlicht.discovery.WledApConnector
import de.soerface.raumlicht.rooms.Mac
import de.soerface.raumlicht.rooms.RoomsData
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.ui.common.BannerKind
import de.soerface.raumlicht.ui.common.StatusBanner
import de.soerface.raumlicht.ui.common.friendlyError
import de.soerface.raumlicht.ui.common.keepInViewWithKeyboard
import de.soerface.raumlicht.ui.map.SectionHeader
import de.soerface.raumlicht.ui.theme.Amber
import de.soerface.raumlicht.ui.theme.RlIcons
import de.soerface.raumlicht.usb.UsbState
import kotlinx.coroutines.delay

/**
 * "Find strips": searches the phone's networks (mDNS and a sweep of each) and the USB cable, one
 * block per network with its strips directly under it. Tick the strips, then add them all with
 * the button at the bottom to room [roomId] (null: a new one, created then). "Not listed?" has
 * every other way to a strip.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FinderRoute(
    roomId: String?,
    /** Name of the room that is created with the strips ([roomId] null). */
    newName: String?,
    roomsViewModel: RoomsViewModel,
    deviceViewModel: DeviceViewModel,
    onClose: () -> Unit,
    /** The strips were added to this room. */
    onAdded: (String) -> Unit,
    /** Camera identify over the found strips; it ticks them, too. */
    onIdentify: () -> Unit,
) {
    val finder by roomsViewModel.finderState.collectAsStateWithLifecycle()
    val data by roomsViewModel.rooms.collectAsStateWithLifecycle()
    val message by roomsViewModel.message.collectAsStateWithLifecycle()
    val busy by roomsViewModel.busy.collectAsStateWithLifecycle()
    val picks by roomsViewModel.picks.collectAsStateWithLifecycle()
    val usb by roomsViewModel.usbEntries.collectAsStateWithLifecycle()
    val ap by roomsViewModel.apState.collectAsStateWithLifecycle()
    var unfolded by rememberSaveable { mutableStateOf<String?>(null) }
    var way by rememberSaveable { mutableStateOf<String?>(null) }
    var started by rememberSaveable { mutableStateOf(false) }
    val close = {
        roomsViewModel.stopScan()
        onClose()
    }
    BackHandler(onBack = close)
    LaunchedEffect(Unit) {
        // back from the camera (or rotated): what was found and ticked is still there
        if (!started || (!finder.scanning && finder.networks.isEmpty() && finder.found.isEmpty())) roomsViewModel.startFinder()
        started = true
        // plug and unplug come as broadcasts; this catches one that was missed
        while (true) {
            roomsViewModel.usbRefresh()
            delay(2_000)
        }
    }
    // a WLED access point the finder connected to stays while the finder shows (and a little longer)
    DisposableEffect(Unit) {
        roomsViewModel.apHoldFinder()
        onDispose { roomsViewModel.apReleaseFinder() }
    }

    val room = roomId?.let { data?.room(it) }
    // one block per network: its row (range, progress, hints), directly under it what was found there
    val blocks = FinderBlocks.of(finder) { f -> roomsViewModel.savedAs(data, f)?.second?.label ?: f.info.name }
    val pickable = remember(ap, finder.found, finder.scanning, data) { finder.found.filter { roomsViewModel.savedAs(data, it) == null && roomsViewModel.canPick(it) }.map { it.key }.toSet() }
    val listed = blocks.flatMap { b ->
        when (b) {
            is FinderBlock.Network -> b.devices.filter { it.key in pickable }.map(FinderPick::of)
            is FinderBlock.Other -> b.devices.filter { it.key in pickable }.map(FinderPick::of)
            FinderBlock.Usb -> usb.mapNotNull { e -> (e.state as? UsbState.Ready)?.let { s -> s.mac?.takeIf { data?.findByMac(it) == null }?.let { FinderPick.usb(it, s.info) } } }
        }
    }
    val savedPick: (FinderPick) -> Boolean = { data?.savedAs(Mac.normalize(it.info.mac), it.host) != null }
    val chosen = FinderPicks.current(picks, listed, savedPick)
    val unlisted = FinderPicks.unlisted(picks, listed, savedPick)
    val nothing = !finder.scanning && finder.found.isEmpty() && usb.isEmpty()
    val rows = FinderRows(finder, roomsViewModel, deviceViewModel, data, busy, chosen.mapTo(HashSet()) { it.key }, pickable, unfolded) { unfolded = if (unfolded == it) null else it }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = close) { Icon(RlIcons.Close, contentDescription = stringResource(R.string.action_close)) } },
                title = {
                    Column {
                        Text(stringResource(R.string.finder_title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            stringResource(R.string.finder_for_room, room?.let { roomLabel(it, data?.rooms?.indexOf(it) ?: 0) } ?: newName ?: stringResource(R.string.finder_new_room)),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    if (finder.scanning) TextButton(onClick = roomsViewModel::stopScan) { Text(stringResource(R.string.action_stop)) }
                    else IconButton(onClick = roomsViewModel::scan) { Icon(RlIcons.Refresh, contentDescription = stringResource(R.string.finder_scan_again)) }
                },
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    message?.let { m -> Message(m) { h -> roomsViewModel.addDevice(roomId, h, newName = newName, onAdded = onAdded) } }
                    Button(
                        onClick = { roomsViewModel.stopScan(); roomsViewModel.addPicks(roomId, chosen, newName, onAdded) },
                        enabled = chosen.isNotEmpty() && !busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Text(if (chosen.isEmpty()) stringResource(R.string.finder_choose) else pluralStringResource(R.plurals.finder_add_strips, chosen.size, chosen.size))
                    }
                }
            }
        },
    ) { padding ->
        Column(
            // the keyboard (IME) shrinks the scroll area, so a focused field can be scrolled into view;
            // consumeWindowInsets: the bars in [padding] are not counted again under the IME
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                when {
                    finder.scanning -> pluralStringResource(R.plurals.finder_searching, finder.total, finder.total)
                    nothing -> stringResource(R.string.finder_none)
                    else -> pluralStringResource(R.plurals.finder_found, finder.found.size, finder.found.size)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            finder.error?.let { Text(it, color = Amber, style = MaterialTheme.typography.bodySmall) }
            val vpnRange = finder.vpnHints.firstOrNull { !it.overMobileData }?.suggestion
            val ways: @Composable () -> Unit = {
                Ways(
                    open = way ?: when {
                        ap !is WledApConnector.State.Idle -> WAY_AP
                        vpnRange != null && !finder.scanning -> WAY_RANGE
                        else -> null
                    },
                    onOpen = { way = it },
                    finder = finder, roomsViewModel = roomsViewModel, vpnRange = vpnRange, busy = busy, noUsb = usb.isEmpty(),
                    onIdentify = { roomsViewModel.stopScan(); onIdentify() }.takeIf { finder.found.any { it.info.leds.count > 0 } },
                    onAddress = { h, listed -> roomsViewModel.lookUp(h, roomId, listed) },
                )
            }
            if (nothing) ways()
            blocks.forEach { b ->
                when (b) {
                    is FinderBlock.Network -> BlockCard {
                        b.rows.forEach { n -> NetworkRow(n, finder.scanning) }
                        b.hint?.let { h -> VpnHintRow(h) }
                        b.devices.forEach { f -> FoundRow(f, rows) }
                    }
                    // nothing plugged in: "Not listed?" says how
                    FinderBlock.Usb -> if (usb.isNotEmpty()) BlockCard { UsbFinderSection(usb, rows) }
                    is FinderBlock.Other -> BlockCard {
                        Text(stringResource(R.string.finder_other_devices), style = MaterialTheme.typography.labelMedium)
                        b.devices.forEach { f -> FoundRow(f, rows) }
                    }
                }
            }
            if (unlisted.isNotEmpty()) BlockCard {
                Text(stringResource(R.string.finder_picked_before), style = MaterialTheme.typography.labelMedium)
                unlisted.forEach { p ->
                    PickRow(p.label, p.info.leds.count, note = null, checked = true, onPick = { roomsViewModel.togglePick(p) }, blinking = false, onBlink = null, open = false, onOpen = null)
                }
            }
            if (!nothing) {
                SectionHeader(stringResource(R.string.finder_not_listed))
                ways()
            }
        }
    }
}

/** What the rows of the finder need, wherever they are. */
internal class FinderRows(
    val finder: FinderState,
    val roomsViewModel: RoomsViewModel,
    val deviceViewModel: DeviceViewModel,
    val data: RoomsData?,
    val busy: Boolean,
    /** Keys of the ticked strips. */
    val picked: Set<String>,
    /** Keys of the found strips that can be ticked. */
    val pickable: Set<String>,
    /** Key of the row whose details are shown. */
    val unfolded: String?,
    val onUnfold: (String) -> Unit,
)

/** Something to say about the last add or look-up, above the button; an address without an answer can be added anyway. */
@Composable
private fun Message(m: RoomsMessage, onAddAnyway: (String) -> Unit) {
    if (!m.isError) {
        Text(m.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val e = friendlyError(m.text)
    StatusBanner(
        BannerKind.ERROR,
        title = stringResource(e.title),
        text = e.text?.let { stringResource(it) },
        details = e.details,
        action = m.retryHost?.let { stringResource(R.string.roomsetup_add_anyway) },
        onAction = { m.retryHost?.let(onAddAnyway) },
    )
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

/**
 * One strip in the finder: tick box, name, LED count, Blink; unfolded its [details]. Tapping
 * anywhere on the row ticks it. [checked] null: it cannot be ticked ([note] says why).
 */
@Composable
internal fun PickRow(
    name: String,
    ledCount: Int,
    note: String?,
    checked: Boolean?,
    onPick: () -> Unit,
    blinking: Boolean,
    onBlink: (() -> Unit)?,
    open: Boolean,
    onOpen: (() -> Unit)?,
    /** Another way to use a strip that is in a room already ("Use over USB"). */
    action: String? = null,
    onAction: () -> Unit = {},
    details: @Composable () -> Unit = {},
) {
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).then(
                when {
                    checked != null -> Modifier.toggleable(checked, role = Role.Checkbox, onValueChange = { onPick() })
                    onOpen != null -> Modifier.clickable(onClickLabel = stringResource(R.string.action_details), onClick = onOpen)
                    else -> Modifier
                },
            ),
        ) {
            if (checked != null) Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(horizontal = 4.dp))
            else Icon(RlIcons.Strip, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp).size(24.dp))
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(name, style = MaterialTheme.typography.bodyLarge, color = if (blinking) Amber else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(if (ledCount > 0) stringResource(R.string.leds_count, ledCount) else stringResource(R.string.leds_unknown), note).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (note != null) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            onBlink?.let { IconButton(onClick = it) { Icon(RlIcons.Blink, contentDescription = stringResource(R.string.action_blink_strip, name), tint = Amber) } }
            onOpen?.let { IconButton(onClick = it) { Icon(if (open) RlIcons.ExpandLess else RlIcons.ExpandMore, contentDescription = stringResource(R.string.finder_details_of, name), tint = MaterialTheme.colorScheme.onSurfaceVariant) } }
        }
        action?.let { TextButton(onClick = onAction, modifier = Modifier.padding(start = 30.dp)) { Text(it) } }
        if (open) Column(Modifier.padding(start = 42.dp, bottom = 6.dp)) { details() }
    }
}

/** A detail line of an unfolded row. */
@Composable
internal fun DetailText(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** A device found on a network; warnings about the way to it always show. */
@Composable
private fun FoundRow(f: FoundDevice, r: FinderRows) {
    val blinkingHost by r.roomsViewModel.blinking.collectAsStateWithLifecycle()
    val session by r.deviceViewModel.state.collectAsStateWithLifecycle()
    val saved = r.roomsViewModel.savedAs(r.data, f)
    val name = saved?.second?.label ?: f.info.name.ifBlank { f.host }
    val streamed = saved != null && r.deviceViewModel.isStreamingTo(saved.second.id)
    val blinking = blinkingHost == f.host || (saved != null && session.blinking == saved.second.id)
    // saved with another way to it than the one it was found on: the user decides about switching
    val switch = when {
        saved == null -> null
        saved.second.usb -> R.string.finder_use_network
        !saved.second.viaAp && WledAp.isApHost(f.host) -> R.string.finder_use_ap
        else -> null
    }
    PickRow(
        name = name,
        ledCount = f.info.leds.count,
        note = when {
            saved != null -> stringResource(R.string.finder_in_room, roomLabel(saved.first, r.data?.rooms?.indexOf(saved.first) ?: 0))
            f.key !in r.pickable -> stringResource(R.string.finder_ap_gone)
            else -> null
        },
        checked = if (saved == null && f.key in r.pickable) f.key in r.picked else null,
        onPick = { r.roomsViewModel.togglePick(FinderPick.of(f)) },
        blinking = blinking,
        onBlink = {
            if (streamed) r.deviceViewModel.blink(saved.second.id)
            else r.roomsViewModel.blink(f.host, f.info.leds.count, f.info.leds.rgbw)
        }.takeIf { f.info.leds.count > 0 },
        open = r.unfolded == f.key,
        onOpen = { r.onUnfold(f.key) },
        action = switch?.let { stringResource(it) },
        onAction = { if (saved != null && !r.busy) r.roomsViewModel.useNetwork(saved.second.id, f.host) },
    ) {
        DetailText(
            listOfNotNull(
                f.host,
                f.mac?.let { stringResource(R.string.mac_address, Mac.pretty(it)) },
                if (f.info.leds.rgbw) "RGBW" else "RGB",
                f.info.ver.takeIf { it.isNotBlank() }?.let { "WLED $it" },
                stringResource(R.string.finder_via, f.via.map { it.label() }.joinToString()),
                r.finder.networkOf(f.network)?.let { n -> stringResource(R.string.finder_found_on, stringResource(R.string.finder_net, n.kind.label(), n.range)) },
                if (f.info.live) stringResource(R.string.status_live) else null,
            ).joinToString(" · "),
        )
        WebUiButton(f, name, r)
    }
    r.finder.routeWarnings[f.key]?.let { w ->
        Text(
            if (w.kind != null && w.range != null) stringResource(R.string.finder_route_elsewhere, f.host, stringResource(R.string.finder_net, w.kind.label(), w.range))
            else stringResource(R.string.finder_route_elsewhere_unknown, f.host),
            style = MaterialTheme.typography.labelSmall,
            color = Amber,
            modifier = Modifier.padding(start = 42.dp, bottom = 4.dp),
        )
    }
}

/**
 * Opens WLED's own page in the browser. A WLED on an access point: only while the phone's default
 * network is that AP. The browser cannot use the app's own request, and elsewhere 4.3.2.1 is on
 * the internet.
 */
@Composable
private fun WebUiButton(f: FoundDevice, name: String, r: FinderRows) {
    val ap by r.roomsViewModel.apState.collectAsStateWithLifecycle()
    val reachable = remember(ap, f, r.finder.scanning) { r.roomsViewModel.webUiReachable(f) }
    val url = de.soerface.raumlicht.wled.WledWebUi.url(f.host)?.takeIf { reachable } ?: return
    val context = LocalContext.current
    TextButton(onClick = {
        when {
            // the network may have changed since
            !r.roomsViewModel.webUiReachable(f) -> Toast.makeText(context, R.string.finder_web_ui_ap, Toast.LENGTH_LONG).show()
            else -> try {
                context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.finder_no_browser, Toast.LENGTH_SHORT).show()
            }
        }
    }) {
        Icon(RlIcons.OpenInNew, null, Modifier.size(18.dp))
        Text(stringResource(R.string.finder_open_web_ui, name), Modifier.padding(start = 6.dp))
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

private const val WAY_USB = "usb"
private const val WAY_AP = "ap"
private const val WAY_ADDRESS = "address"
private const val WAY_RANGE = "range"

/** "Not listed?": every other way to a strip, one line each, unfolding what it needs. */
@Composable
private fun Ways(
    open: String?,
    /** Unfolds one way, "" folds all. */
    onOpen: (String) -> Unit,
    finder: FinderState,
    roomsViewModel: RoomsViewModel,
    vpnRange: String?,
    busy: Boolean,
    noUsb: Boolean,
    onIdentify: (() -> Unit)?,
    onAddress: (String, listed: () -> Unit) -> Unit,
) {
    val toggle: (String) -> Unit = { onOpen(if (open == it) "" else it) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        onIdentify?.let { Way(RlIcons.Camera, stringResource(R.string.finder_way_camera), null, it) }
        if (noUsb) Way(RlIcons.Strip, stringResource(R.string.finder_way_usb), open == WAY_USB, { toggle(WAY_USB) }) {
            DetailText(stringResource(if (roomsViewModel.usbSupported) R.string.finder_usb_hint else R.string.finder_usb_unsupported))
        }
        Way(RlIcons.Wifi, stringResource(R.string.finder_way_ap), open == WAY_AP, { toggle(WAY_AP) }) { WledApForm(roomsViewModel, joined = finder.wledAp) }
        Way(RlIcons.Edit, stringResource(R.string.finder_way_address), open == WAY_ADDRESS, { toggle(WAY_ADDRESS) }) { AddressField(busy, onAddress) }
        Way(RlIcons.Search, stringResource(R.string.finder_way_range), open == WAY_RANGE, { toggle(WAY_RANGE) }) {
            SearchFurther(finder.more, enabled = !finder.scanning, suggestion = vpnRange, onMore = roomsViewModel::scanMore, onRange = roomsViewModel::scanRange)
        }
    }
}

/** One line of [Ways]; [open] null: it leads somewhere else. */
@Composable
private fun Way(icon: ImageVector, title: String, open: Boolean?, onClick: () -> Unit, content: @Composable () -> Unit = {}) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 14.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(horizontal = 14.dp))
            Icon(
                when (open) { null -> RlIcons.ChevronRight; true -> RlIcons.ExpandLess; false -> RlIcons.ExpandMore },
                contentDescription = open?.let { stringResource(if (it) R.string.state_open else R.string.state_closed) },
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (open == true) Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
    }
}

/** A host name or address: the WLED there joins the list, ticked. */
@Composable
private fun AddressField(busy: Boolean, onAddress: (String, listed: () -> Unit) -> Unit) {
    var host by rememberSaveable { mutableStateOf("") }
    val submit = { onAddress(host) { host = "" } }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = host,
            onValueChange = { host = it },
            label = { Text(stringResource(R.string.roomsetup_host)) },
            placeholder = { Text("192.168.1.50") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }),
            modifier = Modifier.weight(1f).keepInViewWithKeyboard(),
        )
        Button(onClick = submit, enabled = host.isNotBlank() && !busy) { Text(stringResource(R.string.finder_range_search)) }
    }
}

/** The rest of networks that were swept only in part, and a range of one's own (CIDR or from-to). */
@Composable
private fun SearchFurther(
    more: List<MoreOption>,
    /** Not while a search runs: it would end that one. */
    enabled: Boolean,
    /** Prefills the range field (a VPN's /24). */
    suggestion: String?,
    onMore: (String) -> Unit,
    onRange: (String) -> RangeInput.Result,
) {
    var range by rememberSaveable(suggestion) { mutableStateOf(suggestion.orEmpty()) }
    var error by remember { mutableStateOf<RangeInput.Result?>(null) }
    Text(stringResource(R.string.finder_more_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    more.forEach { m ->
        OutlinedButton(onClick = { onMore(m.id) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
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
            keyboardActions = KeyboardActions(onSearch = { if (enabled) submit() }),
            modifier = Modifier.weight(1f).keepInViewWithKeyboard(),
        )
        Button(onClick = submit, enabled = enabled && range.isNotBlank()) { Text(stringResource(R.string.finder_range_search)) }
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
