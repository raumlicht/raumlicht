package de.soerface.raumlicht.mapping3d

import de.soerface.raumlicht.calibration.sim.CameraPose3D
import de.soerface.raumlicht.calibration.sim.Layout3DShape
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.calibration.sim.VirtualLayout3D
import de.soerface.raumlicht.mapping3d.Mapping3DTestSupport.accuracy
import de.soerface.raumlicht.mapping3d.Mapping3DTestSupport.layout
import de.soerface.raumlicht.mapping3d.Mapping3DTestSupport.render
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The whole pipeline per view: 23 rendered pattern frames, the real CalibrationDecoder, then the
 * 3D reconstruction; checked against the ground truth.
 */
class Reconstruction3DPipelineTest {
    /** Where the cameras stand for each layout: azimuth range (degrees), distance and height (cm). */
    private class Walk(val from: Double, val to: Double, val full: Boolean, val distance: Double, val heightAbove: Double)

    private fun walk(shape: Layout3DShape) = when (shape) {
        Layout3DShape.TREE -> Walk(0.0, 360.0, true, 200.0, 60.0)
        Layout3DShape.HELIX -> Walk(0.0, 360.0, true, 130.0, 30.0)
        Layout3DShape.WAVY_WALL -> Walk(-50.0, 50.0, false, 170.0, 30.0)
        Layout3DShape.SHELF_CORNER -> Walk(5.0, 85.0, false, 150.0, 40.0)
        Layout3DShape.FREEFORM -> Walk(0.0, 360.0, true, 200.0, 40.0)
    }

    private fun poses(lay: VirtualLayout3D, n: Int): List<CameraPose3D> {
        val w = walk(lay.shape)
        val c = lay.centroid
        val step = if (w.full) (w.to - w.from) / n else (w.to - w.from) / (n - 1)
        return (0 until n).map { k ->
            CameraPose3D.orbit(c, w.distance, w.from + k * step, c.y + w.heightAbove * (if (k % 3 == 1) 0.4 else 1.0), target = c, rollDegrees = (k % 3 - 1) * 3.0)
        }
    }

    private class Run(val map: LedMap3D, val updates: List<ReconstructionUpdate>, val views: List<SimView>)

    private fun reconstruct(views: List<SimView>, ledCount: Int = 150): Run {
        val rec = Reconstructor(ledCount)
        val updates = views.map { rec.addView(it.observation) }
        return Run(rec.result(), updates, views)
    }

    private fun describe(label: String, run: Run, lay: VirtualLayout3D): Accuracy3D {
        val acc = accuracy(run.map, lay)
        val ms = run.updates.map { it.millis }
        println(
            ("%-14s %s | linked %d/%d, focal %.3f, reproj %.2f px, length %.3f, flat %.3f, update avg %.0f max %.0f ms, decode %.0f ms/view")
                .format(label, acc.toString().replace("%", "%%").let { it }, run.map.views.size, run.views.size, run.map.focalScale, run.map.meanReprojectionErrorPx,
                    run.map.stripLengthRatio, run.map.flatness, ms.average(), ms.max(), run.views.map { it.decodeMillis }.average()),
        )
        return acc
    }

    private fun views(
        lay: VirtualLayout3D,
        n: Int,
        seed: Long = 0,
        camera: VirtualCameraConfig = VirtualCameraConfig(),
        gravityNoise: Double = 0.3,
        given: CameraIntrinsics = Mapping3DTestSupport.INTRINSICS,
        detectionNoise: Double = 0.0,
    ) = poses(lay, n).mapIndexed { k, p ->
        render(lay, p, k, seed = seed * 1000 + 100L * n + k, camera = camera, gravityNoiseDegrees = gravityNoise, givenIntrinsics = given, detectionNoisePx = detectionNoise)
    }

    /**
     * Accuracy per layout, noise level and number of views (printed; the doc's targets are
     * asserted for the tree below). Takes ~3 minutes, so it only runs with ACCURACY_TABLE=1:
     * `ACCURACY_TABLE=1 ./gradlew testDebugUnitTest --tests '*Reconstruction3DPipelineTest.accuracyTable' -i`
     */
    @Test
    fun accuracyTable() {
        assumeTrue("set ACCURACY_TABLE=1 to run", System.getenv("ACCURACY_TABLE") == "1")
        for (shape in Layout3DShape.entries) {
            val lay = layout(shape)
            val counts = if (walk(shape).full) listOf(6, 8, 12) else listOf(3, 4, 6)
            for (noise in listOf(2.5f, 6f)) {
                if (noise > 3f && shape != Layout3DShape.TREE && shape != Layout3DShape.WAVY_WALL) continue
                for (n in counts) describe("$shape n=$n σ=$noise", reconstruct(views(lay, n, camera = VirtualCameraConfig(noise = noise))), lay)
            }
            // the rendering is idealized (sub-0.1 px detections): add realistic detection errors
            for (det in listOf(0.5, 1.0)) {
                val n = if (walk(shape).full) 8 else 4
                describe("$shape n=$n det±$det", reconstruct(views(lay, n, detectionNoise = det)), lay)
            }
        }
    }

