package de.soerface.ledstrip.calibration.sim

import de.soerface.ledstrip.calibration.CameraFrame
import de.soerface.ledstrip.calibration.FrameSource
import de.soerface.ledstrip.wled.LedFrame
import de.soerface.ledstrip.calibration.GrayImage
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot

/** What the LEDs showed when: lets the virtual camera see the strip with a delay. */
class LedHistory(initial: LedFrame, private val clock: () -> Long, private val keepNanos: Long = 5_000_000_000) {
    private val entries = ArrayDeque<Pair<Long, LedFrame>>().apply { add(Long.MIN_VALUE to initial) }

    @Synchronized
    fun record(frame: LedFrame) {
        val now = clock()
        entries.addLast(now to frame)
        while (entries.size > 2 && entries[1].first < now - keepNanos) entries.removeFirst()
    }

    /** The LED state at time [timeNanos]. */
    @Synchronized
    fun at(timeNanos: Long): LedFrame = entries.lastOrNull { it.first <= timeNanos }?.second ?: entries.first().second
}

/**
 * Camera frames from a [VirtualCamera], at [fps], showing the LED state from [history] as it was
 * [latencyMillis] before each frame's timestamp (the camera pipeline lag of a real phone).
 * With [motion], the camera follows its pose; frames exposed ([exposureMillis], ending
 * [latencyMillis] before the timestamp) while it moves are blurred.
 */
class VirtualFrameSource(
    private val camera: VirtualCamera,
    private val history: LedHistory,
    private val clock: () -> Long,
    private val fps: Int = 30,
    private val latencyMillis: Long = 60,
    private val motion: SimulatedMotion? = null,
    private val exposureMillis: Long = 25,
) : FrameSource {
    private val periodNanos = 1_000_000_000L / fps

    override suspend fun frameAfter(timeNanos: Long): CameraFrame {
        // like a real camera, the frame cannot be from the past: if the caller is late, it gets
        // the next frame from now on
        val from = maxOf(timeNanos, clock())
        val slot = Math.floorDiv(from + periodNanos - 1, periodNanos) * periodNanos
        val wait = slot - clock()
        if (wait > 0) delay((wait + 999_999) / 1_000_000)
        return CameraFrame(render(slot), slot)
    }

    /** A frame of what the camera sees right now (for a live preview). */
    fun current(): CameraFrame {
        val now = clock()
        return CameraFrame(render(now), now)
    }

    private fun render(timeNanos: Long): GrayImage {
        val exposed = timeNanos - latencyMillis * 1_000_000
        val leds = history.at(exposed)
        val m = motion ?: return camera.render(leds).image
        val end = m.pose(exposed)
        val start = m.pose(exposed - exposureMillis * 1_000_000)
        val travel = hypot(end.dx - start.dx, end.dy - start.dy) + abs(end.roll - start.roll) * camera.config.height / 2
        val n = ceil(travel / 1.5f).toInt().coerceIn(1, 8)
        if (n == 1) return camera.render(leds, end.dx, end.dy, end.roll).image
        val poses = (0 until n).map { m.pose(exposed - exposureMillis * 1_000_000 * (n - 1 - it) / (n - 1)) }
        return camera.renderMoving(leds, poses)
    }
}
