package de.soerface.ledstrip.calibration3d

import de.soerface.ledstrip.calibration.sim.Layout3DShape
import de.soerface.ledstrip.calibration.sim.LedHistory
import de.soerface.ledstrip.calibration.sim.VirtualCameraConfig
import de.soerface.ledstrip.calibration.sim.VirtualLayout3D
import de.soerface.ledstrip.calibration.sim.VirtualWalk
import de.soerface.ledstrip.mapping3d.LedStatus
import de.soerface.ledstrip.mapping3d.Mapping3DTestSupport
import de.soerface.ledstrip.wled.sim.SimulatedWledDevice
import de.soerface.ledstrip.wled.sim.VirtualLayout
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The demo mode's whole 3D walk on the JVM: a simulated WLED device shows the status colours,
 * the virtual camera walks around the tree, the preview analysis counts needy LEDs, the
 * auto-capture fires by itself, the real CalibrationRunner and decoder capture each view and the
 * reconstruction locates the LEDs.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalStdlibApi::class)
class WalkSessionTest {
    private class Rig(val session: WalkSession, val walk: VirtualWalk, val device: SimulatedWledDevice, val layout: VirtualLayout3D)

    private fun TestScope.rig(ledCount: Int = 150): Rig {
        val device = SimulatedWledDevice(VirtualLayout.create(ledCount = ledCount), backgroundScope, SimulatedWledDevice.Transport.DIRECT)
        val clock = { testScheduler.currentTime * 1_000_000 }
        val history = LedHistory(device.leds.value, clock)
        backgroundScope.launch(Dispatchers.Unconfined) { device.leds.collect { history.record(it) } }
        val layout = VirtualLayout3D.create(Layout3DShape.TREE, ledCount)
        val walk = VirtualWalk(layout, history, clock, cameraConfig = VirtualCameraConfig(noise = 3f, fastNoise = true))
        backgroundScope.launch { walk.feedSensors() }
        val dispatcher = coroutineContext[CoroutineDispatcher]!!
        val session = WalkSession(ledCount, device.openOutput(ledCount), walk, walk, backgroundScope, clock = clock, work = dispatcher, reconstruction = dispatcher)
        return Rig(session, walk, device, layout)
    }

    /** Advances virtual time in 100 ms steps until [done] or [timeoutMillis]; returns whether it happened. */
    private fun TestScope.advanceUntil(timeoutMillis: Long, done: () -> Boolean): Boolean {
        var t = 0L
        while (t < timeoutMillis) {
            if (done()) return true
            testScheduler.advanceTimeBy(100)
            testScheduler.runCurrent()
            t += 100
        }
        return done()
    }

    @Test
    fun walkAroundTheTreeAutoCapturesAndLocatesEveryLed() = runTest {
        val r = rig()
        val s = r.session
        s.start()
        // before the first view: the strip is dim white, the hint asks for the first view
        testScheduler.advanceTimeBy(200)
        testScheduler.runCurrent()
        assertEquals(StatusAnimation.WHITE_DIM, r.device.leds.value[0])
        assertEquals(WalkHint.FIRST_VIEW, s.state.value.hint)

        val angles = listOf(0.0, 40.0, 80.0, 120.0, 160.0, 200.0, 240.0, 280.0, 320.0)
        var sawCountdown = false
        for ((k, az) in angles.withIndex()) {
            r.walk.walkTo(az)
            val captured = advanceUntil(40_000) {
                if (s.state.value.auto.phase == AutoPhase.COUNTDOWN) sawCountdown = true
                s.state.value.viewCount == k + 1 && s.state.value.phase == WalkPhase.WALK
            }
            val st = s.state.value
            println("view ${k + 1} at $az°: captured=$captured needy=${st.needyInView} counts=${st.counts} hint=${st.hint} error=${st.error} msg=${st.message}")
            assertTrue("no auto-capture at $az°: ${st.hint} ${st.auto} needy ${st.needyInView}", captured)
            assertNull(st.error)
            if (k == 0) {
                // between captures the strip shows the statuses: the seen LEDs blink amber / located dim green, unseen ones red
                assertTrue(st.statuses!!.any { it == LedStatus.UNSEEN })
            }
            if (st.complete) break
        }
        assertTrue(sawCountdown)
        val st = s.state.value
        val map = s.result()
        val acc = Mapping3DTestSupport.accuracy(map, r.layout)
        println("walk: ${st.viewCount} views, ${st.counts}, $acc")
        assertTrue(st.views.all { it.linked })
        assertTrue("located ${map.locatedCount}", map.locatedCount >= 145)
        assertTrue(acc.toString(), acc.meanCm < 1.0 && acc.maxCm < 3.0)
        // after the walk, nothing more is captured at the same spot
        val views = st.viewCount
        advanceUntil(5_000) { false }
        assertEquals(views, s.state.value.viewCount)
        s.stop()
    }

    @Test
    fun staysAtTheSameSpotAfterACapture() = runTest {
        val r = rig()
        val s = r.session
        s.start()
        assertTrue(advanceUntil(30_000) { s.state.value.viewCount == 1 && s.state.value.phase == WalkPhase.WALK })
        // standing still: no second capture, the hint says to walk on
        advanceUntil(8_000) { false }
        assertEquals(1, s.state.value.viewCount)
        // the hint says where to go instead
        assertEquals(WalkHint.GUIDE, s.state.value.hint)
        val g = s.state.value.guidance!!
        println("guidance after the first view: $g")
        assertTrue(g.toString(), g.arrow == GuidanceArrow.WALK_LEFT || g.arrow == GuidanceArrow.WALK_RIGHT)
        // walking only 10° is not enough
        r.walk.walkTo(10.0)
        advanceUntil(8_000) { false }
        assertEquals(1, s.state.value.viewCount)
        // 30° is
        r.walk.walkTo(30.0)
        val ok = advanceUntil(30_000) { s.state.value.viewCount == 2 && s.state.value.phase == WalkPhase.WALK }
        assertTrue(s.state.value.toString(), ok)
        // remove the last view again
        s.removeView(s.viewIds.last())
        advanceUntil(1_000) { s.state.value.viewCount == 1 }
        assertEquals(1, s.state.value.viewCount)
        s.stop()
    }
}
