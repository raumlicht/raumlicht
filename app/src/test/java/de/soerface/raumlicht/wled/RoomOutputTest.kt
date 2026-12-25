package de.soerface.raumlicht.wled

import de.soerface.raumlicht.rooms.MapSegment
import de.soerface.raumlicht.rooms.RoomAddressing
import de.soerface.raumlicht.wled.sim.SimulatedWledDevice
import de.soerface.raumlicht.wled.sim.VirtualLayout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class RoomOutputTest {
    private class Recording(override val ledCount: Int) : LedOutput {
        val shown = ArrayList<LedFrame>()
        var released = 0
        var answers = true
        override fun setReachable(reachable: Boolean) { answers = reachable }
        override val lastFrame: StateFlow<LedFrame> = MutableStateFlow(LedFrame.black(ledCount))
        override suspend fun show(frame: LedFrame) {
            require(frame.size == ledCount)
            shown += frame
        }
        override fun release() { released++ }
        override fun close() {}
    }

    private fun addressing(vararg n: Int) = RoomAddressing(n.mapIndexed { i, c -> MapSegment("d$i", c) })

    @Test
    fun framesAreSplitByDevice() = runTest {
        val a = Recording(3)
        val b = Recording(2)
        val room = RoomOutput(addressing(3, 2), listOf(a, b))
        assertEquals(5, room.ledCount)
        room.show(LedFrame(5) { it + 1 })
        assertEquals(listOf(1, 2, 3), a.shown.last().toIntArray().toList())
        assertEquals(listOf(4, 5), b.shown.last().toIntArray().toList())
        room.release()
        assertEquals(1, a.released)
        assertEquals(1, b.released)
    }

    private class CountingLock : StreamLock {
        var held = false
        override fun acquire() { held = true }
        override fun release() { held = false }
    }

    @Test
    fun offlineDeviceStillGetsFramesAndWifiLockOnlyWhileOneAnswers() = runTest {
        val a = Recording(2)
        val b = Recording(2)
        val lock = CountingLock()
        val room = RoomOutput(addressing(2, 2), listOf(a, b), lock)
        room.setReachable(1, false)
        assertTrue(a.answers)
        assertTrue(!b.answers)
        room.show(LedFrame.solid(4, 0x10))
        assertEquals(1, b.shown.size) // its output decides how often it sends
        assertTrue(lock.held)
        room.setReachable(0, false)
        assertTrue(!lock.held) // nobody answers: no Wi-Fi lock for the rare tries
        room.show(LedFrame.solid(4, 0x20))
        assertTrue(!lock.held)
        room.setReachable(1, true)
        assertTrue(b.answers)
        assertTrue(lock.held)
        room.release()
        assertTrue(!lock.held)
    }

    @Test
    fun oneDevicePassesFramesThrough() = runTest {
        val a = Recording(4)
        val room = RoomOutput(addressing(4), listOf(a))
        val f = LedFrame(4) { it }
        room.show(f)
        assertSame(f, a.shown.single())
    }

    @Test
    fun overlayTakesOneDeviceAndHandsItBack() = runTest {
        val a = Recording(2)
        val b = Recording(2)
        val room = RoomOutput(addressing(2, 2), listOf(a, b))
        room.show(LedFrame.solid(4, 0x10))
        room.overlay(1, LedFrame.solid(2, 0xFFFFFF))
        room.show(LedFrame.solid(4, 0x20)) // not sent to b while it blinks
        assertEquals(listOf(0x10, 0x20), a.shown.map { it[0] })
        assertEquals(listOf(0x10, 0xFFFFFF), b.shown.map { it[0] })
        room.overlay(1, null)
        assertEquals(0x20, b.shown.last()[0]) // follows the room again
        // not streaming: the overlay's end releases the device
        room.release()
        room.overlay(0, LedFrame.solid(2, 1))
        room.overlay(0, null)
        assertEquals(2, a.released)
    }

    @Test
    fun aDeadDeviceDoesNotStopTheOthers() = runTest {
        val dead = PacketSender { throw IOException("No route to host") }
        val live = ArrayList<ByteArray>()
        val ok = PacketSender { live += it }
        val outs = listOf(
            DdpOutput(3, dead, backgroundScope, minFrameIntervalMillis = 0),
            DdpOutput(2, ok, backgroundScope, minFrameIntervalMillis = 0),
        )
        val room = RoomOutput(addressing(3, 2), outs)
        room.show(LedFrame.solid(5, 0x112233))
        testScheduler.advanceTimeBy(5)
        assertTrue(live.isNotEmpty())
        assertEquals(1L, outs[0].sendErrors)
        assertTrue(room.describe(listOf("A", "B")).contains("A: DDP frames sent 0, send errors 1"))
    }

    @Test
    fun twoSimulatedDevicesOverUdpShowTheirPart() = runTest {
        val a = SimulatedWledDevice(VirtualLayout.create(ledCount = 10))
        val b = SimulatedWledDevice(VirtualLayout.create(ledCount = 6), rgbw = true)
        try {
            val room = RoomOutput(addressing(10, 6), listOf(a.openOutput(10), b.openOutput(6, rgbw = true)))
            val f = LedFrame(16) { if (it < 10) 0x0000FF else 0xFFA040 }
            room.show(f)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                kotlinx.coroutines.withTimeout(5_000) {
                    while (a.leds.value != LedFrame.solid(10, 0x0000FF) || b.leds.value != LedFrame.solid(6, 0xFFA040)) kotlinx.coroutines.delay(10)
                }
            }
            room.close()
        } finally {
            a.close()
            b.close()
        }
    }
}
