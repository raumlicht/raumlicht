package de.soerface.raumlicht.wled

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WledLinkMonitorTest {
    private var live = true
    private var reachable = true
    private suspend fun info(): WledInfo {
        if (!reachable) throw WledException("unreachable")
        return WledInfo(live = live)
    }

    @Test
    fun notLiveAfterLiveIsNotFollowing() = runTest {
        val m = WledLinkMonitor(::info, { currentTime * 1_000_000 })
        backgroundScope.launch { m.run() }
        testScheduler.advanceTimeBy(1_500)
        assertTrue(m.following())
        live = false
        testScheduler.advanceTimeBy(1_100)
        assertFalse(m.following())
        assertTrue(m.describe(), m.describe().contains("left realtime"))
        live = true
        testScheduler.advanceTimeBy(1_100)
        assertTrue(m.following())
    }

    @Test
    fun noAnswerForThreeSecondsIsNotFollowing() = runTest {
        val m = WledLinkMonitor(::info, { currentTime * 1_000_000 })
        backgroundScope.launch { m.run() }
        testScheduler.advanceTimeBy(1_500)
        reachable = false
        testScheduler.advanceTimeBy(2_000)
        assertTrue(m.following())
        testScheduler.advanceTimeBy(2_000)
        assertFalse(m.following())
        assertTrue(m.describe(), m.describe().contains("did not answer"))
    }

    @Test
    fun firmwareThatNeverReportsLiveDoesNotBlock() = runTest {
        live = false
        val m = WledLinkMonitor(::info, { currentTime * 1_000_000 })
        backgroundScope.launch { m.run() }
        testScheduler.advanceTimeBy(10_000)
        assertTrue(m.following())
        assertTrue(m.summary(), m.summary().contains("never reported live"))
    }
}
