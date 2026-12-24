package de.soerface.raumlicht.calibration3d

import de.soerface.raumlicht.calibration.sim.CameraPose3D
import de.soerface.raumlicht.mapping3d.Detection
import de.soerface.raumlicht.mapping3d.LedIssue
import de.soerface.raumlicht.mapping3d.LedMap3D
import de.soerface.raumlicht.mapping3d.LedStatus
import de.soerface.raumlicht.mapping3d.MappedLed3D
import de.soerface.raumlicht.mapping3d.Mapping3DTestSupport
import de.soerface.raumlicht.mapping3d.Mat3
import de.soerface.raumlicht.mapping3d.Quaternion
import de.soerface.raumlicht.mapping3d.Vec3
import de.soerface.raumlicht.mapping3d.ViewObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The walk's "where to go next" on simulated scenes: LEDs on a ring or an arc (metres), views
 * on an orbit, each LED seen by the views within 60° of its outward direction.
 */
class WalkGuidanceTest {
    private val center = Vec3(0.0, 1.0, 0.0)

    private class Scene(val map: LedMap3D, val observations: List<ViewObservation>, val sensors: Map<Int, Mat3>, val poses: Map<Int, CameraPose3D>)

    /** [ledAngles]: outward direction of each LED (degrees, like the orbit's azimuth); views at [viewAz] (degrees). */
    private fun scene(
        ledAngles: List<Double>,
        viewAz: List<Double>,
        viewHeights: List<Double> = viewAz.map { 0.3 },
        linked: Int = viewAz.size,
        /** Maps a simulation-frame camera-to-world rotation to what the phone's rotation sensor reports. */
        sensorFrame: (Mat3) -> Mat3 = { it },
        /** Each view turned left by this (degrees) from looking at the centre. */
        aim: List<Double> = viewAz.map { 0.0 },
        visible: (led: Int, view: Int) -> Boolean = { i, v -> abs(angle(ledAngles[i] - viewAz[v])) < 60.0 },
    ): Scene {
        val leds = ledAngles.mapIndexed { i, a ->
            val r = Math.toRadians(a)
            Vec3(0.3 * sin(r), center.y - 0.3 + 0.6 * i / ledAngles.size, 0.3 * cos(r))
        }
        val poses = viewAz.indices.associateWith { k ->
            val p = CameraPose3D.orbit(center, 2.0, viewAz[k], center.y + viewHeights[k], target = center)
            CameraPose3D(p.position, p.rotation * Mat3.rotY(-Math.toRadians(aim[k])))
        }
        val linkedIds = (0 until linked).toSet()
        val seenBy = leds.indices.map { i -> viewAz.indices.filter { it in linkedIds && visible(i, it) } }
        val mapped = leds.mapIndexed { i, p ->
            val n = seenBy[i].size
            val status = when { n >= 2 -> LedStatus.LOCATED; n == 1 -> LedStatus.ONE_VIEW; else -> LedStatus.UNSEEN }
            val issue = when (status) { LedStatus.LOCATED -> LedIssue.NONE; LedStatus.ONE_VIEW -> LedIssue.NEEDS_SECOND_VIEW; else -> LedIssue.NOT_SEEN }
            MappedLed3D(i, p.x, p.y, p.z, status, n, 1.0, status == LedStatus.UNSEEN, issue = issue)
        }
        val views = (0 until linked).map { k ->
            val pose = poses.getValue(k)
            de.soerface.raumlicht.mapping3d.ViewPose(k, pose.position, Quaternion.fromMatrix(pose.rotation.transposed()), 0.5, 10)
        }
        val map = LedMap3D(leds.size, mapped, views, 1.0 / 30, 1.0, 0.5, 1.0, 0.2)
        val observations = viewAz.indices.map { k ->
            val dets = leds.indices.filter { visible(it, k) }.map { Detection(it, 100.0, 100.0) }
            ViewObservation(k, Mapping3DTestSupport.INTRINSICS, dets, poses.getValue(k).gravityCam)
        }
        val sensors = poses.mapValues { (_, p) -> sensorFrame(p.rotation.transposed()) }
        return Scene(map, observations, sensors, poses)
    }

    private fun angle(d: Double): Double = Math.toDegrees(WalkGuidance.angleDiff(Math.toRadians(d), 0.0))

    private fun directive(s: Scene, now: Mat3?): GuidanceDirective =
        WalkGuidance.Model.from(s.map, s.observations, s.sensors).directive(now)

    /** The phone at the last view, turned about the vertical by [degrees] (in the simulation frame). */
    private fun turned(s: Scene, view: Int, degrees: Double, sensorFrame: (Mat3) -> Mat3 = { it }): Mat3 =
        sensorFrame(Mat3.rotY(Math.toRadians(degrees)) * s.poses.getValue(view).rotation.transposed())

