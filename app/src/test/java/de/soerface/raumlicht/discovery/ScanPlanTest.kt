package de.soerface.raumlicht.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanPlanTest {
    private fun ip(s: String) = Ipv4.parse(s)!!

    /** [extra] plus the interfaces of [networks] with their addresses (as NetworkInterface lists them). */
    private fun up(networks: List<SeenNetwork>, extra: List<SeenInterface> = emptyList()) =
        extra + networks.flatMap { n -> n.interfaces.filter { i -> extra.none { it.name == i } }.map { SeenInterface(it, n.addresses) } }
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

    private fun withoutIpv4(seen: List<SeenNetwork>, interfaces: List<SeenInterface>) =
        ScanPlan.localWithoutIpv4(seen, interfaces, ScanPlan.targets(seen, interfaces))

    private val v6Wifi = SeenNetwork(NetKind.WIFI, cellular = false, interfaces = listOf("wlan0"), addresses = emptyList(), handle = 100, hasIpv6 = true)

    @Test
    fun anIpv6OnlyWifiOrEthernetIsNotReportedAsOffline() {
        val ifaces = listOf(SeenInterface("wlan0", emptyList()), SeenInterface("v4-wlan0", listOf("192.0.0.4" to 32)))
        assertTrue(ScanPlan.targets(listOf(v6Wifi), ifaces).isEmpty())
        assertTrue(withoutIpv4(listOf(v6Wifi), ifaces))
        assertTrue(withoutIpv4(listOf(v6Wifi), emptyList())) // the interfaces could not be listed
        val eth = v6Wifi.copy(kind = NetKind.ETHERNET, interfaces = listOf("eth0"))
        assertTrue(withoutIpv4(listOf(eth), listOf(SeenInterface("eth0", emptyList()))))
    }

    @Test
    fun withoutAWorkingLocalNetworkItIsStillNotConnected() {
        val up = listOf(SeenInterface("wlan0", emptyList()))
        assertFalse(withoutIpv4(emptyList(), emptyList()))
        // still connecting or DHCP failed: no IPv6 either
        assertFalse(withoutIpv4(listOf(v6Wifi.copy(hasIpv6 = false)), up))
        // a lingering agent whose interface is down
        assertFalse(withoutIpv4(listOf(v6Wifi), listOf(SeenInterface("rmnet_data0", emptyList()))))
        // mobile data only, a VPN over it, a VPN alone
        val mobile = cellular.copy(hasIpv6 = true)
        val vpn = SeenNetwork(NetKind.VPN, false, listOf("tun0"), listOf("10.8.0.6" to 32), handle = 200, hasIpv6 = true)
        assertFalse(withoutIpv4(listOf(mobile), emptyList()))
        assertFalse(withoutIpv4(listOf(mobile, vpn), emptyList()))
        assertFalse(withoutIpv4(listOf(vpn), emptyList()))
        // the own hotspot (Android 15+)
        assertFalse(withoutIpv4(listOf(v6Wifi.copy(localOnly = true)), up))
        // a network that can be swept
        assertFalse(withoutIpv4(listOf(wifi("192.168.1.57", 24).copy(hasIpv6 = true)), emptyList()))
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
                SeenInterface("eth0", listOf("192.168.50.10" to 24)),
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
        val targets = ScanPlan.targets(listOf(vpn, wifi("192.168.1.57", 24)), up(listOf(wifi("192.168.1.57", 24)), listOf(SeenInterface("tun0", listOf("10.8.0.6" to 24)))))
        // Wi-Fi first; the VPN's own network and its home LAN route; no default route, no /8
        assertEquals(listOf("WIFI 192.168.1.0/24", "VPN 10.8.0.0/24", "VPN 192.168.178.0/24"), targets.map { it.id })
        val route = targets.last()
        assertNull(route.own)
        assertEquals(200L, route.handle)
        assertEquals("192.168.178.1", Ipv4.format(route.autoHosts().first()))

        // a VPN over mobile data only: not swept
        assertTrue(ScanPlan.targets(listOf(cellular, vpn), emptyList()).isEmpty())
        // a WireGuard /32 without routes: nothing
        val wg = vpn.copy(addresses = listOf("10.8.0.6" to 32), routes = emptyList(), hasDefaultRoute = false)
        assertEquals(listOf("WIFI 192.168.1.0/24"), ScanPlan.targets(listOf(wifi("192.168.1.57", 24), wg), emptyList()).map { it.id })
    }

    @Test
    fun linkLocalIsSkippedTheSameRangeOnTwoNetworksIsNot() {
        val targets = ScanPlan.targets(
            listOf(wifi("169.254.3.4", 16), wifi("192.168.1.57", 24), wifi("192.168.1.80", 24, iface = "wlan1", handle = 102)),
            emptyList(),
        )
        assertEquals(listOf("WIFI 192.168.1.0/24", "WIFI 192.168.1.0/24"), targets.map { it.id })
        assertEquals(2, targets.map { it.key }.toSet().size)
        // a lingering second agent on the same interface (seen on Android 13) is the same network
        assertEquals(listOf(100L), ScanPlan.targets(listOf(wifi("192.168.178.160", 24), wifi("192.168.178.160", 24, handle = 140)), emptyList()).map { it.handle })
        // but once per network: the interface of a listed network is not swept again
        assertEquals(1, ScanPlan.targets(listOf(wifi("192.168.1.57", 24)), listOf(SeenInterface("wlan0", listOf("192.168.1.57" to 24)))).size)
    }

    @Test
    fun interleaveAndDuplicates() {
        assertEquals(listOf(1, 10, 2, 20, 3), ScanPlan.interleave(listOf(listOf(1, 2, 3), listOf(10, 20))))
        assertEquals(emptyList<Int>(), ScanPlan.interleave(emptyList<List<Int>>()))
    }

    @Test
    fun interfaceNames() {
        assertEquals(NetKind.HOTSPOT, ScanPlan.interfaceKind("ap0"))
        assertEquals(NetKind.HOTSPOT, ScanPlan.interfaceKind("wlan1"))
        assertEquals(NetKind.TETHERING, ScanPlan.interfaceKind("bt-pan"))
        assertEquals(NetKind.TETHERING, ScanPlan.interfaceKind("ncm0"))
        assertEquals(NetKind.ETHERNET, ScanPlan.interfaceKind("eth0"))
        assertEquals(NetKind.VPN, ScanPlan.interfaceKind("tun0"))
        assertEquals(NetKind.VPN, ScanPlan.interfaceKind("wg0"))
        assertEquals(NetKind.VPN, ScanPlan.interfaceKind("tailscale0"))
        for (n in listOf("rmnet_data0", "ccmni1", "v4-rmnet0", "lo", "dummy0", "p2p-wlan0-0", "aware_data0", "ifb0")) {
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
    fun theOwnHotspotListedAsWifiIsAHotspot() {
        val client = SeenNetwork(NetKind.WIFI, false, listOf("wlan0"), listOf("192.168.178.160" to 24), handle = 100, hasDefaultRoute = true)
        // Android 15+: the hotspot as a local network with TRANSPORT_WIFI
        val local = SeenNetwork(NetKind.WIFI, false, listOf("wlan1"), listOf("10.42.0.1" to 24), handle = 400, localOnly = true, hasDefaultRoute = false)
        // without the local-network capability: no default route while the client Wi-Fi has one
        val noRoute = local.copy(interfaces = listOf("ap0"), addresses = listOf("192.168.43.1" to 24), handle = 401, localOnly = false)
        val usb = SeenNetwork(NetKind.ETHERNET, false, listOf("rndis0"), listOf("192.168.42.129" to 24), handle = 402, localOnly = true, hasDefaultRoute = false)
        val targets = ScanPlan.targets(listOf(client, local, noRoute, usb), up(listOf(client, local, noRoute, usb)))
        assertEquals(
            listOf("WIFI 192.168.178.0/24", "HOTSPOT 10.42.0.0/24", "HOTSPOT 192.168.43.0/24", "TETHERING 192.168.42.0/24"),
            targets.map { it.id },
        )
        // a single Wi-Fi without a default route stays Wi-Fi (WLED's own access point is its own kind)
        val noGateway = SeenNetwork(NetKind.WIFI, false, listOf("wlan0"), listOf("10.0.0.10" to 24), handle = 100, hasDefaultRoute = false)
        assertEquals(NetKind.WIFI, ScanPlan.targets(listOf(noGateway), emptyList()).single().kind)
        val wledAp = SeenNetwork(NetKind.WIFI, false, listOf("wlan0"), listOf("4.3.2.10" to 24), handle = 100, hasDefaultRoute = false)
        assertEquals(NetKind.WLED_AP, ScanPlan.targets(listOf(wledAp), emptyList()).single().kind)
        // the hotspot alone does not count as a local network for a VPN (it shares mobile data)
        val vpn = SeenNetwork(NetKind.VPN, false, listOf("tun0"), listOf("10.8.0.6" to 24), handle = 200)
        assertEquals(listOf("HOTSPOT 10.42.0.0/24"), ScanPlan.targets(listOf(cellular, local, vpn), emptyList()).map { it.id })
        assertFalse(ScanPlan.defaultIsLocal(listOf(cellular, local), 400))
    }

    @Test
    fun aVpnThatIsNotSweptIsShownWithASuggestion() {
        val w = wifi("192.168.1.57", 24)
        // Tailscale-like: a /32 outside the private ranges, its /10 route too large
        val wg = SeenNetwork(NetKind.VPN, false, listOf("tailscale0"), listOf("100.101.102.103" to 32), routes = listOf("100.64.0.0" to 10), handle = 200, hasDefaultRoute = false)
        val targets = ScanPlan.targets(listOf(w, wg), emptyList())
        assertEquals(listOf("WIFI 192.168.1.0/24"), targets.map { it.id })
        assertEquals(listOf(VpnHint("tailscale0", "100.101.102.103/32", "100.101.102.0/24", overMobileData = false)), ScanPlan.vpnHints(listOf(w, wg), emptyList(), targets))
        // the suggestion is not swept automatically; typed in, it goes the default way
        assertEquals(ScanPlan.Route.Default, ScanPlan.routeFor(ip("100.101.102.1"), targets, ScanPlan.defaultIsLocal(listOf(w, wg), 200)))
        // a private /32 that no route covers: also only a hint
        val noRoute = wg.copy(interfaces = listOf("wg0"), addresses = listOf("10.8.0.6" to 32), routes = listOf("10.20.0.0" to 24))
        val tn = ScanPlan.targets(listOf(w, noRoute), emptyList())
        assertEquals(listOf("WIFI 192.168.1.0/24", "VPN 10.20.0.0/24"), tn.map { it.id })
        assertTrue(ScanPlan.vpnHints(listOf(w, noRoute), emptyList(), tn).isEmpty()) // it has a route that is swept

        // a VPN that is swept (subnet or routes) gets no hint
        val split = wg.copy(addresses = listOf("10.8.0.6" to 24))
        val t2 = ScanPlan.targets(listOf(w, split), emptyList())
        assertEquals(listOf("WIFI 192.168.1.0/24", "VPN 10.8.0.0/24"), t2.map { it.id })
        assertTrue(ScanPlan.vpnHints(listOf(w, split), emptyList(), t2).isEmpty())

        // over mobile data only: shown, but marked
        val t3 = ScanPlan.targets(listOf(cellular, split), emptyList())
        assertTrue(t3.isEmpty())
        assertEquals(listOf(true), ScanPlan.vpnHints(listOf(cellular, split), emptyList(), t3).map { it.overMobileData })

        // a VPN ConnectivityManager does not list (it excludes this app): found by its interface
        val ifaces = listOf(SeenInterface("tun0", listOf("100.101.102.103" to 32)), SeenInterface("tun1", listOf("10.9.0.2" to 24)))
        val t4 = ScanPlan.targets(listOf(w), up(listOf(w), ifaces))
        assertEquals(listOf("WIFI 192.168.1.0/24", "VPN 10.9.0.0/24"), t4.map { it.id })
        assertEquals(listOf(VpnHint("tun0", "100.101.102.103/32", "100.101.102.0/24", false)), ScanPlan.vpnHints(listOf(w), up(listOf(w), ifaces), t4))
    }

    @Test
    fun fritzBoxIpsecGivesASingleAddressFromItsLan() {
        // Android's built-in IKEv2/IPsec to a FRITZ!Box: ipsec348, 192.168.178.201/32
        val full = SeenNetwork(NetKind.VPN, false, listOf("ipsec348"), listOf("192.168.178.201" to 32), handle = 500, hasDefaultRoute = true)
        val split = full.copy(hasDefaultRoute = false, routes = listOf("192.168.178.0" to 24))
        val away = wifi("192.168.1.57", 24)
        for (vpn in listOf(full, split)) {
            val t = ScanPlan.targets(listOf(away, vpn), emptyList())
            assertEquals(listOf("WIFI 192.168.1.0/24", "VPN 192.168.178.0/24"), t.map { it.id })
            val lan = t.last()
            assertEquals(500L, lan.handle) // through the VPN
            assertEquals("192.168.178.200", Ipv4.format(lan.autoHosts().first())) // around its own address
            assertEquals(253, lan.autoHosts().size)
            assertTrue(ScanPlan.vpnHints(listOf(away, vpn), emptyList(), t).isEmpty())
        }
        // the local Wi-Fi is 192.168.178.0/24 too, but another network: both swept, each bound to its own
        val home = wifi("192.168.178.160", 24)
        val t = ScanPlan.targets(listOf(full, home), emptyList())
        assertEquals(listOf("WIFI 192.168.178.0/24", "VPN 192.168.178.0/24"), t.map { it.id })
        assertEquals(listOf(100L, 500L), t.map { it.handle })
        assertEquals(listOf(listOf("192.168.178.160"), listOf("192.168.178.201")), t.map { it.localAddresses })
        assertTrue(ScanPlan.vpnHints(listOf(full, home), emptyList(), t).isEmpty())
        // the default routing sends to 192.168.178.20 from the Wi-Fi: a device found in the VPN may be another one
        assertTrue(ScanPlan.routedElsewhere("192.168.178.160", t[1]))
        assertFalse(ScanPlan.routedElsewhere("192.168.178.201", t[1]))
        assertFalse(ScanPlan.routedElsewhere("192.168.178.160", t[0]))
        assertFalse(ScanPlan.routedElsewhere(null, t[1]))
        // no route covers the /24 (only another network): a hint, prefilled with the /24
        val other = full.copy(hasDefaultRoute = false, routes = listOf("10.0.0.0" to 24))
        val t2 = ScanPlan.targets(listOf(away, other), emptyList())
        assertEquals(listOf("WIFI 192.168.1.0/24", "VPN 10.0.0.0/24"), t2.map { it.id })
        val bare = full.copy(hasDefaultRoute = false)
        val t3 = ScanPlan.targets(listOf(away, bare), emptyList())
        assertEquals(listOf("WIFI 192.168.1.0/24"), t3.map { it.id })
        assertEquals(listOf(VpnHint("ipsec348", "192.168.178.201/32", "192.168.178.0/24", false)), ScanPlan.vpnHints(listOf(away, bare), emptyList(), t3))
    }

    @Test
    fun aFullTunnelVpnCapturesTheOwnHotspot() {
        // Wi-Fi, the own hotspot (no network to bind to before Android 15) and a full-tunnel VPN
        val w = wifi("192.168.178.160", 24)
        val vpn = SeenNetwork(NetKind.VPN, false, listOf("ipsec348"), listOf("10.99.0.2" to 32), handle = 500, hasDefaultRoute = true)
        val targets = ScanPlan.targets(listOf(w, vpn), up(listOf(w, vpn), listOf(SeenInterface("wlan1", listOf("192.168.43.1" to 24)))))
        val hotspot = targets.single { it.kind == NetKind.HOTSPOT }
        assertNull(hotspot.handle)
        assertEquals(listOf("192.168.43.1"), hotspot.localAddresses)
        val vpnTarget = targets.single { it.kind == NetKind.VPN }

        // without the VPN the default routing goes out of the hotspot itself
        assertEquals(ScanPlan.Reach.Direct, ScanPlan.reach(hotspot.localAddresses, bound = false, source = "192.168.43.1", targets))
        // with it, Android sends the hotspot's subnet into the VPN: not swept, and said so
        assertEquals(ScanPlan.Reach.Elsewhere(NetKind.VPN, "10.99.0.0/24"), ScanPlan.reach(hotspot.localAddresses, bound = false, source = "10.99.0.2", targets))
        // a source address no network has (e.g. mobile data): elsewhere, unknown where
        assertEquals(ScanPlan.Reach.Elsewhere(null, null), ScanPlan.reach(hotspot.localAddresses, bound = false, source = "100.80.1.2", targets))
        // a VPN that is not swept (no Wi-Fi, as on the test phone with the hotspot on) is named all the same
        val alone = ScanPlan.targets(listOf(vpn), listOf(SeenInterface("ap0", listOf("192.168.144.74" to 24)), SeenInterface("ipsec348", listOf("10.99.0.2" to 32))))
        assertEquals(listOf("HOTSPOT 192.168.144.0/24"), alone.map { it.id })
        val others = ScanPlan.others(listOf(vpn), listOf(SeenInterface("ap0", listOf("192.168.144.74" to 24)), SeenInterface("ipsec348", listOf("10.99.0.2" to 32))))
        assertEquals(ScanPlan.Reach.Elsewhere(NetKind.VPN, "10.99.0.2/32"), ScanPlan.reach(listOf("192.168.144.74"), false, "10.99.0.2", alone, others))
        // a VPN only NetworkInterface knows (it excludes this app from ConnectivityManager's list)
        val viaIface = ScanPlan.others(emptyList(), listOf(SeenInterface("tun0", listOf("10.7.0.3" to 32))))
        assertEquals(ScanPlan.Reach.Elsewhere(NetKind.VPN, "10.7.0.3/32"), ScanPlan.reach(listOf("192.168.144.74"), false, "10.7.0.3", emptyList(), viaIface))
        // Wi-Fi: bound if the VPN allows bypassing, else the same check
        assertEquals(ScanPlan.Reach.Bound, ScanPlan.reach(listOf("192.168.178.160"), bound = true, source = null, targets))
        assertEquals(ScanPlan.Reach.Elsewhere(NetKind.VPN, vpnTarget.cidr.toString()), ScanPlan.reach(listOf("192.168.178.160"), bound = false, source = "10.99.0.2", targets))
        // a VPN that leaves the local network out: direct
        assertEquals(ScanPlan.Reach.Direct, ScanPlan.reach(listOf("192.168.178.160"), bound = false, source = "192.168.178.160", targets))
        // not checkable, or a typed-in range outside every network: swept
        assertEquals(ScanPlan.Reach.Unknown, ScanPlan.reach(hotspot.localAddresses, bound = false, source = null, targets))
        assertEquals(ScanPlan.Reach.Direct, ScanPlan.reach(emptyList(), bound = false, source = "10.99.0.2", targets))
    }

    @Test
    fun aStaleNetworkWhoseAddressIsGoneIsSkipped() {
        // the hotspot replaced the Wi-Fi client; getAllNetworks still lists a wlan0 agent with the old address
        val stale = wifi("192.168.178.160", 24)
        val vpn = SeenNetwork(NetKind.VPN, false, listOf("tun0"), listOf("10.99.0.2" to 32), handle = 500, hasDefaultRoute = true)
        val ifaces = listOf(SeenInterface("ap0", listOf("192.168.144.74" to 24)), SeenInterface("tun0", listOf("10.99.0.2" to 32)))
        val targets = ScanPlan.targets(listOf(stale, vpn), ifaces)
        assertEquals(listOf("HOTSPOT 192.168.144.0/24"), targets.map { it.id })
        // no Wi-Fi left: the VPN is not swept (it could run over mobile data), but shown
        assertEquals(listOf(true), ScanPlan.vpnHints(listOf(stale, vpn), ifaces, targets).map { it.overMobileData })
        assertEquals(listOf(vpn), ScanPlan.live(listOf(stale, vpn), ifaces))
        // the interface is there with another address: stale too; with its address: live
        assertTrue(ScanPlan.live(listOf(stale), listOf(SeenInterface("wlan0", listOf("192.168.1.5" to 24)))).isEmpty())
        assertEquals(listOf(stale), ScanPlan.live(listOf(stale), listOf(SeenInterface("wlan0", listOf("192.168.178.160" to 24)))))
        // the interfaces could not be listed: trust ConnectivityManager
        assertEquals(listOf(stale), ScanPlan.live(listOf(stale), emptyList()))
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
