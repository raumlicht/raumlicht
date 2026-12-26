package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.calibration.CalibrationTestSupport.accuracy
import de.soerface.raumlicht.calibration.CalibrationTestSupport.camera
import de.soerface.raumlicht.calibration.sim.CameraPose
import de.soerface.raumlicht.calibration.sim.LaggyLedOutput
import de.soerface.raumlicht.calibration.sim.LedHistory
import de.soerface.raumlicht.calibration.sim.SimulatedMotion
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.calibration.sim.VirtualFrameSource
import de.soerface.raumlicht.usb.FakeWledEsp
import de.soerface.raumlicht.usb.FrameSink
import de.soerface.raumlicht.usb.SerialLedOutput
import de.soerface.raumlicht.usb.SerialWledLink
import de.soerface.raumlicht.wled.WledLinkMonitor
import de.soerface.raumlicht.wled.sim.LayoutShape
import de.soerface.raumlicht.wled.sim.SimulatedWledDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime

/** One simulated capture with the runner, end to end (virtual time). */
@OptIn(ExperimentalCoroutinesApi::class)
object CaptureSimSupport {
    class Sim(
        val shape: LayoutShape = LayoutShape.SPIRAL,
        val camera: VirtualCameraConfig = VirtualCameraConfig(noise = 3f),
        val config: CalibrationConfig = CalibrationConfig(),
        /** Camera pipeline lag (exposure end to arrival) and exposure time. */
        val cameraLagMillis: Long = 75,
        val exposureMillis: Long = 25,
        /** Random delay of every LED update (network, WLED), null = immediate. */
        val ledLag: LongRange? = null,
        val trace: ((Double) -> CameraPose)? = null,
        val gyro: Boolean = true,
        val withLink: Boolean = true,
        val seed: Long = 1,
        /** Realtime packets lost from this many ms after the capture started, for the given ms. */
        val dropoutAtMillis: Long? = null,
        val dropoutMillis: Long = 3_000,
        /** Before the refine step: the decoding's time on a phone (the camera keeps running). */
        val refineDelayMillis: Long = 0,
        /** A camera made elsewhere (a 3D view, [de.soerface.raumlicht.calibration.sim.VirtualCamera3D.camera]); null: [shape] and [camera]. */
        val virtual: de.soerface.raumlicht.calibration.sim.VirtualCamera? = null,
        /** Changes the decoded result before the refine step (e.g. a position the capture got wrong). */
        val beforeRefine: ((CalibrationResult) -> CalibrationResult)? = null,
        /** The strip on a USB cable (native USB, as an ESP32-C3) instead of the network; null: network. */
        val usb: UsbSim? = null,
    )

    /** WLED on native USB: its 256-byte receive queue, busy now and then; [confirm]: the link's frame confirmation. */
    class UsbSim(
        val rxQueue: Int = 256,
        val showMillis: Long = 5,
        val busyEvery: Long = 100,
        val busyFor: Long = 30,
        val confirm: Boolean = true,
    )

    class Run(
        val outcome: CaptureOutcome,
        val result: CalibrationResult?,
        val accuracy: Accuracy?,
        val runner: CalibrationRunner,
        /** Simulated time of the capture (show of the first pattern to the last frame), ms. */
        val durationMillis: Long,
        val progress: List<CaptureProgress>,
        /** The refine step ([CalibrationConfig.refineMissing]), null if not run. */
        val refine: RefineOutcome? = null,
        /** The decoded result before the refine step. */
        val before: CalibrationResult? = null,
        val beforeAccuracy: Accuracy? = null,
        /** The simulated WLED on USB and its link ([Sim.usb]), else null. */
        val esp: FakeWledEsp? = null,
        val usbLink: SerialWledLink? = null,
        /** Every frame written to the USB link. */
        val usbSent: Set<de.soerface.raumlicht.wled.LedFrame> = emptySet(),
    ) {
        val completed get() = outcome as? CaptureOutcome.Completed
        /** Frames shown and taken, re-takes included (the refine step's too). */
        val frames get() = runner.timings.steps + (refine?.frames ?: 0)
    }

    private fun medianOffset(r: CalibrationResult, truth: List<Pair<Float, Float>>): Pair<Float, Float> {
        val found = r.leds.filter { !it.estimated }
        if (found.isEmpty()) return 0f to 0f
        val dx = found.map { it.x - truth[it.index].first }.sorted()
        val dy = found.map { it.y - truth[it.index].second }.sorted()
        return dx[dx.size / 2] to dy[dy.size / 2]
    }

