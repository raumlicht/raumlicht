package de.soerface.raumlicht.calibration.sim

import de.soerface.raumlicht.calibration.CameraFrame
import de.soerface.raumlicht.calibration.GrayImage
import de.soerface.raumlicht.calibration.MotionMonitor
import de.soerface.raumlicht.calibration.MotionProbe
import de.soerface.raumlicht.calibration3d.WalkCamera
import de.soerface.raumlicht.calibration3d.WalkSensors
import de.soerface.raumlicht.mapping3d.CameraIntrinsics
import de.soerface.raumlicht.mapping3d.Mat3
import de.soerface.raumlicht.mapping3d.Vec3
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sign

/**
 * The demo mode's 3D walk: a virtual camera orbiting a [VirtualLayout3D] at [distanceCm] from its
 * centroid, always looking at it. The UI sets where the user "walks" to ([walkTo]: orbit angle
 * and height); the camera follows at a walking pace, and the simulated gyroscope ([monitor], fed
 * by [feedSensors]), gravity and rotation vector follow the same pose. Frames render the LED
 * states recorded in [history] (what the simulated strip shows: the status colours between
 * captures, the patterns during one), with the latency of a real camera pipeline.
 */
class VirtualWalk(
    val layout: VirtualLayout3D,
    private val history: LedHistory,
    private val clock: () -> Long = System::nanoTime,
    val intrinsics: CameraIntrinsics = DEMO_INTRINSICS,
    private val cameraConfig: VirtualCameraConfig = VirtualCameraConfig(noise = 3f, fastNoise = true),
    val distanceCm: Double = 200.0,
    /** Walking pace around the orbit and up/down. */
    private val degreesPerSecond: Double = 100.0,
    private val heightCmPerSecond: Double = 100.0,
    private val fps: Int = 30,
    private val latencyMillis: Long = 80,
    /** Minimum time between preview frames (each is a full render). */
    private val previewIntervalMillis: Long = 90,
    startAzimuth: Double = 0.0,
    startHeightCm: Double = DEFAULT_HEIGHT_CM,
) : WalkCamera, WalkSensors {
    private val periodNanos = 1_000_000_000L / fps
    private val center = layout.centroid

    // the walk: current and target orbit angle (degrees) and height above the centroid (cm)
    private var azimuth = startAzimuth
    private var height = startHeightCm
    @Volatile var targetAzimuth = startAzimuth
        private set
    @Volatile var targetHeight = startHeightCm
        private set
    private var lastAdvance = Long.MIN_VALUE
    private var lastPoseForRate: CameraPose3D? = null
    private var lastRateTime = 0L

    /** The simulated gyroscope (image px per radian as for the virtual camera). */
    val monitor = MotionMonitor(intrinsics.fx.toFloat())
    override val motion: MotionProbe get() = monitor

    private var cached: Pair<Pair<Long, Long>, VirtualCamera3D>? = null

    @Volatile var last: CameraFrame? = null
        private set

    /** Walk to orbit angle [azimuthDegrees] (0 = in front) and camera height [heightCm] above the centroid. */
    fun walkTo(azimuthDegrees: Double, heightCm: Double = targetHeight) {
        targetAzimuth = azimuthDegrees
        targetHeight = heightCm.coerceIn(MIN_HEIGHT_CM, MAX_HEIGHT_CM)
    }

    /** Current orbit angle (degrees) and height (cm), for the UI. */
    val position: Pair<Double, Double> @Synchronized get() = azimuth to height

    /** Moves the camera towards the target, up to time [t]. */
    @Synchronized
    private fun advance(t: Long) {
        if (lastAdvance == Long.MIN_VALUE || t <= lastAdvance) {
            if (lastAdvance == Long.MIN_VALUE) lastAdvance = t
            return
        }
        val dt = (t - lastAdvance) / 1e9
        lastAdvance = t
        // shortest way around the orbit
        val diff = ((targetAzimuth - azimuth) % 360 + 540) % 360 - 180
        azimuth += sign(diff) * min(abs(diff), degreesPerSecond * dt)
        val dh = targetHeight - height
        height += sign(dh) * min(abs(dh), heightCmPerSecond * dt)
    }

    /** The camera pose now. */
    fun pose(): CameraPose3D {
        advance(clock())
        val (a, h) = position
        return CameraPose3D.orbit(center, distanceCm, a, center.y + h, target = center)
    }

    /** The virtual camera for the current pose (re-created when it moved by more than a hair). */
    private fun camera(): VirtualCamera3D {
        val (a, h) = run { advance(clock()); position }
        val key = (a * 20).roundToLong() to (h * 5).roundToLong()
        cached?.let { if (it.first == key) return it.second }
        val pose = CameraPose3D.orbit(center, distanceCm, a, center.y + h, target = center)
        val cam = VirtualCamera3D(layout, pose, intrinsics, cameraConfig)
        cached = key to cam
        return cam
    }

    private fun render(timeNanos: Long): GrayImage {
        val leds = history.at(timeNanos - latencyMillis * 1_000_000)
        return synchronized(this) { camera() }.camera.render(leds).image
    }

    override suspend fun frameAfter(timeNanos: Long): CameraFrame {
        val from = maxOf(timeNanos, clock())
        val slot = Math.floorDiv(from + periodNanos - 1, periodNanos) * periodNanos
        val wait = slot - clock()
        if (wait > 0) delay((wait + 999_999) / 1_000_000)
        return CameraFrame(render(slot), slot).also { last = it }
    }

    override suspend fun nextPreview(afterNanos: Long): CameraFrame {
        if (afterNanos != Long.MIN_VALUE) {
            val wait = afterNanos + previewIntervalMillis * 1_000_000 - clock()
            if (wait > 0) delay((wait + 999_999) / 1_000_000)
        }
        // while a capture runs, show its frames instead of rendering more
        val l = last
        if (l != null && l.timestampNanos > afterNanos && clock() - l.timestampNanos < 200_000_000) return l
        val now = clock()
        return CameraFrame(render(now), now)
    }

    override fun intrinsics(image: GrayImage): CameraIntrinsics = intrinsics

    override fun gravityCam(fromNanos: Long, toNanos: Long): Vec3 = pose().gravityCam

    /** Camera-to-world rotation (the simulation's world: y up). */
    override fun orientation(): Mat3 = pose().rotation.transposed()

    override fun describe(): String = "Demo: virtual 3D camera, simulated gyro, gravity and rotation vector"

    /** Feeds the simulated gyroscope at [rateHz] until cancelled: the rate the viewing direction turns. */
    suspend fun feedSensors(rateHz: Int = 100) {
        val period = 1000L / rateHz
        while (coroutineContext.isActive) {
            val t = clock()
            val p = pose()
            val prev = lastPoseForRate
            if (prev != null && t > lastRateTime) {
                val dt = (t - lastRateTime) / 1e9
                val w = Vec3.angle(prev.rotation.row(2), p.rotation.row(2)) / dt
                monitor.onAngularVelocity(t, 0f, w.toFloat(), 0f)
            } else {
                monitor.onAngularVelocity(t, 0f, 0f, 0f)
            }
            lastPoseForRate = p
            lastRateTime = t
            delay(period)
        }
    }

    companion object {
        /** A portrait 480x640 analysis image, ~65° vertical field of view, mild barrel distortion. */
        val DEMO_INTRINSICS = CameraIntrinsics(480, 640, 500.0, 500.0, 239.5, 319.5, k1 = 0.06, k2 = -0.03)
        const val DEFAULT_HEIGHT_CM = 60.0
        const val MIN_HEIGHT_CM = -60.0
        const val MAX_HEIGHT_CM = 160.0
    }
}
