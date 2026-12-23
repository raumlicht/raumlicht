package de.soerface.ledstrip.map

import de.soerface.ledstrip.wled.LedFrame
import kotlin.math.roundToInt

/** Tools of the map screen. */
enum class PaintTool(val label: String) {
    /** Drag to paint all LEDs near the finger. */
    BRUSH("Brush"),
    /** Tap to toggle the nearest LED. */
    TAP("Tap"),
    /** Tap the first and the last LED to fill everything between them along the strip. */
    RANGE("Range"),
    /** Live touch: LEDs near the finger glow and fade out; nothing is painted. */
    LIGHT("Light"),
}

/**
 * The painted state of a mapped strip and the operations of the map tools, all in map
 * coordinates (see [MapGeometry]). Colours are `0xRRGGBB`, 0 = off. Plain Kotlin, not thread
 * safe: call from one thread.
 */
class MapPainter(val geometry: MapGeometry, initial: IntArray? = null, fadeMillis: Long = LightTrail.DEFAULT_FADE_MILLIS) {
    val size: Int get() = geometry.size

    private val colors = IntArray(size) { i -> initial?.getOrNull(i)?.and(0xFFFFFF) ?: 0 }
    val trail = LightTrail(size, fadeMillis)

    /** First LED of a range being selected with [PaintTool.RANGE], or null. */
    var rangeStart: Int? = null
        private set

    /** Painted colour of LED [i]. */
    operator fun get(i: Int): Int = colors[i]

    fun painted(): IntArray = colors.copyOf()

    /** Paints every LED within [radius] of the finger's move from (x0, y0) to (x1, y1). Returns true if anything changed. */
    fun brush(x0: Float, y0: Float, x1: Float, y1: Float, radius: Float, color: Int): Boolean {
        var changed = false
        for (i in geometry.withinSegment(x0, y0, x1, y1, radius)) changed = set(i, color) || changed
        return changed
    }

    /**
     * Toggles the LED nearest to (x, y) within [hitRadius]: off becomes [color], lit becomes off
     * (with the eraser, [color] = 0, it is switched off). Returns its index, or null if none was hit.
     */
    fun toggle(x: Float, y: Float, hitRadius: Float, color: Int): Int? {
        val i = geometry.nearest(x, y, hitRadius) ?: return null
        set(i, if (colors[i] != 0) 0 else color)
        return i
    }

    /**
     * Range tool: the first tap selects the LED nearest to (x, y), the second fills all LEDs
     * from the first to this one (in strip order) with [color]. Tapping the same LED again
     * cancels. A tap that hits no LED is ignored. Returns the range filled, if any.
     */
    fun rangeTap(x: Float, y: Float, hitRadius: Float, color: Int): IntRange? {
        val i = geometry.nearest(x, y, hitRadius) ?: return null
        val start = rangeStart
        if (start == null) {
            rangeStart = i
            return null
        }
        rangeStart = null
        if (start == i) return null
        val r = MapGeometry.range(start, i)
        fill(r, color)
        return r
    }

    fun cancelRange() {
        rangeStart = null
    }

    fun fill(range: IntRange, color: Int) {
        for (i in range) if (i in 0 until size) set(i, color)
    }

    fun fillAll(color: Int) = fill(0 until size, color)

    fun clearAll() = fillAll(0)

    /**
     * Light tool: LEDs near the finger's move from (x0, y0) to (x1, y1) glow in [color] with a
     * soft falloff over [radius]; they fade out after [LightTrail.fadeMillis].
     */
    fun light(x0: Float, y0: Float, x1: Float, y1: Float, radius: Float, color: Int, now: Long) {
        for (i in geometry.withinSegment(x0, y0, x1, y1, radius)) {
            trail.touch(i, LightTrail.falloff(geometry.distanceToSegment(i, x0, y0, x1, y1), radius), color, now)
        }
    }

    /** What the strip shows at [now]: the painted colours with the light trail blended over them. */
    fun display(now: Long): IntArray {
        val out = colors.copyOf()
        if (!trail.isActive(now)) return out
        for (i in 0 until size) {
            val v = trail.value(i, now)
            if (v > 0f) out[i] = blend(out[i], trail.color(i), v)
        }
        return out
    }

    /** The frame to send at [now], scaled by [brightness] (0..1, see [scale]). */
    fun frame(now: Long, brightness: Float): LedFrame = LedFrame.fromColors(scale(display(now), brightness))

    private fun set(i: Int, color: Int): Boolean {
        val c = color and 0xFFFFFF
        if (colors[i] == c) return false
        colors[i] = c
        return true
    }

    companion object {
        /** Linear mix of two `0xRRGGBB` colours, [t] = 0 gives [a], 1 gives [b]. */
        fun blend(a: Int, b: Int, t: Float): Int {
            fun ch(shift: Int): Int {
                val x = (a shr shift) and 0xFF
                val y = (b shr shift) and 0xFF
                return (x + (y - x) * t).roundToInt().coerceIn(0, 255)
            }
            return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }

        /**
         * Scales every colour by the global brightness. The slider value is squared, so the lower
         * half of the slider is usable (perceived brightness is far from linear).
         */
        fun scale(colors: IntArray, brightness: Float): IntArray {
            val f = brightness.coerceIn(0f, 1f).let { it * it }
            if (f >= 1f) return colors
            return IntArray(colors.size) { blend(0, colors[it], f) }
        }
    }
}
