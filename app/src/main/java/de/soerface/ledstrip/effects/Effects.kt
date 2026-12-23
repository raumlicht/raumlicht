package de.soerface.ledstrip.effects

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * An LED effect: renders one colour per LED from its position in [EffectSpace] (and its index,
 * for the classic effects) at effect time [t] seconds. Effect time already includes the speed
 * (see [EffectParams.speedFactor]), so effects use it directly.
 *
 * Implementations must not allocate per frame; they may keep state (like ripples) and are used
 * from one thread.
 */
interface Effect {
    /** Writes `0xRRGGBB` per LED into [out] (size = [EffectSpace.size]). */
    fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray)

    /** The user tapped at (u, v) in effect space at effect time [t]. */
    fun tap(u: Float, v: Float, t: Double) {}

    /** The user tapped an LED at (x, y, z) in 3D effect space at effect time [t]. */
    fun tap3(x: Float, y: Float, z: Float, t: Double) {}
}

/** Unit vector of [angleDeg] in effect space (y down, so 90° points up). */
internal fun dirX(angleDeg: Float): Float = cos(angleDeg * PI / 180.0).toFloat()
internal fun dirY(angleDeg: Float): Float = -sin(angleDeg * PI / 180.0).toFloat()

/** Soft bump: 1 at d = 0, 0 at |d| >= 1, cosine-shaped. */
internal fun bump(d: Float): Float {
    val a = abs(d)
    return if (a >= 1f) 0f else 0.5f + 0.5f * cos(PI * a).toFloat()
}

internal fun frac(x: Double): Double = x - floor(x)

/**
 * Position of LED [i] along the effect's direction: on the 2D map along [EffectParams.angle], or,
 * if the direction was set in space and there is a 3D map, along the 3D direction (so the plane
 * perpendicular to it sweeps through the room).
 */
internal fun EffectSpace.along(i: Int, params: EffectParams, dx: Float, dy: Float): Float =
    if (is3D && params.inSpace) x[i] * params.dir3X + y[i] * params.dir3Y + z[i] * params.dir3Z
    else u[i] * dx + v[i] * dy

/** A soft band of light moving across space along the direction (on the map, or through the room with a 3D direction). */
class SweepEffect : Effect {
    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val dx = dirX(params.angle)
        val dy = dirY(params.angle)
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (i in 0 until space.size) {
            val p = space.along(i, params, dx, dy)
            if (p < lo) lo = p
            if (p > hi) hi = p
        }
        val w = bandWidth(params.size)
        val pos = bandCenter(t, lo, hi, w)
        for (i in 0 until space.size) {
            val p = space.along(i, params, dx, dy)
            out[i] = scaleColor(params.color, bump((p - pos) / w))
        }
    }

    companion object {
        /** Effect-time seconds for one pass across the strip. */
        const val PERIOD = 2.5

        /** Half width of the band in effect units. */
        fun bandWidth(size: Float): Float = 0.04f + 0.36f * size.coerceIn(0f, 1f)

        /** Where the band's centre is along the axis: from just before [lo] to just after [hi], then again. */
        fun bandCenter(t: Double, lo: Float, hi: Float, w: Float): Float =
            lo - w + frac(t / PERIOD).toFloat() * (hi - lo + 2f * w)
    }
}

/**
 * Rings expanding from the origin, every [autoPeriod] seconds, plus rings fired by taps from where
 * they were tapped. Overlapping rings add up.
 */
class RippleEffect(private val autoPeriod: Double = 2.2) : Effect {
    private val tapU = FloatArray(MAX_TAPS)
    private val tapV = FloatArray(MAX_TAPS)
    private val tapT = DoubleArray(MAX_TAPS) { Double.NaN }
    private var nextTap = 0
    private var r = FloatArray(0)
    private var g = FloatArray(0)
    private var b = FloatArray(0)

    override fun tap(u: Float, v: Float, t: Double) {
        tapU[nextTap] = u
        tapV[nextTap] = v
        tapT[nextTap] = t
        nextTap = (nextTap + 1) % MAX_TAPS
    }

    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val n = space.size
        if (r.size != n) {
            r = FloatArray(n); g = FloatArray(n); b = FloatArray(n)
        } else {
            r.fill(0f); g.fill(0f); b.fill(0f)
        }
        val w = ringWidth(params.size)
        if (autoPeriod > 0 && autoPeriod.isFinite()) {
            val life = lifetime(space, params.originX, params.originY, w)
            val first = floor((t - life) / autoPeriod).toLong().coerceAtLeast(0)
            val last = floor(t / autoPeriod).toLong()
            for (k in first..last) {
                ring(space, params.originX, params.originY, t - k * autoPeriod, w, params.palette.sample(k * 0.17f))
            }
        }
        for (s in 0 until MAX_TAPS) {
            val t0 = tapT[s]
            if (t0.isNaN() || t < t0) continue
            val age = t - t0
            if (age > lifetime(space, tapU[s], tapV[s], w)) {
                tapT[s] = Double.NaN
                continue
            }
            ring(space, tapU[s], tapV[s], age, w, params.palette.sample(0.5f + s * 0.29f))
        }
        for (i in 0 until n) {
            out[i] = (ch(r[i]) shl 16) or (ch(g[i]) shl 8) or ch(b[i])
        }
    }

    private fun lifetime(space: EffectSpace, ox: Float, oy: Float, w: Float): Double =
        (space.maxDistanceFrom(ox, oy) + w) / RING_SPEED.toDouble()

    private fun ring(space: EffectSpace, ox: Float, oy: Float, age: Double, w: Float, color: Int) {
        val radius = radius(age)
        val reach = space.maxDistanceFrom(ox, oy) + w
        val amp = (1f - radius / reach).coerceIn(0f, 1f).let { 0.25f + 0.75f * it }
        val cr = ((color shr 16) and 0xFF) * amp
        val cg = ((color shr 8) and 0xFF) * amp
        val cb = (color and 0xFF) * amp
        for (i in 0 until space.size) {
            val dx = space.u[i] - ox
            val dy = space.v[i] - oy
            val k = bump((sqrt(dx * dx + dy * dy) - radius) / w)
            if (k > 0f) {
                r[i] += cr * k; g[i] += cg * k; b[i] += cb * k
            }
        }
    }

    private fun ch(v: Float) = (v + 0.5f).toInt().coerceIn(0, 255)

    companion object {
        const val MAX_TAPS = 8

        /** Effect units per effect-time second. */
        const val RING_SPEED = 0.4f

        fun radius(age: Double): Float = (age * RING_SPEED).toFloat().coerceAtLeast(0f)

        fun ringWidth(size: Float): Float = 0.03f + 0.17f * size.coerceIn(0f, 1f)
    }
}

