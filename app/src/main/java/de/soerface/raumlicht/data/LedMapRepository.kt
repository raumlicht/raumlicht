package de.soerface.raumlicht.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import de.soerface.raumlicht.calibration.GrayImage
import de.soerface.raumlicht.calibration.LedMap
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Calibrated LED maps, one JSON file per device (keyed by host, or "demo"), each with the
 * calibration's reference photo as a small grayscale JPEG in `photos/` (left out of Android's
 * own backup; see [Backup.PHOTOS]), and the 3D map (`<key>.3d.json`, see [Saved3D]).
 */
class LedMapRepository(context: Context) {
    private val filesDir = context.filesDir
    private val dir = File(filesDir, "ledmaps")
    private val photoDir = File(filesDir, Backup.PHOTOS)
    private val json = JSON

    private fun file(key: String) = File(dir, fileName(key) + ".json")
    private fun photoFile(key: String): File {
        if (!photosMigrated) {
            Backup.migratePhotos(filesDir)
            photosMigrated = true
        }
        return File(photoDir, fileName(key) + ".jpg")
    }
    private fun file3D(key: String) = File(dir, fileName(key) + ".3d.json")

    /** Whether a 2D map is saved under [key] (without reading it). */
    suspend fun has(key: String): Boolean = withContext(Dispatchers.IO) { file(key).exists() }

    /** Whether a 3D map is saved under [key]. */
    suspend fun has3D(key: String): Boolean = withContext(Dispatchers.IO) { file3D(key).exists() }

    suspend fun load(key: String): LedMap? = withContext(Dispatchers.IO) {
        val f = file(key)
        if (!f.exists()) return@withContext null
        try {
            json.decodeFromString(LedMap.serializer(), f.readText())
        } catch (e: Exception) {
            null
        }
    }

    /** Saves [map] with [photo]; without one the old photo is deleted, unless [keepPhoto] (a merged map in the old picture). */
    suspend fun save(key: String, map: LedMap, photo: GrayImage? = null, keepPhoto: Boolean = false) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val tmp = File(dir, "${file(key).name}.tmp")
        tmp.writeText(json.encodeToString(LedMap.serializer(), map))
        tmp.renameTo(file(key))
        if (photo != null) {
            photoDir.mkdirs()
            val ptmp = File(photoDir, "${photoFile(key).name}.tmp")
            ptmp.outputStream().use { photo.toBitmap(PHOTO_MAX_SIDE).compress(Bitmap.CompressFormat.JPEG, 80, it) }
            ptmp.renameTo(photoFile(key))
        } else if (!keepPhoto) {
            photoFile(key).delete()
        }
    }

    /** The reference photo saved with the map, or null. */
    suspend fun loadPhoto(key: String): Bitmap? = withContext(Dispatchers.IO) {
        val f = photoFile(key)
        if (f.exists()) BitmapFactory.decodeFile(f.path) else null
    }

    suspend fun delete(key: String) = withContext(Dispatchers.IO) {
        file(key).delete()
        photoFile(key).delete()
    }

    /** The 3D map of a device (with the views it was made from), or null. */
    suspend fun load3D(key: String): Saved3D? = withContext(Dispatchers.IO) {
        val f = file3D(key)
        if (!f.exists()) return@withContext null
        try {
            json.decodeFromString(Saved3D.serializer(), f.readText())
        } catch (e: Exception) {
            null
        }
    }

    suspend fun save3D(key: String, saved: Saved3D) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val tmp = File(dir, "${file3D(key).name}.tmp")
        tmp.writeText(json.encodeToString(Saved3D.serializer(), saved))
        tmp.renameTo(file3D(key))
    }

    suspend fun delete3D(key: String) = withContext(Dispatchers.IO) {
        file3D(key).delete()
    }

    companion object {
        const val PHOTO_MAX_SIDE = 640

        /** Photos of older versions moved out of `ledmaps/` (once per process; see [Backup.migratePhotos]). */
        @Volatile private var photosMigrated = false

        /** NaN is allowed: a 3D map's strip length ratio is NaN with fewer than two located neighbours. */
        val JSON = Json {
            ignoreUnknownKeys = true
            allowSpecialFloatingPointValues = true
        }

        fun fileName(key: String) = key.lowercase().replace(Regex("[^a-z0-9._-]"), "_")

        /** Grayscale bitmap of [this], downscaled (nearest) so the longer side is at most [maxSide]. */
        fun GrayImage.toBitmap(maxSide: Int): Bitmap {
            val f = max(1f, max(width, height).toFloat() / maxSide)
            val w = (width / f).roundToInt().coerceAtLeast(1)
            val h = (height / f).roundToInt().coerceAtLeast(1)
            val px = IntArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                val v = this[(x * f).toInt().coerceAtMost(width - 1), (y * f).toInt().coerceAtMost(height - 1)].toInt().coerceIn(0, 255)
                px[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
            return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        }
    }
}
