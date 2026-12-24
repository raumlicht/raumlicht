package de.soerface.raumlicht.rooms

import de.soerface.raumlicht.effects.EffectSpace
import de.soerface.raumlicht.effects.PathSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A control point (keyframe) of a light path, one of:
 * - snapped to an LED, identified like the rest of the room's data by its device and its index on
 *   that device (so it follows when devices are reordered);
 * - a free point in space ([free3D]): [x], [y], [z] in metres in the room frame (right, up,
 *   front; see `MapGeometry3D.roomX`), anywhere, also outside the room's LEDs;
 * - a free point on the 2D map: [u], [v] in 2D effect space (0..1 along the longer side of the
 *   LEDs' bounding box; may lie outside).
 *
 * Free points carry an [anchor] (made with the map they were placed on): after a recalibration
 * they are put back relative to the LEDs near them (see [Anchors]).
 */
@Serializable
data class PathPoint(
    val deviceId: String? = null,
    /** Index on the device, -1 for a free point. */
    val led: Int = -1,
    val u: Float = 0.5f,
    val v: Float = 0.5f,
    val free3D: Boolean = false,
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
    /** `0xRRGGBB`. */
    val color: Int = de.soerface.raumlicht.effects.LedColors.DEFAULT,
    /** Metres per second at this point (the light's speed changes linearly to the next point's). */
    val speed: Float = 0.5f,
    /** Metres: how far from the path LEDs light here (changes linearly to the next point's). */
    val width: Float = DEFAULT_WIDTH,
    /** Free points: where they are relative to nearby LEDs (3D: normalized 3D effect space, 2D: map effect space). */
    val anchor: Anchor? = null,
) {
    val snapped: Boolean get() = deviceId != null && led >= 0

    companion object {
        const val DEFAULT_WIDTH = 0.08f
    }
}

/** A named path of a room for the Path effect. */
@Serializable
data class LightPath(
    val id: String,
    val name: String,
    val points: List<PathPoint> = emptyList(),
    /** The light goes from the last point back to the first. */
    val closed: Boolean = false,
)

/** The paths of a room (stored per room) and the one the Path effect plays. */
@Serializable
data class SavedPaths(
    val paths: List<LightPath> = emptyList(),
    val selected: String? = null,
) {
    val current: LightPath? get() = paths.firstOrNull { it.id == selected } ?: paths.firstOrNull()
}

/** A path resolved to the open view's LEDs: the [PathSpec] for the effect and, per spec point, its index in [LightPath.points]. */
class ResolvedPath(val spec: PathSpec, val stored: IntArray)

object LightPaths {
    const val MIN_SPEED = 0.1f
    const val MAX_SPEED = 3f
    const val MIN_WIDTH = 0.02f
    const val MAX_WIDTH = 0.5f

    val JSON = Json { ignoreUnknownKeys = true }

    fun encode(paths: SavedPaths): String = JSON.encodeToString(SavedPaths.serializer(), paths)

    fun decode(text: String): SavedPaths = JSON.decodeFromString(SavedPaths.serializer(), text)

    /** The point for room LED [index] of [addressing] (its device and index there), with [color] and [speed]. */
    fun snapTo(addressing: RoomAddressing, index: Int, color: Int, speed: Float, width: Float = PathPoint.DEFAULT_WIDTH): PathPoint? {
        val d = addressing.deviceOf(index)
        if (d < 0) return null
        return PathPoint(deviceId = addressing.segments[d].deviceId, led = index - addressing.offset(d), color = color, speed = speed, width = width)
    }

    /** Room LED index of [p] in [addressing], [PathSpec.FREE_2D] / [PathSpec.FREE_3D] for free points, null if its device is not there (or has fewer LEDs now). */
    fun ledOf(p: PathPoint, addressing: RoomAddressing): Int? {
        if (!p.snapped) return if (p.free3D) PathSpec.FREE_3D else PathSpec.FREE_2D
        val d = addressing.indexOf(p.deviceId!!)
        if (d < 0 || p.led >= addressing.count(d)) return null
        return addressing.offset(d) + p.led
    }

    /** [p] (a free point) with an anchor to the LEDs of [space] near it; snapped points are returned as they are. */
    fun anchored(p: PathPoint, space: EffectSpace?, addressing: RoomAddressing): PathPoint {
        if (p.snapped || space == null) return p
        return if (p.free3D) {
            val f = Presets.frame3D(space, addressing) ?: return p
            val n = FloatArray(3)
            space.toEffect3(p.x, p.y, p.z, n)
            p.copy(anchor = Anchors.create(f, n))
        } else {
            val f = Presets.frame2D(space, addressing) ?: return p
            p.copy(anchor = Anchors.create(f, floatArrayOf(p.u, p.v)))
        }
    }

    /** [p] (a free point) where its anchor puts it in [space] now; as stored without an anchor (or if it cannot be resolved). */
    fun relocated(p: PathPoint, space: EffectSpace?, addressing: RoomAddressing): PathPoint {
        val a = p.anchor ?: return p
        if (p.snapped || space == null) return p
        return if (p.free3D) {
            val f = Presets.frame3D(space, addressing) ?: return p
            val fit = Anchors.resolve(a, f) ?: return p
            val m = FloatArray(3)
            space.toRoom3(fit.point[0], fit.point[1], fit.point[2], m)
            p.copy(x = m[0], y = m[1], z = m[2])
        } else {
            val f = Presets.frame2D(space, addressing) ?: return p
            val fit = Anchors.resolve(a, f) ?: return p
            p.copy(u = fit.point[0], v = fit.point[1])
        }
    }

    /**
     * [path] in the view's LED order: points of devices that are not in the view are left out.
     * With [space], free points are placed by their anchors (so they follow a recalibration).
     */
    fun resolve(path: LightPath, addressing: RoomAddressing, space: EffectSpace? = null): ResolvedPath {
        val leds = ArrayList<Int>()
        val stored = ArrayList<Int>()
        for ((k, p) in path.points.withIndex()) {
            val i = ledOf(p, addressing) ?: continue
            leds += i
            stored += k
        }
        val pts = stored.map { relocated(path.points[it], space, addressing) }
        val spec = PathSpec(
            leds = leds.toIntArray(),
            us = FloatArray(pts.size) { pts[it].u },
            vs = FloatArray(pts.size) { pts[it].v },
            colors = IntArray(pts.size) { pts[it].color },
            speeds = FloatArray(pts.size) { pts[it].speed.coerceIn(MIN_SPEED, MAX_SPEED) },
            closed = path.closed,
            xs = FloatArray(pts.size) { pts[it].x },
            ys = FloatArray(pts.size) { pts[it].y },
            zs = FloatArray(pts.size) { pts[it].z },
            widths = FloatArray(pts.size) { pts[it].width.coerceIn(MIN_WIDTH, MAX_WIDTH) },
        )
        return ResolvedPath(spec, stored.toIntArray())
    }

    /** A new path's name: "Path n" with the first n not taken. */
    fun newName(existing: List<LightPath>): String {
        var n = existing.size + 1
        while (existing.any { it.name == "Path $n" }) n++
        return "Path $n"
    }

    /** Example colours of new points, in turn. */
    val COLORS = de.soerface.raumlicht.effects.LedColors.let { listOf(it.WARM_WHITE, it.PINK, it.BLUE, it.GREEN, it.PURPLE, it.ORANGE).map { c -> c.rgb } }
}
