package de.soerface.raumlicht.wled

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamLinkWatchTest {
    private var live = true
    private var reachable = true
    private var streaming = false
    private var monitors = 0

    private suspend fun info(): WledInfo {
        if (!reachable) throw WledException("unreachable")
        return WledInfo(live = live)
    }

    @Test
    fun lostWhileStreamingAndBackWhenTheStripFollowsAgain() = runTest {
        val watch = StreamLinkWatch({ streaming }, { monitors++; WledLinkMonitor(::info, { currentTime * 1_000_000 }) })
        backgroundScope.launch { watch.run() }
        testScheduler.advanceTimeBy(2_000)
        assertNull(watch.lost.value)
        assertEquals("no monitor while nothing streams", 0, monitors)

        streaming = true
        testScheduler.advanceTimeBy(2_000)
        assertNull(watch.lost.value)
        // the strip stops answering (Wi-Fi gone, WLED rebooting)
        reachable = false
        testScheduler.advanceTimeBy(4_500)
        assertNotNull(watch.lost.value)
        assertTrue(watch.lost.value!!, watch.lost.value!!.contains("did not answer"))
        // back
        reachable = true
        testScheduler.advanceTimeBy(1_600)
        assertNull(watch.lost.value)
        assertEquals(1, monitors)
    }

    @Test
    fun handingBackIsNotALostLink() = runTest {
        val watch = StreamLinkWatch({ streaming }, { monitors++; WledLinkMonitor(::info, { currentTime * 1_000_000 }) })
        backgroundScope.launch { watch.run() }
        streaming = true
        testScheduler.advanceTimeBy(2_000)
        // handed back: WLED leaves realtime mode, as it should
        streaming = false
        live = false
        testScheduler.advanceTimeBy(3_000)
        assertNull(watch.lost.value)
        // streaming again: a fresh monitor, WLED not live yet is not "lost"
        streaming = true
        testScheduler.advanceTimeBy(600)
        assertNull(watch.lost.value)
        assertEquals(2, monitors)
        live = true
        testScheduler.advanceTimeBy(1_100)
        live = false   // WLED left realtime mode while we stream
        testScheduler.advanceTimeBy(1_600)
        assertTrue(watch.lost.value!!, watch.lost.value!!.contains("left realtime"))
    }
}
