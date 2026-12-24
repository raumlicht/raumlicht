package de.soerface.raumlicht.mapping3d

import de.soerface.raumlicht.calibration.sim.Layout3DShape
import de.soerface.raumlicht.calibration.sim.VirtualCamera3D
import de.soerface.raumlicht.mapping3d.Mapping3DTestSupport.INTRINSICS
import de.soerface.raumlicht.mapping3d.Mapping3DTestSupport.accuracy
import de.soerface.raumlicht.mapping3d.Mapping3DTestSupport.layout
import de.soerface.raumlicht.mapping3d.Mapping3DTestSupport.orbitPoses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** The reconstruction on exact projections plus gaussian pixel noise (no rendering): fast, for the geometry. */
class ReconstructorGeometryTest {
    private fun synthetic(cam: VirtualCamera3D, id: Int, noisePx: Double, random: Random, gravityNoise: Double = 0.0): ViewObservation {
        val dets = cam.visible.sorted().map { i ->
            val (u, v) = cam.imagePositions[i]
            Detection(i, u + random.nextGaussian() * noisePx, v + random.nextGaussian() * noisePx, 1.0)
        }
        return ViewObservation(id, INTRINSICS, dets, cam.gravity(random, gravityNoise))
    }

    @Test
    fun treeFromSixExactViews() {
        val lay = layout(Layout3DShape.TREE)
        val random = Random(3)
        val rec = Reconstructor(lay.size)
        for ((k, pose) in orbitPoses(lay, 6, 220.0, 110.0).withIndex()) {
            val cam = VirtualCamera3D(lay, pose, INTRINSICS)
            val u = rec.addView(synthetic(cam, k, 0.3, random, 0.5))
            println("view $k: visible ${cam.visible.size}, ${u.counts}, linked ${u.linkedViews} pending ${u.pendingViews}, %.0f ms, focal %.4f, reproj %.2f px".format(u.millis, u.focalScale, u.meanReprojectionErrorPx))
        }
        val map = rec.result()
        val acc = accuracy(map, lay)
        println("tree synthetic: $acc, length ratio " + "%.3f".format(map.stripLengthRatio))
        assertTrue(acc.toString(), acc.meanCm < 1.0)
        assertEquals(6, map.views.size)
    }
}
