package de.soerface.raumlicht.calibration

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
