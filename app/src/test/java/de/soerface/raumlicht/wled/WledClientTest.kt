package de.soerface.raumlicht.wled

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WledClientTest {
    private val sampleInfo = javaClass.getResource("/wled_info.json")!!.readText()

    @Test
    fun parsesInfo() {
        val info = WledClient.parseInfo(sampleInfo)
        assertEquals("Living Room", info.name)
        assertEquals("0.15.0", info.ver)
        assertEquals(150, info.leds.count)
        assertFalse(info.leds.rgbw)
        assertEquals("esp32", info.arch)
        assertEquals("aabbccddeeff", info.mac)
    }

    @Test
    fun parsesMinimalInfo() {
        val info = WledClient.parseInfo("""{"name":"x"}""")
        assertEquals("x", info.name)
        assertEquals(0, info.leds.count)
    }

    @Test(expected = WledException::class)
    fun rejectsGarbage() {
        WledClient.parseInfo("<html>not wled</html>")
    }

    @Test
    fun parsesState() {
        val state = WledClient.parseState("""{"on":true,"bri":128,"transition":7,"ps":-1,"seg":[]}""")
        assertTrue(state.on)
        assertEquals(128, state.bri)
    }

    @Test
    fun parsesHosts() {
        assertEquals("http://192.168.1.50/", WledClient.parseHost("192.168.1.50").toString())
        assertEquals("http://wled.local:8080/", WledClient.parseHost(" wled.local:8080/ ").toString())
        assertEquals("http://10.0.0.2/", WledClient.parseHost("http://10.0.0.2/json/info").toString())
    }

    @Test
    fun ipv6HostWithPort() {
        assertEquals("[fd00::5]:8080", WledClient.hostWithPort("fd00::5", 8080))
        assertEquals("fd00::5", WledClient.hostWithPort("fd00::5", 80))
        assertEquals("192.168.1.50:8080", WledClient.hostWithPort("192.168.1.50", 8080))
        assertEquals("wled.local", WledClient.hostWithPort("wled.local", 0))
        val url = WledClient.parseHost(WledClient.hostWithPort("fd00::5", 8080))
        assertEquals("http://[fd00::5]:8080/", url.toString())
        assertEquals("fd00::5", url.host)
        assertEquals(8080, url.port)
        assertEquals("http://[fd00::5]:8080/", WledWebUi.url(WledClient.hostWithPort("fd00::5", 8080)))
    }

    @Test
    fun parsesIpv6Hosts() {
        val bare = WledClient.parseHost("fd00::5")
        assertEquals("http://[fd00::5]/", bare.toString())
        assertEquals("fd00::5", bare.host)
        assertEquals(80, bare.port)
        val withPort = WledClient.parseHost("[fd00::5]:8080")
        assertEquals("http://[fd00::5]:8080/", withPort.toString())
        assertEquals(8080, withPort.port)
        assertEquals("http://[fd00::5]/", WledClient.parseHost("[fd00::5]").toString())
        // hostWithPort's output for port 80 is a bare address: parseHost must take it too
        assertEquals("fd00::5", WledClient.parseHost(WledClient.hostWithPort("fd00::5", 80)).host)
    }

    @Test
    fun hostWithPortKeepsBrackets() {
        assertEquals("[fd00::5]:8080", WledClient.hostWithPort("[fd00::5]", 8080))
        assertEquals("[fd00::5]", WledClient.hostWithPort("[fd00::5]", 80))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptyHost() {
        WledClient.parseHost("  ")
    }

    private lateinit var server: MockWebServer

    @Before
    fun startServer() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun stopServer() {
        server.close()
    }

    private fun client() = WledClient("${server.hostName}:${server.port}")

    @Test
    fun fetchesInfo() = runTest {
        server.enqueue(MockResponse.Builder().body(sampleInfo).build())
        val info = client().info()
        assertEquals(150, info.leds.count)
        assertEquals("/json/info", server.takeRequest().url.encodedPath)
    }

    @Test
    fun postsOnState() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"on":false,"bri":100}""").build())
        val state = client().setOn(false)
        assertFalse(state.on)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/json/state", request.url.encodedPath)
        assertEquals("""{"on":false,"v":true}""", request.body!!.utf8())
    }

    @Test(expected = WledException::class)
    fun httpErrorBecomesWledException() = runTest {
        server.enqueue(MockResponse.Builder().code(500).build())
        client().info()
    }

    @Test
    fun listsFiles() = runTest {
        server.enqueue(MockResponse.Builder().body("""[{"name":"cfg.json","type":"file","size":3012},{"name":"/a.gif","type":"file","size":7}]""").build())
        assertEquals(mapOf("cfg.json" to 3012L, "a.gif" to 7L), client().files())
        assertEquals("/edit?func=list", server.takeRequest().target)
    }

    @Test
    fun uploadsAFile() = runTest {
        server.enqueue(MockResponse.Builder().body("File Uploaded!").build())
        val bytes = ByteArray(10_000) { it.toByte() }
        val progress = ArrayList<Float>()
        client().upload("raumlicht-1.gif", bytes) { progress.add(it) }
        val r = server.takeRequest()
        assertEquals("POST", r.method)
        assertEquals("/upload", r.target)
        assertTrue(r.headers["Content-Type"]!!.startsWith("multipart/form-data; boundary="))
        val body = r.body!!.toByteArray()
        val text = String(body, Charsets.ISO_8859_1)
        assertTrue(text, "filename=\"/raumlicht-1.gif\"" in text.substringBefore("\r\n\r\n"))
        val start = text.indexOf("\r\n\r\n") + 4
        assertTrue(bytes.contentEquals(body.copyOfRange(start, start + bytes.size)))
        assertEquals(1f, progress.last())
        assertEquals(progress.sorted(), progress)
    }

    @Test
    fun deletesWithAnOrigin() = runTest {
        server.enqueue(MockResponse.Builder().body("File deleted").build())
        client().deleteFile("raumlicht-1.gif")
        val r = server.takeRequest()
        assertEquals("/raumlicht-1.gif", r.url.queryParameter("path"))
        assertEquals("delete", r.url.queryParameter("func"))
        // the address, not the name: WLED 16.1 refuses names it does not know to be local
        val address = java.net.InetAddress.getByName(server.hostName).hostAddress!!
        val literal = if (':' in address) "\\[[0-9a-f:]+]" else Regex.escape(address)
        assertTrue(r.headers["Origin"]!!, Regex("http://$literal:${server.port}").matches(r.headers["Origin"]!!))
    }

    @Test
    fun deletesWithTheAddressAsOriginForAnyName() = runTest {
        server.enqueue(MockResponse.Builder().body("File deleted").build())
        val dns = object : okhttp3.Dns {
            override fun lookup(hostname: String) = java.net.InetAddress.getAllByName(server.hostName).toList()
        }
        WledClient("wled.home:${server.port}", WledClient.defaultHttpClient.newBuilder().dns(dns).build()).deleteFile("raumlicht-1.gif")
        val r = server.takeRequest()
        assertEquals("wled.home:${server.port}", r.headers["Host"])
        assertFalse("wled" in r.headers["Origin"]!!)
    }

    @Test
    fun aLockedWledSaysSo() = runTest {
        server.enqueue(MockResponse.Builder().code(401).build())
        val e = runCatching { client().files() }.exceptionOrNull() as WledException
        assertEquals(401, e.httpCode)
    }
}
