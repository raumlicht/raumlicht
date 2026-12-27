package de.soerface.raumlicht.usb

import de.soerface.raumlicht.wled.LedOutput
import de.soerface.raumlicht.wled.WledDevice
import de.soerface.raumlicht.wled.WledInfo
import de.soerface.raumlicht.wled.WledState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * A WLED on a USB cable, identified by its [mac]: the JSON API over serial ([SerialWledLink]),
 * the LEDs as Adalight ([SerialLedOutput]). Unplugged, every call fails ("USB: WLED not
 * connected") and the output backs off; plugged in again, the hub finds it and both work again.
 */
class UsbWledDevice(val mac: String, private val hub: UsbHub) : WledDevice {
    override val label: String = "USB"

    /** The USB link state: plugged in and WLED found on it (a ready link). */
    val linked: Boolean get() = hub.link(mac) != null

    override suspend fun info(): WledInfo = hub.call(mac) { it.info() }
    override suspend fun state(): WledState = hub.call(mac) { it.state() }
    override suspend fun setOn(on: Boolean): WledState = hub.call(mac) { it.setOn(on) }

    /** Adalight has no white channel: [rgbw] strips get RGB (WLED's auto-white makes the white). */
    override fun openOutput(ledCount: Int, rgbw: Boolean): LedOutput =
        SerialLedOutput(ledCount, hub.sink(mac), CoroutineScope(SupervisorJob() + Dispatchers.IO))
}
