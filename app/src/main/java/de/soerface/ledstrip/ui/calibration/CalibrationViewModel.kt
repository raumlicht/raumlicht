package de.soerface.ledstrip.ui.calibration

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.soerface.ledstrip.calibration.CalibrationConfig
import de.soerface.ledstrip.calibration.CalibrationResult
import de.soerface.ledstrip.calibration.CalibrationRunner
import de.soerface.ledstrip.calibration.FrameSource
import de.soerface.ledstrip.calibration.CaptureOutcome
import de.soerface.ledstrip.calibration.GrayImage
import de.soerface.ledstrip.calibration.MotionConfig
import de.soerface.ledstrip.calibration.MotionProbe
import de.soerface.ledstrip.calibration.Stability
import de.soerface.ledstrip.calibration.StabilityIndicator
import de.soerface.ledstrip.wled.LedFrame
import de.soerface.ledstrip.wled.LedOutput
import de.soerface.ledstrip.wled.StripLinkMonitor
import de.soerface.ledstrip.wled.rgb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    /** The strip stopped following the stream during the capture: paused, reconnecting. */
    val stripLost: Boolean = false,
    val result: CalibrationResult? = null,
    val error: String? = null,
    /** Diagnostics of the last capture (timings, sensors), shown under "Details". */
    val details: String? = null,
    /** Set by the screen: the motion sensor sends no data, the image alone judges motion. */
    val motionNote: String? = null,
    /** Experimental: colour patterns (3 bits per frame, fewer frames). */
    val colorPatterns: Boolean = false,
)

/** The three-step calibration flow: frame the strip, capture the patterns, check and save. */
class CalibrationViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(CalibrationUiState())
    val state: StateFlow<CalibrationUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var output: LedOutput? = null
    private val baseConfig = CalibrationConfig()

    /** The settings of the next capture (with the colour patterns if switched on). */
    /** Several strips (a room): where each begins in the LED index; empty for one. */
    var stripBreaks: List<Int> = emptyList()

    val config: CalibrationConfig get() = baseConfig.copy(
        colorPatterns = _state.value.colorPatterns,
        stripBreaks = stripBreaks,
        waitForSlowestDevice = stripBreaks.isNotEmpty(),
    )

    fun setColorPatterns(on: Boolean) = _state.update { it.copy(colorPatterns = on) }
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
        val runner = CalibrationRunner(out, source, config, motion = motion, motionConfig = motionConfig, link = link)
        runner.timings.linkInfo = { listOfNotNull(streamInfo(), link?.summary()).joinToString("; ") }
        _state.update {
            CalibrationUiState(step = CalibrationStep.CAPTURE, totalFrames = runner.totalFrames, stability = it.stability, speed = it.speed, colorPatterns = it.colorPatterns)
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
                        _state.update { it.copy(aborted = outcome.message, holdStill = false, stripLost = false, details = details(runner, diagnostics)) }
                        showFramingFrame(out)
                    }
                    is CaptureOutcome.Completed -> {
                        linkJob?.cancel()
                        val details = details(runner, diagnostics)
                        _state.update { it.copy(captured = true, stripLost = false, analysing = true, holdStill = false, reference = outcome.reference, details = details) }
                        onCaptured()
                        showFramingFrame(out)
                        val decodeStart = System.nanoTime()
                        val result = withContext(Dispatchers.Default) { runner.decode(outcome, System.currentTimeMillis()) }
                        val decodeMs = (System.nanoTime() - decodeStart) / 1_000_000
                        _state.update {
                            it.copy(step = CalibrationStep.CHECK, result = result, error = null, analysing = false, details = "$details\nAnalysis $decodeMs ms")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (deviceInfo.isEmpty()) deviceInfo = withContext(Dispatchers.Default) { describeDevice() }
                _state.update {
                    it.copy(step = CalibrationStep.FRAME, error = e.message ?: e.toString(), analysing = false, captured = false, details = details(runner, diagnostics))
                }
            } finally {
                linkJob?.cancel()
                finish()
            }
        }
    }

    /** Build, device and CPU benchmark line, measured after each capture. */
    private var deviceInfo = ""

    private fun describeDevice(): String = runCatching { DeviceInfo.describe(getApplication()) }.getOrDefault("")

    private fun details(runner: CalibrationRunner, diagnostics: () -> String): String =
        listOf(runner.timings.summary(), runCatching(diagnostics).getOrDefault(""), deviceInfo).filter { it.isNotBlank() }.joinToString("\n")

    private suspend fun showFramingFrame(out: LedOutput) {
        val level = config.ledLevel
        out.show(LedFrame.solid(out.ledCount, rgb(level, level, level)))
    }

    /** Back to framing. */
    fun retry() {
        job?.cancel()
        indicator.reset()
        _state.value = CalibrationUiState(colorPatterns = _state.value.colorPatterns)
        output?.let { showFramingPattern(it) }
    }

    fun cancel() {
        job?.cancel()
    }
}
