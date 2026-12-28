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
    fun aSearchOnTheApKeepsTheHomeAddress() {
        val home = RoomsEditor.addDevice(room(), "r1", "192.168.1.30", info("a8032a000001"), newId)
        // a WLED with both its Wi-Fi and its AP, found on the AP: still the home address
        assertSame(home, RoomsEditor.applyDiscovered(home, mapOf("a8032a000001" to "4.3.2.1"), mapOf("a8032a000001" to ApLink("WLED-AP", "secret99"))))
        // the user's "use via its access point" (finder): setConnection with the AP
        val d = RoomsEditor.setConnection(home, "a8032a000001", Connection.NETWORK, "4.3.2.1", ApLink("WLED-AP", "secret99")).room("r1")!!.devices.single()
        assertEquals("4.3.2.1", d.host)
        assertTrue(d.viaAp)
    }

    @Test
    fun finderSeesTheDeviceOnTheApAndBackOnTheLan() {
        var data = RoomsEditor.addDevice(room(), "r1", "4.3.2.1", info("a8032a000001"), newId, ap = ApLink("WLED-AP"))
        // seen on its AP with the password that got the phone in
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

    private fun info(mac: String, count: Int, name: String) =
        WledInfo(name = name, mac = mac, brand = "WLED", leds = WledInfo.Leds(count = count))

    @Test
    fun anotherWledOnTheApLeavesTheSavedDeviceAsItIs() {
        var data = RoomsEditor.addDevice(room(), "r1", "4.3.2.1", info("a8032a000001"), newId, ap = ApLink("WLED-AP"))
        val id = data.room("r1")!!.devices.single().id
        // the phone is on another WLED's AP: its LED count and name must not end up here (calibration)
        assertSame(data, RoomsEditor.updateFromInfo(data, id, info("a8032a000002", 300, "Kitchen")))
        // the saved one: updated
        data = RoomsEditor.updateFromInfo(data, id, info("a8032a000001", 60, "Shelf"))
        assertEquals(60, data.room("r1")!!.devices.single().ledCount)
    }

    @Test
    fun aDeviceWithoutMacOnTheApTakesTheFirstOneUnlessItIsAnotherSavedDevices() {
        var data = RoomsEditor.addDevice(room(), "r1", "192.168.1.30", info("a8032a000009"), newId)
        data = RoomsEditor.addDevice(data, "r1", "4.3.2.1", null, newId, ap = ApLink("WLED-AP"))
        val id = data.room("r1")!!.devices[1].id
        assertNull(data.room("r1")!!.devices[1].knownMac)
        // the WLED at 4.3.2.1 is the other saved device: not taken
        assertSame(data, RoomsEditor.updateFromInfo(data, id, info("a8032a000009", 10, "Other")))
        data = RoomsEditor.updateFromInfo(data, id, info("a8032a000003", 40, "Desk"))
        assertEquals("a8032a000003", data.room("r1")!!.devices[1].knownMac)
    }

    @Test
    fun theWledFoundOnTheApIsTheSavedDeviceWithItsMac() {
        var data = RoomsEditor.addDevice(room(), "r1", "4.3.2.1", info("a8032a000001"), newId, ap = ApLink("WLED-AP"))
        // the same WLED: that device (no second entry is offered)
        assertEquals("a8032a000001", data.savedAs("A8:03:2A:00:00:01", "4.3.2.1")!!.second.id)
        // another WLED on another AP at the same address: not saved
        assertNull(data.savedAs("a8032a000002", "4.3.2.1"))
        // adding it by MAC again updates the saved device instead of adding one
        data = RoomsEditor.addDevice(data, "r1", "4.3.2.1", info("a8032a000001"), newId, ap = ApLink("WLED-AP", "secret99"))
        assertEquals(1, data.room("r1")!!.devices.size)
        assertEquals("secret99", data.room("r1")!!.devices.single().ap?.password)
    }

    @Test
    fun anIdThatOnlyLooksLikeAMacIsNone() {
        // migrated from the single-device app: "host-192.168.100.200" has 12 digits
        val d = RoomDevice(id = "host-192.168.100.200", host = "192.168.100.200")
        assertNull(d.knownMac)
        assertEquals("a8032a000001", RoomDevice(id = "a8032a000001", host = "4.3.2.1").knownMac)
    }

    @Test
    fun switchedFromUsbToTheNetworkKeepsAnApOnlyOnTheAp() {
        var data = RoomsEditor.addDevice(room(), "r1", "4.3.2.1", info("a8032a000001"), newId, ap = ApLink("WLED-AP", "secret99"))
        data = RoomsEditor.addUsbDevice(data, "r1", info("a8032a000001"))
        // found on the home Wi-Fi, "use over network": a normal device again (not bound to an AP)
        var d = RoomsEditor.setConnection(data, "a8032a000001", Connection.NETWORK, "192.168.1.30").room("r1")!!.devices.single()
        assertNull(d.ap)
        assertFalse(d.viaAp)
        // found on its AP instead: the AP it was found on
        d = RoomsEditor.setConnection(data, "a8032a000001", Connection.NETWORK, "4.3.2.1", ApLink("Kitchen")).room("r1")!!.devices.single()
        assertEquals(ApLink("Kitchen"), d.ap)
        assertTrue(d.viaAp)
        // back to the network without a new address: what it knew stays
        d = RoomsEditor.setConnection(data, "a8032a000001", Connection.NETWORK).room("r1")!!.devices.single()
        assertEquals(ApLink("WLED-AP", "secret99"), d.ap)
    }

    @Test
    fun confirmedApBssidIsRemembered() {
        var data = RoomsEditor.addDevice(room(), "r1", "4.3.2.1", info("a8032a000001"), newId, ap = ApLink("WLED-AP", "wled1234"))
        data = RoomsEditor.setApBssid(data, "a8032a000001", "AA:BB:CC:DD:EE:01")
        assertEquals(ApLink("WLED-AP", "wled1234", bssid = "aa:bb:cc:dd:ee:01"), data.room("r1")!!.devices.single().ap)
        // redacted, unknown or the same: nothing changes
        assertSame(data, RoomsEditor.setApBssid(data, "a8032a000001", "02:00:00:00:00:00"))
        assertSame(data, RoomsEditor.setApBssid(data, "a8032a000001", null))
        assertSame(data, RoomsEditor.setApBssid(data, "a8032a000001", "aa:bb:cc:dd:ee:01"))
        // saved and read back
        val back = json.decodeFromString(RoomsData.serializer(), json.encodeToString(RoomsData.serializer(), data))
        assertEquals("aa:bb:cc:dd:ee:01", back.room("r1")!!.devices.single().ap?.bssid)
        // the finder sees it on its AP again with the same name: kept
        val seen = RoomsEditor.applyDiscovered(data, mapOf("a8032a000001" to "4.3.2.1"), mapOf("a8032a000001" to ApLink("WLED-AP")))
        assertEquals("aa:bb:cc:dd:ee:01", seen.room("r1")!!.devices.single().ap?.bssid)
        // ... renamed: forgotten
        val renamed = RoomsEditor.applyDiscovered(data, mapOf("a8032a000001" to "4.3.2.1"), mapOf("a8032a000001" to ApLink("Kitchen")))
        assertNull(renamed.room("r1")!!.devices.single().ap?.bssid)
    }

    @Test
    fun noBssidForADeviceOnANormalNetwork() {
        val data = RoomsEditor.addDevice(room(), "r1", "192.168.1.30", info("a8032a000001"), newId)
        assertSame(data, RoomsEditor.setApBssid(data, "a8032a000001", "aa:bb:cc:dd:ee:01"))
    }

    @Test
    fun aPasswordTypedForAnotherApDoesNotReplaceTheSavedOne() {
        // device B saved with its AP's password
        val data = RoomsEditor.addDevice(room(), "r1", "4.3.2.1", info("a8032a00000b"), newId, ap = ApLink("WLED-B", "passwordB"))
        val old = data.room("r1")!!.devices.single().ap
        val configB = de.soerface.raumlicht.discovery.WledAp.ApConfig("WLED-B", open = false)
        // the finder connected to AP A with password A earlier (or it was mistyped); now the phone
        // is on B through the room's request (password B), or B was joined in the system settings
        val roomRequest = de.soerface.raumlicht.discovery.WledAp.requestFor(old)
        for (connected in listOf(roomRequest, null)) {
            val creds = de.soerface.raumlicht.discovery.WledAp.credentials(connected)
            val link = de.soerface.raumlicht.discovery.WledAp.linkFor(configB, "WLED-B", creds?.first, creds?.second, old)
            assertEquals("passwordB", link.password)
            val seen = RoomsEditor.applyDiscovered(data, mapOf("a8032a00000b" to "4.3.2.1"), mapOf("a8032a00000b" to link))
            assertEquals("passwordB", seen.room("r1")!!.devices.single().ap?.password)
        }
        // what happened before: the finder's typed password was taken for whatever AP was there
        val typedForA = de.soerface.raumlicht.discovery.WledAp.linkFor(configB, "WLED-B", "passwordA", false, old)
        assertEquals("passwordA", typedForA.password)
    }

    @Test
    fun onTheHomeNetworkAnotherMacAtTheAddressIsTheDevice() {
        // an ESP swapped at the same IP: MAC, LED count and name are updated, as before
        val data = RoomsEditor.addDevice(room(), "r1", "192.168.1.30", info("a8032a000001"), newId)
        val updated = RoomsEditor.updateFromInfo(data, "a8032a000001", info("a8032a000002", 120, "New ESP"))
        val d = updated.room("r1")!!.devices.single()
        assertEquals("a8032a000002", d.mac)
        assertEquals(120, d.ledCount)
        assertEquals("New ESP", d.wledName)
    }
}