    private val ring = (0 until 72).map { it * 5.0 }

    @Test
    fun walksOnTowardsTheUnexploredSide() {
        val s = scene(ring, listOf(0.0, 25.0, 50.0))
        val d = directive(s, s.sensors[2])
        println(d)
        assertEquals(d.toString(), GuidanceArrow.WALK_RIGHT, d.arrow)
        assertTrue(d.text, d.text.matches(Regex("Walk (a little )?right around the strip.")))
        assertTrue(d.detail!!.contains("still need a second angle"))
    }

    @Test
    fun walkingBackwardsTheOtherWayIsLeft() {
        val s = scene(ring, listOf(50.0, 25.0, 0.0))
        val d = directive(s, s.sensors[2])
        assertEquals(d.toString(), GuidanceArrow.WALK_LEFT, d.arrow)
    }

    @Test
    fun theRotationSensorsHeadingMovesTheEstimate() {
        // LEDs on an arc 0..120°; views at 0, 25, 50. Walked on to ~150° (turned by 100°): go back left
        val arc = (0..48).map { it * 2.5 }
        val s = scene(arc, listOf(0.0, 25.0, 50.0))
        assertEquals(GuidanceArrow.WALK_RIGHT, directive(s, s.sensors[2]).arrow)
        val d = directive(s, turned(s, 2, 100.0))
        assertEquals(d.toString(), GuidanceArrow.WALK_LEFT, d.arrow)
    }

    @Test
    fun worksInTheEastNorthUpFrameOfARealPhone() {
        // ENU (x east, y north, z up) with an arbitrary heading: east = sim x rotated, up = sim y
        val yaw = Mat3.rotY(Math.toRadians(70.0))
        val toEnu = Mat3.fromRows(Vec3(1.0, 0.0, 0.0), Vec3(0.0, 0.0, -1.0), Vec3(0.0, 1.0, 0.0)) * yaw
        val frame: (Mat3) -> Mat3 = { r -> toEnu * r }
        val arc = (0..48).map { it * 2.5 }
        val s = scene(arc, listOf(0.0, 25.0, 50.0), sensorFrame = frame)
        assertEquals(GuidanceArrow.WALK_RIGHT, directive(s, s.sensors[2]).arrow)
        assertEquals(GuidanceArrow.WALK_LEFT, directive(s, turned(s, 2, 100.0, frame)).arrow)
        // without a rotation sensor: from the last view
        assertEquals(GuidanceArrow.WALK_RIGHT, directive(s, null).arrow)
    }

    @Test
    fun sameSpotAimsAtTheLedsThatNeedWork() {
        // a ring segment facing 0..40°; views at 0 and 30, the second aimed to the left, so the
        // LEDs facing 20..40° (to the right) were outside its frame: amber
        val arc = (0..20).map { it * 2.0 }
        val s = scene(arc, listOf(0.0, 30.0), aim = listOf(0.0, 20.0), visible = { i, v -> v == 0 || i < 10 })
        // the phone at view 1's spot, turned 25° to the left (counter-clockwise from above)
        val d = directive(s, turned(s, 1, 25.0))
        println(d)
        assertTrue(d.toString(), d.arrow == GuidanceArrow.AIM_RIGHT || d.arrow == GuidanceArrow.HOLD)
        assertTrue(d.text, d.text.startsWith("Same spot") || d.text.startsWith("Good spot"))
    }

    @Test
    fun movesHigherWhenEveryAngleAtThisHeightWasTried() {
        // views all around at two heights; LED 0 was seen only from the first one
        val az = (0 until 36).map { it * 10.0 } + (0 until 36).map { it * 10.0 }
        val heights = az.indices.map { if (it < 36) 0.3 else -0.15 }
        val s = scene(listOf(0.0, 90.0, 180.0, 270.0), az, heights, visible = { i, v -> if (i == 0) v == 0 else abs(angle(i * 90.0 - az[v])) < 60.0 })
        val d = directive(s, s.sensors[0])
        println(d)
        // straight up, or a little to the side and up
        assertTrue(d.toString(), d.arrow == GuidanceArrow.HIGHER || d.text.endsWith("and hold the phone higher."))
    }

    @Test
    fun aPendingViewAsksForGreenLeds() {
        val s = scene(ring, listOf(0.0, 25.0, 140.0), linked = 2)
        val d = directive(s, s.sensors[2])
        assertEquals("Couldn't connect this view – include some green LEDs in the picture.", d.text)
    }

    @Test
    fun nothingLeft() {
        val s = scene(ring, (0 until 12).map { it * 30.0 })
        val d = directive(s, s.sensors[11])
        assertEquals(GuidanceArrow.NONE, d.arrow)
        assertEquals(null, d.detail)
    }
}
