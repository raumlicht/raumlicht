package de.soerface.raumlicht.map

import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PaintSessionTest {
    private class Recorder(override val ledCount: Int) : LedOutput {
        val shown = mutableListOf<LedFrame>()
        override val lastFrame: StateFlow<LedFrame> = MutableStateFlow(LedFrame.black(ledCount))
        override suspend fun show(frame: LedFrame) { shown += frame }
        override fun release() {}
        override fun close() {}
    }

    private fun painter() = MapPainter(MapGeometry(FloatArray(10) { 10f * it }, FloatArray(10) { 0f }, 100f, 10f))

    @Test
    fun sendsChangesOnlyWhileStreaming() = runTest {
        val out = Recorder(10)
        val p = painter()
        val s = PaintSession(p, out, backgroundScope, clock = { testScheduler.currentTime })
        p.fillAll(0xFF0000)
        s.invalidate()
        runCurrent()
        assertEquals(0, out.shown.size)
        assertEquals(0xFF0000, s.display.value[0])

        s.start()
        runCurrent()
        assertEquals(1, out.shown.size)
        assertEquals(0xFF0000, out.shown.last()[0])
        // idle: no further frames (keep-alive is the output's job)
        advanceTimeBy(2000)
        assertEquals(1, out.shown.size)

        s.brightness = 0.5f
        runCurrent()
        assertEquals(0x400000, out.shown.last()[0])

        s.stop()
        p.clearAll()
        s.invalidate()
        advanceTimeBy(100)
        assertEquals(2, out.shown.size)
    }

    @Test
    fun lightTrailAnimatesUntilFadedThenStops() = runTest {
        val out = Recorder(10)
        val s = PaintSession(painter(), out, backgroundScope, clock = { testScheduler.currentTime }, frameMillis = 16)
        s.lightMove(40f, 0f, 40f, 0f, 15f, 0x00FF00)
        runCurrent()
        // the finger rests: LED 4 stays fully lit
        advanceTimeBy(1000)
        assertEquals(0x00FF00, out.shown.last()[4])
        val whileHeld = out.shown.size
        assertTrue("$whileHeld", whileHeld > 50)
        s.lightEnd()
        advanceTimeBy(250)
        val mid = (out.shown.last()[4] shr 8) and 0xFF
        assertTrue("$mid", mid in 60..200)
        advanceTimeBy(400)
        assertEquals(0, out.shown.last()[4])
        // and then it goes quiet
        val n = out.shown.size
        advanceTimeBy(1000)
        assertEquals(n, out.shown.size)
        assertEquals(0, s.display.value[4])
    }
}
