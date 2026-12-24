package de.soerface.raumlicht.calibration

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The calibration's experimental detection (one setting, off by default; then the capture is
 * exactly the default one). When [enabled], its parts can be switched on and off:
 * [colorPatterns] (three code bits per frame in red, green and blue, with the two-channel stage
 * for a channel the camera cannot tell apart) and [refineMissing] (a second short look for the
 * LEDs the capture missed, [RefineMissing]).
 */
data class ExperimentalDetection(
    val enabled: Boolean = false,
    val colorPatterns: Boolean = true,
    val refineMissing: Boolean = true,
) {
    val useColorPatterns: Boolean get() = enabled && colorPatterns
    val useRefineMissing: Boolean get() = enabled && refineMissing

    /** [config] with these parts switched on. */
    fun applyTo(config: CalibrationConfig): CalibrationConfig =
        config.copy(colorPatterns = useColorPatterns, refineMissing = useRefineMissing)
}

/**
 * The [ExperimentalDetection] setting of a calibration screen: starts at the default, then the
 * saved value ([load], which may return at once, before the screen's other state exists) unless
 * the user changed it first; changes are [save]d. Self-contained, so a view model can create it
 * anywhere in its constructor: loading never touches the view model's own fields (the 3D walk
 * crashed when the saved value arrived during construction, 0.1.105).
 */
class ExperimentalDetectionSetting(
    private val scope: CoroutineScope,
    load: suspend () -> ExperimentalDetection?,
    private val save: suspend (ExperimentalDetection) -> Unit,
) {
    private val _value = MutableStateFlow(ExperimentalDetection())
    val value: StateFlow<ExperimentalDetection> = _value

    @Volatile private var changed = false

    init {
        scope.launch {
            val saved = runCatching { load() }.getOrNull()
            if (saved != null && !changed) _value.value = saved
        }
    }

    fun set(d: ExperimentalDetection) {
        changed = true
        _value.value = d
        scope.launch { runCatching { save(d) } }
    }
}
