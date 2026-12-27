package de.soerface.raumlicht.wled

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import javax.net.SocketFactory

/** Sockets to a device on a WLED access point: bound to its network, made again when it changes, never unbound. */
class NetworkRouteTest {
    private class FakeRoute : NetworkRoute {
        var network: Int? = 1
        val bound = mutableListOf<Int>()

        override fun socketFactory(): SocketFactory {
            network ?: throw IOException("not connected to the WLED access point")
            return SocketFactory.getDefault()
        }

        override fun bind(socket: DatagramSocket) {
            bound += network ?: throw IOException("not connected to the WLED access point")
        }

        override fun generation(): Any? = network
    }

    private fun receive(r: DatagramSocket): String {
        val buf = ByteArray(64)
        val p = DatagramPacket(buf, buf.size)
        r.receive(p)
        return String(p.data, 0, p.length)
    }

    @Test
    fun udpSocketIsBoundAndMadeAgainWhenTheNetworkChanges() {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { r ->
            r.soTimeout = 2_000
            val route = FakeRoute()
            val sender = UdpPacketSender("127.0.0.1", r.localPort, route)
            sender.send("a".toByteArray())
            sender.send("b".toByteArray())
            assertEquals(listOf(1), route.bound) // one socket while the network stays
            assertEquals("a", receive(r))
            assertEquals("b", receive(r))
            // the AP was lost and came back as another network: a new socket, bound to it
            route.network = 2
            sender.send("c".toByteArray())
            assertEquals(listOf(1, 2), route.bound)
            assertEquals("c", receive(r))
            sender.close()
        }
    }

    @Test
    fun withoutTheNetworkSendingFailsInsteadOfUsingTheDefaultRouting() {
        val route = FakeRoute().apply { network = null }
        val sender = UdpPacketSender("127.0.0.1", 9, route)
        try {
            sender.send(byteArrayOf(1))
            fail("sent without the AP")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("WLED access point"))
        }
        sender.close()
    }

    @Test
    fun httpSocketsComeFromTheNetworkAsItIsNow() {
        val route = FakeRoute()
        val factory = RoutedSocketFactory(route)
        factory.createSocket().close()
        route.network = null
        try {
            factory.createSocket()
            fail("socket without the AP")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("WLED access point"))
        }
    }
}
