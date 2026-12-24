package de.soerface.raumlicht.mapping3d

import de.soerface.raumlicht.calibration.sim.CameraPose3D
import de.soerface.raumlicht.calibration.sim.Layout3DShape
import de.soerface.raumlicht.calibration.sim.VirtualLayout3D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3D with several strips (a room): the reconstruction runs on the room-global LED index, so views
 * that see only some strips link through the LEDs they share with earlier views. Here three
 * strips stand in a row, 1.8 m apart; no view sees all three, the first and the last are never
 * in one view. Their relative arrangement must come out anyway.
 */
class MultiStrip3DTest {
    private class Room(val layout: VirtualLayout3D, val counts: List<Int>) {
        val breaks: List<Int> = counts.runningFold(0) { a, b -> a + b }.drop(1).dropLast(1)
        fun ranges() = StripBreaks(breaks).ranges(layout.size)
    }

    private fun room(spacingX: Double = 150.0, helixAt: Vec3 = Vec3(spacingX, 10.0, 0.0), wallAt: Vec3 = Vec3(2 * spacingX - 30, 0.0, -20.0)): Room {
        val parts = listOf(
            VirtualLayout3D.create(Layout3DShape.TREE, 100) to Vec3(0.0, 0.0, 0.0),
            VirtualLayout3D.create(Layout3DShape.HELIX, 60) to helixAt,
            VirtualLayout3D.create(Layout3DShape.WAVY_WALL, 60) to wallAt,
        )
        return Room(VirtualLayout3D.combine(parts), listOf(100, 60, 60))
    }

    /**
     * A walk as the guidance would have it: around each strip (front arc, close), and between two
     * neighbouring strips a few views from further back that show both.
     */
    private fun walkPoses(room: Room, seed: Long): List<CameraPose3D> {
        val r = java.util.Random(seed)
        val centres = room.ranges().map { rg -> rg.map { room.layout.positions[it] }.let { ps -> ps.fold(Vec3.ZERO) { a, b -> a + b } / ps.size.toDouble() } }
        val poses = ArrayList<CameraPose3D>()
        fun view(aim: Vec3, dist: Double, az: Double) {
            val a = aim + Vec3(r.nextGaussian() * 6, r.nextGaussian() * 6, r.nextGaussian() * 6)
            poses += CameraPose3D.orbit(a, dist + r.nextGaussian() * 10, az + r.nextGaussian() * 4, aim.y + 25 + r.nextGaussian() * 20, target = a, rollDegrees = r.nextGaussian() * 3)
        }
        for ((k, c) in centres.withIndex()) {
            val wall = k == centres.size - 1
            val arc = if (wall) listOf(-45.0, -25.0, -5.0, 15.0, 35.0, 50.0) else listOf(-75.0, -45.0, -15.0, 15.0, 45.0, 75.0)
            for (az in arc) view(c, 140.0, az)
            if (k + 1 < centres.size) {
                val mid = (c + centres[k + 1]) / 2.0
                for (az in listOf(-20.0, 0.0, 20.0)) view(mid, 210.0, az)
            }
        }
        return poses
    }

    private class Outcome(val map: LedMap3D, val acc: Accuracy3D, val centreErrorsPct: List<Double>, val perStripCm: List<Double>, val linked: Int, val views: Int, val maxStripsPerView: Int, val firstAndLastTogether: Boolean)

    private fun run(room: Room, breaks: Boolean, seed: Long): Outcome {
        val sim = RealisticWalkSim(room.layout, seed = seed)
        val rec = Reconstructor(room.layout.size, strips = if (breaks) StripBreaks(room.breaks) else StripBreaks.NONE)
        val ranges = room.ranges()
        var maxStrips = 0
        var firstAndLast = false
        val poses = walkPoses(room, seed)
        for (p in poses) {
            val (obs, _) = sim.observe(p)
            val strips = ranges.count { rg -> obs.detections.count { it.index in rg } >= 3 }
            maxStrips = maxOf(maxStrips, strips)
            if (obs.detections.any { it.index in ranges.first() } && obs.detections.any { it.index in ranges.last() }) firstAndLast = true
            rec.addView(obs)
        }
        val map = rec.result()
        val acc = Mapping3DTestSupport.accuracy(map, room.layout)
        // relative arrangement: distances between the strips' centres (located LEDs), against the truth
        fun centre(rg: IntRange, f: (Int) -> Vec3) = rg.filter { map.leds[it].status == LedStatus.LOCATED }.map(f).let { ps ->
            if (ps.isEmpty()) null else ps.fold(Vec3.ZERO) { a, b -> a + b } / ps.size.toDouble()
        }
        val measured = ranges.map { centre(it) { i -> map.leds[i].position * 100.0 } }
        val truth = ranges.map { centre(it) { i -> room.layout.positions[i] } }
        val errs = (0 until ranges.size).flatMap { a -> (a + 1 until ranges.size).map { b -> a to b } }.map { (a, b) ->
            val m = measured[a]
            val n = measured[b]
            if (m == null || n == null) Double.POSITIVE_INFINITY
            else kotlin.math.abs((m - n).norm - (truth[a]!! - truth[b]!!).norm) / (truth[a]!! - truth[b]!!).norm * 100
        }
        // shape of each strip on its own (aligned per strip, rigid)
        val perStrip = ranges.map { rg ->
            val use = rg.filter { map.leds[it].status == LedStatus.LOCATED }
            if (use.size < 6) Double.NaN else {
                val src = use.map { map.leds[it].position * 100.0 }
                val dst = use.map { room.layout.positions[it] }
                val (rot, tr, _) = Mapping3DTestSupport.similarity(src, dst, allowScale = false)
                src.indices.map { ((rot * src[it]) + tr - dst[it]).norm }.average()
            }
        }
        return Outcome(map, acc, errs, perStrip, map.views.size, poses.size, maxStrips, firstAndLast)
    }

