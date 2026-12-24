package de.soerface.raumlicht.rooms

import kotlinx.serialization.Serializable
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** An LED by its identity: device and index on that device (stable across recalibrations and reordering). */
@Serializable
data class LedRef(val deviceId: String, val led: Int)

/**
 * A position stored relative to LEDs near it, so it survives a recalibration: the LEDs (by
 * identity) and where each was relative to the point ([offsets]: per LED its [dims] coordinates
 * minus the point's, in the effect space it was made in).
 *
 * After a new calibration [Anchors.resolve] fits the similarity transform (rotation, uniform
 * scale, shift) that takes the old offsets to the LEDs' new positions, weighted towards the
 * nearest LEDs, and puts the point where it maps to. So the point stays put when the strips did
 * (whatever the new map's frame, noise or scale), and moves along when the strips near it moved.
 */
@Serializable
data class Anchor(
    val dims: Int,
    val leds: List<LedRef>,
    val offsets: List<Float>,
)

/** LED positions of the open view in one effect space (2D: [xs], [ys]; 3D: also [zs]) and their identities. */
class AnchorFrame(
    val xs: FloatArray,
    val ys: FloatArray,
    val zs: FloatArray?,
    val addressing: RoomAddressing,
) {
    val dims: Int get() = if (zs == null) 2 else 3
    val size: Int get() = xs.size

    fun ref(i: Int): LedRef? {
        val d = addressing.deviceOf(i)
        if (d < 0) return null
        return LedRef(addressing.segments[d].deviceId, i - addressing.offset(d))
    }

    fun indexOf(r: LedRef): Int {
        val d = addressing.indexOf(r.deviceId)
        if (d < 0 || r.led < 0 || r.led >= addressing.count(d)) return -1
        return addressing.offset(d) + r.led
    }
}

/** A fitted transform from an anchor's old offsets to the new LED positions. */
class AnchorFit(
    /** The point's new position (dims coordinates). */
    val point: FloatArray,
    /** Rotation in the plane (2D fits only), radians counter-clockwise in the space's (x, y). */
    val angle: Float,
    val scale: Float,
    /** How many of the anchor's LEDs were found. */
    val found: Int,
)

object Anchors {
    /** Nearest LEDs taken in any case. */
    const val NEAREST = 4

    /**
     * An anchor for point [p] (2 or 3 coordinates like [frame]): its [NEAREST] nearest LEDs plus
     * the nearest one in each direction (±x, ±y, ±z), so the LEDs span the space around it.
     */
    fun create(frame: AnchorFrame, p: FloatArray): Anchor? {
        val n = frame.size
        if (n == 0) return null
        val dims = frame.dims
        val d2 = FloatArray(n) { i -> dist2(frame, i, p) }
        val chosen = LinkedHashSet<Int>()
        (0 until n).sortedBy { d2[it] }.take(NEAREST).forEach { chosen += it }
        for (axis in 0 until dims) for (sign in intArrayOf(1, -1)) {
            var best = -1
            var bestD = Float.MAX_VALUE
            for (i in 0 until n) {
                val o = coord(frame, i, axis) - p[axis]
                // in the cone around this direction: its main component
                if (o * sign <= 0f) continue
                var main = true
                for (k in 0 until dims) if (k != axis && kotlin.math.abs(coord(frame, i, k) - p[k]) > kotlin.math.abs(o)) main = false
                if (main && d2[i] < bestD) { bestD = d2[i]; best = i }
            }
            if (best >= 0) chosen += best
        }
        val refs = ArrayList<LedRef>()
        val offsets = ArrayList<Float>()
        for (i in chosen) {
            val r = frame.ref(i) ?: continue
            refs += r
            for (k in 0 until dims) offsets += coord(frame, i, k) - p[k]
        }
        if (refs.isEmpty()) return null
        return Anchor(dims, refs, offsets)
    }

