package de.soerface.raumlicht.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanPlanTest {
    private fun ip(s: String) = Ipv4.parse(s)!!
    private fun ips(l: List<Long>) = l.map(Ipv4::format)

    private fun wifi(ip: String, prefix: Int, iface: String = "wlan0", handle: Long = 100) =
        SeenNetwork(NetKind.WIFI, cellular = false, interfaces = listOf(iface), addresses = listOf(ip to prefix), handle = handle)

    private val cellular = SeenNetwork(
        NetKind.CUSTOM, cellular = true, interfaces = listOf("rmnet_data0", "v4-rmnet_data0"),
        addresses = listOf("10.120.4.7" to 30, "192.0.0.4" to 29), handle = 300,
    )

    @Test
    fun ipv4ParseAndFormat() {
        assertEquals("192.168.1.57", Ipv4.format(ip("192.168.1.57")))
        assertEquals(0xFFFFFFFFL, ip("255.255.255.255"))
        assertNull(Ipv4.parse("256.1.1.1"))
        assertNull(Ipv4.parse("1.2.3"))
        assertNull(Ipv4.parse("fe80::1"))
        assertNull(Ipv4.parse("1.2.3.-4"))
        assertEquals("10.0.4.0/22", Cidr.of("10.0.5.200", 22).toString())
        assertEquals(1022L, Cidr.of("10.0.5.200", 22)!!.hostCount)
    }

    @Test
    fun aPlainHomeWifiIsSweptAsBefore() {
        val t = ScanPlan.targets(listOf(wifi("192.168.1.57", 24)), emptyList()).single()
        assertEquals(NetKind.WIFI, t.kind)
        assertEquals("192.168.1.0/24", t.cidr.toString())
        assertEquals(100L, t.handle)
        val hosts = ips(t.autoHosts())
        assertEquals(253, hosts.size) // without network, broadcast and the own address
        assertEquals(listOf("192.168.1.56", "192.168.1.58", "192.168.1.55"), hosts.take(3)) // nearest first, lower on a tie
        assertFalse("192.168.1.57" in hosts)
        assertFalse("192.168.1.0" in hosts || "192.168.1.255" in hosts)
        assertFalse(t.partial)
        assertTrue(t.moreHosts().isEmpty())
    }

    @Test
    fun aNetworkUpToSlash22IsSweptWholeLargerOnlyAroundTheOwnAddress() {
        val t22 = ScanPlan.targets(listOf(wifi("10.0.5.200", 22)), emptyList()).single()
        assertEquals(1021, t22.autoHosts().size)
        assertFalse(t22.partial)

        val t16 = ScanPlan.targets(listOf(wifi("10.0.5.200", 16)), emptyList()).single()
        assertTrue(t16.partial)
        assertEquals(65533L, t16.hostCount())
        val auto = t16.autoHosts()
        assertEquals(ScanPlan.AUTO_LIMIT, auto.size)
        // the nearest 1022: 511 below and 511 above
        assertEquals(ip("10.0.5.200") - 511, auto.min())
        assertEquals(ip("10.0.5.200") + 511, auto.max())
        val more = t16.moreHosts()
        assertEquals(ScanPlan.MORE_LIMIT - ScanPlan.AUTO_LIMIT, more.size)
        assertTrue(more.none { it in auto.toSet() })
    }

    @Test
    fun nearestStaysInsideTheNetwork() {
        // own address at the edge: the rest comes from one side
        assertEquals(listOf("10.0.0.2", "10.0.0.3", "10.0.0.4"), ips(ScanPlan.nearest(ip("10.0.0.1"), ip("10.0.0.6"), ip("10.0.0.1")).take(3).toList()))
        // no own address (a VPN route): ascending
        assertEquals(listOf("10.0.0.1", "10.0.0.2"), ips(ScanPlan.nearest(ip("10.0.0.1"), ip("10.0.0.254"), null).take(2).toList()))
        // a /8 is not materialized
        val big = ScanPlan.targets(listOf(wifi("10.1.2.3", 8)), emptyList()).single()
        assertEquals(ScanPlan.AUTO_LIMIT, big.autoHosts().size)
    }

    @Test
    fun everyNetworkButMobileData() {
        val eth = SeenNetwork(NetKind.ETHERNET, false, listOf("eth0"), listOf("192.168.50.10" to 24), handle = 101)
        val targets = ScanPlan.targets(
            listOf(cellular, wifi("192.168.1.57", 24), eth),
            listOf(
                SeenInterface("rmnet_data0", listOf("10.120.4.7" to 30)), // mobile data: never
                SeenInterface("v4-rmnet_data0", listOf("192.0.0.4" to 29)), // its clat
                SeenInterface("rmnet_data7", listOf("10.33.0.2" to 24)), // cellular by name, though not listed
                SeenInterface("wlan0", listOf("192.168.1.57" to 24)), // known through ConnectivityManager
                SeenInterface("swlan0", listOf("10.42.0.1" to 24)), // own hotspot
                SeenInterface("rndis0", listOf("192.168.42.129" to 24)), // USB tethering
                SeenInterface("dummy0", listOf("10.9.9.9" to 24)),
                SeenInterface("p2p0", listOf("192.168.49.1" to 24)),
                SeenInterface("lo", listOf("127.0.0.1" to 8)),
            ),
        )
        assertEquals(
            listOf("WIFI 192.168.1.0/24", "ETHERNET 192.168.50.0/24", "HOTSPOT 10.42.0.0/24", "TETHERING 192.168.42.0/24"),
            targets.map { it.id },
        )
        assertEquals(listOf(100L, 101L, null, null), targets.map { it.handle })
    }

    @Test
    fun onlyMobileDataMeansNothingToSweep() {
        assertTrue(ScanPlan.targets(listOf(cellular), listOf(SeenInterface("rmnet_data0", listOf("10.120.4.7" to 30)))).isEmpty())
    }

    @Test
    fun vpnAddressAndRoutesButNoDefaultAndOnlyWithALocalNetwork() {
        val vpn = SeenNetwork(
            NetKind.VPN, false, listOf("tun0"),
            addresses = listOf("10.8.0.6" to 24),
            routes = listOf("192.168.178.0" to 24, "10.8.0.0" to 24, "0.0.0.0" to 0, "10.0.0.0" to 8),
            handle = 200,
        )
        val targets = ScanPlan.targets(listOf(vpn, wifi("192.168.1.57", 24)), listOf(SeenInterface("tun0", listOf("10.8.0.6" to 24))))
        // Wi-Fi first; the VPN's own network and its home LAN route; no default route, no /8
        assertEquals(listOf("WIFI 192.168.1.0/24", "VPN 10.8.0.0/24", "VPN 192.168.178.0/24"), targets.map { it.id })
        val route = targets.last()
        assertNull(route.own)
        assertEquals(200L, route.handle)
        assertEquals("192.168.178.1", Ipv4.format(route.autoHosts().first()))

        // a VPN over mobile data only: not swept
        assertTrue(ScanPlan.targets(listOf(cellular, vpn), emptyList()).isEmpty())
        // a WireGuard /32 without routes: nothing
        val wg = vpn.copy(addresses = listOf("10.8.0.6" to 32), routes = emptyList())
        assertEquals(listOf("WIFI 192.168.1.0/24"), ScanPlan.targets(listOf(wifi("192.168.1.57", 24), wg), emptyList()).map { it.id })
    }

    @Test
    fun linkLocalAndDuplicatesAreSkipped() {
        val targets = ScanPlan.targets(
            listOf(wifi("169.254.3.4", 16), wifi("192.168.1.57", 24), wifi("192.168.1.80", 24, iface = "wlan1", handle = 102)),
            emptyList(),
        )
        assertEquals(listOf("WIFI 192.168.1.0/24"), targets.map { it.id })
    }

    @Test
    fun interleaveAndDuplicates() {
        assertEquals(listOf(1, 10, 2, 20, 3), ScanPlan.interleave(listOf(listOf(1, 2, 3), listOf(10, 20))))
        assertEquals(emptyList<Int>(), ScanPlan.interleave(emptyList<List<Int>>()))
        assertEquals(listOf(listOf(1L, 2L), listOf(3L)), ScanPlan.withoutDuplicates(listOf(listOf(1L, 2L), listOf(2L, 3L))))
        assertEquals(listOf(listOf(2L)), ScanPlan.withoutDuplicates(listOf(listOf(1L, 2L)), already = setOf(1L)))
    }

    @Test
    fun interfaceNames() {
        assertEquals(NetKind.HOTSPOT, ScanPlan.interfaceKind("ap0"))
        assertEquals(NetKind.HOTSPOT, ScanPlan.interfaceKind("wlan1"))
        assertEquals(NetKind.TETHERING, ScanPlan.interfaceKind("bt-pan"))
        assertEquals(NetKind.TETHERING, ScanPlan.interfaceKind("ncm0"))
        assertEquals(NetKind.ETHERNET, ScanPlan.interfaceKind("eth0"))
        for (n in listOf("rmnet_data0", "ccmni1", "v4-rmnet0", "tun0", "lo", "dummy0", "p2p-wlan0-0", "aware_data0", "ifb0")) {
            assertNull(n, ScanPlan.interfaceKind(n))
        }
    }

    @Test
    fun neverOutOverMobileData() {
        val w = wifi("192.168.1.57", 24)
        val vpn = SeenNetwork(NetKind.VPN, false, listOf("tun0"), listOf("10.8.0.6" to 24), handle = 200)
        val hotspot = listOf(SeenInterface("swlan0", listOf("10.42.0.1" to 24)))
        assertTrue(ScanPlan.defaultIsLocal(listOf(cellular, w), 100))
        assertTrue(ScanPlan.defaultIsLocal(listOf(w, vpn), 200))
        assertFalse(ScanPlan.defaultIsLocal(listOf(cellular, vpn), 200)) // VPN over mobile data
        assertFalse(ScanPlan.defaultIsLocal(listOf(cellular, w), 300)) // Wi-Fi without internet, mobile data default
        assertFalse(ScanPlan.defaultIsLocal(listOf(w), null))

        // Wi-Fi default: a range anywhere goes the default way, one inside the Wi-Fi through it
        val wifiTargets = ScanPlan.targets(listOf(w), emptyList())
        assertEquals(ScanPlan.Route.Bound(100), ScanPlan.routeFor(ip("192.168.1.10"), wifiTargets, true))
        assertEquals(ScanPlan.Route.Default, ScanPlan.routeFor(ip("10.0.0.1"), wifiTargets, true))
        // mobile data default: bound to the Wi-Fi instead
        assertEquals(ScanPlan.Route.Bound(100), ScanPlan.routeFor(ip("10.0.0.1"), wifiTargets, false))
        // only mobile data and the own hotspot: the hotspot's range, nothing else
        val hotspotTargets = ScanPlan.targets(listOf(cellular), hotspot)
        assertEquals(ScanPlan.Route.Default, ScanPlan.routeFor(ip("10.42.0.20"), hotspotTargets, false))
        assertEquals(ScanPlan.Route.None, ScanPlan.routeFor(ip("192.168.1.1"), hotspotTargets, false))
        assertEquals(ScanPlan.Route.None, ScanPlan.routeFor(ip("192.168.1.1"), emptyList(), false))

        // node lists: anything with a local default, else only inside a swept network
        assertTrue(ScanPlan.mayProbe("172.16.0.9", wifiTargets, true))
        assertTrue(ScanPlan.mayProbe("10.42.0.7", hotspotTargets, false))
        assertFalse(ScanPlan.mayProbe("172.16.0.9", hotspotTargets, false))
        assertFalse(ScanPlan.mayProbe("wled.example.org", hotspotTargets, false))
    }

    @Test
    fun rangeInput() {
        fun ok(s: String) = RangeInput.parse(s) as RangeInput.Ok
        ok("192.168.2.0/24").let {
            assertEquals("192.168.2.1", Ipv4.format(it.first))
            assertEquals("192.168.2.254", Ipv4.format(it.last))
            assertEquals(254L, it.size)
        }
        ok("10.0.0.20-10.0.0.80").let { assertEquals(61L, it.size) }
        ok("10.0.0.20-80").let { assertEquals("10.0.0.80", Ipv4.format(it.last)) }
        ok(" 10.0.0.20 – 10.0.0.30 ").let { assertEquals(11L, it.size) }
        ok("10.0.0.7").let { assertEquals(1L, it.size); assertEquals("10.0.0.7", it.toString()) }
        ok("10.0.1.0-10.0.2.255").let { assertEquals(512L, it.size) } // across a /24 boundary
        ok("10.0.0.0/20").let { assertEquals(4094L, it.size) }
        assertEquals(RangeInput.TooLarge(65534), RangeInput.parse("10.0.0.0/16"))
        for (bad in listOf("", "hello", "10.0.0.80-20", "10.0.0.1/33", "10.0.0.1-300", "10.0.0/24", "10.0.0.1-", "fe80::/64")) {
            assertEquals(bad, RangeInput.Invalid, RangeInput.parse(bad))
        }
    }
}
