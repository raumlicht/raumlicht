package de.soerface.raumlicht.ui.test

import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.rgb

/** Simple patterns to check that the LED output works. */
enum class TestPattern(val label: String) {
    OFF("All off"),
    WHITE("White (dim)"),
    RAINBOW("Rainbow"),
    CHASE("Chase"),
}

object TestPatterns {
    /** Low white: 150 LEDs at full white would draw ~9 A. */
    const val DIM_WHITE = 0x282828
    const val CHASE_COLOR = 0xFFFFFF
    const val CHASE_STEP_MILLIS = 50L

    fun allOff(count: Int) = LedFrame.black(count)

    fun white(count: Int) = LedFrame.solid(count, DIM_WHITE)

    /** One full hue cycle from the first to the last LED, at reduced brightness. */
    fun rainbow(count: Int, value: Float = 0.5f) = LedFrame(count) { i -> hsv(360f * i / count, 1f, value) }

    /** A single lit LED at [step] modulo [count]. */
    fun chase(count: Int, step: Int) = LedFrame(count) { i ->
        if (count > 0 && i == Math.floorMod(step, count)) CHASE_COLOR else 0
    }

    /** HSV to `0xRRGGBB`, hue in degrees. */
    fun hsv(hue: Float, saturation: Float, value: Float): Int {
        val h = ((hue % 360f) + 360f) % 360f / 60f
        val c = value * saturation
        val x = c * (1 - kotlin.math.abs(h % 2 - 1))
        val m = value - c
        val (r, g, b) = when (h.toInt()) {
            0 -> Triple(c, x, 0f)
            1 -> Triple(x, c, 0f)
            2 -> Triple(0f, c, x)
            3 -> Triple(0f, x, c)
            4 -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        fun ch(v: Float) = Math.round((v + m) * 255)
        return rgb(ch(r), ch(g), ch(b))
    }
}
