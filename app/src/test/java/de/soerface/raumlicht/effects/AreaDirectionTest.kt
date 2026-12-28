package de.soerface.raumlicht.effects

import de.soerface.raumlicht.ui.MainTab
import de.soerface.raumlicht.ui.Routes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The 2D and the 3D area each have a direction and a centre of their own in the same parameters. */
class AreaDirectionTest {
    private val base = EffectKind.SWEEP.defaults

    @Test
    fun anOlderSceneKeepsItsDirectionInBothViews() {
        val flat = base.copy(angle = 90f, inSpace = false)
        assertEquals(90f, flat.mapDegrees(), 0.01f)
        assertArrayEquals(floatArrayOf(0f, 1f, 0f), flat.roomDirection(), 0.001f)
        // a direction in space shows on the map as seen from the front
        val inSpace = base.copy(angle = 0f, inSpace = true, dir3X = 0f, dir3Y = -1f, dir3Z = 0f)
        assertEquals(270f, inSpace.mapDegrees(), 0.01f)
    }

    @Test
    fun aDirectionSetInOneViewLeavesTheOther() {
        val p = base.copy(angle = 90f, inSpace = false)
        val in3D = p.withRoomDirection(0f, 0f, 1f)
        assertEquals(90f, in3D.mapDegrees(), 0.01f)
        val on2D = in3D.withMapAngle(-90f)
        assertEquals(270f, on2D.mapDegrees(), 0.01f)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f), on2D.roomDirection(), 0.001f)
    }

    @Test
    fun resetKeepsTheOtherViewsDirectionAndCentre() {
        val p = base.copy(originX = 0.2f, origin3X = 0.3f, speed = base.speed + 1f).withMapAngle(45f).withRoomDirection(0f, 0f, 1f)
        val in3D = p.resetTo(base, in3D = true)
        assertEquals(45f, in3D.mapDegrees(), 0.01f)
        assertEquals(0.2f, in3D.originX, 0f)
        assertEquals(base.origin3X, in3D.origin3X, 0f)
        assertEquals(base.speed, in3D.speed, 0f)
        val on2D = p.resetTo(base, in3D = false)
        assertEquals(base.mapDegrees(), on2D.mapDegrees(), 0.01f)
        assertEquals(base.originX, on2D.originX, 0f)
        assertEquals(0.3f, on2D.origin3X, 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f), on2D.roomDirection(), 0.001f)
    }

    @Test
    fun onlyTheFullScreenFlowsHaveNoBar() {
        assertEquals(MainTab.ROOMS, MainTab.of(Routes.ROOM))
        assertEquals(MainTab.FLAT, MainTab.of(Routes.area(in3D = false)))
        assertEquals(MainTab.SPACE, MainTab.of(Routes.area(in3D = true)))
        listOf(Routes.FINDER, Routes.IDENTIFY, Routes.CALIBRATE, Routes.CALIBRATE_3D).forEach { assertNull(it, MainTab.of(it)) }
    }
}
