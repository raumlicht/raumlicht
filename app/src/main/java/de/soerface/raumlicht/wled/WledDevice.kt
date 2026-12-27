package de.soerface.raumlicht.wled

import kotlinx.coroutines.flow.StateFlow

/**
 * A WLED device: the JSON API for info and power, plus a realtime [LedOutput] for the LEDs.
 * Implemented by [RealWledDevice] and the in-app simulator.
 */
interface WledDevice {
    /** Human readable label, e.g. the host. */
    val label: String

    /**
     * What the LEDs physically show right now, if the device can tell (the simulator can).
     * Null for real hardware: use [LedOutput.lastFrame] instead.
     */
    val displayedLeds: StateFlow<LedFrame>? get() = null

    suspend fun info(): WledInfo
    suspend fun state(): WledState
    suspend fun setOn(on: Boolean): WledState

    /** Opens a realtime stream to the device's LEDs ([rgbw]: 4 channels per LED). Close it when done. */
    fun openOutput(ledCount: Int, rgbw: Boolean = false): LedOutput

    /** The WLED access point (its BSSID) on which the device last confirmed its MAC, if known; see [DeviceIdentity.verifiedBssid]. */
    val verifiedApBssid: String? get() = null

    fun close() {}
}

/**
 * A real WLED device on the network: JSON API over HTTP, LEDs over DDP (UDP 4048). [streamLock]
 * is held while the output streams (a Wi-Fi lock, so phone-side power save causes no gaps).
 * With a [route] (a WLED's own access point) HTTP and DDP go through its network only. With an
 * [identity] every `/json/info` must come from that device (its MAC), and nothing else is sent
 * (power, frames) until one did on the current network.
 */
class RealWledDevice(
    host: String,
    private val streamLock: StreamLock? = null,
    http: okhttp3.OkHttpClient = WledClient.defaultHttpClient,
    private val route: NetworkRoute? = null,
    private val identity: DeviceIdentity? = null,
) : WledDevice {
    private val client = WledClient(host, route?.let { http.routedThrough(it) } ?: http)

    override val label: String = client.baseUrl.host

    override val verifiedApBssid: String? get() = identity?.verifiedBssid

    override suspend fun info(): WledInfo {
        val generation = route?.generation()
        return client.info().also { identity?.verify(it, generation) }
    }

    override suspend fun state(): WledState {
        checkIdentity()
        return client.state()
    }

    override suspend fun setOn(on: Boolean): WledState {
        checkIdentity()
        return client.setOn(on)
    }

    /** Asks the device who it is first if that is not checked on the current network. */
    private suspend fun checkIdentity() {
        if (identity != null && !identity.verified) info()
    }

    override fun openOutput(ledCount: Int, rgbw: Boolean): LedOutput =
        DdpOutput.udp(client.baseUrl.host, ledCount, streamLock = streamLock, rgbw = rgbw, route = route, guard = identity)
}

/**
 * This client with its connections made on [route]'s network (none pooled across networks), and
 * directly to the device: a proxy of the phone's default network is not reachable there.
 */
fun okhttp3.OkHttpClient.routedThrough(route: NetworkRoute): okhttp3.OkHttpClient =
    newBuilder().socketFactory(RoutedSocketFactory(route)).connectionPool(okhttp3.ConnectionPool()).proxy(java.net.Proxy.NO_PROXY).build()
