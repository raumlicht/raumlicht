package de.soerface.raumlicht.effects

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

    /** A live trigger at effect time [t] (a beat of the music, see [MusicReaction.BEAT]): Ripple fires a ring from its origin, Sweep a band, Path its light. */
    fun trigger(t: Double) {}

    /** How it follows beats with these [params] (see [BeatMode]). */
    fun beatMode(params: EffectParams): BeatMode = BeatMode.NONE

    /**
     * True while beats drive it ([BeatMode.TRIGGER] with the music locked): then it leaves out
     * what it does on its own timer (Ripple's rings every 2.2 s, Sweep's bands one after the other).
     */
    fun setBeatDriven(on: Boolean) {}

    /** Effect-time seconds of one round (a ring, a pass, a turn), for locking it to the tempo; NaN if it has none. */
    fun cycleSeconds(space: EffectSpace, params: EffectParams): Double = Double.NaN

    /** Effect-time seconds after which its movement repeats, for exporting it as a loop; NaN if it never does. */
    fun loopSeconds(space: EffectSpace, params: EffectParams): Double = cycleSeconds(space, params)

    /** The live inputs of the frame about to be rendered (Spectrum reads its bands). */
    fun listen(inputs: ModInputs) {}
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
 * A direction set in space, on the 2D map: as seen from the front (up stays up, right right),
 * if it is not (almost) straight to the front or back; else the map's own angle.
 */
internal fun EffectParams.spaceOnMap(): Boolean = mapAngle == null && inSpace && kotlin.math.hypot(dir3X, dir3Y) >= MIN_FRONT_SHARE

/** Below this share of a direction in space across the front view, the 2D map uses [EffectParams.angle]. */
const val MIN_FRONT_SHARE = 0.2f

/**
 * The effect's direction on the 2D map (y down): the map's own one ([EffectParams.mapAngle]), else
 * the direction in space seen from the front ([spaceOnMap]), else the angle.
 */
fun EffectParams.mapDirX(): Float = if (spaceOnMap()) dir3X / kotlin.math.hypot(dir3X, dir3Y) else dirX(mapAngle ?: angle)
fun EffectParams.mapDirY(): Float = if (spaceOnMap()) -dir3Y / kotlin.math.hypot(dir3X, dir3Y) else dirY(mapAngle ?: angle)

private fun wrapDegrees(deg: Float): Float = ((deg % 360f) + 360f) % 360f

/** [mapDirX], [mapDirY] as an angle in degrees (0 = right, 90 = up). */
fun EffectParams.mapDegrees(): Float =
    if (spaceOnMap()) wrapDegrees(Math.toDegrees(kotlin.math.atan2(dir3Y.toDouble(), dir3X.toDouble())).toFloat()) else mapAngle ?: angle

/** The direction in the 3D view (room frame: right, up, front): the one set in space, else the angle on the front view. */
fun EffectParams.roomDirection(): FloatArray =
    if (inSpace) floatArrayOf(dir3X, dir3Y, dir3Z) else floatArrayOf(dirX(angle), -dirY(angle), 0f)

/** The 2D map's direction set to [deg]; the 3D view's stays. */
fun EffectParams.withMapAngle(deg: Float): EffectParams = copy(mapAngle = wrapDegrees(deg))

/** The 3D view's direction set to ([x], [y], [z]) (a unit vector, room frame); the 2D map's stays what it was. */
fun EffectParams.withRoomDirection(x: Float, y: Float, z: Float): EffectParams =
    copy(mapAngle = mapDegrees(), inSpace = true, dir3X = x, dir3Y = y, dir3Z = z)

/** Reset to [defaults] in one view ([in3D] or the 2D map): the other view's direction and centre stay. */
fun EffectParams.resetTo(defaults: EffectParams, in3D: Boolean): EffectParams =
    if (in3D) defaults.copy(mapAngle = mapDegrees(), originX = originX, originY = originY)
    else defaults.copy(
        mapAngle = defaults.mapDegrees(), angle = angle, inSpace = inSpace, dir3X = dir3X, dir3Y = dir3Y, dir3Z = dir3Z,
        origin3X = origin3X, origin3Y = origin3Y, origin3Z = origin3Z,
    )

