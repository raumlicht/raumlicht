package de.soerface.raumlicht.effects

import de.soerface.raumlicht.map.MapPainter
import de.soerface.raumlicht.map.OrbitCamera
import de.soerface.raumlicht.map.Projection3D
import de.soerface.raumlicht.map.StrokeSize
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File

/**
 * Pictures to look at without a phone: for every effect a contact sheet of frames over the 3D
 * scenes (tree, helix, shelf corner, the 3-strip demo room), and the 3D paint view after a few
 * strokes. Written to app/build/effects3d/ (not committed).
 */
class Effects3DImagesTest {
    private val dir = File("build/effects3d")
    private val cellW = 300
    private val cellH = 260

    @Test
    fun contactSheets() {
        val scenes = Scenes3D.all()
        val times = listOf(0.0, 0.5, 1.0, 1.5, 2.0, 2.5)
        for (kind in EffectKind.entries) {
            val img = BufferedImage(cellW * times.size, cellH * scenes.size + 28, BufferedImage.TYPE_INT_RGB)
            val gr = img.createGraphics()
            gr.color = Color(0x16, 0x16, 0x1A)
            gr.fillRect(0, 0, img.width, img.height)
            Render3D.label(gr, "${kind.label}${if (kind.needs3D) " (needs a 3D map)" else " (with the 3D map)"} – effect time ${times.joinToString(" / ") { "%.1f s".format(it) }}", 8, 19, Color(0xFF, 0xB5, 0x47))
            for ((row, scene) in scenes.withIndex()) {
                val (name, g) = scene
                val s = Scenes3D.space(g)
                val effect = Scenes3D.create(kind, s.size)
                val out = IntArray(s.size)
                val cam = Render3D.camera(g, cellW, cellH)
                for ((col, t) in times.withIndex()) {
                    effect.render(t, s, kind.defaults, out)
                    Render3D.draw(gr, g, out, cam, col * cellW, 28 + row * cellH, cellW - 2, cellH - 2)
                    if (col == 0) Render3D.label(gr, name, 6, 28 + row * cellH + 16)
                }
            }
            gr.dispose()
            val f = File(dir, "effect-${kind.name.lowercase()}.png")
            Render3D.write(img, f)
            assertTrue(f.length() > 0)
        }
        println("effect contact sheets in ${dir.absolutePath}")
    }

    @Test
    fun paintView() {
        val g = Scenes3D.room()
        val w = 720
        val h = 560
        val img = BufferedImage(w * 2, h, BufferedImage.TYPE_INT_RGB)
        val gr = img.createGraphics()
        val painter = MapPainter(g.frontProjection())
        val cam = OrbitCamera.front(g, w.toFloat(), h.toFloat()).copy(pitch = 0.2)
        val p = Projection3D(g.size)
        p.update(g, cam)
        val hit = 28f * Render3D.DP
        val tie = 6f * Render3D.DP
        val radius = StrokeSize.radiusM(StrokeSize.DEFAULT_BRUSH, g.spacingM)
        // a red stroke across the tree (sphere brush: reaches the tree's far side within 10 cm)
        val a = 30
        val b = 120
        val picks = p.pickAlong(p.sx[a], p.sy[a], p.sx[b], p.sy[b], hit, tie, 6f * Render3D.DP)
        for (c in picks) painter.brushSphere(g, c, radius, 0xFF2010)
        // a blue dab on the helix, a green line along the shelf, a tap in violet
        painter.brushSphere(g, 200, radius * 1.5f, 0x0050FF)
        val s0 = 270
        val s1 = 330
        for (c in p.pickAlong(p.sx[s0], p.sy[s0], p.sx[s1], p.sy[s1], hit, tie, 6f * Render3D.DP)) painter.brushSphere(g, c, radius * 0.6f, 0x00FF30)
        painter.toggleLed(240, 0x9000FF)
        // the light tool's glow trail on the shelf's top row
        for ((k, i) in (300..340 step 4).withIndex()) painter.lightSphere(g, i, StrokeSize.radiusM(StrokeSize.DEFAULT_LIGHT, g.spacingM), 0xFFB060, now = k * 40L)
        val colors = painter.display(now = 420)
        Render3D.draw(gr, g, colors, cam, 0, 0, w - 2, h)
        // the sphere preview where the stroke ended
        val last = picks.last()
        Render3D.sphere(gr, p.sx[last], p.sy[last], radius * cam.scaleAt(p.depth[last]))
        Render3D.label(gr, "Paint, front view: brush stroke on the tree (sphere preview at its end), dab on the helix, line on the shelf", 10, 20)
        // the same from the side: the tree's back got paint where the sphere reached through
        val side = Render3D.camera(g, w, h, turn = 1.1, pitch = 0.45)
        Render3D.draw(gr, g, colors, side, w, 0, w, h)
        Render3D.label(gr, "Turned 63°: paint reached the strip behind within the brush sphere; hollow = guessed LEDs", w + 10, 20)
        gr.dispose()
        val f = File(dir, "paint-3d.png")
        Render3D.write(img, f)
        assertTrue(f.length() > 0)
        println("paint view in ${f.absolutePath}")
    }
}
