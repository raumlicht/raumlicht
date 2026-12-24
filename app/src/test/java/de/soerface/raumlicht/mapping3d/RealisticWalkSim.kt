package de.soerface.raumlicht.mapping3d

import de.soerface.raumlicht.calibration.sim.CameraPose3D
import de.soerface.raumlicht.calibration.sim.VirtualCamera3D
import de.soerface.raumlicht.calibration.sim.VirtualLayout3D
import java.util.Random
import kotlin.math.cos

/**
 * A hand-held walk with the errors of a real phone, without rendering (fast): the true camera
 * differs from the intrinsics the reconstruction is given (focal off by a few percent, extra
 * radial distortion nobody modelled), detections are noisy by 1–2 px, the user steps an
 * irregular 10–25° between views, changes height and distance, does not aim at the centre and
 * holds the phone tilted. Real LEDs emit into a narrower cone than the renderer's 80°.
 */
class RealisticWalkSim(
    val layout: VirtualLayout3D,
    val seed: Long = 1,
    /** Detection noise per axis, px: each view draws its own level in this range (blur varies). */
    val noisePx: ClosedFloatingPointRange<Double> = 1.0..2.0,
    /** Relative focal error of the given intrinsics (true focal = given × (1 + this)). */
    val focalError: Double = 0.04,
    /** Radial distortion the true lens has on top of the given model (k1). */
    val extraK1: Double = 0.03,
    /** Steps between views, degrees around the object. */
    val stepDegrees: ClosedFloatingPointRange<Double> = 10.0..25.0,
    val distanceCm: ClosedFloatingPointRange<Double> = 150.0..220.0,
    /** Camera height relative to the layout's centroid, cm. */
    val heightCm: ClosedFloatingPointRange<Double> = -20.0..60.0,
    /** Maximum emission angle of an LED, degrees (5050 LEDs: about 60). */
    val emissionDegrees: Double = 65.0,
    val gravityNoiseDegrees: Double = 0.5,
    /** Fraction of LEDs in view the decoder misses (bloom, low contrast). */
    val missRate: Double = 0.05,
) {
    val given: CameraIntrinsics = Mapping3DTestSupport.INTRINSICS
    val truth: CameraIntrinsics = given.copy(
        fx = given.fx * (1 + focalError), fy = given.fy * (1 + focalError), k1 = given.k1 + extraK1,
    )
    private val random = Random(seed)
    var azimuth = 0.0
        private set
    var lastPose: CameraPose3D? = null
        private set
    private var id = 0

    private fun Random.uniform(r: ClosedFloatingPointRange<Double>) = r.start + nextDouble() * (r.endInclusive - r.start)

    /** The next pose: an irregular step around the object (in [direction], +1 or -1). */
    fun nextPose(direction: Int = 1): CameraPose3D {
        if (id > 0) azimuth += direction * random.uniform(stepDegrees)
        return poseAt(azimuth)
    }

    fun poseAt(az: Double, height: Double = random.uniform(heightCm), distance: Double = random.uniform(distanceCm)): CameraPose3D {
        val c = layout.centroid
        val aim = c + Vec3(random.nextGaussian() * 12, random.nextGaussian() * 12, random.nextGaussian() * 12)
        return CameraPose3D.orbit(c, distance, az, c.y + height, target = aim, rollDegrees = random.nextGaussian() * 4)
    }

    /** Observes the layout from [pose] (the true camera), as the decoder would report it. */
    fun observe(pose: CameraPose3D): Pair<ViewObservation, VirtualCamera3D> {
        lastPose = pose
        val cam = VirtualCamera3D(layout, pose, truth)
        val noise = random.uniform(noisePx)
        val minCos = cos(Math.toRadians(emissionDegrees))
        val dets = cam.visible.sorted().filter { layout.facing(it, pose.position) >= minCos && random.nextDouble() >= missRate }.map { i ->
            val (u, v) = cam.imagePositions[i]
            Detection(i, u + random.nextGaussian() * noise, v + random.nextGaussian() * noise, 0.6 + 0.4 * random.nextDouble())
        }
        val obs = ViewObservation(id++, given, dets, cam.gravity(random, gravityNoiseDegrees), cam.orientation(random))
        return obs to cam
    }

    fun next(direction: Int = 1): Pair<ViewObservation, VirtualCamera3D> = observe(nextPose(direction))
}
