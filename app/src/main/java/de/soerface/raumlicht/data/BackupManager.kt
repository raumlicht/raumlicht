package de.soerface.raumlicht.data

import android.content.Context
import android.net.Uri
import de.soerface.raumlicht.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** [Backup] of this app's files and settings, to and from a document picked by the user (Storage Access Framework). */
class BackupManager(context: Context) {
    private val app = context.applicationContext
    private val settings = SettingsRepository(app)

    /** Suggested file name for today. */
    fun suggestedName(): String = Backup.fileName(SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date()))

    /** Writes the backup to [uri]; returns the number of files in it. */
    suspend fun export(uri: Uri): Int {
        val manifest = BackupManifest(
            app = app.packageName,
            appVersion = BuildConfig.VERSION_NAME,
            createdAt = System.currentTimeMillis(),
            settings = settings.snapshot(),
        )
        return withContext(Dispatchers.IO) {
            val out = app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Cannot write to the chosen file")
            Backup.write(app.filesDir, manifest, out)
            Backup.collect(app.filesDir).size
        }
    }

    /** Reads and checks the backup at [uri]. Throws [Backup.InvalidBackup] or an IOException. */
    suspend fun read(uri: Uri): BackupContents = withContext(Dispatchers.IO) {
        val input = app.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open the chosen file")
        input.use { Backup.read(it) }
    }

    /** Replaces everything with [contents]. The app must restart afterwards (everything in memory is stale). */
    suspend fun restore(contents: BackupContents) {
        withContext(Dispatchers.IO) { Backup.restore(contents, app.filesDir) }
        settings.restore(contents.manifest.settings)
    }
}
