package de.soerface.ledstrip.calibration.sim

import de.soerface.ledstrip.calibration.CameraFrame
import de.soerface.ledstrip.calibration.FrameSource
import de.soerface.ledstrip.calibration.MotionMonitor
import de.soerface.ledstrip.wled.sim.SimulatedWledDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The demo mode's camera: a [VirtualCamera] looking at a [SimulatedWledDevice], with a bit of
 * hand shake and camera latency, so the whole calibration flow can be tried without hardware.
 */
class DemoCamera(
    device: SimulatedWledDevice,
    scope: CoroutineScope,
    config: VirtualCameraConfig = VirtualCameraConfig(jitterPx = 0.3f, noise = 3f),
    latencyMillis: Long = 80,
    /** Simulated hand motion (none by default; [SimulatedMotion.shake] to try the re-takes). */
    val motion: SimulatedMotion = SimulatedMotion(),
) {
    private val clock: () -> Long = System::nanoTime
    val camera = VirtualCamera(device.layout, config)
    private val history = LedHistory(device.leds.value, clock)
    private val job: Job = scope.launch(Dispatchers.Unconfined) { device.leds.collect { history.record(it) } }
    private val virtual = VirtualFrameSource(camera, history, clock, fps = 30, latencyMillis = latencyMillis, motion = motion)

    /** The simulated gyroscope. */
    val monitor = MotionMonitor(motion.pxPerRad)
    private val gyroJob: Job = scope.launch(Dispatchers.Default) { motion.feed(monitor, clock) }

    /** Shakes the virtual camera hard for a moment (debug, demo mode only). */
    fun shake() = motion.shake(clock())

    val source: FrameSource = virtual

    /** What the camera sees right now. */
    fun previewFrame(): CameraFrame = virtual.current()

    fun close() {
        job.cancel()
        gyroJob.cancel()
    }
}
