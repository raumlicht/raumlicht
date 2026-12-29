package de.soerface.raumlicht.ui.calibration

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.soerface.raumlicht.calibration.CalibrationConfig
import de.soerface.raumlicht.calibration.LedMap
import de.soerface.raumlicht.calibration.MapMerge
import de.soerface.raumlicht.calibration.CalibrationResult
import de.soerface.raumlicht.calibration.CalibrationRunner
import de.soerface.raumlicht.calibration.FrameSource
import de.soerface.raumlicht.calibration.CaptureOutcome
import de.soerface.raumlicht.calibration.ExperimentalDetection
import de.soerface.raumlicht.calibration.RefineOutcome
import de.soerface.raumlicht.calibration.RefineIssue
import de.soerface.raumlicht.calibration.NoCameraFramesException
import de.soerface.raumlicht.R
import de.soerface.raumlicht.data.SettingsRepository
import de.soerface.raumlicht.calibration.GrayImage
import de.soerface.raumlicht.calibration.MotionConfig
import de.soerface.raumlicht.calibration.MotionProbe
import de.soerface.raumlicht.calibration.Stability
import de.soerface.raumlicht.calibration.StabilityIndicator
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
import de.soerface.raumlicht.wled.StripLinkMonitor
import de.soerface.raumlicht.wled.rgb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class CalibrationStep { FRAME, CAPTURE, CHECK }

data class CalibrationUiState(
    val step: CalibrationStep = CalibrationStep.FRAME,
    val frame: Int = 0,
    val totalFrames: Int = 0,
    /** Frames taken again because the camera moved. */
    val retakes: Int = 0,
    /** The last frame was blurred: waiting for the user to hold still. */
    val holdStill: Boolean = false,
    /** Smoothed camera speed in px/s of the working image (indicator input, for debugging). */
    val speed: Float = 0f,
    val stability: Stability = Stability.STEADY,
    /** All frames captured: the camera is off, the phone can be put down. */
    val captured: Boolean = false,
    /** The first all-on frame (shown dimmed while analysing). */
    val reference: GrayImage? = null,
    /** All frames captured, now decoding. */
    val analysing: Boolean = false,
    /** The capture was stopped (the camera moved too much, or the strip stopped responding). */
    val aborted: String? = null,
    /** Why the capture was stopped (for the text shown; [aborted] is the technical message). */
    val abortReason: de.soerface.raumlicht.calibration.CaptureAbort? = null,
    /** The strip stopped following the stream during the capture: paused, reconnecting. */
    val stripLost: Boolean = false,
    val result: CalibrationResult? = null,
    val error: String? = null,
    /** Diagnostics of the last capture (timings, sensors), shown under "Details". */
    val details: String? = null,
    /** Set by the screen: the motion sensor sends no data, the image alone judges motion. */
    val motionNote: String? = null,
    /** The experimental detection (colour patterns, refine missing LEDs); off by default. */
    val detection: ExperimentalDetection = ExperimentalDetection(),
    /** Refine missing LEDs: the camera still runs; decoding, then the second look (frame of total, 0 while decoding). */
    val refining: Boolean = false,
    val refineFrame: Int = 0,
    val refineTotal: Int = 0,
    /** What the refine step did, null if it did not run. */
    val refine: RefineOutcome? = null,
    /** Calibrating only this strip (index in the room), placed into the saved map; null: the whole room. */
    val only: Int? = null,
    /** With [only]: the new capture merged into the saved map. */
    val merge: MapMerge.Result? = null,
) {
    /** Experimental colour patterns for this capture. */
    val colorPatterns: Boolean get() = detection.useColorPatterns
}

/** A strip of the room, for recalibrating only it. */
data class RecalibrationTarget(val device: Int, val label: String, val range: IntRange, val inMap: Boolean)

