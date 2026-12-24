package de.soerface.raumlicht.mapping3d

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
    /** The room's devices when the map was made (see [de.soerface.raumlicht.calibration.LedMap.segments]). */
    val segments: List<de.soerface.raumlicht.rooms.MapSegment>? = null,
    /**
     * The room's front, set by the user ("Set as front"): heading in radians of the direction
     * from the setup towards the viewer, (sin, 0, cos) in this map's world frame. Null = the
     * heading of the first view (see [de.soerface.raumlicht.map.MapGeometry3D.defaultFrontYaw]).
     */
    val frontYaw: Double? = null,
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
     * Position error estimate, in cm: for located LEDs the uncertainty from their rays (1 σ along
     * the worst direction); one-view and unseen LEDs a heuristic that grows with their distance
     * (in LEDs) to the nearest located or measured one.
     */
    val errorCm: Double,
    /** True if the position is not measured but interpolated along the strip ([LedStatus.UNSEEN]). */
    val estimated: Boolean,
    /** Largest angle between its rays from the linked views, degrees. */
    val rayAngleDegrees: Double = 0.0,
    /** RMS reprojection error of its detections, px (NaN if it was not measured). */
    val reprojectionErrorPx: Double = Double.NaN,
    /** Why it is not located ([LedIssue.NONE] if it is). */
    val issue: LedIssue = LedIssue.NONE,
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
