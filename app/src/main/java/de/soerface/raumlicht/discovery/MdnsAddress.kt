package de.soerface.raumlicht.discovery

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/** Which of the addresses an mDNS resolve returns to use for a WLED. */
object MdnsAddress {
    /**
     * IPv4 first, then an IPv6 address that is not link-local, then the rest. A link-local IPv6
     * address (fe80::…, only usable with a zone such as `%wlan0`) cannot be used: neither the HTTP
     * client nor a browser takes zones. Null if nothing usable is left.
     */
    fun pick(addresses: List<InetAddress>): InetAddress? =
        (addresses.filterIsInstance<Inet4Address>() +
            addresses.filter { it is Inet6Address && !it.isLinkLocalAddress } +
            addresses.filter { it !is Inet4Address && it !is Inet6Address })
            .firstOrNull()
}
