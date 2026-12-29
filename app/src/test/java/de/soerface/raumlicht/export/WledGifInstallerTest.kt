package de.soerface.raumlicht.export

import de.soerface.raumlicht.wled.WledClient
import de.soerface.raumlicht.wled.WledException
import de.soerface.raumlicht.wled.WledFiles
import de.soerface.raumlicht.wled.WledInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The part of WLED the export talks to, as its source describes it. */
private class FakeWled(
    var info: WledInfo = WledInfo(ver = "16.1.0", arch = "esp32", leds = WledInfo.Leds(count = 100), fs = WledInfo.Fs(69, 983)),
    presets: String = """{"0":{},"1":{"n":"Mine","seg":[{"id":0,"n":"holiday.gif"}]}}""",
) : WledFiles {
    val stored = linkedMapOf("presets.json" to presets.toByteArray(), "cfg.json" to ByteArray(3000), "holiday.gif" to ByteArray(5000))
    var cfg = "{}"
    var effects = listOf("Solid", "Blink", "Image")
    var segments: List<JsonObject> = emptyList()
    val log = ArrayList<String>()
    var pin = false
    var keep = Int.MAX_VALUE
    var playError = 0
    var savesPresets = true
    var onUpload: () -> Unit = {}
    var onSave: () -> Unit = {}

    /** WLED's start preset (`bootps` in `/json/info`, `def.ps` in `/json/cfg`); null: not in `/json/info`. */
    var boot: Int? = 0
    var infoFails = false
    var ignoresBoot = false

    /** The answer to a delete: 403 as WLED 16.1 gives it to an origin it does not know. */
    var refusesDelete = false

    /** Deletes arrive, their answers do not. */
    var losesDeleteAnswer = false

    /** What the upload reports to, for calling it late. */
    var report: (Float) -> Unit = {}

    fun setPreset(id: Int, json: String?) {
        val old = WledClient.json.parseToJsonElement(stored.getValue("presets.json").decodeToString()).jsonObject
        val new = if (json == null) old - "$id" else old + ("$id" to WledClient.json.parseToJsonElement(json))
        stored["presets.json"] = JsonObject(new).toString().toByteArray()
    }

    override suspend fun info(): WledInfo {
        if (infoFails) throw WledException("Cannot reach 10.0.0.2")
        return info.copy(leds = info.leds.copy(bootps = boot))
    }

    override suspend fun config() = cfg
    override suspend fun effects() = effects
    override suspend fun rawState() = buildJsonObject {
        if (playError != 0 && segments.isNotEmpty()) put("error", playError)
        put("seg", JsonArray(segments))
    }

    override suspend fun post(state: JsonObject) {
        (state["seg"] as? JsonArray)?.let { s ->
            log.add("play " + s[0].jsonObject["n"]!!.jsonPrimitive.content)
            segments = s.map { it.jsonObject }.filter { it["stop"]?.jsonPrimitive?.int != 0 }
        }
        state["psave"]?.let { id ->
            log.add("save ${id.jsonPrimitive.int}")
            // set right away, before the preset is written (presets.cpp, savePreset)
            state["bootps"]?.takeUnless { ignoresBoot }?.let {
                boot = it.jsonPrimitive.int
                log.add("boot $boot")
            }
            onSave()
            if (savesPresets) {
                val old = WledClient.json.parseToJsonElement(read("presets.json")).jsonObject
                stored["presets.json"] = JsonObject(old + (id.jsonPrimitive.content to JsonObject(mapOf("n" to state["n"]!!, "seg" to JsonArray(segments))))).toString().toByteArray()
            }
        }
    }

    override suspend fun files(): Map<String, Long> {
        if (pin) throw WledException("HTTP 401", httpCode = 401)
        return stored.mapValues { it.value.size.toLong() }
    }

    override suspend fun read(name: String) = stored.getValue(name).decodeToString()
    override suspend fun upload(name: String, bytes: ByteArray, progress: (Float) -> Unit) {
        log.add("upload")
        report = progress
        stored[name] = bytes.copyOf(minOf(keep, bytes.size))
        onUpload()
    }

    override suspend fun delete(name: String) {
        if (refusesDelete) throw WledException("HTTP 403", httpCode = 403)
        log.add("delete $name")
        assertFalse("$name is playing", segments.any { it["n"]?.jsonPrimitive?.content == name })
        checkNotNull(stored.remove(name))
        if (losesDeleteAnswer) throw WledException("timeout")
    }

    fun presets() = WledPresets.parse(stored.getValue("presets.json").decodeToString())
}

