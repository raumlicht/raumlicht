package de.soerface.raumlicht.calibration3d

import de.soerface.raumlicht.calibration.sim.Layout3DShape
import de.soerface.raumlicht.calibration.sim.LedHistory
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.calibration.sim.VirtualLayout3D
import de.soerface.raumlicht.calibration.sim.VirtualWalk
import de.soerface.raumlicht.mapping3d.LedStatus
import de.soerface.raumlicht.mapping3d.Mapping3DTestSupport
import de.soerface.raumlicht.wled.sim.SimulatedWledDevice
import de.soerface.raumlicht.wled.sim.VirtualLayout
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
import de.soerface.raumlicht.calibration.CalibrationPatterns
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput

/**
 * The demo mode's whole 3D walk on the JVM: a simulated WLED device shows the status colours,
 * the virtual camera walks around the tree, the preview analysis counts needy LEDs, the
 * auto-capture fires by itself, the real CalibrationRunner and decoder capture each view and the
 * reconstruction locates the LEDs.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalStdlibApi::class)
class WalkSessionTest {
    private class Rig(val session: WalkSession, val walk: VirtualWalk, val device: SimulatedWledDevice, val layout: VirtualLayout3D)

    /** Records every frame shown, with the walk phase at that moment. */
    private class Recording(val inner: LedOutput) : LedOutput by inner {
        var phase: () -> WalkPhase = { WalkPhase.WALK }
        val shown = ArrayList<Pair<LedFrame, WalkPhase>>()
        override suspend fun show(frame: LedFrame) {
            synchronized(shown) { shown += frame to phase() }
            inner.show(frame)
        }
    }

    private fun TestScope.rig(ledCount: Int = 150, distanceCm: Double = 200.0, wrap: (LedOutput) -> LedOutput = { it }): Rig {
        val device = SimulatedWledDevice(VirtualLayout.create(ledCount = ledCount), backgroundScope, SimulatedWledDevice.Transport.DIRECT)
        val clock = { testScheduler.currentTime * 1_000_000 }
        val history = LedHistory(device.leds.value, clock)
        backgroundScope.launch(Dispatchers.Unconfined) { device.leds.collect { history.record(it) } }
        val layout = VirtualLayout3D.create(Layout3DShape.TREE, ledCount)
        val walk = VirtualWalk(layout, history, clock, cameraConfig = VirtualCameraConfig(noise = 3f, fastNoise = true), distanceCm = distanceCm)
        backgroundScope.launch { walk.feedSensors() }
        val dispatcher = coroutineContext[CoroutineDispatcher]!!
        val session = WalkSession(ledCount, wrap(device.openOutput(ledCount)), walk, walk, backgroundScope, clock = clock, work = dispatcher, reconstruction = dispatcher)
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

    /**
     * Experimental "second look" in the walk (issue #6): views stay short until 70 % of the LEDs
     * are located; then each view looks again for the LEDs it missed that still need work, and
     * the capture's frame count is announced in full before it starts (it never grows).
     */
    @Test
    fun walkWithTheSecondLookForMissedLeds() = runTest {
        val r = rig()
        val s = r.session
        s.refineMissing = true
        s.start()
        var refined = 0
        for ((k, az) in listOf(0.0, 40.0, 80.0, 120.0, 160.0, 200.0, 240.0, 280.0, 320.0).withIndex()) {
            val before = s.state.value
            val located = before.statuses?.count { it == LedStatus.LOCATED } ?: 0
            val refineDue = located >= 0.7 * 150
            r.walk.walkTo(az)
            var announced = -1
            var maxTotal = 0
            val captured = advanceUntil(40_000) {
                val st = s.state.value
                if (st.phase == WalkPhase.CAPTURING && st.captureTotal > 0) {
                    if (announced < 0) announced = st.captureTotal
                    maxTotal = maxOf(maxTotal, st.captureTotal)
                }
                st.viewCount == k + 1 && st.phase == WalkPhase.WALK
            }
            val st = s.state.value
            println("view ${k + 1}: located before $located, announced $announced, max $maxTotal, ${st.details!!.lines().first { it.startsWith("Refine") }}")
            assertTrue("no capture at $az°: ${st.error}", captured)
            assertNull(st.error)
            assertEquals("the frame count grew during the capture", announced, maxTotal)
            if (refineDue) {
                refined++
                assertEquals(14 + 6, announced)
                assertTrue(st.details, !st.details!!.contains("Refine missing LEDs: not yet"))
            } else {
                assertEquals(14, announced)
                assertTrue(st.details, st.details!!.contains("Refine missing LEDs: not yet"))
            }
            if (st.complete) break
        }
        assertTrue("never reached 70 %", refined > 0)
        assertTrue(s.state.value.views.all { it.linked })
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

    /**
     * Issue #6: on a phone the analysis takes a while (here 2 s of virtual time); the
     * auto-capture fired before it must not start a second capture at the same spot right after
     * (it did: the fired state was still there while the view was analysed and queued another
     * "capture now"). Standing still afterwards: exactly one capture.
     */
    @Test
    fun noSecondCaptureAtTheSameSpotWhileTheViewIsAnalysed() = runTest {
        val r = rig()
        val s = r.session
        s.onAnalysing = { kotlinx.coroutines.delay(2_000) }
        var captures = 0
        var wasCapturing = false
        s.start()
        advanceUntil(30_000) {
            val c = s.state.value.phase == WalkPhase.CAPTURING
            if (c && !wasCapturing) captures++
            wasCapturing = c
            false
        }
        val st = s.state.value
        s.stop()
        assertEquals("captures (${st.error})", 1, captures)
        assertEquals(1, st.viewCount)
    }

    /**
     * The X on the capture progress: the capture stops, no view is added, the strip shows the
     * status animation again, and the auto-capture does not start again at the same spot;
     * after walking on it captures as usual.
     */
    @Test
    fun cancelARunningCapture() = runTest {
        val r = rig()
        val s = r.session
        s.start()
        assertTrue(advanceUntil(30_000) { s.state.value.phase == WalkPhase.CAPTURING && s.state.value.captureFrame >= 3 })
        s.cancelCapture()
        assertTrue(advanceUntil(2_000) { s.state.value.phase == WalkPhase.WALK })
        assertEquals(0, s.state.value.viewCount)
        assertEquals("Capture cancelled.", s.state.value.message)
        // back to the status animation (dim white before the first view), nothing more captured here
        advanceUntil(500) { false }
        assertEquals(StatusAnimation.WHITE_DIM, r.device.leds.value[0])
        var captured = false
        advanceUntil(8_000) { captured = captured || s.state.value.phase != WalkPhase.WALK; false }
        assertTrue("captured again at the same spot", !captured)
        assertEquals(AutoBlocker.TOO_CLOSE, s.state.value.auto.blocker)
        // walking on: captures again
        r.walk.walkTo(30.0)
        assertTrue(advanceUntil(30_000) { s.state.value.viewCount == 1 && s.state.value.phase == WalkPhase.WALK })
        assertNull(s.state.value.error)
        s.stop()
    }

    /**
     * During a capture only calibration patterns may reach the strip: a status frame (red blink,
     * amber pulse) between two patterns would be decoded as a pattern and scramble the LED
     * indices. Captures while walking, also with a manual capture right after an auto one.
     */
    @Test
    fun noStatusFrameReachesTheStripDuringACapture() = runTest {
        var rec: Recording? = null
        val r = rig(wrap = { o -> Recording(o).also { rec = it } })
        val s = r.session
        rec!!.phase = { s.state.value.phase }
        // a manual "Capture now" while the second (auto-captured) view is analysed: queued, then taken
        var queued = false
        s.onAnalysing = { if (!queued && s.state.value.viewCount == 1) { s.captureNow(); queued = s.state.value.captureQueued } }
        s.start()
        var views = 0
        for ((k, az) in listOf(0.0, 35.0, 70.0).withIndex()) {
            r.walk.walkTo(az)
            if (k == 1) views++ // plus the queued manual capture
            views++
            assertTrue("k=$k queued=$queued ${s.state.value.copy(statuses = null)}", advanceUntil(60_000) { s.state.value.viewCount == views && s.state.value.phase == WalkPhase.WALK })
        }
        s.stop()
        assertTrue("capture was not queued", queued)
        val cfg = s.config.decoder
        val sequence = CalibrationPatterns(150, cfg)
        val patterns = sequence.let { p -> p.steps.map { p.frame(it) }.toSet() }
        val shown = synchronized(rec!!.shown) { rec!!.shown.toList() }
        // within each capture: from its first pattern to its last, nothing else
        var inCapture = false
        var lastPattern = -1
        var firstPattern = -1
        val bad = ArrayList<Int>()
        fun check() {
            if (firstPattern >= 0) for (i in firstPattern..lastPattern) if (shown[i].first !in patterns) bad += i
            firstPattern = -1
        }
        for ((i, e) in shown.withIndex()) {
            if (e.second == WalkPhase.CAPTURING) {
                inCapture = true
                if (e.first in patterns) {
                    if (firstPattern < 0) firstPattern = i
                    lastPattern = i
                }
            } else if (inCapture) {
                inCapture = false
                check()
            }
        }
        check()
        val captures = shown.count { it.first in patterns }
        println("frames shown ${shown.size}, pattern frames $captures, foreign frames during captures ${bad.size}")
        assertTrue("$captures", captures >= 4 * sequence.steps.size)
        assertTrue("foreign frames at ${bad.take(10)}", bad.isEmpty())
    }

    /**
     * Close up, only part of the strip is in the picture (as often in the 3D walk), and the strip
     * drops out of realtime mode for 3 s during the capture: the capture must wait for it and
     * resume, not stop with "the camera does not see the strip respond".
     */
    @Test
    fun partOfTheStripInViewSurvivesADropout() = runTest {
        val r = rig(distanceCm = 80.0)
        val s = r.session
        s.start()
        r.walk.walkTo(0.0)
        assertTrue(advanceUntil(20_000) { s.state.value.phase == WalkPhase.CAPTURING && s.state.value.captureFrame >= 4 })
        val visible = s.state.value.captureTotal
        r.device.dropRealtime = true
        advanceUntil(3_000) { false }
        r.device.dropRealtime = false
        val ok = advanceUntil(60_000) { s.state.value.viewCount == 1 || s.state.value.error != null }
        val st = s.state.value
        println("close-up dropout: views ${st.viewCount}, error ${st.error}, LEDs ${st.views.firstOrNull()?.detections} ($visible frames)\n${st.details}")
        s.stop()
        assertTrue(ok)
        assertEquals(st.error, 1, st.viewCount)
    }
}
