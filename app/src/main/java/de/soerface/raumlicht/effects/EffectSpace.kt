package de.soerface.raumlicht.effects

import de.soerface.raumlicht.map.MapGeometry
import de.soerface.raumlicht.map.MapGeometry3D
import kotlin.math.sqrt

/**
 * LED positions normalized for effects.
 *
 * **2D** ([u], [v]): the bounding box of the LEDs is scaled (keeping the aspect ratio) so that
 * its longer side spans 0..1 and centered on (0.5, 0.5). So effects span the actual strip,
 * whatever part of the camera image it covered. y points down, like the map.
 *
 * **3D** ([x], [y], [z]): with a 3D map, the LEDs in the room frame (x right as seen from the
 * front, y up along gravity, z towards the front), their bounding box scaled the same way: the
 * longest side spans 0..1, centred on (0.5, 0.5, 0.5). [metresPerUnit] gives real sizes (for
 * rain and fire). Without a 3D map ([is3D] false) the 3D positions are the 2D ones standing up
 * (x = u, y = 1 - v, z = 0.5): the map seen as a wall in front of you, so Rain and Fire run on it
 * as they are (Spin turns in the plane of the map). The same for a room with a 3D map whose view
 * is 2D: see [flat].
 *
 * The wiring order is kept only as the index (for the classic effects).
 */
