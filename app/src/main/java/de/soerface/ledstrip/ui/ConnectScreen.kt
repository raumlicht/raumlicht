package de.soerface.ledstrip.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.soerface.ledstrip.BuildConfig
import de.soerface.ledstrip.ui.theme.LedStripTheme
import de.soerface.ledstrip.wled.sim.VirtualLayout

@Composable
fun ConnectRoute(viewModel: DeviceViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var granted by remember { mutableStateOf(LocalNetworkPermission.isGranted(context)) }
    var denied by rememberSaveable { mutableStateOf(false) }
    // Re-check when coming back, e.g. from the app settings.
    LifecycleResumeEffect(Unit) {
        granted = LocalNetworkPermission.isGranted(context)
        if (granted) denied = false
        onPauseOrDispose {}
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        denied = !ok
        if (ok) viewModel.connect()
    }
    ConnectScreen(
        state = state,
        permissionHint = when {
            granted -> null
            denied || state.error != null -> LocalNetworkPermission.DENIED
            else -> LocalNetworkPermission.RATIONALE
        },
        showOpenSettings = !granted && (denied || state.error != null),
        onHostChange = viewModel::onHostChange,
        onConnect = {
            if (LocalNetworkPermission.isGranted(context)) viewModel.connect()
            else launcher.launch(LocalNetworkPermission.PERMISSION)
        },
        onOpenSettings = { LocalNetworkPermission.openAppSettings(context) },
        onConnectDemo = viewModel::connectDemo,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectScreen(
    state: DeviceUiState,
    onHostChange: (String) -> Unit,
    onConnect: () -> Unit,
    onConnectDemo: () -> Unit,
    permissionHint: String? = null,
    showOpenSettings: Boolean = false,
    onOpenSettings: () -> Unit = {},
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
            permissionHint?.let {
                Text(
                    it,
                    color = if (showOpenSettings) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (showOpenSettings) {
                OutlinedButton(onClick = onOpenSettings) { Text("Open app settings") }
            }
            HorizontalDivider()
            Text("No strip at hand?", style = MaterialTheme.typography.titleMedium)
            Text(
                "The demo device simulates a WLED strip with ${VirtualLayout.DEFAULT_LED_COUNT} LEDs inside the app.",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedButton(onClick = onConnectDemo, enabled = !state.loading) {
                Text("Demo device (no hardware)")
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

@Preview(showBackground = true)
@Composable
private fun ConnectScreenPreview() {
    LedStripTheme {
        ConnectScreen(
            state = DeviceUiState(host = "192.168.1.50"),
            onHostChange = {},
            onConnect = {},
            onConnectDemo = {},
        )
    }
}
