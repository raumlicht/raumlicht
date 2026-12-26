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
    fun aPortErrorIsNotYetALossThreeInARowAre() {
        // one failed transfer may be a hiccup; unplugging is reported by Android's detach broadcast
        val esp = FakeWledEsp()
        val l = link(esp)
        l.connect()
        esp.unplugged = true
        val e = assertThrows(UsbWledException::class.java) { l.writeFrame(WledSerial.adalight(LedFrame.black(139))) }
        assertTrue(e.message!!.startsWith("USB:"))
        assertEquals(SerialWledLink.Phase.READY, l.phase)
        repeat(2) { assertThrows(UsbWledException::class.java) { l.writeFrame(WledSerial.adalight(LedFrame.black(139))) } }
        assertEquals(SerialWledLink.Phase.LOST, l.phase)
        assertEquals(3, l.frameErrors)
    }

    @Test
    fun slowNativeUsbTakesAFrameInSeveralWrites() {
        // the C3's USB-Serial/JTAG takes WLED's pace: one write gets only part of the frame
        val esp = FakeWledEsp(leds = 300, native = true)
        val l = link(esp)
        l.connect()
        // busy for 450 ms, then 2 bytes a ms: the first write gets only part of a chunk
        esp.stallUntil = esp.now + 450
        esp.takePerMs = 2
        l.writeFrame(WledSerial.adalight(LedFrame.solid(300, 0x102030)))
        assertTrue(esp.partialWrites >= 1)
        assertEquals(listOf(LedFrame.solid(300, 0x102030)), esp.frames)
        assertTrue(esp.idle)
        assertEquals(1, l.framesSent)
    }

    @Test
    fun aFrameWledDoesNotTakeInTimeIsDroppedNotLostAndFinishedBeforeAnythingElse() {
        val esp = FakeWledEsp(leds = 139, native = true)
        val l = link(esp)
        l.connect()
        // WLED stalls, then takes a trickle: only part of the frame goes out in time
        esp.stallUntil = esp.now + 900
        esp.takePerMs = 1
        val frame = WledSerial.adalight(LedFrame.solid(139, 0x0000ff))
        assertThrows(UsbTransientException::class.java) { l.writeFrame(frame) }
        assertEquals(SerialWledLink.Phase.READY, l.phase)
        assertFalse(esp.idle) // WLED's parser is inside the frame
        assertTrue(esp.frames.isEmpty())
        esp.takePerMs = Int.MAX_VALUE
        // a command goes only after the rest of the cut frame: never parsed as pixels
        val reply = l.command("{\"on\":false}")
        assertFalse(reply.state.on)
        assertFalse(esp.on)
        assertEquals(listOf(LedFrame.solid(139, 0x0000ff)), esp.frames)
        assertTrue(esp.idle)
    }

    @Test
    fun theNextFrameAlsoWaitsForTheRestOfACutOne() {
        val esp = FakeWledEsp(leds = 139, native = true)
        val l = link(esp)
        l.connect()
        esp.stallUntil = esp.now + 950
        esp.takePerMs = 1
        assertThrows(UsbTransientException::class.java) { l.writeFrame(WledSerial.adalight(LedFrame.solid(139, 1))) }
        esp.takePerMs = Int.MAX_VALUE
        l.writeFrame(WledSerial.adalight(LedFrame.solid(139, 2)))
        assertEquals(listOf(LedFrame.solid(139, 1), LedFrame.solid(139, 2)), esp.frames)
        assertEquals(1, l.frameErrors)
        assertEquals(1, l.framesSent)
    }

    @Test
    fun aStalledWledIsNotLost() {
        // WLED busy for seconds (a flash write): frames are dropped, the link stays
        val esp = FakeWledEsp(leds = 139, native = true)
        val l = link(esp)
        l.connect()
        esp.stallUntil = esp.now + 3_500
        repeat(3) { assertThrows(UsbTransientException::class.java) { l.writeFrame(WledSerial.adalight(LedFrame.solid(139, it))) } }
        assertEquals(SerialWledLink.Phase.READY, l.phase)
        l.writeFrame(WledSerial.adalight(LedFrame.solid(139, 9)))
        // none of the stalled frames was started: only the last one arrives
        assertEquals(listOf(LedFrame.solid(139, 9)), esp.frames)
        assertTrue(esp.idle)
    }

    @Test
    fun whileFramesFlowStatusQuestionsDoNotTouchThePort() {
        val esp = FakeWledEsp(leds = 139, native = true)
        val l = link(esp)
        l.connect()
        l.writeFrame(WledSerial.adalight(LedFrame.black(139)))
        val asked = esp.versionRequests
        val json = esp.jsonRequests
        val info = l.info(maxAgeMillis = 0)
        assertTrue(info.live)
        assertEquals("USB Adalight/TPM2", info.lm)
        assertTrue(l.ping())
        l.state(maxAgeMillis = 0)
        assertEquals(asked, esp.versionRequests)
        assertEquals(json, esp.jsonRequests)
        // the stream stopped: asked again
        esp.now += SerialWledLink.STREAMING_MILLIS
        assertTrue(l.ping())
        assertEquals(asked + 1, esp.versionRequests)
    }

    @Test
    fun reconnectFinishesACutFrame() {
        val esp = FakeWledEsp(leds = 139, native = true)
        val l = link(esp)
        l.connect()
        esp.stallUntil = esp.now + 950
        esp.takePerMs = 1
        assertThrows(UsbTransientException::class.java) { l.writeFrame(WledSerial.adalight(LedFrame.solid(139, 3))) }
        esp.takePerMs = Int.MAX_VALUE
        l.connect(bootMillis = 1_000)
        assertEquals(SerialWledLink.Phase.READY, l.phase)
        assertEquals(1, esp.frames.size)
    }

    @Test
    fun everyFrameIsConfirmedWithV() {
        val esp = FakeWledEsp(leds = 139, native = true)
        val l = link(esp)
        l.connect()
        val asked = esp.versionRequests
        repeat(3) { l.writeFrame(WledSerial.adalight(LedFrame.solid(139, it))) }
        assertEquals(asked + 3, esp.versionRequests)
        assertEquals(3L, l.framesSent)
        assertEquals(0L, l.unconfirmed)
        assertTrue(l.describe(), "native USB" in l.describe())
    }

    @Test
    fun nativeUsbSendsAFrameInChunksWledCanQueue() {
        // WLED shows a frame, then its loop is busy for 5 ms; its queue holds 256 bytes
        val esp = FakeWledEsp(leds = 300, native = true, rxQueue = 256, showMillis = 5)
        val l = link(esp)
        l.connect()
        repeat(5) { l.writeFrame(WledSerial.adalight(LedFrame.solid(300, 0x101010 * (it + 1)))) }
        assertEquals(0, esp.lost)
        assertEquals((1..5).map { LedFrame.solid(300, 0x101010 * it) }, esp.frames)
        assertEquals(0L, l.unconfirmed)
    }

    @Test
    fun bytesLostInAFullQueueAreFoundAndWledIsBroughtBackInStep() {
        // WLED's loop is busy (Wi-Fi) while a frame arrives: its queue overflows, bytes are
        // lost, the parser is out of step and takes our next bytes as pixels
        val shown = mutableListOf<LedFrame>()
        val esp = FakeWledEsp(leds = 139, native = true, rxQueue = 256, showMillis = 5, onFrame = { shown += it })
        val l = link(esp)
        l.connect()
        l.writeFrame(WledSerial.adalight(LedFrame.solid(139, 0x404040)))
        esp.busyUntil = esp.now + 20
        val frame = LedFrame.solid(139, 0x808080)
        l.writeFrame(WledSerial.adalight(frame))
        assertTrue(esp.lost > 0)
        // the `v` after the frame went unanswered: zeros brought the parser back to a header,
        // and the frame went again, whole
        assertEquals(1L, l.unconfirmed)
        assertEquals(1L, l.resyncs)
        assertTrue(esp.idle)
        assertEquals(frame, shown.last())
        // in step: the next frames arrive exactly as sent
        val next = LedFrame(139) { if (it % 2 == 0) 0xff0000 else 0x00ff00 }
        l.writeFrame(WledSerial.adalight(next))
        assertEquals(next, shown.last())
        assertEquals(1L, l.unconfirmed)
    }

    @Test
    fun withoutConfirmationLostBytesWouldShiftEveryLaterFrame() {
        // what the confirmation guards against: the fake's parser really goes out of step
        val esp = FakeWledEsp(leds = 139, native = true, rxQueue = 256)
        esp.busyUntil = 10
        esp.write(WledSerial.adalight(LedFrame.solid(139, 0x808080)), 100)
        assertTrue(esp.lost > 0)
        esp.now = 20
        esp.drain()
        assertFalse(esp.idle)
        val next = LedFrame(139) { if (it % 2 == 0) 0xff0000 else 0x00ff00 }
        esp.write(WledSerial.adalight(next), 100)
        // the next frame's header and pixels completed the broken one: wrong colours
        assertTrue(esp.frames.isNotEmpty())
        assertTrue(esp.frames.last() != next)
    }

    @Test
    fun liveFollowsOurFramesNotAnOldReply() {
        val esp = FakeWledEsp(leds = 139, native = true)
        val l = link(esp)
        l.connect() // its reply: not live
        l.writeFrame(WledSerial.adalight(LedFrame.black(139)))
        assertTrue(l.info().live)
        // frames stopped for longer than streaming, but WLED is still in realtime mode
        esp.now += SerialWledLink.STREAMING_MILLIS + 100
        assertTrue(l.info().live)
        // WLED's realtime timeout passed: no longer live
        esp.now += SerialWledLink.REALTIME_TIMEOUT_MILLIS
        assertFalse(l.info().live)
    }
}
