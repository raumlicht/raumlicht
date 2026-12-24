package de.soerface.raumlicht.wled.sim

import de.soerface.raumlicht.wled.Ddp
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException

/**
 * Listens for DDP packets on a UDP socket, like WLED does on port 4048, and hands every decoded
 * packet to [onPacket] (on the receiver's own thread). Binds to the loopback interface on a free
 * port by default, so the real [de.soerface.raumlicht.wled.DdpOutput] can stream to the simulator.
 */
class DdpUdpReceiver(
    port: Int = 0,
    bindAddress: InetAddress = InetAddress.getLoopbackAddress(),
    private val onPacket: (Ddp.Packet) -> Unit,
) : Closeable {
    private val socket = DatagramSocket(null).apply {
        reuseAddress = true
        bind(InetSocketAddress(bindAddress, port))
    }

    /** The port actually bound (useful with port 0). */
    val port: Int = socket.localPort
    val address: InetAddress = bindAddress

    private val thread = Thread({
        val buf = ByteArray(2048)
        val packet = DatagramPacket(buf, buf.size)
        while (!socket.isClosed) {
            try {
                packet.setData(buf, 0, buf.size)
                socket.receive(packet)
                Ddp.decode(buf, packet.length)?.let(onPacket)
            } catch (_: SocketException) {
                break // closed
            }
        }
    }, "DdpUdpReceiver:$port").apply {
        isDaemon = true
        start()
    }

    /** Closes the socket; the receiver thread ends on its own (no join, safe on the main thread). */
    override fun close() {
        socket.close()
    }
}
