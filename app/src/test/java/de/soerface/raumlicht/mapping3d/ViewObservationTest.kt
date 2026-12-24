package de.soerface.raumlicht.mapping3d

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Random

class ViewObservationTest {
    private fun assertVec(expected: Vec3, actual: Vec3, tol: Double = 1e-6) {
        assertEquals("x of $actual", expected.x, actual.x, tol)
        assertEquals("y of $actual", expected.y, actual.y, tol)
        assertEquals("z of $actual", expected.z, actual.z, tol)
    }

    @Test
    fun gravityFromAccelerometer() {
        // portrait, camera pointing at the horizon: gravity is image-down
        assertVec(Vec3(0.0, 1.0, 0.0), ViewObservation.gravityFromAccelerometer(0f, 9.81f, 0f)!!)
        // lying on a table screen up, camera looking at the floor: gravity is forward
        assertVec(Vec3(0.0, 0.0, 1.0), ViewObservation.gravityFromAccelerometer(0f, 0f, 9.81f)!!)
        // landscape (display rotation 90): the device's +x points up
        assertVec(Vec3(0.0, 1.0, 0.0), ViewObservation.gravityFromAccelerometer(9.81f, 0f, 0f, 90)!!)
    }

    /** The accelerometer gravity and the rotation vector orientation must agree, for any pose and display rotation. */
    @Test
    fun gravityAgreesWithOrientation() {
        val random = Random(5)
        repeat(50) {
            val q = Quaternion(random.nextGaussian(), random.nextGaussian(), random.nextGaussian(), random.nextGaussian())
            val deviceToWorld = q.toMatrix()
            // accelerometer at rest reads "up" (ENU z) in device coordinates
            val acc = deviceToWorld.tMul(Vec3(0.0, 0.0, 9.81))
            for (rot in listOf(0, 90, 180, 270)) {
                val g = ViewObservation.gravityFromAccelerometer(acc.x.toFloat(), acc.y.toFloat(), acc.z.toFloat(), rot)!!
                val camToWorld = ViewObservation.cameraOrientation(q, rot)
                assertVec(camToWorld.tMul(Vec3(0.0, 0.0, -1.0)), g, 1e-5)
            }
        }
    }

    @Test
    fun levellingMapsWorldDownToGravity() {
        val random = Random(6)
        repeat(50) {
            val g = Vec3(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).normalized()
            val r = Geometry3D.levelling(g)
            assertVec(g, r * Vec3(0.0, -1.0, 0.0), 1e-9)
            assertVec(g, (r * Mat3.rotY(random.nextDouble() * 6)) * Vec3(0.0, -1.0, 0.0), 1e-9)
        }
    }

    @Test
    fun ledMap3dSerializes() {
        val map = LedMap3D(
            ledCount = 2,
            leds = listOf(MappedLed3D(0, 0.1, 0.2, 0.3, LedStatus.LOCATED, 3, 0.4, false), MappedLed3D(1, 0.0, 0.0, 0.0, LedStatus.UNSEEN, 0, 5.0, true)),
            views = listOf(ViewPose(0, Vec3(1.0, 2.0, 3.0), Quaternion(1.0, 0.0, 0.0, 0.0), 0.3, 40)),
            spacingM = 1.0 / 30,
            focalScale = 1.01,
            meanReprojectionErrorPx = 0.3,
            stripLengthRatio = 1.0,
            flatness = 0.2,
        )
        val json = Json.encodeToString(LedMap3D.serializer(), map)
        assertEquals(map, Json.decodeFromString(LedMap3D.serializer(), json))
    }
}
