package de.soerface.raumlicht.ui.common

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.R
import kotlinx.coroutines.delay

/**
 * "Connection & diagnostics": what the live stream does ([text], refreshed every second), to
 * copy and send; in the Dev build also the log export ([LogExport]).
 */
@Composable
fun StreamDiagnosticsDialog(text: () -> String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var shown by remember { mutableStateOf(text()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            shown = text()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.diag_title)) },
        text = {
            Column {
                SelectionContainer {
                    Text(
                        shown,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    )
                }
                if (LogExport.available) {
                    TextButton(onClick = { LogExport.share(context, shown) }) { Text(stringResource(R.string.log_export)) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val clip = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clip.setPrimaryClip(ClipData.newPlainText("Raumlicht", shown))
                Toast.makeText(context, R.string.diag_copied, Toast.LENGTH_SHORT).show()
            }) { Text(stringResource(R.string.action_copy)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}
