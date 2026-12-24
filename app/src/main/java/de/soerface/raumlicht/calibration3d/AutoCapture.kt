package de.soerface.raumlicht.calibration3d

/** Thresholds of the 3D walk's auto-capture (docs/3d-mapping.md, "Auto-capture"). */
data class AutoCaptureConfig(
    /** The phone must have been steady this long before the countdown starts. */
    val steadyMillis: Long = 1_000,
    /** Countdown (with a haptic tick) before the capture; movement cancels it. */
    val countdownMillis: Long = 1_200,
    /** LEDs that need work that must be in view (bright, changing spots in the preview). */
    val minNeedyInView: Int = 3,
    /** Before the first view: LEDs (dim white spots) that must be in view. */
    val minLedsFirstView: Int = 10,
    /** The viewing direction must differ from every earlier view by at least this much. */
    val minAngleDegrees: Double = 15.0,
)

/** What keeps the auto-capture from starting (also drives the hint texts). */
enum class AutoBlocker {
    /** Auto-capture is switched off. */
    DISABLED,

    /** A capture or its analysis is running. */
    BUSY,

    /** Every LED is located: nothing more to capture. */
    DONE,

    /** The phone moves. */
    MOVING,

    /** Too few LEDs that need work in view. */
    TOO_FEW_NEEDY,

    /** Too close to an earlier view's direction. */
    TOO_CLOSE,
}

enum class AutoPhase {
    /** Conditions not met, see [AutoCaptureStatus.blocker]. */
    WAITING,

    /** Conditions met, waiting for the phone to be steady for [AutoCaptureConfig.steadyMillis]. */
    STEADYING,

    /** The countdown runs ([AutoCaptureStatus.progress]). */
    COUNTDOWN,

    /** Capture now (reported once; then the machine waits until [AutoCapture.reset]). */
    FIRE,
}

data class AutoCaptureStatus(
    val phase: AutoPhase,
    val blocker: AutoBlocker? = null,
    /** Countdown progress 0..1 (COUNTDOWN), or steadying progress (STEADYING). */
    val progress: Float = 0f,
    /** Increases when the countdown starts (one haptic tick per start). */
    val ticks: Int = 0,
    /** Increases when a running countdown is cancelled by movement. */
    val cancels: Int = 0,
)

/** One sample of the auto-capture's inputs. */
data class AutoCaptureInput(
    val enabled: Boolean,
    /** A capture or analysis runs. */
    val busy: Boolean,
    /** Every LED is located. */
    val done: Boolean,
    /** Stability indicator is "Steady" (no movement at all). */
    val steady: Boolean,
    /** Stability indicator is "Moving" (cancels a running countdown; "slight" movement does not). */
    val moving: Boolean,
    /** Needy LEDs in view (before the first view: LEDs in view). */
    val needyInView: Int,
    /** No view captured yet. */
    val firstView: Boolean,
    /** Smallest angle to an earlier view's direction, degrees; null if unknown (no rotation sensor or no views). */
    val minAngleToViews: Double?,
    /**
     * The phone has not moved since the last capture attempt (also a failed or cancelled one,
     * which left no view to measure the angle against): the same spot, blocks like [AutoBlocker.TOO_CLOSE].
     */
    val samePlace: Boolean = false,
)

/**
 * The auto-capture state machine (plain Kotlin, fed every ~50 ms with [update]): when the phone
 * has been steady for [AutoCaptureConfig.steadyMillis], enough LEDs that need work are in view
 * and the direction differs from every earlier view, a countdown of
 * [AutoCaptureConfig.countdownMillis] runs; movement cancels it, otherwise [AutoPhase.FIRE] is
 * reported once. After the capture, [reset] arms it again.
 */
class AutoCapture(val config: AutoCaptureConfig = AutoCaptureConfig()) {
    private var steadySince: Long? = null
    private var countdownStart: Long? = null
    private var fired = false
    private var ticks = 0
    private var cancels = 0

    var status: AutoCaptureStatus = AutoCaptureStatus(AutoPhase.WAITING, AutoBlocker.MOVING)
        private set

    /** Arms again (after a capture, or when switched on). */
    fun reset() {
        steadySince = null
        countdownStart = null
        fired = false
        status = AutoCaptureStatus(AutoPhase.WAITING, AutoBlocker.MOVING, ticks = ticks, cancels = cancels)
    }

    /** The first condition that is not met, or null if all are (ignoring how long it was steady). */
    fun blocker(i: AutoCaptureInput): AutoBlocker? = when {
        i.busy -> AutoBlocker.BUSY
        i.done -> AutoBlocker.DONE
        !i.enabled -> AutoBlocker.DISABLED
        !i.steady -> AutoBlocker.MOVING
        i.needyInView < (if (i.firstView) config.minLedsFirstView else config.minNeedyInView) -> AutoBlocker.TOO_FEW_NEEDY
        i.samePlace -> AutoBlocker.TOO_CLOSE
        !i.firstView && i.minAngleToViews != null && i.minAngleToViews < config.minAngleDegrees -> AutoBlocker.TOO_CLOSE
        else -> null
    }

    fun update(nowMillis: Long, input: AutoCaptureInput): AutoCaptureStatus {
        if (fired) return status
        val start = countdownStart
        if (start != null) {
            // a running countdown is only cancelled by real movement or when the scene stops qualifying
            val cancel = input.busy || input.done || !input.enabled || input.moving ||
                blocker(input.copy(steady = true)) != null
            if (cancel) {
                countdownStart = null
                steadySince = null
                if (!input.busy) cancels++
                status = AutoCaptureStatus(AutoPhase.WAITING, blocker(input) ?: AutoBlocker.MOVING, ticks = ticks, cancels = cancels)
                return status
            }
            val p = (nowMillis - start).toFloat() / config.countdownMillis
            status = if (p >= 1f) {
                fired = true
                AutoCaptureStatus(AutoPhase.FIRE, progress = 1f, ticks = ticks, cancels = cancels)
            } else {
                AutoCaptureStatus(AutoPhase.COUNTDOWN, progress = p, ticks = ticks, cancels = cancels)
            }
            return status
        }
        val b = blocker(input)
        if (b != null) {
            steadySince = null
            status = AutoCaptureStatus(AutoPhase.WAITING, b, ticks = ticks, cancels = cancels)
            return status
        }
        val since = steadySince ?: nowMillis.also { steadySince = it }
        val held = nowMillis - since
        status = if (held >= config.steadyMillis) {
            countdownStart = nowMillis
            ticks++
            AutoCaptureStatus(AutoPhase.COUNTDOWN, progress = 0f, ticks = ticks, cancels = cancels)
        } else {
            AutoCaptureStatus(AutoPhase.STEADYING, progress = held.toFloat() / config.steadyMillis, ticks = ticks, cancels = cancels)
        }
        return status
    }
}
