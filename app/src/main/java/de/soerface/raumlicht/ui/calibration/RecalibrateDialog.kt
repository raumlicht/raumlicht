package de.soerface.raumlicht.ui.calibration

import de.soerface.raumlicht.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * "Recalibrate": the 2D calibration ([can2D]), or the 3D walk: add views to the saved 3D map
 * ([has3D]) or start it over (asks first; the saved 3D map stays until the new one is saved).
 */
@Composable
fun RecalibrateDialog(can2D: Boolean, has3D: Boolean, onDismiss: () -> Unit, on2D: () -> Unit, on3D: (fresh: Boolean) -> Unit) {
    var confirmStartOver by remember { mutableStateOf(false) }
    if (confirmStartOver) {
        AlertDialog(
            onDismissRequest = { confirmStartOver = false },
            title = { Text(stringResource(R.string.recal_start_over_title)) },
            text = {
                Text(stringResource(R.string.recal_start_over_text))
            },
            confirmButton = { TextButton(onClick = { on3D(true) }) { Text(stringResource(R.string.recal_start_over)) } },
            dismissButton = { TextButton(onClick = { confirmStartOver = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.recal_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (can2D) {
                    OutlinedButton(onClick = on2D, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.calib_2d)) }
                    Text(
                        stringResource(R.string.recal_2d_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (has3D) {
                    OutlinedButton(onClick = { on3D(false) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.recal_3d_add)) }
                    OutlinedButton(onClick = { confirmStartOver = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.recal_3d_over)) }
                } else {
                    OutlinedButton(onClick = { on3D(false) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.calib_3d)) }
                }
                Text(
                    stringResource(R.string.recal_3d_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
