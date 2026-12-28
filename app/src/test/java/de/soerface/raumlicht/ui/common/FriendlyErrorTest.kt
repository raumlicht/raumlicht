package de.soerface.raumlicht.ui.common

import de.soerface.raumlicht.R
import de.soerface.raumlicht.discovery.WledAp
import de.soerface.raumlicht.wled.OtherDeviceException
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class FriendlyErrorTest {
    @Test
    fun anotherWledOnTheAccessPoint() {
        val raw = OtherDeviceException("Kitchen", "a8032a000002").message!!
        assertEquals(R.string.err_wled_ap_other, friendlyError(raw).title)
        assertEquals(R.string.err_wled_ap_other_hint, friendlyError(raw).text)
        // wrapped by a caller
        assertEquals(R.string.err_wled_ap_other, friendlyError("Cannot reach 4.3.2.1: $raw").title)
    }

    @Test
    fun notConnectedToTheAccessPoint() {
        // "timeout" or "cannot reach" around it: still the access point's text
        assertEquals(R.string.err_wled_ap, friendlyError(IOException(WledAp.notConnected("WLED-AP")).message!!).title)
        assertEquals(R.string.err_wled_ap, friendlyError("Cannot reach 4.3.2.1: " + WledAp.notConnected(null)).title)
    }

    @Test
    fun otherErrorsAsBefore() {
        assertEquals(R.string.err_unreachable, friendlyError("Cannot reach 192.168.1.5: timeout").title)
        assertEquals(R.string.err_usb, friendlyError("usb: timeout").title)
        assertEquals(R.string.err_generic, friendlyError("something").title)
    }
}
