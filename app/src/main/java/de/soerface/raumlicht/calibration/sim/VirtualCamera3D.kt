package de.soerface.raumlicht.calibration.sim

import de.soerface.raumlicht.mapping3d.CameraIntrinsics
import de.soerface.raumlicht.mapping3d.Mat3
import de.soerface.raumlicht.mapping3d.Quaternion
import de.soerface.raumlicht.mapping3d.Vec3
import de.soerface.raumlicht.wled.sim.LayoutShape
import de.soerface.raumlicht.wled.sim.VirtualLayout
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos

/**
 * A camera pose in the simulation (cm, y up): [rotation] maps world to camera coordinates
 * (x right, y down, z forward), [position] is the camera centre.
 */
data class CameraPose3D(val position: Vec3, val rotation: Mat3) {
    /** Direction of gravity (down) in camera coordinates. */
    val gravityCam: Vec3 get() = rotation * Vec3(0.0, -1.0, 0.0)

    fun toCamera(world: Vec3): Vec3 = rotation * (world - position)

    companion object {
        /** Camera at [eye] looking at [target], level, rolled by [rollDegrees] around the view axis. */
        fun lookAt(eye: Vec3, target: Vec3, rollDegrees: Double = 0.0): CameraPose3D {
            val f = (target - eye).normalized()
            var right = f cross Vec3.UP
            if (right.norm < 1e-6) right = Vec3(1.0, 0.0, 0.0)
            right = right.normalized()
            val down = f cross right
            val level = Mat3.fromRows(right, down, f)
            val roll = Mat3.exp(Vec3(0.0, 0.0, Math.toRadians(rollDegrees)))
            return CameraPose3D(eye, roll * level)
        }

        /** On a horizontal circle around [center]: [azimuthDegrees] 0 = on the +z side. */
        fun orbit(center: Vec3, distance: Double, azimuthDegrees: Double, height: Double, target: Vec3 = center, rollDegrees: Double = 0.0): CameraPose3D {
            val a = Math.toRadians(azimuthDegrees)
            val eye = Vec3(center.x + distance * kotlin.math.sin(a), height, center.z + distance * cos(a))
            return lookAt(eye, target, rollDegrees)
        }
    }
}

/**
 * Renders the 3D strip from a [pose] with a pinhole camera with distortion ([intrinsics], in
 * analysis-image pixels), reusing [VirtualCamera]'s glow, background and noise: LEDs that face
 * away (more than 80° off their normal), are hidden by the core or lie outside the frame are
 * not drawn; the rest are dimmed with their emission angle. Also simulates the phone's
 * accelerometer (gravity) and rotation vector with noise.
 */
class VirtualCamera3D(
    val layout: VirtualLayout3D,
    val pose: CameraPose3D,
    val intrinsics: CameraIntrinsics,
    config: VirtualCameraConfig = VirtualCameraConfig(),
) {
    /** Ground truth: LEDs that are drawn (facing the camera, not occluded, inside the frame). */
    val visible: Set<Int>

    /** Ground truth image position per LED (also for invisible ones, where projectable). */
    val imagePositions: List<Pair<Float, Float>>

    val camera: VirtualCamera

    init {
        val minCos = cos(Math.toRadians(VirtualLayout3D.MAX_EMISSION_DEGREES))
        val vis = HashSet<Int>()
        val gains = ArrayList<Float>()
        val pos = layout.positions.mapIndexed { i, p ->
            val c = pose.toCamera(p)
            val px = intrinsics.project(c)
            val facing = layout.facing(i, pose.position)
            // the distortion polynomial folds points far outside the field of view back into the
            // frame (k2 < 0): a real lens does not see them, so the pinhole position must be near too
            val near = c.z > 0 && abs(c.x / c.z * intrinsics.fx) < intrinsics.width && abs(c.y / c.z * intrinsics.fy) < intrinsics.height
            val inside = near && px != null && px.first in 3.0..(intrinsics.width - 4.0) && px.second in 3.0..(intrinsics.height - 4.0)
            if (px != null && inside && facing >= minCos) vis += i
            gains += (0.35 + 0.65 * facing.coerceAtLeast(0.0)).toFloat()
            if (px == null) (-1000f to -1000f) else (px.first.toFloat() to px.second.toFloat())
        }
        visible = vis
        imagePositions = pos
        val cfg = config.copy(width = intrinsics.width, height = intrinsics.height, occluded = config.occluded + (layout.positions.indices.toSet() - vis))
        // VirtualCamera needs a 2D layout (it only uses its size here: positions are given)
        val flat = VirtualLayout(LayoutShape.FREEFORM, pos.map { VirtualLayout.Point(it.first, it.second) }, layout.spacingCm.toFloat())
        camera = VirtualCamera(flat, cfg, pos, gains)
    }

    /** Accelerometer gravity (down, camera coordinates), tilted by a random error of about [noiseDegrees]. */
    fun gravity(random: Random, noiseDegrees: Double): Vec3 {
        val g = pose.gravityCam
        if (noiseDegrees <= 0) return g
        val axis = Vec3(random.nextGaussian(), random.nextGaussian(), random.nextGaussian())
        val perp = (axis - g * (axis dot g)).normalized()
        return Mat3.exp(perp * Math.toRadians(noiseDegrees * random.nextGaussian())) * g
    }

    /** Rotation vector: camera-to-world rotation of the simulation frame, with a heading error of about [yawNoiseDegrees]. */
    fun orientation(random: Random, yawNoiseDegrees: Double = 5.0): Quaternion {
        val yaw = Mat3.rotY(Math.toRadians(yawNoiseDegrees * random.nextGaussian()))
        return Quaternion.fromMatrix(yaw * pose.rotation.transposed())
    }
}
