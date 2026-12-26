package de.soerface.raumlicht.calibration3d

import de.soerface.raumlicht.calibration.CalibrationConfig
import de.soerface.raumlicht.calibration.CalibrationResult
import de.soerface.raumlicht.calibration.CalibrationRunner
import de.soerface.raumlicht.calibration.RefineConfig
import de.soerface.raumlicht.calibration.RefineOutcome
import de.soerface.raumlicht.calibration.RefineIssue
import de.soerface.raumlicht.calibration.NoCameraFramesException
import de.soerface.raumlicht.calibration.CaptureAbort
import de.soerface.raumlicht.wled.StripLinkMonitor
import de.soerface.raumlicht.calibration.CameraFrame
import de.soerface.raumlicht.calibration.CaptureOutcome
import de.soerface.raumlicht.calibration.FrameSource
import de.soerface.raumlicht.calibration.GrayImage
import de.soerface.raumlicht.calibration.MotionConfig
import de.soerface.raumlicht.calibration.MotionProbe
import de.soerface.raumlicht.calibration.Stability
import de.soerface.raumlicht.calibration.StabilityIndicator
import de.soerface.raumlicht.mapping3d.CameraIntrinsics
import de.soerface.raumlicht.mapping3d.LedMap3D
import de.soerface.raumlicht.mapping3d.LedStatus
import de.soerface.raumlicht.mapping3d.Mat3
import de.soerface.raumlicht.mapping3d.Quaternion
import de.soerface.raumlicht.mapping3d.ReconstructionMessage
import de.soerface.raumlicht.mapping3d.ReconstructionUpdate
import de.soerface.raumlicht.mapping3d.misfitIndices
import de.soerface.raumlicht.mapping3d.StripBreaks
import de.soerface.raumlicht.mapping3d.Reconstructor
import de.soerface.raumlicht.mapping3d.StatusCounts
import de.soerface.raumlicht.mapping3d.Vec3
import de.soerface.raumlicht.mapping3d.ViewInfo
import de.soerface.raumlicht.mapping3d.ViewObservation
import de.soerface.raumlicht.wled.LedOutput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    /**
     * 3D views see only part of the strip: accept a view with a few LEDs (every view counts).
     * The fast sequence plus every 3rd LED in 3 frames (14 frames): without them the LED
     * centres of a dense view are biased by their neighbours' light (in the simulation the
     * focal length came out ~2 % off; reprojection 0.12 instead of 0.03 px).
     */
    val decoder: CalibrationConfig = CalibrationConfig(minFoundFraction = 0.03f, refineEvery = 3),
    /** Hand-held 3D views: wait longer for a steady moment before giving up on a frame. */
    val motion: MotionConfig = MotionConfig(maxRetakeMillis = 6_000),
    /** A capture stopped by shaking is started again by itself this many times. */
    val shakeRetries: Int = 2,
    val auto: AutoCaptureConfig = AutoCaptureConfig(),
    val counter: NeedyCounterConfig = NeedyCounterConfig(),
    /** Status animation frame rate on the strip. */
    val statusFps: Int = 30,
    /** The auto-capture checks its inputs this often. */
    val tickMillis: Long = 50,
    /** Gravity is averaged from this long before the capture until its end. */
    val gravityLeadMillis: Long = 500,
    /**
     * Experimental refine step ([CalibrationConfig.refineMissing]) in the walk: only once this
     * fraction of the LEDs is located (green); before, views stay short and the next views find
     * the missing LEDs anyway (issue #6: every view took 14 + 7 frames).
     */
    val refineAfterLocated: Float = 0.7f,
    /**
     * The walk's refine step looks for at most this many LEDs of those this view missed that
     * still need work (not seen yet first, then seen in one view), one at a time (about 0.1 s
     * each, [de.soerface.raumlicht.calibration.SingleLedLook]): at most 23 frames, announced with
     * the capture's frame count before it starts.
     */
    val refineMaxLeds: Int = 15,
)

