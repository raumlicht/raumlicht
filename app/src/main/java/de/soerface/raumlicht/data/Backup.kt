package de.soerface.raumlicht.data

import de.soerface.raumlicht.rooms.RoomsData
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** The few settings kept in DataStore (not in files), carried in the backup's manifest. */
@Serializable
data class BackupSettings(
    /** The single-device app's host (only used to migrate it into a room). */
    val host: String? = null,
    val musicLatencyMs: Int? = null,
    val colorCorrection: Boolean? = null,
    /** Stop playing after 10 min without a connection (null in older backups: the default, on). */
    val autoStop: Boolean? = null,
)

/** `manifest.json` of a backup: what it is, from which app and version, and the settings. */
@Serializable
data class BackupManifest(
    val format: String = Backup.FORMAT,
    val version: Int = Backup.VERSION,
    /** applicationId of the app that wrote it. */
    val app: String = "",
    val appVersion: String = "",
    /** Epoch milliseconds. */
    val createdAt: Long = 0,
    val settings: BackupSettings = BackupSettings(),
)

/** A backup read into memory and checked: its manifest and its files (path below `files/` → bytes). */
class BackupContents(val manifest: BackupManifest, val files: Map<String, ByteArray>) {
    /** The saved rooms in the backup (no demo rooms). */
    val rooms: RoomsData? by lazy {
        files[Backup.ROOMS]?.let { runCatching { JSON.decodeFromString(RoomsData.serializer(), it.decodeToString()) }.getOrNull() }
    }

    /** Number of calibrated maps (2D and 3D) in the backup, of rooms and demo rooms. */
    val mapCount: Int get() = files.keys.count { it.startsWith("ledmaps/") && it.endsWith(".json") }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
    }
}

/**
 * Backup of everything the app keeps: rooms and devices (`rooms.json`), 2D and 3D calibrations
 * with their photos (`ledmaps/`), paintings and map settings (`paint/`), light paths (`paths/`),
 * presets and playlists (`presets/`), custom colours and palettes (`colors.json`) and the settings.
 *
 * The file is a ZIP: `manifest.json` ([BackupManifest], format [FORMAT] version [VERSION]) and the
 * app's files, as they are, under `files/`. The one exception: the calibration photos live in
 * [PHOTOS] on the phone (so Android's own backup can leave them out, see
 * `res/xml/data_extraction_rules.xml`) but stay next to their maps in the ZIP
 * (`ledmaps/<key>.jpg`, as in backups of older versions); [diskPath] maps between the two. Pure JVM code working on the app's files directory, so
 * it is tested without Android.
 *
 * Importing replaces all of it ([restore]); the replaced files are moved to `before-import/` in the
 * files directory (until the next import), not deleted.
 */
object Backup {
    const val FORMAT = "raumlicht-backup"
    /** Raise when the layout changes in a way an older app cannot read; [read] refuses newer versions. */
    const val VERSION = 1

    const val ROOMS = "rooms.json"
    /** What is backed up: files and directories in the app's files directory. */
    val PARTS = listOf(ROOMS, "colors.json", "ledmaps", "paint", "paths", "presets")

    /** Directory of the calibration photos (`<key>.jpg`) in the files directory. */
    const val PHOTOS = "photos"
    private const val MAPS = "ledmaps"

    /** What is replaced on import: [PARTS] and the photos. */
    private val DISK_PARTS = PARTS + PHOTOS

    private const val MANIFEST = "manifest.json"
    private const val FILES = "files/"
    private const val STAGING = "import-staging"
    const val PREVIOUS = "before-import"

    /** Refuse bigger backups (a room's maps and photos are a few MB at most). */
    const val MAX_BYTES = 256L * 1024 * 1024

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    /** File name to suggest when saving, e.g. `raumlicht-backup-2026-12-24.zip`. */
    fun fileName(date: String) = "raumlicht-backup-$date.zip"

    /** A calibration photo's path in the backup (`ledmaps/<key>.jpg`). */
    private fun isPhoto(path: String) = path.startsWith("$MAPS/") && path.endsWith(".jpg") && path.count { it == '/' } == 1

    /** Where the file with the backup path [path] is kept in the files directory. */
    fun diskPath(path: String): String = if (isPhoto(path)) "$PHOTOS/" + path.removePrefix("$MAPS/") else path

    /**
     * Moves calibration photos of older versions (`ledmaps/<key>.jpg`, also from an Android
     * backup of one) to [PHOTOS]; a photo already there wins.
     */
    fun migratePhotos(filesDir: File) {
        val old = File(filesDir, MAPS).listFiles { f -> f.isFile && f.name.endsWith(".jpg") } ?: return
        if (old.isEmpty()) return
        val photos = File(filesDir, PHOTOS).apply { mkdirs() }
        for (f in old) {
            val to = File(photos, f.name)
            if (to.exists() || !f.renameTo(to)) f.delete()
        }
    }

    /** The files under [filesDir] that are backed up, as backup paths (sorted; no temporary or broken copies). */
    fun collect(filesDir: File): List<String> = DISK_PARTS.flatMap { part ->
        val f = File(filesDir, part)
        when {
            f.isFile -> listOf(part)
            f.isDirectory -> f.walkTopDown().filter { it.isFile }.map { it.relativeTo(filesDir).invariantSeparatorsPath }.toList()
            else -> emptyList()
        }
    }.mapNotNull { p ->
        if (p.startsWith("$PHOTOS/")) p.removePrefix("$PHOTOS/").takeIf { '/' !in it && it.endsWith(".jpg") }?.let { "$MAPS/$it" } else p
    }.filterNot { it.endsWith(".tmp") || it.endsWith(".bad") }.distinct().sorted()

