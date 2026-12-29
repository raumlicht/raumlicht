package de.soerface.raumlicht.ui.rooms

import de.soerface.raumlicht.rooms.RoomsData
import de.soerface.raumlicht.usb.UsbEntry
import de.soerface.raumlicht.usb.UsbState

/** Whether a USB cable that was plugged in brings a strip to add ("Find strips" opens then). */
internal object UsbPlugged {
    /**
     * True once a WLED among [entries] is not used over USB in one of [data]'s rooms; false if
     * all that answered are; null while one may still answer (or nothing is listed yet).
     */
    fun isNew(entries: List<UsbEntry>, data: RoomsData): Boolean? = when {
        entries.any { e -> e.state is UsbState.Ready && data.findByMac(e.mac)?.second?.usb != true } -> true
        entries.isEmpty() || entries.any { it.state is UsbState.Detecting || it.state is UsbState.NoPermission } -> null
        else -> false
    }
}
