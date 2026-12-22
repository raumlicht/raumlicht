package de.soerface.ledstrip.calibration

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/** A translation between two frames, in pixels, and how well the frames matched (NCC, -1..1). */
data class Shift(val dx: Float, val dy: Float, val score: Float) {
    val magnitude: Float get() = hypot(dx, dy)

    companion object {
        val ZERO = Shift(0f, 0f, 1f)
    }
}

/**
 * Estimates the translation between two frames of the same scene by maximizing the zero-mean
 * normalized cross correlation, coarse to fine over an image pyramid, with a sub-pixel parabola
 * fit at the end.
 *
 * The frames need not show the same LED pattern: a frame lighting a subset of the LEDs still
 * correlates best with the all-on reference at the true offset, and the (unchanging) background
 * helps as well.
 */
object Registration {
    /**
     * Returns the shift (dx, dy) such that `moving(x + dx, y + dy) ≈ reference(x, y)`, i.e.
     * `moving.shifted(dx, dy)` is aligned with [reference]. Searches up to [maxShift] pixels.
     */
    fun estimate(reference: GrayImage, moving: GrayImage, maxShift: Int): Shift {
        require(reference.width == moving.width && reference.height == moving.height)
        // pyramid: level 0 = lightly blurred full resolution
        val levels = ArrayList<Pair<GrayImage, GrayImage>>()
        var r = reference.blurred(1f)
        var m = moving.blurred(1f)
        levels += r to m
        while (levels.size < 4 && r.width >= 80 && r.height >= 80 && (maxShift shr levels.size) >= 2) {
            r = r.downscaled(2).blurred(0.7f)
            m = m.downscaled(2).blurred(0.7f)
            levels += r to m
        }
        val top = levels.size - 1
        var bx = 0
        var by = 0
        var radius = max(1, (maxShift shr top) + 1)
        for (level in top downTo 0) {
            val (ref, mov) = levels[level]
            var best = -2f
            var nbx = bx
            var nby = by
            for (dy in by - radius..by + radius) for (dx in bx - radius..bx + radius) {
                val s = ncc(ref, mov, dx, dy)
                if (s > best) {
                    best = s
                    nbx = dx
                    nby = dy
                }
            }
            bx = nbx
            by = nby
            if (level > 0) {
                bx *= 2
                by *= 2
                radius = 2
            }
        }
        val (ref, mov) = levels[0]
        val c = ncc(ref, mov, bx, by)
        val fx = parabola(ncc(ref, mov, bx - 1, by), c, ncc(ref, mov, bx + 1, by))
        val fy = parabola(ncc(ref, mov, bx, by - 1), c, ncc(ref, mov, bx, by + 1))
        return Shift(bx + fx, by + fy, c)
    }

    private fun parabola(l: Float, c: Float, r: Float): Float {
        val d = l - 2 * c + r
        if (d >= 0f) return 0f
        return (0.5f * (l - r) / d).coerceIn(-0.5f, 0.5f)
    }

    /** Zero-mean NCC of reference(x, y) and moving(x + dx, y + dy) over their overlap. */
    fun ncc(ref: GrayImage, mov: GrayImage, dx: Int, dy: Int): Float {
        val w = ref.width
        val h = ref.height
        val x0 = max(0, -dx)
        val x1 = minOf(w, w - dx)
        val y0 = max(0, -dy)
        val y1 = minOf(h, h - dy)
        if (x1 - x0 < 8 || y1 - y0 < 8) return -1f
        var sa = 0.0
        var sb = 0.0
        var saa = 0.0
        var sbb = 0.0
        var sab = 0.0
        val rd = ref.data
        val md = mov.data
        for (y in y0 until y1) {
            val ra = y * w
            val mb = (y + dy) * w + dx
            for (x in x0 until x1) {
                val a = rd[ra + x].toDouble()
                val b = md[mb + x].toDouble()
                sa += a
                sb += b
                saa += a * a
                sbb += b * b
                sab += a * b
            }
        }
        val n = ((x1 - x0) * (y1 - y0)).toDouble()
        val cov = sab - sa * sb / n
        val va = saa - sa * sa / n
        val vb = sbb - sb * sb / n
        if (va <= 1e-9 || vb <= 1e-9) return 0f
        return (cov / sqrt(va * vb)).toFloat()
    }
}

/**
 * Live "is the camera steady" meter for the framing step: registers each frame against the
 * previous one at low resolution and smooths the motion.
 */
class StabilityMeter(private val maxShift: Int = 12) {
    private var previous: GrayImage? = null
    /** Smoothed motion in pixels of the (full working resolution) frame per frame. */
    var motion: Float = 0f
        private set

    fun feed(frame: GrayImage): Float {
        val small = frame.downscaled(max(1, frame.width / 160))
        val factor = frame.width.toFloat() / small.width
        val prev = previous
        previous = small
        if (prev == null || prev.width != small.width || prev.height != small.height) return motion
        val s = Registration.estimate(prev, small, max(2, (maxShift / factor).toInt()))
        val m = if (s.score < 0.2f) maxShift.toFloat() else s.magnitude * factor
        motion = if (motion == 0f) m else motion * 0.6f + m * 0.4f
        return motion
    }

    fun reset() {
        previous = null
        motion = 0f
    }

    companion object {
        /** Thresholds in pixels per frame at the working resolution. */
        const val STEADY = 0.8f
        const val SHAKY = 3f
        fun level(motion: Float): Stability = when {
            motion < STEADY -> Stability.STEADY
            motion < SHAKY -> Stability.SLIGHT
            else -> Stability.MOVING
        }
    }
}

enum class Stability { STEADY, SLIGHT, MOVING }

