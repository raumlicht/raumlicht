package de.soerface.ledstrip.map

import de.soerface.ledstrip.calibration.LedMap
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** An axis-aligned rectangle in map coordinates. */
data class MapRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

/**
 * LED positions of a calibrated map in **map coordinates**: pixels of the calibration image
 * (so distances are undistorted), plus hit-testing. Plain Kotlin, no Android.
 */
class MapGeometry(
    val xs: FloatArray,
    val ys: FloatArray,
    /** Size of the calibration image, i.e. the extent of the reference photo. */
    val imageWidth: Float,
    val imageHeight: Float,
    /** Per LED: position estimated rather than seen. */
    val estimated: BooleanArray = BooleanArray(xs.size),
) {
    init {
        require(xs.size == ys.size && estimated.size == xs.size)
    }

    val size: Int get() = xs.size

    /** Median distance between consecutive LEDs (0-length steps of piled-up estimates ignored). */
    val spacing: Float = run {
        val d = (0 until size - 1).map { hypot(xs[it + 1] - xs[it], ys[it + 1] - ys[it]) }.filter { it > 1e-3f }.sorted()
        d.getOrNull(d.size / 2) ?: 5f
    }

    /** Extent of the LEDs with a margin of 1.5 spacings: what the map view fits to the screen. */
    val bounds: MapRect = run {
        if (size == 0) return@run MapRect(0f, 0f, max(imageWidth, 1f), max(imageHeight, 1f))
        val m = spacing * 1.5f
        val l = xs.min() - m
        val t = ys.min() - m
        MapRect(l, t, max(xs.max() + m, l + 1f), max(ys.max() + m, t + 1f))
    }

    /** The LED closest to (x, y) within [maxDistance], or null. Ties go to the lower index. */
    fun nearest(x: Float, y: Float, maxDistance: Float = Float.MAX_VALUE): Int? {
        var best = -1
        var bestD = maxDistance * maxDistance
        for (i in 0 until size) {
            val dx = xs[i] - x
            val dy = ys[i] - y
            val d = dx * dx + dy * dy
            if (d < bestD || (best < 0 && d <= bestD)) {
                bestD = d
                best = i
            }
        }
        return best.takeIf { it >= 0 }
    }

    /** All LEDs within [radius] of (x, y), in index order. */
    fun within(x: Float, y: Float, radius: Float): List<Int> = withinSegment(x, y, x, y, radius)

    /** All LEDs within [radius] of the segment (x0, y0)-(x1, y1) (a finger's move), in index order. */
    fun withinSegment(x0: Float, y0: Float, x1: Float, y1: Float, radius: Float): List<Int> {
        val out = ArrayList<Int>()
        for (i in 0 until size) if (distanceToSegment(xs[i], ys[i], x0, y0, x1, y1) <= radius) out += i
        return out
    }

    fun distanceToSegment(i: Int, x0: Float, y0: Float, x1: Float, y1: Float): Float =
        distanceToSegment(xs[i], ys[i], x0, y0, x1, y1)

    companion object {
        fun of(map: LedMap): MapGeometry = MapGeometry(
            FloatArray(map.ledCount) { map.leds[it].x * map.imageWidth },
            FloatArray(map.ledCount) { map.leds[it].y * map.imageHeight },
            map.imageWidth.toFloat(),
            map.imageHeight.toFloat(),
            BooleanArray(map.ledCount) { map.leds[it].estimated },
        )

        /** Indices from [a] to [b] inclusive in strip order, whichever comes first. */
        fun range(a: Int, b: Int): IntRange = min(a, b)..max(a, b)

        fun distanceToSegment(px: Float, py: Float, x0: Float, y0: Float, x1: Float, y1: Float): Float {
            val dx = x1 - x0
            val dy = y1 - y0
            val len2 = dx * dx + dy * dy
            val t = if (len2 <= 0f) 0f else (((px - x0) * dx + (py - y0) * dy) / len2).coerceIn(0f, 1f)
            val ex = x0 + t * dx - px
            val ey = y0 + t * dy - py
            return sqrt(ex * ex + ey * ey)
        }
    }
}
