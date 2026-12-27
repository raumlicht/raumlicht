package de.soerface.raumlicht.ui.rooms

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.soerface.raumlicht.R
import de.soerface.raumlicht.discovery.WledAp
import de.soerface.raumlicht.discovery.WledApConnector
import de.soerface.raumlicht.ui.common.keepInViewWithKeyboard
import de.soerface.raumlicht.ui.theme.Amber
import de.soerface.raumlicht.ui.theme.RlIcons

/**
 * The finder's "connect directly to a WLED (WLED-AP)": on Android 10+ the app asks Android for
 * the WLED's own access point (Android shows its dialog with the matching ones), then searches
 * again and finds the WLED at 4.3.2.1. Before Android 10: how to join it in the Wi-Fi settings.
 * Behind a button unless nothing was found or a connection is under way.
 */
@Composable
fun WledApSection(
    roomsViewModel: RoomsViewModel,
    /** A WLED access point is among the searched networks (e.g. joined in the settings). */
    joined: Boolean,
    expandedAtFirst: Boolean,
) {
    val st by roomsViewModel.apState.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val active = st !is WledApConnector.State.Idle
    if (!expanded && !active && !expandedAtFirst) {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Icon(RlIcons.Wifi, null, Modifier.size(18.dp))
            Text(stringResource(R.string.ap_title), Modifier.padding(start = 8.dp))
        }
        return
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(RlIcons.Wifi, null, Modifier.size(18.dp))
                Text(stringResource(R.string.ap_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 8.dp))
            }
            Text(stringResource(R.string.ap_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (joined && st !is WledApConnector.State.Connected) {
                Text(stringResource(R.string.ap_joined), style = MaterialTheme.typography.bodySmall)
            }
            if (!roomsViewModel.apSupported) OldAndroid(onSearch = roomsViewModel::scan)
            else ApForm(roomsViewModel, st)
        }
    }
}

/** Name, password, "open network", the state of the request, Connect / Disconnect. */
@Composable
private fun ApForm(roomsViewModel: RoomsViewModel, st: WledApConnector.State) {
    var ssid by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf(WledAp.DEFAULT_PASSWORD) }
    var open by rememberSaveable { mutableStateOf(false) }
    val problem = if (open) null else WledAp.passwordProblem(password)
    OutlinedTextField(
        value = ssid,
        onValueChange = { ssid = it },
        label = { Text(stringResource(R.string.ap_ssid)) },
        placeholder = { Text(WledAp.DEFAULT_SSID) },
        supportingText = { Text(stringResource(R.string.ap_ssid_hint)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth().keepInViewWithKeyboard(),
    )
    if (!open) {
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text(stringResource(R.string.ap_password)) },
            isError = problem != null,
            supportingText = problem?.let { p ->
                {
                    Text(
                        stringResource(
                            when (p) {
                                WledAp.PasswordProblem.TOO_SHORT -> R.string.ap_password_short
                                WledAp.PasswordProblem.TOO_LONG -> R.string.ap_password_long
                                WledAp.PasswordProblem.NOT_ASCII -> R.string.ap_password_ascii
                            },
                        ),
                    )
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth().keepInViewWithKeyboard(),
        )
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = open, onCheckedChange = { open = it })
        Text(stringResource(R.string.ap_open), style = MaterialTheme.typography.bodyMedium)
    }
    ApStatus(st)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(
            onClick = { roomsViewModel.apConnect(ssid, password, open) },
            enabled = problem == null && st !is WledApConnector.State.Connecting,
        ) {
            if (st is WledApConnector.State.Connecting) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Text(stringResource(R.string.ap_connect))
        }
        if (st is WledApConnector.State.Connected || st is WledApConnector.State.Connecting || st is WledApConnector.State.Lost) {
            OutlinedButton(onClick = roomsViewModel::apDisconnect) { Text(stringResource(R.string.ap_disconnect)) }
        }
    }
}

/** What the app's request for the AP is doing. */
@Composable
private fun ApStatus(st: WledApConnector.State) {
    val text = when (st) {
        WledApConnector.State.Idle -> null
        is WledApConnector.State.Connecting -> stringResource(R.string.ap_connecting)
        is WledApConnector.State.Connected -> st.ssid?.let { stringResource(R.string.ap_connected, it) } ?: stringResource(R.string.ap_connected_unknown)
        is WledApConnector.State.Lost -> stringResource(R.string.ap_lost, st.ssid ?: st.match.text)
        is WledApConnector.State.Unavailable -> stringResource(R.string.ap_unavailable)
    } ?: return
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (st is WledApConnector.State.Lost || st is WledApConnector.State.Unavailable) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Android 8/9: join the AP in the settings, then search again. */
@Composable
private fun OldAndroid(onSearch: () -> Unit) {
    val context = LocalContext.current
    Text(stringResource(R.string.ap_old_android), style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            try {
                context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
            } catch (_: ActivityNotFoundException) {
            }
        }) { Text(stringResource(R.string.ap_open_settings)) }
        Button(onClick = onSearch) { Text(stringResource(R.string.finder_scan_again)) }
    }
}
