package de.soerface.raumlicht.playlist

import de.soerface.raumlicht.rooms.MapSegment
import de.soerface.raumlicht.rooms.RoomAddressing
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
import de.soerface.raumlicht.wled.RoomOutput
import de.soerface.raumlicht.wled.StreamLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AutoStopTest {
    private val min = 60_000L

    private class FakeHost(var devices: List<DeviceReach>) : AutoStop.Host {
        override var enabled = true
        override var uiVisible = false
        val calls = ArrayList<String>()
        val logs = ArrayList<String>()
        var onStopOutput: () -> Unit = {}
        override fun reachability() = RoomReach(devices)
        override fun log(message: String) { logs += message }
        override fun stopOutput() { calls += "output"; onStopOutput() }
        override fun releaseWakeLock() { calls += "wakeLock" }
        override fun leaveForeground() { calls += "foreground" }
        override fun postNotice() { calls += "notice" }
        val stopped get() = "notice" in calls
    }

    private fun offline(label: String = "a") = DeviceReach(label, answered = false, backingOff = true)
    private fun online(label: String = "a") = DeviceReach(label, answered = true)

    /** Runs the watch in [scope] on its virtual clock. */
    private fun TestScope.watch(host: FakeHost): AutoStop {
        val a = AutoStop(host, clock = { testScheduler.currentTime })
        backgroundScope.launch { a.run() }
        runCurrent()
        return a
    }

    @Test
    fun stopsAfterTenMinutesWithoutAnyDevice() = runTest {
        val host = FakeHost(listOf(offline("a"), offline("b")))
        watch(host)
        advanceTimeBy(10 * min - 1)
        assertFalse(host.stopped)
        advanceTimeBy(AutoStop.CHECK_MILLIS + 1)
        assertTrue(host.stopped)
        assertTrue(host.logs.last(), host.logs.last().startsWith("auto-stop: no WLED device reachable for 10 min"))
        assertTrue(host.logs.last(), host.logs.last().contains("a: no answer; b: no answer"))
    }

    @Test
    fun anyReachableDeviceResetsTheTimer() = runTest {
        val host = FakeHost(listOf(offline("a"), offline("b")))
        val a = watch(host)
        assertEquals(0L, a.since)
        advanceTimeBy(8 * min)
        // one of the two answers for a moment: the 10 minutes start over
        host.devices = listOf(offline("a"), online("b"))
        advanceTimeBy(AutoStop.CHECK_MILLIS)
        assertNull(a.since)
        host.devices = listOf(offline("a"), offline("b"))
        advanceTimeBy(9 * min)
        assertFalse(host.stopped)
        advanceTimeBy(min + AutoStop.CHECK_MILLIS)
        assertTrue(host.stopped)
        assertTrue(host.logs.any { it.startsWith("auto-stop timer reset after 8 min") })
    }

    @Test
    fun oneReachableDeviceKeepsItGoing() = runTest {
        val host = FakeHost(listOf(offline("a"), online("b")))
        watch(host)
        advanceTimeBy(60 * min)
        assertFalse(host.stopped)
    }

    @Test
    fun usbCountsAsConnection() = runTest {
        // its poll found nothing and its stream backs off, but the cable is in and WLED found on it
        val usb = DeviceReach("ESP", answered = false, backingOff = true, usbLinked = true)
        assertTrue(usb.reachable)
        assertFalse(usb.copy(usbLinked = false).reachable)
        assertTrue(usb.copy(usbLinked = false, answered = true, backingOff = false).reachable)
        val host = FakeHost(listOf(offline("net"), usb))
        watch(host)
        advanceTimeBy(30 * min)
        assertFalse(host.stopped)
        // unplugged: counts from then on
        host.devices = listOf(offline("net"), usb.copy(usbLinked = false))
        advanceTimeBy(10 * min + 2 * AutoStop.CHECK_MILLIS)
        assertTrue(host.stopped)
        assertTrue(host.logs.last(), host.logs.last().contains("ESP: USB not connected"))
    }

    @Test
    fun aStreamBackingOffIsNotReachable() {
        // the poll answered, but sending fails (e.g. no route): no connection
        assertFalse(DeviceReach("a", answered = true, backingOff = true).reachable)
        assertTrue(DeviceReach("a", answered = true, backingOff = false).reachable)
        assertFalse(RoomReach(emptyList()).any)
    }

    @Test
    fun visibleAppSuppressesItAndTheTimerStartsInTheBackground() = runTest {
        val host = FakeHost(listOf(offline()))
        host.uiVisible = true
        val a = watch(host)
        advanceTimeBy(30 * min)
        assertFalse(host.stopped)
        assertNull(a.since)
        // to the background: 10 minutes from now, not at once
        host.uiVisible = false
        advanceTimeBy(9 * min)
        assertFalse(host.stopped)
        // on screen again for a moment: starts over
        host.uiVisible = true
        advanceTimeBy(AutoStop.CHECK_MILLIS)
        host.uiVisible = false
        advanceTimeBy(9 * min)
        assertFalse(host.stopped)
        advanceTimeBy(min + AutoStop.CHECK_MILLIS)
        assertTrue(host.stopped)
        assertTrue(host.logs.any { it.contains("app on screen") })
    }

    @Test
    fun offNeverStops() = runTest {
        val host = FakeHost(listOf(offline()))
        host.enabled = false
        watch(host)
        advanceTimeBy(120 * min)
        assertFalse(host.stopped)
        assertTrue(host.calls.isEmpty())
    }

    private class CountingLock : StreamLock {
        var held = false
        override fun acquire() { held = true }
        override fun release() { held = false }
    }

    private class Recording(override val ledCount: Int) : LedOutput {
        var released = 0
        override val lastFrame: StateFlow<LedFrame> = MutableStateFlow(LedFrame.black(ledCount))
        override suspend fun show(frame: LedFrame) {}
        override fun release() { released++ }
        override fun close() {}
    }

    @Test
    fun stopPathReleasesLocksAndPostsTheNoticeOnce() = runTest {
        // the room streams with its Wi-Fi lock; the device has gone
        val wifi = CountingLock()
        val device = Recording(3)
        val room = RoomOutput(RoomAddressing(listOf(MapSegment("d", 3))), listOf(device), wifi)
        room.show(LedFrame(3) { 0xFF0000 })
        assertTrue(wifi.held)
        val host = FakeHost(listOf(offline()))
        host.onStopOutput = { room.release() }
        val a = watch(host)
        advanceTimeBy(10 * min + AutoStop.CHECK_MILLIS)
        assertTrue(a.stopped)
        // output first (Wi-Fi lock), then the wake lock, the ongoing notification, the notice
        assertEquals(listOf("output", "wakeLock", "foreground", "notice"), host.calls)
        assertFalse(wifi.held)
        assertEquals(1, device.released)
        // the watch has ended: nothing happens twice
        advanceTimeBy(30 * min)
        assertFalse(a.check())
        assertEquals(4, host.calls.size)
    }
}
