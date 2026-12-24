package de.soerface.raumlicht.effects

import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * A smooth curve through control points (2D or 3D): a centripetal Catmull-Rom spline (a cubic
 * spline through the points, no loops or cusps at uneven spacing), sampled densely so that arc
 * length, positions and nearest points are cheap. Open curves get a mirrored point at each end;
 * closed ones join the last point to the first. Plain Kotlin.
 */
class PathCurve private constructor(
    /** 2 or 3 coordinates per point. */
    val dims: Int,
    val closed: Boolean,
    /** Number of control points. */
    val pointCount: Int,
    /** Samples per curve segment (between two control points). */
    val perSegment: Int,
    /** Sample positions, [dims] per sample. */
    val pos: FloatArray,
    /** Arc length from the start to each sample. */
    val arc: FloatArray,
) {
    /** Number of segments: one per pair of consecutive control points (plus last-to-first if closed). */
    val segments: Int = if (closed) pointCount else pointCount - 1

    val samples: Int get() = arc.size

    val length: Float get() = arc[arc.size - 1]

    /** Arc length at control point [k] (0..[segments]; [segments] is the end, = the first point again if closed). */
    fun knotArc(k: Int): Float = arc[k * perSegment]

    /** The sample interval containing arc length [s] (clamped): `arc[i] <= s <= arc[i + 1]`. */
    fun sampleAt(s: Float): Int {
        var lo = 0
        var hi = arc.size - 2
        if (hi <= 0) return 0
        if (s <= arc[0]) return 0
        if (s >= arc[hi]) return hi
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (arc[mid] <= s) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** The segment (control point k to k + 1) containing arc length [s]. */
    fun segmentAt(s: Float): Int = (sampleAt(s) / perSegment).coerceIn(0, segments - 1)

    /** Fraction 0..1 of arc length [s] within its segment [k]. */
    fun fractionIn(k: Int, s: Float): Float {
        val a = knotArc(k)
        val b = knotArc(k + 1)
        return if (b - a > 1e-9f) ((s - a) / (b - a)).coerceIn(0f, 1f) else 0f
    }

    /** Position at arc length [s] (clamped to the curve) into [out] ([dims] values). */
    fun pointAt(s: Float, out: FloatArray) {
        val i = sampleAt(s)
        val a = arc[i]
        val b = arc[i + 1]
        val f = if (b - a > 1e-9f) ((s - a) / (b - a)).coerceIn(0f, 1f) else 0f
        for (d in 0 until dims) out[d] = pos[i * dims + d] + (pos[(i + 1) * dims + d] - pos[i * dims + d]) * f
    }

    /**
     * The point of the curve nearest to ([x], [y], [z]; z ignored in 2D): its arc length into
     * `result[0]` and its distance into `result[1]`. Exact on the sampled polyline.
     */
    fun nearest(x: Float, y: Float, z: Float, result: FloatArray) {
        var bestD2 = Float.MAX_VALUE
        var bestS = 0f
        for (i in 0 until samples - 1) {
            val o = i * dims
            val ax = pos[o]
            val ay = pos[o + 1]
            val az = if (dims == 3) pos[o + 2] else 0f
            val ex = pos[o + dims] - ax
            val ey = pos[o + dims + 1] - ay
            val ez = if (dims == 3) pos[o + dims + 2] - az else 0f
            val len2 = ex * ex + ey * ey + ez * ez
            var f = if (len2 > 1e-18f) ((x - ax) * ex + (y - ay) * ey + (if (dims == 3) (z - az) * ez else 0f)) / len2 else 0f
            if (f < 0f) f = 0f else if (f > 1f) f = 1f
            val dx = ax + ex * f - x
            val dy = ay + ey * f - y
            val dz = if (dims == 3) az + ez * f - z else 0f
            val d2 = dx * dx + dy * dy + dz * dz
            if (d2 < bestD2) {
                bestD2 = d2
                bestS = arc[i] + (arc[i + 1] - arc[i]) * f
            }
        }
        result[0] = bestS
        result[1] = sqrt(bestD2)
    }

    companion object {
        const val PER_SEGMENT = 48

        /** Catmull-Rom parameter: 0.5 = centripetal. */
        private const val ALPHA = 0.5f

        /**
         * The curve through [points] ([dims] coordinates per point); null with fewer than two.
         * A closed curve needs three points, else it is built open.
         */
        fun build(points: FloatArray, dims: Int, closed: Boolean, perSegment: Int = PER_SEGMENT): PathCurve? {
            require(dims == 2 || dims == 3)
            val n = points.size / dims
            if (n < 2) return null
            val loop = closed && n >= 3
            val segments = if (loop) n else n - 1
            val count = segments * perSegment + 1
            val pos = FloatArray(count * dims)
            fun p(k: Int, d: Int): Float {
                if (loop) return points[((k % n + n) % n) * dims + d]
                return when {
                    k < 0 -> 2 * points[d] - points[dims + d]
                    k >= n -> 2 * points[(n - 1) * dims + d] - points[(n - 2) * dims + d]
                    else -> points[k * dims + d]
                }
            }
            fun dist(a: Int, b: Int): Float {
                var s = 0f
                for (d in 0 until dims) {
                    val e = p(b, d) - p(a, d)
                    s += e * e
                }
                return sqrt(s)
            }
            for (k in 0 until segments) {
                // knots of P(k-1) .. P(k+2), at least a tiny step so equal points do not divide by 0
                val t0 = 0f
                val t1 = t0 + dist(k - 1, k).pow(ALPHA).coerceAtLeast(1e-4f)
                val t2 = t1 + dist(k, k + 1).pow(ALPHA).coerceAtLeast(1e-4f)
                val t3 = t2 + dist(k + 1, k + 2).pow(ALPHA).coerceAtLeast(1e-4f)
                val last = if (k == segments - 1) perSegment else perSegment - 1
                for (j in 0..last) {
                    val t = t1 + (t2 - t1) * j / perSegment
                    val o = (k * perSegment + j) * dims
                    for (d in 0 until dims) {
                        val p0 = p(k - 1, d)
                        val p1 = p(k, d)
                        val p2 = p(k + 1, d)
                        val p3 = p(k + 2, d)
                        // Barry-Goldman pyramid
                        val a1 = (t1 - t) / (t1 - t0) * p0 + (t - t0) / (t1 - t0) * p1
                        val a2 = (t2 - t) / (t2 - t1) * p1 + (t - t1) / (t2 - t1) * p2
                        val a3 = (t3 - t) / (t3 - t2) * p2 + (t - t2) / (t3 - t2) * p3
                        val b1 = (t2 - t) / (t2 - t0) * a1 + (t - t0) / (t2 - t0) * a2
                        val b2 = (t3 - t) / (t3 - t1) * a2 + (t - t1) / (t3 - t1) * a3
                        pos[o + d] = (t2 - t) / (t2 - t1) * b1 + (t - t1) / (t2 - t1) * b2
                    }
                }
            }
            // exact knots (no rounding drift at the control points)
            for (k in 0..segments) for (d in 0 until dims) pos[k * perSegment * dims + d] = p(k, d)
            val arc = FloatArray(count)
            for (i in 1 until count) {
                var s = 0f
                for (d in 0 until dims) {
                    val e = pos[i * dims + d] - pos[(i - 1) * dims + d]
                    s += e * e
                }
                arc[i] = arc[i - 1] + sqrt(s)
            }
            return PathCurve(dims, loop, n, perSegment, pos, arc)
        }
    }
}

/**
 * How fast a light travels along a [PathCurve]: a speed per control point ([speeds], curve units
 * per second, > 0), linear in arc length between them (closed: the last segment goes back to the
 * first point's speed). The travel time is integrated exactly from that profile:
 * dt = ds / v(s), and for v linear in s over a stretch of length L from v0 to v1,
 * t = L · ln(v1 / v0) / (v1 - v0).
 */
class PathTiming(val curve: PathCurve, speeds: FloatArray) {
    private val v = FloatArray(curve.samples)
    private val time = DoubleArray(curve.samples)

    init {
        require(speeds.size == curve.pointCount)
        for (i in 0 until curve.samples) {
            val k = (i / curve.perSegment).coerceAtMost(curve.segments - 1)
            val a = speeds[k % curve.pointCount].coerceAtLeast(MIN_SPEED)
            val b = speeds[(k + 1) % curve.pointCount].coerceAtLeast(MIN_SPEED)
            v[i] = a + (b - a) * curve.fractionIn(k, curve.arc[i])
        }
        for (i in 1 until curve.samples) time[i] = time[i - 1] + stretchTime((curve.arc[i] - curve.arc[i - 1]).toDouble(), v[i - 1].toDouble(), v[i].toDouble())
    }

    /** Seconds from the start to the end of the curve. */
    val total: Double get() = time[time.size - 1]

    /** Speed at the start and the end (for the light to run out past the end). */
    val startSpeed: Float get() = v[0]
    val endSpeed: Float get() = v[v.size - 1]

    /** Speed (curve units per second) at arc length [s]. */
    fun speedAt(s: Float): Float {
        val i = curve.sampleAt(s)
        val a = curve.arc[i]
        val b = curve.arc[i + 1]
        val f = if (b - a > 1e-9f) ((s - a) / (b - a)).coerceIn(0f, 1f) else 0f
        return v[i] + (v[i + 1] - v[i]) * f
    }

    /** Seconds from the start to arc length [s]. */
    fun timeAt(s: Float): Double {
        val i = curve.sampleAt(s)
        val ds = (s - curve.arc[i]).coerceAtLeast(0f).toDouble()
        return time[i] + stretchTime(ds, v[i].toDouble(), speedAt(s).toDouble())
    }

    /** Arc length reached after [t] seconds (clamped to the curve). */
    fun arcAt(t: Double): Float {
        if (t <= 0.0) return 0f
        if (t >= total) return curve.length
        var lo = 0
        var hi = time.size - 2
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (time[mid] <= t) lo = mid else hi = mid - 1
        }
        val tau = t - time[lo]
        val l = (curve.arc[lo + 1] - curve.arc[lo]).toDouble()
        val v0 = v[lo].toDouble()
        val v1 = v[lo + 1].toDouble()
        if (l <= 1e-12) return curve.arc[lo]
        // v(s) = v0 + k s  =>  s(τ) = v0 (e^{kτ} - 1) / k
        val k = (v1 - v0) / l
        val s = if (abs(k) < 1e-9) v0 * tau else v0 * (exp(k * tau) - 1) / k
        return (curve.arc[lo] + s.coerceIn(0.0, l)).toFloat()
    }

    companion object {
        /** Slowest speed (curve units per second), so the time stays finite. */
        const val MIN_SPEED = 1e-4f

        /** Time to cover [length] while the speed changes linearly from [v0] to [v1]. */
        fun stretchTime(length: Double, v0: Double, v1: Double): Double {
            if (length <= 0.0) return 0.0
            return if (abs(v1 - v0) < 1e-9 * v0) length / v0 else length * ln(v1 / v0) / (v1 - v0)
        }
    }
}

