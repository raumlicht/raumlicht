package de.soerface.raumlicht.wled

import kotlinx.coroutines.delay

/**
 * "Which strip is this?": a short flash on a device (3 bright pulses, about 1.5 s), ending dark.
 * The caller then hands the device back (release: WLED resumes its own effect after its realtime
 * timeout) or lets it follow the room again.
 */
object Blink {
    const val ON_MILLIS = 260L
    const val OFF_MILLIS = 220L
    const val PULSES = 3
    /** Bright but not blinding: a neutral white at about 70 %. */
    val COLOR = rgb(180, 180, 180)

    suspend fun run(ledCount: Int, show: suspend (LedFrame) -> Unit) {
        val on = LedFrame.solid(ledCount, COLOR)
        val off = LedFrame.black(ledCount)
        repeat(PULSES) {
            show(on)
            delay(ON_MILLIS)
            show(off)
            delay(OFF_MILLIS)
        }
    }
}
