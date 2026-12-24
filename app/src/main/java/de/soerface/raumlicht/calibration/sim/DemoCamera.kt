package de.soerface.raumlicht.calibration.sim

import de.soerface.raumlicht.calibration.CameraFrame
import de.soerface.raumlicht.calibration.FrameSource
import de.soerface.raumlicht.calibration.MotionMonitor
import de.soerface.raumlicht.wled.sim.SimulatedScene
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The demo mode's camera: a [VirtualCamera] looking at a [SimulatedScene] (one simulated device or a demo room), with a bit of
 * hand shake and camera latency, so the whole calibration flow can be tried without hardware.
 */
class DemoCamera(
    device: SimulatedScene,
    scope: CoroutineScope,
    config: VirtualCameraConfig = VirtualCameraConfig(jitterPx = 0.3f, noise = 3f, fastNoise = true),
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

    /**
     * What the camera sees right now: the capture's latest frame while it runs (rendering a
     * second one at the same time would only slow the capture down), else a fresh one.
     */
    fun previewFrame(): CameraFrame {
        val last = virtual.last
        return if (last != null && clock() - last.timestampNanos < 200_000_000) last else virtual.current()
    }

    fun resetDiagnostics() = virtual.resetStats()

    /** Demo lines for the calibration details. */
    fun diagnostics(): String = if (virtual.renderCount == 0) "Demo: virtual camera, simulated gyro"
    else "Demo: virtual camera render avg %.0f ms, max %.0f ms (%d frames); simulated gyro".format(
        virtual.renderSumMillis / virtual.renderCount, virtual.renderMaxMillis, virtual.renderCount,
    )

    fun close() {
        job.cancel()
        gyroJob.cancel()
    }
}
