package de.soerface.raumlicht.export

import de.soerface.raumlicht.effects.StripColor
import kotlin.math.pow

/**
 * From the effects' screen colours to the values in the GIF, so that the LEDs shine as in the live
 * stream and nothing is corrected twice.
 *
 * Live, the app sends linear LED values ([StripColor], if the correction is on) and WLED leaves
 * them alone (its "disable gamma for realtime" is on by default). A GIF is an effect like any
 * other, so WLED applies its own gamma to it (on by default, 2.2): the file then has to hold
 * gamma-encoded values, which are nearly the screen colours. With WLED's gamma off it holds the
 * linear ones. The app's brightness is part of the values; WLED's brightness acts on both.
 *
 * In between, colours are [perceived] values (light^(1/2.2)), where equal steps look about equal:
 * the palette is made there.
 *
 * @param liveGamma the gamma WLED applies to the live stream (1 = none).
 * @param playGamma the gamma WLED applies to its own effects (1 = none).
 */
class GifColors(colorCorrection: Boolean, brightness: Float, liveGamma: Double = 1.0, playGamma: Double = 2.2) {
    private val toPerceived = IntArray(256) { s ->
        val f = brightness.coerceIn(0f, 1f).let { it * it }
        val sent = (if (colorCorrection) StripColor.toLinear(s) else s / 255f) * f
        (255 * sent.toDouble().pow(liveGamma / PERCEPTION) + 0.5).toInt().coerceIn(0, 255)
    }

    private val toDevice = IntArray(256) { p ->
        (255 * (p / 255.0).pow(PERCEPTION / playGamma) + 0.5).toInt().coerceIn(0, 255)
    }

    /** Screen colours to perceived ones, in place. */
    fun perceived(colors: IntArray) {
        for (i in colors.indices) colors[i] = map(colors[i], toPerceived)
    }

    /** A perceived colour as written to the GIF. */
    fun device(rgb: Int): Int = map(rgb, toDevice)

    private fun map(c: Int, t: IntArray): Int = (t[(c shr 16) and 0xFF] shl 16) or (t[(c shr 8) and 0xFF] shl 8) or t[c and 0xFF]

    private companion object {
        const val PERCEPTION = 2.2
    }
}
