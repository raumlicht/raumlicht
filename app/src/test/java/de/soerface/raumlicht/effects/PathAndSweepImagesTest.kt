package de.soerface.raumlicht.effects

import de.soerface.raumlicht.data.DemoRooms
import de.soerface.raumlicht.map.MapGeometry3D
import de.soerface.raumlicht.map.MapPainter
import de.soerface.raumlicht.map.OrbitCamera
import de.soerface.raumlicht.map.Projection3D
import de.soerface.raumlicht.map.StrokeSize
import de.soerface.raumlicht.rooms.DemoPaths
import de.soerface.raumlicht.rooms.LightPaths
import de.soerface.raumlicht.rooms.RoomAddressing
import de.soerface.raumlicht.wled.sim.LayoutShape
import de.soerface.raumlicht.wled.sim.VirtualLayout
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.image.BufferedImage
import java.io.File

/**
 * Pictures of the 3D Sweep (two swipe directions), the Path effect (3D room and a 2D layout, with
 * the path drawn over it) and the 3D brush's Visible vs Through reach. Written to
 * app/build/effects3d/ (not committed).
 */
class PathAndSweepImagesTest {
    private val dir = File("build/effects3d")
    private val cellW = 300
    private val cellH = 260
    private val amber = Color(0xFF, 0xB5, 0x47)

    private fun sheet(rows: Int, cols: Int, title: String): Pair<BufferedImage, Graphics2D> {
        val img = BufferedImage(cellW * cols, cellH * rows + 28, BufferedImage.TYPE_INT_RGB)
        val gr = img.createGraphics()
        gr.color = Color(0x16, 0x16, 0x1A)
        gr.fillRect(0, 0, img.width, img.height)
        Render3D.label(gr, title, 8, 19, amber)
        return img to gr
    }

    private fun arrow(gr: Graphics2D, ax: Float, ay: Float, bx: Float, by: Float) {
        val len = kotlin.math.hypot(bx - ax, by - ay).takeIf { it > 1f } ?: return
        val dx = (bx - ax) / len
        val dy = (by - ay) / len
        val h = 12f
        gr.color = amber
        gr.stroke = BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        gr.draw(Line2D.Float(ax, ay, bx, by))
        gr.draw(Line2D.Float(bx, by, bx - dx * h - dy * h * 0.6f, by - dy * h + dx * h * 0.6f))
        gr.draw(Line2D.Float(bx, by, bx - dx * h + dy * h * 0.6f, by - dy * h - dx * h * 0.6f))
    }

    /** The room-frame direction of a swipe of ([sx], [sy]) px on [cam]. */
    private fun swipe(g: MapGeometry3D, cam: OrbitCamera, sx: Float, sy: Float): FloatArray {
        val v = FloatArray(3)
        cam.screenToWorldDir(sx, sy, v)
        g.toRoomDir(v)
        return v
    }