/**
 * OKLab (Björn Ottosson): a perceptual colour space where a straight mix between two colours
 * keeps its lightness and hue even, without the dark or grey middle of a mix in sRGB.
 */
object OkLab {
    private fun toLinear(c: Int): Float {
        val x = c / 255f
        return if (x <= 0.04045f) x / 12.92f else ((x + 0.055f) / 1.055f).pow(2.4f)
    }

    private fun toSrgb(x: Float): Int {
        val c = if (x <= 0.0031308f) 12.92f * x else 1.055f * x.coerceAtLeast(0f).pow(1f / 2.4f) - 0.055f
        return (c * 255f + 0.5f).toInt().coerceIn(0, 255)
    }

    /** `0xRRGGBB` to L, a, b in [out] (at [offset]). */
    fun fromRgb(rgb: Int, out: FloatArray, offset: Int = 0) {
        val r = toLinear((rgb shr 16) and 0xFF)
        val g = toLinear((rgb shr 8) and 0xFF)
        val b = toLinear(rgb and 0xFF)
        val l = cbrt(0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b)
        val m = cbrt(0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b)
        val s = cbrt(0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b)
        out[offset] = 0.2104542553f * l + 0.7936177850f * m - 0.0040720468f * s
        out[offset + 1] = 1.9779984951f * l - 2.4285922050f * m + 0.4505937099f * s
        out[offset + 2] = 0.0259040371f * l + 0.7827717662f * m - 0.8086757660f * s
    }