@OptIn(ExperimentalCoroutinesApi::class)
class WledGifInstallerTest {
    private val gif = ByteArray(200_000) { it.toByte() }

    private suspend fun problem(wled: FakeWled, block: suspend (WledGifInstaller) -> Unit): GifProblem? = try {
        block(WledGifInstaller(wled) {})
        fail("no problem")
        null
    } catch (e: GifExportException) {
        e.problem
    }

    @Test
    fun savesANewPresetAndKeepsEverythingElse() = runTest {
        val w = FakeWled()
        val before = w.stored.toMap()
        val i = WledGifInstaller(w) {}
        val plan = i.inspect(100)
        assertTrue("inspecting changes nothing", w.log.isEmpty())
        assertEquals(2, i.install(plan, gif, null, 1000).preset)
        assertEquals(listOf(2 to "Raumlicht"), w.presets().own.map { it.id to it.name })
        assertEquals(listOf("holiday.gif"), w.presets().segmentNames(1))
        assertEquals(before.keys + "raumlicht-rs.gif", w.stored.keys)
        for (f in listOf("cfg.json", "holiday.gif")) assertTrue(f, before[f] === w.stored[f])
        val seg = w.segments.single()
        assertEquals("2", seg["fx"].toString())
        assertEquals("100", seg["stop"].toString())
        assertEquals("128", seg["sx"].toString())
    }

    @Test
    fun replacesItsOwnPreset() = runTest {
        val w = FakeWled()
        val i = WledGifInstaller(w) {}
        i.install(i.inspect(100), gif, null, 1000)
        val again = i.inspect(100)
        assertEquals(listOf(2), again.presets.own.map { it.id })
        assertTrue(again.budget(2) > again.budget(null))
        w.log.clear()
        assertEquals(2, i.install(again, gif, 2, 2000).preset)
        // the new one is safe before the old one goes
        assertEquals("delete raumlicht-rs.gif", w.log.last())
        assertEquals(listOf("Raumlicht"), w.presets().own.map { it.name })
        assertEquals(1, w.stored.keys.count { WledGif.OWN_FILE.matches(it) })
    }

    @Test
    fun theOldFileGoesFirstIfBothDoNotFit() = runTest {
        val w = FakeWled()
        val i = WledGifInstaller(w) {}
        i.install(i.inspect(100), ByteArray(600_000), null, 1000)
        w.info = w.info.copy(fs = WledInfo.Fs(69 + 600, 983))
        w.log.clear()
        i.install(i.inspect(100), ByteArray(700_000), 2, 2000)
        assertTrue("${w.log}", w.log.indexOf("delete raumlicht-rs.gif") in 0 until w.log.indexOf("upload"))
    }

    @Test
    fun leftoversOfABrokenExportGo() = runTest {
        val w = FakeWled()
        w.stored["raumlicht-old.gif"] = ByteArray(1000)
        val i = WledGifInstaller(w) {}
        val plan = i.inspect(100)
        assertEquals(listOf("raumlicht-old.gif"), plan.leftovers)
        i.install(plan, gif, null, 1000)
        assertFalse("raumlicht-old.gif" in w.stored)
    }

