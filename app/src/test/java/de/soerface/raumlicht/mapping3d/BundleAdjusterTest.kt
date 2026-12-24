package de.soerface.raumlicht.mapping3d

import de.soerface.raumlicht.calibration.sim.Layout3DShape
import de.soerface.raumlicht.calibration.sim.VirtualCamera3D
import de.soerface.raumlicht.mapping3d.Mapping3DTestSupport.INTRINSICS
import de.soerface.raumlicht.mapping3d.Mapping3DTestSupport.layout
import de.soerface.raumlicht.mapping3d.Mapping3DTestSupport.orbitPoses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class BundleAdjusterTest {
    /** Starts from the truth disturbed a little and must come back to it. */
    @Test
    fun convergesBackToTruth() {
        val lay = layout(Layout3DShape.TREE)
        val poses = orbitPoses(lay, 4, 220.0, 110.0)
        val cams = poses.map { VirtualCamera3D(lay, it, INTRINSICS) }
        val seen = (0 until lay.size).filter { i -> cams.any { i in it.visible } }
        val random = Random(1)
        val truth = seen.map { lay.positions[it] / 100.0 }
        val points = Array(seen.size) { truth[it] + Vec3(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()) * 0.01 }
        val ba = BundleAdjuster(BundleConfig(), 1.0 / 30)
        val cameras = poses.mapIndexed { k, p ->
            val g = p.gravityCam
            val r = if (k == 0) p.rotation else Mat3.exp(Vec3(0.01, -0.02, 0.015)) * p.rotation
            BundleAdjuster.Camera(r, p.position / 100.0 + if (k == 0) Vec3.ZERO else Vec3(0.02, 0.0, -0.01), INTRINSICS, Geometry3D.tangentBasis(g), k == 0, if (k == 0) BundleAdjuster.heading(p.rotation) else null)
        }
        val obs = ArrayList<BundleAdjuster.Observation>()
        for ((k, c) in cams.withIndex()) for ((pi, i) in seen.withIndex()) if (i in c.visible) {
            val (u, v) = c.imagePositions[i]
            obs += BundleAdjuster.Observation(k, pi, u.toDouble(), v.toDouble(), 1.0)
        }
        val c0 = ba.cost(cameras, points, seen.toIntArray(), obs, 1.05)
        val res = ba.run(cameras, points, seen.toIntArray(), obs, 1.05, 50)
        val t0 = ba.cost(poses.mapIndexed { k, p -> BundleAdjuster.Camera(p.rotation, p.position / 100.0, INTRINSICS, Geometry3D.tangentBasis(p.gravityCam), k == 0, null) }, truth.toTypedArray(), seen.toIntArray(), obs, 1.0)
        println("cost at the truth %.2f".format(t0))
        val (r, t, _) = Mapping3DTestSupport.similarity(points.toList(), truth, allowScale = false)
        val err = points.indices.map { ((r * points[it]) + t - truth[it]).norm * 100 }
        println("BA: cost %.1f -> %.3f in %d it, focal %.4f, mean err %.3f cm max %.3f".format(c0, res.cost, res.iterations, res.focal, err.average(), err.max()))
        assertEquals(1.0, res.focal, 0.01)
        assertTrue(err.average() < 0.3)
    }
}
