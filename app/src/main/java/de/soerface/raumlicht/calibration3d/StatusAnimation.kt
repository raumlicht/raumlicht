package de.soerface.raumlicht.calibration3d

import de.soerface.raumlicht.mapping3d.LedStatus
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.rgb
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * What the strip shows between captures of the 3D walk (docs/3d-mapping.md, "The strip shows
 * where work is left"):
 * - [LedStatus.UNSEEN]: red, blinking fast ([BLINK_HZ]);
 * - [LedStatus.ONE_VIEW]: amber, pulsing slowly ([PULSE_HZ]) between [PULSE_MIN] and full;
 * - [LedStatus.LOCATED]: dim green, steady;
 * - before the first view (no statuses yet): every LED dim white.
 *
 * Brightness separates the states as well (for colour-blind users and the grayscale camera):
 * everything that still needs work is bright and changes over time, located LEDs are dim and
 * steady. The red has a little green in it so its luma is not too low for the camera (pure red
 * is only ~30 % luma). The pulse goes almost down to dark so the preview analysis sees a large
 * change even where the camera saturates.
 */
object StatusAnimation {
    const val BLINK_HZ = 2.0
    const val PULSE_HZ = 1.0
    const val PULSE_MIN = 0.08

    val RED = rgb(255, 36, 12)
    val AMBER = rgb(255, 140, 0)
    val GREEN_DIM = rgb(0, 40, 8)
    val WHITE_DIM = rgb(60, 60, 60)

    /** True while a fast-blinking LED is on at [timeMillis] (50 % duty). */
    fun blinkOn(timeMillis: Long): Boolean {
        val periodMs = 1000.0 / BLINK_HZ
        return (timeMillis.mod(periodMs.toLong())) < periodMs / 2
    }

    /** Amber pulse level at [timeMillis]: [PULSE_MIN] at the start of each period, 1 in its middle. */
    fun pulse(timeMillis: Long): Double {
        val periodMs = (1000.0 / PULSE_HZ).toLong()
        val phase = timeMillis.mod(periodMs).toDouble() / periodMs
        return PULSE_MIN + (1 - PULSE_MIN) * (0.5 - 0.5 * cos(2 * PI * phase))
    }

    /** Colour (`0xRRGGBB`) of an LED with [status] at [timeMillis]; null status = before the first view. */
    fun color(status: LedStatus?, timeMillis: Long): Int = when (status) {
        null -> WHITE_DIM
        LedStatus.UNSEEN -> if (blinkOn(timeMillis)) RED else 0
        LedStatus.ONE_VIEW -> scale(AMBER, pulse(timeMillis))
        LedStatus.LOCATED -> GREEN_DIM
    }

    /** The frame for [ledCount] LEDs at [timeMillis]; [statuses] null = before the first view. */
    fun frame(ledCount: Int, statuses: List<LedStatus>?, timeMillis: Long): LedFrame {
        if (statuses == null) return LedFrame.solid(ledCount, WHITE_DIM)
        val red = color(LedStatus.UNSEEN, timeMillis)
        val amber = color(LedStatus.ONE_VIEW, timeMillis)
        return LedFrame(ledCount) { i ->
            when (statuses.getOrNull(i)) {
                LedStatus.UNSEEN, null -> red
                LedStatus.ONE_VIEW -> amber
                LedStatus.LOCATED -> GREEN_DIM
            }
        }
    }

    fun scale(color: Int, f: Double): Int = rgb(
        ((color shr 16 and 0xFF) * f).roundToInt(),
        ((color shr 8 and 0xFF) * f).roundToInt(),
        ((color and 0xFF) * f).roundToInt(),
    )
}