    @Test
    fun failuresTakeTheFileBack() = runTest {
        for ((change, expected) in listOf<Pair<(FakeWled) -> Unit, GifProblem>>(
            { w: FakeWled -> w.keep = 1234 } to GifProblem.UPLOAD_FAILED,
            { w: FakeWled -> w.playError = 8 } to GifProblem.NOT_PLAYING,
        )) {
            val w = FakeWled()
            val before = w.stored.toMap()
            change(w)
            assertEquals(expected, problem(w) { it.install(it.inspect(100), gif, null, 1000) })
            assertEquals(before, w.stored.toMap())
        }
    }

    @Test
    fun cancellingTakesTheFileBack() = runTest {
        val w = FakeWled()
        val before = w.stored.toMap()
        w.onUpload = { throw CancellationException() }
        val i = WledGifInstaller(w) {}
        val e = runCatching { i.install(i.inspect(100), gif, null, 1000) }.exceptionOrNull()
        assertTrue("$e", e is CancellationException)
        assertEquals(before, w.stored.toMap())
    }

    @Test
    fun aNumberTakenWhileRenderingIsNotOverwritten() = runTest {
        val w = FakeWled()
        val i = WledGifInstaller(w) {}
        val plan = i.inspect(100)
        w.setPreset(2, """{"n":"Theirs","seg":[]}""")
        // and another one during the upload
        w.onUpload = { w.setPreset(3, """{"n":"Late","seg":[]}""") }
        assertEquals(4, i.install(plan, gif, null, 1000).preset)
        assertTrue(w.stored.getValue("presets.json").decodeToString().let { "Theirs" in it && "Late" in it })
    }

    @Test
    fun aPresetChangedMeanwhileIsNotReplaced() = runTest {
        for (early in listOf(true, false)) for (json in listOf(
            null,
            """{"n":"Theirs","seg":[{"id":0,"n":"holiday.gif"}]}""",
            // renamed to keep it
            """{"n":"Keep","seg":[{"id":0,"n":"${WledGif.fileName(1000)}"}]}""",
        )) {
            val w = FakeWled()
            val i = WledGifInstaller(w) {}
            i.install(i.inspect(100), gif, null, 1000)
            val plan = i.inspect(100)
            w.log.clear()
            if (early) w.setPreset(2, json) else w.onUpload = { w.setPreset(2, json) }
            assertEquals(GifProblem.PRESET_CHANGED, problem(w) { it.install(plan, gif, 2, 2000) })
            assertEquals(!early, "upload" in w.log)
            assertFalse("save 2" in w.log)
            assertFalse(WledGif.fileName(2000) in w.stored)
        }
    }

    @Test
    fun aLeftoverThatStaysDoesNotStopTheExport() = runTest {
        val w = FakeWled()
        w.stored["raumlicht-old.gif"] = ByteArray(1000)
        w.refusesDelete = true
        val i = WledGifInstaller(w) {}
        assertEquals(2, i.install(i.inspect(100), gif, null, 1000).preset)
        // unless its space is needed: nothing is uploaded then
        val full = FakeWled(info = FakeWled().info.copy(fs = WledInfo.Fs(700, 983)))
        full.stored["raumlicht-old.gif"] = ByteArray(300_000)
        full.refusesDelete = true
        assertEquals(GifProblem.PIN, problem(full) { it.install(it.inspect(100), ByteArray(400_000), null, 1000) })
        assertFalse("upload" in full.log)
    }

    @Test
    fun aFileUsedMeanwhileIsNoLeftover() = runTest {
        val w = FakeWled()
        w.stored["raumlicht-old.gif"] = ByteArray(1000)
        val i = WledGifInstaller(w) {}
        val plan = i.inspect(100)
        w.setPreset(7, """{"n":"Other phone","seg":[{"id":0,"n":"raumlicht-old.gif"}]}""")
        i.install(plan, gif, null, 1000)
        assertTrue("raumlicht-old.gif" in w.stored)
    }

    @Test
    fun anUnconfirmedPresetKeepsBothFiles() = runTest {
        val w = FakeWled()
        val i = WledGifInstaller(w) {}
        i.install(i.inspect(100), gif, null, 1000)
        w.savesPresets = false
        assertEquals(GifProblem.PRESET_NOT_SAVED, problem(w) { it.install(it.inspect(100), gif, 2, 2000) })
        // WLED may still write it
        assertEquals(setOf(WledGif.fileName(1000), WledGif.fileName(2000)), w.stored.keys.filter { WledGif.OWN_FILE.matches(it) }.toSet())
    }

