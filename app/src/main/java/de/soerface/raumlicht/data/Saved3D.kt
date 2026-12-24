package de.soerface.raumlicht.data

import de.soerface.raumlicht.mapping3d.CameraIntrinsics
import de.soerface.raumlicht.mapping3d.Detection
import de.soerface.raumlicht.mapping3d.LedMap3D
import de.soerface.raumlicht.mapping3d.Quaternion
import de.soerface.raumlicht.mapping3d.Vec3
import de.soerface.raumlicht.mapping3d.ViewObservation
import kotlinx.serialization.Serializable

/**
 * A saved 3D map plus the views it was made from (without their photos), so the walk can be
 * continued later with "Add view".
 */
@Serializable
data class Saved3D(
    val map: LedMap3D,
    val views: List<SavedView3D> = emptyList(),
)

/** A [ViewObservation] without its reference image. */
@Serializable
data class SavedView3D(
    val id: Int,
    val intrinsics: CameraIntrinsics,
    val detections: List<Detection>,
    val gravityCam: Vec3?,
    val orientation: Quaternion? = null,
) {
    fun toObservation() = ViewObservation(id, intrinsics, detections, gravityCam, orientation)

    companion object {
        fun of(o: ViewObservation) = SavedView3D(o.id, o.intrinsics, o.detections, o.gravityCam, o.orientation)
    }
}
