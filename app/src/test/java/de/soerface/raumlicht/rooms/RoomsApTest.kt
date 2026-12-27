package de.soerface.raumlicht.rooms

import de.soerface.raumlicht.wled.WledInfo
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Devices reached on a WLED's own access point: what is remembered of it. */
class RoomsApTest {
    private fun info(mac: String) = WledInfo(name = "WLED", mac = mac, brand = "WLED", leds = WledInfo.Leds(count = 30))
    private var ids = 0
    private val newId = { "id${++ids}" }
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun room(): RoomsData = RoomsEditor.createRoom(RoomsData(), "r1", null)

    @Test
    fun addedOnTheApRemembersIt() {
        val ap = ApLink("WLED-AP", "wled1234")
        val data = RoomsEditor.addDevice(room(), "r1", "4.3.2.1", info("a8032a000001"), newId, ap = ap)
        val d = data.room("r1")!!.devices.single()
        assertEquals(ap, d.ap)
        assertTrue(d.viaAp)
    }

    @Test
    fun addedAgainByItsLanAddressForgetsTheAp() {
        var data = RoomsEditor.addDevice(room(), "r1", "4.3.2.1", info("a8032a000001"), newId, ap = ApLink("WLED-AP"))
        data = RoomsEditor.addDevice(data, "r1", "192.168.1.30", info("a8032a000001"), newId)
        val d = data.room("r1")!!.devices.single()
        assertNull(d.ap)
        assertFalse(d.viaAp)
    }

    @Test
    fun anAddressOnTheApSubnetIsAlwaysRoutedThere() {
        // typed in by hand, AP not known: still never sent through the default routing
        assertTrue(RoomDevice(id = "x", host = "4.3.2.1").viaAp)
        assertFalse(RoomDevice(id = "x", host = "192.168.1.5").viaAp)
        assertFalse(RoomDevice(id = "x", host = "4.3.2.1", connection = Connection.USB).viaAp)
        assertFalse(RoomDevice(id = "x", host = "4.3.2.1", simulated = true).viaAp)
    }

    @Test
    fun finderSeesTheDeviceOnTheApAndBackOnTheLan() {
        var data = RoomsEditor.addDevice(room(), "r1", "192.168.1.30", info("a8032a000001"), newId)
        // the WLED lost its Wi-Fi and opened its AP: found there
        data = RoomsEditor.applyDiscovered(data, mapOf("a8032a000001" to "4.3.2.1"), mapOf("a8032a000001" to ApLink("WLED-AP", "secret99")))
        var d = data.room("r1")!!.devices.single()
        assertEquals("4.3.2.1", d.host)
        assertEquals(ApLink("WLED-AP", "secret99"), d.ap)
        // seen on the AP again, the name known but no password: the saved password stays
        data = RoomsEditor.applyDiscovered(data, mapOf("a8032a000001" to "4.3.2.1"), mapOf("a8032a000001" to ApLink("WLED-AP")))
        assertEquals(ApLink("WLED-AP", "secret99"), data.room("r1")!!.devices.single().ap)
        // nothing new: same instance
        assertSame(data, RoomsEditor.applyDiscovered(data, mapOf("a8032a000001" to "4.3.2.1"), mapOf("a8032a000001" to ApLink("WLED-AP"))))
        // back on the home Wi-Fi: the AP is forgotten
        data = RoomsEditor.applyDiscovered(data, mapOf("a8032a000001" to "192.168.1.31"))
        d = data.room("r1")!!.devices.single()
        assertEquals("192.168.1.31", d.host)
        assertNull(d.ap)
    }

    @Test
    fun anOpenApKeepsNoPassword() {
        var data = RoomsEditor.addDevice(room(), "r1", "4.3.2.1", info("a8032a000001"), newId, ap = ApLink("WLED-AP", "wled1234"))
        data = RoomsEditor.applyDiscovered(data, mapOf("a8032a000001" to "4.3.2.1"), mapOf("a8032a000001" to ApLink("WLED-AP", open = true)))
        assertEquals(ApLink("WLED-AP", null, open = true), data.room("r1")!!.devices.single().ap)
    }

    @Test
    fun apIsSavedAndOldFilesStillLoad() {
        val data = RoomsEditor.addDevice(room(), "r1", "4.3.2.1", info("a8032a000001"), newId, ap = ApLink("Kitchen", "secret99"))
        val text = json.encodeToString(RoomsData.serializer(), data)
        assertEquals(data, json.decodeFromString(RoomsData.serializer(), text))
        // rooms.json from before: no "ap"
        val old = """{"rooms":[{"id":"r1","devices":[{"id":"a8032a000001","host":"192.168.1.30","mac":"a8032a000001","ledCount":30}]}]}"""
        assertNull(json.decodeFromString(RoomsData.serializer(), old).rooms[0].devices[0].ap)
    }
}
