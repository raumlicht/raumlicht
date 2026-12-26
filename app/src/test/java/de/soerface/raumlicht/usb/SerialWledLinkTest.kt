package de.soerface.raumlicht.usb

import de.soerface.raumlicht.wled.LedFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SerialWledLinkTest {
    private fun link(esp: FakeWledEsp) = SerialWledLink(esp, clock = { esp.now }, sleep = { esp.now += it })

    @Test
    fun findsWledAndSwitchesToTheRateForItsLeds() {
        val esp = FakeWledEsp(leds = 139)
        val l = link(esp)
        val info = l.connect()
        assertEquals("Wohnzimmer", info.name)
        assertEquals(139, info.leds.count)
        assertEquals("a8032a1b2c3d", info.mac)
        assertEquals("2612142", l.version)
        assertEquals(230_400, l.baud)
        assertEquals(230_400, esp.espBaud)
        assertEquals(SerialWledLink.Phase.READY, l.phase)
        assertTrue(l.steps.toString(), l.steps.any { "230400" in it })
    }

    @Test
    fun manyLedsGetAFasterRate() {
        val esp = FakeWledEsp(leds = 600)
        val l = link(esp)
        l.connect()
        assertEquals(921_600, l.baud)
        assertEquals(921_600, esp.espBaud)
    }

    @Test
    fun waitsForWledToBoot() {
        // the cable powers the ESP: WLED answers only after its boot
        val esp = FakeWledEsp(bootUntil = 2_500)
        val l = link(esp)
        l.connect()
        assertEquals(SerialWledLink.Phase.READY, l.phase)
        assertTrue(esp.now >= 2_500)
    }

    @Test
    fun findsWledStillAtTheRateOfAnEarlierConnection() {
        // powered by its own supply, WLED kept the rate the app switched to last time
        val esp = FakeWledEsp(leds = 139)
        esp.espBaud = 460_800
        val l = link(esp)
        l.connect(bootMillis = 1_000)
        // fast enough already: it stays there
        assertEquals(460_800, l.baud)
        assertEquals(460_800, esp.espBaud)
        assertEquals(1, esp.jsonRequests)
    }

    @Test
    fun fallsBackWhenAnswersDoNotComeThroughAtTheFasterRate() {
        // e.g. a long cable: WLED's answers above 230400 arrive garbled
        val esp = FakeWledEsp(leds = 600, replyLimit = 230_400)
        val l = link(esp)
        l.connect()
        assertEquals(SerialWledLink.Phase.READY, l.phase)
        assertEquals(230_400, l.baud)
        assertEquals(230_400, esp.espBaud)
        assertTrue(l.steps.toString(), l.steps.any { "921600 baud failed" in it })
        // and it works there
        l.writeFrame(WledSerial.adalight(LedFrame.solid(600, 0x010203)))
        assertEquals(LedFrame.solid(600, 0x010203), esp.frames.last())
    }

    @Test
    fun esp8266OnACh340StepsDownToTheFastestRateThatWorks() {
        // 921600 does not come through on this board: each step is checked with v
        val esp = FakeWledEsp(leds = 600, replyLimit = 460_800)
        val l = link(esp)
        l.connect()
        assertEquals(460_800, l.baud)
        assertEquals(460_800, esp.espBaud)
        assertTrue(l.ping())
    }

    @Test
    fun nativeUsbSwitchesNothing() {
        val esp = FakeWledEsp(native = true)
        val l = link(esp)
        l.connect()
        assertEquals(WledSerial.DEFAULT_BAUD, esp.espBaud)
        assertEquals(0, l.wireMillis(1000))
    }

    @Test
    fun noWledSaysWhatToCheck() {
        val esp = FakeWledEsp(canTx = false) // an LED output on GPIO1
        val l = link(esp)
        val e = assertThrows(UsbWledException::class.java) { l.connect(bootMillis = 1_000) }
        assertTrue(e.message!!, e.message!!.startsWith("USB: no answer"))
        assertEquals(SerialWledLink.Phase.LOST, l.phase)
        // it tried every rate (twice), in simulated time well under a minute
        assertTrue(esp.now < 30_000)
    }

    @Test
    fun ignoresDebugOutput() {
        val esp = FakeWledEsp(debugLines = listOf("heap 123456", "{\"debug\":1}"))
        val l = link(esp)
        assertEquals(139, l.connect().leds.count)
    }

    @Test
    fun framesArriveAsAdalight() {
        val esp = FakeWledEsp(leds = 139)
        val l = link(esp)
        l.connect()
        val f = LedFrame(139) { it * 3 }
        l.writeFrame(WledSerial.adalight(f))
        l.writeFrame(WledSerial.adalight(LedFrame.black(139)))
        assertEquals(listOf(f, LedFrame.black(139)), esp.frames)
        assertEquals(2, l.framesSent)
        assertTrue(l.info(maxAgeMillis = 0).live)
    }

    @Test
    fun infoIsCachedAndOnlyCheckedWithV() {
        val esp = FakeWledEsp()
        val l = link(esp)
        l.connect()
        val json = esp.jsonRequests
        val v = esp.versionRequests
        l.info()
        l.info()
        assertEquals(json, esp.jsonRequests)
        assertEquals(v + 2, esp.versionRequests)
        esp.now += SerialWledLink.INFO_MAX_AGE_MILLIS
        l.info()
        assertEquals(json + 1, esp.jsonRequests)
    }

    @Test
    fun switchesOnAndOffAndAnswersAfterwards() {
        val esp = FakeWledEsp()
        val l = link(esp)
        l.connect()
        assertFalse(l.setOn(false).on)
        assertFalse(esp.on)
        // the byte after the JSON is discarded by WLED: the next command still works
        assertTrue(l.ping())
        assertTrue(l.setOn(true).on)
        l.command("{\"live\":false}")
        assertFalse(esp.live)
    }

    @Test
    fun wledRestartedIsLostAfterThreeUnansweredRequestsThenFoundAgain() {
        val esp = FakeWledEsp(leds = 139)
        val l = link(esp)
        l.connect()
        esp.reboot() // back at 115200, the link still at 230400
        repeat(3) { assertThrows(UsbWledException::class.java) { l.info(maxAgeMillis = 0) } }
        assertEquals(SerialWledLink.Phase.LOST, l.phase)
        assertThrows(UsbWledException::class.java) { l.writeFrame(WledSerial.adalight(LedFrame.black(139))) }
        l.connect()
        assertEquals(SerialWledLink.Phase.READY, l.phase)
        assertEquals(230_400, esp.espBaud)
    }

    @Test
    fun unpluggedIsLostAtOnce() {
        val esp = FakeWledEsp()
        val l = link(esp)
        l.connect()
        esp.unplugged = true
        val e = assertThrows(UsbWledException::class.java) { l.writeFrame(WledSerial.adalight(LedFrame.black(139))) }
        assertTrue(e.message!!.startsWith("USB:"))
        assertEquals(SerialWledLink.Phase.LOST, l.phase)
        assertEquals(1, l.frameErrors)
    }
}
