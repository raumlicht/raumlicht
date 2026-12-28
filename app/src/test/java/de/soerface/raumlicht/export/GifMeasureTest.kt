package de.soerface.raumlicht.export

import de.soerface.raumlicht.calibration.sim.DemoScene3D
import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.EffectSpace
import de.soerface.raumlicht.effects.Scenes3D
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataOutputStream
import java.io.File

/**
 * What the export makes of the app's effects with their default settings, on an ESP32 with 4 MB flash
 * (983 kB of files, 69 of them used): length, frame rate, size, colour error. The GIFs are written to
 * app/build/gif/ (not committed), each with the LED colours after every frame (`.raw`: delay in ms and
 * RGB bytes), to compare with WLED's own decoder.
 */
class GifMeasureTest {
    private val dir = File("build/gif").also { it.mkdirs() }

    private fun measure(name: String, space: EffectSpace, layout: GifLayout, budget: Int) {
        println("%-10s %-8s %8s %5s %8s %6s %6s  %s".format("LEDs", "effect", "seconds", "fps", "bytes", "error", "ms", "loop"))
        for (kind in EffectKind.entries - EffectKind.SPECTRUM) {
            val source = EffectGif.source(kind, kind.defaults, space, Scenes3D.examplePath(space.size))
            val t0 = System.nanoTime()
            val r = GifBuilder(source, layout, GifColors(true, 1f), budget).build()!!
            val ms = (System.nanoTime() - t0) / 1_000_000
            println("%-10s %-8s %8.1f %5.1f %8d %6.2f %6d  %s".format(name, kind.name, r.seconds, r.fps, r.bytes.size, r.colorError, ms, if (r.exact) "exact" else "fade") + if (r.localPalettes) ", own palettes" else "")
            assertTrue(r.bytes.size <= budget)
            val file = File(dir, "$name-${kind.name.lowercase()}.gif")
            file.writeBytes(r.bytes)
            DataOutputStream(File(dir, file.nameWithoutExtension + ".raw").outputStream().buffered()).use { out ->
                for (f in GifReader(r.bytes).frames()) {
                    out.writeInt(Integer.reverseBytes(f.delayCs * 10))
                    val leds = IntArray(space.size)
                    for (i in f.pixels.indices.reversed()) if (layout.led[i] >= 0) leds[layout.led[i]] = f.pixels[i]
                    for (c in leds) {
                        out.write(c shr 16)
                        out.write(c shr 8)
                        out.write(c)
                    }
                }
            }
        }
    }

    private fun strip(n: Int) = Scenes3D.space(Scenes3D.geometry(DemoScene3D.layout(n, listOf(n / 3, n * 2 / 3))))

    @Test
    fun strip100() = measure("100", strip(100), GifLayout.strip(100), BUDGET)

    @Test
    fun strip500() = measure("500", strip(500), GifLayout.strip(500), BUDGET)

    @Test
    fun matrix57x69() =
        measure("57x69", EffectSpace(FloatArray(3933) { (it % 57).toFloat() }, FloatArray(3933) { (it / 57).toFloat() }), GifLayout.matrix(57, 69, 3933), BUDGET)

    private companion object {
        val BUDGET = WledGif.budget(de.soerface.raumlicht.wled.WledInfo(fs = de.soerface.raumlicht.wled.WledInfo.Fs(69, 983)), 5_000)
    }
}
