package de.soerface.ledstrip.calibration.sim

import de.soerface.ledstrip.calibration.CameraFrame
import de.soerface.ledstrip.calibration.FrameSource
import de.soerface.ledstrip.wled.LedFrame
import kotlinx.coroutines.delay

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
 */
class VirtualFrameSource(
    private val camera: VirtualCamera,
    private val history: LedHistory,
    private val clock: () -> Long,
    private val fps: Int = 30,
    private val latencyMillis: Long = 60,
) : FrameSource {
    private val periodNanos = 1_000_000_000L / fps

    override suspend fun frameAfter(timeNanos: Long): CameraFrame {
        // like a real camera, the frame cannot be from the past: if the caller is late, it gets
        // the next frame from now on
        val from = maxOf(timeNanos, clock())
        val slot = Math.floorDiv(from + periodNanos - 1, periodNanos) * periodNanos
        val wait = slot - clock()
        if (wait > 0) delay((wait + 999_999) / 1_000_000)
        val leds = history.at(slot - latencyMillis * 1_000_000)
        return CameraFrame(camera.render(leds).image, slot)
    }

    /** A frame of what the camera sees right now (for a live preview). */
    fun current(): CameraFrame {
        val now = clock()
        return CameraFrame(camera.render(history.at(now - latencyMillis * 1_000_000)).image, now)
    }
}
