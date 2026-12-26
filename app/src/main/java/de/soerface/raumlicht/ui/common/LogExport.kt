package de.soerface.raumlicht.ui.common

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import de.soerface.raumlicht.BuildConfig
import de.soerface.raumlicht.R
import de.soerface.raumlicht.diag.AppLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Exports the app's log ([AppLog]) as a text file through the share sheet (Dev and debug builds). */
object LogExport {
    /** Whether this build offers the export (not the Play release). */
    val available: Boolean get() = BuildConfig.BUILD_TYPE != "release"

    /** App version and device, the log's first line. */
    fun deviceLine(): String =
        "Raumlicht ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.APPLICATION_ID}, ${BuildConfig.BUILD_TYPE}), " +
            "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}"

    /** Writes the log ([extra] first: e.g. the current diagnostics) and opens the share sheet. */
    fun share(context: Context, extra: String? = null) {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
        val dir = File(context.cacheDir, "logs").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "raumlicht-log-$stamp.txt")
        val header = buildList {
            add(deviceLine())
            add("Exported $stamp, ${AppLog.buffer.size} entries")
            if (!extra.isNullOrBlank()) {
                add("")
                add("== Now ==")
                addAll(extra.trimEnd().lines())
            }
            add("")
            add("== Log ==")
        }
        file.writeText(AppLog.buffer.text(header))
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.logs", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, context.getString(R.string.log_export)))
    }
}
