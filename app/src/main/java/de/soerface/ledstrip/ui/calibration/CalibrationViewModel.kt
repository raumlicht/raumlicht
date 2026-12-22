package de.soerface.ledstrip.ui.calibration

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.soerface.ledstrip.calibration.CalibrationConfig
import de.soerface.ledstrip.calibration.CalibrationResult
import de.soerface.ledstrip.calibration.CalibrationRunner
import de.soerface.ledstrip.calibration.FrameSource
import de.soerface.ledstrip.calibration.Stability
import de.soerface.ledstrip.calibration.StabilityMeter
import de.soerface.ledstrip.wled.LedFrame
import de.soerface.ledstrip.wled.LedOutput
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
    /** Motion in pixels: frame to frame while framing, against the reference while capturing. */
    val motion: Float = 0f,
    /** All frames captured, now decoding. */
    val analysing: Boolean = false,
    val result: CalibrationResult? = null,
    val error: String? = null,
) {
    val stability: Stability get() = StabilityMeter.level(motion)
}

/** The three-step calibration flow: frame the strip, capture the patterns, check and save. */
class CalibrationViewModel : ViewModel() {
    private val _state = MutableStateFlow(CalibrationUiState())
    val state: StateFlow<CalibrationUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var output: LedOutput? = null
    val config = CalibrationConfig()

    /** Lights all LEDs dimly so the user can see the strip in the preview while framing. */
    fun showFramingPattern(out: LedOutput) {
        output = out
        viewModelScope.launch {
            val level = config.ledLevel
            out.show(LedFrame.solid(out.ledCount, rgb(level, level, level)))
        }
    }

    fun onLiveMotion(motion: Float) {
        if (_state.value.step == CalibrationStep.FRAME) _state.update { it.copy(motion = motion) }
    }

    /**
     * Runs the capture with frames from [source]. [prepare] runs first (e.g. locking the camera's
     * exposure), [finish] after the capture.
     */
    fun start(
        out: LedOutput,
        source: FrameSource,
        prepare: suspend () -> Unit = {},
        finish: () -> Unit = {},
    ) {
        if (job?.isActive == true) return
        output = out
        val runner = CalibrationRunner(out, source, config)
        _state.update {
            CalibrationUiState(step = CalibrationStep.CAPTURE, frame = 0, totalFrames = runner.totalFrames, motion = 0f)
        }
        job = viewModelScope.launch {
            try {
                // show the first pattern's brightness before locking the exposure
                out.show(runner.patterns.frame(runner.patterns.steps.first()))
                prepare()
                delay(300)
                val captures = withContext(Dispatchers.Default) {
                    runner.capture { p ->
                        _state.update { it.copy(frame = p.frame, totalFrames = p.total, motion = p.shift?.magnitude ?: it.motion) }
                    }
                }
                _state.update { it.copy(analysing = true) }
                showFramingFrame(out)
                val result = withContext(Dispatchers.Default) { runner.decode(captures, System.currentTimeMillis()) }
                _state.update { it.copy(step = CalibrationStep.CHECK, result = result, error = null, analysing = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(step = CalibrationStep.FRAME, error = e.message ?: e.toString(), analysing = false) }
            } finally {
                finish()
            }
        }
    }

    private suspend fun showFramingFrame(out: LedOutput) {
        val level = config.ledLevel
        out.show(LedFrame.solid(out.ledCount, rgb(level, level, level)))
    }

    /** Back to framing. */
    fun retry() {
        job?.cancel()
        _state.value = CalibrationUiState()
        output?.let { showFramingPattern(it) }
    }

    fun cancel() {
        job?.cancel()
    }
}
