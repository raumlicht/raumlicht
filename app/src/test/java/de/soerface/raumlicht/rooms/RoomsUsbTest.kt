package de.soerface.raumlicht.rooms

import de.soerface.raumlicht.wled.WledInfo
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomsUsbTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun info(mac: String, count: Int = 139, name: String = "Tisch") =
        WledInfo(name = name, mac = mac, brand = "WLED", leds = WledInfo.Leds(count = count))

    private fun withRooms(vararg ids: String) = ids.fold(RoomsData()) { d, id -> RoomsEditor.createRoom(d, id, null) }

    @Test
    fun roomsSavedBeforeUsbLoadAsNetworkDevices() {
        // rooms.json (and the one in a backup) of an older version: no "connection"
        val old = """{"rooms":[{"id":"r","devices":[{"id":"a8032a1b2c3d","host":"192.168.1.50","mac":"a8032a1b2c3d","ledCount":139}]}],"currentRoomId":"r","version":1}"""
        val d = json.decodeFromString(RoomsData.serializer(), old).rooms[0].devices[0]
        assertEquals(Connection.NETWORK, d.connection)
        assertEquals("192.168.1.50", d.address)
        // and a USB device survives the round trip
        val data = RoomsEditor.addUsbDevice(withRooms("r"), "r", info("a8032a1b2c3d"))
        assertEquals(data, json.decodeFromString(RoomsData.serializer(), json.encodeToString(RoomsData.serializer(), data)))
    }

    @Test
    fun usbDeviceIsIdentifiedByItsMac() {
        val data = RoomsEditor.addUsbDevice(withRooms("r"), "r", info("A8:03:2A:1B:2C:3D"))
        val d = data.rooms[0].devices.single()
        assertEquals("a8032a1b2c3d", d.id)
        assertEquals("a8032a1b2c3d", d.mac)
        assertTrue(d.usb)
        assertEquals("USB", d.address)
        assertEquals(139, d.ledCount)
        assertEquals("Tisch", d.label)
        // added again: still one device
        assertEquals(1, RoomsEditor.addUsbDevice(data, "r", info("a8032a1b2c3d")).rooms[0].devices.size)
    }

    @Test
    fun networkDeviceSwitchesToUsbAndBackKeepingItsPlace() {
        var data = withRooms("r")
        data = RoomsEditor.addDevice(data, "r", "192.168.1.50", info("aaaaaaaaaaaa"), { "x" })
        data = RoomsEditor.addDevice(data, "r", "192.168.1.51", info("a8032a1b2c3d"), { "y" })
        data = RoomsEditor.addUsbDevice(data, "r", info("a8032a1b2c3d"))
        val devs = data.rooms[0].devices
        assertEquals(listOf("aaaaaaaaaaaa", "a8032a1b2c3d"), devs.map { it.id })
        assertTrue(devs[1].usb)
        assertEquals("192.168.1.51", devs[1].host) // kept for the way back
        data = RoomsEditor.setConnection(data, "a8032a1b2c3d", Connection.NETWORK, "192.168.1.77")
        assertEquals(Connection.NETWORK, data.rooms[0].devices[1].connection)
        assertEquals("192.168.1.77", data.rooms[0].devices[1].host)
        // typed in by address again: over the network
        data = RoomsEditor.addUsbDevice(data, "r", info("a8032a1b2c3d"))
        data = RoomsEditor.addDevice(data, "r", "192.168.1.78", info("a8032a1b2c3d"), { "z" })
        assertEquals(Connection.NETWORK, data.rooms[0].devices[1].connection)
    }

    @Test
    fun usbDeviceInAnotherRoomIsRefused() {
        val data = RoomsEditor.addUsbDevice(withRooms("r", "s"), "r", info("a8032a1b2c3d"))
        assertThrows(RoomsEditor.DeviceInOtherRoom::class.java) { RoomsEditor.addUsbDevice(data, "s", info("a8032a1b2c3d")) }
    }

    @Test
    fun usbNeedsAMac() {
        assertThrows(IllegalArgumentException::class.java) { RoomsEditor.addUsbDevice(withRooms("r"), "r", info("")) }
    }

    @Test
    fun finderDoesNotMoveAUsbDeviceToAnAddress() {
        val data = RoomsEditor.addUsbDevice(withRooms("r"), "r", info("a8032a1b2c3d"))
        assertSame(data, RoomsEditor.applyDiscovered(data, mapOf("a8032a1b2c3d" to "192.168.1.9")))
    }
}