    @Test
    fun threeStripsInARowAreArrangedWithoutAViewOfAll() {
        val room = room()
        println("| strip boundaries | seed | linked views | located | mean err cm | max err cm | mean err per strip cm | centre distance err A-B / A-C / B-C % | scale | strips per view (max) |")
        println("|---|---|---|---|---|---|---|---|---|---|")
        val results = listOf(false, true).flatMap { breaks ->
            (1L..3L).map { seed ->
                val o = run(room, breaks, seed)
                println(
                    "| %s | %d | %d/%d | %d/%d | %.2f | %.2f | %s | %s | %+.2f%% | %d |".format(
                        if (breaks) "yes" else "no", seed, o.linked, o.views, o.acc.located, room.layout.size,
                        o.acc.meanCm, o.acc.maxCm, o.perStripCm.joinToString(" / ") { "%.2f".format(it) }, o.centreErrorsPct.joinToString(" / ") { "%.1f".format(it) }, o.acc.scaleError * 100, o.maxStripsPerView,
                    ),
                )
                assertTrue("some view sees all three strips", o.maxStripsPerView < 3)
                assertTrue("the first and the last strip are in one view", !o.firstAndLastTogether)
                breaks to o
            }
        }
        for ((breaks, o) in results) {
            if (!breaks) continue
            assertEquals("all views linked", o.views, o.linked)
            assertTrue("located ${o.acc.located}", o.acc.located >= 0.5 * room.layout.size)
            // over the whole room the map's scale error (1–2 %) dominates; each strip on its own is precise
            assertTrue("mean ${o.acc.meanCm} cm", o.acc.meanCm < 5.0)
            assertTrue("per strip ${o.perStripCm}", o.perStripCm.all { it < 1.5 })
            assertTrue("scale ${o.acc.scaleError}", kotlin.math.abs(o.acc.scaleError) < 0.025)
            // the scale error of the whole map (about 1 %) included
            assertTrue("centre distances ${o.centreErrorsPct} %", o.centreErrorsPct.all { it < 2.5 })
            val ranges = room.ranges()
            val centres = ranges.map { rg -> rg.filter { !o.map.leds[it].estimated }.map { o.map.leds[it].position }.let { ps -> ps.fold(Vec3.ZERO) { a, b -> a + b } / ps.size.toDouble() } }
            for ((k, rg) in ranges.withIndex()) for (i in rg) {
                val p = o.map.leds[i].position
                val own = (p - centres[k]).norm
                assertTrue("LED $i (strip $k) sits nearer to another strip", centres.indices.all { it == k || (p - centres[it]).norm > own })
            }
        }
    }

