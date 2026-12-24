package de.soerface.raumlicht.effects

import de.soerface.raumlicht.map.MapGeometry3D
import de.soerface.raumlicht.map.OrbitCamera
import de.soerface.raumlicht.map.Projection3D
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws the 3D view like the app's InteractiveMap3D, with plain java.awt and the same
 * [OrbitCamera] / [Projection3D] code: floor ring with the front arrow, the strip line, glows,
 * LEDs back to front (nearer bigger and brighter, guessed ones hollow). For looking at effects
 * and painting on the JVM, without a phone.
 */
object Render3D {
    init {
        System.setProperty("java.awt.headless", "true")
    }

    private val AMBER = Color(0xFF, 0xB5, 0x47)

    fun camera(g: MapGeometry3D, w: Int, h: Int, turn: Double = 0.35, pitch: Double = 0.3): OrbitCamera =
        OrbitCamera.front(g, w.toFloat(), h.toFloat()).copy(yaw = g.frontYaw + turn, pitch = pitch)

    /** Draws [g] with [colors] into [gr] in the cell ([x0], [y0], [w], [h]). */
    fun draw(gr: Graphics2D, g: MapGeometry3D, colors: IntArray?, cam: OrbitCamera, x0: Int, y0: Int, w: Int, h: Int, p: Projection3D = Projection3D(g.size)) {
        val old = gr.transform
        val clip = gr.clip
        gr.translate(x0, y0)
        gr.clipRect(0, 0, w, h)
        gr.color = Color(0x0A, 0x0A, 0x0C)
        gr.fillRect(0, 0, w, h)
        gr.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        p.update(g, cam)
        // floor ring and front arrow
        val ring = Path2D.Float()
        var first = true
        val r = g.floorRadius * 1.1f
        for (k in 0..72) {
            val a = k * 2 * Math.PI / 72
            if (!cam.project(g.centerX + r * cos(a).toFloat(), g.floorY, g.centerZ + r * sin(a).toFloat())) { first = true; continue }
            if (first) ring.moveTo(cam.sx, cam.sy2) else ring.lineTo(cam.sx, cam.sy2)
            first = false
        }
        gr.color = Color(255, 255, 255, 31)
        gr.stroke = BasicStroke(1.5f)
        gr.draw(ring)
        if (cam.project(g.centerX + g.frontX * r * 0.92f, g.floorY, g.centerZ + g.frontZ * r * 0.92f)) {
            val ax = cam.sx; val ay = cam.sy2
            if (cam.project(g.centerX + g.frontX * r * 1.18f, g.floorY, g.centerZ + g.frontZ * r * 1.18f)) {
                gr.color = Color(AMBER.red, AMBER.green, AMBER.blue, 140)
                gr.stroke = BasicStroke(2.5f)
                gr.draw(Line2D.Float(ax, ay, cam.sx, cam.sy2))
                gr.fill(Ellipse2D.Float(cam.sx - 3, cam.sy2 - 3, 6f, 6f))
            }
        }
        // strip line
        gr.color = Color(255, 255, 255, 26)
        gr.stroke = BasicStroke(1.2f)
        val maxStep2 = (g.spacingM * 3f).let { it * it }
        for (i in 1 until g.size) {
            if (p.visible[i] && p.visible[i - 1] && g.distance2(i - 1, i) <= maxStep2) gr.draw(Line2D.Float(p.sx[i - 1], p.sy[i - 1], p.sx[i], p.sy[i]))
        }
        val base = (g.spacingM * cam.scaleAt(0f) * 0.32f).coerceIn(2.2f * DP, 9f * DP)
        // glows
        val comp = gr.composite
        for (i in p.order) {
            val rgb = colors?.getOrNull(i) ?: 0
            if (!p.visible[i] || rgb == 0) continue
            val near = p.nearness(i, g.radius)
            val gr2 = Projection3D.dotRadius(base, near) * 3f
            val c = Color(rgb)
            val a = (0.45f * Projection3D.dotAlpha(near) * 255).toInt()
            gr.paint = RadialGradientPaint(p.sx[i], p.sy[i], gr2, floatArrayOf(0f, 1f), arrayOf(Color(c.red, c.green, c.blue, a), Color(c.red, c.green, c.blue, 0)))
            gr.fill(Ellipse2D.Float(p.sx[i] - gr2, p.sy[i] - gr2, 2 * gr2, 2 * gr2))
        }
        gr.composite = comp
        // LEDs back to front
        gr.stroke = BasicStroke(1.3f * DP)
        for (i in p.order) {
            if (!p.visible[i]) continue
            val rgb = colors?.getOrNull(i) ?: 0
            val near = p.nearness(i, g.radius)
            val rr = Projection3D.dotRadius(base, near)
            val alpha = Projection3D.dotAlpha(near)
            val e = Ellipse2D.Float(p.sx[i] - rr, p.sy[i] - rr, 2 * rr, 2 * rr)
            when {
                g.estimated[i] -> {
                    gr.color = withAlpha(if (rgb != 0) Color(rgb) else Color(0x6A, 0x66, 0x5F), alpha)
                    gr.draw(e)
                }
                rgb == 0 -> {
                    gr.color = withAlpha(Color(0x34, 0x34, 0x3A), 0.6f + 0.4f * alpha)
                    val r8 = rr * 0.8f
                    gr.fill(Ellipse2D.Float(p.sx[i] - r8, p.sy[i] - r8, 2 * r8, 2 * r8))
                }
                else -> {
                    gr.color = withAlpha(Color(rgb), alpha)
                    gr.fill(e)
                    val core = de.soerface.raumlicht.map.MapPainter.blend(rgb, 0xFFFFFF, 0.55f)
                    gr.color = withAlpha(Color(core), alpha)
                    val r4 = rr * 0.45f
                    gr.fill(Ellipse2D.Float(p.sx[i] - r4, p.sy[i] - r4, 2 * r4, 2 * r4))
                }
            }
        }
        gr.composite = AlphaComposite.SrcOver
        gr.transform = old
        gr.clip = clip
    }

