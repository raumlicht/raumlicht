package de.soerface.raumlicht.discovery

import de.soerface.raumlicht.wled.NetworkRoute
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory

/** The finder's probe never sends 4.3.2.x (mDNS hits, node lists) through the default routing. */
class HttpWledProbeApTest {
    /** Counts the sockets asked for and refuses them (nothing leaves the test). */
    private class Refusing : SocketFactory() {
        var asked = 0
        private fun no(): Socket {
            asked++
            throw IOException("refused")
        }
        override fun createSocket(): Socket = no()
        override fun createSocket(host: String?, port: Int): Socket = no()
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = no()
        override fun createSocket(host: InetAddress?, port: Int): Socket = no()
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = no()
    }

    private class Ap(val sockets: Refusing) : NetworkRoute {
        override fun socketFactory(): SocketFactory = sockets
        override fun bind(socket: DatagramSocket) = throw IOException("not connected to the WLED access point")
        override fun generation(): Any? = 1
    }

    @Test
    fun apAddressesGoThroughTheApOnly() = runBlocking {
        val default = Refusing()
        val ap = Refusing()
        val probe = HttpWledProbe(OkHttpClient.Builder().socketFactory(default).retryOnConnectionFailure(false).build()).withAp(Ap(ap))
        assertNull(probe.info("4.3.2.1"))
        assertTrue(probe.nodes("4.3.2.1").isEmpty())
        assertEquals(0, default.asked)
        assertTrue(ap.asked > 0)
        // anything else: the default routing (or the probe's own network)
        val before = ap.asked
        assertNull(probe.info("192.0.2.10"))
        assertTrue(default.asked > 0)
        assertEquals(before, ap.asked)
    }
}
