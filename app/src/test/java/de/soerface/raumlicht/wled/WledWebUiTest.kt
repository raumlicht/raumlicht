package de.soerface.raumlicht.wled

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WledWebUiTest {
    @Test fun ipv4() = assertEquals("http://192.168.1.50/", WledWebUi.url("192.168.1.50"))
    @Test fun ipv4WithPort() = assertEquals("http://192.168.1.50:8080/", WledWebUi.url("192.168.1.50:8080"))
    @Test fun hostname() = assertEquals("http://wled-kitchen.local/", WledWebUi.url(" wled-kitchen.local "))
    @Test fun hostnameWithPort() = assertEquals("http://wled.local:8080/", WledWebUi.url("wled.local:8080"))
    @Test fun ipv6GetsBrackets() = assertEquals("http://[fd00::5]/", WledWebUi.url("fd00::5"))
    @Test fun ipv6WithZoneIsNull() { assertNull(WledWebUi.url("fe80::1%wlan0")); assertNull(WledWebUi.url("[fe80::1%25wlan0]:80")) }
    @Test fun ipv6InBrackets() = assertEquals("http://[fd00::5]/", WledWebUi.url("[fd00::5]"))
    @Test fun ipv6InBracketsWithPort() = assertEquals("http://[fd00::5]:8080/", WledWebUi.url("[fd00::5]:8080"))
    @Test fun urlKeepsSchemeDropsPath() = assertEquals("http://10.0.0.2/", WledWebUi.url("http://10.0.0.2/json/info"))
    @Test fun trailingSlash() = assertEquals("http://10.0.0.2/", WledWebUi.url("10.0.0.2/"))
    @Test fun emptyIsNull() { assertNull(WledWebUi.url("")); assertNull(WledWebUi.url("  ")) }
}
