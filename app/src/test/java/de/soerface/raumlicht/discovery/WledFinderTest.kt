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
        val hosts = Subnet.hosts("192.168.1.57", 24)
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
    fun subnetHosts() {
        val h = Subnet.hosts("10.0.5.200", 24)
        assertEquals(253, h.size)
        assertEquals("10.0.5.199", h[0]) // nearest first
        assertFalse("10.0.5.200" in h)
        assertFalse("10.0.5.0" in h)
        assertFalse("10.0.5.255" in h)
        // a larger network is limited to the own /24
        assertEquals(253, Subnet.hosts("10.0.5.200", 16).size)
        assertTrue(Subnet.hosts("10.0.5.200", 16).all { it.startsWith("10.0.5.") })
        // a smaller one is used as it is
        assertEquals(listOf("192.168.1.3", "192.168.1.5"), Subnet.hosts("192.168.1.4", 29).take(2))
        assertEquals(5, Subnet.hosts("192.168.1.4", 29).size)
        assertTrue(Subnet.hosts("fe80::1", 64).isEmpty())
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
