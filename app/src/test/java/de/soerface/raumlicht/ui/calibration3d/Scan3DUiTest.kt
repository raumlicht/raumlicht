package de.soerface.raumlicht.ui.calibration3d

import de.soerface.raumlicht.calibration3d.WalkState
import de.soerface.raumlicht.mapping3d.ViewInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Scan3DUiTest {
    private fun walk(vararg ids: Int) = WalkState(views = ids.map { ViewInfo(it, linked = true, detections = 10, sharedKnown = null, reprojectionErrorPx = null, problem = null) })

    @Test
    fun onlyViewsThatAreNotSavedCountAsNew() {
        val ui = Calibration3DUi(restored = setOf(0, 1, 2))
        assertFalse(ui.hasNewViews(null))
        assertFalse(ui.hasNewViews(walk(0, 1, 2)))
        assertFalse("removing a saved view loses nothing that was captured now", ui.hasNewViews(walk(0, 1)))
        assertTrue(ui.hasNewViews(walk(0, 1, 2, 3)))
        assertTrue("as many as before, but one is new", ui.hasNewViews(walk(0, 1, 3)))
        assertTrue(Calibration3DUi().hasNewViews(walk(0)))
    }
}
