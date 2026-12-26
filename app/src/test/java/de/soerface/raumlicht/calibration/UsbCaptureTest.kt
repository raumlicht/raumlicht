package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.CaptureSimSupport.simulate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.minutes

/**
 * The capture end to end over a USB cable: the runner, [de.soerface.raumlicht.usb.SerialLedOutput],
 * [de.soerface.raumlicht.usb.SerialWledLink] and a simulated WLED on an ESP32-C3's native USB
 * (#10): a 256-byte receive queue that drops what does not fit, and a loop that is busy now and
 * then (Wi-Fi), so bytes get lost.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UsbCaptureTest {
    @Test
    fun withoutFrameConfirmationLostBytesShowWrongPatterns() = runTest(timeout = 10.minutes) {
        // what anselm saw: LEDs in wrong colours, patterns mixed
        val run = simulate(CaptureSimSupport.Sim(usb = CaptureSimSupport.UsbSim(confirm = false)))
        val esp = run.esp!!
        assertTrue(esp.lost > 0)
        assertTrue("WLED showed frames we never sent", esp.frames.any { it !in run.usbSent })
    }

    @Test
    fun withFrameConfirmationTheCaptureSucceedsAndWledNeverShowsAWrongFrameForLong() = runTest(timeout = 10.minutes) {
        val run = simulate(CaptureSimSupport.Sim(usb = CaptureSimSupport.UsbSim()))
        val esp = run.esp!!
        val link = run.usbLink!!
        assertTrue("no bytes were lost: the test shows nothing", esp.lost > 0)
        assertTrue(link.describe(), link.resyncs > 0)
        // a broken frame is followed at once by the right one: never two wrong frames in a row
        val wrong = esp.frames.map { it !in run.usbSent }
        assertTrue(wrong.zipWithNext().none { (a, b) -> a && b })
        val done = run.completed
        assertTrue("capture: ${run.outcome}", done != null)
        assertTrue("strip reported lost", run.progress.none { it.stripLost })
        val acc = run.accuracy!!
        assertTrue("accuracy: $acc", acc.foundFraction >= 0.9f)
    }
}
