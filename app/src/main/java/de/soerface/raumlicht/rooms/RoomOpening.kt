package de.soerface.raumlicht.rooms

/** Opening a room (or one strip of it) whose devices may not answer. */
object RoomOpening {
    /**
     * Whether a view opens: some device answered ([answered], in view order), or none did but
     * the LED count of one is known from an earlier answer ([knownLedCounts], the saved
     * [RoomDevice.ledCount]). Then the room opens offline: its map, painting, effects, scenes and
     * paths work as usual and the stream reaches the strips once they answer again. Only a view of
     * devices that never answered (nothing known about their LEDs) cannot open.
     */
    fun canOpen(answered: List<Boolean>, knownLedCounts: List<Int>): Boolean =
        answered.any { it } || knownLedCounts.any { it > 0 }

    /**
     * Whether an open room has to be opened anew because its strips changed since ([opened]: the
     * saved devices then, [now]: now): others or another order, another connection (network, USB,
     * WLED access point), or a new address of one that does not answer ([offline]). Not for a new
     * name: opening again would end a playlist.
     */
    fun changed(opened: List<RoomDevice>, now: List<RoomDevice>, offline: Set<String> = emptySet()): Boolean =
        opened.map { it.id } != now.map { it.id } || opened.zip(now).any { (a, b) ->
            a.usb != b.usb || a.viaAp != b.viaAp || (a.address != b.address && a.id in offline)
        }

    /** Opening it only takes the network the phone is on: no WLED access point to switch to, no USB port to take. */
    fun opensQuietly(devices: List<RoomDevice>): Boolean = devices.isNotEmpty() && devices.none { it.usb || it.viaAp }
}
