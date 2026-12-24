package de.soerface.raumlicht.calibration3d

import de.soerface.raumlicht.calibration.CaptureSimSupport.Sim
import de.soerface.raumlicht.calibration.CaptureSimSupport.simulate
import de.soerface.raumlicht.calibration.sim.DemoScene3D
import de.soerface.raumlicht.calibration.sim.VirtualCamera3D
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.mapping3d.Mapping3DTestSupport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes

/**
 * The refine step per view of the 3D walk: the demo tree ([DemoScene3D]) seen from six sides,
 * 15 % of its LEDs partly hidden (8-35 % of their light: branches); LEDs at a grazing angle are
 * dim anyway. Counted against the LEDs the camera can see at all.
 */
class Refine3DViewTest {
    @Test
    fun refineFindsPartlyHiddenLedsInTreeViews() = runTest(timeout = 30.minutes) {
        val layout = DemoScene3D.layout(150, emptyList())
        val random = Random(3)
        val dim = (0 until 150).filter { random.nextFloat() < 0.15f }.associateWith { 0.08f + 0.27f * random.nextFloat() }
        val poses = Mapping3DTestSupport.orbitPoses(layout, 6, 200.0, layout.centroid.y + 30.0)
        val decoder = WalkConfig().decoder
        val rows = ArrayList<String>()
        var foundDefault = 0
        var foundRefine = 0
        var visibleTotal = 0
        var wrong = 0
        var framesDefault = 0
        var framesRefine = 0
        for ((k, pose) in poses.withIndex()) {
            val cam = VirtualCamera3D(layout, pose, Mapping3DTestSupport.INTRINSICS, VirtualCameraConfig(noise = 3f, dimmed = dim, seed = k.toLong() + 1))
            val visible = cam.visible
            val base = simulate(Sim(virtual = cam.camera, config = decoder), visible)
            val ref = simulate(Sim(virtual = cam.camera, config = decoder.copy(refineMissing = true)), visible)
            val a = base.accuracy!!
            val b = ref.accuracy!!
            visibleTotal += visible.size
            foundDefault += (a.foundFraction * visible.size).toInt()
            foundRefine += (b.foundFraction * visible.size).toInt()
            wrong += b.wrongFound
            framesDefault += base.frames
            framesRefine += ref.frames
            rows += "view ${k + 1}: ${visible.size} visible, default $a (${base.frames} frames), refine $b (${ref.frames} frames) ${ref.refine?.summary()}"
        }
        rows.forEach { println(it) }
        println(
            "3D tree, 6 views: found default %.1f %%, refine %.1f %%, wrong %d, frames %.1f -> %.1f".format(
                100.0 * foundDefault / visibleTotal, 100.0 * foundRefine / visibleTotal, wrong, framesDefault / 6.0, framesRefine / 6.0,
            ),
        )
        assertTrue(foundRefine >= foundDefault + 0.03 * visibleTotal)
        assertTrue("wrong $wrong", wrong <= 0.01 * visibleTotal)
    }
}
