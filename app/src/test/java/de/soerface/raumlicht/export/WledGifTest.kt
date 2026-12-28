package de.soerface.raumlicht.export

import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.EffectSpace
import de.soerface.raumlicht.effects.PathEffect
import de.soerface.raumlicht.effects.PathMode
import de.soerface.raumlicht.effects.Scenes3D
import de.soerface.raumlicht.wled.WledClient
import de.soerface.raumlicht.wled.WledInfo
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class WledGifTest {
    @Test
    fun onlyEsp32WithWled16() {
        fun check(arch: String, ver: String) = WledGif.unsupported(WledInfo(arch = arch, ver = ver))
        for (arch in listOf("esp32", "ESP32", "ESP32-S3", "ESP32-S2", "ESP32-C3")) for (ver in listOf("16.0.0", "16.1.0-rc1", "16.0.0-beta", "17.2", "16", "v16.0.1")) assertNull("$arch $ver", check(arch, ver))
        for (ver in listOf("0.15.3", "0.14.4", "15.9.9", "0.16.0-alpha", "", "unknown")) assertEquals(ver, GifProblem.TOO_OLD, check("esp32", ver))
        assertEquals(GifProblem.NOT_ESP32, check("esp8266", "16.1.0"))
        assertEquals(GifProblem.NOT_ESP32, check("", "16.1.0"))
    }

    private val matrixInfo =
        """{"ver":"16.1.0-rc1","arch":"esp32","release":"ESP32","leds":{"count":3933,"matrix":{"w":57,"h":69}},"fs":{"u":69,"t":983},"freeheap":85280}"""

    @Test
    fun readsARealMatrix() {
        val info = WledClient.parseInfo(matrixInfo)
        assertNull(WledGif.unsupported(info))
        val l = WledGif.layout(info)
        assertEquals(57 to 69, l.width to l.height)
        assertEquals(WledInfo.Fs(69, 983), info.fs)
    }

    @Test
    fun layoutsItCannotDo() {
        fun info(count: Int, w: Int, h: Int) = WledInfo(leds = WledInfo.Leds(count = count, matrix = WledInfo.Matrix(w, h)))
        assertEquals(GifProblem.MATRIX, assertThrows(GifExportException::class.java) { WledGif.layout(info(256 * 8, 256, 8)) }.problem)
        assertEquals(GifProblem.MATRIX, assertThrows(GifExportException::class.java) { WledGif.layout(info(300, 16, 16)) }.problem)
        assertEquals(GifProblem.MATRIX, assertThrows(GifExportException::class.java) { WledGif.layout(info(16 * 321, 16, 321)) }.problem)
        assertEquals(GifProblem.LED_COUNT, assertThrows(GifExportException::class.java) { WledGif.layout(WledInfo()) }.problem)
        // a matrix of one row is a strip
        assertEquals(GifLayout.strip(500).width, WledGif.layout(info(500, 500, 1)).width)
    }

    @Test
    fun theBudgetLeavesRoomForPresetsAndSettings() {
        val info = WledClient.parseInfo(matrixInfo)
        val b = WledGif.budget(info, presetsBytes = 5_000)
        assertTrue("$b", b in 800_000..914_000 - 40_000)
        // WLED grows presets.json only if a copy and 9000 bytes fit after the GIF
        val large = WledGif.budget(info, presetsBytes = 100_000)
        assertTrue("$large", 913_000 - large > 100_000 + 9_000)
        assertEquals(b + 99_000, WledGif.budget(info, 5_000, reclaimed = 100_000))
        assertEquals(0, WledGif.budget(info.copy(fs = WledInfo.Fs(970, 983)), 1_000))
        assertEquals(0, WledGif.budget(WledInfo(), 0))
        assertEquals(3_000_000, WledGif.budget(info.copy(fs = WledInfo.Fs(100, 9_000)), 1_000))
    }

    @Test
    fun namesFitWled() {
        assertEquals("Raumlicht", WledGif.presetName("  "))
        assertEquals("Wave", WledGif.presetName(" Wave "))
        val s = WledGif.presetName("Grüße 🌊🌊🌊🌊🌊🌊🌊🌊🌊🌊")
        assertTrue(s.toByteArray().size <= 32)
        assertFalse(s.last().isHighSurrogate())
        val f = WledGif.fileName(System.currentTimeMillis())
        assertTrue(f, WledGif.OWN_FILE.matches(f) && f.length <= 32)
        for (other in listOf("raumlicht.gif", "my.gif", "raumlicht-1/../cfg.json", "presets.json", "raumlicht-1.gif.json")) assertFalse(other, WledGif.OWN_FILE.matches(other))
    }

    private fun settings(json: String) = WledLightSettings.parse(WledClient.json.parseToJsonElement(json) as JsonObject)

    @Test
    fun readsTheLightSettings() {
        val s = settings("""{"light":{"gc":{"bri":1,"col":2.8,"val":2.8}},"if":{"live":{"en":true,"mso":true,"rlm":false,"maxbri":true,"no-gc":false,"offset":3}}}""")
        assertEquals(WledLightSettings(2.8, false, false, true, 3, true), s)
        assertEquals(2.8, s.liveGamma, 0.0)
        assertEquals(1.0, settings("""{"light":{"gc":{"col":1.0}}}""").gamma, 0.0)
        assertEquals(WledLightSettings(), settings("{}"))
    }

    @Test
    fun findsOwnAndFreePresets() {
        val p = WledPresets.parse(
            """{"0":{},"1":{"n":"Mine","seg":[{"id":0,"n":"holiday.gif"}]},"2":{"n":"Sea","seg":[{"id":0,"n":"raumlicht-abc.gif"},{"stop":0}]},
               "3":{"playlist":{"ps":[1,2]},"n":"List"},"4":{},"5":{"n":"One","seg":{"n":"raumlicht-x1.gif"}}}""",
        )
        assertEquals(listOf(2 to "Sea", 5 to "One"), p.own.map { it.id to it.name })
        assertEquals(4, p.free)
        assertTrue(p.uses("raumlicht-abc.gif"))
        assertFalse(p.uses("raumlicht-abc.gif", except = 2))
        assertNull(WledPresets.parse((1..250).joinToString(",", "{", "}") { "\"$it\":{\"n\":\"p\"}" }).free)
        assertEquals(1, WledPresets.parse("{}").free)
        // an unreadable file is never taken for an empty one
        assertThrows(GifExportException::class.java) { WledPresets.parse("{\"1\":{\"n\"") }
    }

    @Test
    fun effectsWithoutMusicOnly() {
        assertEquals(GifProblem.NEEDS_MUSIC, EffectGif.problem(EffectKind.SPECTRUM, null))
        assertEquals(GifProblem.NOTHING_TO_SHOW, EffectGif.problem(EffectKind.PATH, null))
        assertNull(EffectGif.problem(EffectKind.FIRE, null))
    }

    @Test
    fun effectsWithARoundRepeatExactly() {
        val n = 150
        val space = EffectSpace(FloatArray(n) { it.toFloat() }, FloatArray(n) { (it % 7).toFloat() })
        val path = Scenes3D.examplePath(n)
        fun length(kind: EffectKind, mode: PathMode = PathMode.LOOP): Double? =
            GifLoop.exactLength(EffectGif.source(kind, kind.defaults.copy(pathMode = mode), space, path), 200.0)
        for (kind in listOf(EffectKind.SWEEP, EffectKind.RAINBOW, EffectKind.PULSE, EffectKind.CHASE, EffectKind.SPIN)) println("GIF loop $kind: ${length(kind)}")
        for (mode in PathMode.entries) {
            val l = length(EffectKind.PATH, mode)
            println("GIF loop PATH $mode: $l")
            assertTrue("$mode", l != null)
        }
        assertTrue(length(EffectKind.CHASE) != null)
        assertNull(length(EffectKind.PLASMA))
        assertNull(length(EffectKind.FIRE))
        // the export has its own effect: the running one keeps its state
        assertTrue(EffectKind.PATH.create() is PathEffect)
    }
}
