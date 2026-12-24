package de.soerface.raumlicht.mapping3d

import de.soerface.raumlicht.calibration.sim.CameraPose3D
import de.soerface.raumlicht.calibration.sim.Layout3DShape
import de.soerface.raumlicht.calibration.sim.VirtualLayout3D
import de.soerface.raumlicht.mapping3d.Mapping3DTestSupport.INTRINSICS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * Linking views (round 2): through any linked view, by PnP from few LEDs, pending clusters
 * merged into the model, a weak first pair replaced, and the uncertainty-based status. Views
 * are exact projections of chosen LED ranges plus noise (no rendering, no occlusion), so each
 * test controls which LEDs two views share.
 */
class LinkingTest {
    private val lay = VirtualLayout3D.create(Layout3DShape.TREE, 139)
    private val random = Random(11)

    private fun pose(az: Double, height: Double = 40.0, distance: Double = 200.0) =
        CameraPose3D.orbit(lay.centroid, distance, az, lay.centroid.y + height, target = lay.centroid)

    /** View [id] from [pose] that detects the LEDs in [leds] (where they project into the image). */
    private fun view(id: Int, pose: CameraPose3D, leds: Iterable<Int>, noisePx: Double = 0.4): ViewObservation {
        val dets = leds.mapNotNull { i ->
            val p = INTRINSICS.project(pose.toCamera(lay.positions[i])) ?: return@mapNotNull null
            if (p.first !in 3.0..(INTRINSICS.width - 4.0) || p.second !in 3.0..(INTRINSICS.height - 4.0)) return@mapNotNull null
            Detection(i, p.first + random.nextGaussian() * noisePx, p.second + random.nextGaussian() * noisePx)
        }
        return ViewObservation(id, INTRINSICS, dets, pose.gravityCam)
    }

    @Test
    fun linksThroughAnyLinkedViewEvenWithoutTriangulatedLeds() {
        val rec = Reconstructor(lay.size)
        rec.addView(view(0, pose(0.0), 0..60))
        val u1 = rec.addView(view(1, pose(25.0), 30..110))
        assertEquals(listOf(0, 1), u1.linkedViews)
        // shares only LEDs 61..110 with view 1, which nothing else has seen: not by PnP
        val u2 = rec.addView(view(2, pose(50.0), 61..138))
        assertTrue(u2.views.toString(), u2.viewLinked)
        val located = (61..110).count { u2.leds[it].status == LedStatus.LOCATED }
        assertTrue("located $located of 50", located >= 45)
        // three views, each LED in two of them: weaker than a walk, still around a centimetre
        val acc = Mapping3DTestSupport.accuracy(rec.result(), lay)
        assertTrue(acc.toString(), acc.meanCm < 2.0 && acc.maxCm < 5.0)
    }

    @Test
    fun linksByPnPFromEightKnownLeds() {
        val rec = Reconstructor(lay.size)
        rec.addView(view(0, pose(0.0), 0..80))
        rec.addView(view(1, pose(25.0), 0..80))
        // 8 triangulated LEDs plus new ones; shares too few with any single view for the relative pose
        val u = rec.addView(view(2, pose(40.0), (40..47) + (100..138)))
        assertTrue(u.views.toString(), u.viewLinked)
    }

    @Test
    fun pendingClusterIsMergedIntoTheModel() {
        // strict single-view linking, so only the cluster can bring views 2 and 3 in
        val config = ReconstructionConfig(minKnownToLink = 12, minSharedToLinkRelative = 30)
        val rec = Reconstructor(lay.size, config = config)
        rec.addView(view(0, pose(0.0), 0..80))
        rec.addView(view(1, pose(25.0), 0..80))
        val u2 = rec.addView(view(2, pose(50.0), 71..138))
        assertFalse("10 known LEDs are too few with minKnownToLink 12", u2.viewLinked)
        val u3 = rec.addView(view(3, pose(75.0), 71..138))
        assertEquals(u3.views.toString(), listOf(0, 1, 2, 3), u3.linkedViews)
        assertTrue(u3.newlyLinked.containsAll(listOf(2, 3)))
        assertTrue(u3.messages.any { it is ReconstructionMessage.PendingViewsLinked })
        val map = rec.result()
        val acc = Mapping3DTestSupport.accuracy(map, lay)
        println("cluster merge: $acc")
        assertTrue(acc.toString(), acc.meanCm < 1.0 && acc.maxCm < 3.0)
        assertTrue("located ${map.locatedCount}", map.locatedCount >= 130)
    }

    @Test
    fun aPendingClusterWithoutOverlapWaits() {
        val rec = Reconstructor(lay.size)
        rec.addView(view(0, pose(0.0), 0..60))
        rec.addView(view(1, pose(25.0), 0..60))
        rec.addView(view(2, pose(140.0), 80..138))
        val u = rec.addView(view(3, pose(165.0), 80..138))
        // the cluster (2, 3) shares nothing with the model and is not bigger: both stay pending
        assertEquals(listOf(0, 1), u.linkedViews)
        assertEquals(listOf(2, 3), u.pendingViews)
        // a view that bridges both links everything
        val b = rec.addView(view(4, pose(80.0), 30..110))
        assertEquals(b.views.toString(), listOf(0, 1, 2, 3, 4), b.linkedViews.sorted())
    }

