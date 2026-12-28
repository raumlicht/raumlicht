package de.soerface.raumlicht.effects

import kotlinx.serialization.Serializable
import kotlin.math.pow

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
 * snaps to (room index), or [FREE_2D] for a free point at ([us], [vs]) in 2D effect space, or
 * [FREE_3D] for a free point in space at ([xs], [ys], [zs]) (metres, room frame); its colour
 * (`0xRRGGBB`), speed (m/s) and width (m: how far from the path LEDs light).
 */
class PathSpec(
    val leds: IntArray,
    val us: FloatArray,
    val vs: FloatArray,
    val colors: IntArray,
    val speeds: FloatArray,
    val closed: Boolean,
    val xs: FloatArray = FloatArray(leds.size),
    val ys: FloatArray = FloatArray(leds.size),
    val zs: FloatArray = FloatArray(leds.size),
    val widths: FloatArray = FloatArray(leds.size) { 0.08f },
) {
    init {
        val n = leds.size
        require(us.size == n && vs.size == n && colors.size == n && speeds.size == n && xs.size == n && ys.size == n && zs.size == n && widths.size == n)
    }

    val size: Int get() = leds.size

    /** True if every point sits on an LED. */
    val snapped: Boolean get() = leds.all { it >= 0 }

    companion object {
        /** [leds] value of a free point on the 2D map. */
        const val FREE_2D = -1
        /** [leds] value of a free point in space. */
        const val FREE_3D = -2
    }
}

/**
 * A [PathSpec] laid out in an [EffectSpace]: the curve (in 3D through the LEDs' room positions if
 * the space is 3D and every point is on an LED, else in 2D), its timing, and per LED the nearest
 * point of the curve ([ledArc], arc length) with its distance ([ledDist]), colour ([ledColor]:
 * the keyframe colours mixed in OKLab at that point) and width ([ledWidth]). Free points in space
 * count for the 3D curve; free 2D points make it a 2D one. Built once per path change; rendering a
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
    /** Per LED: the keyframe width (curve units) at its place on the path. */
    val ledWidth: FloatArray,
    private val knotLab: FloatArray,
    private val knotWidth: FloatArray,
) {
    /** Width (curve units) at arc length [s]: the neighbouring points' widths, linear in arc length. */
    fun widthAt(s: Float): Float {
        val k = curve.segmentAt(s)
        val f = curve.fractionIn(k, s)
        val a = knotWidth[k % curve.pointCount]
        return a + (knotWidth[(k + 1) % curve.pointCount] - a) * f
    }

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
            // usable: LEDs of this view; free points in space only with a 3D map
            var keep = (0 until spec.size).filter { k ->
                val i = spec.leds[k]
                i < space.size && (i != PathSpec.FREE_3D || space.is3D)
            }
            val in3D = space.is3D && keep.none { spec.leds[it] == PathSpec.FREE_2D }
            // on the 2D map, free points in space have no place
            if (!in3D) keep = keep.filter { spec.leds[it] != PathSpec.FREE_3D }
            if (keep.size < 2) return null
            val dims = if (in3D) 3 else 2
            val pts = FloatArray(keep.size * dims)
            val e = FloatArray(3)
            for ((j, k) in keep.withIndex()) {
                val i = spec.leds[k]
                if (in3D) {
                    if (i >= 0) {
                        e[0] = space.x[i]; e[1] = space.y[i]; e[2] = space.z[i]
                    } else space.toEffect3(spec.xs[k], spec.ys[k], spec.zs[k], e)
                    pts[j * 3] = e[0]; pts[j * 3 + 1] = e[1]; pts[j * 3 + 2] = e[2]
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
            val knotWidth = FloatArray(keep.size) { spec.widths[keep[it]] / mpu }
            val arc = FloatArray(space.size)
            val dist = FloatArray(space.size)
            val r = FloatArray(2)
            for (i in 0 until space.size) {
                if (in3D) curve.nearest(space.x[i], space.y[i], space.z[i], r) else curve.nearest(space.u[i], space.v[i], 0f, r)
                arc[i] = r[0]
                dist[i] = r[1]
            }
            val colors = IntArray(space.size)
            val widths = FloatArray(space.size)
            val track = PathTrack(curve, timing, in3D, mpu, arc, dist, colors, widths, lab, knotWidth)
            for (i in 0 until space.size) {
                colors[i] = track.colorAt(arc[i])
                widths[i] = track.widthAt(arc[i])
            }
            return track
        }
    }
}

/** Metres per 2D effect unit, or a guess (2 m) if unknown. */
internal fun EffectSpace.metres2D(): Float = if (metresPerUnit2D.isNaN() || metresPerUnit2D <= 0f) 2f else metresPerUnit2D

/**
 * A light travelling along a user-drawn path ([spec]): a glowing head (size), a fading tail behind
 * it (tail), lighting the LEDs near the path (each point's width, interpolated, times the Width
 * slider). The light moves through space along the curve: LEDs light by their distance to it, and
 * time runs on while it is far from any LED (a path out to a free point and back). Its colour at each LED is the keyframe
 * colour at the LED's place on the path, so the head shows the colour of where it is and the tail
 * keeps the colours it passed. The speed follows the keyframes' speeds; the effect's Speed slider
 * multiplies it (effect time). Without a path it is dark.
 */
class PathEffect : Effect {
    /** The path. Changing it keeps the run going (a tap restarts it), so editing a point's colour does not jump. */
    var spec: PathSpec? = null
        set(value) {
            field = value
            track = null
            builtFor = null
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

    /** A beat runs the path again from its start, like a tap. */
    override fun trigger(t: Double) {
        start = t
    }

    override fun beatMode(params: EffectParams) = BeatMode.TRIGGER

    override fun cycleSeconds(space: EffectSpace, params: EffectParams): Double {
        val tr = track(space) ?: return Double.NaN
        return if (params.pathMode == PathMode.PING_PONG) 2 * tr.timing.total else tr.timing.total
    }

    /** Seconds the light runs on past the end of an open path until its tail is out. */
    private fun drainSeconds(tr: PathTrack, params: EffectParams): Double =
        if (tr.curve.closed && params.pathMode == PathMode.LOOP) 0.0
        else ((tailM(params.tail) / tr.metresPerUnit + headRadiusM(params.size) / tr.metresPerUnit) / tr.timing.endSpeed).toDouble()

    /** With the pause at the end of an open path, which [cycleSeconds] leaves out. */
    override fun loopSeconds(space: EffectSpace, params: EffectParams): Double {
        val tr = track(space) ?: return Double.NaN
        return if (params.pathMode == PathMode.PING_PONG) 2 * tr.timing.total else tr.timing.total + drainSeconds(tr, params)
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
        val widthScale = widthScale(params.width)
        val length = tr.curve.length
        val total = tr.timing.total
        val closed = tr.curve.closed
        // past the end of an open path, the light runs on at the end speed until its tail is out
        val drain = drainSeconds(tr, params)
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
            val width = tr.ledWidth[i] * widthScale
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

        /** The Width slider (0..1) scales every point's width: 0.25x .. 4x, 1x in the middle. */
        fun widthScale(width: Float): Float = 4f.pow(2f * width.coerceIn(0f, 1f) - 1f)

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