    @Test
    fun aLostAnswerToSavingIsLookedUpAndARefusalTakesTheFileBack() = runTest {
        val lost = FakeWled()
        val i = WledGifInstaller(lost) {}
        // the request arrived, its answer did not
        lost.onSave = {
            lost.setPreset(2, """{"n":"Sea","seg":[{"id":0,"n":"${WledGif.fileName(1000)}"}]}""")
            throw WledException("timeout")
        }
        assertEquals(2, i.install(i.inspect(100), gif, null, 1000).preset)
        assertTrue(WledGif.fileName(1000) in lost.stored)

        val busy = FakeWled()
        val before = busy.stored.toMap()
        busy.onSave = { throw WledException("HTTP 503", httpCode = 503) }
        val e = runCatching { WledGifInstaller(busy) {}.let { it.install(it.inspect(100), gif, null, 1000) } }.exceptionOrNull()
        assertEquals(503, (e as WledException).httpCode)
        assertEquals(before, busy.stored.toMap())
    }

    @Test
    fun saysThatTheOldAnimationIsGone() = runTest {
        for ((used, gone) in listOf(69 to false, 669 to true)) {
            val w = FakeWled()
            val first = WledGifInstaller(w) {}
            first.install(first.inspect(100), ByteArray(600_000), null, 1000)
            w.info = w.info.copy(fs = WledInfo.Fs(used.toLong(), 983))
            w.keep = 10
            val i = WledGifInstaller(w) {}
            val e = runCatching { i.install(i.inspect(100), ByteArray(700_000), 2, 2000) }.exceptionOrNull()
            assertEquals(GifProblem.UPLOAD_FAILED, (e as GifExportException).problem)
            assertEquals(gone, i.oldRemoved)
            assertEquals(!gone, WledGif.fileName(1000) in w.stored)
        }
    }

    @Test
    fun saysThatTheOldAnimationIsGoneIfOnlyTheAnswerToDeletingIsLost() = runTest {
        val w = FakeWled()
        val first = WledGifInstaller(w) {}
        first.install(first.inspect(100), ByteArray(600_000), null, 1000)
        w.info = w.info.copy(fs = WledInfo.Fs(669, 983))
        w.losesDeleteAnswer = true
        val i = WledGifInstaller(w) {}
        val e = runCatching { i.install(i.inspect(100), ByteArray(700_000), 2, 2000) }.exceptionOrNull()
        assertTrue("$e", e is WledException)
        assertTrue(i.oldRemoved)
    }

    @Test
    fun withEveryNumberTakenOnlyOursIsReplaced() = runTest {
        val others = (2..250).joinToString(",") { "\"$it\":{\"n\":\"Raumlicht\"}" }
        for (own in listOf(true, false)) {
            val first = if (own) """{"n":"Raumlicht","seg":[{"id":0,"n":"raumlicht-a.gif"}]}""" else """{"n":"p"}"""
            val w = FakeWled(presets = """{"1":$first,$others}""")
            if (own) w.stored["raumlicht-a.gif"] = ByteArray(1000)
            val job = GifExportJob(this, StandardTestDispatcher(testScheduler))
            job.start(GifExportJob.Request(w, short, true, 1f) {})
            advanceUntilIdle()
            if (own) {
                assertEquals(1, (job.state.value as GifExportState.Done).preset)
                assertEquals(listOf(1 to "Raumlicht"), w.presets().own.map { it.id to it.name })
                assertFalse("raumlicht-a.gif" in w.stored)
            } else {
                assertEquals(GifProblem.NO_FREE_PRESET, (job.state.value as GifExportState.Failed).problem)
                assertTrue("${w.log}", w.log.isEmpty())
            }
        }
    }

