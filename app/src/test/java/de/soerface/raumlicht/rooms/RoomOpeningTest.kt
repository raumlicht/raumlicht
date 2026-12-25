package de.soerface.raumlicht.rooms

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomOpeningTest {
    @Test
    fun opensWhenADeviceAnswers() {
        assertTrue(RoomOpening.canOpen(listOf(false, true), listOf(0, 0)))
    }

    @Test
    fun opensOfflineWhenItsLedsAreKnown() {
        // the strip answered once (its LED count is saved), now it is off: the room still opens
        assertTrue(RoomOpening.canOpen(listOf(false), listOf(120)))
        assertTrue(RoomOpening.canOpen(listOf(false, false), listOf(0, 60)))
    }

    @Test
    fun devicesThatNeverAnsweredCannotOpen() {
        assertFalse(RoomOpening.canOpen(listOf(false), listOf(0)))
        assertFalse(RoomOpening.canOpen(emptyList(), emptyList()))
    }
}
