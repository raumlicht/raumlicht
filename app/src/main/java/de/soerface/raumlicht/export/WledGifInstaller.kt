package de.soerface.raumlicht.export

import de.soerface.raumlicht.wled.WledClient
import de.soerface.raumlicht.wled.WledException
import de.soerface.raumlicht.wled.WledFiles
import de.soerface.raumlicht.wled.WledInfo
import kotlinx.coroutines.CancellationException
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
    /** True once [install] deleted (or may have) the file of the preset to replace before the new one was safe. */
    var oldRemoved = false
        private set

    /** The device as found, for planning and installing. */
    class Plan(
        val info: WledInfo,
        val light: WledLightSettings,
        val presets: WledPresets,
        val presetsBytes: Int,
        val files: Map<String, Long>,
        val effect: Int,
        val layout: GifLayout,
        /** The preset the WLED applies when it starts (0: none, null: unknown). */
        val boot: Int?,
    ) {
        /** The saved animation may become the start preset without asking (see [WledPresets.bootFree]). */
        val bootFree: Boolean get() = presets.bootFree(boot)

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
        val cfg = parse(wled.config())
        val light = WledLightSettings.parse(cfg)
        val ownMap = info.leds.matrix != null || files.keys.any { LED_MAP.matches(it) }
        if (light.realtimeMainSegment || light.realtimeOffset != 0 || (!light.realtimeLedMap && ownMap)) {
            throw GifExportException(GifProblem.REALTIME_ORDER)
        }
        val effect = wled.effects().indexOf("Image")
        if (effect < 0) throw GifExportException(GifProblem.NO_IMAGE_EFFECT)
        val (presets, bytes) = presets(files)
        Plan(info, light, presets, bytes, files, effect, layout, info.leds.bootps ?: (cfg.path("def", "ps") as? JsonPrimitive)?.intOrNull)
    }

    /** The saved animation with its preset number. */
    class Installed(val preset: Int, val start: StartPreset)

    /** The presets and the size of their file. */
    private suspend fun presets(files: Map<String, Long>): Pair<WledPresets, Int> {
        if (PRESETS !in files) return WledPresets.parse("{}") to 2
        var tries = 0
        while (true) {
            val text = wled.read(PRESETS)
            try {
                return WledPresets.parse(text) to text.toByteArray().size
            } catch (e: GifExportException) {
                // while WLED writes, the file can be incomplete
                if (++tries >= 3) throw e
                pause(WAIT)
            }
        }
    }

    /** [plan] with the files, presets and free space of now. */
    private suspend fun again(plan: Plan): Plan {
        val files = wled.files()
        val (presets, bytes) = presets(files)
        val info = wled.info()
        return Plan(info, plan.light, presets, bytes, files, plan.effect, plan.layout, info.leds.bootps ?: plan.boot)
    }

    /** The number to save as: [replace] if it still shows the file it did in [plan], else one that is free [now]. */
    private fun slot(plan: Plan, now: WledPresets, replace: Int?): Int {
        if (replace == null) return now.free ?: throw GifExportException(GifProblem.NO_FREE_PRESET)
        val file = plan.presets.own.firstOrNull { it.id == replace }?.file
        if (file == null || file !in now.segmentNames(replace)) throw GifExportException(GifProblem.PRESET_CHANGED)
        return replace
    }

    /**
     * Uploads [gif] and saves it as preset [name]; the WLED plays it from then on, and with [boot]
     * also when it starts. If it fails or is cancelled before the preset is being saved, the new
     * file is removed again; from then on it is finished. The old file of [replace] goes first only
     * if both do not fit ([oldRemoved]).
     *
     * The start preset is set with the preset, as WLED's own preset editor does (`bootps` in
     * `psave`); WLED takes it only with the preset. One that someone else set while the animation
     * was made stays, and a start preset that would point to the number without [boot] is cleared. [saving] is called when there is no way back any more.
     */
    suspend fun install(
        plan: Plan,
        gif: ByteArray,
        name: String,
        replace: Int?,
        id: Long,
        boot: Boolean = false,
        saving: () -> Unit = {},
        progress: (Float) -> Unit = {},
    ): Installed = talking {
        // rendering took minutes: someone else may have saved presets or files
        val now = again(plan)
        slot(plan, now.presets, replace)
        val file = WledGif.fileName(id)
        check(file !in now.files) { "$file exists" }
        if (gif.size > now.budget(replace)) throw GifExportException(GifProblem.NO_SPACE)
        val refused = if (now.leftovers.isEmpty()) null else attempt { remove(now.leftovers) }
        val cleared = if (refused == null) now.leftovers.sumOf { now.files.getValue(it) } else 0L
        val old = now.oldFile(replace)
        val both = gif.size <= WledGif.budget(now.info, now.presetsBytes, cleared)
        if (!both) {
            // leftovers that stay only matter if their space is needed
            if (refused != null && gif.size > WledGif.budget(now.info, now.presetsBytes, old?.let { now.files.getValue(it) } ?: 0L)) throw refused
            if (old != null) removeOld(old)
        }
        var bootNow: Int? = null
        val preset = try {
            wled.upload(file, gif) { progress(it * 0.9f) }
            // WLED answers "ok" even if its storage ran full
            val stored = wled.files()[file]
            if (stored != gif.size.toLong()) throw GifExportException(GifProblem.UPLOAD_FAILED, "$stored / ${gif.size} bytes")
            play(now, file)
            progress(0.95f)
            // the start preset must not fail the export: as read before if WLED does not answer now
            bootNow = try {
                wled.info().leds.bootps
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: now.boot
            // right before saving: psave overwrites whatever is there
            slot(plan, presets(wled.files()).first, replace)
        } catch (e: Throwable) {
            withContext(NonCancellable) { runCatching { remove(listOf(file)) } }
            throw e
        }
        // once asked, WLED may save the preset at any time: the file must stay, also if the dialog is closed
        val bootps = when {
            // what the user saw, chose over that, or free: anything else was set meanwhile and stays
            boot && (bootNow == plan.boot || now.presets.bootFree(bootNow) || bootNow == preset) -> preset
            // saved where the WLED starts from (our own, or a preset deleted since): only if asked to
            !boot && bootNow == preset -> 0
            else -> null
        }
        saving()
        val start = withContext(NonCancellable) {
            val saved = save(preset, name, file, bootps)
            // the new one is safe: a leftover here is found again by the next export
            if (old != null && both && !saved.uses(old)) runCatching { wled.delete(old) }
            started(boot, bootps ?: bootNow, preset, saved)
        }
        progress(1f)
        Installed(preset, start)
    }

    /** Whether [preset] is the start preset now; [expected] the start preset as it should be. Never throws: the preset is saved. */
    private suspend fun started(wanted: Boolean, expected: Int?, preset: Int, presets: WledPresets): StartPreset {
        val boot = try {
            wled.info().leds.bootps ?: expected
        } catch (e: Exception) {
            if (wanted) return StartPreset.Failed(e.message ?: e.toString())
            expected
        }
        return when {
            boot == preset -> StartPreset.Set
            boot == null -> if (wanted) StartPreset.Failed("WLED does not tell its start preset") else StartPreset.Other(null, null)
            wanted -> StartPreset.Kept(boot, presets.name(boot))
            else -> StartPreset.Other(boot, presets.name(boot))
        }
    }

    /** Deletes the [old] file to make room and notes it in [oldRemoved]. */
    private suspend fun removeOld(old: String) {
        var asked = false
        try {
            remove(listOf(old)) { asked = true }
            oldRemoved = true
        } catch (e: WledException) {
            // without an HTTP error only the answer may be lost: look, and if that fails too, expect the worst
            if (asked && e.httpCode == null) oldRemoved = runCatching { old !in wled.files() }.getOrDefault(true)
            throw e
        }
    }

    /** Runs [block]; what went wrong, or null. */
    private suspend fun attempt(block: suspend () -> Unit): Exception? = try {
        block()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e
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

    /**
     * Saves the running state as [preset], and makes [bootps] the start preset if not null; the
     * presets with it. The [file] only goes if WLED clearly refused.
     */
    private suspend fun save(preset: Int, name: String, file: String, bootps: Int?): WledPresets {
        try {
            wled.post(
                buildJsonObject {
                    put("psave", preset)
                    put("n", WledGif.presetName(name))
                    // with brightness and segment bounds
                    put("ib", true)
                    put("sb", true)
                    // WLED sets it before saving the preset, and writes its settings (presets.cpp, savePreset)
                    if (bootps != null) put("bootps", bootps)
                },
            )
        } catch (e: WledException) {
            if (e.httpCode != null) {
                runCatching { remove(listOf(file)) }
                throw e
            }
            // only the answer may be lost: look
        }
        repeat(TRIES) {
            pause(WAIT)
            // while WLED writes, the file can be incomplete
            val now = runCatching { WledPresets.parse(wled.read(PRESETS)) }.getOrNull()
            if (now != null && file in now.segmentNames(preset)) return now
        }
        throw GifExportException(GifProblem.PRESET_NOT_SAVED)
    }

    /**
     * Deletes our own [files]; one that is playing is stopped first (WLED keeps it open).
     * [deleting] is called right before the first request to delete.
     */
    private suspend fun remove(files: List<String>, deleting: () -> Unit = {}) {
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
        files.filter { it in there }.forEach {
            deleting()
            wled.delete(it)
        }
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