    /** The design doc's target: tree, 6 views, default noise: mean < 1 cm, max < 3 cm, length within 3 %. */
    @Test
    fun treeSixViewsMeetsTargets() {
        val lay = layout(Layout3DShape.TREE)
        val run = reconstruct(views(lay, 6))
        val acc = describe("tree 6", run, lay)
        assertEquals(6, run.map.views.size)
        assertTrue(acc.toString(), acc.located >= 140)
        assertTrue(acc.toString(), acc.meanCm < 1.0)
        assertTrue(acc.toString(), acc.maxCm < 3.0)
        assertEquals(1.0, run.map.stripLengthRatio, 0.03)
        assertTrue(abs(acc.scaleError) < 0.03)
        assertTrue(acc.tiltDegrees < 1.0)
        assertFalse(run.map.isFlat)
        assertTrue(run.updates.last().complete || run.map.unseenCount == 0)
    }

    /** Mild hand shake during each capture (registration compensates it in 2D). */
    @Test
    fun treeWithMildShake() {
        val lay = layout(Layout3DShape.TREE)
        val run = reconstruct(views(lay, 6, seed = 5, camera = VirtualCameraConfig(jitterPx = 0.7f)))
        val acc = describe("tree shake", run, lay)
        assertEquals(6, run.map.views.size)
        assertTrue(acc.toString(), acc.meanCm < 1.5)
        assertTrue(acc.toString(), acc.maxCm < 5.0)
    }

    /** LOCATED exactly where the truth says an LED was decoded in two views from clearly different angles. */
    @Test
    fun statusesMatchVisibility() {
        for (shape in listOf(Layout3DShape.TREE, Layout3DShape.FREEFORM)) {
            val lay = layout(shape)
            val vs = views(lay, if (shape == Layout3DShape.TREE) 6 else 12, seed = 2)
            val run = reconstruct(vs)
            val linked = run.map.views.map { it.id }.toSet()
            var agree = 0
            for (led in run.map.leds) {
                val seenBy = vs.filter { it.observation.id in linked && it.observation.detectedIndices.contains(led.index) }
                val centers = seenBy.map { it.camera.pose.position }
                val truthLocated = seenBy.size >= 2 && Geometry3D.parallax(lay.positions[led.index], centers) >= Math.toRadians(10.0)
                if (truthLocated == (led.status == LedStatus.LOCATED)) agree++
                if (led.status == LedStatus.UNSEEN) assertTrue("$shape LED ${led.index} unseen but detected", vs.none { led.index in it.observation.detectedIndices })
            }
            println("$shape statuses: $agree/150 agree with the truth, ${run.map.locatedCount} located, ${run.map.oneViewCount} one view, ${run.map.unseenCount} unseen")
            assertTrue("$shape: $agree", agree >= 145)
        }
    }

    /** A view from the far side shares too few known LEDs: pending, then linked once views in between exist. */
    @Test
    fun pendingViewLinksLater() {
        val lay = layout(Layout3DShape.TREE)
        val c = lay.centroid
        val az = listOf(0.0, 35.0, 180.0, 90.0, 135.0)
        val vs = az.mapIndexed { k, a -> render(lay, CameraPose3D.orbit(c, 200.0, a, c.y + 60, target = c), k, seed = 300L + k) }
        val rec = Reconstructor(150)
        val updates = vs.map { rec.addView(it.observation) }
        updates.forEach { println("pending test: view ${it.viewId}: linked ${it.linkedViews} pending ${it.pendingViews} ${it.messages.map { m -> m.text }}") }
        assertTrue(updates[1].viewLinked)
        assertEquals(listOf(2), updates[2].pendingViews)
        assertEquals(LinkProblem.TOO_FEW_SHARED, updates[2].views.first { it.id == 2 }.problem)
        assertTrue(updates[2].messages.any { it is ReconstructionMessage.ViewPending })
        assertTrue(updates.last().pendingViews.isEmpty())
        assertTrue(updates.drop(3).any { u -> u.messages.any { it is ReconstructionMessage.PendingViewsLinked && 2 in it.viewIds } })
        val acc = accuracy(rec.result(), lay)
        println("pending test: $acc".replace("%", "%%").format())
        assertTrue(acc.meanCm < 1.0)
    }

