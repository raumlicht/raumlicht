package de.soerface.raumlicht.rooms

import de.soerface.raumlicht.calibration.LedMap
import de.soerface.raumlicht.mapping3d.LedMap3D
import de.soerface.raumlicht.data.SavedView3D

/**
 * Fitting saved room maps (and painted colours) to the room's current devices, and cutting out
 * one device's part for the single-strip view.
 */
object RoomMaps {
    /**
     * The saved addressing of something stored with [segments] (null = made by the single-device
     * app, valid if the room has one device and the LED count matches).
     */
    private fun savedAddressing(segments: List<MapSegment>?, ledCount: Int, current: RoomAddressing): RoomAddressing? = when {
        segments != null -> RoomAddressing(segments)
        current.size == 1 && current.total == ledCount -> current
        else -> null
    }

    /**
     * Index of each current LED in the saved order, or null if some current LED has no saved
     * counterpart (a new device, or one whose LED count changed: it must be calibrated).
     */
    private fun mapping(segments: List<MapSegment>?, ledCount: Int, current: RoomAddressing): IntArray? {
        val saved = savedAddressing(segments, ledCount, current) ?: return null
        if (saved.total != ledCount) return null
        val m = RoomAddressing.remap(saved, current)
        return if (m.any { it < 0 }) null else m
    }

    /** [map] in the order of [current] (devices reordered or removed), or null if it does not cover all LEDs. */
    fun adapt(map: LedMap, current: RoomAddressing): LedMap? {
        val m = mapping(map.segments, map.ledCount, current) ?: return null
        if (m.size == map.ledCount && m.indices.all { m[it] == it }) return map
        return map.copy(
            ledCount = m.size,
            leds = m.mapIndexed { i, from -> map.leds[from].copy(index = i) },
            segments = current.segments,
        )
    }

    /**
     * [map] in the order of [current], also if it does not cover all LEDs (a strip was added, or
     * its LED count changed): those are returned estimated at the centre, with covered = false.
     * Null if the map can't be related to [current] at all, or covers none of it.
     */
    fun adaptPartial(map: LedMap, current: RoomAddressing): Pair<LedMap, BooleanArray>? {
        val saved = savedAddressing(map.segments, map.ledCount, current) ?: return null
        if (saved.total != map.ledCount) return null
        val m = RoomAddressing.remap(saved, current)
        if (m.all { it < 0 }) return null
        val covered = BooleanArray(m.size) { m[it] >= 0 }
        val leds = m.mapIndexed { i, from ->
            if (from >= 0) map.leds[from].copy(index = i) else de.soerface.raumlicht.calibration.MappedLed(i, 0.5f, 0.5f, 0f, true)
        }
        return map.copy(ledCount = m.size, leds = leds, segments = current.segments) to covered
    }

    fun adapt(map: LedMap3D, current: RoomAddressing): LedMap3D? {
        val m = mapping(map.segments, map.ledCount, current) ?: return null
        if (m.size == map.ledCount && m.indices.all { m[it] == it }) return map
        return map.copy(
            ledCount = m.size,
            leds = m.mapIndexed { i, from -> map.leds[from].copy(index = i) },
            segments = current.segments,
        )
    }

    /** Painted colours in the order of [current]; LEDs of devices that were not there are off. */
    fun adaptColors(colors: List<Int>, segments: List<MapSegment>?, current: RoomAddressing): IntArray? {
        val saved = savedAddressing(segments, colors.size, current) ?: return null
        if (saved.total != colors.size) return null
        val m = RoomAddressing.remap(saved, current)
        return IntArray(m.size) { i -> if (m[i] >= 0) colors[m[i]] else 0 }
    }

    /** The LEDs of device number [device] of [addressing], as a map of their own (single-strip view). */
    fun subset(map: LedMap, addressing: RoomAddressing, device: Int): LedMap {
        val r = addressing.range(device)
        return map.copy(
            ledCount = r.count(),
            leds = r.map { g -> map.leds[g].copy(index = g - r.first) },
            segments = listOf(addressing.segments[device]),
        )
    }

    fun subset(map: LedMap3D, addressing: RoomAddressing, device: Int): LedMap3D {
        val r = addressing.range(device)
        return map.copy(
            ledCount = r.count(),
            leds = r.map { g -> map.leds[g].copy(index = g - r.first) },
            segments = listOf(addressing.segments[device]),
        )
    }

    /**
     * The saved 3D views' detections in the order of [current] (devices reordered, removed or
     * added: a new device simply has none yet), without those of device [drop] (to locate that
     * strip anew). Null if the saved views can't be related to [current].
     */
    fun remapViews(views: List<SavedView3D>, segments: List<MapSegment>?, ledCount: Int, current: RoomAddressing, drop: String? = null): List<SavedView3D>? {
        val saved = savedAddressing(segments, ledCount, current) ?: return null
        if (saved.total != ledCount) return null
        val m = RoomAddressing.remap(saved, current)
        val toCurrent = IntArray(ledCount) { -1 }
        for (i in m.indices) if (m[i] >= 0) toCurrent[m[i]] = i
        val dropped = drop?.let { current.indexOf(it) }?.takeIf { it >= 0 }?.let { current.range(it) }
        return views.map { v ->
            v.copy(detections = v.detections.mapNotNull { d ->
                val i = toCurrent.getOrElse(d.index) { -1 }
                if (i < 0 || (dropped != null && i in dropped)) null else d.copy(index = i)
            })
        }
    }
}

