package de.soerface.raumlicht.map

import de.soerface.raumlicht.mapping3d.LedMap3D
import de.soerface.raumlicht.mapping3d.LedStatus
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * LED positions of a 3D map for painting and effects, in metres, plus the room's orientation.
 * Plain Kotlin, no Android.
 *
 * World frame as in [LedMap3D]: y up (gravity), x and z horizontal. The **room frame** turns the
 * world around the vertical axis so that the room's front (the side the user stands on to look
 * at the setup, [frontYaw]) is +z: room x = right (as seen from the front), y = up, z = front
 * (towards the viewer).
 */
class MapGeometry3D(
    /** World positions in metres. */
    val xs: FloatArray,
    val ys: FloatArray,
    val zs: FloatArray,
    /** Per LED: position guessed (not seen by any view, interpolated along the strip): drawn hollow. */
    val estimated: BooleanArray = BooleanArray(xs.size),
    /** Distance between neighbouring LEDs in metres (the strip's spacing prior). */
    val spacingM: Float = 1f / 30f,
    /**
     * Heading of the front in radians: the front direction (from the setup towards the viewer)
     * is (sin, 0, cos) in world coordinates, so 0 = world +z.
     */
    val frontYaw: Double = 0.0,
) {
    init {
        require(xs.size == ys.size && xs.size == zs.size && estimated.size == xs.size)
    }

    val size: Int get() = xs.size

    /** Unit vector of the front (towards the viewer) and of the right, world coordinates (y = 0). */
    val frontX: Float = sin(frontYaw).toFloat()
    val frontZ: Float = cos(frontYaw).toFloat()
    val rightX: Float = frontZ
    val rightZ: Float = -frontX

    /** Room-frame coordinates per LED (metres): right, up, front. */
    val roomX = FloatArray(size) { xs[it] * rightX + zs[it] * rightZ }
    val roomY: FloatArray get() = ys
    val roomZ = FloatArray(size) { xs[it] * frontX + zs[it] * frontZ }

    /** Bounding box of the LEDs in the room frame: its centre and its longest side (metres; at least 1 µm). */
    val roomMidX: Float = if (size == 0) 0f else (roomX.min() + roomX.max()) / 2f
    val roomMidY: Float = if (size == 0) 0f else (ys.min() + ys.max()) / 2f
    val roomMidZ: Float = if (size == 0) 0f else (roomZ.min() + roomZ.max()) / 2f
    val roomExtent: Float = if (size == 0) 1f else maxOf(roomX.max() - roomX.min(), ys.max() - ys.min(), roomZ.max() - roomZ.min()).let { if (it > 1e-6f) it else 1f }

    /** Centre of the bounding box (world). */
    val centerX: Float
    val centerY: Float
    val centerZ: Float

    /** Largest distance of an LED from the centre (at least 5 cm). */
    val radius: Float

    /** Lowest LED (world y) and the largest horizontal distance from the centre: the floor ring. */
    val floorY: Float
    val floorRadius: Float

    init {
        if (size == 0) {
            centerX = 0f; centerY = 0f; centerZ = 0f; radius = 0.05f; floorY = 0f; floorRadius = 0.05f
        } else {
            centerX = (xs.min() + xs.max()) / 2f
            centerY = (ys.min() + ys.max()) / 2f
            centerZ = (zs.min() + zs.max()) / 2f
            var r = 0f
            var fr = 0f
            for (i in 0 until size) {
                val dx = xs[i] - centerX
                val dy = ys[i] - centerY
                val dz = zs[i] - centerZ
                r = max(r, sqrt(dx * dx + dy * dy + dz * dz))
                fr = max(fr, sqrt(dx * dx + dz * dz))
            }
            radius = max(r, 0.05f)
            floorY = ys.min()
            floorRadius = max(fr, 0.05f)
        }
    }

    /** Squared distance between LEDs [a] and [b], m². */
    fun distance2(a: Int, b: Int): Float {
        val dx = xs[a] - xs[b]
        val dy = ys[a] - ys[b]
        val dz = zs[a] - zs[b]
        return dx * dx + dy * dy + dz * dz
    }

    /** Every LED within [radiusM] of LED [center] (a sphere in space, so also strips behind it), in index order. */
    fun withinSphere(center: Int, radiusM: Float): IntArray {
        val r2 = radiusM * radiusM
        var n = 0
        for (i in 0 until size) if (distance2(center, i) <= r2) n++
        val out = IntArray(n)
        n = 0
        for (i in 0 until size) if (distance2(center, i) <= r2) out[n++] = i
        return out
    }

    /**
     * The front projection as a 2D map (what you see standing in front, orthographic): x = right,
     * y = down, in centimetres. For rooms with a 3D map but no 2D map, and for the 2D effects on
     * them.
     */
    fun frontProjection(): MapGeometry {
        val px = FloatArray(size) { roomX[it] * 100f }
        val py = FloatArray(size) { -ys[it] * 100f }
        val w = if (size == 0) 1f else max(px.max() - px.min(), 1f)
        val h = if (size == 0) 1f else max(py.max() - py.min(), 1f)
        return MapGeometry(px, py, w, h, estimated.copyOf())
    }

    /** A world direction ([v] = x, y, z) in the room frame (right, up, front), in place. */
    fun toRoomDir(v: FloatArray) {
        val x = v[0]
        val z = v[2]
        v[0] = x * rightX + z * rightZ
        v[2] = x * frontX + z * frontZ
    }

    /** A room-frame direction ([v] = right, up, front) in world coordinates, in place. */
    fun toWorldDir(v: FloatArray) {
        val rx = v[0]
        val rz = v[2]
        v[0] = rx * rightX + rz * frontX
        v[2] = rx * rightZ + rz * frontZ
    }

    /** The same LEDs with another front. */
    fun withFront(yaw: Double): MapGeometry3D = MapGeometry3D(xs, ys, zs, estimated, spacingM, yaw)

    companion object {
        fun of(map: LedMap3D): MapGeometry3D = MapGeometry3D(
            FloatArray(map.ledCount) { map.leds[it].x.toFloat() },
            FloatArray(map.ledCount) { map.leds[it].y.toFloat() },
            FloatArray(map.ledCount) { map.leds[it].z.toFloat() },
            BooleanArray(map.ledCount) { map.leds[it].status == LedStatus.UNSEEN || map.leds[it].estimated },
            map.spacingM.toFloat(),
            frontYaw(map),
        )

        /** The room's front: the saved one, else [defaultFrontYaw]. */
        fun frontYaw(map: LedMap3D): Double = map.frontYaw ?: defaultFrontYaw(map)

        /**
         * The heading of the first calibration view: the direction from the LEDs' centroid
         * towards its camera. 0 (world +z, which points to the reconstruction's reference camera)
         * without views.
         */
        fun defaultFrontYaw(map: LedMap3D): Double {
            val first = map.views.minByOrNull { it.id } ?: return 0.0
            if (map.leds.isEmpty()) return 0.0
            val cx = map.leds.sumOf { it.x } / map.leds.size
            val cz = map.leds.sumOf { it.z } / map.leds.size
            val dx = first.position.x - cx
            val dz = first.position.z - cz
            if (dx * dx + dz * dz < 1e-8) return 0.0
            return atan2(dx, dz)
        }

        /**
         * How much the world turned around the vertical between two 3D maps of the same LEDs
         * (e.g. after views were added, the reconstruction may pick another reference camera):
         * the yaw that best turns [old]'s horizontal positions into [new]'s (least squares over
         * the LEDs measured in both, centred). Null with fewer than 6 such LEDs.
         * A front saved for [old] is `oldFront + delta` in [new].
         */
        fun yawChange(old: LedMap3D, new: LedMap3D): Double? {
            if (old.ledCount != new.ledCount) return null
            val use = (0 until new.ledCount).filter { i ->
                val a = old.leds[i]
                val b = new.leds[i]
                !a.estimated && !b.estimated && a.status != LedStatus.UNSEEN && b.status != LedStatus.UNSEEN
            }
            if (use.size < 6) return null
            val ax = use.sumOf { old.leds[it].x } / use.size
            val az = use.sumOf { old.leds[it].z } / use.size
            val bx = use.sumOf { new.leds[it].x } / use.size
            val bz = use.sumOf { new.leds[it].z } / use.size
            // rotation about y by θ maps (x, z) to (x cos θ + z sin θ, -x sin θ + z cos θ)
            var s = 0.0
            var c = 0.0
            for (i in use) {
                val x0 = old.leds[i].x - ax
                val z0 = old.leds[i].z - az
                val x1 = new.leds[i].x - bx
                val z1 = new.leds[i].z - bz
                c += x0 * x1 + z0 * z1
                s += z0 * x1 - x0 * z1
            }
            if (s * s + c * c < 1e-12) return null
            return atan2(s, c)
        }

        /** [yaw] wrapped to -π..π. */
        fun wrap(yaw: Double): Double {
            var a = yaw % (2 * Math.PI)
            if (a > Math.PI) a -= 2 * Math.PI
            if (a < -Math.PI) a += 2 * Math.PI
            return a
        }
    }
}
