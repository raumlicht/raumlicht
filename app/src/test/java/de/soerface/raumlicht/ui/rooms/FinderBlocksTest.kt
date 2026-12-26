package de.soerface.raumlicht.ui.rooms

import de.soerface.raumlicht.discovery.FoundDevice
import de.soerface.raumlicht.discovery.FoundVia
import de.soerface.raumlicht.discovery.NetKind
import de.soerface.raumlicht.discovery.VpnHint
import de.soerface.raumlicht.wled.WledInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class FinderBlocksTest {
    private fun dev(name: String, host: String, network: String?, mac: String = "", via: FoundVia = FoundVia.SWEEP) =
        FoundDevice(host, WledInfo(name = name, mac = mac, brand = "WLED"), setOf(via), network)

    private val wifi = NetworkProgress("wifi", NetKind.WIFI, "192.168.1.0/24", 254, network = "wlan0")
    private val hotspot = NetworkProgress("ap", NetKind.HOTSPOT, "10.218.70.0/24", 254, network = "ap0")
    private val usbEth = NetworkProgress("eth", NetKind.ETHERNET, "192.168.42.0/24", 254, network = "eth0")
    private val vpn = NetworkProgress("vpn", NetKind.VPN, "192.168.178.0/24", 254, network = "tun0")

    /** What a block shows, for comparing: its label and the names of its devices. */
    private fun describe(blocks: List<FinderBlock>) = blocks.map { b ->
        when (b) {
            is FinderBlock.Network -> "${b.kind} ${b.rows.joinToString { it.range }}${b.hint?.let { "hint ${it.address}" } ?: ""}: " +
                b.devices.joinToString { it.info.name.ifBlank { it.host } }
            FinderBlock.Usb -> "USB"
            is FinderBlock.Other -> "other: " + b.devices.joinToString { it.info.name.ifBlank { it.host } }
        }
    }

    @Test
    fun eachNetworkIsABlockWithItsDevicesInAFixedOrder() {
        // the search lists the hotspot first and finds the hotspot's devices before the Wi-Fi's
        val state = FinderState(
            networks = listOf(hotspot, vpn, wifi, usbEth),
            found = listOf(
                dev("Shelf", "10.218.70.12", "ap0", "aa0000000001"),
                dev("Desk", "192.168.1.30", "wlan0", "aa0000000002"),
                dev("Bed", "192.168.42.7", "eth0", "aa0000000003"),
                dev("Kitchen", "192.168.178.20", "tun0", "aa0000000004"),
                dev("Couch", "10.218.70.5", "ap0", "aa0000000005"),
            ),
        )
        assertEquals(
            listOf(
                "WIFI 192.168.1.0/24: Desk",
                "ETHERNET 192.168.42.0/24: Bed",
                "HOTSPOT 10.218.70.0/24: Couch, Shelf",
                "VPN 192.168.178.0/24: Kitchen",
                "USB",
            ),
            describe(FinderBlocks.of(state)),
        )
    }

    @Test
    fun devicesAreSortedByNameThenAddressWhateverOrderTheyComeIn() {
        val a = dev("Lamp", "192.168.1.20", "wlan0", "aa0000000001")
        val b = dev("lamp", "192.168.1.3", "wlan0", "aa0000000002")
        val c = dev("Arc", "192.168.1.200", "wlan0", "aa0000000003")
        val d = dev("", "192.168.1.9", "wlan0", "aa0000000004")
        val expected = listOf(c, b, a, d) // Arc; Lamp .3 before Lamp .20 (numerically); no name last
        for (order in listOf(listOf(a, b, c, d), listOf(d, c, b, a), listOf(b, d, a, c))) {
            val block = FinderBlocks.of(FinderState(networks = listOf(wifi), found = order)).first() as FinderBlock.Network
            assertEquals(expected, block.devices)
        }
    }

    @Test
    fun theNameShownIsWhatIsSortedBy() {
        val a = dev("WLED", "192.168.1.20", "wlan0", "aa0000000001")
        val b = dev("WLED", "192.168.1.3", "wlan0", "aa0000000002")
        val saved = mapOf(a.key to "Arbeitszimmer")
        val block = FinderBlocks.of(FinderState(networks = listOf(wifi), found = listOf(b, a))) { saved[it.key] ?: it.info.name }
            .first() as FinderBlock.Network
        assertEquals(listOf(a, b), block.devices)
    }

    @Test
    fun mdnsAndNodeListDevicesGoUnderTheNetworkTheirAddressIsOn() {
        val state = FinderState(
            networks = listOf(wifi, hotspot),
            found = listOf(
                dev("Mdns", "10.218.70.40", null, "aa0000000001", FoundVia.MDNS),
                dev("Node", "192.168.1.77", null, "aa0000000002", FoundVia.NODES),
                dev("Far", "172.16.5.5", null, "aa0000000003", FoundVia.NODES),
                dev("Named", "wled-kitchen.local", null, "aa0000000004", FoundVia.MDNS),
            ),
        )
        assertEquals(
            listOf("WIFI 192.168.1.0/24: Node", "HOTSPOT 10.218.70.0/24: Mdns", "USB", "other: Far, Named"),
            describe(FinderBlocks.of(state)),
        )
    }

    @Test
    fun theSameAddressOnTwoNetworksStaysApart() {
        // the Wi-Fi at home and the FRITZ!Box LAN behind the VPN, both 192.168.178.0/24
        val home = NetworkProgress("wifi", NetKind.WIFI, "192.168.178.0/24", 254, network = "wlan0")
        val state = FinderState(
            networks = listOf(vpn, home),
            found = listOf(
                dev("Office", "192.168.178.20", "tun0", "aa0000000001"),
                dev("Home", "192.168.178.20", "wlan0", "aa0000000002"),
                dev("Mdns", "192.168.178.30", null, "aa0000000003", FoundVia.MDNS),
            ),
        )
        assertEquals(
            listOf("WIFI 192.168.178.0/24: Home, Mdns", "VPN 192.168.178.0/24: Office", "USB"),
            describe(FinderBlocks.of(state)),
        )
    }

    @Test
    fun searchFurtherJoinsItsNetworkAndTypedRangesComeAfterUsb() {
        val wide = NetworkProgress("wifi", NetKind.WIFI, "10.0.0.0/20", 1022, of = 4094, network = "wlan0")
        val more = NetworkProgress("more wlan0", NetKind.WIFI, "10.0.0.0/20", 3072, of = 4094, network = "wlan0")
        val insideWifi = NetworkProgress("range 0 10.0.8.0/24", NetKind.CUSTOM, "10.0.8.1 – 10.0.8.254", 254, network = "wlan0")
        val elsewhere = NetworkProgress("range 1 172.20.0.10", NetKind.CUSTOM, "172.20.0.10 – 172.20.0.80", 71, network = null)
        val state = FinderState(
            networks = listOf(wide, elsewhere, insideWifi, more),
            found = listOf(
                dev("Far", "172.20.0.33", null, "aa0000000001"),
                dev("Back", "10.0.8.9", "wlan0", "aa0000000002"),
                dev("Near", "10.0.0.5", "wlan0", "aa0000000003"),
            ),
        )
        assertEquals(
            listOf(
                "WIFI 10.0.0.0/20, 10.0.0.0/20: Back, Near",
                "USB",
                "CUSTOM 172.20.0.10 – 172.20.0.80: Far",
                "CUSTOM 10.0.8.1 – 10.0.8.254: ",
            ),
            describe(FinderBlocks.of(state)),
        )
    }

    @Test
    fun vpnsThatAreNotSweptGetTheirBlockAmongTheVpns() {
        val hint = VpnHint("tun1", "100.64.3.2", "100.64.3.0/24", overMobileData = false)
        val state = FinderState(networks = listOf(vpn, hotspot, wifi), vpnHints = listOf(hint))
        assertEquals(
            listOf(
                "WIFI 192.168.1.0/24: ",
                "HOTSPOT 10.218.70.0/24: ",
                "VPN 192.168.178.0/24: ",
                "VPN hint 100.64.3.2: ",
                "USB",
            ),
            describe(FinderBlocks.of(state)),
        )
    }

    @Test
    fun withoutAnyNetworkThereIsStillUsb() {
        assertEquals(listOf("USB"), describe(FinderBlocks.of(FinderState())))
    }
}
