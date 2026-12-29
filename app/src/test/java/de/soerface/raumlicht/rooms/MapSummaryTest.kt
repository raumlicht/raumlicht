package de.soerface.raumlicht.rooms

import de.soerface.raumlicht.calibration.LedMap
import de.soerface.raumlicht.calibration.MappedLed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapSummaryTest {
    private fun strip(id: String, leds: Int) = RoomDevice(id = id, host = "10.0.0.$leds", ledCount = leds)
    private fun map(segments: List<MapSegment>?, n: Int, guessed: Int = 0) = LedMap(
        ledCount = n, imageWidth = 480, imageHeight = 640,
        leds = List(n) { MappedLed(it, 0.5f, 0.5f, 1f, it < guessed) }, segments = segments,
    )

    @Test
    fun aMapOfAllStripsFitsInAnyOrder() {
        val room = Room("r", devices = listOf(strip("b", 20), strip("a", 10)))
        val s = RoomMapSummaries.of(room, map(listOf(MapSegment("a", 10), MapSegment("b", 20)), 30, guessed = 2), null)
        assertEquals(MapSummary(28, 30), s.flat)
        assertNull(s.space)
    }

    @Test
    fun aStripAddedAfterTheScanIsMissing() {
        val room = Room("r", devices = listOf(strip("a", 10), strip("new", 20)))
        val s = RoomMapSummaries.of(room, map(listOf(MapSegment("a", 10)), 10), null).flat!!
        assertFalse(s.fits)
        assertEquals(listOf("new"), s.missing)
    }

    @Test
    fun aStripWithAnotherLedCountIsMissingAndARemovedOneIsNot() {
        val saved = map(listOf(MapSegment("a", 10), MapSegment("b", 20)), 30)
        val changed = RoomMapSummaries.of(Room("r", devices = listOf(strip("a", 10), strip("b", 25))), saved, null).flat!!
        assertFalse(changed.fits)
        assertEquals(listOf("b"), changed.missing)
        val removed = RoomMapSummaries.of(Room("r", devices = listOf(strip("a", 10))), saved, null).flat!!
        assertTrue(removed.fits)
        assertEquals(emptyList<String>(), removed.missing)
    }

    @Test
    fun aMapOfTheSingleStripAppFitsOnlyItsStrip() {
        assertTrue(RoomMapSummaries.of(Room("r", devices = listOf(strip("a", 10))), map(null, 10), null).flat!!.fits)
        assertFalse(RoomMapSummaries.of(Room("r", devices = listOf(strip("a", 10), strip("b", 5))), map(null, 10), null).flat!!.fits)
    }
}
