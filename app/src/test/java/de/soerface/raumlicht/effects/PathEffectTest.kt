package de.soerface.raumlicht.effects

import de.soerface.raumlicht.rooms.LightPath
import de.soerface.raumlicht.rooms.LightPaths
import de.soerface.raumlicht.rooms.MapSegment
import de.soerface.raumlicht.rooms.PathPoint
import de.soerface.raumlicht.rooms.RoomAddressing
import de.soerface.raumlicht.rooms.SavedPaths
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

class PathEffectTest {
    private fun line(vararg xy: Float) = PathCurve.build(xy, 2, closed = false)!!

    @Test
    fun aCurveThroughTwoPointsIsTheStraightLine() {
        val c = line(0f, 0f, 3f, 4f)
        assertEquals(5f, c.length, 1e-4f)
        val p = FloatArray(2)
        c.pointAt(2.5f, p)
        assertEquals(1.5f, p[0], 1e-4f)
        assertEquals(2f, p[1], 1e-4f)
        assertEquals(0f, c.knotArc(0), 0f)
        assertEquals(5f, c.knotArc(1), 1e-4f)
    }

    @Test
    fun theCurvePassesThroughItsPoints() {
        val pts = floatArrayOf(0f, 0f, 1f, 0.2f, 1.3f, 1f, 0.2f, 1.5f, 0f, 0.8f)
        for (closed in listOf(false, true)) {
            val c = PathCurve.build(pts, 2, closed)!!
            for (k in 0 until c.pointCount) {
                val p = FloatArray(2)
                c.pointAt(c.knotArc(k), p)
                assertEquals(pts[2 * k], p[0], 1e-5f)
                assertEquals(pts[2 * k + 1], p[1], 1e-5f)
            }
            if (closed) {
                val p = FloatArray(2)
                c.pointAt(c.length, p)
                assertEquals(pts[0], p[0], 1e-5f)
                assertEquals(pts[1], p[1], 1e-5f)
            }
        }
    }

    @Test
    fun arcLengthOfACircle() {
        // 12 points on a circle of radius 1, closed: the length is close to 2π
        val n = 12
        val pts = FloatArray(2 * n) { if (it % 2 == 0) cos(it / 2 * 2 * PI / n).toFloat() else sin(it / 2 * 2 * PI / n).toFloat() }
        val c = PathCurve.build(pts, 2, true)!!
        assertEquals(2 * PI, c.length.toDouble(), 0.01)
        // centripetal Catmull-Rom stays near the circle
        val p = FloatArray(2)
        for (k in 0..100) {
            c.pointAt(c.length * k / 100, p)
            assertEquals(1.0, kotlin.math.hypot(p[0], p[1]).toDouble(), 0.01)
        }
    }

    @Test
    fun timeToTraverseMatchesTheSpeedProfile() {
        // constant speed
        val c = line(0f, 0f, 2f, 0f)
        assertEquals(4.0, PathTiming(c, floatArrayOf(0.5f, 0.5f)).total, 1e-4)
        // speed linear in arc length from 0.2 to 1: t = L ln(v1/v0) / (v1 - v0)
        val t = PathTiming(c, floatArrayOf(0.2f, 1f))
        assertEquals(2.0 * ln(5.0) / 0.8, t.total, 1e-4)
        // and the position over time: s(τ) = v0 (e^{kτ} - 1) / k with k = (v1 - v0) / L
        val k = 0.8 / 2.0
        for (tau in listOf(0.5, 1.0, 2.0, 3.5)) {
            val expected = 0.2 * (kotlin.math.exp(k * tau) - 1) / k
            assertEquals(expected, t.arcAt(tau).toDouble(), 1e-3)
            assertEquals(tau, t.timeAt(t.arcAt(tau)), 1e-3)
        }
        assertEquals(0.6f, t.speedAt(1f), 1e-4f)
        // three points with a slow-down in the middle: the sum of the two stretches
        val c3 = line(0f, 0f, 1f, 0f, 3f, 0f)
        val t3 = PathTiming(c3, floatArrayOf(1f, 0.25f, 1f))
        val l1 = c3.knotArc(1).toDouble()
        val l2 = c3.length - l1
        val expected = l1 * ln(0.25) / (0.25 - 1) + l2 * ln(4.0) / (1 - 0.25)
        assertEquals(expected, t3.total, 1e-3)
        // the light is slowest at the middle point
        assertEquals(0.25f, t3.speedAt(c3.knotArc(1)), 1e-3f)
    }

