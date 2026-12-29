package de.soerface.raumlicht.ui.rooms

import de.soerface.raumlicht.wled.WledInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class FinderPicksTest {
    private fun pick(key: String, host: String = "192.168.1.$key") = FinderPick(key, host, WledInfo(name = "S$key", mac = "a8032a0000$key"))
    private val none: (FinderPick) -> Boolean = { false }

    @Test
    fun `a second tap unticks`() {
        val a = pick("10")
        val b = pick("11")
        assertEquals(listOf(a, b), FinderPicks.toggle(FinderPicks.toggle(emptyList(), a), b))
        assertEquals(listOf(b), FinderPicks.toggle(listOf(a, b), a))
    }

    @Test
    fun `added in the order of the list, with what it says now`() {
        val a = pick("10")
        val b = pick("11")
        val moved = a.copy(host = "192.168.1.99")
        assertEquals(listOf(b, moved), FinderPicks.current(listOf(a, b), listOf(b, pick("12"), moved), none))
    }

    @Test
    fun `a strip of a network the phone left stays ticked`() {
        val home = pick("10")
        val onAp = pick("20", "4.3.2.1")
        // the phone went from the home Wi-Fi to the access point
        assertEquals(listOf(onAp, home), FinderPicks.current(listOf(home, onAp), listOf(onAp), none))
        assertEquals(listOf(home), FinderPicks.unlisted(listOf(home, onAp), listOf(onAp), none))
    }

    @Test
    fun `gone, an access point, a cable and a saved strip do not count`() {
        val onAp = pick("20", "4.3.2.1")
        val usb = FinderPick.usb("a8032a000030", WledInfo(name = "U"))
        val saved = pick("10")
        assertEquals(emptyList<FinderPick>(), FinderPicks.current(listOf(onAp, usb, saved), emptyList()) { it.key == "10" })
        assertEquals(listOf(usb), FinderPicks.current(listOf(onAp, usb), listOf(usb), none))
    }

    @Test
    fun `a WLED without a name shows its address`() {
        assertEquals("192.168.1.10", pick("10").copy(info = WledInfo()).label)
    }
}
