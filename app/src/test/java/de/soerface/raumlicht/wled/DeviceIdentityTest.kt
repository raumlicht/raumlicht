package de.soerface.raumlicht.wled

import de.soerface.raumlicht.rooms.Mac
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import javax.net.SocketFactory

/**
 * A saved device on a WLED access point is at 4.3.2.1 like every WLED there: only the one with its
 * MAC counts as that device, and only then are frames sent.
 */
class DeviceIdentityTest {
    private fun info(mac: String?, name: String = "WLED") =
        WledInfo(name = name, mac = mac ?: "", brand = "WLED", leds = WledInfo.Leds(count = 30))

    private class FakeRoute : NetworkRoute {
        var network: Int? = 1
        override fun socketFactory(): SocketFactory = SocketFactory.getDefault()
        override fun bind(socket: DatagramSocket) {
            network ?: throw IOException("not connected to the WLED access point")
        }
        override fun generation(): Any? = network
    }

    @Test
    fun macMatch() {
        assertEquals(Mac.Match.SAME, Mac.match("a8032a000001", "A8:03:2A:00:00:01"))
        assertEquals(Mac.Match.OTHER, Mac.match("a8032a000001", "a8032a000002"))
        // the saved device has no MAC yet: taken as it
        assertEquals(Mac.Match.UNKNOWN, Mac.match(null, "a8032a000002"))
        // ... unless the MAC is another saved device's
        assertEquals(Mac.Match.OTHER, Mac.match(null, "a8032a000002", setOf("a8032a000002")))
        // the WLED reports none: cannot tell
        assertEquals(Mac.Match.UNKNOWN, Mac.match("a8032a000001", ""))
    }

    @Test
    fun theSavedDeviceAnswers() {
        val id = DeviceIdentity("a8032a000001", route = FakeRoute())
        assertFalse(id.verified) // nothing sent before it answered
        id.verify(info("a8032a000001"))
        assertTrue(id.verified)
        id.check()
    }

    @Test
    fun anotherDeviceAnswersAndNothingIsSent() {
        val route = FakeRoute()
        val id = DeviceIdentity("a8032a000001", route = route)
        id.verify(info("a8032a000001"))
        try {
            id.verify(info("a8032a000002", "Kitchen"))
            fail("another device taken for the saved one")
        } catch (e: OtherDeviceException) {
            assertEquals("Kitchen", e.name)
            assertEquals("Kitchen", DeviceIdentity.otherName(e.message))
        }
        assertFalse(id.verified)
        try {
            id.check()
            fail("frames for another device")
        } catch (e: OtherDeviceException) {
            assertTrue(e.message!!.startsWith(DeviceIdentity.OTHER_DEVICE))
        }
        // the saved MAC stays
        assertEquals("a8032a000001", id.mac)
        // the right one again
        id.verify(info("a8032a000001"))
        id.check()
    }

    @Test
    fun aDeviceWithoutMacTakesTheFirstOneItReports() {
        val id = DeviceIdentity(null, route = FakeRoute())
        id.verify(info("a8032a000003"))
        assertEquals("a8032a000003", id.mac)
        assertTrue(id.verified)
        // from then on, another WLED is another device
        try {
            id.verify(info("a8032a000004"))
            fail("took a second MAC")
        } catch (_: OtherDeviceException) {
        }
    }

    @Test
    fun aDeviceWithoutMacDoesNotTakeAnotherSavedDevicesMac() {
        val id = DeviceIdentity(null, taken = setOf("a8032a000005"), route = FakeRoute())
        try {
            id.verify(info("a8032a000005"))
            fail("took another saved device's MAC")
        } catch (_: OtherDeviceException) {
        }
        assertNull(id.mac)
    }

    @Test
    fun aNewNetworkIsCheckedAgain() {
        val route = FakeRoute()
        val id = DeviceIdentity("a8032a000001", route = route)
        id.verify(info("a8032a000001"))
        // the phone joined another (or the same, again) access point: unknown who is at 4.3.2.1 now
        route.network = 2
        assertFalse(id.verified)
        id.verify(info("a8032a000001"))
        assertTrue(id.verified)
        // an answer that came over the old network does not count for the new one
        id.verify(info("a8032a000001"), generation = 1)
        assertFalse(id.verified)
    }

    @Test
    fun udpSenderSendsOnlyWhileTheGuardLetsIt() {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { r ->
            r.soTimeout = 2_000
            val route = FakeRoute()
            val id = DeviceIdentity("a8032a000001", route = route)
            val sender = UdpPacketSender("127.0.0.1", r.localPort, route, id)
            try {
                sender.send("a".toByteArray())
                fail("sent before the device was checked")
            } catch (e: IOException) {
                assertEquals(DeviceIdentity.NOT_VERIFIED, e.message)
            }
            id.verify(info("a8032a000001"))
            sender.send("b".toByteArray())
            val buf = ByteArray(8)
            val p = DatagramPacket(buf, buf.size)
            r.receive(p)
            assertEquals("b", String(p.data, 0, p.length))
            sender.close()
        }
    }

    private class WifiRoute : NetworkRoute {
        var generation: RouteGeneration? = RouteGeneration(1, null)
        override fun socketFactory(): SocketFactory = SocketFactory.getDefault()
        override fun bind(socket: DatagramSocket) {
            generation ?: throw IOException("not connected to the WLED access point")
        }
        override fun generation(): Any? = generation
    }

    @Test
    fun everyNewNetworkOrApIsVerifiedAgain() {
        val route = WifiRoute()
        val id = DeviceIdentity("a8032a000001", route = route)
        id.verify(info("a8032a000001"))
        assertTrue(id.verified)
        assertNull(id.verifiedBssid) // Android did not tell the AP
        // Android tells the AP of the same network: verified again before frames go out
        route.generation = RouteGeneration(1, "aa:bb:cc:dd:ee:01")
        assertFalse(id.verified)
        id.verify(info("a8032a000001"))
        assertEquals("aa:bb:cc:dd:ee:01", id.verifiedBssid)
        // roamed to another AP with the same name (same network): not verified there
        route.generation = RouteGeneration(1, "aa:bb:cc:dd:ee:02")
        assertFalse(id.verified)
        assertNull(id.verifiedBssid)
        try {
            id.check()
            fail("sent unverified")
        } catch (e: IOException) {
        }
        // another WLED answers there
        try {
            id.verify(info("a8032a000002"))
            fail("another device taken")
        } catch (e: OtherDeviceException) {
        }
        assertFalse(id.verified)
        // lost, then a new network (onLost -> onAvailable): the right one answers there
        route.generation = null
        assertFalse(id.verified)
        route.generation = RouteGeneration(2, "aa:bb:cc:dd:ee:01")
        assertFalse(id.verified)
        id.verify(info("a8032a000001"))
        assertTrue(id.verified)
        // back on the first network's handle: a new verification again
        route.generation = RouteGeneration(1, "aa:bb:cc:dd:ee:01")
        assertFalse(id.verified)
    }
}
