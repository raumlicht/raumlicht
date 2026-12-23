package de.soerface.ledstrip.calibration3d

import de.soerface.ledstrip.calibration.CalibrationConfig
import de.soerface.ledstrip.calibration.CalibrationRunner
import de.soerface.ledstrip.wled.WledLinkMonitor
import de.soerface.ledstrip.calibration.CameraFrame
import de.soerface.ledstrip.calibration.CaptureOutcome
import de.soerface.ledstrip.calibration.FrameSource
import de.soerface.ledstrip.calibration.GrayImage
import de.soerface.ledstrip.calibration.MotionConfig
import de.soerface.ledstrip.calibration.MotionProbe
import de.soerface.ledstrip.calibration.Stability
import de.soerface.ledstrip.calibration.StabilityIndicator
import de.soerface.ledstrip.mapping3d.CameraIntrinsics
import de.soerface.ledstrip.mapping3d.LedMap3D
import de.soerface.ledstrip.mapping3d.LedStatus
import de.soerface.ledstrip.mapping3d.LinkProblem
import de.soerface.ledstrip.mapping3d.Mat3
import de.soerface.ledstrip.mapping3d.Quaternion
import de.soerface.ledstrip.mapping3d.ReconstructionUpdate
import de.soerface.ledstrip.mapping3d.Reconstructor
import de.soerface.ledstrip.mapping3d.StatusCounts
import de.soerface.ledstrip.mapping3d.Vec3
import de.soerface.ledstrip.mapping3d.ViewInfo
import de.soerface.ledstrip.mapping3d.ViewObservation
import de.soerface.ledstrip.wled.LedOutput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** The camera of the 3D walk: frames for the captures, a live stream for the preview analysis. */
interface WalkCamera : FrameSource {
    /** Suspends until a live frame newer than [afterNanos] is available (preview analysis). */
    suspend fun nextPreview(afterNanos: Long): CameraFrame

    /** Locks focus, exposure and white balance for a capture (best effort). */
    suspend fun lock() {}

    fun unlock() {}

    /** Intrinsics of [image], an analysis frame of this camera (as the capture delivered it). */
    fun intrinsics(image: GrayImage): CameraIntrinsics

    /** Lines for the details readout. */
    fun diagnostics(): String = ""
}

/** The phone's motion and orientation sensors, as the 3D walk needs them. */
interface WalkSensors {
    /** Rotation rate (gyroscope) for the stability indicator and the capture's re-takes. */
    val motion: MotionProbe

    /**
     * Gravity (pointing down) in camera coordinates of the upright analysis image, averaged
     * over (from, to] ([System.nanoTime] base); null if unknown.
     */
    fun gravityCam(fromNanos: Long, toNanos: Long): Vec3?

    /** Camera-to-world orientation now (rotation vector); null without such a sensor. */
    fun orientation(): Mat3?

    fun describe(): String = ""
}

data class WalkConfig(
    /** 3D views see only part of the strip: accept a view with 5 % of the LEDs. */
    val decoder: CalibrationConfig = CalibrationConfig(minFoundFraction = 0.05f),
    val motion: MotionConfig = MotionConfig(),
    val auto: AutoCaptureConfig = AutoCaptureConfig(),
    val counter: NeedyCounterConfig = NeedyCounterConfig(),
    /** Status animation frame rate on the strip. */
    val statusFps: Int = 30,
    /** The auto-capture checks its inputs this often. */
    val tickMillis: Long = 50,
    /** Gravity is averaged from this long before the capture until its end. */
    val gravityLeadMillis: Long = 500,
)

enum class WalkPhase {
    /** Between captures: the strip shows the statuses, the preview is analysed. */
    WALK,

    /** The patterns run; hold still. */
    CAPTURING,

    /** Decoding and reconstructing the last view; the camera keeps running. */
    ANALYSING,
}

enum class WalkHint { FIRST_VIEW, CAPTURING, ANALYSING, ALL_LOCATED, STEP_BACK, TOO_CLOSE, NOTHING_NEEDY, HOLD_STILL, GOOD_SPOT }

