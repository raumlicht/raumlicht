package de.soerface.raumlicht.mapping3d

import de.soerface.raumlicht.calibration.CalibrationConfig
import de.soerface.raumlicht.calibration.CalibrationDecoder
import de.soerface.raumlicht.calibration.CalibrationTestSupport
import de.soerface.raumlicht.calibration.sim.CameraPose3D
import de.soerface.raumlicht.calibration.sim.Layout3DShape
import de.soerface.raumlicht.calibration.sim.VirtualCamera3D
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.calibration.sim.VirtualLayout3D
import java.util.Random
import kotlin.math.sqrt

/** A rendered and decoded view plus its ground truth. */
class SimView(val observation: ViewObservation, val camera: VirtualCamera3D, val decodeMillis: Double)

/** Errors of a reconstruction against the ground truth after a rigid alignment on the located LEDs, in cm. */
data class Accuracy3D(
    val meanCm: Double,
    val maxCm: Double,
    val located: Int,
    val oneViewMeanCm: Double,
    val oneView: Int,
    val scaleError: Double,
    val tiltDegrees: Double,
) {
    override fun toString() = "located %d mean %.2f cm max %.2f cm | one-view %d mean %.1f cm | scale %+.2f%% tilt %.2f°"
        .format(located, meanCm, maxCm, oneView, oneViewMeanCm, scaleError * 100, tiltDegrees)
}

object Mapping3DTestSupport {
    /** For 3D views: most angles see only part of the strip, so accept a view with few LEDs. */
    val DECODER = CalibrationConfig(minFoundFraction = 0.05f, refineEvery = 3)

    /** A portrait 480x640 analysis image, ~65° vertical field of view, mild barrel distortion. */
    val INTRINSICS = CameraIntrinsics(480, 640, 500.0, 500.0, 239.5, 319.5, k1 = 0.06, k2 = -0.03)

    fun render(
        layout: VirtualLayout3D,
        pose: CameraPose3D,
        id: Int,
        seed: Long = id.toLong(),
        camera: VirtualCameraConfig = VirtualCameraConfig(),
        gravityNoiseDegrees: Double = 0.3,
        givenIntrinsics: CameraIntrinsics = INTRINSICS,
        /** Extra gaussian error on every detection (px): real LEDs are not perfect points, lenses are not perfect. */
        detectionNoisePx: Double = 0.0,
    ): SimView {
        val cam = VirtualCamera3D(layout, pose, INTRINSICS, camera.copy(seed = seed))
        val (captures, _) = CalibrationTestSupport.capture(cam.camera, DECODER)
        val t0 = System.nanoTime()
        val result = CalibrationDecoder(layout.size, DECODER).decode(captures)
        val ms = (System.nanoTime() - t0) / 1e6
        val random = Random(seed * 7919 + 1)
        val gravity = cam.gravity(random, gravityNoiseDegrees)
        var obs = if (result.success) ViewObservation.fromCalibration(id, result, givenIntrinsics, gravity, cam.orientation(random))
        else ViewObservation(id, givenIntrinsics, emptyList(), gravity)
        if (detectionNoisePx > 0) {
            val noisy = obs.detections.map { it.copy(x = it.x + random.nextGaussian() * detectionNoisePx, y = it.y + random.nextGaussian() * detectionNoisePx) }
            obs = ViewObservation(id, givenIntrinsics, noisy, gravity, obs.orientation, obs.reference)
        }
        return SimView(obs, cam, ms)
    }

    /** Standard walk around a layout: [count] views on an orbit, starting at [startAzimuth]. */
    fun orbitPoses(layout: VirtualLayout3D, count: Int, distance: Double, height: Double, startAzimuth: Double = 0.0, step: Double = 360.0 / count): List<CameraPose3D> {
        val c = layout.centroid
        return (0 until count).map { k ->
            CameraPose3D.orbit(c, distance, startAzimuth + k * step, height, target = c, rollDegrees = if (k % 2 == 0) 2.0 else -3.0)
        }
    }