    @Test
    fun sweep3D() {
        val g = Scenes3D.room()
        val s = Scenes3D.space(g)
        val times = listOf(0.0, 0.4, 0.8, 1.2, 1.6, 2.0)
        // the views the swipes were made on: the front view, swipe up; turned 63°, a diagonal swipe
        val front = OrbitCamera.front(g, cellW.toFloat(), cellH.toFloat()).copy(pitch = 0.15)
        val turned = Render3D.camera(g, cellW, cellH, turn = 1.1, pitch = 0.35)
        val swipes = listOf(
            Triple("swipe up on the front view", front, swipe(g, front, 0f, -100f)),
            Triple("swipe right-down on a view turned 63°", turned, swipe(g, turned, 100f, 50f)),
        )
        val (img, gr) = sheet(swipes.size, times.size, "Sweep in space: the swipe's screen direction becomes a direction in the room; a plane sweeps along it (effect time ${times.joinToString(" / ") { "%.1f s".format(it) }})")
        val out = IntArray(s.size)
        for ((row, sw) in swipes.withIndex()) {
            val (label, cam, d) = sw
            val p = EffectKind.SWEEP.defaults.copy(inSpace = true, dir3X = d[0], dir3Y = d[1], dir3Z = d[2], size = 0.25f)
            val effect = SweepEffect()
            for ((col, t) in times.withIndex()) {
                effect.render(t, s, p, out)
                val x0 = col * cellW
                val y0 = 28 + row * cellH
                Render3D.draw(gr, g, out, cam, x0, y0, cellW - 2, cellH - 2)
                // the arrow through the room's centre along the direction
                val w = FloatArray(3) { d[it] }
                g.toWorldDir(w)
                val l = g.radius * 0.6f
                if (cam.project(g.centerX - w[0] * l, g.centerY - w[1] * l, g.centerZ - w[2] * l)) {
                    val ax = cam.sx + x0
                    val ay = cam.sy2 + y0
                    if (cam.project(g.centerX + w[0] * l, g.centerY + w[1] * l, g.centerZ + w[2] * l)) arrow(gr, ax, ay, cam.sx + x0, cam.sy2 + y0)
                }
                if (col == 0) Render3D.label(gr, label, x0 + 6, y0 + 16)
                if (col == 0) Render3D.label(gr, "room dir (%.2f, %.2f, %.2f)".format(d[0], d[1], d[2]), x0 + 6, y0 + cellH - 10)
            }
        }
        gr.dispose()
        val f = File(dir, "sweep-3d.png")
        Render3D.write(img, f)
        assertTrue(f.length() > 0)
        println("sweep in ${f.absolutePath}")
    }

    /** Draws the path through [world] (x, y, z per point) with its colours and numbered points, projected with [cam] into the cell at ([x0], [y0]). */
    private fun drawPath(gr: Graphics2D, world: FloatArray, colors: IntArray, closed: Boolean, cam: OrbitCamera, x0: Int, y0: Int) {
        val c = PathCurve.build(world, 3, closed, 16) ?: return
        gr.stroke = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        var px = Float.NaN
        var py = Float.NaN
        for (i in 0 until c.samples) {
            if (!cam.project(c.pos[3 * i], c.pos[3 * i + 1], c.pos[3 * i + 2])) { px = Float.NaN; continue }
            val k = (i / c.perSegment).coerceAtMost(c.segments - 1)
            val col = OkLab.mix(colors[k % colors.size], colors[(k + 1) % colors.size], c.fractionIn(k, c.arc[i]))
            val x = cam.sx + x0
            val y = cam.sy2 + y0
            if (!px.isNaN()) {
                gr.color = Color((col shr 16) and 0xFF, (col shr 8) and 0xFF, col and 0xFF, 110)
                gr.draw(Line2D.Float(px, py, x, y))
            }
            px = x; py = y
        }
        for (k in 0 until world.size / 3) {
            if (!cam.project(world[3 * k], world[3 * k + 1], world[3 * k + 2])) continue
            val x = cam.sx + x0
            val y = cam.sy2 + y0
            gr.color = Color(colors[k])
            gr.stroke = BasicStroke(1.5f)
            gr.draw(Ellipse2D.Float(x - 5, y - 5, 10f, 10f))
            Render3D.label(gr, "${k + 1}", (x + 6).toInt(), (y - 5).toInt(), Color(255, 255, 255, 150))
        }
    }

