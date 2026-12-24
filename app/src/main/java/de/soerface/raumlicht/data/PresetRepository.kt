package de.soerface.raumlicht.data

import android.content.Context
import de.soerface.raumlicht.rooms.Presets
import de.soerface.raumlicht.rooms.SavedPresets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The presets and the playlist of each room, one JSON file per room (keyed like its maps: the room's storage key). */
class PresetRepository(context: Context) {
    private val dir = File(context.filesDir, "presets")

    private fun file(key: String) = File(dir, LedMapRepository.fileName(key) + ".json")

    /** The room's presets, or null if none were saved yet. */
    suspend fun load(key: String): SavedPresets? = withContext(Dispatchers.IO) {
        val f = file(key)
        if (!f.exists()) return@withContext null
        try {
            Presets.decode(f.readText())
        } catch (e: Exception) {
            // unreadable: keep a copy, start empty
            f.copyTo(File(f.path + ".bad"), overwrite = true)
            null
        }
    }

    suspend fun save(key: String, presets: SavedPresets) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val tmp = File(dir, "${file(key).name}.tmp")
        tmp.writeText(Presets.encode(presets))
        tmp.renameTo(file(key))
    }
}
