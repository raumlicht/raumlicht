package de.soerface.raumlicht.ui.rooms

import de.soerface.raumlicht.rooms.RoomsData
import de.soerface.raumlicht.rooms.RoomsEditor
import de.soerface.raumlicht.usb.UsbEntry
import de.soerface.raumlicht.usb.UsbState
import de.soerface.raumlicht.wled.WledInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbPluggedTest {
    private fun info(mac: String) = WledInfo(name = "S", mac = mac, brand = "WLED", leds = WledInfo.Leds(count = 10))
    private fun entry(key: String, state: UsbState) = UsbEntry(key, "CH340", state)
    private fun ready(key: String, mac: String) = entry(key, UsbState.Ready(info(mac), 115200, "16.0", nativeUsb = false))

    private val saved = "a8032a000001"
    private val other = "a8032a000002"
    private val rooms = RoomsEditor.addUsbDevice(RoomsEditor.createRoom(RoomsData(), "r", null), "r", info(saved))

    @Test
    fun `the strip of a room is not new, a second one is`() {
        assertEquals(false, UsbPlugged.isNew(listOf(ready("a", saved)), rooms))
        assertEquals(true, UsbPlugged.isNew(listOf(ready("a", saved), ready("b", other)), rooms))
    }

    @Test
    fun `waits for what has not answered yet`() {
        assertNull(UsbPlugged.isNew(emptyList(), rooms))
        assertNull(UsbPlugged.isNew(listOf(ready("a", saved), entry("b", UsbState.Detecting())), rooms))
        assertNull(UsbPlugged.isNew(listOf(entry("b", UsbState.NoPermission)), rooms))
        // the new one answered: no need to wait for the rest
        assertEquals(true, UsbPlugged.isNew(listOf(entry("a", UsbState.Detecting()), ready("b", other)), rooms))
    }

    @Test
    fun `no WLED on the cable is nothing to add`() {
        assertEquals(false, UsbPlugged.isNew(listOf(ready("a", saved), entry("b", UsbState.Failed("no answer"))), rooms))
    }

    @Test
    fun `a strip that is used over the network can be switched to the cable`() {
        val overNetwork = RoomsEditor.addDevice(rooms, "r", "192.168.1.50", info(other), { "x" })
        assertEquals(true, UsbPlugged.isNew(listOf(ready("b", other)), overNetwork))
    }
}