    /** Where [anchor]'s point is in [frame] now, or null if none of its LEDs is there (or the dimensions differ). */
    fun resolve(anchor: Anchor, frame: AnchorFrame): AnchorFit? {
        val dims = anchor.dims
        if (dims != frame.dims || anchor.offsets.size != anchor.leds.size * dims) return null
        val old = ArrayList<FloatArray>()
        val new = ArrayList<FloatArray>()
        for ((k, r) in anchor.leds.withIndex()) {
            val i = frame.indexOf(r)
            if (i < 0) continue
            old += FloatArray(dims) { anchor.offsets[k * dims + it] }
            new += FloatArray(dims) { coord(frame, i, it) }
        }
        if (old.isEmpty()) return null
        // weights: the nearest LEDs count most (distance to the point at save time)
        val dists = old.map { o -> sqrt(o.sumOf { (it * it).toDouble() }).toFloat() }
        val eps = (dists.sorted()[dists.size / 2] * 0.5f).coerceAtLeast(1e-4f)
        val w = FloatArray(old.size) { 1f / ((dists[it] + eps) * (dists[it] + eps)) }
        val sw = w.sum()
        val mo = FloatArray(dims)
        val mn = FloatArray(dims)
        for (j in old.indices) for (k in 0 until dims) {
            mo[k] += w[j] * old[j][k] / sw
            mn[k] += w[j] * new[j][k] / sw
        }
        var spread = 0.0
        for (j in old.indices) for (k in 0 until dims) spread += w[j] * (old[j][k] - mo[k]).let { it * it }
        if (old.size < 2 || spread < 1e-12) {
            // one LED (or all in one place): just follow it
            return AnchorFit(FloatArray(dims) { mn[it] - mo[it] }, 0f, 1f, old.size)
        }
        // cross-covariance of old and new around their means
        val h = DoubleArray(9)
        for (j in old.indices) for (a in 0 until dims) for (b in 0 until dims) {
            h[a * 3 + b] += w[j] * (old[j][a] - mo[a]).toDouble() * (new[j][b] - mn[b]).toDouble()
        }
        // a small pull towards no rotation, for LEDs that hardly span a direction (a straight piece)
        val lambda = PRIOR * spread
        val rot: DoubleArray
        var angle = 0f
        if (dims == 2) {
            angle = atan2(h[1] - h[3], h[0] + h[4] + lambda).toFloat()
            val c = cos(angle.toDouble())
            val s = sin(angle.toDouble())
            rot = doubleArrayOf(c, -s, 0.0, s, c, 0.0, 0.0, 0.0, 1.0)
        } else {
            for (k in 0..2) h[k * 3 + k] += lambda
            rot = hornRotation(h)
        }
        // scale: how much bigger the new spread is, along the rotated old offsets
        var num = 0.0
        for (j in old.indices) {
            val ro = rotate(rot, old[j], mo, dims)
            for (k in 0 until dims) num += w[j] * ro[k] * (new[j][k] - mn[k])
        }
        val scale = (num / spread).toFloat().coerceIn(MIN_SCALE, MAX_SCALE)
        // the point was at 0 in the old offsets: new = mn + s R (0 - mo)
        val neg = FloatArray(dims) { -mo[it] }
        val r0 = rotate(rot, neg, FloatArray(dims), dims)
        return AnchorFit(FloatArray(dims) { mn[it] + scale * r0[it].toFloat() }, angle, scale, old.size)
    }

    /** Relative strength of the pull towards no rotation. */
    private const val PRIOR = 0.05
    private const val MIN_SCALE = 0.25f
    private const val MAX_SCALE = 4f

    private fun rotate(r: DoubleArray, v: FloatArray, mean: FloatArray, dims: Int): DoubleArray {
        val out = DoubleArray(dims)
        for (a in 0 until dims) {
            var s = 0.0
            for (b in 0 until dims) s += r[a * 3 + b] * (v[b] - mean[b])
            out[a] = s
        }
        return out
    }

    /**
     * The rotation R maximizing sum w (R a)·b for the cross-covariance [h] = sum w a bᵀ (Horn's
     * quaternion method): the dominant eigenvector of the symmetric 4×4 matrix, by power
     * iteration starting at "no rotation".
     */
    private fun hornRotation(h: DoubleArray): DoubleArray {
        val sxx = h[0]; val sxy = h[1]; val sxz = h[2]
        val syx = h[3]; val syy = h[4]; val syz = h[5]
        val szx = h[6]; val szy = h[7]; val szz = h[8]
        val n = doubleArrayOf(
            sxx + syy + szz, syz - szy, szx - sxz, sxy - syx,
            syz - szy, sxx - syy - szz, sxy + syx, szx + sxz,
            szx - sxz, sxy + syx, -sxx + syy - szz, syz + szy,
            sxy - syx, szx + sxz, syz + szy, -sxx - syy + szz,
        )
        // shift so that all eigenvalues are positive: the largest is then the dominant one
        var norm = 0.0
        for (v in n) norm += v * v
        val shift = sqrt(norm)
        for (k in 0..3) n[k * 4 + k] += shift
        var q = doubleArrayOf(1.0, 0.0, 0.0, 0.0)
        repeat(200) {
            val next = DoubleArray(4)
            for (a in 0..3) for (b in 0..3) next[a] += n[a * 4 + b] * q[b]
            val l = sqrt(next.sumOf { it * it })
            if (l < 1e-300) return@repeat
            for (a in 0..3) next[a] /= l
            q = next
        }
        val (w, x, y, z) = q.toList()
        return doubleArrayOf(
            w * w + x * x - y * y - z * z, 2 * (x * y - w * z), 2 * (x * z + w * y),
            2 * (x * y + w * z), w * w - x * x + y * y - z * z, 2 * (y * z - w * x),
            2 * (x * z - w * y), 2 * (y * z + w * x), w * w - x * x - y * y + z * z,
        )
    }

    private fun coord(f: AnchorFrame, i: Int, k: Int): Float = when (k) {
        0 -> f.xs[i]
        1 -> f.ys[i]
        else -> f.zs!![i]
    }

    private fun dist2(f: AnchorFrame, i: Int, p: FloatArray): Float {
        var s = 0f
        for (k in 0 until f.dims) s += (coord(f, i, k) - p[k]).let { it * it }
        return s
    }
}
