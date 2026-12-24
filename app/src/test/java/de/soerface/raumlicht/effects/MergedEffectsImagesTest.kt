package de.soerface.raumlicht.effects

import de.soerface.raumlicht.map.OrbitCamera
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File

/**
 * Pictures of the merged effects (Sweep with one band vs a wave train, up vs a swiped direction;
 * Ripple as circles on a 2D map vs shells with the 3D map) and of a crossfade between two
 * presets. Written to app/build/effects3d/ (not committed).
 */
class MergedEffectsImagesTest {
    private val dir = File("build/effects3d")
    private val cellW = 270
    private val cellH = 240
    private val amber = Color(0xFF, 0xB5, 0x47)

    private fun sheet(rows: Int, cols: Int, title: String): Pair<BufferedImage, java.awt.Graphics2D> {
        val img = BufferedImage(cellW * cols, cellH * rows + 28, BufferedImage.TYPE_INT_RGB)
        val gr = img.createGraphics()
        gr.color = Color(0x16, 0x16, 0x1A)
        gr.fillRect(0, 0, img.width, img.height)
        Render3D.label(gr, title, 8, 19, amber)
        return img to gr
    }

    @Test
    fun mergedEffects() {
        val g = Scenes3D.room()
        val s3 = Scenes3D.space(g)
        // the same LEDs as a 2D map only (the front view): what a room without a 3D map gets
        val s2 = EffectSpace.of(g.frontProjection())
        val front = OrbitCamera.front(g, cellW.toFloat(), cellH.toFloat()).copy(pitch = 0.12)
        val turned = Render3D.camera(g, cellW, cellH, turn = 0.9, pitch = 0.35)
        // a diagonal swipe on the turned view: right, a bit down and to the back
        val swipe = FloatArray(3).also { turned.screenToWorldDir(100f, 45f, it); g.toRoomDir(it) }
        val sweep = EffectKind.SWEEP.defaults
        val up = sweep.copy(inSpace = true, dir3X = 0f, dir3Y = 1f, dir3Z = 0f, solid = false, palette = EffectPalette.WARM)
        val diag = sweep.copy(inSpace = true, dir3X = swipe[0], dir3Y = swipe[1], dir3Z = swipe[2], solid = false, palette = EffectPalette.OCEAN)
        val ripple = EffectKind.RIPPLE.defaults.copy(palette = EffectPalette.NEON, size = 0.25f)
        val top = (0 until 150).maxBy { s3.y[it] }
        class Row(val label: String, val space: EffectSpace, val params: EffectParams, val cam: OrbitCamera, val effect: () -> Effect)
        val rows = listOf(
            Row("Sweep, 1 band up, trail (was Rise)", s3, up.copy(waves = 1f, trail = 1f, size = 0.12f), front) { SweepEffect() },
            Row("Sweep, 4 waves up", s3, up.copy(waves = 4f, size = 1f), front) { SweepEffect() },
            Row("Sweep, 1 band along a swipe", s3, diag.copy(waves = 1f, size = 0.15f), turned) { SweepEffect() },
            Row("Sweep, 3 waves along a swipe (was Wave)", s3, diag.copy(waves = 3f, size = 1f), turned) { SweepEffect() },
            Row("Ripple, 2D map: circles on the front", s2, ripple.copy(originX = s2.u[top], originY = s2.v[top]), turned) { RippleEffect() },
            Row("Ripple, 3D map: shells (was Sphere)", s3, ripple.copy(origin3X = s3.x[top], origin3Y = s3.y[top], origin3Z = s3.z[top]), turned) { RippleEffect() },
        )
        val times = listOf(0.3, 0.9, 1.5, 2.1)
        val (img, gr) = sheet(rows.size, times.size, "Merged effects (demo room; effect time ${times.joinToString(" / ") { "%.1f s".format(it) }})")
        for ((r, row) in rows.withIndex()) {
            val e = row.effect()
            val out = IntArray(row.space.size)
            for ((c, t) in times.withIndex()) {
                e.render(t, row.space, row.params, out)
                val x0 = c * cellW
                val y0 = 28 + r * cellH
                Render3D.draw(gr, g, out, row.cam, x0, y0, cellW - 2, cellH - 2)
                if (c == 0) Render3D.label(gr, row.label, x0 + 6, y0 + 16)
            }
        }
        gr.dispose()
        val f = File(dir, "merged-effects.png")
        Render3D.write(img, f)
        assertTrue(f.length() > 0)
        println("merged effects in ${f.absolutePath}")
    }

    private class NullOutput(override val ledCount: Int) : LedOutput {
        override val lastFrame = MutableStateFlow(LedFrame.black(ledCount))
        override suspend fun show(frame: LedFrame) {}
        override fun release() {}
        override fun close() {}
    }

    @Test
    fun crossfade() {
        val g = Scenes3D.room()
        val s = Scenes3D.space(g)
        val cam = Render3D.camera(g, cellW, cellH, turn = 0.5, pitch = 0.3)
        val player = EffectPlayer(s, NullOutput(s.size), CoroutineScope(Dispatchers.Unconfined))
        // preset A: ocean waves to the right; preset B: neon shells from the tree top
        player.effect = SweepEffect()
        player.params = EffectKind.SWEEP.defaults.copy(waves = 3f, size = 1f, solid = false, palette = EffectPalette.OCEAN, inSpace = true, dir3X = 1f, dir3Y = 0f, dir3Z = 0f)
        player.advance(2.0)
        val top = (0 until 150).maxBy { s.y[it] }
        val fade = 1.5
        val steps = 8
        val (img, gr) = sheet(1, steps, "Crossfade between two presets (\"Ocean waves\" → \"Shells from the tree top\", 1.5 s), every 0.25 s")
        for (k in 0 until steps) {
            if (k == 1) {
                player.crossfadeTo(RippleEffect(), EffectKind.RIPPLE.defaults.copy(palette = EffectPalette.NEON, origin3X = s.x[top], origin3Y = s.y[top], origin3Z = s.z[top]), fade)
            } else if (k > 1) player.advance(0.25)
            val out = player.render()
            Render3D.draw(gr, g, out, cam, k * cellW, 28, cellW - 2, cellH - 2)
            val label = when {
                k == 0 -> "before"
                else -> "fade %.0f %%".format(100 * EffectPlayer.fadeLevel(((k - 1) * 0.25 / fade).coerceAtMost(1.0)))
            }
            Render3D.label(gr, label, k * cellW + 6, 28 + 16)
        }
        gr.dispose()
        val f = File(dir, "crossfade.png")
        Render3D.write(img, f)
        assertTrue(f.length() > 0)
        println("crossfade in ${f.absolutePath}")
    }
}
