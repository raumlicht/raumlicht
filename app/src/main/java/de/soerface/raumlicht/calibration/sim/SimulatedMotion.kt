package de.soerface.raumlicht.calibration.sim

import de.soerface.raumlicht.calibration.MotionMonitor
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.sin

/**
 * Where a (virtual) camera points: image shift in px, roll around the image center in radians,
 * and [scale] (nearer than 1: the scene appears larger, around the image center).
 */
data class CameraPose(val dx: Float, val dy: Float, val roll: Float = 0f, val scale: Float = 1f) {
    operator fun plus(o: CameraPose) = CameraPose(dx + o.dx, dy + o.dy, roll + o.roll, scale * o.scale)

    companion object {
        val ZERO = CameraPose(0f, 0f, 0f)
    }
}

/**
 * Simulated hand motion for tests and demo mode: the camera pose as a function of time
 * ([trace] plus any [shake]s), which drives both the [VirtualFrameSource] (shifted, blurred
 * frames) and a gyroscope ([angularVelocity], fed into a [MotionMonitor] by [feed]).
 */
class SimulatedMotion(
    /** Image px per radian, as for the real camera (see [MotionMonitor.pxPerRadian]). */
    val pxPerRad: Float = MotionMonitor.pxPerRadian(MotionMonitor.DEFAULT_FOV_DEGREES, 640),
    private val trace: (Long) -> CameraPose = { CameraPose.ZERO },
) {
    private class Shake(val start: Long, val durationNanos: Long, val amplitude: Float)

    private val shakes = CopyOnWriteArrayList<Shake>()

    fun pose(timeNanos: Long): CameraPose {
        var p = trace(timeNanos)
        for (s in shakes) {
            val u = (timeNanos - s.start).toDouble() / s.durationNanos
            if (u <= 0.0 || u >= 1.0) continue
            val t = (timeNanos - s.start) / 1e9
            val env = sin(PI * u)
            p += CameraPose(
                (s.amplitude * env * sin(2 * PI * 6.0 * t)).toFloat(),
                (0.7f * s.amplitude * env * sin(2 * PI * 4.3 * t + 1.0)).toFloat(),
            )
        }
        return p
    }

    /** Shakes the camera hard for [durationMillis] from [startNanos] (demo: long-press). */
    fun shake(startNanos: Long, durationMillis: Long = 1_500, amplitudePx: Float = 25f) {
        shakes.removeAll { it.start + it.durationNanos < startNanos }
        shakes += Shake(startNanos, durationMillis * 1_000_000, amplitudePx)
    }

    /** Gyroscope reading at [timeNanos] (rad/s): x and y from the image shift, z from the roll. */
    fun angularVelocity(timeNanos: Long): FloatArray {
        val h = 2_000_000L
        val a = pose(timeNanos - h)
        val b = pose(timeNanos)
        val s = 1e9f / h
        return floatArrayOf((b.dy - a.dy) * s / pxPerRad, (b.dx - a.dx) * s / pxPerRad, (b.roll - a.roll) * s)
    }

    /** Feeds gyroscope samples at [rateHz] into [monitor] until cancelled. */
    suspend fun feed(monitor: MotionMonitor, clock: () -> Long, rateHz: Int = 100) {
        val period = 1000L / rateHz
        while (coroutineContext.isActive) {
            val t = clock()
            val w = angularVelocity(t)
            monitor.onAngularVelocity(t, w[0], w[1], w[2])
            delay(period)
        }
    }
}