    /**
     * Aligns the measured LEDs (status != UNSEEN) of [map] (metres) to the truth (cm) with a
     * rotation about the vertical axis plus a translation (the map is gravity-aligned), and
     * separately with a full similarity to report scale and tilt.
     */
    fun accuracy(map: LedMap3D, layout: VirtualLayout3D): Accuracy3D {
        val located = map.leds.filter { it.status == LedStatus.LOCATED }
        // align on the located LEDs (one-view LEDs have uncertain depth and would skew it)
        val use = located.takeIf { it.size >= 6 } ?: map.leds.filter { !it.estimated }
        val src = use.map { it.position * 100.0 }
        val dst = use.map { layout.positions[it.index] }
        val (rot, trans, scale) = similarity(src, dst)
        // tilt: how far the map's up axis is from the truth's up
        val tilt = Math.toDegrees(Vec3.angle(rot * Vec3.UP, Vec3.UP))
        // errors with the rigid part only (scale must come out right by itself)
        val (rot1, trans1, _) = similarity(src, dst, allowScale = false)
        fun err(l: MappedLed3D) = ((rot1 * (l.position * 100.0)) + trans1 - layout.positions[l.index]).norm
        val le = located.map { err(it) }
        val oe = map.leds.filter { it.status == LedStatus.ONE_VIEW && !it.estimated }.map { err(it) }
        return Accuracy3D(
            le.average(), le.maxOrNull() ?: Double.NaN, le.size,
            if (oe.isEmpty()) Double.NaN else oe.average(), oe.size, scale - 1, tilt,
        )
    }

    /** Umeyama: dst ≈ s R src + t. */
    fun similarity(src: List<Vec3>, dst: List<Vec3>, allowScale: Boolean = true): Triple<Mat3, Vec3, Double> {
        val ms = src.fold(Vec3.ZERO) { a, b -> a + b } / src.size.toDouble()
        val md = dst.fold(Vec3.ZERO) { a, b -> a + b } / dst.size.toDouble()
        val cov = DoubleArray(9)
        var varS = 0.0
        for (k in src.indices) {
            val a = src[k] - ms
            val b = dst[k] - md
            varS += a dot a
            for (i in 0..2) for (j in 0..2) cov[i * 3 + j] += b[i] * a[j]
        }
        val r = rotationFromCovariance(cov)
        var trace = 0.0
        for (k in src.indices) trace += (dst[k] - md) dot (r * (src[k] - ms))
        val s = if (allowScale) trace / varS else 1.0
        val t = md - (r * ms) * s
        return Triple(r, t, s)
    }

    /** Rotation maximizing trace(Rᵀ M) via the quaternion method (Horn). */
    private fun rotationFromCovariance(m: DoubleArray): Mat3 {
        // Horn: S_ab = Σ src_a dst_b; m[i * 3 + j] = Σ dst_i src_j
        fun S(a: Int, b: Int) = m[b * 3 + a]
        val sxx = S(0, 0); val sxy = S(0, 1); val sxz = S(0, 2)
        val syx = S(1, 0); val syy = S(1, 1); val syz = S(1, 2)
        val szx = S(2, 0); val szy = S(2, 1); val szz = S(2, 2)
        val n = arrayOf(
            doubleArrayOf(sxx + syy + szz, syz - szy, szx - sxz, sxy - syx),
            doubleArrayOf(syz - szy, sxx - syy - szz, sxy + syx, szx + sxz),
            doubleArrayOf(szx - sxz, sxy + syx, -sxx + syy - szz, syz + szy),
            doubleArrayOf(sxy - syx, szx + sxz, syz + szy, -sxx - syy + szz),
        )
        // power iteration on N + cI for the largest eigenvector
        val shift = n.sumOf { row -> row.sumOf { kotlin.math.abs(it) } }
        var q = doubleArrayOf(1.0, 0.0, 0.0, 0.0)
        repeat(500) {
            val nq = DoubleArray(4) { i -> (0..3).sumOf { j -> n[i][j] * q[j] } + shift * q[i] }
            val len = sqrt(nq.sumOf { it * it })
            q = DoubleArray(4) { nq[it] / len }
        }
        return Quaternion(q[0], q[1], q[2], q[3]).toMatrix()
    }

    fun layout(shape: Layout3DShape) = VirtualLayout3D.create(shape)
}