    @Test
    fun timingWithManySegmentsIsMonotonic() {
        val pts = floatArrayOf(0f, 0f, 1f, 1f, 2f, 0f, 3f, 1f)
        val c = PathCurve.build(pts, 2, false)!!
        val t = PathTiming(c, floatArrayOf(0.3f, 2f, 0.1f, 1f))
        var last = -1f
        var tau = 0.0
        while (tau <= t.total) {
            val s = t.arcAt(tau)
            assertTrue(s >= last)
            last = s
            tau += t.total / 500
        }
        assertEquals(c.length, t.arcAt(t.total + 1), 0f)
    }

    @Test
    fun colourAtTheKeyframesAndInOkLabBetween() {
        // keyframe colours are exact at their points
        for (c in listOf(0xFF0000, 0x00FF00, 0x0000FF, 0xFFB547, 0x123456, 0xFFFFFF, 0)) {
            val lab = FloatArray(3)
            OkLab.fromRgb(c, lab)
            assertEquals(c, OkLab.toRgb(lab[0], lab[1], lab[2]))
        }
        val g = Scenes3DLine.space(40)
        val spec = PathSpec(intArrayOf(0, 20, 39), FloatArray(3), FloatArray(3), intArrayOf(0xFF0000, 0x00FF00, 0x0000FF), floatArrayOf(0.5f, 0.5f, 0.5f), false)
        val tr = PathTrack.build(spec, g)!!
        assertEquals(0xFF0000, tr.ledColor[0])
        assertEquals(0x00FF00, tr.ledColor[20])
        assertEquals(0x0000FF, tr.ledColor[39])
        // halfway red to green in OKLab: a yellowish colour, brighter than the sRGB mix 0x808000
        val mid = tr.ledColor[10]
        val r = (mid shr 16) and 0xFF
        val gr = (mid shr 8) and 0xFF
        val b = mid and 0xFF
        assertTrue("mid $r $gr $b", r > 0x90 && gr > 0x90 && b < 0x40)
        val m = OkLab.mix(0xFF0000, 0x00FF00, 0.5f)
        for (sh in listOf(16, 8, 0)) assertEquals(((m shr sh) and 0xFF).toFloat(), ((mid shr sh) and 0xFF).toFloat(), 2f)
    }

    @Test
    fun perLedProjection() {
        // a straight path along the first half of a line of LEDs, and LEDs beside it
        val n = 30
        val xs = FloatArray(n + 1) { if (it < n) it.toFloat() else 5f }
        val ys = FloatArray(n + 1) { if (it < n) 0f else 2f }
        val space = EffectSpace(xs, ys)
        val spec = PathSpec(intArrayOf(0, 10), FloatArray(2), FloatArray(2), intArrayOf(0xFFFFFF, 0xFFFFFF), floatArrayOf(1f, 1f), false)
        val tr = PathTrack.build(spec, space)!!
        assertTrue(!tr.in3D)
        val unit = space.u[1] - space.u[0]
        for (i in 0..10) {
            assertEquals(i * unit, tr.ledArc[i], 1e-4f)
            assertEquals(0f, tr.ledDist[i], 1e-4f)
        }
        // beyond the end: the end of the path, at the distance to it
        assertEquals(10 * unit, tr.ledArc[20], 1e-4f)
        assertEquals(10 * unit, tr.ledDist[20], 1e-4f)
        // the LED 2 units beside LED 5
        assertEquals(5 * unit, tr.ledArc[n], 1e-4f)
        assertEquals(2 * unit, tr.ledDist[n], 1e-4f)
    }

    @Test
    fun theHeadIsWhereTheTimingSaysAndTheTailBehindIt() {
        val s = Scenes3DLine.space(60)
        val spec = PathSpec(intArrayOf(0, 59), FloatArray(2), FloatArray(2), intArrayOf(0xFFFFFF, 0xFFFFFF), floatArrayOf(0.5f, 0.5f), false)
        val effect = PathEffect().also { it.spec = spec }
        val p = EffectKind.PATH.defaults.copy(size = 0.1f, tail = 0.2f, width = 0.5f)
        val out = IntArray(s.size)
        effect.render(0.0, s, p, out)
        // 60 LEDs at 30/m: 1.97 m at 0.5 m/s; after 2 s the head is at 1 m = LED 30
        effect.render(2.0, s, p, out)
        val brightest = out.indices.maxBy { (out[it] shr 16) and 0xFF }
        assertEquals(30, brightest)
        // the tail is behind (lower indices), nothing far ahead
        assertTrue(((out[27] shr 16) and 0xFF) > 0)
        assertEquals(0, out[36])
        // in 3D the LEDs light the same (the line is straight in both)
        assertTrue(s.is3D)
    }