    fun TestScope.simulate(sim: Sim, onlyIndices: Set<Int>? = null): Run {
        val cam = sim.virtual ?: camera(sim.shape, sim.camera)
        val device = SimulatedWledDevice(cam.layout, backgroundScope, SimulatedWledDevice.Transport.DIRECT)
        val clock = { currentTime * 1_000_000 }
        val history = LedHistory(device.leds.value, clock)
        backgroundScope.launch(Dispatchers.Unconfined) { device.leds.collect { history.record(it) } }
        // the trace's time counts from this simulation's start (one test may run several)
        val t0 = currentTime * 1_000_000
        val motion = sim.trace?.let { t -> SimulatedMotion { t((it - t0) / 1e9) } }
        val monitor = MotionMonitor(motion?.pxPerRad ?: MotionMonitor.pxPerRadian(MotionMonitor.DEFAULT_FOV_DEGREES, 640))
        if (sim.gyro) {
            val m = motion ?: SimulatedMotion()
            backgroundScope.launch { m.feed(monitor, clock) }
        }
        val source = VirtualFrameSource(cam, history, clock, fps = 30, latencyMillis = sim.cameraLagMillis, motion = motion, exposureMillis = sim.exposureMillis)
        val usb = sim.usb?.let { u ->
            val esp = FakeWledEsp(
                leds = cam.layout.size, native = true, rxQueue = u.rxQueue, showMillis = u.showMillis,
                onFrame = { device.receiveFrame(it) },
            ).apply {
                busyEvery = u.busyEvery
                busyFor = u.busyFor
                timeSource = { currentTime }
            }
            esp to SerialWledLink(esp, clock = { esp.now }, sleep = { esp.now += it }, confirmFrames = u.confirm).apply { connect() }
        }
        val usbLink = usb?.second
        val usbSent = HashSet<de.soerface.raumlicht.wled.LedFrame>()
        val link = if (!sim.withLink) null
        else WledLinkMonitor({ usbLink?.info() ?: device.info() }, clock).also { l -> backgroundScope.launch { l.run() } }
        val direct = if (usbLink == null) device.openOutput(cam.layout.size)
        else SerialLedOutput(cam.layout.size, object : FrameSink {
            override fun write(frame: ByteArray) {
                usbSent += de.soerface.raumlicht.wled.LedFrame.fromRgbBytes(frame.copyOfRange(6, frame.size))
                usbLink.writeFrame(frame)
            }
            override fun wireMillis(bytes: Int): Long = usbLink.wireMillis(bytes)
        }, backgroundScope)
        val output = sim.ledLag?.let { LaggyLedOutput(direct, backgroundScope, clock, it.first, it.last, sim.seed) } ?: direct
        val runner = CalibrationRunner(output, source, sim.config, clock, if (sim.gyro) monitor else null, link = link)
        val progress = ArrayList<CaptureProgress>()
        var run: Run? = null
        var error: Throwable? = null
        backgroundScope.launch {
          try {
            // like the app: the framing pattern (all on) streams before the capture
            output.show(runner.patterns.frame(PatternStep.AllOn))
            kotlinx.coroutines.delay(1_000)
            val start = currentTime
            sim.dropoutAtMillis?.let { at ->
                backgroundScope.launch {
                    kotlinx.coroutines.delay(at)
                    device.dropRealtime = true
                    kotlinx.coroutines.delay(sim.dropoutMillis)
                    device.dropRealtime = false
                }
            }
            val outcome = runner.capture { progress += it }
            val decoded = (outcome as? CaptureOutcome.Completed)?.let { runner.decode(it) }
            // like the app: the refine step runs right after the decoding, the camera still on
            val refine = if (sim.config.refineMissing && decoded?.success == true) {
                if (sim.refineDelayMillis > 0) kotlinx.coroutines.delay(sim.refineDelayMillis)
                runner.refineMissing(outcome as CaptureOutcome.Completed, sim.beforeRefine?.invoke(decoded) ?: decoded)
            } else null
            val end = currentTime
            val result = refine?.result ?: decoded
            // with motion, the first frame (the result's coordinates) was taken wherever the
            // camera pointed then: measure against the truth moved by the median offset
            val acc = result?.takeIf { it.success }?.let { r ->
                val ref = if (sim.trace == null) 0f to 0f else medianOffset(r, cam.positions)
                accuracy(r, cam, ref, onlyIndices)
            }
            val beforeAcc = if (refine == null) acc else decoded?.takeIf { it.success }?.let { r ->
                accuracy(r, cam, if (sim.trace == null) 0f to 0f else medianOffset(r, cam.positions), onlyIndices)
            }
            run = Run(outcome, result, acc, runner, end - start, progress, refine, decoded, beforeAcc, usb?.first, usbLink, usbSent)
          } catch (e: Throwable) {
            error = e
          }
        }
        testScheduler.advanceUntilIdle()
        while (run == null && error == null) {
            testScheduler.advanceTimeBy(100)
            testScheduler.runCurrent()
        }
        error?.let { throw it }
        return run!!
    }
}
