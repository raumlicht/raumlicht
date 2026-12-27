package de.soerface.raumlicht.usb

import android.content.Context
import de.soerface.raumlicht.discovery.ApRoute
import de.soerface.raumlicht.discovery.WledApConnector
import de.soerface.raumlicht.rooms.RoomDevice
import de.soerface.raumlicht.wled.DeviceIdentity
import de.soerface.raumlicht.wled.RealWledDevice
import de.soerface.raumlicht.wled.StreamLock
import de.soerface.raumlicht.wled.WledDevice

/**
 * The [WledDevice] of a saved device: over the network (HTTP + DDP), over a WLED's own access
 * point (the same, bound to that Wi-Fi) or over USB (serial).
 */
object WledDevices {
    /**
     * [taken]: the MACs of the other saved devices ([de.soerface.raumlicht.rooms.RoomsData.macsExcept]).
     * A device on a WLED access point is at 4.3.2.1 like every other WLED there: it must report
     * its MAC ([DeviceIdentity]) before anything is sent to it, else it counts as not reachable.
     */
    fun create(context: Context, d: RoomDevice, streamLock: StreamLock? = null, taken: Set<String> = emptySet()): WledDevice = when {
        d.usb -> UsbWledDevice(d.mac ?: d.id, UsbWled.get(context).hub)
        d.viaAp -> {
            val route = ApRoute(WledApConnector.get(context), d.ap)
            RealWledDevice(d.host, streamLock, route = route, identity = DeviceIdentity(d.knownMac, taken, route))
        }
        else -> RealWledDevice(d.host, streamLock)
    }
}
