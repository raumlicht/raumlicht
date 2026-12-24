package de.soerface.raumlicht.calibration3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCaptureTest {
    private val good = AutoCaptureInput(
        enabled = true, busy = false, done = false, steady = true, moving = false,
        needyInView = 8, firstView = false, minAngleToViews = 40.0,
    )

    /** Runs [ac] from [from] to [to] ms in 50 ms ticks with [input]; returns the last status. */
    private fun run(ac: AutoCapture, from: Long, to: Long, input: AutoCaptureInput): AutoCaptureStatus {
        var s = ac.status
        var t = from
        while (t <= to) {
            s = ac.update(t, input)
            t += 50
        }
        return s
    }

    @Test
    fun steadyThenCountdownThenFireOnce() {
        val ac = AutoCapture()
        assertEquals(AutoPhase.STEADYING, ac.update(0, good).phase)
        assertEquals(AutoPhase.STEADYING, run(ac, 50, 950, good).phase)
        val c = ac.update(1000, good)
        assertEquals(AutoPhase.COUNTDOWN, c.phase)
        assertEquals(1, c.ticks)
        val mid = run(ac, 1050, 1600, good)
        assertEquals(AutoPhase.COUNTDOWN, mid.phase)
        assertEquals(0.5f, mid.progress, 0.01f)
        assertEquals(AutoPhase.FIRE, run(ac, 1650, 2200, good).phase)
        // fires once, then stays until reset
        assertEquals(AutoPhase.FIRE, ac.update(5000, good).phase)
        ac.reset()
        assertEquals(AutoPhase.STEADYING, ac.update(5050, good).phase)
    }

    @Test
    fun movementResetsTheSteadyTimerAndCancelsTheCountdown() {
        val ac = AutoCapture()
        run(ac, 0, 800, good)
        val moved = ac.update(850, good.copy(steady = false))
        assertEquals(AutoPhase.WAITING, moved.phase)
        assertEquals(AutoBlocker.MOVING, moved.blocker)
        // steady timer starts again from zero
        assertEquals(AutoPhase.STEADYING, run(ac, 900, 1850, good).phase)
        assertEquals(AutoPhase.COUNTDOWN, run(ac, 1900, 2000, good).phase)
        // slight movement does not cancel a running countdown ...
        assertEquals(AutoPhase.COUNTDOWN, ac.update(2050, good.copy(steady = false)).phase)
        // ... real movement does
        val cancelled = ac.update(2100, good.copy(steady = false, moving = true))
        assertEquals(AutoPhase.WAITING, cancelled.phase)
        assertEquals(1, cancelled.cancels)
        assertEquals(AutoPhase.STEADYING, ac.update(2150, good).phase)
    }

    @Test
    fun needsEnoughNeedyLedsInView() {
        val ac = AutoCapture()
        val few = good.copy(needyInView = 2)
        val s = run(ac, 0, 5000, few)
        assertEquals(AutoPhase.WAITING, s.phase)
        assertEquals(AutoBlocker.TOO_FEW_NEEDY, s.blocker)
        assertEquals(AutoPhase.STEADYING, ac.update(5050, good.copy(needyInView = 3)).phase)
        // the countdown stops when they leave the view
        run(ac, 5100, 6100, good)
        assertEquals(AutoPhase.COUNTDOWN, ac.status.phase)
        assertEquals(AutoBlocker.TOO_FEW_NEEDY, ac.update(6150, few).blocker)
    }

    @Test
    fun firstViewNeedsMoreLedsButNoAngle() {
        val ac = AutoCapture()
        val first = good.copy(firstView = true, minAngleToViews = null, needyInView = 5)
        assertEquals(AutoBlocker.TOO_FEW_NEEDY, run(ac, 0, 3000, first).blocker)
        assertEquals(AutoPhase.FIRE, run(ac, 3050, 6000, first.copy(needyInView = 40)).phase)
    }

    @Test
    fun mustBeFifteenDegreesFromEveryEarlierView() {
        val ac = AutoCapture()
        val close = good.copy(minAngleToViews = 12.0)
        val s = run(ac, 0, 3000, close)
        assertEquals(AutoBlocker.TOO_CLOSE, s.blocker)
        assertEquals(AutoPhase.FIRE, run(ac, 3050, 6000, good.copy(minAngleToViews = 16.0)).phase)
        // unknown angle (no rotation sensor) does not block
        val ac2 = AutoCapture()
        assertEquals(AutoPhase.FIRE, run(ac2, 0, 3000, good.copy(minAngleToViews = null)).phase)
    }

    @Test
    fun disabledBusyAndDoneBlock() {
        for ((input, blocker) in listOf(
            good.copy(enabled = false) to AutoBlocker.DISABLED,
            good.copy(busy = true) to AutoBlocker.BUSY,
            good.copy(done = true) to AutoBlocker.DONE,
        )) {
            val ac = AutoCapture()
            val s = run(ac, 0, 5000, input)
            assertEquals(AutoPhase.WAITING, s.phase)
            assertEquals(blocker, s.blocker)
        }
        // a capture starting (busy) during the countdown cancels it without counting as a cancel
        val ac = AutoCapture()
        run(ac, 0, 1100, good)
        val s = ac.update(1150, good.copy(busy = true))
        assertEquals(AutoPhase.WAITING, s.phase)
        assertEquals(0, s.cancels)
        assertTrue(s.ticks == 1)
    }
}
