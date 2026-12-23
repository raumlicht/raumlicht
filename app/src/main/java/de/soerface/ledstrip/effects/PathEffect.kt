package de.soerface.ledstrip.effects

import kotlinx.serialization.Serializable

/** How the Path effect's light runs. */
@Serializable
enum class PathMode(val label: String) {
    /** Start to end, then again (a closed path just goes round). */
    LOOP("Loop"),
    /** Start to end and back. */
    PING_PONG("Ping-pong"),
    /** Once, start to end; a tap on the map runs it again. */
    ONCE("Once"),
}

/**
 * A path for the Path effect, resolved to the open view's LEDs: per control point the LED it
 * snaps to (room index), or -1 for a free point at ([us], [vs]) in 2D effect space, its colour
 * (`0xRRGGBB`) and speed (m/s).
 */
class PathSpec(
    val leds: IntArray,
    val us: FloatArray,
    val vs: FloatArray,
    val colors: IntArray,
    val speeds: FloatArray,
    val closed: Boolean,
) {
    init {
        require(us.size == leds.size && vs.size == leds.size && colors.size == leds.size && speeds.size == leds.size)
    }

    val size: Int get() = leds.size

    /** True if every point sits on an LED: the path can run in 3D. */
    val snapped: Boolean get() = leds.all { it >= 0 }
}

/**
 * A [PathSpec] laid out in an [EffectSpace]: the curve (in 3D through the LEDs' room positions if
 * the space is 3D and every point is on an LED, else in 2D), its timing, and per LED the nearest
 * point of the curve ([ledArc], arc length) with its distance ([ledDist]) and colour ([ledColor]:
 * the keyframe colours mixed in OKLab at that point). Built once per path change; rendering a
 * frame then allocates nothing.
 */
class PathTrack private constructor(
    val curve: PathCurve,
    val timing: PathTiming,
    val in3D: Boolean,
    /** Metres per curve unit. */
    val metresPerUnit: Float,
    val ledArc: FloatArray,
    val ledDist: FloatArray,
    val ledColor: IntArray,
    private val knotLab: FloatArray,
) {
    /** Keyframe colour at arc length [s]: the two neighbouring points' colours mixed in OKLab by arc length. */
    fun colorAt(s: Float): Int {
        val k = curve.segmentAt(s)
        val f = curve.fractionIn(k, s)
        val a = (k % curve.pointCount) * 3
        val b = ((k + 1) % curve.pointCount) * 3
        return OkLab.toRgb(
            knotLab[a] + (knotLab[b] - knotLab[a]) * f,
            knotLab[a + 1] + (knotLab[b + 1] - knotLab[a + 1]) * f,
            knotLab[a + 2] + (knotLab[b + 2] - knotLab[a + 2]) * f,
        )
    }

    companion object {
        /** The track of [spec] in [space], or null if it has fewer than two usable points. */
        fun build(spec: PathSpec, space: EffectSpace): PathTrack? {
            val keep = (0 until spec.size).filter { spec.leds[it] < space.size }
            if (keep.size < 2) return null
            val in3D = space.is3D && keep.all { spec.leds[it] >= 0 }
            val dims = if (in3D) 3 else 2
            val pts = FloatArray(keep.size * dims)
            for ((j, k) in keep.withIndex()) {
                val i = spec.leds[k]
                if (in3D) {
                    pts[j * 3] = space.x[i]; pts[j * 3 + 1] = space.y[i]; pts[j * 3 + 2] = space.z[i]
                } else if (i >= 0) {
                    pts[j * 2] = space.u[i]; pts[j * 2 + 1] = space.v[i]
                } else {
                    pts[j * 2] = spec.us[k]; pts[j * 2 + 1] = spec.vs[k]
                }
            }
            val curve = PathCurve.build(pts, dims, spec.closed) ?: return null
            // speeds in curve units: m/s over metres per unit (2D maps: from the LED spacing)
            val mpu = if (in3D) space.metres() else space.metres2D()
            val timing = PathTiming(curve, FloatArray(keep.size) { spec.speeds[keep[it]] / mpu })
            val lab = FloatArray(keep.size * 3)
            for ((j, k) in keep.withIndex()) OkLab.fromRgb(spec.colors[k], lab, j * 3)
            val arc = FloatArray(space.size)
            val dist = FloatArray(space.size)
            val r = FloatArray(2)
            for (i in 0 until space.size) {
                if (in3D) curve.nearest(space.x[i], space.y[i], space.z[i], r) else curve.nearest(space.u[i], space.v[i], 0f, r)
                arc[i] = r[0]
                dist[i] = r[1]
            }
            val colors = IntArray(space.size)
            val track = PathTrack(curve, timing, in3D, mpu, arc, dist, colors, lab)
            for (i in 0 until space.size) colors[i] = track.colorAt(arc[i])
            return track
        }
    }
}

