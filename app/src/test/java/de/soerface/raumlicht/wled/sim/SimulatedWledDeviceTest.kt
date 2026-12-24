package de.soerface.raumlicht.wled.sim

import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.rgb
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SimulatedWledDeviceTest {
    private val idleOrange = rgb(128, 80, 0)

    @Test
    fun infoAndPower() = runTest {
        val sim = SimulatedWledDevice(scope = backgroundScope, transport = SimulatedWledDevice.Transport.DIRECT)
        assertEquals(150, sim.info().leds.count)
        assertTrue(sim.state().on)
        assertEquals(LedFrame.solid(150, idleOrange), sim.leds.value)
        assertFalse(sim.setOn(false).on)
        assertEquals(LedFrame.black(150), sim.leds.value)
    }

    @Test
    fun realtimeFramesOverrideAndTimeOut() = runTest {
        val sim = SimulatedWledDevice(scope = backgroundScope, transport = SimulatedWledDevice.Transport.DIRECT)
        sim.setOn(false)
        val out = sim.openOutput(150)
        val red = LedFrame.solid(150, 0xFF0000)
        out.show(red)
        // realtime data is shown even when off, like WLED
        assertEquals(red, sim.leds.value)
        assertTrue(sim.inRealtime.value)
        advanceTimeBy(2400)
        assertEquals(red, sim.leds.value)
        advanceTimeBy(200)
        runCurrent()
        assertFalse(sim.inRealtime.value)
        assertEquals(LedFrame.black(150), sim.leds.value)
    }

    /** End to end: the real DdpOutput streams over loopback UDP into the simulator. */
    @Test
    fun streamsRealDdpOverLoopbackUdp() = runBlocking {
        val sim = SimulatedWledDevice()
        try {
            val out = sim.openOutput(150)
            val frame = LedFrame(150) { i -> rgb(i, 255 - i, 42) }
            out.show(frame)
            withTimeout(5000) { sim.leds.first { it == frame } }
            out.close()
        } finally {
            sim.close()
        }
    }

    @Test
    fun udpKeepAliveRestoresRealtimeMode() = runBlocking {
        val sim = SimulatedWledDevice(realtimeTimeoutMillis = 300)
        try {
            val out = sim.openOutput(150)
            out.show(LedFrame.solid(150, 0x0000FF))
            withTimeout(5000) { sim.inRealtime.first { it } }
            // keep-alive is 1 s, so with a 300 ms timeout the sim drops out and the keep-alive brings it back
            withTimeout(5000) { sim.inRealtime.first { !it } }
            withTimeout(5000) { sim.inRealtime.first { it } }
            assertTrue(sim.framesReceived.value >= 2)
            out.close()
        } finally {
            sim.close()
        }
    }
}
