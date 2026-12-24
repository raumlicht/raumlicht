package de.soerface.raumlicht.calibration3d

import de.soerface.raumlicht.calibration.sim.CameraPose3D
import de.soerface.raumlicht.calibration.sim.Layout3DShape
import de.soerface.raumlicht.calibration.sim.VirtualCamera3D
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.calibration.sim.VirtualLayout3D
import de.soerface.raumlicht.calibration.sim.VirtualWalk
import de.soerface.raumlicht.mapping3d.LedStatus
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** Counting needy LEDs in rendered preview frames of the virtual 3D camera. */
class NeedyLedCounterTest {
    private val layout = VirtualLayout3D.create(Layout3DShape.TREE)

    private fun camera(azimuth: Double, seed: Long = 3) = VirtualCamera3D(
        layout,
        CameraPose3D.orbit(layout.centroid, 200.0, azimuth, layout.centroid.y + 60, target = layout.centroid),
        VirtualWalk.DEMO_INTRINSICS,
        VirtualCameraConfig(noise = 3f, seed = seed),
    )

    /** Feeds [millis] of preview frames at [fps] showing [statuses] (null: before the first view). */
    private fun count(cam: VirtualCamera3D, statuses: List<LedStatus>?, mode: NeedyLedCounter.Mode, millis: Long = 1_000, fps: Int = 12, start: Long = 0): NeedyLedCounter {
        val counter = NeedyLedCounter()
        counter.mode = mode
        var t = start
        while (t <= start + millis) {
            val frame = StatusAnimation.frame(layout.size, statuses, t)
            counter.add(cam.camera.render(frame).image, t * 1_000_000)
            t += 1000L / fps
        }
        return counter
    }

    private fun mixed() = List(layout.size) { i -> LedStatus.entries[(i / 7) % 3] }

    @Test
    fun countsBlinkingAndPulsingLedsNotLocatedOnes() {
        for (az in listOf(0.0, 75.0, 200.0)) {
            for (start in listOf(0L, 130L, 370L)) {
                val cam = camera(az, seed = start + 1)
                val statuses = mixed()
                val counter = count(cam, statuses, NeedyLedCounter.Mode.VARYING, start = start)
                val needyVisible = cam.visible.filter { statuses[it].needsWork }
                val truth = needyVisible.size
                println("az $az start $start: counted ${counter.count}, needy visible $truth, visible ${cam.visible.size}")
                assertTrue("az $az: ${counter.count} vs $truth", counter.count >= 0.7 * truth && counter.count <= truth + 2)
                // every spot is at a needy LED
                for ((x, y) in counter.spots) {
                    val near = needyVisible.minOf { i -> val (px, py) = cam.imagePositions[i]; hypot(px - 2.0 * x - 0.5, py - 2.0 * y - 0.5) }
                    assertTrue("spot ($x, $y) is $near px from a needy LED", near < 4.0)
                }
            }
        }
    }

    @Test
    fun allLocatedCountsNothingDespiteWindowAndLamp() {
        val cam = camera(30.0)
        val counter = count(cam, List(layout.size) { LedStatus.LOCATED }, NeedyLedCounter.Mode.VARYING)
        assertTrue("counted ${counter.count}", counter.count == 0)
    }

    @Test
    fun allNeedyCountsMostVisibleLeds() {
        val cam = camera(120.0)
        val counter = count(cam, List(layout.size) { LedStatus.UNSEEN }, NeedyLedCounter.Mode.VARYING)
        println("all unseen: counted ${counter.count}, visible ${cam.visible.size}")
        assertTrue(counter.count >= 0.7 * cam.visible.size && counter.count <= cam.visible.size + 2)
    }

    @Test
    fun beforeTheFirstViewCountsDimWhiteLeds() {
        val cam = camera(0.0)
        val counter = count(cam, null, NeedyLedCounter.Mode.BRIGHT, millis = 400)
        println("first view: counted ${counter.count}, visible ${cam.visible.size}")
        assertTrue(counter.count >= 0.6 * cam.visible.size && counter.count <= cam.visible.size + 2)
    }

    @Test
    fun windowCoversOnlyTheLastSecond() {
        val cam = camera(0.0)
        val counter = NeedyLedCounter()
        val needy = List(layout.size) { LedStatus.UNSEEN }
        val located = List(layout.size) { LedStatus.LOCATED }
        for (t in 0L..1000L step 80) counter.add(cam.camera.render(StatusAnimation.frame(layout.size, needy, t)).image, t * 1_000_000)
        assertTrue(counter.count > 10)
        // everything got located: after a second the count drops to zero
        for (t in 1080L..2200L step 80) counter.add(cam.camera.render(StatusAnimation.frame(layout.size, located, t)).image, t * 1_000_000)
        assertTrue("counted ${counter.count}", counter.count == 0)
    }

    /**
     * A hand-held phone shakes a little (under the "moving" threshold): every edge of a busy
     * scene varies over the window. Round 1 counted hundreds of such "LEDs" (617 on a 139-LED
     * strip); edges and textures must not count.
     */
    @Test
    fun shakingTexturedSceneIsNotCounted() {
        val w = 480
        val h = 640
        val rnd = java.util.Random(4)
        // blocky texture with hard edges, bright and dark
        val cells = Array(h / 8 + 4) { FloatArray(w / 8 + 4) { if (rnd.nextBoolean()) 200f else 20f } }
        val counter = NeedyLedCounter()
        counter.mode = NeedyLedCounter.Mode.VARYING
        var n = 0
        for (k in 0 until 14) {
            val dx = rnd.nextInt(5) - 2
            val dy = rnd.nextInt(5) - 2
            val img = de.soerface.raumlicht.calibration.GrayImage(w, h, FloatArray(w * h) { p ->
                val x = p % w + dx + 16
                val y = p / w + dy + 16
                cells[y / 8][x / 8] + (rnd.nextGaussian() * 3).toFloat()
            })
            n = counter.add(img, k * 80_000_000L)
        }
        println("shaking texture: counted $n")
        assertTrue("counted $n", n <= 5)
    }
}
