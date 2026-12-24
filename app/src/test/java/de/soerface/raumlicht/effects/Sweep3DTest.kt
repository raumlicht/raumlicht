package de.soerface.raumlicht.effects

import de.soerface.raumlicht.calibration.sim.Layout3DShape
import de.soerface.raumlicht.map.MapGeometry3D
import de.soerface.raumlicht.map.OrbitCamera
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.random.Random

/** Sweep in 3D: a swipe on the 3D view as a direction in the room, and the plane sweeping along it. */
class Sweep3DTest {
    private fun dir(cam: OrbitCamera, g: MapGeometry3D, dx: Float, dy: Float): FloatArray {
        val v = FloatArray(3)
        cam.screenToWorldDir(dx, dy, v)
        g.toRoomDir(v)
        return v
    }

    private fun assertDir(expected: FloatArray, actual: FloatArray, tol: Float = 1e-4f) =
        assertArrayEquals("expected ${expected.toList()}, got ${actual.toList()}", expected, actual, tol)

    @Test
    fun swipeOnTheFrontViewIsRightAndUp() {
        val g = Scenes3D.room()
        val cam = OrbitCamera.front(g, 1000f, 800f).copy(pitch = 0.0)
        assertDir(floatArrayOf(1f, 0f, 0f), dir(cam, g, 100f, 0f))
        assertDir(floatArrayOf(-1f, 0f, 0f), dir(cam, g, -40f, 0f))
        // screen y points down: a swipe up is +y in the room
        assertDir(floatArrayOf(0f, 1f, 0f), dir(cam, g, 0f, -80f))
        val diag = dir(cam, g, 50f, -50f)
        assertDir(floatArrayOf(0.7071f, 0.7071f, 0f), diag)
    }

    @Test
    fun turnedHalfwayRoundRightIsTheRoomsLeft() {
        val g = Scenes3D.room()
        val cam = OrbitCamera.front(g, 1000f, 800f).copy(yaw = g.frontYaw + PI, pitch = 0.0)
        assertDir(floatArrayOf(-1f, 0f, 0f), dir(cam, g, 100f, 0f))
        assertDir(floatArrayOf(0f, 1f, 0f), dir(cam, g, 0f, -100f))
        // a quarter turn to the right side of the room (yaw + 90°): swiping right goes to the back
        val side = OrbitCamera.front(g, 1000f, 800f).copy(yaw = g.frontYaw + PI / 2, pitch = 0.0)
        assertDir(floatArrayOf(0f, 0f, -1f), dir(side, g, 100f, 0f))
    }

    @Test
    fun fromAboveUpLeansToTheBack() {
        val g = Scenes3D.room()
        val cam = OrbitCamera.front(g, 1000f, 800f).copy(pitch = 0.6)
        val up = dir(cam, g, 0f, -100f)
        assertEquals(kotlin.math.cos(0.6).toFloat(), up[1], 1e-4f)
        assertEquals(-kotlin.math.sin(0.6).toFloat(), up[2], 1e-4f)
    }

    @Test
    fun theDirectionMovesAlongTheSwipeOnScreen() {
        // for any camera and front: a point moved a little along the converted direction moves
        // on screen in the swipe's direction
        val random = Random(3)
        repeat(50) {
            val g = Scenes3D.room().withFront(random.nextDouble(-PI, PI))
            val cam = OrbitCamera.front(g, 1000f, 800f).copy(yaw = random.nextDouble(-PI, PI), pitch = random.nextDouble(-1.2, 1.2))
            val sx = random.nextFloat() * 2 - 1
            val sy = random.nextFloat() * 2 - 1
            val w = FloatArray(3)
            cam.screenToWorldDir(sx, sy, w)
            // the room direction back to world must give the same vector
            val r = w.copyOf()
            g.toRoomDir(r)
            g.toWorldDir(r)
            assertArrayEquals(w, r, 1e-5f)
            cam.project(g.centerX, g.centerY, g.centerZ)
            val x0 = cam.sx
            val y0 = cam.sy2
            val e = 0.001f
            cam.project(g.centerX + w[0] * e, g.centerY + w[1] * e, g.centerZ + w[2] * e)
            val mx = cam.sx - x0
            val my = cam.sy2 - y0
            val cos = (mx * sx + my * sy) / (kotlin.math.hypot(mx, my) * kotlin.math.hypot(sx, sy))
            assertTrue("cos $cos", cos > 0.999f)
        }
    }

    @Test
    fun sweepInSpacePassesTheLedsInOrderAlongTheDirection() {
        val g = Scenes3D.shape(Layout3DShape.HELIX, 100)
        val s = Scenes3D.space(g)
        val p = EffectKind.SWEEP.defaults.copy(inSpace = true, dir3X = 0f, dir3Y = 1f, dir3Z = 0f, size = 0.1f)
        val effect = SweepEffect()
        val out = IntArray(s.size)
        val peak = DoubleArray(s.size)
        val best = IntArray(s.size)
        var t = 0.0
        while (t < SweepEffect.PERIOD) {
            effect.render(t, s, p, out)
            for (i in 0 until s.size) {
                val v = (out[i] shr 16) and 0xFF
                if (v > best[i]) { best[i] = v; peak[i] = t }
            }
            t += 0.005
        }
        // upwards: the lower an LED, the earlier its peak
        val byHeight = (0 until s.size).sortedBy { s.y[it] }
        var late = 0
        for (k in 1 until byHeight.size) if (peak[byHeight[k]] < peak[byHeight[k - 1]] - 0.011) late++
        assertEquals(0, late)
        // a plane: LEDs at the same height light together, wherever they are in x and z
        val a = byHeight.first()
        assertTrue(peak[a] < peak[byHeight.last()])
    }

    @Test
    fun flatSweepIsUnchanged() {
        // the 2D behaviour: inSpace false gives exactly what the 2D space gives
        val g = Scenes3D.room()
        val s3 = Scenes3D.space(g)
        val s2 = EffectSpace.of(g.frontProjection())
        val p = EffectKind.SWEEP.defaults.copy(angle = 30f, dir3X = 0f, dir3Y = 0f, dir3Z = 1f)
        val a = IntArray(s3.size)
        val b = IntArray(s2.size)
        for (t in listOf(0.0, 0.7, 1.9)) {
            SweepEffect().render(t, s3, p, a)
            SweepEffect().render(t, s2, p, b)
            assertArrayEquals(b, a)
            // set in space, but no 3D map: the angle again
            SweepEffect().render(t, s2, p.copy(inSpace = true), a.also { it.fill(0) })
            assertArrayEquals(b, a)
        }
    }
}
