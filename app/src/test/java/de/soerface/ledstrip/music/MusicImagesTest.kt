package de.soerface.ledstrip.music

import de.soerface.ledstrip.effects.EffectKind
import de.soerface.ledstrip.effects.EffectPalette
import de.soerface.ledstrip.effects.EffectPlayer
import de.soerface.ledstrip.effects.MusicReaction
import de.soerface.ledstrip.effects.Render3D
import de.soerface.ledstrip.effects.RippleEffect
import de.soerface.ledstrip.effects.Scenes3D
import de.soerface.ledstrip.effects.SpectrumEffect
import de.soerface.ledstrip.wled.LedFrame
import de.soerface.ledstrip.wled.LedOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Contact sheet: Ripple (a shell per beat, bass → size) and Spectrum (bands up the room) reacting
 * to the synthetic 124 BPM beat over 2 bars, through the whole chain (analyzer → beat clock →
 * reactor with 60 ms latency → player at 50 fps). Above each bar: the sound (waveform), the true
 * beats (white), when the light of each fired beat shows (amber) and the frames below (ticks).
 * Written to app/build/effects3d/music-reaction.png.
 */
class MusicImagesTest {
    private class NullOutput(override val ledCount: Int) : LedOutput {
        override val lastFrame = MutableStateFlow(LedFrame.black(ledCount))
        override suspend fun show(frame: LedFrame) {}
        override fun release() {}
        override fun close() {}
    }

