package de.soerface.raumlicht.diag

import de.soerface.raumlicht.wled.StreamStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamMeterTest {
    @Test
    fun rateAndLongestGap() {
        val m = StreamMeter(windowMillis = 5_000)
        var t = 0L
        repeat(50) { m.record(t); t += 20 }
        // one frame 150 ms late (a stalled thread)
        t += 130
        repeat(50) { m.record(t); t += 20 }
        val s = m.snapshot(t)
        assertEquals(150L, s.maxGapMillis)
        assertEquals(100, s.frames)
        assertEquals(99 * 1000f / (98 * 20 + 150), s.framesPerSecond, 0.01f)
    }

    @Test
    fun onlyTheWindowCounts() {
        val m = StreamMeter(windowMillis = 1_000)
        m.record(0)
        m.record(500) // a gap of 500 ms, then steady
        var t = 500L
        repeat(100) { t += 20; m.record(t) }
        val s = m.snapshot(t)
        assertEquals(20L, s.maxGapMillis)
        assertEquals(50f, s.framesPerSecond, 0.5f)
    }

    @Test
    fun nothingSent() {
        val s = StreamMeter().snapshot(10_000)
        assertEquals(0, s.frames)
        assertEquals(0f, s.framesPerSecond)
    }

    @Test
    fun statsInWords() {
        val stats = StreamStats("DDP", 3042, StreamMeter.Snapshot(49.8f, 62, 249), sendErrors = 17, retries = 4, maxRateAtError = 180, lastError = "sendto failed: EPERM")
        val text = stats.format()
        assertEquals("DDP 49.8/s, longest gap 62 ms, sent 3042, errors 17, retried 4, at most 180 datagrams/s before an error, last error: sendto failed: EPERM", text)
        assertTrue(StreamStats("USB", 1, StreamMeter.Snapshot(0f, 0, 0), 0, extra = "native USB").format().endsWith("[native USB]"))
    }
}
