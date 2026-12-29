package de.soerface.raumlicht.ui.rooms

import de.soerface.raumlicht.discovery.FoundDevice
import de.soerface.raumlicht.discovery.WledAp
import de.soerface.raumlicht.rooms.RoomDevice
import de.soerface.raumlicht.wled.WledInfo

/** A strip ticked in the finder: found on the network at [host], or ([usb]) on the cable. */
data class FinderPick(val key: String, val host: String, val info: WledInfo, val usb: Boolean = false) {
    val label: String get() = info.name.ifBlank { host }

    /** On a WLED access point: they all have the same address, and the phone is on one at a time. */
    val onAp: Boolean get() = !usb && WledAp.isApHost(host)

    companion object {
        fun of(f: FoundDevice) = FinderPick(f.key, f.host, f.info)
        fun usb(mac: String, info: WledInfo) = FinderPick(RoomsViewModel.usbBlinkKey(mac), RoomDevice.USB_HOST, info, usb = true)
    }
}

/** What is ticked in the finder, while the list under it changes. */
object FinderPicks {
    /** Ticks [p], or unticks it. */
    fun toggle(picks: List<FinderPick>, p: FinderPick): List<FinderPick> =
        if (picks.any { it.key == p.key }) picks.filterNot { it.key == p.key } else picks + p

    /**
     * The ticked strips that can be added now, in the order they are [listed] (all rows with a
     * tick box, as they are now). One that is no longer listed stays, at the end: connecting to a
     * WLED access point can take the phone off the network it was found on. But not one that is
     * [saved] meanwhile, on the USB cable (unplugged) or on an access point (which one it was
     * can only be asked while connected to it).
     */
    fun current(picks: List<FinderPick>, listed: List<FinderPick>, saved: (FinderPick) -> Boolean): List<FinderPick> {
        val ticked = picks.mapTo(HashSet()) { it.key }
        return listed.filter { it.key in ticked } + unlisted(picks, listed, saved)
    }

    /** The part of [current] that is not in the list any more. */
    fun unlisted(picks: List<FinderPick>, listed: List<FinderPick>, saved: (FinderPick) -> Boolean): List<FinderPick> {
        val keys = listed.mapTo(HashSet()) { it.key }
        return picks.filter { it.key !in keys && !it.onAp && !it.usb && !saved(it) }
    }
}