    /**
     * Redo one strip after it moved: its old detections are dropped from the saved views
     * ([de.soerface.raumlicht.rooms.RoomMaps.remapViews]); the old views keep the other strips,
     * and new views of the moved strip with its neighbours in view link it in at its new place
     * (as in the first walk: views between it and each neighbour, and around it).
     */
    private fun redo(label: String, moved: String, after: Room, seeds: LongRange): List<Pair<Double, Double>> {
        val before = room()
        val segments = listOf(
            de.soerface.raumlicht.rooms.MapSegment("tree", 100),
            de.soerface.raumlicht.rooms.MapSegment("helix", 60),
            de.soerface.raumlicht.rooms.MapSegment("wall", 60),
        )
        val addressing = de.soerface.raumlicht.rooms.RoomAddressing(segments)
        val d = addressing.indexOf(moved)
        val range = addressing.range(d)
        val ranges = before.ranges()
        fun centre(rg: IntRange) = rg.map { after.layout.positions[it] }.let { ps -> ps.fold(Vec3.ZERO) { a, b -> a + b } / ps.size.toDouble() }
        val out = ArrayList<Pair<Double, Double>>()
        for (seed in seeds) {
            val sim = RealisticWalkSim(before.layout, seed = seed)
            val old = walkPoses(before, seed).map { de.soerface.raumlicht.data.SavedView3D.of(sim.observe(it).first) }
            val kept = de.soerface.raumlicht.rooms.RoomMaps.remapViews(old, segments, 220, addressing, drop = moved)!!
            assertTrue(kept.none { v -> v.detections.any { it.index in range } })
            val rec = Reconstructor(220, strips = StripBreaks(before.breaks))
            for (v in kept) rec.addView(v.toObservation())
            val simAfter = RealisticWalkSim(after.layout, seed = seed + 100)
            val r = java.util.Random(seed)
            var id = kept.maxOf { it.id } + 1
            fun view(aim0: Vec3, dist: Double, az: Double): ViewObservation {
                val aim = aim0 + Vec3(r.nextGaussian() * 6, r.nextGaussian() * 6, r.nextGaussian() * 6)
                val pose = de.soerface.raumlicht.calibration.sim.CameraPose3D.orbit(aim, dist + r.nextGaussian() * 10, az + r.nextGaussian() * 4, aim.y + 25 + r.nextGaussian() * 20, target = aim)
                val o = simAfter.observe(pose).first
                return ViewObservation(id++, o.intrinsics, o.detections, o.gravityCam, o.orientation)
            }
            val c = centre(range)
            val fresh = ArrayList<ViewObservation>()
            if (d > 0) fresh += listOf(-20.0, 0.0, 20.0).map { view((centre(ranges[d - 1]) + c) / 2.0, 210.0, it) }
            fresh += (if (moved == "wall") listOf(-45.0, -25.0, -5.0, 15.0, 35.0, 50.0) else listOf(-75.0, -45.0, -15.0, 15.0, 45.0, 75.0)).map { view(c, 140.0, it) }
            if (d < 2) fresh += listOf(-20.0, 0.0, 20.0).map { view((c + centre(ranges[d + 1])) / 2.0, 210.0, it) }
            for (o in fresh) rec.addView(o)
            val map = rec.result()
            // the strip in the frame of the other strips (aligned on them only)
            val others = (0 until 220).filter { it !in range && map.leds[it].status == LedStatus.LOCATED }
            val (rot, tr, _) = Mapping3DTestSupport.similarity(others.map { map.leds[it].position * 100.0 }, others.map { after.layout.positions[it] }, allowScale = false)
            fun err(ids: List<Int>) = ids.map { ((rot * (map.leds[it].position * 100.0)) + tr - after.layout.positions[it]).norm }.average()
            val located = range.filter { map.leds[it].status == LedStatus.LOCATED }
            println("| %s | %d | %d | %d | %d/%d | %d/%d | %.2f | %.2f |".format(label, seed, kept.size, fresh.size, map.views.size, kept.size + fresh.size, located.size, range.count(), err(located), err(others)))
            out += err(located) to err(others)
            // for comparison: a complete new walk of the room as it is now, measured the same way
            val full = run(after, true, seed).map
            val fo = (0 until 220).filter { it !in range && full.leds[it].status == LedStatus.LOCATED }
            val (fr, ft, _) = Mapping3DTestSupport.similarity(fo.map { full.leds[it].position * 100.0 }, fo.map { after.layout.positions[it] }, allowScale = false)
            val fullErr = range.filter { full.leds[it].status == LedStatus.LOCATED }.map { ((fr * (full.leds[it].position * 100.0)) + ft - after.layout.positions[it]).norm }.average()
            val vsOld = located.map { ((rot * (map.leds[it].position * 100.0)) + tr - before.layout.positions[it]).norm }.average()
            println("|   | (complete new walk: strip err %.2f cm; redo strip vs its old place: %.1f cm) | | | | | | |".format(fullErr, vsOld))
            assertTrue("$label: located ${located.size}", located.size >= range.count() / 2)
            assertTrue("$label: nearer to the old place ($vsOld) than to the new (${err(located)})", err(located) < vsOld)
        }
        return out
    }

    @Test
    fun redoOneStripAfterItMoved() {
        println("| moved | seed | old views | new views | linked | strip located | strip err cm | others err cm |")
        println("|---|---|---|---|---|---|---|---|")
        // the wall at the end of the row: the others stay linked by the old views
        val wall = redo("wall, 40 cm", "wall", room(wallAt = Vec3(2 * 150.0 - 30 + 30, 0.0, -20.0 + 25)), 1L..3L)
        for ((strip, others) in wall) {
            // the end strip hangs on the small helix (also in a complete walk: 4–11 cm here)
            assertTrue("strip error $strip", strip < 26.0)
            assertTrue("others error $others", others < 3.0)
        }
        // the helix in the middle was the only link between the tree and the wall: the old
        // views of those two are joined again only through the new views (less exact)
        val helix = redo("helix (the only link), 40 cm", "helix", room(helixAt = Vec3(150.0 + 25, 10.0, 30.0)), 1L..3L)
        for ((strip, _) in helix) assertTrue("strip error $strip", strip < 26.0)

    }
}
