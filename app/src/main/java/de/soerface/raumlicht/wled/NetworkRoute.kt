package de.soerface.raumlicht.wled

import java.io.IOException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory

/**
 * The network a device is reached on, when it is not the default routing (a WLED's own access
 * point, which has no internet). Its sockets are bound to it; while it is not there, they fail
 * with an [IOException] (they must not go out through the default routing instead).
 */
interface NetworkRoute {
    /** The current network's sockets, or throws [IOException] if it is not connected. */
    @Throws(IOException::class)
    fun socketFactory(): SocketFactory

    /** Binds [socket] to the current network, or throws [IOException] if it is not connected. */
    @Throws(IOException::class)
    fun bind(socket: DatagramSocket)

    /** Changes when the network does (a socket bound before must be made again); null while there is none. */
    fun generation(): Any?
}

/**
 * A [NetworkRoute.generation] of a Wi-Fi: Android's network ([handle]) and, if known, the access
 * point it is on ([bssid]). Several WLEDs can open an AP with the same name and password; Android
 * may switch between them as a new network or (roaming) within the same one: either way the
 * generation changes, so a device must be verified again ([DeviceIdentity]).
 */
data class RouteGeneration(val handle: Long, val bssid: String?)

/**
 * A [SocketFactory] for OkHttp that makes each socket on the [route]'s network as it is then:
 * a client built once keeps working when the network is lost and comes back.
 */
class RoutedSocketFactory(private val route: NetworkRoute) : SocketFactory() {
    override fun createSocket(): Socket = route.socketFactory().createSocket()
    override fun createSocket(host: String?, port: Int): Socket = route.socketFactory().createSocket(host, port)
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        route.socketFactory().createSocket(host, port, localHost, localPort)
    override fun createSocket(host: InetAddress?, port: Int): Socket = route.socketFactory().createSocket(host, port)
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        route.socketFactory().createSocket(address, port, localAddress, localPort)
}
