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

}