data class WalkState(
    val phase: WalkPhase = WalkPhase.WALK,
    /** Per-LED status; null before the first view. */
    val statuses: List<LedStatus>? = null,
    val counts: StatusCounts? = null,
    val views: List<ViewInfo> = emptyList(),
    /** Needy LEDs in view (before the first view: LEDs in view), max over the last second. */
    val needyInView: Int = 0,
    /** Smallest angle between the current direction and an earlier view's, degrees (null: unknown). */
    val minAngleToViews: Double? = null,
    val stability: Stability = Stability.STEADY,
    val speed: Float = 0f,
    val autoEnabled: Boolean = true,
    val auto: AutoCaptureStatus = AutoCaptureStatus(AutoPhase.WAITING, AutoBlocker.MOVING),
    val hint: WalkHint = WalkHint.FIRST_VIEW,
    val hintText: String = "",
    /** Messages of the last reconstruction update or capture. */
    val message: String? = null,
    /** The last view stayed pending for lack of shared LEDs: suggest stepping back. */
    val stepBack: Boolean = false,
    val captureFrame: Int = 0,
    val captureTotal: Int = 0,
    val holdStill: Boolean = false,
    /** During a capture: the strip stopped following the stream, waiting for it. */
    val stripLost: Boolean = false,
    /** The last capture was stopped (motion) or found too few LEDs. */
    val error: String? = null,
    val details: String? = null,
    val flatness: Double = Double.NaN,
    val meanReprojectionErrorPx: Double = Double.NaN,
) {
    val viewCount: Int get() = views.size
    val complete: Boolean get() = counts != null && counts.needy == 0
    val started: Boolean get() = views.isNotEmpty()
    val busy: Boolean get() = phase != WalkPhase.WALK
}

