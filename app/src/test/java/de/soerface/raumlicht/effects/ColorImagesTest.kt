package de.soerface.raumlicht.effects

import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File

/**
 * The colours as they look on screen and on the strip: a WS2812 turns the value it gets into
 * light linearly, a screen does not (sRGB, gamma ~2.2). For each colour: the screen, the strip
 * when the screen value is sent as it is (before this version), and the strip with [StripColor]
 * (the value decoded to light first). Written to app/build/effects3d/colors-strip-vs-screen.png.
 */
class ColorImagesTest {
    private val oldSwatches = listOf(
        "old effect default" to 0xFFB547, "old warm white" to 0xFFB060, "old amber" to 0xFF8C10, "red" to 0xFF0000,
        "old green" to 0x00FF20, "old blue" to 0x0030FF, "old violet" to 0x9000FF, "white" to 0xFFFFFF,
    )

    private fun c(rgb: Int) = Color(rgb and 0xFFFFFF)

    @Test
    fun sheet() {
        val sw = 92
        val rowH = 34
        val labelW = 170
        val rows = ArrayList<Pair<String, (Int) -> Int>>()
        rows += "screen" to { x: Int -> x }
        rows += "strip, sent raw (old)" to { x: Int -> StripColor.perceived(x) }
        rows += "strip, corrected (new)" to { x: Int -> StripColor.perceived(StripColor.toStrip(x)) }
        val palettes = EffectPalette.entries.map { it.label to { f: Float -> it.sample(f) } } +
            listOf("custom: pink, orange, cyan" to { f: Float -> CustomPalette("x", "x", CustomPalette.NEW_STOPS).sample(f) })
        val w = labelW + sw * 10 + 20
        val h = 40 + (rowH * 3 + 34) * 2 + (rowH * 3 + 24) * palettes.size + 20
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color(0x16, 0x16, 0x1A)
        g.fillRect(0, 0, w, h)
        val amber = Color(0xFF, 0xB5, 0x47)
        Render3D.label(g, "Colours on screen and on a WS2812 strip (perceived; the strip's own primaries and bluish white not modelled)", 8, 22, amber)
        var y = 40
        fun swatchBlock(title: String, list: List<Pair<String, Int>>) {
            Render3D.label(g, title, 8, y + 16, amber)
            for ((k, n) in list.withIndex()) Render3D.label(g, n.first, labelW + k * sw + 2, y + 30, Color(200, 200, 200))
            y += 34
            for ((name, f) in rows) {
                Render3D.label(g, name, 8, y + 20)
                for ((k, n) in list.withIndex()) {
                    g.color = c(f(n.second))
                    g.fillRoundRect(labelW + k * sw + 2, y + 3, sw - 6, rowH - 6, 10, 10)
                }
                y += rowH
            }
        }
        swatchBlock("Before: the old swatches (effects row), sent raw", oldSwatches)
        swatchBlock("Now: the default colours (LedColors)", LedColors.swatches.map { it.name to it.rgb })
        for ((name, sample) in palettes) {
            Render3D.label(g, "Palette $name", 8, y + 16, amber)
            y += 24
            for ((rname, f) in rows) {
                Render3D.label(g, rname, 8, y + 20)
                val x0 = labelW + 2
                val len = sw * 10 - 6
                for (x in 0 until len) {
                    g.color = c(f(sample(x / len.toFloat())))
                    g.drawLine(x0 + x, y + 3, x0 + x, y + rowH - 3)
                }
                y += rowH
            }
        }
        g.dispose()
        val f = File("build/effects3d/colors-strip-vs-screen.png")
        Render3D.write(img, f)
        println("colours: ${f.absolutePath}")
        // corrected, the strip shows (nearly) the screen colour; raw, the old amber looks much lighter (yellow)
        for (x in LedColors.colors) assertTrue(dist(StripColor.perceived(StripColor.toStrip(x)), x) < 12)
        assertTrue(dist(StripColor.perceived(0xFF8C10), 0xFF8C10) > 40)
    }

    private fun dist(a: Int, b: Int): Int =
        maxOf(kotlin.math.abs(((a shr 16) and 255) - ((b shr 16) and 255)), kotlin.math.abs(((a shr 8) and 255) - ((b shr 8) and 255)), kotlin.math.abs((a and 255) - (b and 255)))
}
