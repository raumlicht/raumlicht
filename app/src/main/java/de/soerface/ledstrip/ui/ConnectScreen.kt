package de.soerface.ledstrip.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.soerface.ledstrip.BuildConfig
import de.soerface.ledstrip.ui.theme.LedStripTheme
import de.soerface.ledstrip.wled.WledInfo

@Composable
fun ConnectRoute(viewModel: ConnectViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    ConnectScreen(
        state = state,
        onHostChange = viewModel::onHostChange,
        onConnect = viewModel::connect,
        onToggle = viewModel::setOn,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectScreen(
    state: ConnectUiState,
    onHostChange: (String) -> Unit,
    onConnect: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    Scaffold(topBar = { TopAppBar(title = { Text("LED Strip") }) }) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            OutlinedTextField(
                value = state.host,
                onValueChange = onHostChange,
                label = { Text("WLED host or IP") },
                placeholder = { Text("192.168.1.50") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { onConnect() }),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onConnect, enabled = state.host.isNotBlank() && !state.loading) {
                    Text("Connect")
                }
                if (state.loading) {
                    Spacer(Modifier.size(16.dp))
                    CircularProgressIndicator(Modifier.size(24.dp))
                }
            }
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error)
            }
            state.info?.let { info ->
                DeviceCard(info = info, on = state.on, onToggle = onToggle)
            }
            Spacer(Modifier.weight(1f))
            Text(
                "Version ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DeviceCard(info: WledInfo, on: Boolean?, onToggle: (Boolean) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(info.name.ifEmpty { "WLED" }, style = MaterialTheme.typography.titleLarge)
            Text("${info.leds.count} LEDs")
            Text("WLED ${info.ver}")
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Power", modifier = Modifier.weight(1f))
                Switch(checked = on == true, onCheckedChange = onToggle, enabled = on != null)
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun ConnectScreenPreview() {
    LedStripTheme {
        ConnectScreen(
            state = ConnectUiState(
                host = "192.168.1.50",
                info = WledInfo(ver = "0.15.0", name = "Desk strip", leds = WledInfo.Leds(count = 120)),
                on = true,
            ),
            onHostChange = {},
            onConnect = {},
            onToggle = {},
        )
    }
}
