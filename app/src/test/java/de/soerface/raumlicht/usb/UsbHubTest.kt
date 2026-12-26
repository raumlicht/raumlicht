package de.soerface.raumlicht.usb

import de.soerface.raumlicht.wled.LedFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class UsbHubTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val hub = UsbHub(
        scope,
        newLink = { p -> (p as FakeWledEsp).let { esp -> SerialWledLink(esp, clock = { esp.now }, sleep = { esp.now += it }) } },
        reconnectMillis = 10,
        bootMillis = 1_000,
    )

    @After
    fun tearDown() = scope.cancel()

    private fun state(key: String, test: (UsbState?) -> Boolean): UsbState? = runBlocking {
        withTimeout(10_000) { hub.entries.first { l -> test(l.firstOrNull { it.key == key }?.state) } }.firstOrNull { it.key == key }?.state
    }

    @Test
    fun pluggedInWledBecomesReadyAndUsable() = runBlocking {
        val esp = FakeWledEsp(leds = 139)
        hub.attached("/dev/bus/usb/001/002", "CH340", permission = true) { esp }
        val s = state("/dev/bus/usb/001/002") { it is UsbState.Ready } as UsbState.Ready
        assertEquals("a8032a1b2c3d", s.mac)
        assertEquals(230_400, s.baud)
        val device = UsbWledDevice("A8:03:2A:1B:2C:3D", hub)
        assertEquals("Wohnzimmer", device.info().name)
        assertTrue(device.state().on)
        hub.sink("a8032a1b2c3d").write(WledSerial.adalight(LedFrame.solid(139, 0xFF0000)))
        assertEquals(LedFrame.solid(139, 0xFF0000), esp.frames.last())
        // attached again on the next refresh: nothing changes
        hub.attached("/dev/bus/usb/001/002", "CH340", permission = true) { error("not opened again") }
        assertEquals(1, hub.entries.value.size)
    }

    @Test
    fun waitsForThePermission() {
        val esp = FakeWledEsp()
        hub.attached("k", "CP210x", permission = false) { esp }
        assertEquals(UsbState.NoPermission, hub.entries.value.single().state)
        hub.permissionGranted("k")
        assertTrue(state("k") { it is UsbState.Ready } is UsbState.Ready)
    }

    @Test
    fun noWledShowsWhyAndRetries() {
        val esp = FakeWledEsp(canTx = false)
        hub.attached("k", "CH340", permission = true) { esp }
        val f = state("k") { it is UsbState.Failed } as UsbState.Failed
        assertTrue(f.message, f.message.startsWith("USB: no answer"))
        esp.canTx = true
        hub.retry("k")
        assertTrue(state("k") { it is UsbState.Ready } is UsbState.Ready)
    }

    @Test
    fun portThatCannotBeOpenedIsAFailure() {
        hub.attached("k", "CH340", permission = true) { throw IOException("no USB permission") }
        val f = state("k") { it is UsbState.Failed } as UsbState.Failed
        assertEquals("USB: no USB permission", f.message)
    }

    @Test
    fun unpluggedThenPluggedInAgain() = runBlocking {
        val esp = FakeWledEsp()
        hub.attached("k", "CH340", permission = true) { esp }
        state("k") { it is UsbState.Ready }
        val device = UsbWledDevice("a8032a1b2c3d", hub)
        hub.detached("k")
        assertTrue(esp.closed)
        assertNull(hub.link("a8032a1b2c3d"))
        val e = assertThrows(UsbWledException::class.java) { runBlocking { device.info() } }
        assertTrue(e.message!!.startsWith("USB: WLED not connected"))
        assertThrows(UsbWledException::class.java) { hub.sink("a8032a1b2c3d").write(byteArrayOf(1)) }
        // plugged in again (Android gives it a new device name)
        val again = FakeWledEsp()
        hub.attached("k2", "CH340", permission = true) { again }
        state("k2") { it is UsbState.Ready }
        assertEquals(139, device.info().leds.count)
        assertNotNull(hub.entry("a8032a1b2c3d"))
    }

    @Test
    fun wledRestartingIsFoundAgainByItself() = runBlocking {
        val esp = FakeWledEsp()
        hub.attached("k", "CH340", permission = true) { esp }
        state("k") { it is UsbState.Ready }
        val device = UsbWledDevice("a8032a1b2c3d", hub)
        esp.reboot()
        repeat(3) { runCatching { device.info() } }
        // lost after the third unanswered request: looked for again, at 115200 first
        state("k") { it is UsbState.Ready }
        assertEquals(139, device.info().leds.count)
        assertEquals(230_400, esp.espBaud)
    }

    @Test
    fun retainDropsWhatIsGone() {
        hub.attached("a", "CH340", permission = false) { FakeWledEsp() }
        hub.attached("b", "FTDI", permission = false) { FakeWledEsp() }
        hub.retain(setOf("b"))
        assertEquals(listOf("b"), hub.entries.value.map { it.key })
    }
}