/** The direction [along] uses besides one set in space: the 2D map's, or in 3D the angle on the front view. */
internal fun EffectSpace.flowX(params: EffectParams): Float = if (is3D) dirX(params.angle) else params.mapDirX()
internal fun EffectSpace.flowY(params: EffectParams): Float = if (is3D) dirY(params.angle) else params.mapDirY()

/**
 * Position of LED [i] along the effect's direction ([dx], [dy]: [flowX], [flowY], y down).
 * On the 2D map along it. In 3D ([EffectSpace.is3D]: the room's view is 3D) always
 * at the LEDs' 3D positions: along the direction set in space, or else along the angle on the
 * front view (x right, y up), so the plane perpendicular to it sweeps through the room.
 */
internal fun EffectSpace.along(i: Int, params: EffectParams, dx: Float, dy: Float): Float = when {
    !is3D -> u[i] * dx + v[i] * dy
    params.inSpace -> x[i] * params.dir3X + y[i] * params.dir3Y + z[i] * params.dir3Z
    else -> x[i] * dx - y[i] * dy
}

/** [along] of the middle of the space (0.5 on every axis). */
internal fun EffectSpace.alongMiddle(params: EffectParams, dx: Float, dy: Float): Float = when {
    !is3D -> 0.5f * (dx + dy)
    params.inSpace -> 0.5f * (params.dir3X + params.dir3Y + params.dir3Z)
    else -> 0.5f * (dx - dy)
}

/**
 * Sweep: bands of light moving along the direction (on the map, or through the room with a 3D
 * direction, see [along]).
 *
 * - [EffectParams.waves] <= 1: a single band crosses from just before the first LED to just after
 *   the last in [PERIOD], then the next starts; with a [EffectParams.trail] it leaves a glow
 *   behind (the old Rise, see [EffectMigration]).
 * - more: a wave train with wavelength 1 / waves effect units moving at [TRAIN_SPEED]; each crest
 *   is a band of the width (at most half the wavelength: then the crests merge into a smooth
 *   wave, the old Wave).
 *
 * Colours: one ([EffectParams.solid]) or the palette, per band (single) or along the train.
 */
class SweepEffect : Effect {
    /** Bands fired by beats (effect time of each), when beat-driven. */
    private val fired = DoubleArray(MAX_FIRED) { Double.NaN }
    private var nextFired = 0
    private var firedCount = 0L
    private var beatDriven = false

    override fun beatMode(params: EffectParams) = if (params.waves > 1f + 1e-4f) BeatMode.STEP else BeatMode.TRIGGER

    override fun setBeatDriven(on: Boolean) {
        beatDriven = on
    }

    override fun trigger(t: Double) {
        fired[nextFired] = t
        nextFired = (nextFired + 1) % MAX_FIRED
        firedCount++
    }