/** The 2D scan: frame the strip, capture the patterns, check and save. */
class CalibrationViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(CalibrationUiState())
    val state: StateFlow<CalibrationUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var output: LedOutput? = null
    private val baseConfig = CalibrationConfig()

    /** The settings of the next capture (with the colour patterns if switched on). */
    /** Several strips (a room): where each begins in the LED index; empty for one. */
    var stripBreaks: List<Int> = emptyList()

    val config: CalibrationConfig get() = _state.value.detection.applyTo(baseConfig).copy(
        stripBreaks = stripBreaks,
        waitForSlowestDevice = stripBreaks.isNotEmpty(),
        // one strip of a room: the others need not all be in the picture
        minFoundFraction = if (_state.value.only != null) 0.05f else baseConfig.minFoundFraction,
    )

    private val settings = SettingsRepository(application)

    init {
        viewModelScope.launch {
            val saved = runCatching { settings.experimentalDetection.first() }.getOrNull() ?: return@launch
            _state.update { if (it.step == CalibrationStep.FRAME) it.copy(detection = saved) else it }
        }
    }

    /** Switches the experimental detection (kept for the next calibrations). */
    fun setDetection(d: ExperimentalDetection) {
        _state.update { it.copy(detection = d) }
        viewModelScope.launch { runCatching { settings.setExperimentalDetection(d) } }
    }

    /** The saved room map (in the room's order) and which LEDs it covers: makes [targets] possible. */
    var base: Pair<LedMap, BooleanArray>? = null
        private set
    var targets: List<RecalibrationTarget> = emptyList()
        private set

    fun setRecalibration(base: Pair<LedMap, BooleanArray>?, targets: List<RecalibrationTarget>) {
        this.base = base
        this.targets = if (base == null) emptyList() else targets
        // a strip the map lacks is what is most likely to be calibrated
        if (_state.value.only == null && _state.value.step == CalibrationStep.FRAME) {
            this.targets.firstOrNull { !it.inMap }?.let { t -> _state.update { it.copy(only = t.device) } }
        }
    }

    fun setOnly(device: Int?) = _state.update { it.copy(only = device) }
    val motionConfig = MotionConfig()
    private val indicator = StabilityIndicator(motionConfig)

    /** Lights all LEDs dimly so the user can see the strip in the preview while framing. */
    fun showFramingPattern(out: LedOutput) {
        output = out
        viewModelScope.launch {
            val level = config.ledLevel
            out.show(LedFrame.solid(out.ledCount, rgb(level, level, level)))
        }
    }

    /**
     * The live camera speed (px/s) for the stability indicator. [fromSensor]: measured by the
     * motion sensor; image-based speeds are ignored while capturing (the blinking LEDs disturb
     * them; the capture reports its own).
     */
    fun onLiveMotion(speed: Float, fromSensor: Boolean) {
        val s = _state.value
        if (s.captured || s.step == CalibrationStep.CHECK) return
        if (s.step == CalibrationStep.CAPTURE && !fromSensor) return
        updateStability(speed)
    }

    private fun updateStability(speed: Float) {
        val level = synchronized(indicator) { indicator.update(speed, System.nanoTime()) }
        _state.update { it.copy(speed = speed, stability = level) }
    }

    /**
     * Runs the capture with frames from [source] and camera motion from [motion]. [prepare] runs
     * first (e.g. locking the camera's exposure), [onCaptured] as soon as the last frame is
     * taken (stop the camera), [finish] after the capture in any case.
     */
    fun start(
        out: LedOutput,
        source: FrameSource,
        motion: MotionProbe? = null,
        prepare: suspend () -> Unit = {},
        onCaptured: () -> Unit = {},
        finish: () -> Unit = {},
        diagnostics: () -> String = { "" },
        /** Polls the device during the capture (WLED `live`), null: judge by the image only. */
        link: StripLinkMonitor? = null,
        /** DDP send statistics for the details. */
        streamInfo: () -> String? = { null },
    ) {
        if (job?.isActive == true) return
        output = out
        lastCapture = null
        skipLook = false
        val cfg = config
        val runner = CalibrationRunner(out, source, cfg, motion = motion, motionConfig = motionConfig, link = link)
        runner.timings.linkInfo = { listOfNotNull(streamInfo(), link?.summary()).joinToString("; ") }
        _state.update {
            CalibrationUiState(step = CalibrationStep.CAPTURE, totalFrames = runner.totalFrames, stability = it.stability, speed = it.speed, detection = it.detection, only = it.only)
        }
        deviceInfo = ""
        job = viewModelScope.launch {
            val linkJob = link?.let { l -> launch { l.run() } }
            try {
                // show the first pattern's brightness before locking the exposure
                out.show(runner.patterns.frame(runner.patterns.steps.first()))
                prepare()
                delay(300)
                val outcome = withContext(Dispatchers.Default) {
                    runner.capture { p ->
                        _state.update { it.copy(frame = p.frame, totalFrames = p.total, retakes = p.retakes, holdStill = p.holdStill, stripLost = p.stripLost) }
                        if (motion?.available != true) p.imageSpeed?.let { updateStability(it) }
                    }
                }
                deviceInfo = withContext(Dispatchers.Default) { describeDevice() }
                when (outcome) {
                    is CaptureOutcome.Aborted -> {
                        linkJob?.cancel()
                        _state.update { it.copy(aborted = outcome.message, abortReason = outcome.reason, holdStill = false, stripLost = false, details = details(runner, diagnostics)) }
                        showFramingFrame(out)
                    }
                    is CaptureOutcome.Completed -> {
                        lastCapture = runner to outcome
                        var details = details(runner, diagnostics)
                        val refineOn = cfg.refineMissing
                        val result: CalibrationResult
                        val decodeMs: Long
                        var refine: RefineOutcome? = null
                        if (refineOn) {
                            // Refine missing LEDs: the camera keeps running; decode, then look
                            // again for the LEDs the capture missed
                            _state.update { it.copy(refining = true, refineFrame = 0, refineTotal = 0, stripLost = false, holdStill = false, reference = outcome.reference, details = details) }
                            val decodeStart = System.nanoTime()
                            val decoded = withContext(Dispatchers.Default) { runner.decode(outcome, System.currentTimeMillis()) }
                            decodeMs = (System.nanoTime() - decodeStart) / 1_000_000
                            refine = secondLook(runner, outcome, decoded)
                            result = refine.result
                            details += "\n" + refine.summary()
                            linkJob?.cancel()
                            _state.update { it.copy(captured = true, refining = false, analysing = true, details = details, refine = refine) }
                            onCaptured()
                            showFramingFrame(out)
                        } else {
                            linkJob?.cancel()
                            _state.update { it.copy(captured = true, stripLost = false, analysing = true, holdStill = false, reference = outcome.reference, details = details) }
                            onCaptured()
                            showFramingFrame(out)
                            val decodeStart = System.nanoTime()
                            result = withContext(Dispatchers.Default) { runner.decode(outcome, System.currentTimeMillis()) }
                            decodeMs = (System.nanoTime() - decodeStart) / 1_000_000
                        }
                        showCheck(result, "$details\nAnalysis $decodeMs ms")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (deviceInfo.isEmpty()) deviceInfo = withContext(Dispatchers.Default) { describeDevice() }
                _state.update {
                    it.copy(step = CalibrationStep.FRAME, error = errorText(e), analysing = false, captured = false, refining = false, details = details(runner, diagnostics))
                }
            } finally {
                linkJob?.cancel()
                finish()
            }
        }
    }

    /** Check step: the result [result] (merged into the room's map when calibrating one strip). */
    private suspend fun showCheck(result: CalibrationResult, details: String) {
        val target = _state.value.only?.let { d -> targets.firstOrNull { it.device == d } }
        val b = base
        val merge = if (target != null && b != null && result.map != null && result.map.ledCount == b.first.ledCount) {
            withContext(Dispatchers.Default) { MapMerge.merge(b.first, b.second, result.map, target.range) }
        } else null
        val mergeLine = merge?.let { m ->
            "\nMerge into the room map: ${m.model ?: "failed"}, ${m.inliers}/${m.anchors} anchor LEDs, rms %.1f px".format(m.rmsPx)
        } ?: ""
        _state.update {
            it.copy(step = CalibrationStep.CHECK, result = result, merge = merge, error = null, analysing = false, details = "$details$mergeLine")
        }
    }

    /** The last completed capture (runner and frames), for [lookAgain]. */
    private var lastCapture: Pair<CalibrationRunner, CaptureOutcome.Completed>? = null

    /** The Check step can look again for missed LEDs ([lookAgain]). */
    val canLookAgain: Boolean get() = lastCapture != null && _state.value.result?.map?.let { it.estimatedCount > 0 } == true

    /**
     * Check step, by hand: the experimental second look ([CalibrationRunner.refineMissing]) for
     * the LEDs the result still misses, against the last capture (the phone should be where it
     * was: anchor LEDs measure and compensate a small shift, a larger one is reported and nothing
     * is merged). The camera runs again meanwhile; [prepare] waits for it and locks it as for the
     * capture, [onCaptured] and [finish] as in [start].
     */
    fun lookAgain(prepare: suspend () -> Unit = {}, onCaptured: () -> Unit = {}, finish: () -> Unit = {}) {
        if (job?.isActive == true) return
        val (runner, outcome) = lastCapture ?: return
        val before = _state.value.result?.takeIf { it.success } ?: return
        val out = output ?: return
        val detailsBefore = _state.value.details.orEmpty()
        skipLook = false
        _state.update {
            it.copy(
                step = CalibrationStep.CAPTURE, captured = false, analysing = false, refining = true, refineFrame = 0, refineTotal = 0,
                aborted = null, abortReason = null, error = null, stripLost = false, holdStill = false, merge = null,
            )
        }
        job = viewModelScope.launch {
            try {
                prepare()
                val refine = secondLook(runner, outcome, before)
                _state.update { it.copy(captured = true, refining = false, analysing = true, refine = refine) }
                onCaptured()
                showFramingFrame(out)
                showCheck(refine.result, "$detailsBefore\nLooked again by hand: ${refine.summary()}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // back to the result as it was
                _state.update { it.copy(captured = false, refining = false, analysing = false) }
                showCheck(before, "$detailsBefore\nLooked again by hand: failed: ${e.message ?: e}")
            } finally {
                finish()
            }
        }
    }

    /** The second look's own job, so that the X can stop it and keep what the capture found. */
    private var looking: Job? = null

    /** The X came before the second look began (still decoding, or the camera starting). */
    private var skipLook = false

    private suspend fun secondLook(runner: CalibrationRunner, outcome: CaptureOutcome.Completed, before: CalibrationResult): RefineOutcome {
        if (skipLook) return RefineOutcome(before, 0, 0, message = "cancelled")
        val look = viewModelScope.async(Dispatchers.Default) {
            runner.refineMissing(outcome, before) { f, t -> _state.update { it.copy(refineFrame = f, refineTotal = t) } }
        }
        looking = look
        return try {
            look.await()
        } catch (e: CancellationException) {
            // the whole scan was cancelled, or only the look (then the result stays as it was)
            currentCoroutineContext().ensureActive()
            RefineOutcome(before, 0, 0, message = "cancelled")
        } catch (e: Exception) {
            RefineOutcome(before, 0, 0, message = "failed: ${e.message ?: e}", issue = RefineIssue.FAILED)
        } finally {
            looking = null
            // it still puts the camera and the strip back: nothing else may drive them before that
            withContext(NonCancellable) { look.cancelAndJoin() }
        }
    }

    /** The X on the capture: back to framing; during the second look only that ends, the result stays. */
    fun cancelCapture() {
        if (_state.value.refining) {
            skipLook = true
            looking?.cancel()
        } else retry()
    }

    /** An exception for the Frame step, in the app's language. */
    private fun errorText(e: Exception): String {
        val app = getApplication<Application>()
        return if (e is NoCameraFramesException) app.getString(R.string.calib_no_camera_frames)
        else app.getString(R.string.calib_something_failed, e.message ?: e.toString())
    }

    /** Build, device and CPU benchmark line, measured after each capture. */
    private var deviceInfo = ""

    private fun describeDevice(): String = runCatching { DeviceInfo.describe(getApplication()) }.getOrDefault("")

    private fun details(runner: CalibrationRunner, diagnostics: () -> String): String =
        listOf(runner.timings.summary(), runCatching(diagnostics).getOrDefault(""), deviceInfo).filter { it.isNotBlank() }.joinToString("\n")
            .also { de.soerface.raumlicht.diag.AppLog.i("calibration", it) }

    private suspend fun showFramingFrame(out: LedOutput) {
        val level = config.ledLevel
        out.show(LedFrame.solid(out.ledCount, rgb(level, level, level)))
    }

    /** Back to framing. */
    fun retry() {
        job?.cancel()
        lastCapture = null
        indicator.reset()
        _state.value = CalibrationUiState(detection = _state.value.detection, only = _state.value.only)
        output?.let { showFramingPattern(it) }
    }

    fun cancel() {
        job?.cancel()
    }
}
