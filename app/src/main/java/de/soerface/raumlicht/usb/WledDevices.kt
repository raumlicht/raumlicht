package de.soerface.raumlicht.usb

import android.content.Context
import de.soerface.raumlicht.rooms.RoomDevice
import de.soerface.raumlicht.wled.RealWledDevice
import de.soerface.raumlicht.wled.StreamLock
import de.soerface.raumlicht.wled.WledDevice

/** The [WledDevice] of a saved device: over the network (HTTP + DDP) or over USB (serial). */
object WledDevices {
    fun create(context: Context, d: RoomDevice, streamLock: StreamLock? = null): WledDevice =
        if (d.usb) UsbWledDevice(d.mac ?: d.id, UsbWled.get(context).hub)
        else RealWledDevice(d.host, streamLock)
}