    override fun cycleSeconds(space: EffectSpace, params: EffectParams): Double =
        if (params.waves > 1f + 1e-4f) wavelength(params.waves) / TRAIN_SPEED else PERIOD

    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val dx = space.flowX(params)
        val dy = space.flowY(params)
        when {
            params.waves > 1f + 1e-4f -> train(t, space, params, dx, dy, out)
            beatDriven -> beats(t, space, params, dx, dy, out)
            else -> single(t, space, params, dx, dy, out)
        }
    }

    /** Single bands fired by beats: each crosses like the timed one (in [PERIOD]), several may be on their way. */
    private fun beats(t: Double, space: EffectSpace, params: EffectParams, dx: Float, dy: Float, out: IntArray) {
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (i in 0 until space.size) {
            val p = space.along(i, params, dx, dy)
            if (p < lo) lo = p
            if (p > hi) hi = p
        }
        val w = bandWidth(params.size)
        val trailLen = TRAIL_WIDTHS * w * params.trail.coerceIn(0f, 1f)
        out.fill(0)
        for (s in 0 until MAX_FIRED) {
            val t0 = fired[s]
            if (t0.isNaN() || t < t0) continue
            val age = (t - t0) / PERIOD
            val pos = lo - w + age.toFloat() * (hi - lo + 2f * w)
            if (pos - trailLen - w > hi) { fired[s] = Double.NaN; continue }
            // the band's number (oldest first) picks its colour
            val k = firedCount - Math.floorMod(nextFired - s, MAX_FIRED)
            val color = if (params.solid) params.color else params.paletteAt((k * BAND_HUE_STEP).toFloat())
            for (i in 0 until space.size) {
                val p = space.along(i, params, dx, dy)
                val lv = maxOf(bump((p - pos) / w), trail(p, pos, trailLen))
                if (lv > 0f) out[i] = maxColor(out[i], scaleColor(color, lv))
            }
        }
    }

    private fun single(t: Double, space: EffectSpace, params: EffectParams, dx: Float, dy: Float, out: IntArray) {
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (i in 0 until space.size) {
            val p = space.along(i, params, dx, dy)
            if (p < lo) lo = p
            if (p > hi) hi = p
        }
        val w = bandWidth(params.size)
        val pos = bandCenter(t, lo, hi, w)
        val trailLen = TRAIL_WIDTHS * w * params.trail.coerceIn(0f, 1f)
        val k = floor(t / PERIOD)
        val color = if (params.solid) params.color else params.paletteAt((k * BAND_HUE_STEP).toFloat())
        val prev = if (params.solid) params.color else params.paletteAt(((k - 1) * BAND_HUE_STEP).toFloat())
        // where the previous band is now (beyond the end), for the rest of its trail
        val prevPos = pos + (hi - lo) + 2f * w
        for (i in 0 until space.size) {
            val p = space.along(i, params, dx, dy)
            val lv = maxOf(bump((p - pos) / w), trail(p, pos, trailLen))
            val prevLv = trail(p, prevPos, trailLen) * PREV_TRAIL
            out[i] = if (prevLv > lv) scaleColor(prev, prevLv) else scaleColor(color, lv)
        }
    }

    private fun train(t: Double, space: EffectSpace, params: EffectParams, dx: Float, dy: Float, out: IntArray) {
        val lambda = wavelength(params.waves)
        val w = trainWidth(params.size, lambda)
        // measured from the middle of the space, so the train does not depend on where the LEDs are
        val mid = space.alongMiddle(params, dx, dy)
        val shift = (t * TRAIN_SPEED).toFloat()
        for (i in 0 until space.size) {
            val p = space.along(i, params, dx, dy) - mid
            val phase = (p - shift) / lambda
            val d = phase - kotlin.math.round(phase)
            val lv = bump(d * lambda / w).let { it * it }
            out[i] = scaleColor(if (params.solid) params.color else params.paletteAt(phase * TRAIN_HUE_STEP), lv)
        }
    }

    companion object {
        /** Effect-time seconds for one pass of a single band across the strip. */
        const val PERIOD = 2.5

        /** Effect units per effect-time second of the wave train. */
        const val TRAIN_SPEED = 0.3

        /** Palette step from one band to the next (single band) / per wavelength (train). */
        const val BAND_HUE_STEP = 0.21
        const val TRAIN_HUE_STEP = 0.2f

        /** Trail length at [EffectParams.trail] = 1, in band widths, its brightness, and the previous band's share. */
        const val TRAIL_WIDTHS = 4f
        const val TRAIL_LEVEL = 0.35f
        const val PREV_TRAIL = 0.6f

        const val MAX_WAVES = 10f

        /** Beat-fired bands on their way at most. */
        const val MAX_FIRED = 8

        /** Half width of the band in effect units. */
        fun bandWidth(size: Float): Float = 0.04f + 0.36f * size.coerceIn(0f, 1f)

        /**
         * Half width of the train's crests: the band width, at most half the wavelength (then the
         * crests merge into a smooth wave); for long waves the slider's end still reaches that.
         */
        fun trainWidth(size: Float, lambda: Float): Float {
            val half = lambda / 2f
            val stretch = maxOf(1f, half / bandWidth(1f))
            return minOf(bandWidth(size) * stretch, half)
        }

        /** Wavelength of the train with [waves] waves, effect units. */
        fun wavelength(waves: Float): Float = 1f / waves.coerceIn(1f, MAX_WAVES)

        /** Where the band's centre is along the axis: from just before [lo] to just after [hi], then again. */
        fun bandCenter(t: Double, lo: Float, hi: Float, w: Float): Float =
            lo - w + frac(t / PERIOD).toFloat() * (hi - lo + 2f * w)

        /** The glow behind a band at [pos] (at smaller positions), [len] long; 0 without a trail. */
        fun trail(p: Float, pos: Float, len: Float): Float {
            if (len <= 0f) return 0f
            val d = pos - p
            if (d <= 0f) return 0f
            val k = 1f - d / len
            return if (k <= 0f) 0f else TRAIL_LEVEL * k * k
        }
    }
}