/** Metres per 2D effect unit, or a guess (2 m) if unknown. */
internal fun EffectSpace.metres2D(): Float = if (metresPerUnit2D.isNaN() || metresPerUnit2D <= 0f) 2f else metresPerUnit2D

/**
 * A light travelling along a user-drawn path ([spec]): a glowing head (size), a fading tail behind
 * it (tail), lighting the LEDs near the path (width). Its colour at each LED is the keyframe
 * colour at the LED's place on the path, so the head shows the colour of where it is and the tail
 * keeps the colours it passed. The speed follows the keyframes' speeds; the effect's Speed slider
 * multiplies it (effect time). Without a path it is dark.
 */
class PathEffect : Effect {
    /** The path; setting it restarts the run. */
    var spec: PathSpec? = null
        set(value) {
            field = value
            track = null
            builtFor = null
            start = Double.NaN
        }

    private var track: PathTrack? = null
    private var builtFor: EffectSpace? = null
    private var start = Double.NaN

    /** The track for [space] (built on first use). */
    fun track(space: EffectSpace): PathTrack? {
        val s = spec ?: return null
        if (builtFor !== space) {
            track = PathTrack.build(s, space)
            builtFor = space
        }
        return track
    }

    /** A tap runs the path again from its start. */
    override fun tap(u: Float, v: Float, t: Double) {
        start = t
    }

    override fun tap3(x: Float, y: Float, z: Float, t: Double) {
        start = t
    }

    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val tr = track(space)
        if (tr == null) {
            out.fill(0)
            return
        }
        if (start.isNaN() || t < start) start = t
        val mpu = tr.metresPerUnit
        val headR = headRadiusM(params.size) / mpu
        val tail = tailM(params.tail) / mpu
        val width = widthM(params.width) / mpu
        val length = tr.curve.length
        val total = tr.timing.total
        val closed = tr.curve.closed
        // past the end of an open path, the light runs on at the end speed until its tail is out
        val drain = if (closed && params.pathMode == PathMode.LOOP) 0.0 else ((tail + headR) / tr.timing.endSpeed).toDouble()
        val tau = t - start
        var dir = 1f
        val head: Float = when (params.pathMode) {
            PathMode.LOOP -> if (closed) tr.timing.arcAt(tau % total) else {
                val p = tau % (total + drain)
                if (p <= total) tr.timing.arcAt(p) else length + tr.timing.endSpeed * (p - total).toFloat()
            }
            PathMode.PING_PONG -> {
                val p = tau % (2 * total)
                if (p <= total) tr.timing.arcAt(p) else {
                    dir = -1f
                    tr.timing.arcAt(2 * total - p)
                }
            }
            PathMode.ONCE -> if (tau <= total) tr.timing.arcAt(tau) else length + tr.timing.endSpeed * (tau - total).toFloat()
        }
        val wrap = closed && params.pathMode == PathMode.LOOP
        for (i in 0 until space.size) {
            val d = tr.ledDist[i]
            if (d >= width) {
                out[i] = 0
                continue
            }
            var behind = (head - tr.ledArc[i]) * dir
            if (wrap) {
                // on a loop, "behind" is measured backwards along the loop
                if (behind < -headR) behind += length
                if (behind >= length - headR) behind -= length
            }
            val level = level(behind, headR, tail)
            if (level <= 0f) {
                out[i] = 0
                continue
            }
            val q = d / width
            val side = (1f - q * q).let { it * it }
            out[i] = scaleColor(tr.ledColor[i], level * side)
        }
    }

    companion object {
        /** Head radius (m) for the size parameter: 3-30 cm. */
        fun headRadiusM(size: Float): Float = 0.03f + 0.27f * size.coerceIn(0f, 1f)

        /** Tail length (m) for the tail parameter: 5 cm - 2 m. */
        fun tailM(tail: Float): Float = 0.05f + 1.95f * tail.coerceIn(0f, 1f)

        /** How far from the path LEDs still light (m): 2-30 cm. */
        fun widthM(width: Float): Float = 0.02f + 0.28f * width.coerceIn(0f, 1f)

        /**
         * Brightness along the path at [behind] (arc length behind the head; negative = ahead):
         * the head's soft glow, and behind it a tail fading out quadratically over [tail].
         */
        fun level(behind: Float, headR: Float, tail: Float): Float {
            val head = bump(behind / headR)
            val t = if (behind > 0f && behind < tail) (1f - behind / tail).let { it * it } else 0f
            return if (head > t) head else t
        }
    }
}