    private fun ours(name: String, file: String) = """{"n":"$name","seg":[{"id":0,"n":"$file"}]}"""

    @Test
    fun choosesWhereToSave() = runTest {
        suspend fun target(full: Boolean = false, change: (FakeWled) -> Unit): Int? {
            val w = if (full) FakeWled(presets = (1..250).joinToString(",", "{", "}") { "\"$it\":{\"n\":\"p\"}" }) else FakeWled()
            change(w)
            return WledGifInstaller(w) {}.inspect(100).target()
        }
        fun FakeWled.add(id: Int, name: String, file: String, bytes: Int?) {
            setPreset(id, ours(name, file))
            if (bytes != null) stored[file] = ByteArray(bytes)
        }
        assertEquals("nothing of ours", null, target { })
        assertEquals("the name alone does not make it ours", null, target { it.setPreset(3, ours("Raumlicht", "holiday.gif")) })
        assertEquals("only ours with the name", 5, target {
            it.setPreset(3, ours("Raumlicht", "holiday.gif"))
            it.add(4, "Sea", "raumlicht-a.gif", 9000)
            it.add(5, "Raumlicht", "raumlicht-b.gif", 10)
        })
        assertEquals("of two the start preset", 5, target {
            it.add(4, "Raumlicht", "raumlicht-a.gif", 10)
            it.add(5, "Raumlicht", "raumlicht-b.gif", 10)
            it.boot = 5
        })
        val renamed = { w: FakeWled ->
            w.add(4, "Sea", "raumlicht-a.gif", 1000)
            w.add(6, "Gone", "raumlicht-c.gif", null)
        }
        assertEquals("renamed ones stay", null, target(change = renamed))
        for (change in listOf(renamed, { _: FakeWled -> })) {
            val e = runCatching { target(full = true, change = change) }.exceptionOrNull()
            assertEquals(GifProblem.NO_FREE_PRESET, (e as GifExportException).problem)
        }
    }

    @Test
    fun aRenamedAnimationStaysAndTheUsersOwnRaumlichtToo() = runTest {
        val w = FakeWled()
        w.setPreset(2, ours("Raumlicht", "holiday.gif"))
        w.setPreset(3, ours("Sea", "raumlicht-a.gif"))
        w.stored["raumlicht-a.gif"] = ByteArray(1000)
        val job = GifExportJob(this, StandardTestDispatcher(testScheduler))
        // the first makes a new one, the second replaces it
        repeat(2) {
            job.start(GifExportJob.Request(w, short, true, 1f) {})
            advanceUntilIdle()
            assertEquals(4, (job.state.value as GifExportState.Done).preset)
            assertEquals(listOf("holiday.gif"), w.presets().segmentNames(2))
            assertEquals(listOf("raumlicht-a.gif"), w.presets().segmentNames(3))
            assertTrue("holiday.gif" in w.stored && "raumlicht-a.gif" in w.stored)
            assertEquals(2, w.stored.keys.count { WledGif.OWN_FILE.matches(it) })
        }
    }

    @Test
    fun aRenamedAnimationIsNotReplacedForSpace() = runTest {
        for ((name, file) in listOf("Raumlicht" to "raumlicht-a.gif", "Sea" to "raumlicht-a.gif", "Sea" to "sea.gif")) {
            // full, up to the 300 kB of this file
            val w = FakeWled(info = FakeWled().info.copy(fs = WledInfo.Fs(983, 983)))
            w.setPreset(3, ours(name, file))
            w.stored[file] = ByteArray(300_000)
            val job = GifExportJob(this, StandardTestDispatcher(testScheduler))
            job.start(GifExportJob.Request(w, short, true, 1f) {})
            advanceUntilIdle()
            if (name == "Raumlicht") {
                assertEquals(3, (job.state.value as GifExportState.Done).preset)
                assertFalse(file in w.stored)
            } else {
                assertEquals(GifProblem.NO_SPACE, (job.state.value as GifExportState.Failed).problem)
                assertTrue("${w.log}", w.log.isEmpty())
                assertTrue(file in w.stored)
            }
        }
    }

