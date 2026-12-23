package de.soerface.ledstrip.mapping3d

import kotlinx.serialization.Serializable

/** How well an LED's 3D position is known (drives the status colours on the strip). */
@Serializable
enum class LedStatus {
    /** In no linked view: position interpolated along the strip. Red, blinking fast. */
    UNSEEN,

    /** In one linked view, or in several whose rays are almost parallel: depth uncertain. Amber, pulsing. */
    ONE_VIEW,

    /** In at least two linked views from clearly different angles, consistent. Dim green. */
    LOCATED,
    ;

    /** Still needs work (bright on the strip). */
    val needsWork: Boolean get() = this != LOCATED
}

/**
 * The result of the 3D mapping. Coordinates are metres in a gravity-aligned world frame: y up,
 * x and z horizontal (z towards the reference camera), origin at the centroid of the located LEDs.
 */
@Serializable
data class LedMap3D(
    val ledCount: Int,
    /** One entry per LED index 0 until [ledCount], in index order. */
    val leds: List<MappedLed3D>,
    val views: List<ViewPose>,
    /** LED spacing the reconstruction assumed, in metres. */
    val spacingM: Double,
    /** Refined focal length factor (1 = the intrinsics were right). */
    val focalScale: Double,
    /** Mean reprojection error over all used detections, in pixels. */
    val meanReprojectionErrorPx: Double,
    /**
     * Reconstructed length between consecutive located LEDs divided by their nominal length
     * (pairs × spacing); 1 is perfect. NaN if fewer than 2 consecutive LEDs are located.
     */
    val stripLengthRatio: Double,
    /** RMS distance of the located LEDs from their best-fit plane, divided by their extent. */
    val flatness: Double,
    val createdAtMillis: Long = 0,
) {
    val locatedCount: Int get() = leds.count { it.status == LedStatus.LOCATED }
    val oneViewCount: Int get() = leds.count { it.status == LedStatus.ONE_VIEW }
    val unseenCount: Int get() = leds.count { it.status == LedStatus.UNSEEN }

    /** The design doc's flat-setup check: "Your strip is flat – the 2D map is all you need." */
    val isFlat: Boolean get() = flatness < FLAT_THRESHOLD

    /** Mean of the per-LED error estimates of the located LEDs, in cm. */
    val meanErrorCm: Double get() = leds.filter { it.status == LedStatus.LOCATED }.map { it.errorCm }.average()

    operator fun get(index: Int): MappedLed3D = leds[index]

    companion object {
        const val FLAT_THRESHOLD = 0.03
    }
}

@Serializable
data class MappedLed3D(
    val index: Int,
    val x: Double,
    val y: Double,
    val z: Double,
    val status: LedStatus,
    /** Linked views the LED was detected in (after outlier removal). */
    val views: Int,
    /**
     * Rough position error estimate, in cm (a heuristic, not a covariance): located LEDs from
     * their depth, pixel error and ray angle; one-view and unseen LEDs grow with their distance
     * (in LEDs) to the nearest located or measured one.
     */
    val errorCm: Double,
    /** True if the position is not measured but interpolated along the strip ([LedStatus.UNSEEN]). */
    val estimated: Boolean,
) {
    val position: Vec3 get() = Vec3(x, y, z)
}

/** Pose of a linked view: camera position and camera-to-world rotation (camera x right, y down, z forward). */
@Serializable
data class ViewPose(
    val id: Int,
    val position: Vec3,
    val rotation: Quaternion,
    /** RMS reprojection error of this view's detections, in pixels. */
    val reprojectionErrorPx: Double,
    val detections: Int,
)