    /** Writes the backup of [filesDir] with [manifest] to [out] (which is closed). */
    fun write(filesDir: File, manifest: BackupManifest, out: OutputStream) {
        migratePhotos(filesDir)
        ZipOutputStream(out.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(json.encodeToString(BackupManifest.serializer(), manifest).encodeToByteArray())
            zip.closeEntry()
            for (path in collect(filesDir)) {
                zip.putNextEntry(ZipEntry(FILES + path))
                val file = File(filesDir, diskPath(path))
                if (path == ROOMS) zip.write(withoutApPasswords(file.readBytes()))
                else file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /**
     * `rooms.json` for the ZIP: the same, but without the passwords of WLED access points
     * (`devices[].ap.password`; name, "open" and BSSID stay). A backup file gets passed around;
     * after an import the room asks with WLED's default password, and the finder's password
     * field connects with the right one (and remembers it again). Unreadable JSON is left as it
     * is (it holds nothing the app could use either).
     */
    fun withoutApPasswords(roomsJson: ByteArray): ByteArray {
        val root = runCatching { Json.parseToJsonElement(roomsJson.decodeToString()) }.getOrNull() ?: return roomsJson
        var changed = false
        fun strip(e: JsonElement): JsonElement = when (e) {
            is JsonObject -> JsonObject(e.mapValues { (k, v) ->
                if (k == "ap" && v is JsonObject && "password" in v) {
                    changed = true
                    JsonObject(v - "password")
                } else strip(v)
            })
            is JsonArray -> JsonArray(e.map { strip(it) })
            else -> e
        }
        val out = strip(root)
        return if (changed) json.encodeToString(JsonElement.serializer(), out).encodeToByteArray() else roomsJson
    }

    /** Not a backup of this app, a damaged one, or one of a newer app version. */
    class InvalidBackup(message: String) : IOException(message)

    /** Reads and checks a backup. Throws [InvalidBackup] (with a message for the user). */
    fun read(input: InputStream): BackupContents {
        var manifest: BackupManifest? = null
        val files = LinkedHashMap<String, ByteArray>()
        var total = 0L
        try {
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.isDirectory) continue
                    val bytes = readLimited(zip, MAX_BYTES - total)
                    total += bytes.size
                    when {
                        e.name == MANIFEST -> manifest = try {
                            json.decodeFromString(BackupManifest.serializer(), bytes.decodeToString())
                        } catch (x: Exception) {
                            throw InvalidBackup("The backup's description is damaged")
                        }
                        e.name.startsWith(FILES) -> {
                            val path = e.name.removePrefix(FILES)
                            if (!isAllowed(path)) throw InvalidBackup("The backup contains an unexpected file: ${e.name}")
                            files[path] = bytes
                        }
                        else -> Unit // unknown extras of a later version: ignored
                    }
                }
            }
        } catch (e: InvalidBackup) {
            throw e
        } catch (e: Exception) {
            throw InvalidBackup("Not a readable backup file (${e.message ?: e.javaClass.simpleName})")
        }
        val m = manifest ?: throw InvalidBackup("Not a Raumlicht backup (no manifest.json)")
        if (m.format != FORMAT) throw InvalidBackup("Not a Raumlicht backup (format \"${m.format}\")")
        if (m.version > VERSION) throw InvalidBackup("This backup was made by a newer version of the app (format ${m.version}); update the app first")
        if (m.version < 1) throw InvalidBackup("Unknown backup format version ${m.version}")
        return BackupContents(m, files)
    }

    /** Only the backed-up parts, no `..`, no absolute paths. */
    fun isAllowed(path: String): Boolean {
        if (path.isEmpty() || path.startsWith("/") || '\\' in path) return false
        val segments = path.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return false
        val first = segments.first()
        return if (segments.size == 1) first in PARTS && first.endsWith(".json") else first in PARTS && !first.endsWith(".json")
    }

    private fun readLimited(input: InputStream, limit: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var n = 0L
        while (true) {
            val r = input.read(buf)
            if (r < 0) break
            n += r
            if (n > limit) throw InvalidBackup("The backup is too big")
            out.write(buf, 0, r)
        }
        return out.toByteArray()
    }

    /**
     * Replaces the backed-up parts in [filesDir] with [contents]. The files are first written to a
     * staging directory; then the current parts are moved to [PREVIOUS] (emptied first) and the new
     * ones moved in. Settings are not touched (the caller applies [BackupManifest.settings]).
     */
    fun restore(contents: BackupContents, filesDir: File) {
        val staging = File(filesDir, STAGING)
        staging.deleteRecursively()
        for ((path, bytes) in contents.files) {
            require(isAllowed(path)) { path }
            val f = File(staging, diskPath(path))
            f.parentFile?.mkdirs()
            f.writeBytes(bytes)
        }
        staging.mkdirs()
        val previous = File(filesDir, PREVIOUS)
        previous.deleteRecursively()
        previous.mkdirs()
        for (part in DISK_PARTS) {
            val current = File(filesDir, part)
            if (current.exists() && !current.renameTo(File(previous, part))) throw IOException("Cannot move $part aside")
        }
        for (part in DISK_PARTS) {
            val new = File(staging, part)
            if (new.exists() && !new.renameTo(File(filesDir, part))) throw IOException("Cannot move $part into place")
        }
        staging.deleteRecursively()
    }
}
