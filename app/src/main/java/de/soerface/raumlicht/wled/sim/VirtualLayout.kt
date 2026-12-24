package de.soerface.raumlicht.wled.sim

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Shapes the simulated strip can be laid out in. */
enum class LayoutShape(val label: String) {
    FREEFORM("Free-form loop"),
    SPIRAL("Spiral"),
    ZIGZAG("Zigzag"),
    S_CURVE("S-curve"),
}

/**
 * Ground truth for the simulator: the physical 2D position of every LED of the simulated strip,
 * in centimeters on a flat surface (x to the right, y downwards, like image coordinates).
 * Calibration tests render a virtual camera image from this and compare the result against it.
 */
class VirtualLayout(val shape: LayoutShape, val positions: List<Point>, val spacingCm: Float) {
    data class Point(val x: Float, val y: Float)

    val size: Int get() = positions.size

    val minX: Float = positions.minOfOrNull { it.x } ?: 0f
    val minY: Float = positions.minOfOrNull { it.y } ?: 0f
    val maxX: Float = positions.maxOfOrNull { it.x } ?: 0f
    val maxY: Float = positions.maxOfOrNull { it.y } ?: 0f
    val width: Float get() = maxX - minX
    val height: Float get() = maxY - minY

    /**
     * Positions scaled uniformly into the unit square (aspect ratio kept, centered), e.g. for
     * drawing or as a stand-in for normalized image coordinates.
     */
    fun normalized(): List<Point> {
        val extent = maxOf(width, height).takeIf { it > 0f } ?: 1f
        val ox = (extent - width) / 2f
        val oy = (extent - height) / 2f
        return positions.map { Point((it.x - minX + ox) / extent, (it.y - minY + oy) / extent) }
    }

    companion object {
        /** 30 LEDs per meter. */
        const val DEFAULT_SPACING_CM = 100f / 30f
        const val DEFAULT_LED_COUNT = 150

        fun create(
            shape: LayoutShape = LayoutShape.FREEFORM,
            ledCount: Int = DEFAULT_LED_COUNT,
            spacingCm: Float = DEFAULT_SPACING_CM,
        ): VirtualLayout {
            val curve = curve(shape)
            return VirtualLayout(shape, placeAlong(curve, ledCount, spacingCm), spacingCm)
        }

        /** A dense polyline of the shape in arbitrary units; it gets scaled to the strip length. */
        private fun curve(shape: LayoutShape, samples: Int = 4000): List<Point> = when (shape) {
            LayoutShape.FREEFORM -> (0..samples).map { i ->
                // an open, egg-shaped loop with some wobble, as if taped onto a wall by hand
                val t = i.toDouble() / samples * 1.8 * PI + 0.3
                Point(
                    (100 * cos(t) + 25 * cos(2 * t + 1.0) + 8 * sin(5 * t)).toFloat(),
                    (70 * sin(t) + 20 * sin(3 * t + 0.5)).toFloat(),
                )
            }
            LayoutShape.SPIRAL -> (0..samples).map { i ->
                // Archimedean spiral, 3 turns starting one ring gap away from the center
                val turns = 3.0
                val theta = i.toDouble() / samples * turns * 2 * PI
                val r = 1.0 + theta / (2 * PI)
                Point((r * cos(theta)).toFloat(), (r * sin(theta)).toFloat())
            }
            LayoutShape.ZIGZAG -> {
                // 5 horizontal rows, back and forth, row distance 1/6 of the row length
                val rows = 5
                val corners = (0 until rows).flatMap { row ->
                    val y = row / 6f
                    if (row % 2 == 0) listOf(Point(0f, y), Point(1f, y)) else listOf(Point(1f, y), Point(0f, y))
                }
                densify(corners, samples)
            }
            LayoutShape.S_CURVE -> (0..samples).map { i ->
                // two full sine periods, amplitude a quarter of the wavelength
                val t = i.toDouble() / samples
                Point((t * 2).toFloat(), (0.25 * sin(t * 4 * PI)).toFloat())
            }
        }

        private fun densify(corners: List<Point>, samples: Int): List<Point> {
            val perSegment = samples / (corners.size - 1)
            val out = ArrayList<Point>()
            for (s in 0 until corners.size - 1) {
                val a = corners[s]
                val b = corners[s + 1]
                for (k in 0 until perSegment) {
                    val f = k.toFloat() / perSegment
                    out += Point(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f)
                }
            }
            out += corners.last()
            return out
        }

        /** Scales [curve] to the strip length and places [count] LEDs at equal arc-length steps. */
        private fun placeAlong(curve: List<Point>, count: Int, spacing: Float): List<Point> {
            if (count <= 0) return emptyList()
            val cumulative = FloatArray(curve.size)
            for (i in 1 until curve.size) {
                cumulative[i] = cumulative[i - 1] +
                    hypot(curve[i].x - curve[i - 1].x, curve[i].y - curve[i - 1].y)
            }
            val total = cumulative.last()
            val stripLength = (count - 1) * spacing
            val scale = if (total > 0f) stripLength / total else 1f
            val result = ArrayList<Point>(count)
            var seg = 1
            for (n in 0 until count) {
                val target = if (count == 1) 0f else n * total / (count - 1)
                while (seg < curve.size - 1 && cumulative[seg] < target) seg++
                val a = curve[seg - 1]
                val b = curve.getOrElse(seg) { a }
                val segLen = cumulative.getOrElse(seg) { total } - cumulative[seg - 1]
                val f = if (segLen > 0f) ((target - cumulative[seg - 1]) / segLen).coerceIn(0f, 1f) else 0f
                result += Point((a.x + (b.x - a.x) * f) * scale, (a.y + (b.y - a.y) * f) * scale)
            }
            // move into positive coordinates
            val mx = result.minOf { it.x }
            val my = result.minOf { it.y }
            return result.map { Point(it.x - mx, it.y - my) }
        }
    }
}
