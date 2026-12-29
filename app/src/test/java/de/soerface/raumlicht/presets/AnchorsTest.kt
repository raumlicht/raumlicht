package de.soerface.raumlicht.presets

import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.withMapAngle
import de.soerface.raumlicht.effects.EffectSpace
import de.soerface.raumlicht.effects.Scenes3D
import de.soerface.raumlicht.map.MapGeometry
import de.soerface.raumlicht.map.MapGeometry3D
import de.soerface.raumlicht.rooms.Anchors
import de.soerface.raumlicht.rooms.LightPath
import de.soerface.raumlicht.rooms.LightPaths
import de.soerface.raumlicht.rooms.MapSegment
import de.soerface.raumlicht.rooms.PathPoint
import de.soerface.raumlicht.rooms.Presets
import de.soerface.raumlicht.rooms.RoomAddressing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Positions stored in presets and paths survive a recalibration: same strips, new map (noise, a
 * turned and shifted frame, another scale) → the same physical place; a moved strip carries the
 * points near it along.
 */
class AnchorsTest {
    private val addressing = RoomAddressing(listOf(MapSegment("tree", 150), MapSegment("helix", 100), MapSegment("shelf", 100)))

    /** The demo room's LEDs in metres (world frame of the "first calibration"). */
    private val room: MapGeometry3D = Scenes3D.room()

    /**
     * A new calibration of the same room: world turned by [yaw] about the vertical and shifted,
     * [noise] metres of noise per LED, LEDs [moved] shifted by [move] (metres, world). The front
     * is carried over (turned along), as the app does.
     */
    private fun recalibrated(yaw: Double, shift: FloatArray, noise: Float, moved: IntRange = IntRange.EMPTY, move: FloatArray = FloatArray(3), seed: Int = 7): MapGeometry3D {
        val r = Random(seed)
        val c = cos(yaw).toFloat()
        val s = sin(yaw).toFloat()
        val n = room.size
        val xs = FloatArray(n); val ys = FloatArray(n); val zs = FloatArray(n)
        for (i in 0 until n) {
            var x = room.xs[i] + r.nextFloat() * 2 * noise - noise
            val y = room.ys[i] + r.nextFloat() * 2 * noise - noise
            var z = room.zs[i] + r.nextFloat() * 2 * noise - noise
            if (i in moved) { x += move[0]; z += move[2] }
            xs[i] = c * x + s * z + shift[0]
            ys[i] = y + (if (i in moved) move[1] else 0f) + shift[1]
            zs[i] = -s * x + c * z + shift[2]
        }
        return MapGeometry3D(xs, ys, zs, spacingM = room.spacingM, frontYaw = room.frontYaw + yaw)
    }

    /** A normalized 3D position of [space] (of [g]) in the room frame, metres; the room frames of both calibrations agree up to a shift. */
    private fun metres(space: EffectSpace, p: FloatArray): FloatArray = FloatArray(3).also { space.toRoom3(p[0], p[1], p[2], it) }

    /** The shift between the room frames of [a] and [b] (mean of the LED differences, unmoved LEDs). */
    private fun frameShift(a: MapGeometry3D, b: MapGeometry3D, skip: IntRange = IntRange.EMPTY): FloatArray {
        val d = FloatArray(3)
        var k = 0
        for (i in 0 until a.size) {
            if (i in skip) continue
            d[0] += b.roomX[i] - a.roomX[i]; d[1] += b.roomY[i] - a.roomY[i]; d[2] += b.roomZ[i] - a.roomZ[i]; k++
        }
        for (j in 0..2) d[j] /= k
        return d
    }

    private fun dist(a: FloatArray, b: FloatArray) = sqrt((0 until a.size).sumOf { ((a[it] - b[it]) * (a[it] - b[it])).toDouble() }).toFloat()

    @Test
    fun originsComeBackAfterRecalibrationIn3D() {
        val old = Scenes3D.space(room)
        val f0 = Presets.frame3D(old, addressing)!!
        // the room centre, near the tree's top, 25 cm off the helix, between the strips
        val points = listOf(
            floatArrayOf(0.5f, 0.5f, 0.5f),
            floatArrayOf(old.x[140], old.y[140] + 0.05f, old.z[140]),
            floatArrayOf(old.x[200] + 0.25f / old.metresPerUnit, old.y[200], old.z[200]),
            floatArrayOf(0.3f, 0.2f, 0.7f),
        )
        for ((yaw, noise) in listOf(0.0 to 0.01f, 0.6 to 0.01f, -1.2 to 0.02f)) {
            val g = recalibrated(yaw, floatArrayOf(0.4f, -0.2f, 1.1f), noise)
            val new = Scenes3D.space(g)
            val f1 = Presets.frame3D(new, addressing)!!
            val shift = frameShift(room, g)
            for (p in points) {
                val a = Anchors.create(f0, p)!!
                val fit = Anchors.resolve(a, f1)!!
                val before = metres(old, p).let { m -> FloatArray(3) { m[it] + shift[it] } }
                val after = metres(new, fit.point)
                val err = dist(before, after)
                assertTrue("yaw $yaw noise $noise point ${p.toList()}: off by ${"%.3f".format(err)} m", err < 0.04f)
            }
        }
    }

