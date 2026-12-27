package de.soerface.raumlicht.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A WLED's own access point among the phone's networks (joined in the settings, or the app's request). */
class ScanPlanWledApTest {
    private fun up(networks: List<SeenNetwork>) = networks.flatMap { n -> n.interfaces.map { SeenInterface(it, n.addresses) } }

    /** WLED's AP: the phone gets 4.3.2.2/24, gateway 4.3.2.1, no internet. */
    private fun ap(gateway: Boolean = true, defaultRoute: Boolean = true, iface: String = "wlan0", handle: Long = 100) = SeenNetwork(
        NetKind.WIFI, cellular = false, interfaces = listOf(iface), addresses = listOf("4.3.2.2" to 24), handle = handle,
        hasDefaultRoute = defaultRoute, gateways = if (gateway) listOf("4.3.2.1") else emptyList(),
    )

    private val home = SeenNetwork(
        NetKind.WIFI, cellular = false, interfaces = listOf("wlan1"), addresses = listOf("192.168.178.20" to 24), handle = 101,
        gateways = listOf("192.168.178.1"),
    )
    private val cellular = SeenNetwork(NetKind.CUSTOM, cellular = true, interfaces = listOf("rmnet_data0"), addresses = listOf("10.120.4.7" to 30), handle = 300)

    @Test
    fun apJoinedWhileMobileDataIsTheDefault() {
        // Android keeps mobile data as default (the AP has no internet): the AP is still swept, bound to it
        val seen = listOf(ap(), cellular)
        val t = ScanPlan.targets(seen, up(seen))
        assertEquals(1, t.size)
        assertEquals(NetKind.WLED_AP, t[0].kind)
        assertEquals("4.3.2.0/24", t[0].cidr.toString())
        assertEquals(100L, t[0].handle)
        // 4.3.2.1 is asked first (next to the own address)
        assertEquals("4.3.2.1", Ipv4.format(t[0].autoHosts().first()))
        assertFalse(ScanPlan.defaultIsLocal(seen, 300))
        assertFalse(ScanPlan.localWithoutIpv4(seen, up(seen), t))
        assertEquals(listOf(seen[0]), ScanPlan.wledAps(seen, up(seen)))
    }

    @Test
    fun noRouteWarningForTheAp() {
        // the default routing would send 4.3.2.1 out over mobile data; the app binds to the AP instead
        val seen = listOf(ap(), cellular)
        val t = ScanPlan.targets(seen, up(seen))[0]
        assertFalse(ScanPlan.routedElsewhere("10.120.4.7", t))
    }

    @Test
    fun apNextToTheHomeWifiIsNoHotspot() {
        // a phone on two Wi-Fis at once (the app's request next to the home Wi-Fi): the AP without a
        // default route would otherwise count as the phone's own hotspot
        val seen = listOf(home, ap(gateway = false, defaultRoute = false))
        val kinds = ScanPlan.targets(seen, up(seen)).associate { it.cidr.toString() to it.kind }
        assertEquals(mapOf("192.168.178.0/24" to NetKind.WIFI, "4.3.2.0/24" to NetKind.WLED_AP), kinds)
    }

    @Test
    fun apAsTheDefaultNetworkIsLocal() {
        val seen = listOf(ap())
        assertTrue(ScanPlan.defaultIsLocal(seen, 100))
        assertTrue(ScanPlan.mayProbe("4.3.2.1", ScanPlan.targets(seen, up(seen)), defaultLocal = true))
    }

    @Test
    fun ordinaryWifiIsNoAp() {
        val seen = listOf(home)
        assertEquals(NetKind.WIFI, ScanPlan.kindOf(home, seen))
        assertTrue(ScanPlan.wledAps(seen, up(seen)).isEmpty())
    }
}