    /** L, a, b to `0xRRGGBB` (clipped to sRGB). */
    fun toRgb(lightness: Float, a: Float, b: Float): Int {
        val l1 = lightness + 0.3963377774f * a + 0.2158037573f * b
        val m1 = lightness - 0.1055613458f * a - 0.0638541728f * b
        val s1 = lightness - 0.0894841775f * a - 1.2914855480f * b
        val l = l1 * l1 * l1
        val m = m1 * m1 * m1
        val s = s1 * s1 * s1
        val r = 4.0767416621f * l - 3.3077115913f * m + 0.2309699292f * s
        val g = -1.2684380046f * l + 2.6097574011f * m - 0.3413193965f * s
        val bl = -0.0041960863f * l - 0.7034186147f * m + 1.7076147010f * s
        return (toSrgb(r) shl 16) or (toSrgb(g) shl 8) or toSrgb(bl)
    }

    /** Mix of two `0xRRGGBB` colours in OKLab, [t] = 0 gives [a], 1 gives [b]. */
    fun mix(a: Int, b: Int, t: Float): Int {
        val x = FloatArray(6)
        fromRgb(a, x, 0)
        fromRgb(b, x, 3)
        return toRgb(x[0] + (x[3] - x[0]) * t, x[1] + (x[4] - x[1]) * t, x[2] + (x[5] - x[2]) * t)
    }
}