    @Test
    fun focalErrorIsCorrected() {
        val lay = layout(Layout3DShape.TREE)
        for (f in listOf(0.95, 1.05)) {
            val given = Mapping3DTestSupport.INTRINSICS.scaled(f)
            val run = reconstruct(views(lay, 6, seed = 3, given = given))
            val acc = describe("focal x$f", run, lay)
            assertEquals("focal scale", 1 / f, run.map.focalScale, 0.01)
            assertTrue(acc.toString(), acc.meanCm < 1.0)
            assertTrue(acc.toString(), abs(acc.scaleError) < 0.03)
        }
    }

    @Test
    fun gravityNoiseIsTolerated() {
        val lay = layout(Layout3DShape.TREE)
        val run = reconstruct(views(lay, 6, seed = 4, gravityNoise = 1.0))
        val acc = describe("gravity ±1°", run, lay)
        assertEquals(6, run.map.views.size)
        assertTrue(acc.toString(), acc.meanCm < 1.0)
        assertTrue(acc.toString(), acc.tiltDegrees < 1.0)
    }

    @Test
    fun flatWallIsFlagged() {
        val lay = layout(Layout3DShape.WAVY_WALL)
        val rec = Reconstructor(150)
        val updates = views(lay, 3, seed = 6).map { rec.addView(it.observation) }
        val map = rec.result()
        println("wall flatness %.4f".format(map.flatness))
        assertTrue(map.isFlat)
        assertTrue(updates.last().messages.contains(ReconstructionMessage.FlatSetup))
        val tree = Reconstructor(150)
        views(layout(Layout3DShape.TREE), 6).forEach { tree.addView(it.observation) }
        assertFalse(tree.result().isFlat)
    }

    /** A view that does not fit (garbage detections, or a pose sharing too little) never links. */
    @Test
    fun wrongViewsAreRejected() {
        val lay = layout(Layout3DShape.TREE)
        val vs = views(lay, 6, seed = 7)
        val rec = Reconstructor(150)
        vs.take(2).forEach { rec.addView(it.observation) }
        // the same LEDs as a real view, but at shuffled image positions
        val real = vs[0].observation
        val shuffled = real.detections.map { it.copy() }.zip(real.detections.shuffled(java.util.Random(1))) { a, b -> a.copy(x = b.x, y = b.y) }
        val garbage = ViewObservation(100, real.intrinsics, shuffled, real.gravityCam)
        val u1 = rec.addView(garbage)
        assertFalse(u1.viewLinked)
        assertEquals(LinkProblem.NO_CONSISTENT_POSE, u1.views.last().problem)
        // a close-up from the far side while only the front is known: too few known LEDs, pending
        val c = lay.centroid
        val back = render(lay, CameraPose3D.orbit(c, 90.0, 190.0, c.y + 20, target = c), 101, seed = 11)
        val u2 = rec.addView(back.observation)
        println("far side close-up: ${back.observation.detections.size} detected, ${u2.views.last()}")
        assertFalse(u2.viewLinked)
        assertEquals(LinkProblem.TOO_FEW_SHARED, u2.views.last().problem)
        // the rest links; the garbage view stays pending (the close-up may link once the back is known)
        val u = vs.drop(2).map { rec.addView(it.observation) }.last()
        assertTrue(u.linkedViews.containsAll(listOf(0, 1, 2, 3, 4, 5)))
        assertTrue(100 in u.pendingViews)
        val acc = accuracy(rec.result(), lay)
        assertTrue(acc.toString(), acc.meanCm < 1.0)
    }

    /** No gravity reading: the view can't be used and says so. */
    @Test
    fun viewWithoutGravityIsPending() {
        val lay = layout(Layout3DShape.TREE)
        val v = views(lay, 2, seed = 8)
        val rec = Reconstructor(150)
        rec.addView(v[0].observation)
        val o = v[1].observation
        val u = rec.addView(ViewObservation(o.id, o.intrinsics, o.detections, null))
        assertFalse(u.viewLinked)
        assertEquals(LinkProblem.NO_GRAVITY, u.views.last().problem)
    }

    /** Timing of the reconstruction alone: 6 views × 150 LEDs, and removing a view (full rebuild). */
    @Test
    fun timing() {
        val lay = layout(Layout3DShape.TREE)
        val vs = views(lay, 6, seed = 9)
        repeat(3) { round ->
            val rec = Reconstructor(150)
            val ms = vs.map { rec.addView(it.observation).millis }
            val t0 = System.nanoTime()
            val map = rec.result()
            val resultMs = (System.nanoTime() - t0) / 1e6
            val t1 = System.nanoTime()
            rec.removeView(3)
            val rebuild = (System.nanoTime() - t1) / 1e6
            println("timing round $round: per view ${ms.joinToString { "%.0f".format(it) }} ms (total %.0f), result() %.1f ms, rebuild of 5 views %.0f ms; ${map.locatedCount} located".format(ms.sum(), resultMs, rebuild))
        }
    }
}
