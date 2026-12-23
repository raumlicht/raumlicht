package de.soerface.ledstrip.rooms

import de.soerface.ledstrip.effects.PathSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A control point (keyframe) of a light path: snapped to an LED, identified like the rest of the
 * room's data by its device and its index on that device (so it follows when devices are
 * reordered), or a free point on the 2D map ([u], [v] in 2D effect space: 0..1 along the longer
 * side of the LEDs' bounding box).
 */
@Serializable
data class PathPoint(
    val deviceId: String? = null,
    /** Index on the device, -1 for a free point. */
    val led: Int = -1,
    val u: Float = 0.5f,
    val v: Float = 0.5f,
    /** `0xRRGGBB`. */
    val color: Int = 0xFFB547,
    /** Metres per second at this point (the light's speed changes linearly to the next point's). */
    val speed: Float = 0.5f,
) {
    val snapped: Boolean get() = deviceId != null && led >= 0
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

    val JSON = Json { ignoreUnknownKeys = true }

    fun encode(paths: SavedPaths): String = JSON.encodeToString(SavedPaths.serializer(), paths)

    fun decode(text: String): SavedPaths = JSON.decodeFromString(SavedPaths.serializer(), text)

    /** The point for room LED [index] of [addressing] (its device and index there), with [color] and [speed]. */
    fun snapTo(addressing: RoomAddressing, index: Int, color: Int, speed: Float): PathPoint? {
        val d = addressing.deviceOf(index)
        if (d < 0) return null
        return PathPoint(deviceId = addressing.segments[d].deviceId, led = index - addressing.offset(d), color = color, speed = speed)
    }

    /** Room LED index of [p] in [addressing], -1 for a free point, null if its device is not there (or has fewer LEDs now). */
    fun ledOf(p: PathPoint, addressing: RoomAddressing): Int? {
        if (!p.snapped) return -1
        val d = addressing.indexOf(p.deviceId!!)
        if (d < 0 || p.led >= addressing.count(d)) return null
        return addressing.offset(d) + p.led
    }

    /** [path] in the view's LED order: points of devices that are not in the view are left out. */
    fun resolve(path: LightPath, addressing: RoomAddressing): ResolvedPath {
        val leds = ArrayList<Int>()
        val stored = ArrayList<Int>()
        for ((k, p) in path.points.withIndex()) {
            val i = ledOf(p, addressing) ?: continue
            leds += i
            stored += k
        }
        val pts = stored.map { path.points[it] }
        val spec = PathSpec(
            leds = leds.toIntArray(),
            us = FloatArray(pts.size) { pts[it].u },
            vs = FloatArray(pts.size) { pts[it].v },
            colors = IntArray(pts.size) { pts[it].color },
            speeds = FloatArray(pts.size) { pts[it].speed.coerceIn(MIN_SPEED, MAX_SPEED) },
            closed = path.closed,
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
    val COLORS = listOf(0xFFB547, 0xFF2060, 0x3060FF, 0x20FF80, 0xA040FF, 0xFF6010)
}
