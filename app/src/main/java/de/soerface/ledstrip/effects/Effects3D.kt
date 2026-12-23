package de.soerface.ledstrip.effects

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.sqrt

/*
 * Effects in 3D space: they use the LEDs' normalized 3D positions (EffectSpace.x/y/z: right, up
 * along gravity, towards the front; the longest side of the room's bounding box spans 0..1) and,
 * for rain and fire, real sizes (EffectSpace.metresPerUnit). Like the 2D effects they allocate
 * nothing per frame.
 */

/** Height of LED [i] in 0..1 between the lowest and the highest LED. */
internal fun EffectSpace.height01(i: Int): Float {
    val range = maxY - minY
    return if (range > 1e-6f) (y[i] - minY) / range else 0.5f
}

/** Metres per effect unit, or a guess (a 2 m room) if unknown. */
internal fun EffectSpace.metres(): Float = if (metresPerUnit.isNaN() || metresPerUnit <= 0f) 2f else metresPerUnit

/** Horizontal bands of light moving up along gravity (or down), one palette colour per band. */
class RiseEffect : Effect {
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
class SphereEffect(private val autoPeriod: Double = 2.0) : Effect {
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

/**
 * A lighthouse: a vertical half-plane turning around the vertical axis through the 3D origin,
 * with a fading afterglow behind the beam. [Direction3D.DOWN] turns clockwise seen from above,
 * anything else counter-clockwise. Colours follow the height.
 */
class SpinEffect : Effect {
    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val ox = params.origin3X
        val oz = params.origin3Z
        val sign = if (params.direction3D == Direction3D.DOWN) 1f else -1f
        val theta = beamAngle(t, params.direction3D)
        val hw = beamHalfWidth(params.size)
        val turn = (t / PERIOD * 0.15).toFloat()
        for (i in 0 until space.size) {
            val dx = space.x[i] - ox
            val dz = space.z[i] - oz
            val phi = atan2(dz, dx)
            // how far the beam has passed this LED, in the direction of travel: 0 = on the beam
            val behind = wrapAngle(theta - phi) * sign
            val beam = bump(behind / hw)
            val glow = if (behind > 0f) (1f - behind / AFTERGLOW).coerceAtLeast(0f).let { 0.4f * it * it } else 0f
            // LEDs right on the axis have no direction: keep them dim
            val radial = sqrt(dx * dx + dz * dz)
            val onAxis = (radial / 0.03f).coerceAtMost(1f)
            val level = maxOf(beam, glow) * (0.3f + 0.7f * onAxis)
            out[i] = scaleColor(params.palette.sample(space.height01(i) * 0.5f + turn), level)
        }
    }

    companion object {
        /** Effect-time seconds per turn. */
        const val PERIOD = 3.0

        /** Radians behind the beam over which the afterglow fades. */
        const val AFTERGLOW = 2.2f

        /**
         * Angle of the beam at [t], in the horizontal plane: atan2(front, right), so increasing
         * angles turn from right towards the front, i.e. clockwise seen from above.
         */
        fun beamAngle(t: Double, direction: Direction3D): Float {
            val a = (2 * PI * frac(t / PERIOD)).toFloat()
            return if (direction == Direction3D.DOWN) a else -a
        }

        fun beamHalfWidth(size: Float): Float = 0.15f + 1.1f * size.coerceIn(0f, 1f)

        /** [a] wrapped to -π..π. */
        fun wrapAngle(a: Float): Float {
            var x = a % (2f * PI.toFloat())
            if (x > PI.toFloat()) x -= 2f * PI.toFloat()
            if (x < -PI.toFloat()) x += 2f * PI.toFloat()
            return x
        }
    }
}

/**
 * Rain: drops fall through vertical columns of the room at a real speed ([FALL_SPEED_M]),
 * lighting the LEDs they pass with a short tail above. Each column (a square of the size
 * setting, in metres) has its own random drops.
 */
class RainEffect : Effect {
    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val m = space.metres()
        val cell = cellMetres(params.size) / m
        val speed = FALL_SPEED_M / m
        val top = space.maxY + 0.15f / m
        val bottom = space.minY - 0.05f / m
        val fall = (top - bottom) / speed
        val tail = TAIL_M / m
        val head = 0.02f / m
        for (i in 0 until space.size) {
            val cx = floor(space.x[i] / cell).toInt()
            val cz = floor(space.z[i] / cell).toInt()
            var best = 0f
            var bestColor = 0
            for (slot in 0 until DROPS_PER_COLUMN) {
                val seed = hash3(cx, cz, slot)
                val period = fall * (1.2f + 2.2f * rand(seed))
                val offset = rand(seed * 31 + 7) * period
                val age = ((t + offset) % period).toFloat()
                if (age > fall) continue
                val dropY = top - speed * age
                val d = space.y[i] - dropY
                val k = if (d >= 0f) 1f - d / tail else 1f + d / head
                if (k > best) {
                    best = k
                    bestColor = params.palette.sample(0.15f + 0.5f * rand(seed * 17 + 3))
                }
            }
            out[i] = if (best > 0f) scaleColor(bestColor, best * best) else 0
        }
    }

