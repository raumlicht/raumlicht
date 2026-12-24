package de.soerface.raumlicht.wled

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DdpOutputTest {
    private class Recorder(val scope: TestScope) : PacketSender {
        val sent = mutableListOf<Pair<Long, ByteArray>>()
        var closed = false
        override fun send(packet: ByteArray) {
            sent += scope.testScheduler.currentTime to packet
        }
        override fun close() { closed = true }
        val times get() = sent.map { it.first }
        val sequences get() = sent.map { it.second[1].toInt() }
    }

    private fun TestScope.output(rec: Recorder, leds: Int = 150) =
        DdpOutput(leds, rec, backgroundScope, keepAliveMillis = 1000, minFrameIntervalMillis = 16)

    @Test
    fun sendsNothingBeforeFirstFrame() = runTest {
        val rec = Recorder(this)
        output(rec)
        advanceTimeBy(5000)
        assertTrue(rec.sent.isEmpty())
    }

    @Test
    fun sendsImmediatelyThenKeepsAliveEverySecond() = runTest {
        val rec = Recorder(this)
        val out = output(rec)
        runCurrent()
        out.show(LedFrame.solid(150, 0x123456))
        runCurrent()
        assertEquals(listOf(0L), rec.times)
        advanceTimeBy(3500)
        // the next wait starts after the 16 ms frame interval
        assertEquals(listOf(0L, 1016L, 2032L, 3048L), rec.times)
        assertEquals(LedFrame.solid(150, 0x123456), LedFrame.fromRgbBytes(rec.sent.last().second.copyOfRange(10, 460)))
    }

    @Test
    fun capsFrameRateAndSendsLatestFrame() = runTest {
        val rec = Recorder(this)
        val out = output(rec)
        runCurrent()
        repeat(10) { out.show(LedFrame.solid(150, it)) }
        runCurrent()
        assertEquals(1, rec.sent.size) // first frame immediately
        advanceTimeBy(20)
        assertEquals(listOf(0L, 16L), rec.times) // then only the latest one, after 16 ms
        assertEquals(9, rec.sent.last().second[12].toInt())
    }

    @Test
    fun sequenceWrapsAround() = runTest {
        val rec = Recorder(this)
        val out = output(rec)
        runCurrent()
        repeat(17) {
            out.show(LedFrame.solid(150, it))
            advanceTimeBy(20)
        }
        assertEquals((1..15).toList() + listOf(1, 2), rec.sequences)
    }

    @Test
    fun multiPacketFramesShareSequence() = runTest {
        val rec = Recorder(this)
        val out = output(rec, leds = 1000)
        runCurrent()
        out.show(LedFrame.black(1000))
        out.show(LedFrame.solid(1000, 1)) // the latest frame is sent now and once more after 16 ms
        advanceTimeBy(20)
        assertEquals(listOf(1, 1, 1, 2, 2, 2), rec.sequences)
        assertEquals(listOf(0x40, 0x40, 0x41, 0x40, 0x40, 0x41), rec.sent.map { it.second[0].toInt() })
    }

    @Test
    fun releaseStopsKeepAliveAndShowResumes() = runTest {
        val rec = Recorder(this)
        val out = output(rec)
        runCurrent()
        out.show(LedFrame.black(150))
        runCurrent()
        out.release()
        advanceTimeBy(5000)
        assertEquals(1, rec.sent.size)
        out.show(LedFrame.black(150))
        runCurrent()
        assertEquals(2, rec.sent.size)
    }

    @Test
    fun closeStopsAndClosesSender() = runTest {
        val rec = Recorder(this)
        val out = output(rec)
        runCurrent()
        out.show(LedFrame.black(150))
        runCurrent()
        out.close()
        advanceTimeBy(5000)
        assertEquals(1, rec.sent.size)
        assertTrue(rec.closed)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsWrongFrameSize() = runTest {
        output(Recorder(this)).show(LedFrame.black(3))
    }
}