/** Hue (or palette position) follows the projection onto the direction axis (2D or 3D, like Sweep) and scrolls over time. */
class RainbowEffect : Effect {
    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val dx = dirX(params.angle)
        val dy = dirY(params.angle)
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (i in 0 until space.size) {
            val p = space.along(i, params, dx, dy)
            if (p < lo) lo = p
            if (p > hi) hi = p
        }
        val range = hi - lo
        val repeats = repeats(params.size)
        val shift = frac(-t * SCROLL).toFloat()
        for (i in 0 until space.size) {
            val p = space.along(i, params, dx, dy)
            val pn = if (range > 1e-6f) (p - lo) / range else 0f
            out[i] = params.palette.sample(pn * repeats + shift)
        }
    }

    companion object {
        /** Palette cycles per effect-time second (the colours move along the direction). */
        const val SCROLL = 0.25

        /** How many times the palette fits along the strip: 0.5 .. 3. */
        fun repeats(size: Float): Float = 0.5f + 2.5f * size.coerceIn(0f, 1f)
    }
}

/** A disc of light that breathes out from the origin and back, coloured by distance. */
class PulseEffect : Effect {
    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val ox = params.originX
        val oy = params.originY
        val reach = space.maxDistanceFrom(ox, oy).coerceAtLeast(0.05f)
        val s = (0.5 - 0.5 * cos(2 * PI * t / PERIOD)).toFloat()
        val radius = reach * (0.08f + 0.97f * s)
        val edge = reach * (0.06f + 0.5f * params.size.coerceIn(0f, 1f))
        val level = 0.3f + 0.7f * s
        val drift = (t * 0.03).toFloat()
        for (i in 0 until space.size) {
            val dx = space.u[i] - ox
            val dy = space.v[i] - oy
            val d = sqrt(dx * dx + dy * dy)
            val k = 1f - smoothstep(radius - edge, radius + edge, d)
            out[i] = scaleColor(params.palette.sample(d / reach * 0.6f - drift), k * level)
        }
    }

    companion object {
        /** Effect-time seconds for one breath. */
        const val PERIOD = 4.0
    }
}

/** Smooth 2D value noise flowing over the strip's shape, mapped to a palette. */
class PlasmaEffect : Effect {
    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val k = 1.2f + 5f * (1f - params.size.coerceIn(0f, 1f))
        val tf = t.toFloat()
        val drift = (t * 0.02).toFloat()
        for (i in 0 until space.size) {
            val x = space.u[i] * k
            val y = space.v[i] * k
            val a = noise(x + 0.35f * tf, y + 0.15f * tf)
            val b = noise(2f * x - 0.25f * tf + 17.3f, 2f * y + 0.3f * tf + 4.1f)
            val f = 0.65f * a + 0.35f * b
            val c = ((f - 0.2f) / 0.6f).coerceIn(0f, 1f)
            out[i] = params.palette.sample(c * 0.85f + drift)
        }
    }

    companion object {
        /** Value noise in 0..1, smooth (quintic interpolation of hashed lattice values). */
        fun noise(x: Float, y: Float): Float {
            val xf = floor(x)
            val yf = floor(y)
            val ix = xf.toInt()
            val iy = yf.toInt()
            val fx = fade(x - xf)
            val fy = fade(y - yf)
            val a = lerp(hash(ix, iy), hash(ix + 1, iy), fx)
            val b = lerp(hash(ix, iy + 1), hash(ix + 1, iy + 1), fx)
            return lerp(a, b, fy)
        }

        private fun fade(t: Float) = t * t * t * (t * (t * 6f - 15f) + 10f)
        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

        private fun hash(x: Int, y: Int): Float {
            var h = x * 374761393 + y * 668265263
            h = (h xor (h ushr 13)) * 1274126177
            h = h xor (h ushr 16)
            return (h and 0xFFFFFF) / 16777215f
        }
    }
}

/** Classic chase along the wiring order: a head with a fading tail, ignoring positions. */
class ChaseEffect : Effect {
    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val n = space.size
        if (n == 0) return
        val head = (frac(t * LEDS_PER_SECOND / n) * n).toFloat()
        val tail = 2f + params.size.coerceIn(0f, 1f) * (n / 2f - 2f).coerceAtLeast(0f)
        for (i in 0 until n) {
            var k = head - i
            if (k < 0f) k += n
            val v = if (k < tail) (1f - k / tail).let { it * it } else 0f
            out[i] = scaleColor(params.color, v)
        }
    }

    companion object {
        const val LEDS_PER_SECOND = 30.0
    }
}

internal fun smoothstep(e0: Float, e1: Float, x: Float): Float {
    if (e1 <= e0) return if (x < e0) 0f else 1f
    val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
