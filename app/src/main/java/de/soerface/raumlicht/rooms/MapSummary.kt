package de.soerface.raumlicht.rooms

import de.soerface.raumlicht.calibration.LedMap
import de.soerface.raumlicht.data.Saved3D
import de.soerface.raumlicht.mapping3d.LedMap3D

/** A saved map in a few figures, for the room's page (also while the room is not connected). */
data class MapSummary(
    /** LEDs seen (2D) or located (3D), of [total] in the map. */
    val found: Int,
    val total: Int,
    /** 3D: the views it was made from. */
    val views: Int = 0,
    /** The room's strips the map does not cover: added since, or with another LED count. */
    val missing: List<String> = emptyList(),
    /** The map can be used with the room's strips as they are now. */
    val fits: Boolean = true,
) {
    companion object {
        fun of(map: LedMap, current: RoomAddressing) = MapSummary(
            map.foundCount, map.ledCount,
            missing = missing(map.segments, current), fits = RoomMaps.adapt(map, current) != null,
        )

        fun of(map: LedMap3D, current: RoomAddressing) = MapSummary(
            map.locatedCount, map.ledCount, map.views.size,
            missing(map.segments, current), RoomMaps.adapt(map, current) != null,
        )

        private fun missing(segments: List<MapSegment>?, current: RoomAddressing): List<String> =
            if (segments == null) emptyList() else current.segments.filter { it !in segments }.map { it.deviceId }
    }
}

/** What is saved of a room's 2D and 3D map (null: not scanned). */
data class RoomMapSummaries(val roomId: String, val flat: MapSummary?, val space: MapSummary?) {
    companion object {
        fun of(room: Room, flat: LedMap?, space: Saved3D?): RoomMapSummaries {
            val now = RoomAddressing.of(room.devices.filter { it.ledCount > 0 })
            return RoomMapSummaries(room.id, flat?.let { MapSummary.of(it, now) }, space?.let { MapSummary.of(it.map, now) })
        }
    }
}
