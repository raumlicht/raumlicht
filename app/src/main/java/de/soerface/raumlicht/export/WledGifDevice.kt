package de.soerface.raumlicht.export

import de.soerface.raumlicht.wled.WledClient
import de.soerface.raumlicht.wled.WledInfo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** Why an animation cannot be saved on the WLED. */
enum class GifProblem {
    /** Several WLEDs in the view: the first version does one. */
    SEVERAL_DEVICES,
    /** Not reached, or not over the network (USB, demo). */
    NO_NETWORK,
    NOT_ESP32,
    TOO_OLD,
    /** The firmware was built without the "Image" effect. */
    NO_IMAGE_EFFECT,
    /** The effect only shows music. */
    NEEDS_MUSIC,
    /** Path without a path. */
    NOTHING_TO_SHOW,
    /** The room has another number of LEDs than the WLED. */
    LED_COUNT,
    /** Matrix larger than the decoder manages, or LEDs outside the matrix. */
    MATRIX,
    /** WLED's settings for realtime data give the LEDs another order than its own effects. */
    REALTIME_ORDER,
    /** Settings locked with a PIN. */
    PIN,
    NO_SPACE,
    NO_FREE_PRESET,
    UPLOAD_FAILED,
    /** WLED did not start the effect or save the preset. */
    NOT_PLAYING,
    PRESET_NOT_SAVED,
    /** The preset to replace was changed or deleted while the animation was made. */
    PRESET_CHANGED,
}

/** Whether a saved animation plays when the WLED starts (its boot preset). */
sealed interface StartPreset {
    /** It does. */
    data object Set : StartPreset

    /** Not asked for: the WLED starts with preset [boot] (0: none, null: unknown), named [name] (null: no such preset). */
    data class Other(val boot: Int?, val name: String?) : StartPreset

    /** Asked for, but the WLED starts with [boot] still: someone else made it the start preset meanwhile, or WLED did not take ours. */
    data class Kept(val boot: Int, val name: String?) : StartPreset

    /** Asked for, but whether it worked is unknown: [detail]. */
    data class Failed(val detail: String) : StartPreset
}

class GifExportException(val problem: GifProblem, val detail: String? = null, cause: Throwable? = null) :
    Exception(listOfNotNull(problem.name, detail).joinToString(": "), cause)

/** What WLED 16's "Image" effect needs, read from WLED's own source (v16.0.0 and v16.1.0). */
object WledGif {
    const val MIN_MAJOR = 16

    /** Our files on the WLED; nothing else is ever replaced or deleted. */
    val OWN_FILE = Regex("raumlicht-[0-9a-z]+\\.gif")

    fun fileName(id: Long): String = "raumlicht-${id.toString(36)}.gif"

    /** The major version of `ver` ("16.1.0-rc1" -> 16, "v16.0" -> 16, "0.15.3" -> 0), or null. */
    fun majorVersion(ver: String): Int? =
        Regex("^v?(\\d+)(?:\\.|-|$)").find(ver.trim())?.groupValues?.get(1)?.toIntOrNull()

    /**
     * What `/json/info` alone tells, for showing the option at all: an ESP32 with WLED 16. All
     * ESP32 kinds count ("esp32", "ESP32-S2", "ESP32-S3", "ESP32-C3"): WLED's stock builds switch
     * the GIF decoder on for every one of them (`esp32_all_variants` in platformio.ini), and never
     * for the ESP8266. Whether this very firmware has the effect is asked when exporting.
     */
    fun unsupported(info: WledInfo): GifProblem? = when {
        !info.arch.startsWith("esp32", ignoreCase = true) -> GifProblem.NOT_ESP32
        (majorVersion(info.ver) ?: 0) < MIN_MAJOR -> GifProblem.TOO_OLD
        else -> null
    }

    /** The GIF's layout for this WLED ([layout] throws if it has none). */
    fun layout(info: WledInfo): GifLayout {
        val m = info.leds.matrix
        val n = info.leds.count
        if (n <= 0) throw GifExportException(GifProblem.LED_COUNT, "0")
        // one row or column is a strip to WLED, too
        if (m == null || m.w <= 1 || m.h <= 1) return GifLayout.strip(n)
        if (m.w > GifLayout.MAX_MATRIX_WIDTH || m.h > GifLayout.MAX_HEIGHT || n > m.w * m.h) throw GifExportException(GifProblem.MATRIX, "${m.w} x ${m.h}, $n LEDs")
        return GifLayout.matrix(m.w, m.h, n)
    }

    /**
     * Bytes a GIF may have: what is free plus [reclaimed] (our older file), less a reserve. WLED
     * refuses to grow presets.json unless it could copy the whole file and 9000 bytes more, and
     * LittleFS needs blocks for rewriting the settings. `fs` counts in 1000 bytes, rounded down.
     */
    fun budget(info: WledInfo, presetsBytes: Int, reclaimed: Long = 0): Int {
        val fs = info.fs
        val free = (fs.t - fs.u - 1) * 1000L + reclaimed
        val reserve = maxOf(MIN_RESERVE, presetsBytes + 9_000L + 6 * BLOCK)
        // whole blocks, and a little of each for LittleFS' own pointers
        return ((free - reserve) * 0.99).toLong().coerceIn(0, MAX_BYTES).toInt()
    }