class EffectSpace private constructor(
    private val xs: FloatArray,
    private val ys: FloatArray,
    room: MapGeometry3D?,
    /** Metres per 2D map unit, if known (from the LED spacing), else NaN. */
    metresPerMapUnit: Float,
) {
    /** A 2D-only space from LED positions in map coordinates. */
    constructor(xs: FloatArray, ys: FloatArray) : this(xs, ys, null, Float.NaN)

    init {
        require(xs.size == ys.size)
        require(room == null || room.size == xs.size)
    }

    val size: Int = xs.size

    /** Normalized x per LED; 0..1 along the longer side of the bounding box. */
    val u = FloatArray(size)

    /** Normalized y per LED (down). */
    val v = FloatArray(size)

    /** Center of the LEDs' bounding box, in map coordinates. */
    val centerX: Float
    val centerY: Float

    /** Map units per effect unit (the longer side of the bounding box; 1 if all LEDs coincide). */
    val scale: Float

    /** True if [x], [y], [z] come from a 3D map. */
    val is3D: Boolean = room != null

    /** Normalized 3D position per LED: right, up, front (see the class comment). */
    val x = FloatArray(size)
    val y = FloatArray(size)
    val z = FloatArray(size)

    /** Metres per 3D effect unit (NaN if unknown: a 2D map without spacing). */
    val metresPerUnit: Float

    /**
     * Metres per 2D effect unit ([u], [v]): without a 3D map the same as [metresPerUnit]; with
     * one, from its LED spacing and the median step between neighbouring LEDs on the 2D map
     * (NaN if unknown).
     */
    val metresPerUnit2D: Float

    /** The room frame's bounding box (metres) the 3D positions are normalized with; NaN without a 3D map. */
    private val roomMidX: Float = room?.roomMidX ?: Float.NaN
    private val roomMidY: Float = room?.roomMidY ?: Float.NaN
    private val roomMidZ: Float = room?.roomMidZ ?: Float.NaN
    private val roomExtent: Float = room?.roomExtent ?: Float.NaN

    /** A room-frame position in metres (like `MapGeometry3D.roomX`) in normalized 3D effect space, into [out]. */
    fun toEffect3(rx: Float, ry: Float, rz: Float, out: FloatArray) {
        out[0] = (rx - roomMidX) / roomExtent + 0.5f
        out[1] = (ry - roomMidY) / roomExtent + 0.5f
        out[2] = (rz - roomMidZ) / roomExtent + 0.5f
    }

    /** A normalized 3D effect-space position back to the room frame (metres), into [out]; the inverse of [toEffect3]. */
    fun toRoom3(x: Float, y: Float, z: Float, out: FloatArray) {
        out[0] = (x - 0.5f) * roomExtent + roomMidX
        out[1] = (y - 0.5f) * roomExtent + roomMidY
        out[2] = (z - 0.5f) * roomExtent + roomMidZ
    }

    /**
     * The same LEDs on the 2D map only: [is3D] false, the 3D positions are the 2D map standing up
     * (x = u, y = 1 - v, z = 0.5) and the metric size is the 2D one ([metresPerUnit2D]). What the
     * effects render with while the room's view is set to 2D, even if the room has a 3D map; this
     * space itself if it has no 3D map. Always the same object (effects may cache by identity).
     */
    val flat: EffectSpace by lazy {
        if (!is3D) this else EffectSpace(xs, ys, null, if (metresPerUnit2D.isNaN()) Float.NaN else metresPerUnit2D / scale)
    }

    /** What effects render with in the selected view: this space in 3D (if it has a 3D map), else [flat]. */
    fun forView(view3D: Boolean): EffectSpace = if (view3D && is3D) this else flat

    /** Lowest and highest LED, in normalized 3D units. */
    val minY: Float
    val maxY: Float

    init {
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (i in 0 until size) {
            l = minOf(l, xs[i]); r = maxOf(r, xs[i])
            t = minOf(t, ys[i]); b = maxOf(b, ys[i])
        }
        if (size == 0) { l = 0f; r = 0f; t = 0f; b = 0f }
        centerX = (l + r) / 2f
        centerY = (t + b) / 2f
        val s = maxOf(r - l, b - t)
        scale = if (s > 1e-6f) s else 1f
        for (i in 0 until size) {
            u[i] = toEffectX(xs[i])
            v[i] = toEffectY(ys[i])
        }

        if (room != null && size > 0) {
            val e = room.roomExtent
            for (i in 0 until size) {
                x[i] = (room.roomX[i] - room.roomMidX) / e + 0.5f
                y[i] = (room.roomY[i] - room.roomMidY) / e + 0.5f
                z[i] = (room.roomZ[i] - room.roomMidZ) / e + 0.5f
            }
            metresPerUnit = e
        } else {
            for (i in 0 until size) {
                x[i] = u[i]
                y[i] = 1f - v[i]
                z[i] = 0.5f
            }
            metresPerUnit = metresPerMapUnit * scale
        }
        metresPerUnit2D = if (room == null) metresPerUnit else {
            val steps = (0 until size - 1).map { kotlin.math.hypot(u[it + 1] - u[it], v[it + 1] - v[it]) }.filter { it > 1e-6f }.sorted()
            val step = steps.getOrNull(steps.size / 2)
            if (step == null) Float.NaN else room.spacingM / step
        }
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (i in 0 until size) {
            lo = minOf(lo, y[i]); hi = maxOf(hi, y[i])
        }
        minY = if (size == 0) 0.5f else lo
        maxY = if (size == 0) 0.5f else hi
    }

    fun toEffectX(mapX: Float): Float = (mapX - centerX) / scale + 0.5f
    fun toEffectY(mapY: Float): Float = (mapY - centerY) / scale + 0.5f
    fun toMapX(u: Float): Float = (u - 0.5f) * scale + centerX
    fun toMapY(v: Float): Float = (v - 0.5f) * scale + centerY

    /** Largest distance from (ox, oy) to any LED, in effect units. */
    fun maxDistanceFrom(ox: Float, oy: Float): Float {
        var m = 0f
        for (i in 0 until size) {
            val dx = u[i] - ox
            val dy = v[i] - oy
            val d = dx * dx + dy * dy
            if (d > m) m = d
        }
        return sqrt(m)
    }

    /** Largest 3D distance from (ox, oy, oz) to any LED, in effect units. */
    fun maxDistance3From(ox: Float, oy: Float, oz: Float): Float {
        var m = 0f
        for (i in 0 until size) {
            val dx = x[i] - ox
            val dy = y[i] - oy
            val dz = z[i] - oz
            val d = dx * dx + dy * dy + dz * dz
            if (d > m) m = d
        }
        return sqrt(m)
    }

    /** The LED nearest to (u, v), or -1 without LEDs (to show a 2D origin on the 3D view). */
    fun nearest2D(pu: Float, pv: Float): Int {
        var best = -1
        var bestD = Float.MAX_VALUE
        for (i in 0 until size) {
            val dx = u[i] - pu
            val dy = v[i] - pv
            val d = dx * dx + dy * dy
            if (d < bestD) { bestD = d; best = i }
        }
        return best
    }

    /** The LED nearest to (x, y, z) in 3D effect space, or -1 without LEDs. */
    fun nearest3D(px: Float, py: Float, pz: Float): Int {
        var best = -1
        var bestD = Float.MAX_VALUE
        for (i in 0 until size) {
            val dx = x[i] - px
            val dy = y[i] - py
            val dz = z[i] - pz
            val d = dx * dx + dy * dy + dz * dz
            if (d < bestD) { bestD = d; best = i }
        }
        return best
    }

    companion object {
        /** LED spacing of the strips (30 LEDs/m), for the metric size of 2D maps. */
        const val DEFAULT_SPACING_M = 1f / 30f

        /** A 2D space; its 3D positions stand the map up (see the class comment). */
        fun of(geometry: MapGeometry): EffectSpace =
            EffectSpace(geometry.xs, geometry.ys, null, DEFAULT_SPACING_M / geometry.spacing.coerceAtLeast(1e-6f))

        /**
         * The space of a room: 2D from [geometry] (the 2D map, or the 3D map's front projection),
         * 3D from [room] if there is a 3D map.
         */
        fun of(geometry: MapGeometry, room: MapGeometry3D?): EffectSpace =
            if (room == null) of(geometry)
            else EffectSpace(geometry.xs, geometry.ys, room, Float.NaN)
    }
}
