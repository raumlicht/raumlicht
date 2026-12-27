package de.soerface.raumlicht.discovery

import de.soerface.raumlicht.wled.WledClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.Inet6Address
import java.net.InetAddress

class MdnsAddressTest {
    private fun ip(s: String) = InetAddress.getByName(s)
    private val linkLocal = Inet6Address.getByAddress(null, ip("fe80::1").address, 1)

    @Test fun ipv4First() = assertEquals(ip("192.168.1.5"), MdnsAddress.pick(listOf(ip("fd00::5"), linkLocal, ip("192.168.1.5"))))
    @Test fun thenIpv6NotLinkLocal() = assertEquals(ip("fd00::5"), MdnsAddress.pick(listOf(linkLocal, ip("fd00::5"))))
    @Test fun onlyLinkLocalIsNull() = assertNull(MdnsAddress.pick(listOf(linkLocal, ip("fe80::2"))))
    @Test fun nothingIsNull() = assertNull(MdnsAddress.pick(emptyList()))

    /** Why link-local is skipped: a zoned address is no valid host for the HTTP client. */
    @Test(expected = IllegalArgumentException::class)
    fun zonedAddressIsRejectedByParseHost() {
        WledClient.parseHost("fe80::1%wlan0")
    }
}