    @Test
    fun aWeakFirstPairIsReplacedByABetterCluster() {
        // allow a 4° first pair, then add noisy views at almost the same spot first
        val config = ReconstructionConfig(minInitParallaxDegrees = 4.0)
        val sim = RealisticWalkSim(lay, seed = 2, noisePx = 2.0..3.0)
        val rec = Reconstructor(lay.size, config = config)
        var last: ReconstructionUpdate? = null
        for (k in 0 until 8) last = rec.addView(sim.next().first)
        val u = last!!
        println("weak first pair: ${u.linkedViews.size}/8 linked, ${u.counts}")
        assertTrue(u.views.toString(), u.linkedViews.size >= 7)
        assertTrue(u.counts.toString(), u.counts.located >= 50)
    }

    @Test
    fun aViewAtTheSameSpotAddsObservationsButNoAngle() {
        val rec = Reconstructor(lay.size)
        rec.addView(view(0, pose(0.0), 0..80))
        rec.addView(view(1, pose(30.0), 0..60))
        // again from (almost) the first spot: 61..80 are now in two views, but from one direction
        val u = rec.addView(view(2, pose(0.5, height = 42.0), 0..80))
        assertTrue(u.viewLinked)
        for (i in 63..78) {
            val s = u.leds[i]
            assertEquals("LED $i", 2, s.views)
            assertEquals("LED $i", LedStatus.ONE_VIEW, s.status)
            assertEquals("LED $i", LedIssue.NEEDS_WIDER_ANGLE, s.issue)
        }
        // LEDs in all three views are located
        assertTrue((5..55).all { u.leds[it].status == LedStatus.LOCATED })
    }

    /**
     * The owner's "stays amber no matter how many pictures": back and forth over a 100° arc with
     * 2–3 px residuals. Round 1 located fewer LEDs the more views were added (27 → 10 of 85 in
     * the study); the uncertainty rule locates most of them, accurately.
     */
    @Test
    fun moreViewsLocateMoreLedsWithNoisyDetections() {
        val sim = RealisticWalkSim(lay, seed = 1, noisePx = 2.0..3.0)
        val rec = Reconstructor(lay.size)
        val located = ArrayList<Int>()
        var u: ReconstructionUpdate? = null
        for (k in 0 until 16) {
            val phase = k % 10
            u = rec.addView(sim.observe(sim.poseAt((if (phase <= 5) phase else 10 - phase) * 20.0)).first)
            if (k + 1 in listOf(4, 8, 16)) located += u.counts.located
        }
        val multi = u!!.leds.count { it.views >= 2 }
        println("arc 2-3 px: located after 4/8/16 views $located of $multi in 2+ views")
        assertTrue(located.toString(), located[2] >= located[0])
        assertTrue("${located[2]} of $multi", located[2] >= 0.75 * multi)
        val err = StuckAmberStudyTest.trueErrors(rec.result(), lay)
        val locErr = u.leds.filter { it.status == LedStatus.LOCATED }.map { err.getValue(it.index) }
        assertTrue("mean ${locErr.average()}", locErr.average() < 1.5)
        assertTrue("max ${locErr.max()}", locErr.max() < 5.0)
    }

    @Test
    fun aRolledUpReelIsFlaggedAsHeavyOverlap() {
        // a reel: a flat spiral with 1.2 cm between windings (spacing 3.3 cm), seen from the front
        val pts = ArrayList<Vec3>()
        var a = 0.0
        val spacing = 100.0 / 30
        while (pts.size < 139) {
            val r = 6.0 + 1.2 * a / (2 * Math.PI)
            pts += Vec3(r * kotlin.math.cos(a), 100 + r * kotlin.math.sin(a), 0.0)
            a += spacing / r
        }
        val reel = VirtualLayout3D(Layout3DShape.FREEFORM, pts, pts.map { Vec3(0.0, 0.0, 1.0) }, spacing, null, 0.0)
        fun reelView(id: Int, az: Double): ViewObservation {
            val p = CameraPose3D.orbit(reel.centroid, 60.0, az, reel.centroid.y + 5, target = reel.centroid)
            val dets = pts.indices.mapNotNull { i -> INTRINSICS.project(p.toCamera(pts[i]))?.let { Detection(i, it.first, it.second) } }
            return ViewObservation(id, INTRINSICS, dets, p.gravityCam)
        }
        val v = reelView(0, 0.0)
        assertTrue("crowded ${crowdedFraction(v.detections)}", crowdedFraction(v.detections) > 0.5)
        val u = Reconstructor(139).addView(v)
        assertTrue(u.heavyOverlap)
        assertTrue(u.messages.contains(ReconstructionMessage.HeavyOverlap))
        // a tree view is not crowded
        val t = view(0, pose(0.0), 0..138)
        assertTrue("tree crowded ${crowdedFraction(t.detections)}", crowdedFraction(t.detections) < 0.1)
    }

    /** A view with a few corrupted indices: the Details line counts them, a clean view has none. */
    @Test
    fun misdecodedIndicesStandOutFromTheirStripNeighbours() {
        val clean = List(100) { i -> Detection(i, 100.0 + 6.0 * i + 2 * Math.sin(i * 0.3), 300.0 + 40 * Math.sin(i * 0.1)) }
        assertEquals(0, misfitIndices(clean))
        // swap a bit in 7 indices: the detection keeps its place, the index moves far along the strip
        val rnd = Random(1)
        val wrong = rnd.ints(0, 100).distinct().limit(7).toArray().toSet()
        // (the decoder keeps one detection per index: here the corrupted one)
        val taken = wrong.map { it xor 32 }.toSet()
        val corrupted = clean.filter { it.index !in taken || it.index in wrong }.map { d -> if (d.index in wrong) d.copy(index = d.index xor 32) else d }
            .groupBy { it.index }.values.map { it.first() }
        val n = misfitIndices(corrupted)
        println("misfits $n of ${wrong.size} corrupted")
        assertTrue("$n", n >= 5)
    }
}