    companion object {
        /** Metres per effect-time second. */
        const val FALL_SPEED_M = 1.6f

        /** Length of a drop's tail, metres. */
        const val TAIL_M = 0.18f

        const val DROPS_PER_COLUMN = 3

        /** Size of a rain column, metres: 5 .. 25 cm. */
        fun cellMetres(size: Float): Float = 0.05f + 0.2f * size.coerceIn(0f, 1f)
    }
}

/**
 * Fire: flames rise from the lowest LEDs. 3D noise moving upwards at a real speed gives the
 * flicker; the heat falls off with the height above the lowest LED, so the size setting (flame
 * height in metres) decides how far up it burns.
 */
class FireEffect : Effect {
    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val m = space.metres()
        val flame = flameMetres(params.size) / m
        val k = m / 0.18f
        val rise = (t * RISE_SPEED_M / m).toFloat()
        val tf = t.toFloat()
        for (i in 0 until space.size) {
            val x = space.x[i] * k
            val y = (space.y[i] - rise) * k
            val z = space.z[i] * k
            val n = 0.6f * noise3(x, y, z + 0.4f * tf) + 0.4f * noise3(2.1f * x + 5.2f, 2.1f * y - 1.3f * tf, 2.1f * z + 9.7f)
            val h = (space.y[i] - space.minY) / flame
            val heat = (n * 1.7f - 0.25f - h * 1.2f).coerceIn(0f, 1f)
            out[i] = scaleColor(params.palette.sample(0.08f + heat * 0.66f), sqrt(heat))
        }
    }

    companion object {
        /** Metres per effect-time second the flicker moves up. */
        const val RISE_SPEED_M = 0.7f

        /** How high the flames reach, metres: 0.25 .. 2 m. */
        fun flameMetres(size: Float): Float = 0.25f + 1.75f * size.coerceIn(0f, 1f)
    }
}

/** Smooth 3D noise drifting through the room, mapped to a palette (Plasma in space). */
class Plasma3DEffect : Effect {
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
class WaveEffect : Effect {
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

/** Value noise in 0..1 in 3D, smooth (quintic interpolation of hashed lattice values). */
fun noise3(x: Float, y: Float, z: Float): Float {
    val xf = floor(x)
    val yf = floor(y)
    val zf = floor(z)
    val ix = xf.toInt()
    val iy = yf.toInt()
    val iz = zf.toInt()
    val fx = fade(x - xf)
    val fy = fade(y - yf)
    val fz = fade(z - zf)
    val a = lerp(lerp(lattice(ix, iy, iz), lattice(ix + 1, iy, iz), fx), lerp(lattice(ix, iy + 1, iz), lattice(ix + 1, iy + 1, iz), fx), fy)
    val b = lerp(lerp(lattice(ix, iy, iz + 1), lattice(ix + 1, iy, iz + 1), fx), lerp(lattice(ix, iy + 1, iz + 1), lattice(ix + 1, iy + 1, iz + 1), fx), fy)
    return lerp(a, b, fz)
}

private fun fade(t: Float) = t * t * t * (t * (t * 6f - 15f) + 10f)
private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
private fun lattice(x: Int, y: Int, z: Int): Float = rand(hash3(x, y, z))

/** An integer hash of a lattice point. */
internal fun hash3(x: Int, y: Int, z: Int): Int {
    var h = x * 374761393 + y * 668265263 + z * 1440662683
    h = (h xor (h ushr 13)) * 1274126177
    return h xor (h ushr 16)
}

/** 0..1 from a hash. */
internal fun rand(h: Int): Float {
    var x = h * -1640531535
    x = x xor (x ushr 15)
    return (x and 0xFFFFFF) / 16777215f
}
