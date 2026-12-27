package de.soerface.raumlicht.discovery

import de.soerface.raumlicht.rooms.ApLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WledApTest {
    @Test
    fun emptyNameMeansAnyWledAp() {
        assertEquals(WledAp.SsidMatch.Prefix("WLED"), WledAp.ssidMatch(""))
        assertEquals(WledAp.SsidMatch.Prefix("WLED"), WledAp.ssidMatch("  "))
        assertEquals(WledAp.SsidMatch.Prefix("WLED"), WledAp.ssidMatch(null as String?))
        assertEquals(WledAp.SsidMatch.Prefix("WLED"), WledAp.ssidMatch("*"))
    }

    @Test
    fun typedNameIsExactUnlessItEndsInAStar() {
        assertEquals(WledAp.SsidMatch.Exact("Kitchen-LEDs"), WledAp.ssidMatch(" Kitchen-LEDs "))
        assertEquals(WledAp.SsidMatch.Prefix("Kitchen"), WledAp.ssidMatch("Kitchen*"))
        assertEquals(WledAp.SsidMatch.Prefix("Kitchen"), WledAp.ssidMatch("Kitchen *"))
    }

    @Test
    fun savedLinkAsksForItsExactNameElseAnyWled() {
        assertEquals(WledAp.SsidMatch.Exact("WLED-AP"), WledAp.ssidMatch(ApLink(ssid = "WLED-AP")))
        assertEquals(WledAp.SsidMatch.Prefix("WLED"), WledAp.ssidMatch(ApLink()))
        assertEquals(WledAp.SsidMatch.Prefix("WLED"), WledAp.ssidMatch(null as ApLink?))
    }

    @Test
    fun matching() {
        assertTrue(WledAp.matches(WledAp.SsidMatch.Prefix("WLED"), "WLED-AP"))
        assertFalse(WledAp.matches(WledAp.SsidMatch.Prefix("WLED"), "FRITZ!Box"))
        assertTrue(WledAp.matches(WledAp.SsidMatch.Exact("WLED-AP"), "WLED-AP"))
        assertFalse(WledAp.matches(WledAp.SsidMatch.Exact("WLED-AP"), "WLED-AP2"))
        // name not known (no location permission): counts
        assertTrue(WledAp.matches(WledAp.SsidMatch.Exact("WLED-AP"), null))
    }

    @Test
    fun ssidAsAndroidReportsIt() {
        assertEquals("WLED-AP", WledAp.normalizeSsid("\"WLED-AP\""))
        assertEquals("WLED-AP", WledAp.normalizeSsid("WLED-AP"))
        assertNull(WledAp.normalizeSsid("<unknown ssid>"))
        assertNull(WledAp.normalizeSsid("\"\""))
        assertNull(WledAp.normalizeSsid(null))
        assertNull(WledAp.normalizeSsid("0x"))
    }

    @Test
    fun wpa2Passwords() {
        assertNull(WledAp.passwordProblem("wled1234"))
        assertEquals(WledAp.PasswordProblem.TOO_SHORT, WledAp.passwordProblem("wled123"))
        assertEquals(WledAp.PasswordProblem.TOO_SHORT, WledAp.passwordProblem(""))
        assertEquals(WledAp.PasswordProblem.TOO_LONG, WledAp.passwordProblem("x".repeat(64)))
        assertNull(WledAp.passwordProblem("x".repeat(63)))
        assertEquals(WledAp.PasswordProblem.NOT_ASCII, WledAp.passwordProblem("wländ1234"))
    }

    @Test
    fun passwordToConnectWith() {
        assertEquals("wled1234", WledAp.passwordFor(null))
        assertEquals("wled1234", WledAp.passwordFor(ApLink(ssid = "WLED-AP")))
        assertEquals("secret99", WledAp.passwordFor(ApLink(ssid = "x", password = "secret99")))
        assertNull(WledAp.passwordFor(ApLink(ssid = "x", open = true)))
    }

    @Test
    fun hostsOnTheAp() {
        assertTrue(WledAp.isApHost("4.3.2.1"))
        assertTrue(WledAp.isApHost("4.3.2.1:80"))
        assertTrue(WledAp.isApHost("http://4.3.2.1/"))
        assertFalse(WledAp.isApHost("4.3.3.1"))
        assertFalse(WledAp.isApHost("192.168.1.50"))
        assertFalse(WledAp.isApHost("wled.local"))
        assertFalse(WledAp.isApHost("fd00::5"))
    }

    @Test
    fun apLinkFromGatewayOrAddress() {
        // WLED's DHCP: the phone gets 4.3.2.x/24, gateway 4.3.2.1
        assertTrue(WledAp.isApLink(listOf("4.3.2.2" to 24), listOf("4.3.2.1")))
        // without a router option in DHCP: still the subnet
        assertTrue(WledAp.isApLink(listOf("4.3.2.7" to 24), emptyList()))
        assertTrue(WledAp.isApLink(emptyList(), listOf("4.3.2.1")))
        assertFalse(WledAp.isApLink(listOf("192.168.178.20" to 24), listOf("192.168.178.1")))
        assertFalse(WledAp.isApLink(emptyList(), emptyList()))
    }

    @Test
    fun apConfigFromJsonCfg() {
        val cfg = """{"rev":[1,0],"id":{"name":"WLED"},"nw":{"ins":[{"ssid":"Home","pskl":10}]},"ap":{"ssid":"Kitchen-LEDs","pskl":8,"chan":1,"hide":0,"behav":1,"ip":[4,3,2,1]}}"""
        assertEquals(WledAp.ApConfig("Kitchen-LEDs", open = false), WledAp.parseApConfig(cfg))
        assertEquals(WledAp.ApConfig("WLED-AP", open = true), WledAp.parseApConfig("""{"ap":{"ssid":"WLED-AP","pskl":0}}"""))
        assertEquals(WledAp.ApConfig(null, null), WledAp.parseApConfig("""{"ap":{}}"""))
        assertNull(WledAp.parseApConfig("""{"nw":{}}"""))
        assertNull(WledAp.parseApConfig("not json"))
    }

    @Test
    fun linkKeepsWhatIsKnown() {
        // WLED says its name and that it has a password; the finder's password is kept
        assertEquals(
            ApLink("Kitchen-LEDs", "secret99", open = false),
            WledAp.linkFor(WledAp.ApConfig("Kitchen-LEDs", false), ssid = null, password = "secret99", open = false),
        )
        // nothing from WLED (settings PIN): Android's name, the old password
        assertEquals(
            ApLink("WLED-AP", "old-pass1", open = false),
            WledAp.linkFor(null, ssid = "WLED-AP", password = null, open = null, old = ApLink("Old", "old-pass1")),
        )
        // open AP: no password kept
        assertEquals(ApLink("WLED-AP", null, open = true), WledAp.linkFor(WledAp.ApConfig("WLED-AP", true), null, "wled1234", false))
        // joined in the settings, nothing known: any WLED AP with the default password
        assertEquals(ApLink(null, null, false), WledAp.linkFor(null, null, null, null))
    }
}
