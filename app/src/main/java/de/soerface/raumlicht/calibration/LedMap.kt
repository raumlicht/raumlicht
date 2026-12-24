package de.soerface.raumlicht.calibration

import kotlinx.serialization.Serializable

/**
 * Result of a camera calibration: where each physical LED is, in normalized image coordinates
 * (x and y in 0..1 of the calibration image's width and height, y downwards).
 * [aspect] (= width / height of that image) is needed to draw the map undistorted.
 */
@Serializable
data class LedMap(
    val ledCount: Int,
    val imageWidth: Int,
    val imageHeight: Int,
    /** One entry per LED index 0 until [ledCount], in index order. */
    val leds: List<MappedLed>,
    val createdAtMillis: Long = 0,
    /**
     * The room's devices (LED index order) when the map was made; null for maps of the
     * single-device app. Lets a room map survive reordering or removing devices.
     */
    val segments: List<de.soerface.raumlicht.rooms.MapSegment>? = null,
) {
    val aspect: Float get() = imageWidth.toFloat() / imageHeight

    val foundCount: Int get() = leds.count { !it.estimated }
    val estimatedCount: Int get() = leds.count { it.estimated }

    operator fun get(index: Int): MappedLed = leds[index]
}

@Serializable
data class MappedLed(
    val index: Int,
    val x: Float,
    val y: Float,
    /** 0..1; how sure the calibration is about this position. 0 for estimated LEDs. */
    val confidence: Float,
    /** True if the LED was not detected and its position was interpolated from its neighbours. */
    val estimated: Boolean,
)
