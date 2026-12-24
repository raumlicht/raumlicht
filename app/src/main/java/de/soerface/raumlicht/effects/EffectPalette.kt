package de.soerface.raumlicht.effects

import kotlin.math.floor

/** Colour palettes for the effects; [sample] is cyclic (0 and 1 give the same colour). */
enum class EffectPalette(val label: String, private val stops: IntArray) {
    RAINBOW("Rainbow", intArrayOf()),
    WARM("Warm", intArrayOf(0xFF5A00, 0xFFB547, 0xFFE2B8, 0xFF8C10, 0xFF2A08)),
    OCEAN("Ocean", intArrayOf(0x001A60, 0x0060D0, 0x00C8D8, 0x40FFC0, 0x0090FF)),
    FIRE("Fire", intArrayOf(0x300000, 0xFF0C00, 0xFF6000, 0xFFC830, 0xFF4000)),
    NEON("Neon", intArrayOf(0xFF0090, 0x8000FF, 0x00D0FF, 0x7000FF)),
    ;

    /** Colour at [f] (wrapped into 0..1), `0xRRGGBB`. */
    fun sample(f: Float): Int {
        val w = f - floor(f)
        if (stops.isEmpty()) return hsv(w * 360f)
        val p = w * stops.size
        val i = p.toInt().coerceIn(0, stops.size - 1)
        return lerpColor(stops[i], stops[(i + 1) % stops.size], p - i)
    }

    companion object {
        /** Fully saturated colour of [hue] degrees, `0xRRGGBB`. */
        fun hsv(hue: Float): Int {
            val h = ((hue % 360f) + 360f) % 360f / 60f
            val x = 1f - kotlin.math.abs(h % 2f - 1f)
            // no Triple here: this runs per LED and frame
            return when (h.toInt()) {
                0 -> rgb(1f, x, 0f)
                1 -> rgb(x, 1f, 0f)
                2 -> rgb(0f, 1f, x)
                3 -> rgb(0f, x, 1f)
                4 -> rgb(x, 0f, 1f)
                else -> rgb(1f, 0f, x)
            }
        }

        private fun rgb(r: Float, g: Float, b: Float): Int = (ch(r) shl 16) or (ch(g) shl 8) or ch(b)

        private fun ch(v: Float) = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
    }
}

/** Linear mix of two `0xRRGGBB` colours. */
fun lerpColor(a: Int, b: Int, t: Float): Int {
    val r = lerpCh(a shr 16, b shr 16, t)
    val g = lerpCh(a shr 8, b shr 8, t)
    val bl = lerpCh(a, b, t)
    return (r shl 16) or (g shl 8) or bl
}

private fun lerpCh(a: Int, b: Int, t: Float): Int {
    val x = a and 0xFF
    val y = b and 0xFF
    return (x + (y - x) * t + 0.5f).toInt().coerceIn(0, 255)
}

/** [color] scaled by [k] (0..1). */
fun scaleColor(color: Int, k: Float): Int {
    if (k <= 0f) return 0
    if (k >= 1f) return color and 0xFFFFFF
    val r = (((color shr 16) and 0xFF) * k + 0.5f).toInt()
    val g = (((color shr 8) and 0xFF) * k + 0.5f).toInt()
    val b = ((color and 0xFF) * k + 0.5f).toInt()
    return (r shl 16) or (g shl 8) or b
}