    @Test
    fun contactSheet() {
        val g = Scenes3D.room()
        val space = Scenes3D.space(g)
        val beat = SyntheticBeat(bpm = 124.0, noise = 0.03)
        val sr = beat.sampleRate
        val analyzer = MusicAnalyzer(sr)
        val st = MusicState()
        val reactor = MusicReactor().apply { latency = 0.06 }
        val top = (0 until 150).maxBy { space.y[it] }
        val ripple = EffectPlayer(space, NullOutput(space.size), CoroutineScope(Dispatchers.Unconfined)).apply {
            effect = RippleEffect()
            params = EffectKind.RIPPLE.defaults.copy(
                palette = EffectPalette.NEON, size = 0.2f, origin3X = space.x[top], origin3Y = space.y[top], origin3Z = space.z[top],
                modulations = listOf(MusicReaction.BEAT.of(1f), MusicReaction.BASS_SIZE.of(0.4f)), reactionsSet = true,
            )
        }
        val spectrum = EffectPlayer(space, NullOutput(space.size), CoroutineScope(Dispatchers.Unconfined)).apply {
            effect = SpectrumEffect()
            params = EffectKind.SPECTRUM.defaults.copy(size = 0.25f)
        }
        val period = 60.0 / 124
        // two bars from the first downbeat after 10 s (beat 0 of the synthetic beat is a downbeat)
        val barStart = kotlin.math.ceil(10.0 / (4 * period)) * 4 * period
        val cols = 8
        // frames whose light shows 40 ms after each eighth note
        val wanted = (0 until 2 * cols).map { barStart + it * period / 2 + 0.04 }
        val frames = HashMap<Int, Pair<IntArray, IntArray>>()
        val frameAt = DoubleArray(wanted.size)
        val lit = ArrayList<Double>()
        val buf = ShortArray(480)
        var pos = 0L
        var seen = 0L
        val end = barStart + 8 * period + 0.2
        var frame = 0
        while (frame * 0.02 < end) {
            val now = frame * 0.02
            while (pos + buf.size <= now * sr) {
                beat.render(buf, 0, pos, buf.size); analyzer.process(buf, 0, buf.size); pos += buf.size
            }
            analyzer.publish(st)
            val inputs = reactor.update(now, st, on = true)
            if (inputs.beats != seen) { seen = inputs.beats; lit.add(now + reactor.latency) }
            for (p in listOf(ripple, spectrum)) { p.inputs = inputs; p.advance(0.02) }
            val shows = now + reactor.latency
            for ((k, w) in wanted.withIndex()) {
                if (abs(shows - w) < 0.01 + 1e-9 && k !in frames) {
                    frames[k] = ripple.render() to spectrum.render()
                    frameAt[k] = shows
                }
            }
            frame++
        }
        assertTrue(frames.size == wanted.size)

        val cellW = 220
        val cellH = 190
        val waveH = 64
        val title = 30
        val rows = 4
        val img = BufferedImage(cellW * cols, title + rows * (waveH + cellH), BufferedImage.TYPE_INT_RGB)
        val gr = img.createGraphics()
        gr.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
        gr.color = Color(0x16, 0x16, 0x1A)
        gr.fillRect(0, 0, img.width, img.height)
        val amber = Color(0xFF, 0xB5, 0x47)
        Render3D.label(gr, "Music reaction: synthetic beat 124 BPM, 2 bars (after 10 s of lock-in), frames 40 ms after each eighth; latency 60 ms", 8, 20, amber)
        val cam = Render3D.camera(g, cellW, cellH, turn = 0.45, pitch = 0.25)
        val barLen = 4 * period
        for (r in 0 until rows) {
            val bar = r % 2
            val isRipple = r < 2
            val y0 = title + r * (waveH + cellH)
            val t0 = barStart + bar * barLen
            // waveform of the bar
            val w = img.width
            gr.color = Color(0x22, 0x22, 0x28)
            gr.fillRect(0, y0, w, waveH)
            gr.color = Color(0x70, 0x90, 0xB0)
            val mid = y0 + waveH / 2
            for (x in 0 until w) {
                val a = ((t0 + x / w.toDouble() * barLen) * sr).toLong()
                val b = ((t0 + (x + 1) / w.toDouble() * barLen) * sr).toLong()
                var m = 0f
                var i = a
                while (i < b) { m = maxOf(m, abs(beat.sample(i))); i += 4 }
                val h = (m * (waveH / 2 - 4)).roundToInt()
                gr.drawLine(x, mid - h, x, mid + h)
            }
            fun xOf(t: Double) = ((t - t0) / barLen * w).roundToInt()
            gr.stroke = BasicStroke(2f)
            for (b in beat.beats(t0 - 1e-6, t0 + barLen - 1e-6)) {
                gr.color = Color.WHITE
                gr.drawLine(xOf(b), y0 + 2, xOf(b), y0 + waveH - 2)
            }
            gr.color = amber
            for (l in lit) if (l >= t0 - 0.05 && l < t0 + barLen - 0.05) gr.fillOval(xOf(l) - 5, y0 + 2, 10, 10)
            gr.color = Color(0xCC, 0xCC, 0xCC)
            for (c in 0 until cols) {
                val k = bar * cols + c
                val x = xOf(frameAt[k])
                gr.fillPolygon(intArrayOf(x - 5, x + 5, x), intArrayOf(y0 + waveH, y0 + waveH, y0 + waveH - 8), 3)
            }
            Render3D.label(gr, (if (isRipple) "Ripple (beat: a shell; bass: size)" else "Spectrum (bass at the bottom)") + " · bar ${bar + 1}", 6, y0 + waveH - 6)
            for (c in 0 until cols) {
                val k = bar * cols + c
                val (rc, sc) = frames[k]!!
                val x0 = c * cellW
                Render3D.draw(gr, g, if (isRipple) rc else sc, cam, x0, y0 + waveH, cellW - 2, cellH - 2)
                Render3D.label(gr, if (c % 2 == 0) "beat ${c / 2 + 1}" else "+ ½", x0 + 6, y0 + waveH + 16)
            }
        }
        gr.dispose()
        val f = File("build/effects3d/music-reaction.png")
        Render3D.write(img, f)
        val errors = lit.filter { it > barStart - 0.1 }.map { l -> beat.beats(l - 0.3, l + 0.3).minBy { abs(it - l) } - l }
        println("music contact sheet in ${f.absolutePath}; light vs beat over the 2 bars: ${errors.map { "%+.0f ms".format(-it * 1000) }}")
    }
}
