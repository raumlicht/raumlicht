package de.soerface.raumlicht.effects

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sqrt

/*
 * The effects as they were before Wave and Rise merged into Sweep, Sphere into Ripple and Nebula
 * into Plasma (build 0.1.82), verbatim: the migration tests compare against them.
 */

/** Horizontal bands of light moving up along gravity (or down), one palette colour per band. */
class LegacyRiseEffect : Effect {
    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val w = bandWidth(params.size)
        val phase = t / PERIOD
        val k = floor(phase)
        val pos = bandCenter(t, w)
        val down = params.direction3D == Direction3D.DOWN
        val color = params.palette.sample((k * 0.21).toFloat())
        val prev = params.palette.sample(((k - 1) * 0.21).toFloat())
        for (i in 0 until space.size) {
            val h = space.height01(i).let { if (down) 1f - it else it }
            out[i] = level(h, pos, w).let { lv ->
                // the previous band's glow fades out at the top while the next one starts
                val prevLevel = trail(h, pos + 1f + 2f * w, w) * 0.6f
                if (prevLevel > lv) scaleColor(prev, prevLevel) else scaleColor(color, lv)
            }
        }
    }

    companion object {
        /** Effect-time seconds for one band to cross the room. */
        const val PERIOD = 3.0

        /** Half width of the band, as a fraction of the room's height. */
        fun bandWidth(size: Float): Float = 0.05f + 0.3f * size.coerceIn(0f, 1f)

        /** Height (0..1) of the band's centre at [t]: from just below the lowest LED to just above the highest. */
        fun bandCenter(t: Double, w: Float): Float = -w + frac(t / PERIOD).toFloat() * (1f + 2f * w)

        /** Brightness at height [h] with the band at [pos]: the band plus a fading glow below it. */
        fun level(h: Float, pos: Float, w: Float): Float = maxOf(bump((h - pos) / w), trail(h, pos, w))

        /** The glow the band leaves behind (below it). */
        fun trail(h: Float, pos: Float, w: Float): Float {
            val d = pos - h
            if (d <= 0f) return 0f
            val k = 1f - d / (4f * w)
            return if (k <= 0f) 0f else 0.35f * k * k
        }
    }
}

/**
 * Shells of light expanding through space from the 3D origin (the room's centre by default),
 * every [autoPeriod] seconds, plus shells fired by taps on LEDs. Overlapping shells add up.
 */
class LegacySphereEffect(private val autoPeriod: Double = 2.0) : Effect {
    private val tapX = FloatArray(MAX_TAPS)
    private val tapY = FloatArray(MAX_TAPS)
    private val tapZ = FloatArray(MAX_TAPS)
    private val tapT = DoubleArray(MAX_TAPS) { Double.NaN }
    private var nextTap = 0
    private var r = FloatArray(0)
    private var g = FloatArray(0)
    private var b = FloatArray(0)

    override fun tap3(x: Float, y: Float, z: Float, t: Double) {
        tapX[nextTap] = x
        tapY[nextTap] = y
        tapZ[nextTap] = z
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
        val w = shellWidth(params.size)
        val ox = params.origin3X
        val oy = params.origin3Y
        val oz = params.origin3Z
        val reach = space.maxDistance3From(ox, oy, oz) + w
        val life = reach / SPEED.toDouble()
        val first = floor((t - life) / autoPeriod).toLong().coerceAtLeast(0)
        val last = floor(t / autoPeriod).toLong()
        for (k in first..last) shell(space, ox, oy, oz, t - k * autoPeriod, w, reach, params.palette.sample(k * 0.17f))
        for (s in 0 until MAX_TAPS) {
            val t0 = tapT[s]
            if (t0.isNaN() || t < t0) continue
            val tapReach = space.maxDistance3From(tapX[s], tapY[s], tapZ[s]) + w
            val age = t - t0
            if (age > tapReach / SPEED) {
                tapT[s] = Double.NaN
                continue
            }
            shell(space, tapX[s], tapY[s], tapZ[s], age, w, tapReach, params.palette.sample(0.5f + s * 0.29f))
        }
        for (i in 0 until n) out[i] = (ch(r[i]) shl 16) or (ch(g[i]) shl 8) or ch(b[i])
    }

    private fun shell(space: EffectSpace, ox: Float, oy: Float, oz: Float, age: Double, w: Float, reach: Float, color: Int) {
        val radius = radius(age)
        val amp = (1f - radius / reach).coerceIn(0f, 1f).let { 0.25f + 0.75f * it }
        val cr = ((color shr 16) and 0xFF) * amp
        val cg = ((color shr 8) and 0xFF) * amp
        val cb = (color and 0xFF) * amp
        for (i in 0 until space.size) {
            val dx = space.x[i] - ox
            val dy = space.y[i] - oy
            val dz = space.z[i] - oz
            val k = bump((sqrt(dx * dx + dy * dy + dz * dz) - radius) / w)
            if (k > 0f) {
                r[i] += cr * k; g[i] += cg * k; b[i] += cb * k
            }
        }
    }

    private fun ch(v: Float) = (v + 0.5f).toInt().coerceIn(0, 255)

    companion object {
        const val MAX_TAPS = 8

        /** Effect units per effect-time second. */
        const val SPEED = 0.35f

        /** Radius of a shell [age] seconds old. */
        fun radius(age: Double): Float = (age * SPEED).toFloat().coerceAtLeast(0f)

        /** Half width of a shell. */
        fun shellWidth(size: Float): Float = 0.03f + 0.15f * size.coerceIn(0f, 1f)
    }
}

/** Smooth 3D noise drifting through the room, mapped to a palette (Plasma in space). */
class LegacyPlasma3DEffect : Effect {
    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val k = 1.2f + 5f * (1f - params.size.coerceIn(0f, 1f))
        val tf = t.toFloat()
        val drift = (t * 0.02).toFloat()
        for (i in 0 until space.size) {
            val x = space.x[i] * k
            val y = space.y[i] * k
            val z = space.z[i] * k
            val a = noise3(x + 0.3f * tf, y + 0.12f * tf, z - 0.2f * tf)
            val b = noise3(2f * x - 0.22f * tf + 17.3f, 2f * y + 0.27f * tf + 4.1f, 2f * z + 0.1f * tf + 8.8f)
            val f = 0.65f * a + 0.35f * b
            val c = ((f - 0.2f) / 0.6f).coerceIn(0f, 1f)
            out[i] = params.palette.sample(c * 0.85f + drift)
        }
    }
}

/** A plane wave travelling through the room along [EffectParams.direction3D]: bright crests, dark troughs. */
class LegacyWaveEffect : Effect {
    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val d = params.direction3D
        val lambda = wavelength(params.size)
        val shift = (t * SPEED).toFloat()
        for (i in 0 until space.size) {
            val p = (space.x[i] - 0.5f) * d.dx + (space.y[i] - 0.5f) * d.dy + (space.z[i] - 0.5f) * d.dz
            val phase = (p - shift) / lambda
            val c = 0.5f + 0.5f * kotlin.math.cos(2f * PI.toFloat() * phase)
            out[i] = scaleColor(params.palette.sample(phase * 0.2f), c * c)
        }
    }

    companion object {
        /** Effect units per effect-time second. */
        const val SPEED = 0.3

        fun wavelength(size: Float): Float = 0.12f + 0.8f * size.coerceIn(0f, 1f)
    }
}