/** What [WalkState.message] and [WalkState.error] say, for the UI to word in the app's language. */
sealed interface WalkNotice {
    data object CaptureCancelled : WalkNotice
    data object TooShaky : WalkNotice
    data object NoLeds : WalkNotice
    data class TooFewLeds(val found: Int) : WalkNotice
    data class Aborted(val reason: CaptureAbort) : WalkNotice
    data object NoCameraFrames : WalkNotice
    /** Something unexpected; [detail] is the exception's (English) message. */
    data class Failed(val detail: String, val analysis: Boolean) : WalkNotice
    data class Reconstruction(val message: ReconstructionMessage) : WalkNotice
}

enum class WalkPhase {
    /** Between captures: the strip shows the statuses, the preview is analysed. */
    WALK,

    /** The patterns run; hold still. */
    CAPTURING,

    /** Decoding and reconstructing the last view; the camera keeps running. */
    ANALYSING,
}

enum class WalkHint {
    FIRST_VIEW, CAPTURING, ANALYSING, ALL_LOCATED,

    /** Where to go next ([WalkState.guidance]). */
    GUIDE,

    /** The spot qualifies: hold still for the auto-capture. */
    GOOD_SPOT,
}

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
    /** [WalkHint.FIRST_VIEW]: the auto-capture will take it once the phone is held still. */
    val firstViewAuto: Boolean = false,
    /** Messages of the last reconstruction update or capture (English; the UI words [notices]). */
    val message: String? = null,
    /** [message] for the UI, in the app's language. */
    val notices: List<WalkNotice> = emptyList(),
    /** Where to go next (null before the first view). */
    val guidance: GuidanceDirective? = null,
    /** The strip overlaps itself a lot: suggest the 2D map. */
    val heavyOverlap: Boolean = false,
    /** "n LEDs need a wider angle", … (why LEDs are not located). */
    val issueSummary: List<String> = emptyList(),
    /** "Capture now" was pressed while the last view was analysed: it starts right after. */
    val captureQueued: Boolean = false,
    val captureFrame: Int = 0,
    val captureTotal: Int = 0,
    val holdStill: Boolean = false,
    /** During a capture: the strip stopped following the stream, waiting for it. */
    val stripLost: Boolean = false,
    /** The last capture was stopped (motion) or found too few LEDs (English; the UI words [errorNotice]). */
    val error: String? = null,
    val errorNotice: WalkNotice? = null,
    val details: String? = null,
    val flatness: Double = Double.NaN,
    val meanReprojectionErrorPx: Double = Double.NaN,
) {
    val viewCount: Int get() = views.size
    val complete: Boolean get() = counts != null && counts.needy == 0
    val started: Boolean get() = views.isNotEmpty()
    val busy: Boolean get() = phase != WalkPhase.WALK

    /** "Capture now" is possible (or can be queued while analysing). */
    val canCapture: Boolean get() = phase != WalkPhase.CAPTURING
}

