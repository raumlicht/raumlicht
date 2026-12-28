package de.soerface.raumlicht.export

import de.soerface.raumlicht.wled.WledClient
import de.soerface.raumlicht.wled.WledException
import de.soerface.raumlicht.wled.WledFiles
import de.soerface.raumlicht.wled.WledInfo
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Puts a GIF on a WLED and saves a preset that plays it with the "Image" effect. Only ever writes
 * a new file with our own name and an unused preset number, or replaces a preset showing one of
 * our files if asked to.
 *
 * WLED takes the file name from the segment's name, plays one image at a time and only reloads
 * when the name changes: so every export has a new file name.
 */
class WledGifInstaller(private val wled: WledFiles, private val pause: suspend (Long) -> Unit = { delay(it) }) {
    /** The device as found, for planning and installing. */
    class Plan(
        val info: WledInfo,
        val light: WledLightSettings,
        val presets: WledPresets,
        val presetsBytes: Int,
        val files: Map<String, Long>,
        val effect: Int,
        val layout: GifLayout,
    ) {
        /** Our files no preset shows any more (from an export that broke off). */
        val leftovers: List<String> = files.keys.filter { WledGif.OWN_FILE.matches(it) && !presets.uses(it) }

        /** The file that goes when preset [replace] is replaced (none if another preset shows it too). */
        fun oldFile(replace: Int?): String? =
            presets.own.firstOrNull { it.id == replace }?.file?.takeIf { it in files && !presets.uses(it, except = replace) }

        /** Bytes for the GIF, if it replaces preset [replace] (null: a new preset). */
        fun budget(replace: Int?): Int =
            WledGif.budget(info, presetsBytes, (leftovers + listOfNotNull(oldFile(replace))).sumOf { files.getValue(it) })
    }

    /** Reads what is needed and checks it. Changes nothing. */
    suspend fun inspect(roomLeds: Int): Plan = talking {
        val info = wled.info()
        WledGif.unsupported(info)?.let { throw GifExportException(it, "${info.arch} ${info.ver}") }
        if (roomLeds > info.leds.count) throw GifExportException(GifProblem.LED_COUNT, "$roomLeds / ${info.leds.count}")
        val layout = WledGif.layout(info)
        val files = wled.files()
        val light = WledLightSettings.parse(parse(wled.config()))
        val ownMap = info.leds.matrix != null || files.keys.any { LED_MAP.matches(it) }
        if (light.realtimeMainSegment || light.realtimeOffset != 0 || (!light.realtimeLedMap && ownMap)) {
            throw GifExportException(GifProblem.REALTIME_ORDER)
        }
        val effect = wled.effects().indexOf("Image")
        if (effect < 0) throw GifExportException(GifProblem.NO_IMAGE_EFFECT)
        val text = if (PRESETS in files) wled.read(PRESETS) else "{}"
        Plan(info, light, WledPresets.parse(text), text.toByteArray().size, files, effect, layout)
    }

    /**
     * Uploads [gif] and saves it as preset [name]; the WLED plays it from then on. Returns the
     * preset's number. If it fails, the new file is removed again. The old file of [replace] goes
     * first only if both do not fit.
     */
    suspend fun install(plan: Plan, gif: ByteArray, name: String, replace: Int?, id: Long, progress: (Float) -> Unit = {}): Int = talking {
        val preset = replace ?: plan.presets.free ?: throw GifExportException(GifProblem.NO_FREE_PRESET)
        val file = WledGif.fileName(id)
        check(file !in plan.files) { "$file exists" }
        if (gif.size > plan.budget(replace)) throw GifExportException(GifProblem.NO_SPACE)
        plan.leftovers.let { if (it.isNotEmpty()) remove(it) }
        val old = plan.oldFile(replace)
        val both = gif.size <= WledGif.budget(plan.info, plan.presetsBytes, plan.leftovers.sumOf { plan.files.getValue(it) })
        if (old != null && !both) remove(listOf(old))
        try {
            wled.upload(file, gif) { progress(it * 0.9f) }
            // WLED answers "ok" even if its storage ran full
            val stored = wled.files()[file]
            if (stored != gif.size.toLong()) throw GifExportException(GifProblem.UPLOAD_FAILED, "$stored / ${gif.size} bytes")
            play(plan, file)
            progress(0.95f)
            save(preset, name, file)
        } catch (e: Throwable) {
            withContext(NonCancellable) { runCatching { remove(listOf(file)) } }
            throw e
        }
        // the new one is safe: a leftover here is found again by the next export
        if (old != null && both) runCatching { wled.delete(old) }
        progress(1f)
        preset
    }

