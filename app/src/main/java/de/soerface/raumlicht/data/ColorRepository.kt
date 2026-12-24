package de.soerface.raumlicht.data

import android.content.Context
import de.soerface.raumlicht.effects.SavedColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File

/** The app's custom colours and palettes (app-wide, not per room): `files/colors.json`. */
class ColorRepository(context: Context) {
    private val file = File(context.filesDir, "colors.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    suspend fun load(): SavedColors = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext SavedColors()
        try {
            json.decodeFromString(SavedColors.serializer(), file.readText())
        } catch (e: Exception) {
            file.copyTo(File(file.path + ".bad"), overwrite = true)
            SavedColors()
        }
    }

    suspend fun save(colors: SavedColors) = withContext(Dispatchers.IO) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.encodeToString(SavedColors.serializer(), colors))
        tmp.renameTo(file)
    }
}
