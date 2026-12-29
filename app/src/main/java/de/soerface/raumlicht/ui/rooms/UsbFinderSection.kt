package de.soerface.raumlicht.ui.rooms

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.soerface.raumlicht.R
import de.soerface.raumlicht.rooms.Mac
import de.soerface.raumlicht.ui.theme.Amber
import de.soerface.raumlicht.usb.UsbEntry
import de.soerface.raumlicht.usb.UsbState

/**
 * The finder's "USB" block: the ESPs plugged in with a USB cable (found without searching, as soon
 * as they are plugged in). Errors stay visible here with their details: testers have no logcat.
 */
@Composable
internal fun UsbFinderSection(entries: List<UsbEntry>, r: FinderRows) {
    Text(stringResource(R.string.finder_usb), style = MaterialTheme.typography.labelMedium)
    entries.forEach { UsbEntryRow(it, r) }
}

@Composable
private fun UsbEntryRow(e: UsbEntry, r: FinderRows) {
    when (val s = e.state) {
        UsbState.NoPermission -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.finder_usb_no_permission, e.chip), style = MaterialTheme.typography.bodySmall, color = Amber, modifier = Modifier.weight(1f))
            TextButton(onClick = { r.roomsViewModel.usbRequestPermission(e.key) }) { Text(stringResource(R.string.finder_usb_allow)) }
        }
        is UsbState.Detecting -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            Text(stringResource(R.string.finder_usb_detecting, e.chip), style = MaterialTheme.typography.bodySmall)
        }
        is UsbState.Failed -> Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.finder_usb_failed, e.chip), style = MaterialTheme.typography.bodySmall, color = Amber, modifier = Modifier.weight(1f))
                TextButton(onClick = { r.roomsViewModel.usbRetry(e.key) }) { Text(stringResource(R.string.finder_usb_retry)) }
            }
            // classic ESP / ESP8266 behind a UART chip, or the C3/S2/S3's own USB: different causes
            DetailText(
                if (e.chip == de.soerface.raumlicht.usb.UsbWled.NATIVE_CHIP) stringResource(R.string.finder_usb_failed_hint_native)
                else stringResource(R.string.finder_usb_failed_hint, e.chip),
            )
            // what exactly went wrong, and what was tried
            DetailText((listOf(s.message) + s.steps).joinToString(" · "))
        }
        is UsbState.Ready -> {
            val blinkingKey by r.roomsViewModel.blinking.collectAsStateWithLifecycle()
            val session by r.deviceViewModel.state.collectAsStateWithLifecycle()
            val mac = s.mac
            val saved = r.data?.findByMac(mac)
            val pick = if (mac != null && saved == null) FinderPick.usb(mac, s.info) else null
            val streamed = saved != null && saved.second.usb && r.deviceViewModel.isStreamingTo(saved.second.id)
            val key = "usb ${e.key}"
            PickRow(
                name = saved?.second?.label ?: s.info.name.ifBlank { "WLED" },
                ledCount = s.info.leds.count,
                note = saved?.let { (room, _) -> stringResource(R.string.finder_in_room, roomLabel(room, r.data.rooms.indexOf(room))) },
                checked = pick?.let { it.key in r.picked },
                onPick = { pick?.let(r.roomsViewModel::togglePick) },
                blinking = mac != null && blinkingKey == RoomsViewModel.usbBlinkKey(mac) || (saved != null && session.blinking == saved.second.id),
                onBlink = {
                    if (streamed) r.deviceViewModel.blink(saved.second.id)
                    else if (mac != null) r.roomsViewModel.blinkUsb(mac, s.info.leds.count)
                }.takeIf { mac != null && s.info.leds.count > 0 },
                open = r.unfolded == key,
                onOpen = { r.onUnfold(key) },
                action = if (saved != null && !saved.second.usb) stringResource(R.string.finder_usb_use) else null,
                onAction = { if (saved != null && !r.busy) r.roomsViewModel.useUsb(saved.first.id, s.info) },
            ) {
                DetailText(
                    listOfNotNull(
                        mac?.let { stringResource(R.string.mac_address, Mac.pretty(it)) },
                        if (s.info.leds.rgbw) "RGBW" else "RGB",
                        if (s.nativeUsb) stringResource(R.string.finder_usb_details_native, e.chip, s.info.ver.ifBlank { s.version.orEmpty() })
                        else stringResource(R.string.finder_usb_details, e.chip, s.baud, s.info.ver.ifBlank { s.version.orEmpty() }),
                    ).joinToString(" · "),
                )
            }
        }
    }
}