    @Test
    fun theJobSaysWhenThereIsNoWayBack() = runTest {
        val w = FakeWled()
        val job = GifExportJob(this, StandardTestDispatcher(testScheduler))
        var during: GifExportState? = null
        w.onSave = { during = job.state.value }
        job.start(GifExportJob.Request(w, short, true, 1f) {})
        advanceUntilIdle()
        assertEquals(GifExportState.Saving, during)
        assertTrue(job.state.value is GifExportState.Done)
    }

    @Test
    fun saysWhyNot() = runTest {
        suspend fun inspect(leds: Int = 100, change: (FakeWled) -> Unit): GifProblem? {
            val w = FakeWled()
            change(w)
            return problem(w) { it.inspect(leds) }.also { assertTrue(w.log.isEmpty()) }
        }
        assertEquals(GifProblem.TOO_OLD, inspect { it.info = it.info.copy(ver = "0.15.3") })
        assertEquals(GifProblem.NOT_ESP32, inspect { it.info = it.info.copy(arch = "esp8266") })
        assertEquals(GifProblem.LED_COUNT, inspect(101) { })
        assertEquals(GifProblem.PIN, inspect { it.pin = true })
        assertEquals(GifProblem.NO_IMAGE_EFFECT, inspect { it.effects = listOf("Solid", "Blink") })
        assertEquals(GifProblem.REALTIME_ORDER, inspect { it.cfg = """{"if":{"live":{"offset":5}}}""" })
        val full = FakeWled(presets = (1..250).joinToString(",", "{", "}") { "\"$it\":{\"n\":\"p\"}" })
        assertEquals(GifProblem.NO_FREE_PRESET, problem(full) { it.install(it.inspect(100), gif, null, 1000) })
        assertFalse("upload" in full.log)
    }

    @Test
    fun theJobRunsFromLookingToDone() = runTest {
        val w = FakeWled()
        val job = GifExportJob(this, StandardTestDispatcher(testScheduler))
        var stopped = 0
        val source = GifSource(100, 2.0, 1.0) { t, out -> for (i in out.indices) out[i] = if ((i / 10 + (t * 5).toInt()) % 10 == 0) 0xFF8000 else 0 }
        job.start(GifExportJob.Request(w, source, true, 1f) { stopped++ })
        advanceUntilIdle()
        val done = job.state.value as GifExportState.Done
        assertEquals(2, done.preset)
        assertEquals(1, stopped)
        val file = w.stored.entries.single { WledGif.OWN_FILE.matches(it.key) }.value
        assertEquals(done.bytes, file.size)
        assertEquals(100, GifReader(file).frames()[0].pixels.size)
        job.close()
        assertEquals(null, job.state.value)
    }

    @Test
    fun closingWhileRenderingLeavesTheWledAlone() = runTest {
        val w = FakeWled()
        val job = GifExportJob(this, StandardTestDispatcher(testScheduler))
        lateinit var stop: () -> Unit
        var frames = 0
        val source = GifSource(100, Double.NaN, 1.0) { t, out -> if (++frames == 300) stop(); out.fill((t * 40).toInt() and 0xFF) }
        stop = job::close
        job.start(GifExportJob.Request(w, source, true, 1f) {})
        advanceUntilIdle()
        assertEquals(null, job.state.value)
        assertTrue("${w.log}", w.log.isEmpty())
        assertTrue("$frames", frames in 300..310)
    }

    private val short = GifSource(100, 2.0, 1.0) { t, out -> out.fill((t * 100).toInt()) }

    @Test
    fun closingWhileSavingFinishesThePresetAndStaysClosed() = runTest {
        for (saves in listOf(true, false)) {
            val w = FakeWled()
            val job = GifExportJob(this, StandardTestDispatcher(testScheduler))
            w.savesPresets = saves
            w.onSave = job::close
            job.start(GifExportJob.Request(w, short, true, 1f) {})
            advanceUntilIdle()
            assertEquals(null, job.state.value)
            // the file stays either way: the preset shows it, or may soon
            assertEquals(1, w.stored.keys.count { WledGif.OWN_FILE.matches(it) })
            assertEquals(if (saves) 1 else 0, w.presets().own.size)
        }
    }

