package de.soerface.raumlicht.effects

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.sqrt

/*
 * Effects in 3D space: they use the LEDs' normalized 3D positions (EffectSpace.x/y/z: right, up
 * along gravity, towards the front; the longest side of the room's bounding box spans 0..1) and,
 * for rain and fire, real sizes (EffectSpace.metresPerUnit). Like the 2D effects they allocate
 * nothing per frame.
 *
 * On the 2D map (EffectSpace.is3D false: the room has no 3D map or its view is 2D) they run on the
 * map seen as a wall in front of you: up is up on the map (y = 1 - v), sizes from the LED spacing.
 * Fire burns from the lowest LEDs of the map upwards, Rain falls down the map in columns side by
 * side, Spin turns its beam in the plane of the map around the 2D origin.
 */

/** Height of LED [i] in 0..1 between the lowest and the highest LED. */
internal fun EffectSpace.height01(i: Int): Float {
    val range = maxY - minY
    return if (range > 1e-6f) (y[i] - minY) / range else 0.5f
}

/** Metres per effect unit, or a guess (a 2 m room) if unknown. */
internal fun EffectSpace.metres(): Float = if (metresPerUnit.isNaN() || metresPerUnit <= 0f) 2f else metresPerUnit

/**
 * A lighthouse: a vertical half-plane turning around the vertical axis through the 3D origin,
 * with a fading afterglow behind the beam. [Direction3D.DOWN] turns clockwise seen from above,
 * anything else counter-clockwise. Colours follow the height.
 *
 * On the 2D map the beam is a ray in the plane of the map turning around the 2D origin
 * ([EffectParams.originX], [EffectParams.originY]); [Direction3D.DOWN] turns clockwise as seen on
 * the map.
 */
class SpinEffect : Effect {
    override fun beatMode(params: EffectParams) = BeatMode.STEP

    override fun cycleSeconds(space: EffectSpace, params: EffectParams): Double = PERIOD

    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val is3D = space.is3D
        // the plane the beam turns in: right and front in the room, or right and down on the map
        // (atan2 of either turns clockwise, seen from above or on the screen)
        val ox = if (is3D) params.origin3X else params.originX
        val oz = if (is3D) params.origin3Z else params.originY
        val sign = if (params.direction3D == Direction3D.DOWN) 1f else -1f
        val theta = beamAngle(t, params.direction3D)
        val hw = beamHalfWidth(params.size)
        val turn = (t / PERIOD * 0.15).toFloat()
        for (i in 0 until space.size) {
            val dx = (if (is3D) space.x[i] else space.u[i]) - ox
            val dz = (if (is3D) space.z[i] else space.v[i]) - oz
            val phi = atan2(dz, dx)
            // how far the beam has passed this LED, in the direction of travel: 0 = on the beam
            val behind = wrapAngle(theta - phi) * sign
            val beam = bump(behind / hw)
            val glow = if (behind > 0f) (1f - behind / AFTERGLOW).coerceAtLeast(0f).let { 0.4f * it * it } else 0f
            // LEDs right on the axis have no direction: keep them dim
            val radial = sqrt(dx * dx + dz * dz)
            val onAxis = (radial / 0.03f).coerceAtMost(1f)
            val level = maxOf(beam, glow) * (0.3f + 0.7f * onAxis)
            // colours along the height (in the room, or up the map)
            out[i] = scaleColor(params.paletteAt(space.height01(i) * 0.5f + turn), level)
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
 * setting, in metres) has its own random drops. On the 2D map the columns stand side by side
 * across the map and the drops fall down it.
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
                    bestColor = params.paletteAt(0.15f + 0.5f * rand(seed * 17 + 3))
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
 * height in metres) decides how far up it burns. On the 2D map: the fire seen from the side, its
 * height up the map from the lowest LED on it.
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
            out[i] = scaleColor(params.paletteAt(0.08f + heat * 0.66f), sqrt(heat))
        }
    }

    companion object {
        /** Metres per effect-time second the flicker moves up. */
        const val RISE_SPEED_M = 0.7f

        /** How high the flames reach, metres: 0.25 .. 2 m. */
        fun flameMetres(size: Float): Float = 0.25f + 1.75f * size.coerceIn(0f, 1f)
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