    @Test
    fun pingPongComesBackAndOnceEnds() {
        val s = Scenes3DLine.space(31)
        val spec = PathSpec(intArrayOf(0, 30), FloatArray(2), FloatArray(2), intArrayOf(0xFFFFFF, 0xFFFFFF), floatArrayOf(1f, 1f), false)
        val effect = PathEffect().also { it.spec = spec }
        val out = IntArray(s.size)
        val total = effect.track(s)!!.timing.total
        assertEquals(1.0, total, 0.01)
        val pp = EffectKind.PATH.defaults.copy(pathMode = PathMode.PING_PONG, size = 0.05f, tail = 0f)
        effect.render(0.0, s, pp, out)
        effect.render(total * 1.5, s, pp, out)
        assertEquals(15, out.indices.maxBy { out[it] and 0xFF })
        val once = EffectKind.PATH.defaults.copy(pathMode = PathMode.ONCE)
        effect.render(total * 5, s, once, out)
        assertTrue(out.all { it == 0 })
        // a tap runs it again
        effect.tap(0f, 0f, total * 5)
        effect.render(total * 5.5, s, once, out)
        assertTrue(out.any { it != 0 })
    }

    @Test
    fun ledsFarFromThePathStayDark() {
        val g = Scenes3D.room()
        val s = Scenes3D.space(g)
        // a path on the tree only
        val leds = (10..100 step 8).toList().toIntArray()
        val spec = PathSpec(leds, FloatArray(leds.size), FloatArray(leds.size), IntArray(leds.size) { 0xFF0000 }, FloatArray(leds.size) { 0.4f }, false)
        val effect = PathEffect().also { it.spec = spec }
        val out = IntArray(s.size)
        var lit = BooleanArray(s.size)
        var t = 0.0
        while (t < 12) {
            effect.render(t, s, EffectKind.PATH.defaults, out)
            for (i in out.indices) if (out[i] != 0) lit[i] = true
            t += 0.05
        }
        assertTrue(effect.track(s)!!.in3D)
        // the shelf (250..349) is far away
        assertTrue((250 until 350).none { lit[it] })
        val count = (10..98).count { lit[it] }
        assertTrue("$count", count > 80)
    }

    @Test
    fun persistenceRoundTripAndReorder() {
        val a = RoomAddressing(listOf(MapSegment("a", 10), MapSegment("b", 20)))
        val p1 = LightPaths.snapTo(a, 3, 0xFF0000, 0.5f)!!
        val p2 = LightPaths.snapTo(a, 15, 0x00FF00, 1.5f)!!
        assertEquals(PathPoint("a", 3, color = 0xFF0000, speed = 0.5f), p1)
        assertEquals("b", p2.deviceId)
        assertEquals(5, p2.led)
        val free = PathPoint(u = 0.3f, v = 0.7f, color = 0x0000FF, speed = 2f)
        val inSpace = PathPoint(free3D = true, x = 0.4f, y = 1.2f, z = -2.5f, color = 0x00FFFF, speed = 3f, width = 0.25f)
        val saved = SavedPaths(listOf(LightPath("x", "Path 1", listOf(p1, p2, free), closed = true), LightPath("y", "Other", listOf(p1, inSpace))), selected = "x")
        val back = LightPaths.decode(LightPaths.encode(saved))
        assertEquals(saved, back)
        // in the same room: LEDs 3 and 15
        val r = LightPaths.resolve(back.current!!, a)
        assertArrayEquals(intArrayOf(3, 15, -1), r.spec.leds)
        assertArrayEquals(intArrayOf(0, 1, 2), r.stored)
        assertTrue(r.spec.closed)
        assertEquals(0.3f, r.spec.us[2], 0f)
        // the devices swapped: the points follow their LEDs
        val swapped = RoomAddressing(listOf(MapSegment("b", 20), MapSegment("a", 10)))
        assertArrayEquals(intArrayOf(23, 5, -1), LightPaths.resolve(back.current!!, swapped).spec.leds)
        // only device b (single-strip view): a's point is left out
        val solo = RoomAddressing(listOf(MapSegment("b", 20)))
        val rs = LightPaths.resolve(back.current!!, solo)
        assertArrayEquals(intArrayOf(5, -1), rs.spec.leds)
        assertArrayEquals(intArrayOf(1, 2), rs.stored)
        // a free point in space keeps its room-frame position, speed and width
        val other = LightPaths.resolve(back.paths[1], swapped).spec
        assertArrayEquals(intArrayOf(23, PathSpec.FREE_3D), other.leds)
        assertEquals(-2.5f, other.zs[1], 0f)
        assertEquals(1.2f, other.ys[1], 0f)
        assertEquals(0.25f, other.widths[1], 0f)
        assertEquals(PathPoint.DEFAULT_WIDTH, other.widths[0], 0f)
        // unknown fields are ignored, missing ones default
        val old = LightPaths.decode("""{"paths":[{"id":"z","name":"P","points":[{"deviceId":"a","led":1,"extra":true}]}]}""")
        assertEquals(0.5f, old.paths[0].points[0].speed)
        assertNull(old.selected)
        assertEquals("z", old.current!!.id)
    }

