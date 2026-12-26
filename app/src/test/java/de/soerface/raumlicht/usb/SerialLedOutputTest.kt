package de.soerface.raumlicht.usb

import de.soerface.raumlicht.wled.LedFrame
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SerialLedOutputTest {
    private class Sink(val scope: TestScope, val baud: Int = 230_400) : FrameSink {
        val sent = mutableListOf<Pair<Long, ByteArray>>()
        var fail = false
        var busy = 0
        override fun write(frame: ByteArray) {
            if (fail) throw UsbWledException("USB: WLED not connected")
            if (busy > 0) {
                busy--
                throw UsbTransientException("USB: busy")
            }
            sent += scope.testScheduler.currentTime to frame
        }
        override fun wireMillis(bytes: Int): Long = WledSerial.wireMillis(bytes, baud)
        val times get() = sent.map { it.first }
    }

    private fun TestScope.output(sink: Sink, leds: Int = 139) = SerialLedOutput(leds, sink, backgroundScope)

    @Test
    fun keepsAliveEverySecond() = runTest {
        val sink = Sink(this)
        val out = output(sink)
        runCurrent()
        out.show(LedFrame.solid(139, 0x123456))
        runCurrent()
        advanceTimeBy(2_500)
        // 139 LEDs at 230400 baud: 19 ms on the wire (+1), longer than the 16 ms minimum
        assertEquals(listOf(0L, 1_020L, 2_040L), sink.times)
        assertEquals("Ada", String(sink.sent[0].second, 0, 3))
    }

    @Test
    fun pacesFramesByTheCableAndDropsTheOnesInBetween() = runTest {
        val sink = Sink(this, baud = 115_200) // 423 B: 37 ms on the wire
        val out = output(sink)
        runCurrent()
        repeat(20) { i ->
            out.show(LedFrame.solid(139, i))
            advanceTimeBy(5) // the effect makes a frame every 5 ms
        }
        advanceTimeBy(100)
        // never faster than the wire: 38 ms apart; 20 frames in 100 ms become 3, the newest last
        assertTrue(sink.times.toString(), sink.times.zipWithNext().all { (a, b) -> b - a >= 38 })
        assertTrue(sink.sent.size <= 4)
        val last = sink.sent.last().second
        assertEquals(19, last[8].toInt())
    }

    @Test
    fun backsOffWhileUnpluggedAndResumesAtOnce() = runTest {
        val sink = Sink(this)
        val out = output(sink)
        runCurrent()
        sink.fail = true
        out.show(LedFrame.solid(139, 1))
        runCurrent()
        assertEquals(1, out.sendErrors)
        advanceTimeBy(10_000)
        // 1 s, 2 s, 4 s ... apart, not every keep-alive
        assertTrue(out.sendErrors.toString(), out.sendErrors in 3..5)
        sink.fail = false
        out.setReachable(false)
        out.setReachable(true) // plugged in again: the poll finds it
        runCurrent()
        assertEquals(1, sink.sent.size)
        assertEquals(LedFrame.solid(139, 1), LedFrame.fromRgbBytes(sink.sent[0].second.copyOfRange(6, sink.sent[0].second.size)))
    }

    @Test
    fun releaseStopsSending() = runTest {
        val sink = Sink(this)
        val out = output(sink)
        runCurrent()
        out.show(LedFrame.black(139))
        runCurrent()
        out.release()
        advanceTimeBy(5_000)
        assertEquals(1, sink.sent.size)
        out.close()
    }

    @Test
    fun aBusyLinkDropsFramesWithoutBackingOff() = runTest {
        val sink = Sink(this)
        val out = output(sink)
        runCurrent()
        sink.busy = 2
        out.show(LedFrame.solid(139, 1))
        runCurrent()
        assertEquals(1, out.sendErrors)
        assertFalse(out.backingOff)
        out.show(LedFrame.solid(139, 2))
        advanceTimeBy(30)
        out.show(LedFrame.solid(139, 3))
        advanceTimeBy(30)
        // dropped twice, the third frame goes at the normal pace, not after a 1 s back-off
        assertEquals(2, out.sendErrors)
        assertEquals(1, sink.sent.size)
        assertEquals(3, sink.sent[0].second[8].toInt())
        assertEquals("USB: busy", out.lastSendError)
    }

    @Test
    fun awaitSentReturnsOnceTheFrameIsWritten() = runTest {
        val sink = Sink(this)
        val out = output(sink)
        runCurrent()
        out.show(LedFrame.solid(139, 1))
        advanceTimeBy(100) // sent, waiting for the next frame
        out.show(LedFrame.solid(139, 2))
        var sentWhenDone = -1
        val waiter = launch {
            out.awaitSent()
            sentWhenDone = sink.sent.size
        }
        runCurrent()
        assertFalse(waiter.isActive)
        assertEquals(2, sentWhenDone)
        assertEquals(2, sink.sent[1].second[8].toInt())
    }

    @Test
    fun awaitSentWaitsForTheFramePacing() = runTest {
        val sink = Sink(this, baud = 115_200) // 38 ms per frame
        val out = output(sink)
        runCurrent()
        out.show(LedFrame.solid(139, 1))
        runCurrent()
        out.show(LedFrame.solid(139, 2)) // has to wait for the wire
        val start = testScheduler.currentTime
        var doneAt = -1L
        launch {
            out.awaitSent()
            doneAt = testScheduler.currentTime
        }
        advanceTimeBy(200)
        assertEquals(38L, doneAt - start)
        assertEquals(2, sink.sent.size)
    }

    @Test
    fun awaitSentDoesNotWaitWhileOffline() = runTest {
        val sink = Sink(this)
        val out = output(sink)
        runCurrent()
        out.setReachable(false)
        out.show(LedFrame.solid(139, 1))
        var done = false
        launch {
            out.awaitSent()
            done = true
        }
        runCurrent()
        assertTrue(done)
    }
}
