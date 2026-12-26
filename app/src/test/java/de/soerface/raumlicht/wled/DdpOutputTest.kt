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
        DdpOutput(leds, rec, backgroundScope, keepAliveMillis = 1000, minFrameIntervalMillis = 16, clockMillis = { testScheduler.currentTime })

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
        // a keep-alive exactly every second
        assertEquals(listOf(0L, 1000L, 2000L, 3000L), rec.times)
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

    @Test
    fun offlineDelayDoublesUpToTheLimit() {
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 15000L, 15000L), (0..5).map { DdpOutput.offlineDelayMillis(it, 1000, 15_000) })
        assertEquals(15000L, DdpOutput.offlineDelayMillis(Int.MAX_VALUE, 1000, 15_000))
    }

    /** Shows a new frame every 20 ms (an effect at 50 fps) until [until] ms. */
    private suspend fun TestScope.playEffect(out: DdpOutput, until: Long) {
        var i = 0
        while (testScheduler.currentTime < until) {
            out.show(LedFrame.solid(150, i++))
            advanceTimeBy(20)
        }
    }

    @Test
    fun offlineDeviceGetsOnlyRareTriesThatBackOff() = runTest {
        val rec = Recorder(this)
        val out = output(rec)
        out.setReachable(false)
        runCurrent()
        assertTrue(out.backingOff)
        playEffect(out, 31_000)
        // instead of ~1500 frames: one try after 1 s, then 2, 4, 8, 15 s apart (plus the 16 ms frame gap)
        assertEquals(listOf(1000L, 3016L, 7032L, 15048L, 30064L), rec.times)
        // the frame shown last stays the one handed over (the app's preview runs on)
        assertTrue(out.lastFrame.value != LedFrame.black(150))
    }

    @Test
    fun reachableAgainResumesAtOnceWithTheCurrentFrame() = runTest {
        val rec = Recorder(this)
        val out = output(rec)
        out.setReachable(false)
        runCurrent()
        playEffect(out, 5_000)
        val before = rec.sent.size
        out.show(LedFrame.solid(150, 0x0000AB))
        out.setReachable(true)
        runCurrent()
        assertEquals(before + 1, rec.sent.size)
        assertEquals(0xAB, rec.sent.last().second[12].toInt() and 0xFF)
        assertTrue(!out.backingOff)
        // and the full frame rate again
        playEffect(out, 6_000)
        assertTrue("${rec.sent.size - before}", rec.sent.size - before > 40)
    }

    @Test
    fun sendErrorsBackOffAndASendThatWorksEndsIt() = runTest {
        var failing = true
        val times = mutableListOf<Long>()
        val sender = PacketSender {
            times += testScheduler.currentTime
            if (failing) throw java.io.IOException("Network is unreachable")
        }
        val out = DdpOutput(150, sender, backgroundScope, keepAliveMillis = 1000, minFrameIntervalMillis = 16, clockMillis = { testScheduler.currentTime })
        runCurrent()
        playEffect(out, 10_000)
        // the first frame fails, then tries 1 s, 2 s, 4 s apart instead of 50 per second
        assertEquals(listOf(0L, 1000L, 3016L, 7032L), times)
        assertEquals(4L, out.sendErrors)
        assertTrue(out.backingOff)
        failing = false
        playEffect(out, 30_000)
        assertTrue(!out.backingOff)
        assertTrue(times.count { it > 20_000 } > 400)
    }

    @Test
    fun aSendThePhoneRefusesOnceIsRetriedAtOnce() = runTest {
        var refuse = 0
        val times = mutableListOf<Long>()
        val sender = PacketSender {
            times += testScheduler.currentTime
            if (refuse > 0) {
                refuse--
                throw java.io.IOException("sendto failed: EPERM (Operation not permitted)")
            }
        }
        val out = DdpOutput(150, sender, backgroundScope, keepAliveMillis = 1000, minFrameIntervalMillis = 16, clockMillis = { testScheduler.currentTime })
        refuse = 1
        out.show(LedFrame.solid(150, 1))
        runCurrent()
        advanceTimeBy(10)
        // refused, then sent 4 ms later: no error, no back-off
        assertEquals(listOf(0L, 4L), times)
        assertEquals(0L, out.sendErrors)
        assertEquals(1L, out.retriedSends)
        assertEquals(1L, out.framesSent)
        assertTrue(!out.backingOff)
        assertTrue(out.describe(), out.describe().contains("retried 1"))
    }

    @Test
    fun aFrameRefusedTwiceIsSentAgainAfterTheFrameGapNotASecondLater() = runTest {
        var refuse = 0
        val times = mutableListOf<Long>()
        val sender = PacketSender {
            times += testScheduler.currentTime
            if (refuse > 0) {
                refuse--
                throw java.io.IOException("sendto failed: EPERM (Operation not permitted)")
            }
        }
        val out = DdpOutput(150, sender, backgroundScope, keepAliveMillis = 1000, minFrameIntervalMillis = 16, clockMillis = { testScheduler.currentTime })
        refuse = 2
        out.show(LedFrame.solid(150, 1))
        runCurrent()
        advanceTimeBy(100)
        // the frame gap counts from its first try
        assertEquals(listOf(0L, 4L, 16L), times)
        assertEquals(1L, out.sendErrors)
        assertEquals(1L, out.framesSent)
        assertTrue(!out.backingOff)
    }

    @Test
    fun refusedForGoodBacksOffAfterAFewTries() = runTest {
        val times = mutableListOf<Long>()
        val sender = PacketSender {
            times += testScheduler.currentTime
            throw java.io.IOException("sendto failed: EPERM (Operation not permitted)")
        }
        val out = DdpOutput(150, sender, backgroundScope, keepAliveMillis = 1000, minFrameIntervalMillis = 16, clockMillis = { testScheduler.currentTime })
        out.show(LedFrame.solid(150, 1))
        runCurrent()
        advanceTimeBy(500)
        // 4 frame tries (each with its retry), then the back-off
        assertEquals(8, times.size)
        assertTrue(out.backingOff)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsWrongFrameSize() = runTest {
        output(Recorder(this)).show(LedFrame.black(3))
    }

    @Test
    fun statsAndLogForTheDiagnostics() = runTest {
        de.soerface.raumlicht.diag.AppLog.buffer.clear()
        var fail = 0
        val rec = Recorder(this)
        val sender = PacketSender { p -> if (fail > 0) { fail--; throw java.io.IOException("sendto failed: ENETUNREACH") }; rec.send(p) }
        val out = DdpOutput(150, sender, backgroundScope, clockMillis = { testScheduler.currentTime })
        runCurrent()
        repeat(50) {
            out.show(LedFrame.solid(150, it))
            advanceTimeBy(20)
        }
        val s = out.stats()
        assertEquals("DDP", s.transport)
        assertEquals(50L, s.framesSent)
        assertEquals(50f, s.rate.framesPerSecond, 1f)
        fail = 1
        out.show(LedFrame.solid(150, 1))
        runCurrent()
        assertEquals(1L, out.stats().sendErrors)
        assertEquals("sendto failed: ENETUNREACH", out.stats().lastError)
        val log = de.soerface.raumlicht.diag.AppLog.buffer.lines()
        assertTrue(log.toString(), log.any { "ddp: send failed: sendto failed: ENETUNREACH" in it })
    }

    @Test
    fun aFrameEvery20MillisGoesOutAtOnceEvenIfOneComesEarly() = runTest {
        val rec = Recorder(this)
        val out = output(rec)
        runCurrent()
        // frames at 0, 20, 31 (early: paced to 36), 60
        for ((at, c) in listOf(0L to 1, 20L to 2, 31L to 3, 60L to 4)) {
            advanceTimeBy(at - testScheduler.currentTime)
            out.show(LedFrame.solid(150, c))
            runCurrent()
        }
        advanceTimeBy(10)
        assertEquals(listOf(0L, 20L, 36L, 60L), rec.times)
        assertEquals(listOf(1, 2, 3, 4), rec.sent.map { it.second[12].toInt() })
    }
}