/**
 * The 3D calibration walk (docs/3d-mapping.md "UX flow"), plain Kotlin so the whole loop runs in
 * JVM tests: between captures the strip shows each LED's status ([StatusAnimation]), the live
 * preview is analysed for LEDs that still need work ([NeedyLedCounter]), and [AutoCapture]
 * starts a capture when the phone is steady at a new spot with needy LEDs in view. A capture
 * runs the normal [CalibrationRunner] sequence, decodes the view and adds it to the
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
    private val link: StripLinkMonitor? = null,
    /** DDP send statistics for the details. */
    private val streamInfo: () -> String? = { null },
    /** Several strips (a room): where each begins in the LED index. */
    private val stripBreaks: List<Int> = emptyList(),
) {
    private val strips = StripBreaks(stripBreaks)
    private val _state = MutableStateFlow(WalkState())
    val state: StateFlow<WalkState> = _state.asStateFlow()

    /** Experimental colour patterns for the next captures (see [CalibrationConfig.colorPatterns]). */
    @Volatile var colorPatterns: Boolean = false

    /** Experimental: after each view's capture, look again for the LEDs it missed ([CalibrationConfig.refineMissing]). */
    @Volatile var refineMissing: Boolean = false

    /**
     * Colour patterns: measure the camera's crosstalk matrix once per walk and reuse it (3 frames
     * fewer per view, issue #6). Each capture checks the LEDs' white against the one measured with
     * it ([CalibrationConfig.colorWhite]) and measures again if it changed; a capture with the
     * reused matrix whose colours could not be told apart drops it (the next view measures).
     */
    @Volatile var reuseColorMatrix: Boolean = true

    @Volatile private var colorMatrix: List<Float>? = null
    @Volatile private var colorWhite: List<Float>? = null

    /** After decoding a colour capture: keep its measured matrix, or drop a reused one that did not work. */
    private fun noteColor(r: CalibrationResult) {
        val st = r.stats
        val mode = st.colorMode ?: return
        val clean = r.success && mode == "colour"
        if (st.colorMatrixMeasured) {
            if (clean && st.colorMatrix != null && st.colorWhite != null) {
                colorMatrix = st.colorMatrix
                colorWhite = st.colorWhite
            }
        } else if (!clean) {
            colorMatrix = null
            colorWhite = null
        }
    }

    /**
     * The refine step for the next capture ([WalkConfig.refineAfterLocated]): null if it does
     * not run (switched off, or too few LEDs located yet), else its config, restricted to the
     * LEDs that still need work.
     */
    internal fun refinePlanFor(s: WalkState): RefineConfig? {
        if (!refineMissing) return null
        val st = s.statuses ?: return null
        val located = st.count { it == LedStatus.LOCATED }
        if (located < config.refineAfterLocated * ledCount) return null
        val only = st.indices.filter { st[it].needsWork }.toSet()
        if (only.isEmpty()) return null
        val refine = config.decoder.refine
        return refine.copy(
            maxLeds = config.refineMaxLeds,
            // one LED at a time: in a view of a 3D setup LEDs of different parts of the strip
            // overlap; the gaps as for the coded look (longer ones are most likely behind it)
            singleMaxLeds = config.refineMaxLeds,
            singleMaxGap = refine.maxGap,
            singleBeyondEnds = refine.beyondEnds,
            only = only,
            preferred = only.filter { st[it] == LedStatus.UNSEEN }.toSet(),
        )
    }

    /** Why the refine step does not run in the next capture (for the details), null if it does or is off. */
    private fun refineSkipped(s: WalkState): String? {
        if (!refineMissing) return null
        val located = s.statuses?.count { it == LedStatus.LOCATED } ?: 0
        return "Refine missing LEDs: not yet ($located of $ledCount located, it starts at %.0f %%)".format(100 * config.refineAfterLocated)
    }

    private val _preview = MutableStateFlow<CameraFrame?>(null)
    /** The latest live frame (the demo mode shows it as the preview). */
    val preview: StateFlow<CameraFrame?> = _preview.asStateFlow()

    private val reconstructor = Reconstructor(ledCount, spacingM, strips = strips)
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

    /** Where to go next, rebuilt after every reconstruction update. */
    @Volatile private var guide: WalkGuidance.Model? = null
    @Volatile private var queuedCapture = false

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
        capturing = false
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

    /**
     * "Capture now": always taken (no angle or "needs work" check). While the last view is
     * still being analysed it is queued and starts right after.
     */
    fun captureNow() {
        val s = _state.value
        if (s.phase == WalkPhase.ANALYSING) {
            queuedCapture = true
            _state.update { it.copy(captureQueued = true) }
            return
        }
        if (s.busy || captureJob?.isActive == true) return
        captureJob = scope.launch { runCapture() }
    }

    /**
     * The X on the capture progress: stops the running capture (only while the patterns run,
     * not while a view is analysed). Its frames are thrown away, no view is added, the strip goes
     * back to the status animation, and the auto-capture waits until the phone has moved.
     */
    fun cancelCapture() {
        if (_state.value.phase != WalkPhase.CAPTURING) return
        val job = captureJob ?: return
        queuedCapture = false
        scope.launch {
            job.cancelAndJoin()
            capturing = false
            resetCounter = true
            movedSinceCapture = false
            autoCapture.reset()
            _state.update {
                it.copy(
                    phase = WalkPhase.WALK, error = null, errorNotice = null, message = "Capture cancelled.", notices = listOf(WalkNotice.CaptureCancelled),
                    holdStill = false, stripLost = false,
                    captureQueued = false, captureFrame = 0, captureTotal = 0,
                )
            }
            startStatusStream()
        }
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
        if (last != null) refreshGuide()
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
            refreshGuide()
        } else {
            // no views left: back to the start
            guide = null
            _state.update { it.copy(statuses = null, counts = null, views = emptyList(), guidance = null, heavyOverlap = false, issueSummary = emptyList(), message = null, notices = emptyList()) }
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

    /**
     * Streams the per-LED statuses. Never while a capture shows its patterns ([capturing]): a
     * status frame between two patterns would be decoded as part of them (wrong LED indices).
     */
    private fun startStatusStream() {
        if (capturing || statusJob?.isActive == true) return
        statusJob = scope.launch {
            val period = 1000L / config.statusFps.coerceAtLeast(1)
            while (isActive && !capturing) {
                val t = clock() / 1_000_000
                output.show(StatusAnimation.frame(ledCount, _state.value.statuses, t))
                delay(period)
            }
        }
    }

    /** The patterns of a capture own the output: the status stream must not run. */
    @Volatile private var capturing = false

    /** Test hook: called when a view starts being analysed. */
    internal var onAnalysing: (suspend () -> Unit)? = null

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
            // never more than there are LEDs that need work
            val cap = s.statuses?.count { it.needsWork } ?: ledCount
            _state.update { it.copy(needyInView = n.coerceAtMost(cap)) }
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
            minAngleToViews = angle,
            // without having moved since the last capture (also a failed one), this is the same spot
            samePlace = !movedSinceCapture,
        )
        val auto = autoCapture.update(now / 1_000_000, input)
        val (hint, text, directive) = hint(s0, input, auto)
        _state.update { it.copy(stability = stability, speed = speed, auto = auto, minAngleToViews = angle, hint = hint, hintText = text, guidance = directive, firstViewAuto = firstViewAuto(s0, input)) }
        // the auto-capture stays FIRE until the capture is analysed (finishCapture resets it):
        // act on the change to FIRE only, and never queue (that was issue #6's second capture
        // at the same spot right after the first, queued while the first one was analysed)
        if (auto.phase == AutoPhase.FIRE) {
            if (!fireHandled) {
                fireHandled = true
                autoCaptureNow()
            }
        } else {
            fireHandled = false
        }
    }

    /** [AutoPhase.FIRE] was acted on (until the auto-capture leaves it). */
    private var fireHandled = false

    /** The auto-capture fired: capture now if nothing runs (unlike [captureNow], never queued). */
    private fun autoCaptureNow() {
        if (_state.value.busy || captureJob?.isActive == true) return
        captureJob = scope.launch { runCapture() }
    }

    private fun minAngle(): Double? {
        val now = sensors.orientation() ?: return null
        val all = synchronized(observations) { orientations.values.toList() }
        if (all.isEmpty()) return null
        return all.minOf { ViewObservation.viewAngleDegrees(now, it) }
    }

    /** Before the first view: enough LEDs in view for the auto-capture to take it by itself. */
    private fun firstViewAuto(s: WalkState, input: AutoCaptureInput): Boolean =
        !s.started && s.autoEnabled && s.needyInView >= config.auto.minLedsFirstView && !input.samePlace

    private fun hint(s: WalkState, input: AutoCaptureInput, auto: AutoCaptureStatus): Triple<WalkHint, String, GuidanceDirective?> {
        val n = s.needyInView
        if (s.phase == WalkPhase.CAPTURING) return Triple(WalkHint.CAPTURING, "Hold still while the strip blinks…", s.guidance)
        if (s.phase == WalkPhase.ANALYSING) return Triple(WalkHint.ANALYSING, "Working out this view. You can already walk on.", s.guidance)
        if (!s.started) {
            return Triple(
                WalkHint.FIRST_VIEW,
                "Stand where you see most of the strip and capture the first view. Afterwards the strip itself shows what is still missing." +
                    if (firstViewAuto(s, input)) " Hold still – it captures by itself." else "",
                null,
            )
        }
        if (s.complete) return Triple(WalkHint.ALL_LOCATED, "Every LED is located. You can finish.", null)
        val directive = guide?.directive(sensors.orientation())
        if (auto.phase == AutoPhase.COUNTDOWN) return Triple(WalkHint.GOOD_SPOT, "Hold still – capturing…", directive)
        if (directive != null && directive.text.isNotEmpty()) return Triple(WalkHint.GUIDE, directive.text, directive)
        return Triple(WalkHint.GUIDE, "Walk around the strip and look for amber or red LEDs.", directive)
    }

    // ---- capture ----

    /** Captures a view; then the one queued meanwhile ("Capture now" while analysing), if any. */
    private suspend fun runCapture() {
        do {
            captureOnce()
            val again = queuedCapture
            queuedCapture = false
        } while (again)
    }

    private suspend fun captureOnce() {
        if (_state.value.busy) return
        _state.update { it.copy(phase = WalkPhase.CAPTURING, error = null, errorNotice = null, message = null, notices = emptyList(), holdStill = false, captureFrame = 0, captureQueued = false) }
        capturing = true
        // a new attempt at this spot: the auto-capture waits for the phone to move (also if it fails)
        movedSinceCapture = false
        stopStatusStream()
        // decided before the capture, so its frames are part of the announced count from the start
        val refineConfig = refinePlanFor(_state.value)
        val refineFrames = refineConfig?.maxFrames ?: 0
        val refineNote = if (refineConfig == null) refineSkipped(_state.value) else null
        var attempt = 0
        while (true) {
            var linkJob: Job? = null
            var locked = false
            fun release() {
                linkJob?.cancel()
                linkJob = null
                if (locked) camera.unlock()
                locked = false
            }
            try {
            val orientation = sensors.orientation()
            val start = clock()
            val decoderConfig = config.decoder.copy(
                colorPatterns = colorPatterns, refineMissing = refineConfig != null,
                colorMatrix = colorMatrix.takeIf { colorPatterns && reuseColorMatrix && colorWhite != null },
                colorWhite = colorWhite.takeIf { colorPatterns && reuseColorMatrix && colorMatrix != null }, refine = refineConfig ?: config.decoder.refine,
                stripBreaks = stripBreaks, waitForSlowestDevice = stripBreaks.isNotEmpty(),
            )
            val runner = CalibrationRunner(output, camera, decoderConfig, clock, sensors.motion.takeIf { it.available }, config.motion, link)
            runner.timings.linkInfo = { listOfNotNull(streamInfo(), link?.summary()).joinToString("; ") }
            _state.update { it.copy(captureTotal = runner.totalFrames + refineFrames) }
            linkJob = link?.let { l -> scope.launch { l.run() } }
            val outcome = try {
                output.show(runner.patterns.frame(runner.patterns.steps.first()))
                locked = true
                camera.lock()
                delay(300)
                withContext(work) {
                    runner.capture { p -> _state.update { it.copy(captureFrame = p.frame, captureTotal = p.total + refineFrames, holdStill = p.holdStill, stripLost = p.stripLost) } }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                release()
                finishCapture(
                    error = e.message ?: e.toString(),
                    details = details(runner, null, null),
                    notice = if (e is NoCameraFramesException) WalkNotice.NoCameraFrames else WalkNotice.Failed(e.message ?: e.toString(), analysis = false),
                )
                return
            }
            if (outcome is CaptureOutcome.Completed && refineConfig != null) {
                // decode now, while the phone still points here, and look again for the LEDs
                // this view missed; the status stream stays off
                val decoded = withContext(work) { runner.decode(outcome, System.currentTimeMillis()) }
                val base = runner.totalFrames
                val refine = if (!decoded.success) null else try {
                    withContext(work) {
                        // the announced total stays (a shorter sequence just ends early; only a re-take adds)
                        var taken = 0
                        runner.refineMissing(outcome, decoded) { _, _ ->
                            taken++
                            _state.update { it.copy(captureFrame = base + taken, captureTotal = maxOf(it.captureTotal, base + taken)) }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    RefineOutcome(decoded, 0, 0, message = "failed: ${e.message ?: e}", issue = RefineIssue.FAILED)
                }
                release()
                analyse(runner, outcome, orientation, start, clock(), refine?.result ?: decoded, refine)
                return
            }
            release()
            when (outcome) {
                is CaptureOutcome.Aborted -> {
                    // shaking is not a reason to give up on this spot: wait for a steady moment, go again
                    if (outcome.reason == CaptureAbort.SHAKING && attempt < config.shakeRetries) {
                        attempt++
                        _state.update { it.copy(holdStill = true, captureFrame = 0, message = "Too shaky – starting this view again. Hold still.", notices = listOf(WalkNotice.TooShaky)) }
                        waitUntilSteady(5_000)
                        continue
                    }
                    finishCapture(error = outcome.message, details = details(runner, null, null), notice = WalkNotice.Aborted(outcome.reason))
                    return
                }
                is CaptureOutcome.Completed -> analyse(runner, outcome, orientation, start, clock(), refineNote = refineNote)
            }
            return
            } catch (e: CancellationException) {
                // cancelled (the X, or the walk paused): hand the camera back
                release()
                throw e
            }
        }
    }

    /** Waits until the phone has been steady for a moment (or [timeoutMillis]). */
    private suspend fun waitUntilSteady(timeoutMillis: Long) {
        val motion = sensors.motion
        if (!motion.available) { delay(1_000); return }
        val until = clock() + timeoutMillis * 1_000_000
        var steadySince: Long? = null
        while (clock() < until) {
            val now = clock()
            if (motion.speed() < config.motion.steadySpeed) {
                val since = steadySince ?: now.also { steadySince = it }
                if (now - since >= 500_000_000L) return
            } else {
                steadySince = null
            }
            delay(50)
        }
    }

    private suspend fun analyse(
        runner: CalibrationRunner, outcome: CaptureOutcome.Completed, orientation: Mat3?, start: Long, end: Long,
        /** Already decoded (and refined), else decoded here. */
        decoded: CalibrationResult? = null,
        refine: RefineOutcome? = null,
        /** Why the refine step did not run, for the details. */
        refineNote: String? = null,
    ) {
        _state.update { it.copy(phase = WalkPhase.ANALYSING, holdStill = false, stripLost = false) }
        onAnalysing?.invoke()
        capturing = false
        startStatusStream()
        val gravity = sensors.gravityCam(start - config.gravityLeadMillis * 1_000_000, end)
        try {
            val t0 = System.nanoTime()
            val result = decoded ?: withContext(work) { runner.decode(outcome, System.currentTimeMillis()) }
            noteColor(result)
            val decodeMs = (System.nanoTime() - t0) / 1_000_000
            val refineLine = (refine?.summary() ?: refineNote)?.let { "\n" + it } ?: ""
            if (!result.success) {
                finishCapture(
                    error = if (result.stats.found == 0) "No LEDs found in this view. Point the phone at the strip and try again."
                    else "Only ${result.stats.found} LEDs found in this view – too few to use. Point the phone at the strip and try again.",
                    details = details(runner, decodeMs, null) + refineLine,
                    notice = if (result.stats.found == 0) WalkNotice.NoLeds else WalkNotice.TooFewLeds(result.stats.found),
                )
                return
            }
            val intrinsics = camera.intrinsics(result.reference)
            currentCoroutineContext().ensureActive()
            val id = synchronized(observations) { nextId++ }
            val obs = ViewObservation.fromCalibration(id, result, intrinsics, gravity, orientation?.let { Quaternion.fromMatrix(it) })
            // once the view goes in, the reconstruction and the list of views must agree
            val update = withContext(NonCancellable) {
                val u = recLock.withLock { withContext(reconstruction) { reconstructor.addView(obs) } }
                synchronized(observations) {
                    observations += obs
                    orientation?.let { orientations[id] = it }
                }
                u
            }
            applyUpdate(update, showMessages = true)
            refreshGuide()
            val misfits = misfitIndices(obs.detections, strips = strips)
            finishCapture(error = null, details = details(runner, decodeMs, update) + refineLine + "\nView ${id + 1}: ${obs.detections.size} LEDs found, " +
                "$misfits far from their strip neighbours (likely decoded wrong)" +
                (if (gravity == null) ", no gravity" else "") + (if (orientation == null) ", no rotation sensor" else ""))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            finishCapture(error = "Analysis failed: ${e.message ?: e}", details = details(runner, null, null), notice = WalkNotice.Failed(e.message ?: e.toString(), analysis = true))
        }
    }

    private fun finishCapture(error: String?, details: String?, notice: WalkNotice? = null) {
        capturing = false
        resetCounter = true
        autoCapture.reset()
        _state.update {
            it.copy(phase = WalkPhase.WALK, error = error, errorNotice = if (error == null) null else notice, details = details, holdStill = false, stripLost = false, captureQueued = false)
        }
        startStatusStream()
    }

    private fun applyUpdate(u: ReconstructionUpdate, showMessages: Boolean) {
        resetCounter = true
        _state.update {
            it.copy(
                statuses = u.statuses,
                counts = u.counts,
                views = u.views,
                message = if (showMessages) u.messages.filter { m -> m !is ReconstructionMessage.ViewPending }.joinToString(" ") { m -> m.text }.ifBlank { null } else it.message,
                notices = if (showMessages) u.messages.filter { m -> m !is ReconstructionMessage.ViewPending }.map { m -> WalkNotice.Reconstruction(m) } else it.notices,
                flatness = u.flatness,
                meanReprojectionErrorPx = u.meanReprojectionErrorPx,
                heavyOverlap = u.heavyOverlap,
                issueSummary = u.issueSummary,
            )
        }
    }

    /** Rebuilds the "where to go next" plan from the current map. */
    private suspend fun refreshGuide() {
        val map = recLock.withLock { withContext(reconstruction) { reconstructor.result() } }
        val obs = observations()
        val sensorsById = synchronized(observations) { HashMap(orientations) }
        guide = withContext(work) { WalkGuidance.Model.from(map, obs, sensorsById) }
    }

    private fun details(runner: CalibrationRunner, decodeMs: Long?, update: ReconstructionUpdate?): String = buildList {
        add(runner.timings.summary())
        camera.diagnostics().takeIf { it.isNotBlank() }?.let { add(it) }
        sensors.describe().takeIf { it.isNotBlank() }?.let { add(it) }
        decodeMs?.let { add("Analysis $it ms") }
        update?.let { u ->
            add("Reconstruction %.0f ms, %d linked, %d pending, mean %.2f px, focal x%.3f".format(u.millis, u.linkedViews.size, u.pendingViews.size, u.meanReprojectionErrorPx, u.focalScale))
            add("Views: " + u.views.sortedBy { it.id }.joinToString(", ") { v ->
                "${v.id + 1} " + if (v.linked) "σ %.1f px".format(v.residualSigmaPx ?: Double.NaN) else "pending (${v.problem?.name?.lowercase()})"
            })
            u.issueSummary.takeIf { it.isNotEmpty() }?.let { add("Not located: " + it.joinToString("; ")) }
        }
    }.filter { it.isNotBlank() }.joinToString("\n")
}
