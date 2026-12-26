package de.soerface.raumlicht.discovery

import de.soerface.raumlicht.wled.WledInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WledFinderTest {
    private fun wled(mac: String, name: String = "WLED", count: Int = 30) =
        WledInfo(name = name, mac = mac, brand = "WLED", vid = 2405180, leds = WledInfo.Leds(count = count))

    /** A fake network: host -> (answer delay, info or null = no WLED); unknown hosts never answer. */
    private class FakeNet(
        val devices: Map<String, WledInfo?>,
        val nodes: Map<String, List<String>> = emptyMap(),
        val delayMillis: (String) -> Long = { 50 },
    ) : WledProbe {
        var inFlight = 0
        var maxInFlight = 0
        val asked = ArrayList<String>()

        override suspend fun info(host: String): WledInfo? {
            synchronized(this) { asked += host; inFlight++; maxInFlight = maxOf(maxInFlight, inFlight) }
            try {
                if (host !in devices) {
                    delay(60_000) // no such host: the connect hangs until the finder's timeout
                    return null
                }
                delay(delayMillis(host))
                return devices[host]
            } finally {
                synchronized(this) { inFlight-- }
            }
        }

        override suspend fun nodes(host: String): List<String> = nodes[host].orEmpty()
    }

    @Test
    fun sweepFindsWledsWithBoundedConcurrencyAndShortTimeouts() = runTest {
        val net = FakeNet(
            mapOf(
                "192.168.1.20" to wled("a8032a000001", "Shelf"),
                "192.168.1.31" to wled("a8032a000002", "Window"),
                "192.168.1.1" to WledInfo(name = "router"), // answers JSON, but no WLED
            ),
        )
        val finder = WledFinder(net, concurrency = 32, probeTimeoutMillis = 800)
        val hosts = ScanPlan.targets(listOf(SeenNetwork(NetKind.WIFI, false, listOf("wlan0"), listOf("192.168.1.57" to 24))), emptyList())
            .single().autoHosts().map(Ipv4::format)
        assertEquals(253, hosts.size)
        finder.sweep(hosts)
        assertEquals(listOf("Shelf", "Window"), finder.found.value.map { it.info.name }.sorted())
        assertTrue("max in flight ${net.maxInFlight}", net.maxInFlight <= 32)
        assertEquals(32, finder.maxInFlight)
        assertEquals(253, finder.probed.value)
        // 253 addresses, 32 at a time, 0.8 s each for the silent ones: ~6.4 s, not 253 * 0.8
        assertTrue("took ${currentTime} ms", currentTime <= 8 * 800 + 100)
    }

    @Test
    fun sameMacUnderTwoAddressesIsOneDevice() = runTest {
        val info = wled("a8032a000001", "Shelf")
        val net = FakeNet(mapOf("192.168.1.20" to info, "wled-shelf.local" to info))
        val finder = WledFinder(net, probeTimeoutMillis = 500)
        finder.offer("wled-shelf.local", FoundVia.MDNS)
        finder.sweep(listOf("192.168.1.20"))
        val found = finder.found.value.single()
        assertEquals("192.168.1.20", found.host) // the numeric address wins over the mDNS name
        assertEquals(setOf(FoundVia.MDNS, FoundVia.SWEEP), found.via)
        assertEquals("a8032a000001", found.mac)
    }

    @Test
    fun nodeListsAddDevicesOutsideTheSweep() = runTest {
        val net = FakeNet(
            devices = mapOf("192.168.1.20" to wled("a8032a000001"), "192.168.2.9" to wled("a8032a000009", "Garden")),
            nodes = mapOf("192.168.1.20" to listOf("192.168.2.9", "192.168.1.20")),
        )
        val finder = WledFinder(net, probeTimeoutMillis = 500)
        finder.sweep(listOf("192.168.1.20", "192.168.1.21"))
        val garden = finder.found.value.single { it.info.name == "Garden" }
        assertEquals(setOf(FoundVia.NODES), garden.via)
        // every host probed once
        assertEquals(net.asked.size, net.asked.toSet().size)
    }

    @Test
    fun severalNetworksEachThroughItsOwnProbeWithProgressPerNetwork() = runTest {
        val wifi = FakeNet(mapOf("192.168.1.20" to wled("a8032a000001", "Shelf")))
        val hotspot = FakeNet(
            mapOf("10.42.0.5" to wled("a8032a000002", "Desk")),
            nodes = mapOf("10.42.0.5" to listOf("10.42.0.6")),
        )
        val fallback = FakeNet(emptyMap())
        val order = ArrayList<String>()
        fun logged(p: WledProbe) = object : WledProbe by p {
            override suspend fun info(host: String): WledInfo? {
                synchronized(order) { order += host }
                return p.info(host)
            }
        }
        val finder = WledFinder(fallback, concurrency = 4, probeTimeoutMillis = 500)
        finder.offer("192.168.1.21", FoundVia.MDNS) // asked already: counted, not asked again
        finder.sweepParts(
            listOf(
                SweepPart("wifi", (20..29).map { "192.168.1.$it" }, logged(wifi)),
                SweepPart("hotspot", listOf("10.42.0.5", "10.42.0.4"), logged(hotspot)),
            ),
        )
        assertEquals(listOf("Shelf", "Desk"), finder.found.value.map { it.info.name }.sortedDescending())
        assertEquals(mapOf("wifi" to 10, "hotspot" to 2), finder.progress.value)
        // each network's hosts (and the node list of a device found there) went through its own probe
        assertTrue(wifi.asked.all { it.startsWith("192.168.1.") })
        assertFalse("192.168.1.21" in wifi.asked)
        assertEquals(setOf("10.42.0.5", "10.42.0.4", "10.42.0.6"), hotspot.asked.toSet())
        assertEquals(listOf("192.168.1.21"), fallback.asked)
        // interleaved: the hotspot did not wait for the Wi-Fi's ten addresses
        assertEquals(listOf("192.168.1.20", "10.42.0.5", "10.42.0.4", "192.168.1.22"), order.take(4))
    }

    @Test
    fun nodeFilterKeepsNodesOut() = runTest {
        val net = FakeNet(
            devices = mapOf("10.42.0.5" to wled("a8032a000001"), "192.168.2.9" to wled("a8032a000009", "Garden")),
            nodes = mapOf("10.42.0.5" to listOf("192.168.2.9")),
        )
        val finder = WledFinder(net, probeTimeoutMillis = 500)
        finder.nodeFilter = { it.startsWith("10.42.0.") }
        finder.sweep(listOf("10.42.0.5"))
        assertEquals(listOf("10.42.0.5"), net.asked)
    }

    @Test
    fun theSameAddressOnTwoNetworksIsTwoDevices() = runTest {
        // the Wi-Fi and the VPN's LAN are both 192.168.178.0/24, with different strips on .20
        val wifi = FakeNet(mapOf("192.168.178.20" to wled("a8032a0000aa", "Desk"), "192.168.178.30" to wled("", "Shelf")))
        val vpn = FakeNet(mapOf("192.168.178.20" to wled("a8032a0000bb", "Home"), "192.168.178.30" to wled("", "Old")))
        val finder = WledFinder(FakeNet(emptyMap()), probeTimeoutMillis = 500)
        val hosts = listOf("192.168.178.20", "192.168.178.30")
        finder.sweepParts(
            listOf(
                SweepPart("w", hosts, wifi, network = "wifi"),
                SweepPart("v", hosts, vpn, network = "vpn"),
            ),
        )
        val found = finder.found.value
        assertEquals(4, found.size)
        assertEquals(setOf("Desk" to "wifi", "Home" to "vpn", "Shelf" to "wifi", "Old" to "vpn"), found.map { it.info.name to it.network }.toSet())
        // every address asked once per network
        assertEquals(hosts, vpn.asked.sorted())
        assertEquals(2, found.map { it.key }.filter { it.startsWith("host:") }.toSet().size)
    }

    @Test
    fun aProbeThatThrowsCountsAsNoAnswer() = runTest {
        val net = object : WledProbe {
            override suspend fun info(host: String): WledInfo? = throw IllegalStateException("boom")
            override suspend fun nodes(host: String): List<String> = emptyList()
        }
        val finder = WledFinder(net)
        assertNull(finder.offer("10.0.0.1", FoundVia.MANUAL))
        assertTrue(finder.found.value.isEmpty())
    }

    @Test
    fun wledIsRecognisedByBrand() {
        assertTrue(WledFinder.isWled(wled("x")))
        assertTrue(WledFinder.isWled(WledInfo(vid = 2101010, leds = WledInfo.Leds(count = 10)))) // very old, no brand
        assertFalse(WledFinder.isWled(WledInfo(brand = "Tasmota", vid = 1, leds = WledInfo.Leds(count = 1))))
        assertFalse(WledFinder.isWled(WledInfo()))
    }

    @Test
    fun httpProbeAgainstAFakeWled() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse.Builder().body("""{"ver":"0.15.0","name":"Shelf","brand":"WLED","mac":"a8032a000001","leds":{"count":139,"rgbw":false},"vid":2405180}""").build())
        server.enqueue(MockResponse.Builder().body("""{"nodes":[{"name":"Garden","type":32,"ip":"192.168.2.9","age":2,"vid":2405180}]}""").build())
        server.start()
        try {
            val probe = HttpWledProbe()
            val host = "${server.hostName}:${server.port}"
            val info = probe.info(host)!!
            assertEquals("Shelf", info.name)
            assertEquals(139, info.leds.count)
            assertEquals(listOf("192.168.2.9"), probe.nodes(host))
        } finally {
            server.close()
        }
    }
}
