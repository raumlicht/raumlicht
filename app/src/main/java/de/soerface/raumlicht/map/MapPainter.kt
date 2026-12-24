package de.soerface.raumlicht.map

import de.soerface.raumlicht.wled.LedFrame
import kotlin.math.roundToInt

/** Tools of the map screen. */
enum class PaintTool(val label: String) {
    /** Drag to paint all LEDs near the finger. */
    BRUSH("Brush"),
    /** Tap to toggle the nearest LED. */
    TAP("Tap"),
    /** Live touch: LEDs near the finger glow and fade out; nothing is painted. */
    LIGHT("Light");

    companion object {
        /** The tool saved under [name]; unknown or removed tools (e.g. the old "RANGE") give [BRUSH]. */
        fun fromSaved(name: String?): PaintTool = entries.firstOrNull { it.name == name } ?: BRUSH
    }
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

    /** Paints LEDs [indices] (e.g. picked in the 3D view). Returns true if anything changed. */
    fun paint(indices: IntArray, color: Int): Boolean {
        var changed = false
        for (i in indices) if (i in 0 until size) changed = set(i, color) || changed
        return changed
    }

    /**
     * 3D brush: paints every LED within [radiusM] (a sphere in space) of LED [center] of [g],
     * so strips behind it within the radius are hit too. Returns true if anything changed.
     */
    fun brushSphere(g: MapGeometry3D, center: Int, radiusM: Float, color: Int): Boolean =
        paint(g.withinSphere(center, radiusM), color)

    /** Switches LED [i] on in [color] if it is off, else off (the Tap tool on the 3D view). */
    fun toggleLed(i: Int, color: Int) {
        if (i in 0 until size) set(i, if (colors[i] != 0) 0 else color)
    }

    /**
     * 3D light: LEDs within [radiusM] of LED [center] of [g] glow in [color], with the same soft
     * falloff as in 2D over the 3D distance.
     */
    fun lightSphere(g: MapGeometry3D, center: Int, radiusM: Float, color: Int, now: Long) {
        for (i in g.withinSphere(center, radiusM)) {
            trail.touch(i, LightTrail.falloff(kotlin.math.sqrt(g.distance2(center, i)), radiusM), color, now)
        }
    }

    /** 3D light ("visible" reach): LEDs [indices] glow in [color] with [intensities] (0..1, same order). */
    fun lightLeds(indices: IntArray, intensities: FloatArray, color: Int, now: Long) {
        for (k in indices.indices) {
            val i = indices[k]
            if (i in 0 until size) trail.touch(i, intensities[k], color, now)
        }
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
