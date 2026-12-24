package de.soerface.raumlicht.rooms

import kotlinx.serialization.Serializable

/** One device's LEDs within a room's global LED index. */
@Serializable
data class MapSegment(val deviceId: String, val ledCount: Int)

/**
 * The room-global LED index: the LEDs of the room's devices one after the other, in device order.
 * Global index `offset(d) + i` is LED `i` of device `d`.
 */
class RoomAddressing(val segments: List<MapSegment>) {
    private val offsets = IntArray(segments.size + 1).also { o ->
        for (i in segments.indices) o[i + 1] = o[i] + segments[i].ledCount.coerceAtLeast(0)
    }

    val total: Int get() = offsets[segments.size]
    val size: Int get() = segments.size

    /** First global index of device number [device]. */
    fun offset(device: Int): Int = offsets[device]

    fun count(device: Int): Int = offsets[device + 1] - offsets[device]

    /** Global index range of device number [device]. */
    fun range(device: Int): IntRange = offsets[device] until offsets[device + 1]

    fun indexOf(deviceId: String): Int = segments.indexOfFirst { it.deviceId == deviceId }

    fun global(device: Int, local: Int): Int {
        require(local in 0 until count(device)) { "LED $local out of 0 until ${count(device)}" }
        return offsets[device] + local
    }

    /** Device number of global LED [index] (binary search), or -1 if out of range. */
    fun deviceOf(index: Int): Int {
        if (index < 0 || index >= total) return -1
        var lo = 0
        var hi = segments.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (offsets[mid] <= index) lo = mid else hi = mid - 1
        }
        // skip empty segments that share the offset
        while (lo < segments.size - 1 && offsets[lo + 1] <= index) lo++
        return lo
    }

    /** (device number, local index) of global LED [index]. */
    fun local(index: Int): Pair<Int, Int> {
        val d = deviceOf(index)
        require(d >= 0) { "LED $index out of 0 until $total" }
        return d to index - offsets[d]
    }

    /**
     * Global indices where a new strip begins (except 0): consecutive indices across such a
     * boundary are not neighbours on a strip.
     */
    val breaks: Set<Int> get() = (1 until segments.size).map { offsets[it] }.filter { it in 1 until total }.toSet()

    override fun equals(other: Any?): Boolean = other is RoomAddressing && other.segments == segments
    override fun hashCode(): Int = segments.hashCode()
    override fun toString(): String = "RoomAddressing($segments)"

    companion object {
        fun of(devices: List<RoomDevice>): RoomAddressing = RoomAddressing(devices.map { MapSegment(it.id, it.ledCount) })

        /**
         * Where each LED of [to] was in [from]: `result[i]` is the index in [from] of LED `i` of
         * [to], or -1 if that device (with the same LED count) is not in [from].
         */
        fun remap(from: RoomAddressing, to: RoomAddressing): IntArray {
            val out = IntArray(to.total) { -1 }
            for (d in to.segments.indices) {
                val seg = to.segments[d]
                val s = from.indexOf(seg.deviceId)
                if (s < 0 || from.segments[s].ledCount != seg.ledCount) continue
                for (i in 0 until seg.ledCount) out[to.offset(d) + i] = from.offset(s) + i
            }
            return out
        }
    }
}