    private const val BLOCK = 4096L
    private const val MIN_RESERVE = 40_000L

    /** Boards with 16 MB flash have up to 9 MB of files; more than this only makes the upload long. */
    private const val MAX_BYTES = 3_000_000L

    /** A name as WLED stores it: at most 32 bytes, no half characters. */
    fun presetName(name: String): String {
        val s = name.trim().ifEmpty { "Raumlicht" }
        var end = s.length
        while (s.substring(0, end).toByteArray().size > 32) end = s.offsetByCodePoints(end, -1)
        return s.substring(0, end).trim()
    }
}

/** The settings in `/json/cfg` that decide how the live stream and an effect differ. */
data class WledLightSettings(
    /** Gamma for WLED's own effects (1 = off). */
    val gamma: Double = 2.2,
    /** The live stream is spared that gamma. */
    val realtimeWithoutGamma: Boolean = true,
    /** The live stream follows WLED's LED map, like effects do. */
    val realtimeLedMap: Boolean = true,
    /** The live stream only fills the main segment. */
    val realtimeMainSegment: Boolean = false,
    val realtimeOffset: Int = 0,
    /** The live stream ignores WLED's brightness. */
    val realtimeFullBrightness: Boolean = false,
) {
    val liveGamma: Double get() = if (realtimeWithoutGamma) 1.0 else gamma

    companion object {
        fun parse(cfg: JsonObject): WledLightSettings {
            val gc = cfg.path("light", "gc") as? JsonObject
            val live = cfg.path("if", "live") as? JsonObject
            return WledLightSettings(
                gamma = (gc?.get("col") as? JsonPrimitive)?.doubleOrNull?.takeIf { it in 0.1..3.0 } ?: 2.2,
                realtimeWithoutGamma = live.bool("no-gc", true),
                realtimeLedMap = live.bool("rlm", true),
                realtimeMainSegment = live.bool("mso", false),
                realtimeOffset = (live?.get("offset") as? JsonPrimitive)?.intOrNull ?: 0,
                realtimeFullBrightness = live.bool("maxbri", false),
            )
        }

        private fun JsonObject?.bool(key: String, default: Boolean) = (this?.get(key) as? JsonPrimitive)?.booleanOrNull ?: default
    }
}

/** WLED's `presets.json`, as far as we need it. */
class WledPresets(private val root: JsonObject) {
    class Own(val id: Int, val name: String, val file: String)

    private fun preset(id: Int): JsonObject? = (root[id.toString()] as? JsonObject)?.takeIf { it.isNotEmpty() }

    /** Segment names of a preset: the "Image" effect's file names among them. */
    fun segmentNames(id: Int): List<String> = when (val seg = preset(id)?.get("seg")) {
        is JsonArray -> seg.mapNotNull { it.segName() }
        is JsonObject -> listOfNotNull(seg.segName())
        else -> emptyList()
    }

    /** Presets showing one of our files. */
    val own: List<Own> = IDS.mapNotNull { id ->
        segmentNames(id).firstOrNull { WledGif.OWN_FILE.matches(it) }?.let { Own(id, (preset(id)?.get("n") as? JsonPrimitive)?.contentOrNull ?: "$id", it) }
    }

    /** The first unused number, or null if all 250 are taken. */
    val free: Int? = IDS.firstOrNull { preset(it) == null }

    /** The name of preset [id] (its number if it has none), or null if there is no such preset. */
    fun name(id: Int): String? = preset(id)?.let { (it["n"] as? JsonPrimitive)?.contentOrNull ?: "$id" }

    /**
     * True if an export may make itself the start preset without asking: the WLED starts with
     * none ([boot] 0), with one that no longer exists, or with one of ours. False if unknown (null).
     */
    fun bootFree(boot: Int?): Boolean = boot != null && (boot <= 0 || name(boot) == null || own.any { it.id == boot })

    /** True if a preset other than [except] shows [file]. */
    fun uses(file: String, except: Int? = null): Boolean = IDS.any { it != except && file in segmentNames(it) }

    companion object {
        private val IDS = 1..250

        fun parse(text: String): WledPresets = WledPresets(
            runCatching { WledClient.json.parseToJsonElement(text) as JsonObject }.getOrElse { throw GifExportException(GifProblem.PRESET_NOT_SAVED, "presets.json", it) },
        )
    }
}

internal fun JsonElement.segName(): String? = ((this as? JsonObject)?.get("n") as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.path(vararg keys: String): JsonElement? {
    var e: JsonElement? = this
    for (k in keys) e = (e as? JsonObject)?.get(k)
    return e
}
