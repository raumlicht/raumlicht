package de.soerface.raumlicht.calibration

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * Thresholds for camera motion, all in pixels of the working image (longer side
 * [CalibrationConfig.maxSide], i.e. 640 px) so that the phone's motion sensors and the image
 * registration share one unit. With a ~70° field of view, 1° of rotation is about 8 px.
 */
data class MotionConfig(
    /** Stability indicator: "Slight movement" from this speed on (px/s), back to "Steady" below [leaveSlight]. */
    val enterSlight: Float = 45f,
    val leaveSlight: Float = 32f,
    /** Stability indicator: "Moving" from this speed on (px/s), back below [leaveMoving]. */
    val enterMoving: Float = 140f,
    val leaveMoving: Float = 105f,
    /** The indicator only gets worse after the worse state held this long (no flicker). */
    val worseHoldMillis: Long = 300,
    /**
     * A frame is re-taken if the camera moved faster than this on average while it was exposed
     * (px/s; 150 px/s ≈ 19°/s ≈ 5 px of blur in 1/30 s).
     */
    val retakeSpeed: Float = 150f,
    /** Gyro window before a frame's arrival that covers its exposure and the pipeline lag. */
    val exposureWindowMillis: Long = 100,
    /** After a shaky frame: wait until slower than this (px/s) for [steadyHoldMillis], then re-take. */
    val steadySpeed: Float = 60f,
    val steadyHoldMillis: Long = 300,
    /** Give up if one frame could not be taken steadily for this long. */
    val maxRetakeMillis: Long = 3_000,
    /**
     * Abort if the image drifted this far from the first frame, as a fraction of the longer side.
     * Slow drift of a hand-held phone (a few degrees over the capture) is normal and registration
     * compensates translation up to [CalibrationConfig.maxShiftFraction] (10 %); 8 % ≈ 51 px ≈ 6°.
     */
    val maxDriftFraction: Float = 0.08f,
    /**
     * Abort if the phone rolled (turned around the lens axis) more than this from the first
     * frame. Measured by the gyroscope; rolls above [compensateRollDegrees] are undone before
     * registration (which itself only handles translation).
     */
    val maxRollDegrees: Float = 5f,
    /** Frames rolled more than this against the first one are rotated back (gyro roll). */
    val compensateRollDegrees: Float = 0.5f,
)

/**
 * Where the camera motion comes from during the capture: the phone's gyroscope (see
 * [MotionMonitor]), or a simulation in tests and demo mode. Image motion in px of the working
 * image; times on the [System.nanoTime] base of the camera frames.
 */
interface MotionProbe {
    /** False if there is no sensor (or no samples yet): only the image is used then. */
    val available: Boolean

    /** Smoothed current angular speed, as image motion in px/s. */
    fun speed(): Float

    /** Path length of the image motion in (from, to], in px. */
    fun pathPx(fromNanos: Long, toNanos: Long): Float

    /** Net image translation in (from, to] (direction-aware), in px. */
    fun netShiftPx(fromNanos: Long, toNanos: Long): Float

    /** Net rotation around the lens axis in (from, to], in radians. */
    fun rollRad(fromNanos: Long, toNanos: Long): Float

    /** Whether samples cover (from, to] without a gap (the sensor ran all the time): only then is "nothing moved" known. */
    fun covers(fromNanos: Long, toNanos: Long): Boolean = false
}

/**
 * Collects angular velocity samples (rad/s, device axes x/y across the screen, z out of it) and
 * answers [MotionProbe] queries. Fed by the gyroscope on the phone; plain Kotlin, thread-safe.
 *
 * Rotation about x and y moves the image (by [pxPerRad] per radian); rotation about z rolls it.
 * Which device axis maps to which image axis does not matter here: only magnitudes are used.
 */
