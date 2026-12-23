package de.soerface.ledstrip.effects

import de.soerface.ledstrip.map.MapGeometry

/**
 * LED positions normalized for effects: the bounding box of the LEDs is scaled (keeping the
 * aspect ratio) so that its longer side spans 0..1 and centered on (0.5, 0.5). So effects span
 * the actual strip, whatever part of the camera image it covered. y points down, like the map.
 * The wiring order is kept only as the index (for the classic effects).
 */
class EffectSpace(xs: FloatArray, ys: FloatArray) {
    init {
        require(xs.size == ys.size)
    }

    val size: Int = xs.size

    /** Normalized x per LED; 0..1 along the longer side of the bounding box. */
    val u = FloatArray(size)

    /** Normalized y per LED (down). */
    val v = FloatArray(size)

    /** Center of the LEDs' bounding box, in map coordinates. */
    val centerX: Float
    val centerY: Float

    /** Map units per effect unit (the longer side of the bounding box; 1 if all LEDs coincide). */
    val scale: Float

    init {
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (i in 0 until size) {
            l = minOf(l, xs[i]); r = maxOf(r, xs[i])
            t = minOf(t, ys[i]); b = maxOf(b, ys[i])
        }
        if (size == 0) { l = 0f; r = 0f; t = 0f; b = 0f }
        centerX = (l + r) / 2f
        centerY = (t + b) / 2f
        val s = maxOf(r - l, b - t)
        scale = if (s > 1e-6f) s else 1f
        for (i in 0 until size) {
            u[i] = toEffectX(xs[i])
            v[i] = toEffectY(ys[i])
        }
    }

    fun toEffectX(mapX: Float): Float = (mapX - centerX) / scale + 0.5f
    fun toEffectY(mapY: Float): Float = (mapY - centerY) / scale + 0.5f
    fun toMapX(u: Float): Float = (u - 0.5f) * scale + centerX
    fun toMapY(v: Float): Float = (v - 0.5f) * scale + centerY

    /** Largest distance from (ox, oy) to any LED, in effect units. */
    fun maxDistanceFrom(ox: Float, oy: Float): Float {
        var m = 0f
        for (i in 0 until size) {
            val dx = u[i] - ox
            val dy = v[i] - oy
            val d = dx * dx + dy * dy
            if (d > m) m = d
        }
        return kotlin.math.sqrt(m)
    }

    companion object {
        fun of(geometry: MapGeometry): EffectSpace = EffectSpace(geometry.xs, geometry.ys)
    }
}