    @Test
    fun demoRoomsHaveAnExamplePath() {
        for (r in de.soerface.raumlicht.data.DemoRooms.all) {
            val saved = de.soerface.raumlicht.rooms.DemoPaths.forRoom(r)!!
            val path = saved.current!!
            val res = LightPaths.resolve(path, RoomAddressing.of(r.devices))
            assertEquals("${r.id}: every point resolves", path.points.size, res.spec.size)
            assertEquals("${r.id}: one free point, off to the side", 1, path.points.count { !it.snapped })
            assertTrue(path.points.filter { !it.snapped }.all { it.speed >= 2f })
            assertTrue(res.spec.size >= 4)
            assertTrue(res.spec.colors.toSet().size >= 3)
            assertTrue("slows down somewhere", res.spec.speeds.min() < res.spec.speeds.max() / 2)
        }
        // the 3D room's path climbs the tree and ends on the shelf
        val room = de.soerface.raumlicht.data.DemoRooms.three
        val res = LightPaths.resolve(de.soerface.raumlicht.rooms.DemoPaths.forRoom(room)!!.current!!, RoomAddressing.of(room.devices))
        val g = Scenes3D.room()
        val treeLeds = res.spec.leds.filter { it in 0 until 150 }
        for (k in 1 until treeLeds.size) assertTrue(g.ys[treeLeds[k]] > g.ys[treeLeds[k - 1]])
        assertTrue(res.spec.leds.last() >= 250)
    }

    @Test
    fun widthIsInterpolatedAlongThePath() {
        val s = Scenes3DLine.space(40)
        val spec = PathSpec(intArrayOf(0, 39), FloatArray(2), FloatArray(2), intArrayOf(0xFFFFFF, 0xFFFFFF), floatArrayOf(1f, 1f), false, widths = floatArrayOf(0.04f, 0.2f))
        val tr = PathTrack.build(spec, s)!!
        val mpu = tr.metresPerUnit
        assertEquals(0.04f, tr.ledWidth[0] * mpu, 1e-4f)
        assertEquals(0.2f, tr.ledWidth[39] * mpu, 1e-4f)
        assertEquals(0.04f + 0.16f * 20f / 39f, tr.ledWidth[20] * mpu, 2e-3f)
        assertEquals(tr.widthAt(tr.ledArc[10]), tr.ledWidth[10], 0f)
    }

