package de.soerface.raumlicht.data

import de.soerface.raumlicht.mapping3d.CameraIntrinsics
import de.soerface.raumlicht.mapping3d.Detection
import de.soerface.raumlicht.mapping3d.LedMap3D
import de.soerface.raumlicht.mapping3d.LedStatus
import de.soerface.raumlicht.mapping3d.MappedLed3D
import de.soerface.raumlicht.mapping3d.Quaternion
import de.soerface.raumlicht.mapping3d.Vec3
import de.soerface.raumlicht.mapping3d.ViewObservation
import de.soerface.raumlicht.mapping3d.ViewPose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Saved3DTest {
    @Test
    fun roundTripWithNaNAndViews() {
        val map = LedMap3D(
            ledCount = 2,
            leds = listOf(
                MappedLed3D(0, 0.1, 0.2, 0.3, LedStatus.LOCATED, 2, 0.4, false),
                MappedLed3D(1, 0.0, 0.0, 0.0, LedStatus.UNSEEN, 0, 12.0, true),
            ),
            views = listOf(ViewPose(0, Vec3(0.0, 0.0, 2.0), Quaternion(1.0, 0.0, 0.0, 0.0), 0.5, 1)),
            spacingM = 1.0 / 30,
            focalScale = 1.01,
            meanReprojectionErrorPx = 0.5,
            stripLengthRatio = Double.NaN,
            flatness = 0.2,
        )
        val obs = ViewObservation(
            3, CameraIntrinsics(480, 640, 500.0, 500.0, 239.5, 319.5, k1 = 0.1),
            listOf(Detection(0, 10.0, 20.0, 0.9)), Vec3(0.0, 1.0, 0.0), Quaternion(1.0, 0.0, 0.0, 0.0),
        )
        val saved = Saved3D(map, listOf(SavedView3D.of(obs)))
        val text = LedMapRepository.JSON.encodeToString(Saved3D.serializer(), saved)
        val back = LedMapRepository.JSON.decodeFromString(Saved3D.serializer(), text)
        assertTrue(back.map.stripLengthRatio.isNaN())
        assertEquals(map.leds, back.map.leds)
        assertEquals(map.views, back.map.views)
        val o = back.views.single().toObservation()
        assertEquals(obs.intrinsics, o.intrinsics)
        assertEquals(obs.detections, o.detections)
        assertEquals(obs.gravityCam, o.gravityCam)
        assertEquals(obs.orientation, o.orientation)
    }
}