    @Test
    fun aMovedStripCarriesItsPointsAlong() {
        val old = Scenes3D.space(room)
        val f0 = Presets.frame3D(old, addressing)!!
        val shelf = 250 until 350
        val nearShelf = floatArrayOf(old.x[300], old.y[300] + 0.05f / old.metresPerUnit, old.z[300])
        val nearTree = floatArrayOf(old.x[100] + 0.05f / old.metresPerUnit, old.y[100], old.z[100])
        val move = floatArrayOf(0.5f, 0.1f, 0f)
        val g = recalibrated(0.0, floatArrayOf(0f, 0f, 0f), 0.005f, shelf, move)
        val new = Scenes3D.space(g)
        val f1 = Presets.frame3D(new, addressing)!!
        val shift = frameShift(room, g, shelf)
        val shelfBefore = metres(old, nearShelf)
        val shelfAfter = metres(new, Anchors.resolve(Anchors.create(f0, nearShelf)!!, f1)!!.point)
        val moved = FloatArray(3) { shelfAfter[it] - shelfBefore[it] - shift[it] }
        assertEquals(0.5f, moved[0], 0.04f)
        assertEquals(0.1f, moved[1], 0.04f)
        assertEquals(0f, moved[2], 0.04f)
        val treeBefore = metres(old, nearTree)
        val treeAfter = metres(new, Anchors.resolve(Anchors.create(f0, nearTree)!!, f1)!!.point)
        assertTrue(dist(FloatArray(3) { treeBefore[it] + shift[it] }, treeAfter) < 0.04f)
    }

    @Test
    fun originsComeBackOnATurnedAndScaled2DMap() {
        // the front view of the room as a 2D map (px), then photographed again: turned, scaled, shifted, noisy
        val front = room.frontProjection()
        val old = EffectSpace.of(front)
        val f0 = Presets.frame2D(old, addressing)!!
        val r = Random(3)
        val angle = Math.toRadians(20.0)
        val c = cos(angle).toFloat(); val s = sin(angle).toFloat()
        val k = 1.3f
        val xs = FloatArray(front.xs.size) { k * (c * front.xs[it] - s * front.ys[it]) + 40f + r.nextFloat() - 0.5f }
        val ys = FloatArray(front.xs.size) { k * (s * front.xs[it] + c * front.ys[it]) - 15f + r.nextFloat() - 0.5f }
        val new = EffectSpace.of(MapGeometry(xs, ys, 1000f, 1000f))
        val f1 = Presets.frame2D(new, addressing)!!
        for (p in listOf(floatArrayOf(0.5f, 0.5f), floatArrayOf(old.u[40] + 0.03f, old.v[40]), floatArrayOf(0.2f, 0.8f))) {
            val fit = Anchors.resolve(Anchors.create(f0, p)!!, f1)!!
            // where the point is in the first map (px), and where it should be in the new one
            val mx = old.toMapX(p[0]); val my = old.toMapY(p[1])
            val ex = k * (c * mx - s * my) + 40f
            val ey = k * (s * mx + c * my) - 15f
            val err = hypot(new.toMapX(fit.point[0]) - ex, new.toMapY(fit.point[1]) - ey)
            // the map spans ~120 px per metre here: within a few px
            assertTrue("point ${p.toList()} off by $err px", err < 4f)
            // the fit's turn is the camera's (y down: +20° in (u, v))
            assertEquals(20.0, Math.toDegrees(fit.angle.toDouble()), 1.5)
        }

        // a preset's direction turns along: 0° (to the right) on the old map is now -20° on screen
        val preset = Presets.capture("p", "Sweep", EffectKind.SWEEP, EffectKind.SWEEP.defaults.copy(angle = 0f), old, addressing)
        val resolved = Presets.resolve(preset, new, addressing)
        assertEquals(340f, resolved.angle, 1.5f)
        // one set on the 2D map turns, too; the 3D view's flat direction beside it stays
        val params = EffectKind.SWEEP.defaults.copy(angle = 0f).withMapAngle(90f)
        val both = Presets.resolve(Presets.capture("b", "Sweep", EffectKind.SWEEP, params, old, addressing), new, addressing)
        assertEquals(70f, both.mapAngle!!, 1.5f)
        assertEquals(0f, both.angle, 0f)
    }

