package de.soerface.raumlicht.ui.rooms

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.soerface.raumlicht.R
import de.soerface.raumlicht.rooms.Mac
import de.soerface.raumlicht.rooms.RoomsData
import de.soerface.raumlicht.ui.DeviceStatus
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.ui.theme.Amber
import de.soerface.raumlicht.ui.theme.RlIcons
import de.soerface.raumlicht.usb.UsbEntry
import de.soerface.raumlicht.usb.UsbState
import de.soerface.raumlicht.wled.WledInfo
import kotlinx.coroutines.delay

/**
 * The finder's "USB" row: the ESPs plugged in with a USB cable (found without searching, as soon
 * as they are plugged in), or the hint to plug one in. Errors stay visible here with their
 * details: testers have no logcat.
 */
@Composable
fun UsbFinderSection(
    roomsViewModel: RoomsViewModel,
    deviceViewModel: DeviceViewModel,
    data: RoomsData?,
    busy: Boolean,
    /** Adds the WLED on the cable to the finder's room (or switches the saved device to USB). */
    onAdd: (WledInfo, roomId: String?) -> Unit,
) {
    val entries by roomsViewModel.usbEntries.collectAsStateWithLifecycle()
    val blinkingKey by roomsViewModel.blinking.collectAsStateWithLifecycle()
    val device by deviceViewModel.state.collectAsStateWithLifecycle()
    // plug and unplug come as broadcasts; this catches one that was missed
    LaunchedEffect(Unit) {
        while (true) {
            roomsViewModel.usbRefresh()
            delay(2_000)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(stringResource(R.string.finder_usb), style = MaterialTheme.typography.labelMedium)
        when {
            !roomsViewModel.usbSupported -> Hint(stringResource(R.string.finder_usb_unsupported))
            entries.isEmpty() -> Hint(stringResource(R.string.finder_usb_hint))
        }
        entries.forEach { e -> UsbEntryRow(e, roomsViewModel, deviceViewModel, data, busy, blinkingKey, device.blinking, onAdd) }
    }
}

@Composable
private fun Hint(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = color)
}

@Composable
private fun UsbEntryRow(
    e: UsbEntry,
    roomsViewModel: RoomsViewModel,
    deviceViewModel: DeviceViewModel,
    data: RoomsData?,
    busy: Boolean,
    blinkingKey: String?,
    sessionBlinking: String?,
    onAdd: (WledInfo, String?) -> Unit,
) {
    when (val s = e.state) {
        UsbState.NoPermission -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.finder_usb_no_permission, e.chip), style = MaterialTheme.typography.bodySmall, color = Amber, modifier = Modifier.weight(1f))
            TextButton(onClick = { roomsViewModel.usbRequestPermission(e.key) }) { Text(stringResource(R.string.finder_usb_allow)) }
        }
        is UsbState.Detecting -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            Text(stringResource(R.string.finder_usb_detecting, e.chip), style = MaterialTheme.typography.bodySmall)
        }
        is UsbState.Failed -> Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.finder_usb_failed, e.chip), style = MaterialTheme.typography.bodySmall, color = Amber, modifier = Modifier.weight(1f))
                TextButton(onClick = { roomsViewModel.usbRetry(e.key) }) { Text(stringResource(R.string.finder_usb_retry)) }
            }
            // classic ESP / ESP8266 behind a UART chip, or the C3/S2/S3's own USB: different causes
            Hint(
                if (e.chip == de.soerface.raumlicht.usb.UsbWled.NATIVE_CHIP) stringResource(R.string.finder_usb_failed_hint_native)
                else stringResource(R.string.finder_usb_failed_hint, e.chip),
            )
            // what exactly went wrong, and what was tried
            Hint((listOf(s.message) + s.steps).joinToString(" · "))
        }
        is UsbState.Ready -> {
            val mac = s.mac
            val saved = data?.findByMac(mac)
            val status = DeviceStatus(
                deviceId = e.key,
                label = saved?.second?.label ?: s.info.name.ifBlank { "WLED" },
                host = "USB",
                online = true,
                info = s.info,
                ledCount = s.info.leds.count,
                rgbw = s.info.leds.rgbw,
                live = s.info.live,
            )
            val inSession = saved != null && saved.second.usb && deviceViewModel.isStreamingTo(saved.second.id)
            val blinking = mac != null && blinkingKey == RoomsViewModel.usbBlinkKey(mac) || (saved != null && sessionBlinking == saved.second.id)
            DeviceRow(status, highlight = blinking) {
                IconButton(
                    onClick = {
                        if (inSession) deviceViewModel.blink(saved.second.id)
                        else if (mac != null) roomsViewModel.blinkUsb(mac, s.info.leds.count)
                    },
                    enabled = mac != null && s.info.leds.count > 0 && !blinking && blinkingKey == null,
                ) { Icon(RlIcons.Blink, contentDescription = stringResource(R.string.action_blink_strip, status.label), tint = if (blinking) Amber else Color.Unspecified) }
                when {
                    mac == null -> {}
                    saved == null -> TextButton(onClick = { onAdd(s.info, null) }, enabled = !busy) { Text(stringResource(R.string.action_add)) }
                    !saved.second.usb -> TextButton(onClick = { onAdd(s.info, saved.first.id) }, enabled = !busy) { Text(stringResource(R.string.finder_usb_use)) }
                }
            }
            Text(
                listOfNotNull(
                    saved?.let { (r, _) -> stringResource(R.string.finder_in_room, roomLabel(r, data.rooms.indexOf(r))) },
                    mac?.let { stringResource(R.string.mac_address, Mac.pretty(it)) },
                    if (s.nativeUsb) stringResource(R.string.finder_usb_details_native, e.chip, s.info.ver.ifBlank { s.version.orEmpty() })
                    else stringResource(R.string.finder_usb_details, e.chip, s.baud, s.info.ver.ifBlank { s.version.orEmpty() }),
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = if (saved != null) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 22.dp, bottom = 4.dp),
            )
        }
    }
}
