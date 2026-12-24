package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.wled.sim.LayoutShape
import de.soerface.raumlicht.wled.sim.VirtualLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Recalibrating one strip of a room: the new capture (from another place, the strip moved) is
 * registered on the other strips' LEDs and only the strip's LEDs change.
 */
class MapMergeTest {
    private val w = 480
    private val h = 640

    /** A camera as a homography from the wall (cm) to the picture (px). */
    private class Cam(val m: DoubleArray) {
        fun project(x: Double, y: Double): Pair<Double, Double> {
            val d = m[6] * x + m[7] * y + 1
            return (m[0] * x + m[1] * y + m[2]) / d to (m[3] * x + m[4] * y + m[5]) / d
        }
    }

    private val oldCam = Cam(doubleArrayOf(1.4, 0.1, 40.0, -0.05, 1.5, 60.0, 0.0004, -0.0002))
    private val newCam = Cam(doubleArrayOf(1.1, -0.25, 90.0, 0.2, 1.2, 30.0, -0.0006, 0.0005))

    private val strips = listOf(
        VirtualLayout.create(LayoutShape.FREEFORM, 80),
        VirtualLayout.create(LayoutShape.S_CURVE, 60),
        VirtualLayout.create(LayoutShape.ZIGZAG, 50),
    )
    private val offsets = listOf(0.0 to 0.0, 120.0 to 20.0, 30.0 to 200.0)
    private val ranges = strips.runningFold(0) { a, s -> a + s.size }.zipWithNext { a, b -> a until b }
    private val total = strips.sumOf { it.size }

    /** Positions on the wall (cm), strip [moved] shifted and turned. */
    private fun wall(moved: Int? = null): List<Pair<Double, Double>> = strips.flatMapIndexed { k, l ->
        val (ox, oy) = offsets[k]
        l.positions.map { p ->
            var x = p.x.toDouble()
            var y = p.y.toDouble()
            if (k == moved) {
                val a = Math.toRadians(12.0)
                val rx = x * cos(a) - y * sin(a)
                val ry = x * sin(a) + y * cos(a)
                x = rx + 25
                y = ry - 15
            }
            x + ox to y + oy
        }
    }

    private fun map(cam: Cam, points: List<Pair<Double, Double>>, seed: Long, hidden: Set<Int> = emptySet(), noise: Double = 0.6): LedMap {
        val r = Random(seed)
        val leds = points.mapIndexed { i, (x, y) ->
            val (u, v) = cam.project(x, y)
            val est = i in hidden || r.nextDouble() < 0.04
            MappedLed(i, ((u + r.nextGaussian() * noise) / w).toFloat(), ((v + r.nextGaussian() * noise) / h).toFloat(), if (est) 0f else 0.9f, est)
        }
        return LedMap(points.size, w, h, leds)
    }

    private fun errors(merged: LedMap, truth: List<Pair<Double, Double>>, range: IntRange): List<Double> =
        range.filter { !merged.leds[it].estimated }.map { i ->
            val (u, v) = oldCam.project(truth[i].first, truth[i].second)
            hypot(merged.leds[i].x * w - u, merged.leds[i].y * h - v)
        }

    @Test
    fun movedStripIsPlacedIntoTheOldMap() {
        val old = map(oldCam, wall(), 1)
        val truth = wall(moved = 1)
        val new = map(newCam, truth, 2)
        val r = MapMerge.merge(old, BooleanArray(total) { true }, new, ranges[1])
        assertNull(r.failure)
        val merged = r.map!!
        val e = errors(merged, truth, ranges[1])
        println("moved strip: model ${r.model}, anchors ${r.anchors}, inliers ${r.inliers}, rms %.2f px, error mean %.2f max %.2f px".format(r.rmsPx, e.average(), e.max()))
        assertEquals(MapMerge.Model.HOMOGRAPHY, r.model)
        assertTrue(e.average() < 1.0)
        // the others are untouched
        for (i in ranges[0] + ranges[2]) assertEquals(old.leds[i], merged.leds[i])
    }

    @Test
    fun addedStripIsPlacedWhereTheMapHadNothing() {
        val truth = wall()
        val old = map(oldCam, truth, 3)
        // strip 2 is new: the saved map has nothing for it
        val covered = BooleanArray(total) { it !in ranges[2] }
        val oldPartial = old.copy(leds = old.leds.map { if (it.index in ranges[2]) MappedLed(it.index, 0.5f, 0.5f, 0f, true) else it })
        val new = map(newCam, truth, 4)
        val r = MapMerge.merge(oldPartial, covered, new, ranges[2])
        val e = errors(r.map!!, truth, ranges[2])
        println("added strip: model ${r.model}, anchors ${r.anchors}, rms %.2f px, error mean %.2f max %.2f px".format(r.rmsPx, e.average(), e.max()))
        // it lies outside the anchors (extrapolated): the noise grows with the distance
        assertTrue(e.average() < 4.0)
    }

    @Test
    fun aFewAnchorsGiveASimilarity() {
        val truth = wall(moved = 1)
        val old = map(oldCam, wall(), 5)
        // only 6 LEDs of strip 0 in the new picture, strip 2 out of view
        val hidden = (ranges[0].drop(6) + ranges[2]).toSet()
        val new = map(newCam, truth, 6, hidden)
        val r = MapMerge.merge(old, BooleanArray(total) { true }, new, ranges[1])
        assertNotNull(r.map)
        assertEquals(MapMerge.Model.SIMILARITY, r.model)
        val e = errors(r.map!!, truth, ranges[1])
        println("6 anchors: model ${r.model}, rms %.2f px, error mean %.1f px (perspective differs)".format(r.rmsPx, e.average()))
    }

    @Test
    fun tooFewAnchorsFail() {
        val truth = wall(moved = 1)
        val old = map(oldCam, wall(), 7)
        val hidden = (ranges[0].drop(2) + ranges[2]).toSet()
        val new = map(newCam, truth, 8, hidden)
        val r = MapMerge.merge(old, BooleanArray(total) { true }, new, ranges[1])
        assertNull(r.map)
        println("2 anchors: ${r.failure}")
        assertTrue(r.failure!!.contains("Only 2"))
    }

    @Test
    fun otherStripsThatMovedAreRejected() {
        val old = map(oldCam, wall(), 9)
        // in the new picture strip 0 moved as well (and the target): nothing consistent with strip 2 alone
        val truth = wall(moved = 1).mapIndexed { i, p -> if (i in ranges[0]) p.first + 60 to p.second + 40 else p }
        val new = map(newCam, truth, 10)
        val r = MapMerge.merge(old, BooleanArray(total) { true }, new, ranges[1])
        println("anchors moved: failure=${r.failure} anchors=${r.anchors}")
        assertNull(r.map)
        assertTrue(r.failure!!.contains("line up"))
    }
}
