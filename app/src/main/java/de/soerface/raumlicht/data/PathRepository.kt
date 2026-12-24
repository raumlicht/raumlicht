package de.soerface.raumlicht.data

import android.content.Context
import de.soerface.raumlicht.rooms.LightPaths
import de.soerface.raumlicht.rooms.SavedPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The light paths of each room (Path effect), one JSON file per room, keyed like its maps (the room's storage key). */
class PathRepository(context: Context) {
    private val dir = File(context.filesDir, "paths")

    private fun file(key: String) = File(dir, LedMapRepository.fileName(key) + ".json")

    /** The room's paths, or null if it has none saved yet. */
    suspend fun load(key: String): SavedPaths? = withContext(Dispatchers.IO) {
        val f = file(key)
        if (!f.exists()) return@withContext null
        try {
            LightPaths.decode(f.readText())
        } catch (e: Exception) {
            null
        }
    }

    suspend fun save(key: String, paths: SavedPaths) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val tmp = File(dir, "${file(key).name}.tmp")
        tmp.writeText(LightPaths.encode(paths))
        tmp.renameTo(file(key))
    }
}