/**
 * Rings expanding from the origin every [autoPeriod] seconds, plus rings fired by taps from where
 * they were tapped; overlapping rings add up. With a 3D map ([EffectSpace.is3D]) they are
 * spherical shells around the 3D origin (and the LEDs tapped in 3D), else circles on the map.
 */
class RippleEffect(private val autoPeriod: Double = 2.2) : Effect {
    private val tapX = FloatArray(MAX_TAPS)
    private val tapY = FloatArray(MAX_TAPS)
    private val tapZ = FloatArray(MAX_TAPS)
    private val tapT = DoubleArray(MAX_TAPS) { Double.NaN }
    /** The tap was in 3D (tap3) or on the map (tap); only the kind matching the space is drawn. */
    private val tap3D = BooleanArray(MAX_TAPS)
    private var nextTap = 0
    /** Triggers (beats): rings from the origin. */
    private val trigT = DoubleArray(MAX_TAPS) { Double.NaN }
    private var nextTrig = 0
    private var r = FloatArray(0)
    private var g = FloatArray(0)
    private var b = FloatArray(0)

    override fun tap(u: Float, v: Float, t: Double) = add(u, v, 0f, t, false)

    override fun tap3(x: Float, y: Float, z: Float, t: Double) = add(x, y, z, t, true)

    override fun trigger(t: Double) {
        trigT[nextTrig] = t
        nextTrig = (nextTrig + 1) % MAX_TAPS
    }

    private var beatDriven = false

    override fun beatMode(params: EffectParams) = BeatMode.TRIGGER

    override fun setBeatDriven(on: Boolean) {
        beatDriven = on
    }

    override fun cycleSeconds(space: EffectSpace, params: EffectParams): Double = autoPeriod

    private fun add(x: Float, y: Float, z: Float, t: Double, in3D: Boolean) {
        tapX[nextTap] = x
        tapY[nextTap] = y
        tapZ[nextTap] = z
        tapT[nextTap] = t
        tap3D[nextTap] = in3D
        nextTap = (nextTap + 1) % MAX_TAPS
    }

    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val n = space.size
        if (r.size != n) {
            r = FloatArray(n); g = FloatArray(n); b = FloatArray(n)
        } else {
            r.fill(0f); g.fill(0f); b.fill(0f)
        }
        val is3D = space.is3D
        val ox = if (is3D) params.origin3X else params.originX
        val oy = if (is3D) params.origin3Y else params.originY
        val oz = if (is3D) params.origin3Z else 0f
        val w = ringWidth(params.size)
        val reach = reach(space, is3D, ox, oy, oz) + w
        val life = reach / RING_SPEED.toDouble()
        if (autoPeriod > 0 && autoPeriod.isFinite() && !beatDriven) {
            val first = floor((t - life) / autoPeriod).toLong().coerceAtLeast(0)
            val last = floor(t / autoPeriod).toLong()
            for (k in first..last) {
                ring(space, is3D, ox, oy, oz, t - k * autoPeriod, w, reach, params.paletteAt(k * 0.17f))
            }
        }
        for (s in 0 until MAX_TAPS) {
            val t0 = trigT[s]
            if (t0.isNaN() || t < t0) continue
            if (t - t0 > life) { trigT[s] = Double.NaN; continue }
            ring(space, is3D, ox, oy, oz, t - t0, w, reach, params.paletteAt(0.35f + s * 0.23f))
        }
        for (s in 0 until MAX_TAPS) {
            val t0 = tapT[s]
            if (t0.isNaN() || t < t0 || tap3D[s] != is3D) continue
            val tapReach = reach(space, is3D, tapX[s], tapY[s], tapZ[s]) + w
            val age = t - t0
            if (age > tapReach / RING_SPEED) {
                tapT[s] = Double.NaN
                continue
            }
            ring(space, is3D, tapX[s], tapY[s], tapZ[s], age, w, tapReach, params.paletteAt(0.5f + s * 0.29f))
        }
        for (i in 0 until n) {
            out[i] = (ch(r[i]) shl 16) or (ch(g[i]) shl 8) or ch(b[i])
        }
    }

    private fun reach(space: EffectSpace, is3D: Boolean, ox: Float, oy: Float, oz: Float): Float =
        if (is3D) space.maxDistance3From(ox, oy, oz) else space.maxDistanceFrom(ox, oy)

    private fun ring(space: EffectSpace, is3D: Boolean, ox: Float, oy: Float, oz: Float, age: Double, w: Float, reach: Float, color: Int) {
        val radius = radius(age)
        val amp = (1f - radius / reach).coerceIn(0f, 1f).let { 0.25f + 0.75f * it }
        val cr = ((color shr 16) and 0xFF) * amp
        val cg = ((color shr 8) and 0xFF) * amp
        val cb = (color and 0xFF) * amp
        for (i in 0 until space.size) {
            val d = if (is3D) {
                val dx = space.x[i] - ox
                val dy = space.y[i] - oy
                val dz = space.z[i] - oz
                sqrt(dx * dx + dy * dy + dz * dz)
            } else {
                val dx = space.u[i] - ox
                val dy = space.v[i] - oy
                sqrt(dx * dx + dy * dy)
            }
            val k = bump((d - radius) / w)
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
    override fun beatMode(params: EffectParams) = BeatMode.STEP

    override fun cycleSeconds(space: EffectSpace, params: EffectParams): Double = 1.0 / SCROLL

    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val dx = space.flowX(params)
        val dy = space.flowY(params)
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
            out[i] = params.paletteAt(pn * repeats + shift)
        }
    }

    companion object {
        /** Palette cycles per effect-time second (the colours move along the direction). */
        const val SCROLL = 0.25

        /** How many times the palette fits along the strip: 0.5 .. 3. */
        fun repeats(size: Float): Float = 0.5f + 2.5f * size.coerceIn(0f, 1f)
    }
}