/**
 * The 3D calibration walk (docs/3d-mapping.md "UX flow"), plain Kotlin so the whole loop runs in
 * JVM tests: between captures the strip shows each LED's status ([StatusAnimation]), the live
 * preview is analysed for LEDs that still need work ([NeedyLedCounter]), and [AutoCapture]
 * starts a capture when the phone is steady at a new spot with needy LEDs in view. A capture
 * runs the normal 23-pattern [CalibrationRunner], decodes the view and adds it to the
 * [Reconstructor] (on its own single thread); the camera keeps running throughout.
 *
 * [start] launches the loops in [scope]; [stop] ends them (the output is left as it is).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WalkSession(
    val ledCount: Int,
    private val output: LedOutput,
    private val camera: WalkCamera,
    private val sensors: WalkSensors,
    private val scope: CoroutineScope,
    val spacingM: Double = 1.0 / 30,
    val config: WalkConfig = WalkConfig(),
    private val clock: () -> Long = System::nanoTime,
    /** Decoding and preview analysis. */
    private val work: CoroutineDispatcher = Dispatchers.Default,
    /** The reconstruction (not thread-safe: must be one thread). */
    private val reconstruction: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    /** Whether the device follows the stream (polled while capturing), null: by the image only. */
    private val link: WledLinkMonitor? = null,
    /** DDP send statistics for the details. */
    private val streamInfo: () -> String? = { null },
) {
    private val _state = MutableStateFlow(WalkState())
    val state: StateFlow<WalkState> = _state.asStateFlow()

    private val _preview = MutableStateFlow<CameraFrame?>(null)
    /** The latest live frame (the demo mode shows it as the preview). */
    val preview: StateFlow<CameraFrame?> = _preview.asStateFlow()

    private val reconstructor = Reconstructor(ledCount, spacingM)
    private val observations = ArrayList<ViewObservation>()
    private val orientations = HashMap<Int, Mat3>()
    private var nextId = 0
    private val recLock = Mutex()

    private val autoCapture = AutoCapture(config.auto)
    private val indicator = StabilityIndicator(config.motion)
    private val counter = NeedyLedCounter(config.counter)
    @Volatile private var resetCounter = false
    /** The phone moved since the last capture (a new spot; also covers phones without a rotation sensor). */
    @Volatile private var movedSinceCapture = true

    private var loops: Job? = null
    private var statusJob: Job? = null
    private var captureJob: Job? = null

    val viewIds: List<Int> get() = synchronized(observations) { observations.map { it.id } }

    /** The observations of all views so far (to save and continue later). */
    fun observations(): List<ViewObservation> = synchronized(observations) { observations.toList() }

    fun start() {
        if (loops?.isActive == true) return
        loops = scope.launch {
            launch { previewLoop() }
            launch { autoLoop() }
        }
        startStatusStream()
    }

    /** Stops watching the preview and auto-capturing; the strip keeps showing the statuses. [start] resumes. */
    fun pause() {
        loops?.cancel()
        loops = null
        captureJob?.cancel()
        captureJob = null
        if (_state.value.busy) _state.update { it.copy(phase = WalkPhase.WALK) }
        autoCapture.reset()
        startStatusStream()
    }

    fun stop() {
        loops?.cancel()
        loops = null
        statusJob?.cancel()
        statusJob = null
        captureJob?.cancel()
        captureJob = null
    }

    fun setAutoEnabled(enabled: Boolean) {
        autoCapture.reset()
        _state.update { it.copy(autoEnabled = enabled) }
    }

    /** "Capture now": the manual fallback. */
    fun captureNow() {
        if (_state.value.busy || captureJob?.isActive == true) return
        captureJob = scope.launch { runCapture() }
    }

    /** Continues with views saved earlier (re-adds them in order). */
    suspend fun restore(saved: List<ViewObservation>) {
        if (saved.isEmpty()) return
        var last: ReconstructionUpdate? = null
        recLock.withLock {
            withContext(reconstruction) { for (o in saved) last = reconstructor.addView(o) }
        }
        synchronized(observations) {
            observations += saved
            for (o in saved) o.orientation?.let { orientations[o.id] = it.toMatrix() }
            nextId = saved.maxOf { it.id } + 1
        }
        last?.let { applyUpdate(it, showMessages = false) }
        resetCounter = true
    }

    /** Removes view [id] (e.g. a bad last view) and rebuilds the reconstruction. */
    fun removeView(id: Int) {
        if (_state.value.busy) return
        scope.launch { doRemove(id) }
    }

    /** Removes the last view and captures again right here. */
    fun retryLastView() {
        val id = viewIds.lastOrNull() ?: return
        if (_state.value.busy) return
        scope.launch {
            doRemove(id)
            captureNow()
        }
    }

    private suspend fun doRemove(id: Int) {
        val update = recLock.withLock { withContext(reconstruction) { reconstructor.removeView(id) } }
        synchronized(observations) {
            observations.removeAll { it.id == id }
            orientations.remove(id)
        }
        if (update != null) {
            applyUpdate(update, showMessages = false)
        } else {
            // no views left: back to the start
            _state.update { it.copy(statuses = null, counts = null, views = emptyList(), stepBack = false, message = null) }
        }
        movedSinceCapture = true
        resetCounter = true
        autoCapture.reset()
    }

    /** The current 3D map. */
    suspend fun result(): LedMap3D = recLock.withLock {
        withContext(reconstruction) { reconstructor.result(System.currentTimeMillis()) }
    }

    // ---- loops ----

    private fun startStatusStream() {
        if (statusJob?.isActive == true) return
        statusJob = scope.launch {
            val period = 1000L / config.statusFps.coerceAtLeast(1)
            while (isActive) {
                val t = clock() / 1_000_000
                output.show(StatusAnimation.frame(ledCount, _state.value.statuses, t))
                delay(period)
            }
        }
    }

    private suspend fun stopStatusStream() {
        statusJob?.cancelAndJoin()
        statusJob = null
    }

    private suspend fun previewLoop() {
        var last = Long.MIN_VALUE
        while (true) {
            val frame = withContext(work) { camera.nextPreview(last) }
            last = frame.timestampNanos
            _preview.value = frame
            val s = _state.value
            if (s.phase == WalkPhase.CAPTURING) {
                resetCounter = true
                continue
            }
            val n = withContext(work) {
                if (resetCounter) {
                    resetCounter = false
                    counter.reset()
                }
                counter.mode = if (s.statuses == null) NeedyLedCounter.Mode.BRIGHT else NeedyLedCounter.Mode.VARYING
                counter.add(frame.image, frame.timestampNanos)
            }
            _state.update { it.copy(needyInView = n) }
        }
    }

    private suspend fun autoLoop() {
        while (true) {
            tick()
            delay(config.tickMillis)
        }
    }

    private fun tick() {
        val now = clock()
        val motion = sensors.motion
        val speed = if (motion.available) motion.speed() else 0f
        val s0 = _state.value
        val stability = if (s0.phase == WalkPhase.CAPTURING) s0.stability else indicator.update(speed, now)
        // raw speed, not the indicator (which waits before it shows "Moving"): a short turn counts too
        if (s0.phase != WalkPhase.CAPTURING && (stability == Stability.MOVING || speed >= config.motion.enterMoving)) {
            movedSinceCapture = true
            resetCounter = true
        }
        val angle = minAngle()
        val firstView = !s0.started
        val input = AutoCaptureInput(
            enabled = s0.autoEnabled,
            busy = s0.busy || captureJob?.isActive == true,
            done = s0.complete,
            steady = stability == Stability.STEADY,
            moving = stability == Stability.MOVING,
            needyInView = s0.needyInView,
            firstView = firstView,
            // without having moved since the last capture, this is the same spot
            minAngleToViews = if (!movedSinceCapture && !firstView) 0.0 else angle,
        )
        val auto = autoCapture.update(now / 1_000_000, input)
        val (hint, text) = hint(s0, input, auto, angle)
        _state.update { it.copy(stability = stability, speed = speed, auto = auto, minAngleToViews = angle, hint = hint, hintText = text) }
        if (auto.phase == AutoPhase.FIRE) captureNow()
    }

    private fun minAngle(): Double? {
        val now = sensors.orientation() ?: return null
        val all = synchronized(observations) { orientations.values.toList() }
        if (all.isEmpty()) return null
        return all.minOf { ViewObservation.viewAngleDegrees(now, it) }
    }

    private fun hint(s: WalkState, input: AutoCaptureInput, auto: AutoCaptureStatus, angle: Double?): Pair<WalkHint, String> {
        val blocker = autoCapture.blocker(input.copy(enabled = true))
        val n = s.needyInView
        return when {
            s.phase == WalkPhase.CAPTURING -> WalkHint.CAPTURING to "Hold still while the strip blinks…"
            s.phase == WalkPhase.ANALYSING -> WalkHint.ANALYSING to "Working out this view. You can already walk on."
            s.complete -> WalkHint.ALL_LOCATED to "Every LED is located from at least two angles. You can finish."
            !s.started -> WalkHint.FIRST_VIEW to
                "Stand where you see most of the strip and capture the first view. Afterwards the strip itself shows what is still missing." +
                if (s.autoEnabled && n >= config.auto.minLedsFirstView) " Hold still – it captures by itself." else ""
            s.stepBack && blocker != null -> WalkHint.STEP_BACK to
                "Couldn't connect the last view yet – step back towards your last position so the views overlap."
            blocker == AutoBlocker.TOO_CLOSE -> WalkHint.TOO_CLOSE to
                if (angle != null && movedSinceCapture) "Only ${angle.roundToInt()}° from an earlier view. Walk further so the angle is different enough to measure depth."
                else "Walk on to a new spot, about a quarter turn further around the setup."
            blocker == AutoBlocker.TOO_FEW_NEEDY || (blocker == AutoBlocker.MOVING && n < config.auto.minNeedyInView) -> WalkHint.NOTHING_NEEDY to
                if (n == 0) "Nothing in view needs work. Walk on and look for amber or red LEDs."
                else "Only $n LED${if (n == 1) "" else "s"} in view need${if (n == 1) "s" else ""} work. Walk on and look for amber or red LEDs."
            blocker == AutoBlocker.MOVING -> WalkHint.HOLD_STILL to "$n LEDs that need work are in view. Hold still to capture."
            else -> WalkHint.GOOD_SPOT to
                if (s.autoEnabled) "Good spot: $n LEDs that need work are in view. Hold still – capturing automatically."
                else "Good spot: $n LEDs that need work are in view. Hold still and capture."
        }.let { if (auto.phase == AutoPhase.COUNTDOWN && it.first == WalkHint.GOOD_SPOT) WalkHint.GOOD_SPOT to "Hold still – capturing…" else it }
    }

    // ---- capture ----

    private suspend fun runCapture() {
        if (_state.value.busy) return
        _state.update { it.copy(phase = WalkPhase.CAPTURING, error = null, message = null, holdStill = false, captureFrame = 0) }
        stopStatusStream()
        val orientation = sensors.orientation()
        val start = clock()
        val runner = CalibrationRunner(output, camera, config.decoder, clock, sensors.motion.takeIf { it.available }, config.motion, link)
        runner.timings.linkInfo = { listOfNotNull(streamInfo(), link?.summary()).joinToString("; ") }
        _state.update { it.copy(captureTotal = runner.totalFrames) }
        val linkJob = link?.let { l -> scope.launch { l.run() } }
        val outcome = try {
            output.show(runner.patterns.frame(runner.patterns.steps.first()))
            camera.lock()
            delay(300)
            withContext(work) {
                runner.capture { p -> _state.update { it.copy(captureFrame = p.frame, captureTotal = p.total, holdStill = p.holdStill, stripLost = p.stripLost) } }
            }
        } catch (e: CancellationException) {
            linkJob?.cancel()
            camera.unlock()
            throw e
        } catch (e: Exception) {
            linkJob?.cancel()
            camera.unlock()
            finishCapture(error = e.message ?: e.toString(), details = details(runner, null, null))
            return
        }
        linkJob?.cancel()
        camera.unlock()
        val end = clock()
        when (outcome) {
            is CaptureOutcome.Aborted -> {
                finishCapture(error = outcome.message, details = details(runner, null, null))
                return
            }
            is CaptureOutcome.Completed -> Unit
        }
        _state.update { it.copy(phase = WalkPhase.ANALYSING, holdStill = false, stripLost = false) }
        startStatusStream()
        val gravity = sensors.gravityCam(start - config.gravityLeadMillis * 1_000_000, end)
        try {
            val t0 = System.nanoTime()
            val result = withContext(work) { runner.decode(outcome, System.currentTimeMillis()) }
            val decodeMs = (System.nanoTime() - t0) / 1_000_000
            if (!result.success) {
                finishCapture(
                    error = "Too few LEDs found in this view (${result.stats.found}). Point the phone at the strip and try again.",
                    details = details(runner, decodeMs, null),
                )
                return
            }
            val intrinsics = camera.intrinsics(result.reference)
            val id = synchronized(observations) { nextId++ }
            val obs = ViewObservation.fromCalibration(id, result, intrinsics, gravity, orientation?.let { Quaternion.fromMatrix(it) })
            val update = recLock.withLock { withContext(reconstruction) { reconstructor.addView(obs) } }
            synchronized(observations) {
                observations += obs
                orientation?.let { orientations[id] = it }
            }
            applyUpdate(update, showMessages = true)
            movedSinceCapture = false
            finishCapture(error = null, details = details(runner, decodeMs, update) + "\nView ${id + 1}: ${obs.detections.size} LEDs found" +
                (if (gravity == null) ", no gravity" else "") + (if (orientation == null) ", no rotation sensor" else ""))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            finishCapture(error = "Analysis failed: ${e.message ?: e}", details = details(runner, null, null))
        }
    }

    private fun finishCapture(error: String?, details: String?) {
        resetCounter = true
        autoCapture.reset()
        _state.update { it.copy(phase = WalkPhase.WALK, error = error, details = details, holdStill = false, stripLost = false) }
        startStatusStream()
    }

    private fun applyUpdate(u: ReconstructionUpdate, showMessages: Boolean) {
        // the latest view stayed pending for lack of shared LEDs: suggest stepping back
        val latest = u.views.maxByOrNull { it.id }
        val stepBack = u.views.size >= 2 && latest != null && !latest.linked && latest.problem == LinkProblem.TOO_FEW_SHARED
        resetCounter = true
        _state.update {
            it.copy(
                statuses = u.statuses,
                counts = u.counts,
                views = u.views,
                stepBack = stepBack,
                message = if (showMessages) u.messages.joinToString(" ") { m -> m.text }.ifBlank { null } else it.message,
                flatness = u.flatness,
                meanReprojectionErrorPx = u.meanReprojectionErrorPx,
            )
        }
    }

    private fun details(runner: CalibrationRunner, decodeMs: Long?, update: ReconstructionUpdate?): String = buildList {
        add(runner.timings.summary())
        camera.diagnostics().takeIf { it.isNotBlank() }?.let { add(it) }
        sensors.describe().takeIf { it.isNotBlank() }?.let { add(it) }
        decodeMs?.let { add("Analysis $it ms") }
        update?.let { add("Reconstruction %.0f ms, %d linked, %d pending, mean %.2f px, focal x%.3f".format(it.millis, it.linkedViews.size, it.pendingViews.size, it.meanReprojectionErrorPx, it.focalScale)) }
    }.filter { it.isNotBlank() }.joinToString("\n")
}