    private suspend fun play(plan: Plan, file: String) {
        val m = plan.info.leds.matrix.takeIf { plan.layout.height > 1 && it != null && it.w > 1 && it.h > 1 }
        wled.post(
            buildJsonObject {
                put("on", true)
                put("live", false)
                put("lor", 0)
                put("tt", 0)
                put("mainseg", 0)
                if (plan.light.realtimeFullBrightness) put("bri", 255)
                putJsonArray("seg") {
                    addJsonObject {
                        put("id", 0)
                        put("start", 0)
                        put("stop", m?.w ?: plan.info.leds.count)
                        if (m != null) {
                            put("startY", 0)
                            put("stopY", m.h)
                            put("rY", false)
                            put("mY", false)
                            put("tp", false)
                        }
                        put("grp", 1)
                        put("spc", 0)
                        put("of", 0)
                        put("m12", 0)
                        put("on", true)
                        put("frz", false)
                        put("bri", 255)
                        put("sel", true)
                        put("rev", false)
                        put("mi", false)
                        put("bm", 0)
                        put("n", file)
                        put("fx", plan.effect)
                        // 128 is the GIF's own speed; no blur
                        put("sx", 128)
                        put("ix", 0)
                    }
                    // only one segment at a time can show an image, and others would cover it
                    for (id in 1 until plan.info.leds.maxseg.coerceIn(1, 64)) addJsonObject {
                        put("id", id)
                        put("stop", 0)
                    }
                }
            },
        )
        // the effect opens the file with its next frame; WLED reports an error once
        repeat(TRIES) {
            pause(WAIT)
            val state = wled.rawState()
            val error = (state["error"] as? JsonPrimitive)?.intOrNull ?: 0
            if (error in PLAY_ERRORS) throw GifExportException(GifProblem.NOT_PLAYING, "WLED error $error")
            val seg = (state["seg"] as? JsonArray)?.firstOrNull() as? JsonObject
            val fx = (seg?.get("fx") as? JsonPrimitive)?.intOrNull
            if (it > 0 && seg?.segName() == file && fx == plan.effect) return
        }
        throw GifExportException(GifProblem.NOT_PLAYING)
    }

    private suspend fun save(preset: Int, name: String, file: String) {
        wled.post(
            buildJsonObject {
                put("psave", preset)
                put("n", WledGif.presetName(name))
                // with brightness and segment bounds
                put("ib", true)
                put("sb", true)
            },
        )
        repeat(TRIES) {
            pause(WAIT)
            // while WLED writes, the file can be incomplete
            val now = runCatching { WledPresets.parse(wled.read(PRESETS)) }.getOrNull()
            if (now != null && file in now.segmentNames(preset)) return
        }
        throw GifExportException(GifProblem.PRESET_NOT_SAVED)
    }

    /** Deletes our own [files]; one that is playing is stopped first (WLED keeps it open). */
    private suspend fun remove(files: List<String>) {
        require(files.all { WledGif.OWN_FILE.matches(it) })
        val segs = wled.rawState()["seg"] as? JsonArray
        val playing = segs.orEmpty().mapNotNull { s ->
            (s as? JsonObject)?.takeIf { it.segName() in files }?.let { (it["id"] as? JsonPrimitive)?.intOrNull }
        }
        if (playing.isNotEmpty()) {
            wled.post(
                buildJsonObject {
                    put("live", false)
                    put("tt", 0)
                    putJsonArray("seg") {
                        playing.forEach { id ->
                            addJsonObject {
                                put("id", id)
                                put("n", "")
                                put("fx", 0)
                            }
                        }
                    }
                },
            )
            pause(WAIT)
        }
        val there = wled.files().keys
        files.filter { it in there }.forEach { wled.delete(it) }
    }

    private fun parse(text: String): JsonObject =
        runCatching { WledClient.json.parseToJsonElement(text) as JsonObject }.getOrElse { throw WledException("Unexpected response from WLED", it) }

    /** WLED's refusals (401, 403) as [GifProblem.PIN]. */
    private suspend fun <T> talking(block: suspend () -> T): T = try {
        block()
    } catch (e: WledException) {
        if (e.httpCode == 401 || e.httpCode == 403) throw GifExportException(GifProblem.PIN, cause = e)
        throw e
    }

    private companion object {
        const val PRESETS = "presets.json"
        const val WAIT = 700L
        const val TRIES = 8
        val LED_MAP = Regex("ledmap\\d*\\.json")

        /** Out of memory (7, 8, 33, 34, 37). */
        val PLAY_ERRORS = setOf(7, 8, 33, 34, 37)
    }
}