    @Test
    fun aLateUploadReportDoesNotOpenTheDialogAgain() = runTest {
        val w = FakeWled()
        val job = GifExportJob(this, StandardTestDispatcher(testScheduler))
        w.onUpload = {
            job.close()
            w.report(0.5f)
        }
        job.start(GifExportJob.Request(w, short, true, 1f) {})
        advanceUntilIdle()
        assertTrue("upload" in w.log)
        assertEquals(null, job.state.value)
        assertEquals(0, w.stored.keys.count { WledGif.OWN_FILE.matches(it) })
    }

    @Test
    fun findsTheStartPresetInTheSettingsToo() = runTest {
        val w = FakeWled()
        w.boot = null
        w.cfg = """{"def":{"ps":1,"on":true}}"""
        assertEquals(1, WledGifInstaller(w) {}.inspect(100).boot)
    }

    @Test
    fun setsTheStartPresetWithThePreset() = runTest {
        // none, or a preset deleted since (also the very number that gets used)
        for (boot in listOf(0, 9, 2)) {
            val w = FakeWled()
            w.boot = boot
            val i = WledGifInstaller(w) {}
            assertEquals(StartPreset.Set(), i.install(i.inspect(100), gif, null, 1000).start)
            assertEquals(2, w.boot)
            // in the request that saves the preset, nothing else of the settings
            assertEquals(listOf("save 2", "boot 2"), w.log.filter { it.startsWith("save") || it.startsWith("boot") })
            // replaced, still the start preset
            assertEquals(StartPreset.Set(), i.install(i.inspect(100), gif, 2, 2000).start)
            assertEquals(2, w.boot)
        }
    }

    @Test
    fun takesOverFromAForeignStartPresetAndNamesIt() = runTest {
        // also if it became that while the animation was made
        for (late in listOf(false, true)) {
            val w = FakeWled()
            if (late) w.onUpload = { w.boot = 1 } else w.boot = 1
            val i = WledGifInstaller(w) {}
            assertEquals(StartPreset.Set(1, "Mine"), i.install(i.inspect(100), gif, null, 1000).start)
            assertEquals(2, w.boot)
            assertEquals("Mine", w.presets().name(1))
            assertEquals(listOf("holiday.gif"), w.presets().segmentNames(1))
        }
    }

    @Test
    fun aStartPresetNotSetDoesNotFailTheExport() = runTest {
        val w = FakeWled()
        w.onSave = { w.infoFails = true }
        val i = WledGifInstaller(w) {}
        val saved = i.install(i.inspect(100), gif, null, 1000)
        assertEquals(2, saved.preset)
        assertTrue("${saved.start}", saved.start is StartPreset.Failed)
        assertEquals(listOf(2), w.presets().own.map { it.id })
        assertTrue(WledGif.fileName(1000) in w.stored)

        val ignores = FakeWled()
        ignores.ignoresBoot = true
        val j = WledGifInstaller(ignores) {}
        assertEquals(StartPreset.Refused, j.install(j.inspect(100), gif, null, 1000).start)
    }

    @Test
    fun theJobTellsTheStartPresetAndWhiteLeds() = runTest {
        val w = FakeWled(info = FakeWled().info.copy(leds = WledInfo.Leds(count = 100, rgbw = true)))
        w.boot = 1
        val job = GifExportJob(this, StandardTestDispatcher(testScheduler))
        job.start(GifExportJob.Request(w, short, true, 1f) {})
        assertEquals(GifExportState.Checking, job.state.value)
        advanceUntilIdle()
        val done = job.state.value as GifExportState.Done
        assertEquals(StartPreset.Set(1, "Mine"), done.start)
        assertTrue(done.whiteLeds)
        assertEquals(2, w.boot)
    }
}
