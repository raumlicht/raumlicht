package de.soerface.ledstrip.calibration

/**
 * Result of a camera calibration: the position of each physical LED in normalized
 * image coordinates (0..1). Placeholder for the calibration feature; filled in later.
 */
data class LedMap(val positions: Map<Int, Point>) {
    data class Point(val x: Float, val y: Float)
}
