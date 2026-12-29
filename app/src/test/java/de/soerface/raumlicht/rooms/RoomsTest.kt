package de.soerface.raumlicht.rooms

import de.soerface.raumlicht.calibration.LedMap
import de.soerface.raumlicht.calibration.MappedLed
import de.soerface.raumlicht.data.LedMapRepository
import de.soerface.raumlicht.wled.WledInfo
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RoomsTest {
    private fun info(mac: String, count: Int = 139, name: String = "WLED", rgbw: Boolean = false) =
        WledInfo(name = name, mac = mac, brand = "WLED", leds = WledInfo.Leds(count = count, rgbw = rgbw))

    private var ids = 0
    private val newId = { "id${++ids}" }

    @Test
    fun migrationMakesTheOldHostTheFirstRoomWithItsOldStorageKey() {
        val data = RoomsMigration.fromLegacyHost(" 192.168.1.50 ")
        assertEquals(1, data.rooms.size)
        val room = data.rooms[0]
        assertEquals(room.id, data.currentRoomId)
        assertEquals("192.168.1.50", room.storageKey) // ledmaps/192.168.1.50.json etc. stay valid
        assertEquals(listOf("192.168.1.50"), room.devices.map { it.host })
        assertEquals("Room 1", room.label(0))
        assertTrue(RoomsMigration.fromLegacyHost("").rooms.isEmpty())
        assertTrue(RoomsMigration.fromLegacyHost(null).rooms.isEmpty())
    }

    @Test
    fun migratedRoomKeepsItsMapFileName() {
        val data = RoomsMigration.fromLegacyHost("wled.local")
        // the single-device app stored ledmaps/<fileName(host)>.json
        assertEquals(LedMapRepository.fileName("wled.local"), LedMapRepository.fileName(data.rooms[0].storageKey))
    }

    @Test
    fun legacyMapIsUsedAsIsInTheMigratedRoom() {
        val data = RoomsMigration.fromLegacyHost("10.0.0.2")
        val d = RoomsEditor.updateFromInfo(data, data.rooms[0].devices[0].id, info("a8032a000001", 139))
        val map = map(139) // made by the single-device app: no segments
        val adapted = RoomMaps.adapt(map, d.rooms[0].addressing)
        assertSame(map, adapted)
        // paint of the single-device app as well
        val colors = List(139) { it }
        assertEquals(colors, RoomMaps.adaptColors(colors, null, d.rooms[0].addressing)!!.toList())
    }

    @Test
    fun deviceAnsweringOnceGetsMacLedCountAndRgbw() {
        var data = RoomsMigration.fromLegacyHost("10.0.0.2")
        val id = data.rooms[0].devices[0].id
        data = RoomsEditor.updateFromInfo(data, id, info("A8:03:2A:00:00:01", 139, "Shelf", rgbw = true))
        val d = data.rooms[0].devices[0]
        assertEquals("a8032a000001", d.mac)
        assertEquals(139, d.ledCount)
        assertTrue(d.rgbw)
        assertEquals("Shelf", d.label)
        assertEquals(id, d.id) // the id stays
        // same answer again: unchanged instance (no save)
        assertSame(data, RoomsEditor.updateFromInfo(data, id, info("A8:03:2A:00:00:01", 139, "Shelf", rgbw = true)))
    }

    @Test
    fun addingTheSameMacTwiceUpdatesTheAddressInsteadOfAddingAnEntry() {
        var data = RoomsEditor.createRoom(RoomsData(), "r1", "Living room")
        data = RoomsEditor.addDevice(data, "r1", "192.168.1.20", info("a8032a000001"), newId)
        data = RoomsEditor.addDevice(data, "r1", "192.168.1.33", info("a8032a000001"), newId)
        val devices = data.room("r1")!!.devices
        assertEquals(1, devices.size)
        assertEquals("192.168.1.33", devices[0].host)
        assertEquals("a8032a000001", devices[0].id)
    }

    @Test
    fun aDeviceBelongsToOneRoomOnly() {
        var data = RoomsEditor.createRoom(RoomsData(), "r1", null)
        data = RoomsEditor.createRoom(data, "r2", "Kitchen")
        data = RoomsEditor.addDevice(data, "r1", "192.168.1.20", info("a8032a000001"), newId)
        try {
            RoomsEditor.addDevice(data, "r2", "192.168.1.20", info("a8032a000001"), newId)
            fail("expected DeviceInOtherRoom")
        } catch (e: RoomsEditor.DeviceInOtherRoom) {
            assertEquals("r1", e.room.id)
        }
    }

    @Test
    fun devicesWithoutMacAreMatchedByHostWithinTheRoom() {
        var data = RoomsEditor.createRoom(RoomsData(), "r1", null)
        data = RoomsEditor.addDevice(data, "r1", "wled.local", null, newId)
        data = RoomsEditor.addDevice(data, "r1", "wled.local", null, newId)
        assertEquals(1, data.room("r1")!!.devices.size)
        data = RoomsEditor.addDevice(data, "r1", "other.local", null, newId)
        assertEquals(listOf("id1", "id2"), data.room("r1")!!.devices.map { it.id })
    }

    @Test
    fun finderUpdatesTheAddressOfAKnownMac() {
        var data = RoomsEditor.createRoom(RoomsData(), "r1", null)
        data = RoomsEditor.addDevice(data, "r1", "192.168.1.20", info("a8032a000001"), newId)
        data = RoomsEditor.addDevice(data, "r1", "192.168.1.21", info("a8032a000002"), newId)
        val updated = RoomsEditor.applyDiscovered(data, mapOf("a8032a000001" to "192.168.1.77", "ffffffffff01" to "192.168.1.9"))
        assertEquals(listOf("192.168.1.77", "192.168.1.21"), updated.room("r1")!!.devices.map { it.host })
        // nothing new: same instance
        assertSame(updated, RoomsEditor.applyDiscovered(updated, mapOf("a8032a000001" to "192.168.1.77")))
    }

    @Test
    fun manuallyAddedDeviceIsFoundByItsLaterLearnedMac() {
        var data = RoomsEditor.createRoom(RoomsData(), "r1", null)
        data = RoomsEditor.addDevice(data, "r1", "192.168.1.20", null, newId)
        val id = data.room("r1")!!.devices[0].id
        data = RoomsEditor.updateFromInfo(data, id, info("a8032a000005"))
        data = RoomsEditor.applyDiscovered(data, mapOf("a8032a000005" to "192.168.1.40"))
        assertEquals("192.168.1.40", data.room("r1")!!.devices[0].host)
        assertEquals(id, data.findByMac("A8-03-2A-00-00-05")!!.second.id)
    }

    @Test
    fun renameMoveRemoveAndDeleteRoom() {
        var data = RoomsEditor.createRoom(RoomsData(), "r1", "  ")
        assertNull(data.room("r1")!!.name)
        data = RoomsEditor.renameRoom(data, "r1", "Hall")
        assertEquals("Hall", data.room("r1")!!.label(0))
        data = RoomsEditor.addDevice(data, "r1", "a", info("000000000001"), newId)
        data = RoomsEditor.addDevice(data, "r1", "b", info("000000000002"), newId)
        data = RoomsEditor.renameDevice(data, "000000000002", "Window")
        data = RoomsEditor.moveDevice(data, "000000000002", -1)
        assertEquals(listOf("Window", "WLED"), data.room("r1")!!.devices.map { it.label })
        data = RoomsEditor.removeDevice(data, "000000000001")
        assertEquals(1, data.room("r1")!!.devices.size)
        data = RoomsEditor.select(data, "r1")
        data = RoomsEditor.deleteRoom(data, "r1")
        assertTrue(data.rooms.isEmpty())
        assertNull(data.currentRoomId)
    }

    @Test
    fun macNormalization() {
        assertEquals("a8032a1b2c3d", Mac.normalize("A8:03:2A:1B:2C:3D"))
        assertEquals("a8032a1b2c3d", Mac.normalize("a8032a1b2c3d"))
        assertNull(Mac.normalize("000000000000"))
        assertNull(Mac.normalize(""))
        assertNull(Mac.normalize("a8032a"))
        assertEquals("a8:03:2a:1b:2c:3d", Mac.pretty("a8032a1b2c3d"))
    }

    @Test
    fun roomsDataRoundTripsThroughJson() {
        var data = RoomsEditor.createRoom(RoomsData(), "r1", "Hall")
        data = RoomsEditor.addDevice(data, "r1", "192.168.1.20", info("a8032a000001", 60, rgbw = true), newId)
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val back = json.decodeFromString(RoomsData.serializer(), json.encodeToString(RoomsData.serializer(), data))
        assertEquals(data, back)
    }

    // ---- addressing ----

    private fun addressing(vararg counts: Pair<String, Int>) = RoomAddressing(counts.map { MapSegment(it.first, it.second) })

    @Test
    fun globalIndexMapsToDeviceAndLocalIndex() {
        val a = addressing("A" to 139, "B" to 0, "C" to 60, "D" to 10)
        assertEquals(209, a.total)
        assertEquals(0 to 0, a.local(0))
        assertEquals(0 to 138, a.local(138))
        assertEquals(2 to 0, a.local(139)) // B is empty
        assertEquals(2 to 59, a.local(198))
        assertEquals(3 to 9, a.local(208))
        assertEquals(-1, a.deviceOf(209))
        assertEquals(199, a.global(3, 0))
        assertEquals(setOf(139, 199), a.breaks)
        for (g in 0 until a.total) {
            val (d, l) = a.local(g)
            assertEquals(g, a.global(d, l))
        }
    }

    private fun map(n: Int, segments: List<MapSegment>? = null) = LedMap(
        ledCount = n, imageWidth = 640, imageHeight = 480,
        leds = List(n) { MappedLed(it, it.toFloat(), 2f * it, 1f, false) },
        segments = segments,
    )

    @Test
    fun roomMapFollowsReorderedAndRemovedDevices() {
        val saved = addressing("A" to 3, "B" to 2, "C" to 4)
        val m = map(9, saved.segments)
        // B first, C removed
        val now = addressing("B" to 2, "A" to 3)
        val adapted = RoomMaps.adapt(m, now)!!
        assertEquals(5, adapted.ledCount)
        assertEquals(listOf(3f, 4f, 0f, 1f, 2f), adapted.leds.map { it.x })
        assertEquals((0 until 5).toList(), adapted.leds.map { it.index })
        assertEquals(now.segments, adapted.segments)
    }

    @Test
    fun roomMapWithoutANewDeviceIsNotUsable() {
        val m = map(5, addressing("A" to 3, "B" to 2).segments)
        assertNull(RoomMaps.adapt(m, addressing("A" to 3, "B" to 2, "N" to 7)))
        // LED count of B changed
        assertNull(RoomMaps.adapt(m, addressing("A" to 3, "B" to 5)))
        // a legacy map only fits a one-device room
        assertNull(RoomMaps.adapt(map(5), addressing("A" to 3, "B" to 2)))
    }

    @Test
    fun paintedColoursOfNewDevicesAreOff() {
        val colors = listOf(1, 2, 3, 4, 5)
        val out = RoomMaps.adaptColors(colors, addressing("A" to 3, "B" to 2).segments, addressing("B" to 2, "N" to 2, "A" to 3))!!
        assertArrayEquals(intArrayOf(4, 5, 0, 0, 1, 2, 3), out)
    }

    @Test
    fun subsetIsOneDevicesPartOfTheRoomMap() {
        val a = addressing("A" to 3, "B" to 2)
        val sub = RoomMaps.subset(map(5, a.segments), a, 1)
        assertEquals(2, sub.ledCount)
        assertEquals(listOf(3f, 4f), sub.leds.map { it.x })
        assertEquals(listOf(0, 1), sub.leds.map { it.index })
    }

    private fun device(host: String, mac: String, usb: Boolean = false) = RoomsEditor.NewDevice(host, info(mac), usb)

    @Test
    fun `adding several strips creates the room once and keeps their order`() {
        val a = RoomsEditor.addAll(RoomsData(), "r9", "Attic", listOf(device("192.168.1.31", "a8032a000031"), device("192.168.1.30", "a8032a000030"), device("USB", "a8032a000032", usb = true)), newId)
        val room = a.data.rooms.single()
        assertEquals("Attic", room.name)
        assertEquals(listOf("a8032a000031", "a8032a000030", "a8032a000032"), room.devices.map { it.id })
        assertEquals(listOf(false, false, true), room.devices.map { it.usb })
        assertEquals(3, a.names.size)
        assertTrue(a.elsewhere.isEmpty())
    }

    @Test
    fun `a strip of another room is reported, the others are added`() {
        var data = RoomsEditor.createRoom(RoomsData(), "r1", "Kitchen")
        data = RoomsEditor.addDevice(data, "r1", "192.168.1.30", info("a8032a000030"), newId)
        val a = RoomsEditor.addAll(data, "r2", null, listOf(device("192.168.1.30", "a8032a000030"), device("192.168.1.31", "a8032a000031")), newId)
        assertEquals(listOf("Kitchen"), a.elsewhere.map { it.room.name })
        assertEquals(listOf("a8032a000031"), a.data.room("r2")!!.devices.map { it.id })
        assertEquals(1, a.data.room("r1")!!.devices.size)
    }

    @Test
    fun `nothing to add leaves no empty room behind`() {
        var data = RoomsEditor.createRoom(RoomsData(), "r1", "Kitchen")
        data = RoomsEditor.addDevice(data, "r1", "192.168.1.30", info("a8032a000030"), newId)
        val a = RoomsEditor.addAll(data, "r2", "Attic", listOf(device("192.168.1.30", "a8032a000030")), newId)
        assertEquals(data, a.data)
        assertTrue(a.names.isEmpty())
    }
}