    @Test
    fun pathEffect() {
        val frames = 6
        val pw = 420
        val ph = 340
        // the 3D demo room with its example path
        val room = DemoRooms.three
        val g3 = Scenes3D.room()
        val s3 = Scenes3D.space(g3)
        val a3 = RoomAddressing.of(room.devices)
        val spec3 = LightPaths.resolve(DemoPaths.forRoom(room)!!.current!!, a3).spec
        // the 2D demo (one free-form strip) and its example path, as a flat map
        val one = DemoRooms.one
        val layout = VirtualLayout.create(LayoutShape.FREEFORM, 150)
        val xs = FloatArray(layout.positions.size) { layout.positions[it].x }
        val ys = FloatArray(layout.positions.size) { layout.positions[it].y }
        val s2 = EffectSpace.of(de.soerface.raumlicht.map.MapGeometry(xs, ys, 1f, 1f))
        val g2 = MapGeometry3D(FloatArray(xs.size) { xs[it] / 100 }, FloatArray(xs.size) { -ys[it] / 100 }, FloatArray(xs.size), spacingM = 1f / 30f)
        val spec2 = LightPaths.resolve(DemoPaths.forRoom(one)!!.current!!, RoomAddressing.of(one.devices)).spec
        val scenes = listOf(
            Triple("3D room: up the tree, out behind, to the shelf", Triple(g3, s3, spec3), Render3D.camera(g3, pw, ph, turn = 0.5, pitch = 0.35).copy(zoom = 1.25f)),
            Triple("2D demo strip (flat map)", Triple(g2, s2, spec2), OrbitCamera.front(g2, pw.toFloat(), ph.toFloat()).copy(pitch = 0.0, zoom = 0.85f)),
        )
        val img = BufferedImage(pw * frames, ph * scenes.size + 28, BufferedImage.TYPE_INT_RGB)
        val gr = img.createGraphics()
        gr.color = Color(0x16, 0x16, 0x1A)
        gr.fillRect(0, 0, img.width, img.height)
        Render3D.label(gr,  "Path: a light along a curve through the points (colour, speed, width per point; slow at the tree top, fast out to a free point and back); 6 frames over one run", 8, 19, amber)
        for ((row, sc) in scenes.withIndex()) {
            val (label, data, cam) = sc
            val (g, s, spec) = data
            val effect = PathEffect().also { it.spec = spec }
            val track = effect.track(s)!!
            val total = track.timing.total
            val out = IntArray(s.size)
            val p = EffectKind.PATH.defaults
            effect.render(0.0, s, p, out)
            val world = FloatArray(spec.size * 3)
            for (k in 0 until spec.size) {
                val i = spec.leds[k]
                when {
                    i >= 0 -> { world[3 * k] = g.xs[i]; world[3 * k + 1] = g.ys[i]; world[3 * k + 2] = g.zs[i] }
                    i == PathSpec.FREE_3D -> {
                        val w = floatArrayOf(spec.xs[k], spec.ys[k], spec.zs[k])
                        g.toWorldDir(w)
                        w.copyInto(world, 3 * k)
                    }
                    // a free point on the flat 2D map (x right, y down, cm)
                    else -> { world[3 * k] = s.toMapX(spec.us[k]) / 100; world[3 * k + 1] = -s.toMapY(spec.vs[k]) / 100; world[3 * k + 2] = 0f }
                }
            }
            for (col in 0 until frames) {
                val t = total * (col + 0.5) / frames
                effect.render(t, s, p, out)
                val x0 = col * pw
                val y0 = 28 + row * ph
                Render3D.draw(gr, g, out, cam, x0, y0, pw - 2, ph - 2)
                drawPath(gr, world, spec.colors, spec.closed, cam, x0, y0)
                Render3D.label(gr, "t = %.1f s, %.2f m/s".format(t, track.timing.speedAt(track.timing.arcAt(t)) * track.metresPerUnit), x0 + 6, y0 + ph - 10)
                if (col == 0) Render3D.label(gr, "$label (${if (track.in3D) "3D" else "2D"}, %.1f s)".format(total), x0 + 6, y0 + 16)
            }
        }
        gr.dispose()
        val f = File(dir, "path.png")
        Render3D.write(img, f)
        assertTrue(f.length() > 0)
        println("path in ${f.absolutePath}")
    }