/** A disc of light (a ball with a 3D map) that breathes out from the origin and back, coloured by distance. */
class PulseEffect : Effect {
    override fun cycleSeconds(space: EffectSpace, params: EffectParams): Double = PERIOD

    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val is3D = space.is3D
        val ox = if (is3D) params.origin3X else params.originX
        val oy = if (is3D) params.origin3Y else params.originY
        val oz = params.origin3Z
        val reach = (if (is3D) space.maxDistance3From(ox, oy, oz) else space.maxDistanceFrom(ox, oy)).coerceAtLeast(0.05f)
        val s = (0.5 - 0.5 * cos(2 * PI * t / PERIOD)).toFloat()
        val radius = reach * (0.08f + 0.97f * s)
        val edge = reach * (0.06f + 0.5f * params.size.coerceIn(0f, 1f))
        val level = 0.3f + 0.7f * s
        val drift = (t * 0.03).toFloat()
        for (i in 0 until space.size) {
            val d = if (is3D) {
                val dx = space.x[i] - ox
                val dy = space.y[i] - oy
                val dz = space.z[i] - oz
                sqrt(dx * dx + dy * dy + dz * dz)
            } else {
                val dx = space.u[i] - ox
                val dy = space.v[i] - oy
                sqrt(dx * dx + dy * dy)
            }
            val k = 1f - smoothstep(radius - edge, radius + edge, d)
            out[i] = scaleColor(params.paletteAt(d / reach * 0.6f - drift), k * level)
        }
    }

    companion object {
        /** Effect-time seconds for one breath. */
        const val PERIOD = 4.0
    }
}

/** Smooth value noise flowing over the strip's shape (2D), or through the room with a 3D map, mapped to a palette. */
class PlasmaEffect : Effect {
    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        if (space.is3D) return render3D(t, space, params, out)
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
            out[i] = params.paletteAt(c * 0.85f + drift)
        }
    }

    /** 3D noise drifting through the room (the former Nebula). */
    private fun render3D(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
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
            out[i] = params.paletteAt(c * 0.85f + drift)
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
    override fun beatMode(params: EffectParams) = BeatMode.STEP

    override fun cycleSeconds(space: EffectSpace, params: EffectParams): Double = space.size / LEDS_PER_SECOND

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

/** The brighter of two colours per channel. */
internal fun maxColor(a: Int, b: Int): Int =
    maxOf(a and 0xFF0000, b and 0xFF0000) or maxOf(a and 0xFF00, b and 0xFF00) or maxOf(a and 0xFF, b and 0xFF)

internal fun smoothstep(e0: Float, e1: Float, x: Float): Float {
    if (e1 <= e0) return if (x < e0) 0f else 1f
    val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
