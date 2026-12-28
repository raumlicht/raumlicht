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

    private val a = RoomDevice("a", "192.168.1.5", ledCount = 10)
    private val b = RoomDevice("b", "192.168.1.6", ledCount = 20)

    @Test
    fun opensAnewOnlyWhenStripsOrderOrConnectionChanged() {
        val open = listOf(a, b)
        assertFalse(RoomOpening.changed(open, open))
        assertFalse(RoomOpening.changed(open, listOf(a.copy(name = "Shelf"), b))) // would end a playlist
        assertTrue(RoomOpening.changed(open, listOf(b, a)))
        assertTrue(RoomOpening.changed(open, listOf(a)))
        assertTrue(RoomOpening.changed(open, listOf(a, b.copy(connection = Connection.USB))))
        // a new address only matters for a strip that does not answer at the old one
        val moved = listOf(a, b.copy(host = "192.168.1.9"))
        assertFalse(RoomOpening.changed(open, moved))
        assertTrue(RoomOpening.changed(open, moved, offline = setOf("b")))
    }

    @Test
    fun opensQuietlyOnlyOverTheNetworkThePhoneIsOn() {
        assertTrue(RoomOpening.opensQuietly(listOf(a, b)))
        assertFalse(RoomOpening.opensQuietly(emptyList()))
        assertFalse(RoomOpening.opensQuietly(listOf(a, b.copy(connection = Connection.USB))))
        assertFalse(RoomOpening.opensQuietly(listOf(a, b.copy(host = "4.3.2.1"))))
    }
}
