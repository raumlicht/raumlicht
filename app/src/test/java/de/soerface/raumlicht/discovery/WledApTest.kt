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
    fun hostsOnTheApAsTheClientsReadThem() {
        // WledClient.parseHost makes 4.3.2.1 of these: they must not go through the default routing
        assertTrue(WledAp.isApHost("https://4.3.2.1"))
        assertTrue(WledAp.isApHost("HTTP://4.3.2.1"))
        assertTrue(WledAp.isApHost(" http://4.3.2.7:8080/json "))
        assertTrue(WledAp.isApHost("4.3.2.1/"))
        assertFalse(WledAp.isApHost("https://4.3.3.1"))
        assertFalse(WledAp.isApHost("http://[fd00::5]:80"))
        assertFalse(WledAp.isApHost(""))
    }

    @Test
    fun credentialsOnlyFromTheConnectedRequest() {
        assertNull(WledAp.credentials(null))
        assertEquals("secret99" to false, WledAp.credentials(WledAp.Request(WledAp.SsidMatch.Exact("Kitchen"), "secret99")))
        assertEquals(null to true, WledAp.credentials(WledAp.Request(WledAp.SsidMatch.Prefix("WLED"), null)))
    }

    @Test
    fun webUiOfAWledOnAnApOnlyWhileTheDefaultNetworkIsThatAp() {
        // a normal address: always
        assertTrue(WledAp.webUiReachable("192.168.1.30", "wifi@100", null))
        // on an AP: not while the default network is mobile data / another Wi-Fi (null)
        assertFalse(WledAp.webUiReachable("4.3.2.1", "ap@200", null))
        // the default network is the AP it was found on
        assertTrue(WledAp.webUiReachable("4.3.2.1", "ap@200", 200))
        // another AP is the default (the one found on is the app's own request)
        assertFalse(WledAp.webUiReachable("4.3.2.1", "ap@200", 300))
        // found by the default routing (mDNS) while the default is an AP
        assertTrue(WledAp.webUiReachable("4.3.2.1", null, 300))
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

    @Test
    fun bssidIsStoredOnlyWhenAndroidTellsIt() {
        assertEquals("aa:bb:cc:dd:ee:01", WledAp.normalizeBssid(" AA:BB:CC:DD:EE:01 "))
        // redacted without the location permission, unknown, broadcast, malformed: nothing to store
        assertNull(WledAp.normalizeBssid("02:00:00:00:00:00"))
        assertNull(WledAp.normalizeBssid("00:00:00:00:00:00"))
        assertNull(WledAp.normalizeBssid("ff:ff:ff:ff:ff:ff"))
        assertNull(WledAp.normalizeBssid(null))
        assertNull(WledAp.normalizeBssid(""))
        assertNull(WledAp.normalizeBssid("aabbccddee01"))

        val link = ApLink("WLED-AP", "wled1234")
        assertEquals(link.copy(bssid = "aa:bb:cc:dd:ee:01"), WledAp.withBssid(link, "AA:BB:CC:DD:EE:01"))
        assertNull(WledAp.withBssid(link, "02:00:00:00:00:00"))
        assertNull(WledAp.withBssid(link, null))
        // already stored: no change
        assertNull(WledAp.withBssid(link.copy(bssid = "aa:bb:cc:dd:ee:01"), "aa:bb:cc:dd:ee:01"))
        // another AP confirmed later replaces it
        assertEquals("aa:bb:cc:dd:ee:02", WledAp.withBssid(link.copy(bssid = "aa:bb:cc:dd:ee:01"), "aa:bb:cc:dd:ee:02")?.bssid)
        // a device on 4.3.2.1 saved without its AP gets one
        assertEquals(ApLink(bssid = "aa:bb:cc:dd:ee:01"), WledAp.withBssid(null, "aa:bb:cc:dd:ee:01"))
    }

    @Test
    fun bssidIsKeptWhileTheApKeepsItsName() {
        val old = ApLink("WLED-AP", "secret12", bssid = "aa:bb:cc:dd:ee:01")
        assertEquals("aa:bb:cc:dd:ee:01", WledAp.linkFor(WledAp.ApConfig("WLED-AP", false), null, null, null, old).bssid)
        assertNull(WledAp.linkFor(WledAp.ApConfig("Kitchen", false), null, null, null, old).bssid)
    }

    @Test
    fun requestAsksForTheSavedBssidAndFallsBackOnceToTheName() {
        val link = ApLink("WLED-AP", "secret12", bssid = "aa:bb:cc:dd:ee:01")
        val r = WledAp.requestFor(link)
        assertEquals(WledAp.Request(WledAp.SsidMatch.Exact("WLED-AP"), "secret12", "aa:bb:cc:dd:ee:01"), r)
        assertNull(WledAp.requestFor(link, withBssid = false).bssid)
        // Android found no AP with that BSSID: once more by name only, then the request is over
        val byName = WledAp.fallback(r)
        assertEquals(r.copy(bssid = null), byName)
        assertNull(WledAp.fallback(byName!!))
        // a redacted BSSID saved by an older version is not asked for
        assertNull(WledAp.requestFor(link.copy(bssid = "02:00:00:00:00:00")).bssid)
        assertNull(WledAp.requestFor(ApLink("WLED-AP")).bssid)
    }

    @Test
    fun askingAgainUsesTheBssidOnlyIfTheWrongDeviceWasOnAnotherAp() {
        val link = ApLink("WLED-AP", bssid = "aa:bb:cc:dd:ee:01")
        val retries = WledAp.WrongApRetries()
        assertTrue(retries.next())
        // the phone is on another AP (or Android does not say which): ask for the saved one
        assertEquals("aa:bb:cc:dd:ee:01", WledAp.requestAgain(link, "aa:bb:cc:dd:ee:09", retries).bssid)
        assertEquals("aa:bb:cc:dd:ee:01", WledAp.requestAgain(link, null, retries).bssid)
        // another WLED answers on exactly the saved AP: it is not this device's any more, by name
        assertNull(WledAp.requestAgain(link, "AA:BB:CC:DD:EE:01", retries).bssid)
        // from the second request on: by name only
        assertTrue(retries.next())
        assertNull(WledAp.requestAgain(link, "aa:bb:cc:dd:ee:09", retries).bssid)
    }

    @Test
    fun wrongDeviceRetriesStopAfterTheLimitUntilReset() {
        val retries = WledAp.WrongApRetries(max = 3)
        repeat(3) {
            assertTrue(WledAp.shouldAskAgain(other = true, right = false, retries = retries))
            assertTrue(retries.next())
        }
        assertEquals(3, retries.count)
        assertTrue(retries.exhausted)
        assertFalse(WledAp.shouldAskAgain(other = true, right = false, retries = retries))
        assertFalse(retries.next())
        assertEquals(3, retries.count)
        // the user's "try again"
        retries.reset()
        assertFalse(retries.exhausted)
        assertTrue(WledAp.shouldAskAgain(other = true, right = false, retries = retries))
        // the right device answered: the streak is over
        retries.next()
        retries.next()
        retries.rightDevice()
        assertEquals(0, retries.count)
    }

    @Test
    fun noNewRequestWhileADeviceOnTheApIsRightOrNoneIsWrong() {
        val retries = WledAp.WrongApRetries()
        // another of the room's strips answers as itself on this AP: switching would lose it
        assertFalse(WledAp.shouldAskAgain(other = true, right = true, retries = retries))
        assertFalse(WledAp.shouldAskAgain(other = false, right = false, retries = retries))
    }
}
