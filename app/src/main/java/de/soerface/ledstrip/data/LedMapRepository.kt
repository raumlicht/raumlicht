package de.soerface.ledstrip.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import de.soerface.ledstrip.calibration.GrayImage
import de.soerface.ledstrip.calibration.LedMap
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Calibrated LED maps, one JSON file per device (keyed by host, or "demo"), each with the
 * calibration's reference photo as a small grayscale JPEG next to it.
 */
class LedMapRepository(context: Context) {
    private val dir = File(context.filesDir, "ledmaps")
    private val json = Json { ignoreUnknownKeys = true }

    private fun file(key: String) = File(dir, fileName(key) + ".json")
    private fun photoFile(key: String) = File(dir, fileName(key) + ".jpg")

    suspend fun load(key: String): LedMap? = withContext(Dispatchers.IO) {
        val f = file(key)
        if (!f.exists()) return@withContext null
        try {
            json.decodeFromString(LedMap.serializer(), f.readText())
        } catch (e: Exception) {
            null
        }
    }

    suspend fun save(key: String, map: LedMap, photo: GrayImage? = null) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val tmp = File(dir, "${file(key).name}.tmp")
        tmp.writeText(json.encodeToString(LedMap.serializer(), map))
        tmp.renameTo(file(key))
        if (photo != null) {
            val ptmp = File(dir, "${photoFile(key).name}.tmp")
            ptmp.outputStream().use { photo.toBitmap(PHOTO_MAX_SIDE).compress(Bitmap.CompressFormat.JPEG, 80, it) }
            ptmp.renameTo(photoFile(key))
        } else {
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

    companion object {
        const val PHOTO_MAX_SIDE = 640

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
