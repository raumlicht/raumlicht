package de.soerface.raumlicht.music

import de.soerface.raumlicht.effects.Render3D
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A plot of the beat triggers on synthetic music whose volume varies (a fade-in from -30 dB, a
 * dense part with 16th hi-hats, a bass line and chord stabs, a drop of 18 dB, a fade-out): the
 * sound, the onset strength with its threshold, the true kicks and the triggers. Written to
 * app/build/effects3d/beat-detection.png.
 */
class BeatDetectionImagesTest {
    @Test
    fun plot() {
        val seconds = 24.0
        fun gain(t: Double) = when {
            t < 6 -> -30.0 + 30.0 * t / 6
            t < 12 -> 0.0
            t < 16 -> -18.0
            else -> -30.0 * ((t - 16) / 8).coerceIn(0.0, 1.0)
        }
        val track = TestTrack(
            seconds, start = 0.5,
            hats = (0 until 16).toSet(), hatGain = 0.2, openHats = setOf(2, 10),
            bass = setOf(0, 3, 6, 7, 10, 13, 14), bassGain = 0.2, stabs = setOf(2, 7, 10, 15), stabGain = 0.15,
            noise = 0.01, gainDb = ::gain,
        )
        val strength = ArrayList<Float>()
        val thr = ArrayList<Float>()
        val r = DetectionResult.run("varied volume", track) { a, _ ->
            strength += a.triggerStrength
            thr += a.triggerThreshold
        }
        println(r)
        val rows = 3
        val w = 1800
        val rowSec = seconds / rows
        val waveH = 70
        val plotH = 130
        val rowH = waveH + plotH + 30
        val img = BufferedImage(w, 40 + rows * rowH, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color(0x16, 0x16, 0x1A)
        g.fillRect(0, 0, w, img.height)
        val amber = Color(0xFF, 0xB5, 0x47)
        Render3D.label(g, "Beat triggers: fade-in -30 → 0 dB, dense (16th hats, bass line, stabs), -18 dB, fade-out. White: kicks; amber: triggers; " +
            "recall %.0f %%, false %d, delay mean %.1f ms".format(r.recall * 100, r.falseTriggers, r.meanDelay * 1000), 8, 22, amber)
        val sr = track.sampleRate
        for (row in 0 until rows) {
            val t0 = row * rowSec
            val y0 = 40 + row * rowH
            fun xOf(t: Double) = ((t - t0) / rowSec * w).roundToInt()
            g.color = Color(0x22, 0x22, 0x28)
            g.fillRect(0, y0, w, waveH)
            g.color = Color(0x70, 0x90, 0xB0)
            val mid = y0 + waveH / 2
            for (x in 0 until w) {
                val a = ((t0 + x * rowSec / w) * sr).toInt()
                val b = ((t0 + (x + 1) * rowSec / w) * sr).toInt().coerceAtMost(track.buffer.size)
                var m = 0f
                for (i in a until b step 3) m = maxOf(m, abs(track.buffer[i]))
                val hgt = (m.coerceAtMost(1f) * (waveH / 2 - 3)).roundToInt()
                g.drawLine(x, mid - hgt, x, mid + hgt)
            }
            val py = y0 + waveH + 4
            g.color = Color(0x1C, 0x1C, 0x22)
            g.fillRect(0, py, w, plotH)
            val hopSec = 256.0 / sr
            fun yOf(v: Float) = py + plotH - 2 - (v.coerceIn(0f, 1.1f) / 1.1f * (plotH - 4)).roundToInt()
            g.stroke = BasicStroke(1f)
            for (series in 0..1) {
                val data = if (series == 0) strength else thr
                g.color = if (series == 0) Color(0x60, 0xD0, 0x90) else Color(0xE0, 0x50, 0x50)
                var px = -1
                var pyv = 0
                for (i in data.indices) {
                    // the analyzer runs about 1.9 hops per 10 ms block: spread them over the block
                    val t = (i + 1) * 0.01
                    if (t < t0 || t > t0 + rowSec) continue
                    val x = xOf(t)
                    val yv = yOf(data[i])
                    if (px >= 0) g.drawLine(px, pyv, x, yv)
                    px = x; pyv = yv
                }
            }
            g.stroke = BasicStroke(2f)
            g.color = Color.WHITE
            for (k in track.kicks) if (k in t0..(t0 + rowSec)) g.drawLine(xOf(k), y0 + 2, xOf(k), y0 + 14)
            g.color = amber
            for (t in r.triggers) if (t in t0..(t0 + rowSec)) g.fillOval(xOf(t) - 4, y0 + waveH - 12, 8, 8)
            Render3D.label(g, "%.0f-%.0f s · green: onset strength, red: threshold (per 10 ms block)".format(t0, t0 + rowSec), 6, py + 14)
            hopSec.let { }
        }
        g.dispose()
        val f = File("build/effects3d/beat-detection.png")
        Render3D.write(img, f)
        println("beat detection plot: ${f.absolutePath}")
    }
}
