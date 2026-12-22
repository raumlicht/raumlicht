package de.soerface.ledstrip.data

import android.content.Context
import de.soerface.ledstrip.calibration.LedMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File

/** Calibrated LED maps, one JSON file per device (keyed by host, or "demo"). */
class LedMapRepository(context: Context) {
    private val dir = File(context.filesDir, "ledmaps")
    private val json = Json { ignoreUnknownKeys = true }

    private fun file(key: String) = File(dir, key.lowercase().replace(Regex("[^a-z0-9._-]"), "_") + ".json")

    suspend fun load(key: String): LedMap? = withContext(Dispatchers.IO) {
        val f = file(key)
        if (!f.exists()) return@withContext null
        try {
            json.decodeFromString(LedMap.serializer(), f.readText())
        } catch (e: Exception) {
            null
        }
    }

    suspend fun save(key: String, map: LedMap) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val tmp = File(dir, "${file(key).name}.tmp")
        tmp.writeText(json.encodeToString(LedMap.serializer(), map))
        tmp.renameTo(file(key))
    }

    suspend fun delete(key: String) = withContext(Dispatchers.IO) { file(key).delete() }
}
