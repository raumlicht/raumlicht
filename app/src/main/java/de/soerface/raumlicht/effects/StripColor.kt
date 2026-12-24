package de.soerface.raumlicht.effects

import kotlin.math.pow

/**
 * Colour correction from screen colours to what is sent to the LEDs, so that the strip looks
 * roughly like the screen.
 *
 * A screen colour is sRGB: its values are gamma-encoded (the light is about (value/255)^2.2), so
 * that 50 % on the slider looks half as bright. A WS2812 (and WLED's realtime mode, which passes
 * our values on unchanged by default) drives the LED with the value as a duty cycle: the light is
 * linear in the value. Sending the screen's values as they are makes every mid value far too
 * bright on the strip: orange (255, 140, 16) shows yellow, a pastel or a warm white with a strong
 * green/blue part washes out to white, dim parts of an effect glow. So the values are decoded
 * from sRGB to linear light ([toLinear]) before they are sent; brightness then scales the light
 * (the slider squared, as before).
 *
 * Not corrected: the LEDs' own primaries and white point (WS2812 white is bluish, its red deeper
 * than a screen's). Calibration patterns and test patterns are sent raw.
 */
object StripColor {
    /** Linear light 0..1 per sRGB value. */
    private val linear = FloatArray(256) { v ->
        val x = v / 255f
        if (x <= 0.04045f) x / 12.92f else ((x + 0.055f) / 1.055f).pow(2.4f)
    }

    /** sRGB value 0..255 per 1/4096 of linear light (for [perceived]). */
    private val encode = IntArray(4097) { i ->
        val x = i / 4096f
        val c = if (x <= 0.0031308f) 12.92f * x else 1.055f * x.pow(1f / 2.4f) - 0.055f
        (c * 255f + 0.5f).toInt().coerceIn(0, 255)
    }

    /** Light 0..1 of sRGB value [v] (0..255). */
    fun toLinear(v: Int): Float = linear[v and 0xFF]

    /** What to send for screen colour [rgb] at light factor [f] (0..1, linear). */
    fun toStrip(rgb: Int, f: Float = 1f): Int {
        val k = 255f * f.coerceIn(0f, 1f)
        val r = (linear[(rgb shr 16) and 0xFF] * k + 0.5f).toInt()
        val g = (linear[(rgb shr 8) and 0xFF] * k + 0.5f).toInt()
        val b = (linear[rgb and 0xFF] * k + 0.5f).toInt()
        return (r shl 16) or (g shl 8) or b
    }

    /** The frame to send for screen colours [colors] at the brightness slider [brightness] (squared, like [de.soerface.raumlicht.map.MapPainter.scale]). */
    fun frame(colors: IntArray, brightness: Float): IntArray {
        val f = brightness.coerceIn(0f, 1f).let { it * it }
        return IntArray(colors.size) { toStrip(colors[it], f) }
    }

    /** How raw LED value [raw] (`0xRRGGBB` as sent) looks, as a screen colour (for pictures: strip vs screen). */
    fun perceived(raw: Int): Int {
        val r = encode[(((raw shr 16) and 0xFF) * 4096 + 127) / 255]
        val g = encode[(((raw shr 8) and 0xFF) * 4096 + 127) / 255]
        val b = encode[((raw and 0xFF) * 4096 + 127) / 255]
        return (r shl 16) or (g shl 8) or b
    }
}

/**
 * The single colours offered everywhere a colour is picked (painting, effects, path points). Chosen
 * to be distinct on the strip (with [StripColor]'s correction): one warm and one cold white and
 * eight saturated hues around the circle, no two neighbours alike. The warm white is a pale
 * peach on screen; corrected it is sent as about (255, 170, 83), the warm white of a WS2812.
 */
object LedColors {
    data class Named(val name: String, val rgb: Int)

    val WARM_WHITE = Named("Warm white", 0xFFD49A)
    val WHITE = Named("White", 0xFFFFFF)
    val RED = Named("Red", 0xFF0000)
    val ORANGE = Named("Orange", 0xFF8000)
    val YELLOW = Named("Yellow", 0xFFD200)
    val GREEN = Named("Green", 0x00FF30)
    val CYAN = Named("Cyan", 0x00E5FF)
    val BLUE = Named("Blue", 0x0040FF)
    val PURPLE = Named("Purple", 0x8A00FF)
    val PINK = Named("Pink", 0xFF1493)

    val swatches = listOf(WARM_WHITE, WHITE, RED, ORANGE, YELLOW, GREEN, CYAN, BLUE, PURPLE, PINK)
    val colors: List<Int> = swatches.map { it.rgb }

    /** The default colour of single-colour effects and new path points. */
    const val DEFAULT = 0xFFD49A
}