    @Test
    fun presetsResolveTheirOriginsAndPathPointsFollow() {
        val old = Scenes3D.space(room)
        val params = EffectKind.RIPPLE.defaults.copy(origin3X = old.x[120], origin3Y = old.y[120], origin3Z = old.z[120], originX = old.u[120], originY = old.v[120])
        val preset = Presets.capture("r", "Ripple", EffectKind.RIPPLE, params, old, addressing)
        assertNotNull(preset.origin3D)
        assertNotNull(preset.origin2D)
        // same map: the same values
        val same = Presets.resolve(preset, old, addressing)
        assertEquals(params.origin3X, same.origin3X, 1e-4f)
        assertEquals(params.originY, same.originY, 1e-4f)
        // a new calibration: the origin is at LED 120 again
        val g = recalibrated(0.9, floatArrayOf(1f, 0f, -2f), 0.008f)
        val new = Scenes3D.space(g)
        val moved = Presets.resolve(preset, new, addressing)
        val err = sqrt((moved.origin3X - new.x[120]).let { it * it } + (moved.origin3Y - new.y[120]).let { it * it } + (moved.origin3Z - new.z[120]).let { it * it }) * new.metresPerUnit
        assertTrue("off by $err m", err < 0.03f)
        // without the anchors' devices: the stored values
        val other = RoomAddressing(listOf(MapSegment("x", 350)))
        assertEquals(params.origin3X, Presets.resolve(preset, new, other).origin3X)

        // a free path point 30 cm in front of the tree's LED 75
        val m = FloatArray(3)
        old.toRoom3(old.x[75], old.y[75], old.z[75], m)
        val free = LightPaths.anchored(PathPoint(free3D = true, x = m[0], y = m[1], z = m[2] + 0.3f), old, addressing)
        assertNotNull(free.anchor)
        val path = LightPath("p", "P", listOf(PathPoint(deviceId = "tree", led = 10), free))
        val spec = LightPaths.resolve(path, addressing, new).spec
        val want = FloatArray(3).also { new.toRoom3(new.x[75], new.y[75], new.z[75], it) }
        // 30 cm in front of LED 75 in the new room frame (same front)
        val e = sqrt((spec.xs[1] - want[0]).let { it * it } + (spec.ys[1] - want[1]).let { it * it } + (spec.zs[1] - want[2] - 0.3f).let { it * it })
        assertTrue("free point off by $e m", e < 0.04f)
    }

    @Test
    fun anExactSimilarityIsUndoneIn3D() {
        val r = Random(11)
        val n = 60
        val xs = FloatArray(n) { r.nextFloat() }
        val ys = FloatArray(n) { r.nextFloat() }
        val zs = FloatArray(n) { r.nextFloat() }
        val a = RoomAddressing(listOf(MapSegment("d", n)))
        val f0 = de.soerface.raumlicht.rooms.AnchorFrame(xs, ys, zs, a)
        // turn about an oblique axis, scale 0.7, shift
        val axis = floatArrayOf(0.3f, 0.8f, -0.5f).let { v -> val l = sqrt(v.sumOf { (it * it).toDouble() }).toFloat(); FloatArray(3) { v[it] / l } }
        val th = 0.9
        val c = cos(th).toFloat(); val s = sin(th).toFloat()
        fun rot(p: FloatArray): FloatArray {
            val (x, y, z) = axis.toList()
            val d = x * p[0] + y * p[1] + z * p[2]
            val cr = floatArrayOf(y * p[2] - z * p[1], z * p[0] - x * p[2], x * p[1] - y * p[0])
            return FloatArray(3) { p[it] * c + cr[it] * s + axis[it] * d * (1 - c) }
        }
        val moved = (0 until n).map { i -> rot(floatArrayOf(xs[i], ys[i], zs[i])).let { q -> FloatArray(3) { 0.7f * q[it] + 0.2f * it } } }
        val f1 = de.soerface.raumlicht.rooms.AnchorFrame(FloatArray(n) { moved[it][0] }, FloatArray(n) { moved[it][1] }, FloatArray(n) { moved[it][2] }, a)
        val p = floatArrayOf(0.4f, 0.55f, 0.6f)
        val want = rot(p).let { q -> FloatArray(3) { 0.7f * q[it] + 0.2f * it } }
        val fit = Anchors.resolve(Anchors.create(f0, p)!!, f1)!!
        // the pull towards no turn costs a little
        assertTrue("off by ${dist(want, fit.point)}", dist(want, fit.point) < 0.01f)
        assertEquals(0.7f, fit.scale, 0.03f)
    }
}
