package de.soerface.raumlicht.ui.rooms

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.soerface.raumlicht.BuildConfig
import de.soerface.raumlicht.R
import de.soerface.raumlicht.calibration.ExperimentalDetection
import de.soerface.raumlicht.data.SettingsRepository
import de.soerface.raumlicht.playlist.AutoStop
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.ui.calibration.ExperimentalDetectionSettings
import de.soerface.raumlicht.ui.common.BannerKind
import de.soerface.raumlicht.ui.common.StatusBanner
import de.soerface.raumlicht.ui.map.SectionHeader
import de.soerface.raumlicht.ui.map.SwitchRow
import de.soerface.raumlicht.ui.theme.RlIcons
import kotlinx.coroutines.launch

/** App settings: backup, LED colour correction, language, auto-stop, Labs (experimental detection), version. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsRoute(roomsViewModel: RoomsViewModel, deviceViewModel: DeviceViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = remember { SettingsRepository(context.applicationContext) }
    val detection by settings.experimentalDetection.collectAsState(initial = ExperimentalDetection())
    val colorCorrection by deviceViewModel.colorCorrection.collectAsStateWithLifecycle()
    val autoStop by settings.autoStop.collectAsState(initial = true)
    val backup by roomsViewModel.backup.collectAsStateWithLifecycle()
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) roomsViewModel.exportBackup(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) roomsViewModel.readBackup(uri)
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.settings)) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(RlIcons.Back, contentDescription = stringResource(R.string.action_back)) } },
        )
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            backup.message?.let { msg ->
                StatusBanner(
                    if (backup.isError) BannerKind.ERROR else BannerKind.INFO,
                    title = msg,
                    action = stringResource(R.string.action_ok),
                    onAction = { roomsViewModel.clearBackupMessage() },
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            SectionHeader(stringResource(R.string.settings_backup), Modifier.padding(top = 0.dp))
            SettingsItem(RlIcons.Upload, stringResource(R.string.settings_export), stringResource(R.string.settings_export_help), enabled = !backup.busy) {
                exportLauncher.launch(roomsViewModel.backupFileName())
            }
            SettingsItem(RlIcons.Download, stringResource(R.string.settings_import), stringResource(R.string.settings_import_help), enabled = !backup.busy) {
                importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
            }
            if (backup.busy) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp))
                Text(stringResource(R.string.settings_backup_busy), Modifier.padding(start = 12.dp))
            }

            SectionHeader(stringResource(R.string.settings_display))
            SwitchRow(RlIcons.Brightness, stringResource(R.string.setting_color_correction), stringResource(R.string.setting_color_correction_help), colorCorrection) {
                deviceViewModel.setColorCorrection(it)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                SettingsItem(RlIcons.Settings, stringResource(R.string.settings_language), stringResource(R.string.settings_language_help)) {
                    context.startActivity(Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                }
            }

            SectionHeader(stringResource(R.string.settings_background))
            SwitchRow(
                RlIcons.Power,
                stringResource(R.string.setting_auto_stop),
                stringResource(R.string.setting_auto_stop_help, (AutoStop.LIMIT_MILLIS / 60_000).toInt()),
                autoStop,
            ) { on -> scope.launch { settings.setAutoStop(on) } }

            SectionHeader(stringResource(R.string.settings_labs))
            Text(stringResource(R.string.settings_labs_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ExperimentalDetectionSettings(detection, { d -> scope.launch { settings.setExperimentalDetection(d) } }, Modifier.padding(vertical = 8.dp))

            SectionHeader(stringResource(R.string.settings_about))
            Text(stringResource(R.string.settings_version, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodyMedium)
            if (de.soerface.raumlicht.ui.common.LogExport.available) {
                SettingsItem(RlIcons.Share, stringResource(R.string.log_export), stringResource(R.string.log_export_help)) {
                    de.soerface.raumlicht.ui.common.LogExport.share(context, deviceViewModel.streamDiagnostics())
                }
            }
            Text(
                stringResource(R.string.settings_about_text),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 24.dp),
            )
        }
    }

    backup.pending?.let { b ->
        val names = b.rooms?.rooms.orEmpty().mapIndexed { i, r -> roomLabel(r, i) }
        val date = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(b.manifest.createdAt))
        val rooms = if (names.isEmpty()) stringResource(R.string.backup_no_rooms)
        else pluralStringResource(R.plurals.backup_rooms, names.size, names.size, names.joinToString(", "))
        ConfirmDialog(
            title = stringResource(R.string.backup_import_title),
            text = stringResource(
                R.string.backup_import_text,
                date,
                b.manifest.appVersion.ifBlank { "?" },
                rooms,
                pluralStringResource(R.plurals.backup_maps, b.mapCount, b.mapCount),
            ),
            confirmLabel = stringResource(R.string.backup_replace),
            onDismiss = { roomsViewModel.cancelImport() },
            onConfirm = {
                deviceViewModel.stopOutput()
                deviceViewModel.disconnect()
                roomsViewModel.importBackup { restartApp(context) }
            },
        )
    }
}

@Composable
private fun SettingsItem(icon: ImageVector, title: String, subtitle: String?, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 12.dp),
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}
