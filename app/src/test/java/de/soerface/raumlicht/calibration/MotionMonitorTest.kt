package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.sim.CameraPose
import de.soerface.raumlicht.calibration.sim.SimulatedMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class MotionMonitorTest {
    private fun feed(motion: SimulatedMotion, monitor: MotionMonitor, fromMs: Long, toMs: Long, onSample: (Long) -> Unit = {}) {
        var t = fromMs
        while (t <= toMs) {
            val w = motion.angularVelocity(t * 1_000_000)
            monitor.onAngularVelocity(t * 1_000_000, w[0], w[1], w[2])
            onSample(t)
            t += 10
        }
    }

    @Test
    fun pxPerRadianFromFieldOfView() {
        // 70° across 640 px: about 457 px per radian, 8 px per degree
        assertEquals(457f, MotionMonitor.pxPerRadian(70f, 640), 1f)
    }

    @Test
    fun integratesShiftAndRoll() {
        // 20 px/s to the right and 0.5°/s roll, for 2 s
        val motion = SimulatedMotion { CameraPose((20.0 * it / 1e9).toFloat(), 0f, (0.5 * PI / 180 * it / 1e9).toFloat()) }
        val monitor = MotionMonitor(motion.pxPerRad)
        assertFalse(monitor.available)
        feed(motion, monitor, 0, 2_000)
        assertTrue(monitor.available)
        assertEquals(40f, monitor.netShiftPx(0, 2_000_000_000), 1f)
        assertEquals(40f, monitor.pathPx(0, 2_000_000_000), 1f)
        assertEquals(1.0, Math.toDegrees(monitor.rollRad(0, 2_000_000_000).toDouble()), 0.05)
        assertEquals(20f, monitor.speed(), 1f)
    }

    @Test
    fun shakingHasLongPathButLittleNetShift() {
        val motion = SimulatedMotion { CameraPose((10 * sin(2 * PI * 5 * it / 1e9)).toFloat(), 0f) }
        val monitor = MotionMonitor(motion.pxPerRad)
        feed(motion, monitor, 0, 1_000)
        // 5 periods of ±10 px: 200 px of travel, back where it started
        assertEquals(200f, monitor.pathPx(0, 1_000_000_000), 10f)
        assertTrue(monitor.netShiftPx(0, 1_000_000_000) < 2f)
    }

    @Test
    fun indicatorDoesNotFlickerAndRecoversQuickly() {
        val indicator = StabilityIndicator()
        // a 100 ms burst of fast motion: not long enough to turn red
        for (t in 0L..1_000L step 20) {
            val speed = if (t in 400L..500L) 300f else 10f
            assertEquals("at $t ms", Stability.STEADY, indicator.update(speed, t * 1_000_000))
        }
        // sustained: red after ~300 ms
        var red: Long? = null
        for (t in 1_000L..2_000L step 20) {
            if (indicator.update(300f, t * 1_000_000) == Stability.MOVING && red == null) red = t
        }
        assertEquals(1_300L, red)
        // back to steady at once
        assertEquals(Stability.STEADY, indicator.update(10f, 2_020_000_000))
    }

    @Test
    fun indicatorHysteresis() {
        val indicator = StabilityIndicator()
        indicator.update(60f, 0)
        assertEquals(Stability.SLIGHT, indicator.update(60f, 400_000_000))
        // between leave (32) and enter (45): stays slight
        assertEquals(Stability.SLIGHT, indicator.update(38f, 500_000_000))
        assertEquals(Stability.STEADY, indicator.update(30f, 600_000_000))
        // and steady again at 38
        assertEquals(Stability.STEADY, indicator.update(38f, 1_000_000_000))
    }

    @Test
    fun realSensorWithoutDataIsNotAvailable() {
        var now = 0L
        val monitor = MotionMonitor(staleAfterNanos = 500_000_000L, clock = { now })
        assertFalse(monitor.available)
        assertEquals("no motion events received", monitor.describeEvents())
        // noisy samples every 10 ms: available
        for (i in 1..50) {
            now = i * 10_000_000L
            monitor.onAngularVelocity(now, 0.001f * (i % 3), -0.002f, 0.0005f)
        }
        assertTrue(monitor.available)
        // the sensor stops: no longer available (not "steady")
        now += 600_000_000L
        assertFalse(monitor.available)
        assertTrue(monitor.describeEvents(), monitor.describeEvents().startsWith("50 motion events"))
    }

    @Test
    fun onlyZeroSamplesAreNotAvailable() {
        var now = 0L
        val monitor = MotionMonitor(staleAfterNanos = 500_000_000L, clock = { now })
        for (i in 1..50) {
            now = i * 10_000_000L
            monitor.onAngularVelocity(now, 0f, 0f, 0f)
        }
        assertFalse(monitor.available)
        assertTrue(monitor.describeEvents(), monitor.describeEvents().contains("50 all-zero"))
        // one real sample: the sensor works
        now += 10_000_000L
        monitor.onAngularVelocity(now, 0.001f, 0f, 0f)
        assertTrue(monitor.available)
        // simulations (staleness off) keep the old behaviour
        val sim = MotionMonitor()
        sim.onAngularVelocity(1L, 0f, 0f, 0f)
        assertTrue(sim.available)
    }

    /** "Nothing moved" is only known where the sensor ran all the time (the single-LED look asks it since the capture). */
    @Test
    fun coversOnlyWhereSamplesRanWithoutAGap() {
        val m = MotionMonitor()
        for (k in 0..100) m.onAngularVelocity(k * 10_000_000L, 0.001f, 0f, 0f) // 0 .. 1 s every 10 ms
        for (k in 0..100) m.onAngularVelocity(3_000_000_000L + k * 10_000_000L, 0.001f, 0f, 0f) // 3 .. 4 s
        assertTrue(m.covers(100_000_000L, 900_000_000L))
        assertTrue(m.covers(3_100_000_000L, 4_000_000_000L))
        // the paused sensor between 1 and 3 s
        assertTrue(!m.covers(500_000_000L, 3_500_000_000L))
        // before the first sample, after the last
        assertTrue(!m.covers(-1_000_000_000L, 500_000_000L))
        assertTrue(!m.covers(3_500_000_000L, 6_000_000_000L))
    }
}