    @Test
    fun aFreePointInSpaceIsPartOfThe3DCurve() {
        // a line of LEDs along x at y = 1 m, and a path from its start out to a point 1 m in front
        // of the middle and back to its end: the light leaves the strip and comes back
        val n = 61
        val g = de.soerface.raumlicht.map.MapGeometry3D(FloatArray(n) { it / 30f }, FloatArray(n) { 1f }, FloatArray(n), spacingM = 1f / 30f)
        val s = Scenes3D.space(g)
        val spec = PathSpec(
            intArrayOf(0, PathSpec.FREE_3D, 60), FloatArray(3), FloatArray(3), intArrayOf(0xFF0000, 0x00FF00, 0x0000FF), floatArrayOf(0.5f, 3f, 0.5f), false,
            xs = floatArrayOf(0f, 1f, 0f), ys = floatArrayOf(0f, 1f, 0f), zs = floatArrayOf(0f, 1f, 0f),
        )
        val effect = PathEffect().also { it.spec = spec }
        val tr = effect.track(s)!!
        assertTrue(tr.in3D)
        // the curve passes through the free point (room frame = world here: front 0)
        val p = FloatArray(3)
        tr.curve.pointAt(tr.curve.knotArc(1), p)
        val e = FloatArray(3)
        s.toEffect3(1f, 1f, 1f, e)
        assertArrayEquals(e, p, 1e-5f)
        // the curve is about 2 x hypot(1, 1) m long; while the head is out there the strip is dark
        assertTrue(tr.curve.length * tr.metresPerUnit > 2.5f)
        val out = IntArray(n)
        effect.render(0.0, s, EffectKind.PATH.defaults.copy(tail = 0f), out)
        val atFree = tr.timing.timeAt(tr.curve.knotArc(1))
        effect.render(atFree, s, EffectKind.PATH.defaults.copy(tail = 0f), out)
        assertTrue("dark while the light is 1 m away", out.all { it == 0 })
        // and lit again near the end
        effect.render(tr.timing.total * 0.98, s, EffectKind.PATH.defaults.copy(tail = 0f), out)
        assertTrue(out.any { it != 0 })
        // a free 2D point makes it a 2D path, where points in space have no place
        val mixed = PathSpec(intArrayOf(0, PathSpec.FREE_3D, PathSpec.FREE_2D, 60), FloatArray(4) { 0.5f }, FloatArray(4) { 0.5f }, IntArray(4), FloatArray(4) { 1f }, false)
        val t2 = PathTrack.build(mixed, s)!!
        assertTrue(!t2.in3D)
        assertEquals(3, t2.curve.pointCount)
        // without a 3D map, points in space are left out
        val flat = PathTrack.build(spec, EffectSpace.of(g.frontProjection()))
        assertEquals(2, flat!!.curve.pointCount)
    }

    @Test
    fun unprojectIsTheInverseOfProject() {
        val g = Scenes3D.room()
        val random = kotlin.random.Random(5)
        val w = FloatArray(3)
        repeat(30) {
            val cam = de.soerface.raumlicht.map.OrbitCamera.front(g, 900f, 700f).copy(yaw = random.nextDouble(-3.0, 3.0), pitch = random.nextDouble(-1.2, 1.2), zoom = 1.7f)
            val x = random.nextFloat() * 2 - 1
            val y = random.nextFloat() * 2
            val z = random.nextFloat() * 2 - 1
            assertTrue(cam.project(x, y, z))
            cam.unproject(cam.sx, cam.sy2, cam.depth, w)
            assertArrayEquals(floatArrayOf(x, y, z), w, 1e-4f)
            // nudging towards the viewer raises the depth by as much
            val d = cam.depth
            val t = FloatArray(3)
            cam.towardsViewer(t)
            cam.project(x + t[0] * 0.1f, y + t[1] * 0.1f, z + t[2] * 0.1f)
            assertEquals(d + 0.1f, cam.depth, 1e-4f)
        }
    }

    @Test
    fun withoutAPathItIsDark() {
        val s = Scenes3DLine.space(10)
        val out = IntArray(10) { 1 }
        PathEffect().render(1.0, s, EffectKind.PATH.defaults, out)
        assertTrue(out.all { it == 0 })
        val one = PathEffect().also { it.spec = PathSpec(intArrayOf(3), FloatArray(1), FloatArray(1), IntArray(1), FloatArray(1) { 1f }, false) }
        one.render(1.0, s, EffectKind.PATH.defaults, out)
        assertTrue(out.all { it == 0 })
    }
}

/** A straight line of LEDs at 30 per metre, as a 3D space. */
object Scenes3DLine {
    fun space(n: Int): EffectSpace = Scenes3D.space(Scenes3D.line(n, 0f, 1f, 0f, (n - 1) / 30f, 1f, 0f).let {
        de.soerface.raumlicht.map.MapGeometry3D(it.xs, it.ys, it.zs, spacingM = 1f / 30f)
    })
}
