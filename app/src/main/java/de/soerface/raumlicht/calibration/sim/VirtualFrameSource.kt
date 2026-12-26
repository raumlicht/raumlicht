package de.soerface.raumlicht.calibration.sim

import de.soerface.raumlicht.calibration.CameraFrame
import de.soerface.raumlicht.calibration.FrameSource
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.calibration.ColorImage
import de.soerface.raumlicht.calibration.GrayImage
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

    /**
     * What the LEDs showed during [from]..[to]: each state with the fraction of that time
     * (one entry if nothing changed).
     */
    @Synchronized
    fun during(from: Long, to: Long): List<Pair<LedFrame, Float>> {
        if (to <= from) return listOf(at(to) to 1f)
        val out = ArrayList<Pair<LedFrame, Float>>()
        var t = from
        var state = at(from)
        for ((start, frame) in entries) {
            if (start <= from) continue
            if (start >= to) break
            out += state to (start - t).toFloat() / (to - from)
            t = start
            state = frame
        }
        out += state to (to - t).toFloat() / (to - from)
        return out.filter { it.second > 0f }
    }

    /** The LED state at time [timeNanos]. */
    @Synchronized
    fun at(timeNanos: Long): LedFrame = entries.lastOrNull { it.first <= timeNanos }?.second ?: entries.first().second
}

/**
 * Camera frames from a [VirtualCamera], at [fps], showing the LED state from [history] as it was
 * [latencyMillis] before each frame's timestamp (the camera pipeline lag of a real phone).
 * With [motion], the camera follows its pose; frames exposed ([exposureMillis], ending
 * [latencyMillis] before the timestamp) while it moves are blurred. LEDs that switch during the
 * exposure show both states, weighted by time. With [reportExposure] the frames carry their
 * exposure start, as on phones whose camera timestamps can be converted.
 */
class VirtualFrameSource(
    private val camera: VirtualCamera,
    private val history: LedHistory,
    private val clock: () -> Long,
    private val fps: Int = 30,
    private val latencyMillis: Long = 60,
    private val motion: SimulatedMotion? = null,
    private val exposureMillis: Long = 25,
    private val reportExposure: Boolean = true,
) : FrameSource {
    private val periodNanos = 1_000_000_000L / fps

    /** The last frame rendered for [frameAfter] (the demo preview shows it instead of rendering again). */
    @Volatile var last: CameraFrame? = null
        private set

    /** Render time per frame (diagnostics), in ms. */
    @Volatile var renderCount = 0
        private set
    @Volatile var renderSumMillis = 0.0
        private set
    @Volatile var renderMaxMillis = 0.0
        private set

    override suspend fun frameAfter(timeNanos: Long): CameraFrame {
        // like a real camera, the frame cannot be from the past: if the caller is late, it gets
        // the next frame from now on
        val from = maxOf(timeNanos, clock())
        val slot = Math.floorDiv(from + periodNanos - 1, periodNanos) * periodNanos
        val wait = slot - clock()
        if (wait > 0) delay((wait + 999_999) / 1_000_000)
        val started = System.nanoTime()
        val (image, color) = render(slot)
        val took = (System.nanoTime() - started) / 1e6
        synchronized(this) {
            renderCount++
            renderSumMillis += took
            renderMaxMillis = maxOf(renderMaxMillis, took)
        }
        val exposureStart = slot - (latencyMillis + exposureMillis) * 1_000_000
        return CameraFrame(image, slot, if (reportExposure) exposureStart else null, color).also { last = it }
    }

    fun resetStats() = synchronized(this) {
        renderCount = 0
        renderSumMillis = 0.0
        renderMaxMillis = 0.0
    }

    /** A frame of what the camera sees right now (for a live preview). */
    fun current(): CameraFrame {
        val now = clock()
        val (image, color) = render(now)
        return CameraFrame(image, now, color = color)
    }

    /** Luma, and the colour frame if the camera renders colour. */
    private fun render(timeNanos: Long): Pair<GrayImage, ColorImage?> {
        if (camera.config.color != null) {
            val exposed = timeNanos - latencyMillis * 1_000_000
            val start = exposed - exposureMillis * 1_000_000
            val m = motion
            var t = start
            val parts = history.during(start, exposed).flatMap { (leds, w) ->
                val from = t
                t += (w * (exposed - start)).toLong()
                // a few poses per state if the camera moves (motion blur)
                val n = if (m == null) 1 else 3
                (0 until n).map { j ->
                    val at = from + ((j + 0.5) / n * (t - from)).toLong()
                    Triple(leds, m?.pose(at) ?: CameraPose.ZERO, w / n)
                }
            }
            val (luma, color) = camera.renderColorMix(parts)
            return luma to color
        }
        return renderGray(timeNanos) to null
    }

    private fun renderGray(timeNanos: Long): GrayImage {
        val exposed = timeNanos - latencyMillis * 1_000_000
        val start = exposed - exposureMillis * 1_000_000
        val states = history.during(start, exposed)
        val m = motion
        if (states.size > 1) {
            // the LEDs switched during the exposure: each state for its share of the time
            var t = start
            val parts = states.map { (leds, w) ->
                val mid = t + (w * (exposed - start) / 2).toLong()
                t += (w * (exposed - start)).toLong()
                Triple(leds, m?.pose(mid) ?: CameraPose.ZERO, w)
            }
            return camera.renderMix(parts)
        }
        val leds = states.first().first
        m ?: return camera.render(leds).image
        val end = m.pose(exposed)
        val begin = m.pose(start)
        val travel = hypot(end.dx - begin.dx, end.dy - begin.dy) + abs(end.roll - begin.roll) * camera.config.height / 2
        val n = ceil(travel / 1.5f).toInt().coerceIn(1, 8)
        if (n == 1) return camera.render(leds, end.dx, end.dy, end.roll, end.scale).image
        val poses = (0 until n).map { m.pose(exposed - exposureMillis * 1_000_000 * (n - 1 - it) / (n - 1)) }
        return camera.renderMoving(leds, poses)
    }
}
