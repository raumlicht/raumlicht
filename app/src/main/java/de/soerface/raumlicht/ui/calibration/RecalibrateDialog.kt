package de.soerface.raumlicht.ui.calibration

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
            title = { Text("Start the 3D map over?") },
            text = {
                Text("The walk starts without the saved views. The new 3D map replaces the saved one when you save it; until then the old one stays.")
            },
            confirmButton = { TextButton(onClick = { on3D(true) }) { Text("Start over") } },
            dismissButton = { TextButton(onClick = { confirmStartOver = false }) { Text("Cancel") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Recalibrate") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (can2D) {
                    OutlinedButton(onClick = on2D, modifier = Modifier.fillMaxWidth()) { Text("2D calibration") }
                    Text(
                        "One picture from where you stand: for strips on a wall.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (has3D) {
                    OutlinedButton(onClick = { on3D(false) }, modifier = Modifier.fillMaxWidth()) { Text("3D: add views") }
                    OutlinedButton(onClick = { confirmStartOver = true }, modifier = Modifier.fillMaxWidth()) { Text("3D: start over") }
                } else {
                    OutlinedButton(onClick = { on3D(false) }, modifier = Modifier.fillMaxWidth()) { Text("3D calibration") }
                }
                Text(
                    "3D: walk around the setup with the phone (a tree, a shelf corner, a whole room).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
