package de.soerface.raumlicht.effects

import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EffectPlayerTest {
    private class Recorder(override val ledCount: Int) : LedOutput {
        val shown = mutableListOf<LedFrame>()
        override val lastFrame: StateFlow<LedFrame> = MutableStateFlow(LedFrame.black(ledCount))
        override suspend fun show(frame: LedFrame) { shown += frame }
        override fun release() {}
        override fun close() {}
    }

    private fun space() = EffectSpace(FloatArray(20) { it * 5f }, FloatArray(20) { 0f })

    @Test
    fun pacesFramesAndStopsCleanly() = runTest {
        val out = Recorder(20)
        val p = EffectPlayer(space(), out, backgroundScope, clock = { testScheduler.currentTime }, frameMillis = 20)
        p.effect = ChaseEffect()
        p.start()
        runCurrent()
        assertEquals(1, out.shown.size)
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(51, out.shown.size) // 50 fps
        assertTrue(p.playing)
        // effect time follows real time at speed 0.5 (factor 1)
        assertEquals(1.0, p.time, 1e-9)

        p.stop()
        assertFalse(p.playing)
        val n = out.shown.size
        advanceTimeBy(1000)
        assertEquals(n, out.shown.size)

        // restart continues where it was
        p.start()
        runCurrent()
        assertEquals(n + 1, out.shown.size)
        p.stop()
    }

    @Test
    fun speedScalesEffectTimeWithoutJumps() = runTest {
        val out = Recorder(20)
        val p = EffectPlayer(space(), out, backgroundScope, clock = { testScheduler.currentTime }, frameMillis = 20)
        p.params = EffectParams(speed = 1f) // 4x
        p.start()
        advanceTimeBy(500)
        runCurrent()
        assertEquals(2.0, p.time, 1e-9)
        p.params = EffectParams(speed = 0f) // 0.25x
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(2.25, p.time, 1e-9)
        p.stop()
    }

    @Test
    fun appliesBrightnessToWhatIsSentOnly() = runTest {
        val out = Recorder(20)
        val p = EffectPlayer(space(), out, backgroundScope, clock = { testScheduler.currentTime })
        p.effect = ChaseEffect()
        p.params = EffectParams(size = 0f, color = 0xFF0000)
        p.brightness = 0.5f
        p.start()
        runCurrent()
        p.stop()
        assertEquals(0xFF0000, p.display.value[0])
        assertEquals(0x400000, out.shown.last()[0])
    }

    @Test
    fun tapWhileStoppedUpdatesTheDisplay() = runTest {
        val out = Recorder(20)
        val p = EffectPlayer(space(), out, backgroundScope, clock = { testScheduler.currentTime })
        p.effect = RippleEffect(autoPeriod = 0.0)
        p.params = EffectParams(size = 0.3f)
        p.tap(0f, 0.5f)
        assertTrue(p.display.value[0] != 0)
        assertEquals(0, out.shown.size)
    }
}
