package de.soerface.raumlicht.data

import android.content.Context
import de.soerface.raumlicht.effects.EffectParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** What the user painted on a device's map, the map screen's settings and its effects. */
@Serializable
data class SavedPaint(
    /** `0xRRGGBB` per LED, 0 = off. */
    val colors: List<Int>,
    val brightness: Float = 1f,
    val tool: String? = null,
    val color: Int? = null,
    val hue: Float? = null,
    val customSelected: Boolean = false,
    val showPhoto: Boolean = true,
    /** Stroke width of Brush and Light, in LED spacings; null = default. */
    val brushSize: Float? = null,
    val lightSize: Float? = null,
    /** The 3D area's own tool and stroke widths; null (older versions: one for both) = those above. */
    val tool3D: String? = null,
    val brushSize3D: Float? = null,
    val lightSize3D: Float? = null,
    /** The room was last used in the 3D area; null = not chosen. */
    val view3D: Boolean? = null,
    /** 3D brush reach (BrushMode3D name). */
    val brushMode3D: String? = null,
    /** "PAINT" or "EFFECTS". */
    val mode: String? = null,
    /** Name of the selected effect kind. */
    val effect: String? = null,
    /** Parameters per effect kind name. */
    val effectParams: Map<String, EffectParams> = emptyMap(),
    /** The room's devices [colors] are indexed by; null for the single-device app. */
    val segments: List<de.soerface.raumlicht.rooms.MapSegment>? = null,
)

/** Painted states, one JSON file per device (same keys as [LedMapRepository]). */
class PaintRepository(context: Context) {
    private val dir = File(context.filesDir, "paint")
    private val json = Json { ignoreUnknownKeys = true }

    private fun file(key: String) = File(dir, LedMapRepository.fileName(key) + ".json")

    suspend fun load(key: String): SavedPaint? = withContext(Dispatchers.IO) {
        val f = file(key)
        if (!f.exists()) return@withContext null
        try {
            json.decodeFromString(SavedPaint.serializer(), f.readText())
        } catch (e: Exception) {
            null
        }
    }

    suspend fun save(key: String, paint: SavedPaint) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val tmp = File(dir, "${file(key).name}.tmp")
        tmp.writeText(json.encodeToString(SavedPaint.serializer(), paint))
        tmp.renameTo(file(key))
    }
}