    /** The brush sphere preview: a translucent ball with a rim at ([x], [y]) of radius [r] px. */
    fun sphere(gr: Graphics2D, x: Float, y: Float, r: Float) {
        gr.paint = RadialGradientPaint(x - r * 0.3f, y - r * 0.3f, r * 1.4f, floatArrayOf(0f, 0.6f, 1f),
            arrayOf(Color(255, 255, 255, 15), Color(AMBER.red, AMBER.green, AMBER.blue, 41), Color(AMBER.red, AMBER.green, AMBER.blue, 77)))
        gr.fill(Ellipse2D.Float(x - r, y - r, 2 * r, 2 * r))
        gr.color = Color(AMBER.red, AMBER.green, AMBER.blue, 180)
        gr.stroke = BasicStroke(1.2f * DP)
        gr.draw(Ellipse2D.Float(x - r, y - r, 2 * r, 2 * r))
    }

    fun label(gr: Graphics2D, text: String, x: Int, y: Int, color: Color = Color(255, 255, 255, 170)) {
        try {
            gr.font = Font(Font.SANS_SERIF, Font.PLAIN, 13)
            gr.color = color
            gr.drawString(text, x, y)
        } catch (e: Throwable) {
            // no fonts in this JVM: images without labels
        }
    }

    fun write(image: BufferedImage, file: File) {
        file.parentFile.mkdirs()
        ImageIO.write(image, "png", file)
    }

    private fun withAlpha(c: Color, a: Float) = Color(c.red, c.green, c.blue, (a.coerceIn(0f, 1f) * 255).toInt())

    /** "dp" of the images (a phone at ~2.6 px per dp draws the same sizes larger). */
    const val DP = 1.6f
}