    @Test
    fun visibleVersusThrough() {
        val g = Scenes3D.room()
        val w = 520
        val h = 460
        val img = BufferedImage(w * 2, h * 2 + 28, BufferedImage.TYPE_INT_RGB)
        val gr = img.createGraphics()
        gr.color = Color(0x16, 0x16, 0x1A)
        gr.fillRect(0, 0, img.width, img.height)
        Render3D.label(gr, "The same brush stroke across the helix (size 4.5 = 30 cm): Visible (top) paints the front only, Through (bottom) also the back (26 cm behind)", 8, 19, amber)
        // looking at the helix (13 cm radius: its back is 26 cm behind its front)
        val tree = 150 until 250
        val cam = OrbitCamera.front(g, w.toFloat(), h.toFloat()).copy(
            pitch = 0.2, centerX = tree.map { g.xs[it] }.average().toFloat(), centerY = tree.map { g.ys[it] }.average().toFloat(),
            centerZ = tree.map { g.zs[it] }.average().toFloat(), radius = 0.42f,
        )
        val behind = cam.copy(yaw = g.frontYaw + 2.8)
        val p = Projection3D(g.size)
        p.update(g, cam)
        val size = 4.5f
        val radius = StrokeSize.radiusM(size, g.spacingM)
        // the stroke: horizontally across the tree's upper part, through its front-most LED there
        val f = tree.filter { kotlin.math.abs(g.ys[it] - cam.centerY) < 0.08f }.maxBy { p.depth[it] }
        val x0 = p.sx[f] - 70f
        val x1 = p.sx[f] + 70f
        val y = p.sy[f]
        val disc = maxOf(radius * cam.scaleAt(0f), 12f * Render3D.DP * size / StrokeSize.DEFAULT_BRUSH)
        val visible = MapPainter(g.frontProjection()).also { it.paint(p.visibleAlong(x0, y, x1, y, disc, StrokeSize.depthTolM(radius, g.spacingM), 6f * Render3D.DP), 0xFF2010) }
        val through = MapPainter(g.frontProjection()).also { m ->
            for (c in p.pickAlong(x0, y, x1, y, 28f * Render3D.DP, 6f * Render3D.DP, 6f * Render3D.DP)) m.brushSphere(g, c, radius, 0x2060FF)
        }
        for ((row, painter) in listOf(visible, through).withIndex()) {
            val colors = painter.display(0)
            val y0 = 28 + row * h
            Render3D.draw(gr, g, colors, cam, 0, y0, w - 2, h - 2)
            Render3D.draw(gr, g, colors, behind, w, y0, w - 2, h - 2)
            // the stroke and the brush disc (Visible) or the sphere at its end (Through)
            gr.color = Color(255, 255, 255, 120)
            gr.stroke = BasicStroke(1.2f)
            gr.draw(Line2D.Float(x0, y + y0, x1, y + y0))
            if (row == 0) {
                gr.color = Color(255, 255, 255, 90)
                gr.draw(Ellipse2D.Float(x1 - disc, y + y0 - disc, 2 * disc, 2 * disc))
            } else {
                val last = p.pickAlong(x0, y, x1, y, 28f * Render3D.DP, 6f * Render3D.DP, 6f * Render3D.DP).last()
                Render3D.sphere(gr, p.sx[last], p.sy[last] + y0, radius * cam.scaleAt(p.depth[last]))
            }
            val n = painter.painted().count { it != 0 }
            Render3D.label(gr, (if (row == 0) "Visible" else "Through") + ": $n LEDs, from the front", 8, y0 + 18)
            Render3D.label(gr, "from behind (turned 160°)", w + 8, y0 + 18)
        }
        gr.dispose()
        val file = File(dir, "paint-visible-vs-through.png")
        Render3D.write(img, file)
        assertTrue(file.length() > 0)
        // Through reaches LEDs that Visible leaves alone (the tree's back)
        assertTrue(through.painted().count { it != 0 } > visible.painted().count { it != 0 })
        println("visible vs through in ${file.absolutePath}")
    }
}