class MotionMonitor(
    pxPerRad: Float = pxPerRadian(DEFAULT_FOV_DEGREES, 640),
    private val keepNanos: Long = 15_000_000_000,
    private val smoothingMillis: Float = 80f,
    /**
     * For a real sensor: [available] only while samples keep arriving (none for this long means
     * the sensor stopped or is blocked, e.g. GrapheneOS's Sensors permission) and not if every
     * sample so far was exactly zero (a blocked sensor may deliver zeros; a real gyro is noisy).
     * Missing data must not look like a steady phone. 0 = off (simulations with virtual time).
     */
    private val staleAfterNanos: Long = 0,
    private val clock: () -> Long = System::nanoTime,
) : MotionProbe {
    @Volatile var pxPerRad: Float = pxPerRad

    private class Sample(val t: Long, val wx: Float, val wy: Float, val wz: Float, val dt: Float)

    private val samples = ArrayDeque<Sample>()
    private var smoothed = 0f

    /** Sensor events received since the last [reset] (diagnostics). */
    var events = 0
        @Synchronized get
        private set
    /** Of those, events whose values were all exactly zero. */
    var zeroEvents = 0
        @Synchronized get
        private set
    private var firstEventNanos = 0L
    private var lastEventNanos = 0L

    override val available: Boolean
        @Synchronized get() {
            if (samples.isEmpty()) return false
            if (staleAfterNanos <= 0) return true
            if (clock() - lastEventNanos > staleAfterNanos) return false
            return !(events >= MIN_EVENTS_FOR_ZERO_CHECK && zeroEvents == events)
        }

    /** Event count and rate, for the calibration details. */
    @Synchronized
    fun describeEvents(): String {
        if (events == 0) return "no motion events received"
        val span = (lastEventNanos - firstEventNanos) / 1e9
        val rate = if (span > 0) " (%.0f/s)".format((events - 1) / span) else ""
        val zeros = if (zeroEvents > 0) ", $zeroEvents all-zero" else ""
        val last = "%.1f s ago".format((clock() - lastEventNanos) / 1e9)
        return "$events motion events$rate$zeros, last $last" + if (available) "" else ", NOT used (image only)"
    }

    @Synchronized
    fun onAngularVelocity(timeNanos: Long, wx: Float, wy: Float, wz: Float) {
        if (events == 0) firstEventNanos = timeNanos
        events++
        if (wx == 0f && wy == 0f && wz == 0f) zeroEvents++
        lastEventNanos = max(lastEventNanos, timeNanos)
        val last = samples.lastOrNull()
        if (last != null && timeNanos <= last.t) return
        // gaps (sensor paused) count as at most 50 ms
        val dt = if (last == null) 0f else min((timeNanos - last.t) / 1e9f, 0.05f)
        samples.addLast(Sample(timeNanos, wx, wy, wz, dt))
        while (samples.size > 2 && samples.first().t < timeNanos - keepNanos) samples.removeFirst()
        val speed = hypot(wx, wy) * pxPerRad
        smoothed = if (last == null) speed else smoothed + (speed - smoothed) * (1f - exp(-dt * 1000f / smoothingMillis))
    }

    @Synchronized
    override fun covers(fromNanos: Long, toNanos: Long): Boolean {
        val first = samples.firstOrNull() ?: return false
        if (first.t > fromNanos + MAX_GAP_NANOS || samples.last().t < toNanos - MAX_GAP_NANOS) return false
        var prev = first.t
        for (s in samples) {
            if (s.t <= fromNanos) { prev = s.t; continue }
            if (s.t - prev > MAX_GAP_NANOS) return false
            prev = s.t
            if (s.t > toNanos) break
        }
        return true
    }

    @Synchronized
    fun reset() {
        samples.clear()
        smoothed = 0f
        events = 0
        zeroEvents = 0
        firstEventNanos = 0L
        lastEventNanos = 0L
    }

    @Synchronized
    override fun speed(): Float = smoothed

    @Synchronized
    override fun pathPx(fromNanos: Long, toNanos: Long): Float {
        var sum = 0f
        for (s in samples) if (s.t > fromNanos && s.t <= toNanos) sum += hypot(s.wx, s.wy) * s.dt
        return sum * pxPerRad
    }

    @Synchronized
    override fun netShiftPx(fromNanos: Long, toNanos: Long): Float {
        var ax = 0f
        var ay = 0f
        for (s in samples) if (s.t > fromNanos && s.t <= toNanos) {
            ax += s.wx * s.dt
            ay += s.wy * s.dt
        }
        return hypot(ax, ay) * pxPerRad
    }

    @Synchronized
    override fun rollRad(fromNanos: Long, toNanos: Long): Float {
        var a = 0f
        for (s in samples) if (s.t > fromNanos && s.t <= toNanos) a += s.wz * s.dt
        return a
    }

    companion object {
        const val DEFAULT_FOV_DEGREES = 70f
        /** [covers]: a longer pause between samples is a gap (the sensor stopped). */
        const val MAX_GAP_NANOS = 250_000_000L

        /** All-zero samples are only suspicious after this many (a gyro at rest still shows noise). */
        private const val MIN_EVENTS_FOR_ZERO_CHECK = 20

        /** Image pixels per radian of rotation for a field of view [fovDegrees] across [sidePx]. */
        fun pxPerRadian(fovDegrees: Float, sidePx: Int): Float =
            (sidePx / 2f) / tan(fovDegrees / 2f * PI.toFloat() / 180f)
    }
}

/**
 * The Frame step's "is the camera steady" indicator, from a motion speed in px/s: thresholds
 * with hysteresis, a worse state must hold [MotionConfig.worseHoldMillis] before it shows, a
 * better one shows at once.
 */
class StabilityIndicator(private val config: MotionConfig = MotionConfig()) {
    var level: Stability = Stability.STEADY
        private set
    private var worseSince: Long? = null

    fun update(speed: Float, nowNanos: Long): Stability {
        val c = config
        val target = when (level) {
            Stability.STEADY -> if (speed >= c.enterMoving) Stability.MOVING else if (speed >= c.enterSlight) Stability.SLIGHT else Stability.STEADY
            Stability.SLIGHT -> if (speed >= c.enterMoving) Stability.MOVING else if (speed < c.leaveSlight) Stability.STEADY else Stability.SLIGHT
            Stability.MOVING -> if (speed >= c.leaveMoving) Stability.MOVING else if (speed >= c.leaveSlight) Stability.SLIGHT else Stability.STEADY
        }
        when {
            target.ordinal < level.ordinal -> {
                level = target
                worseSince = null
            }
            target.ordinal > level.ordinal -> {
                val since = worseSince ?: nowNanos.also { worseSince = it }
                if (nowNanos - since >= c.worseHoldMillis * 1_000_000) {
                    level = target
                    worseSince = null
                }
            }
            else -> worseSince = null
        }
        return level
    }

    fun reset() {
        level = Stability.STEADY
        worseSince = null
    }
}
