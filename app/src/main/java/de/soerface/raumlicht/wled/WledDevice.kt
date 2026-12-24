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

    fun close() {}
}

/**
 * A real WLED device on the network: JSON API over HTTP, LEDs over DDP (UDP 4048). [streamLock]
 * is held while the output streams (a Wi-Fi lock, so phone-side power save causes no gaps).
 */
class RealWledDevice(host: String, private val streamLock: StreamLock? = null, http: okhttp3.OkHttpClient = WledClient.defaultHttpClient) : WledDevice {
    private val client = WledClient(host, http)

    override val label: String = client.baseUrl.host

    override suspend fun info(): WledInfo = client.info()
    override suspend fun state(): WledState = client.state()
    override suspend fun setOn(on: Boolean): WledState = client.setOn(on)

    override fun openOutput(ledCount: Int, rgbw: Boolean): LedOutput =
        DdpOutput.udp(client.baseUrl.host, ledCount, streamLock = streamLock, rgbw = rgbw)
}
