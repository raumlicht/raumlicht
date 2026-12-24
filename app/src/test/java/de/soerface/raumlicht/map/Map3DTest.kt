package de.soerface.raumlicht.map

import de.soerface.raumlicht.calibration.sim.DemoScene3D
import de.soerface.raumlicht.data.LedMapRepository
import de.soerface.raumlicht.data.Saved3D
import de.soerface.raumlicht.mapping3d.LedMap3D
import de.soerface.raumlicht.mapping3d.LedStatus
import de.soerface.raumlicht.mapping3d.Vec3
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class Map3DTest {
    /** Two horizontal strips of 30 LEDs along x, one behind the other: front at z = [frontZ], back at z = 0. */
    private fun twoStrips(frontZ: Float = 0.03f): MapGeometry3D {
        val n = 30
        val s = 1f / 30f
        return MapGeometry3D(
            FloatArray(2 * n) { (it % n) * s },
            FloatArray(2 * n) { 1f },
            FloatArray(2 * n) { if (it < n) frontZ else 0f },
        )
    }

    private fun frontCamera(g: MapGeometry3D) = OrbitCamera(g.frontYaw, 0.0, 1f, 1000f, 1000f, g.centerX, g.centerY, g.centerZ, g.radius)

    @Test
    fun frontViewLooksAtTheFront() {
        // three LEDs: centre, right (+x), up (+y), front = +z
        val g = MapGeometry3D(floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, 0f, 0f))
        val p = Projection3D(3)
        p.update(g, frontCamera(g))
        assertTrue(p.sx[1] > p.sx[0]) // right is right
        assertTrue(p.sy[2] < p.sy[0]) // up is up (screen y down)
        // a finger drag to the right turns the model with it: a point in front moves right
        val q = MapGeometry3D(floatArrayOf(0f, 0f), floatArrayOf(0f, 0f), floatArrayOf(0f, 1f))
        val pq = Projection3D(2)
        val cam = frontCamera(q)
        pq.update(q, cam)
        val before = pq.sx[1]
        pq.update(q, cam.orbitedBy(30f, 0f))
        assertTrue(pq.sx[1] > before)
        // with the front set to +x the +x LED is in the middle and nearest
        val turned = g.withFront(PI / 2)
        p.update(turned, frontCamera(turned))
        assertTrue(p.depth[1] > p.depth[0] && p.depth[1] > p.depth[2])
    }

    @Test
    fun drawOrderIsBackToFront() {
        val g = DemoScene3D.map(DemoScene3D.layout(350, listOf(150, 250))).let(MapGeometry3D::of)
        val p = Projection3D(g.size)
        var cam = OrbitCamera.front(g, 800f, 600f)
        repeat(5) {
            p.update(g, cam)
            for (k in 1 until g.size) assertTrue(p.depth[p.order[k - 1]] <= p.depth[p.order[k]])
            cam = cam.orbitedBy(80f, 20f)
        }
    }

    @Test
    fun pickTakesTheLedNearestTheFingerAndTheNearerOnTies() {
        val g = twoStrips()
        val p = Projection3D(g.size)
        p.update(g, frontCamera(g))
        // finger exactly on front LED 10
        assertEquals(10, p.pick(p.sx[10], p.sy[10], 30f, tiePx = 4f))
        // on the back LED 40 (straight behind LED 10, a little off on screen from perspective):
        // the screen distance is nearly equal, and the nearer (front) LED wins the tie
        val bx = p.sx[40]
        val by = p.sy[40]
        assertEquals(10, p.pick(bx, by, 30f, tiePx = 6f))
        // without tie tolerance the exact hit wins
        assertEquals(40, p.pick(bx, by, 30f, tiePx = 0f))
        // nothing within reach
        assertNull(p.pick(-500f, -500f, 30f))
    }

    @Test
    fun brushSphereReachesTheStripBehind() {
        val g = twoStrips(frontZ = 0.03f)
        val p = Projection3D(g.size)
        p.update(g, frontCamera(g))
        val painter = MapPainter(g.frontProjection())
        val hit = p.pick(p.sx[15], p.sy[15], 30f, 4f)!!
        assertEquals(15, hit)
        // 5 cm: the LED, its neighbours within 5 cm and the LEDs behind it (3 cm back)
        assertTrue(painter.brushSphere(g, hit, 0.05f, 0xFF0000))
        val painted = (0 until g.size).filter { painter[it] != 0 }
        assertEquals(listOf(14, 15, 16, 44, 45, 46), painted)
        // a strip 20 cm behind is not reached
        val far = twoStrips(frontZ = 0.2f)
        val farPainter = MapPainter(far.frontProjection())
        farPainter.brushSphere(far, 15, 0.05f, 0xFF0000)
        assertEquals(listOf(14, 15, 16), (0 until far.size).filter { farPainter[it] != 0 })
        // the screen brush takes everything under the finger, front and back
        val under = p.withinScreen(p.sx[15], p.sy[15], 8f).toList()
        assertTrue(15 in under && 45 in under)
    }

    @Test
    fun strokePicksWithoutGaps() {
        val g = twoStrips(frontZ = 0.5f)
        val p = Projection3D(g.size)
        // a little from above, so the strip behind is apart on screen
        p.update(g, frontCamera(g).copy(pitch = 0.5))
        val picked = p.pickAlong(p.sx[2], p.sy[2], p.sx[20], p.sy[20], 30f, 4f, stepPx = 5f)
        assertArrayEquals((2..20).toList().toIntArray(), picked)
    }

    @Test
    fun lightSphereFadesWith3DDistance() {
        val g = twoStrips(frontZ = 0.03f)
        val painter = MapPainter(g.frontProjection())
        painter.lightSphere(g, 15, 0.1f, 0xFFFFFF, now = 0)
        assertEquals(1f, painter.trail.value(15, 0), 1e-6f)
        assertTrue(painter.trail.value(16, 0) in 0.1f..0.99f)
        assertTrue(painter.trail.value(45, 0) > painter.trail.value(17, 0))
        assertEquals(0f, painter.trail.value(0, 0), 0f)
        assertEquals(0f, painter.trail.value(15, 1000), 0f)
    }

    @Test
    fun frontProjectionIsTheViewFromTheFront() {
        val g = MapGeometry3D(floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, 0f, 0f))
        val m = g.frontProjection()
        assertTrue(m.xs[1] > m.xs[0])
        assertTrue(m.ys[2] < m.ys[0]) // up = smaller y on the map
        assertEquals(100f, m.xs[1] - m.xs[0], 1e-4f) // centimetres
    }

    private fun rotated(map: LedMap3D, yaw: Double): LedMap3D {
        fun turn(x: Double, z: Double) = (x * cos(yaw) + z * sin(yaw)) to (-x * sin(yaw) + z * cos(yaw))
        return map.copy(
            leds = map.leds.map { l -> turn(l.x, l.z).let { (x, z) -> l.copy(x = x + 0.3, z = z - 0.2) } },
            views = map.views.map { v -> turn(v.position.x, v.position.z).let { (x, z) -> v.copy(position = Vec3(x + 0.3, v.position.y, z - 0.2)) } },
        )
    }

    @Test
    fun defaultFrontIsTheFirstViewsHeading() {
        val map = DemoScene3D.map(DemoScene3D.layout(150, emptyList()))
        // the demo's first view (id 0) is straight in front (+z)
        assertEquals(0.0, MapGeometry3D.defaultFrontYaw(map), 0.02)
        val turned = rotated(map, Math.toRadians(40.0))
        assertEquals(Math.toRadians(40.0), MapGeometry3D.defaultFrontYaw(turned), 0.02)
        val second = map.copy(views = map.views.filter { it.id != 0 })
        assertEquals(Math.toRadians(-30.0), MapGeometry3D.defaultFrontYaw(second), 0.02)
        // a saved front wins
        assertEquals(1.0, MapGeometry3D.frontYaw(map.copy(frontYaw = 1.0)), 0.0)
        assertEquals(0.0, MapGeometry3D.defaultFrontYaw(map.copy(views = emptyList())), 0.0)
    }

    @Test
    fun frontIsSavedAndFollowsAReconstructionThatTurned() {
        val map = DemoScene3D.map(DemoScene3D.layout(350, listOf(150, 250))).copy(frontYaw = 0.7)
        // saved with the 3D map and read back
        val text = LedMapRepository.JSON.encodeToString(Saved3D.serializer(), Saved3D(map))
        val back = LedMapRepository.JSON.decodeFromString(Saved3D.serializer(), text).map
        assertEquals(0.7, back.frontYaw!!, 0.0)
        assertEquals(0.7, MapGeometry3D.of(back).frontYaw, 0.0)
        // an old file without a front reads as null (the default)
        val old = text.replace(",\"frontYaw\":0.7", "")
        assertNull(LedMapRepository.JSON.decodeFromString(Saved3D.serializer(), old).map.frontYaw)

        // views added, the world turned by 35°: the front turns with it
        val turned = rotated(map.copy(frontYaw = null), Math.toRadians(35.0))
        val delta = MapGeometry3D.yawChange(map, turned)
        assertNotNull(delta)
        assertEquals(Math.toRadians(35.0), delta!!, 0.01)
        // so the LEDs that were in front are still in front
        val g0 = MapGeometry3D.of(map)
        val g1 = MapGeometry3D.of(turned.copy(frontYaw = map.frontYaw!! + delta))
        for (i in 0 until map.ledCount step 17) {
            assertEquals(g0.roomZ[i] - g0.roomZ.average().toFloat(), g1.roomZ[i] - g1.roomZ.average().toFloat(), 0.01f)
        }
        // too few LEDs in common: no answer
        val few = map.copy(leds = map.leds.map { it.copy(status = LedStatus.UNSEEN, estimated = true) })
        assertNull(MapGeometry3D.yawChange(few, turned))
    }

    @Test
    fun demoMapHasAllStatuses() {
        val layout = DemoScene3D.layout(350, listOf(150, 250))
        val map = DemoScene3D.map(layout)
        assertEquals(350, map.ledCount)
        assertTrue(map.locatedCount > 200)
        assertTrue(map.unseenCount > 0) // drawn hollow
        // metres, gravity up: the tree's top is high above its bottom
        assertTrue(map.leds[149].y - map.leds[0].y > 0.7)
        // every 2D layout of a strip is its front view (y down)
        val front = DemoScene3D.frontLayout(layout, 0 until 150)
        assertTrue(front.positions[149].y < front.positions[0].y)
    }
}
