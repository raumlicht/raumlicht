package de.soerface.raumlicht.usb

import android.content.Context
import de.soerface.raumlicht.discovery.ApRoute
import de.soerface.raumlicht.discovery.WledApConnector
import de.soerface.raumlicht.rooms.RoomDevice
import de.soerface.raumlicht.wled.RealWledDevice
import de.soerface.raumlicht.wled.StreamLock
import de.soerface.raumlicht.wled.WledDevice

/**
 * The [WledDevice] of a saved device: over the network (HTTP + DDP), over a WLED's own access
 * point (the same, bound to that Wi-Fi) or over USB (serial).
 */
object WledDevices {
    fun create(context: Context, d: RoomDevice, streamLock: StreamLock? = null): WledDevice = when {
        d.usb -> UsbWledDevice(d.mac ?: d.id, UsbWled.get(context).hub)
        d.viaAp -> RealWledDevice(d.host, streamLock, route = ApRoute(WledApConnector.get(context), d.ap))
        else -> RealWledDevice(d.host, streamLock)
    }
}
