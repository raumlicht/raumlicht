package de.soerface.raumlicht.calibration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExperimentalDetectionTest {
    @Test
    fun offMeansTheDefaultCapture() {
        val base = CalibrationConfig()
        // off (the default), whatever the parts say: exactly the default settings
        assertEquals(base, ExperimentalDetection().applyTo(base))
        assertEquals(base, ExperimentalDetection(enabled = false, colorPatterns = true, refineMissing = true).applyTo(base))
        assertEquals(11, CalibrationPatterns(150, ExperimentalDetection().applyTo(base)).steps.size)
        // on: the parts that are ticked
        val on = ExperimentalDetection(enabled = true).applyTo(base)
        assertTrue(on.colorPatterns)
        assertTrue(on.refineMissing)
        val onlyRefine = ExperimentalDetection(enabled = true, colorPatterns = false).applyTo(base)
        assertFalse(onlyRefine.colorPatterns)
        assertTrue(onlyRefine.refineMissing)
        // other settings are kept (the 3D walk's)
        val walk = CalibrationConfig(minFoundFraction = 0.03f, refineEvery = 3)
        assertEquals(walk.copy(colorPatterns = true, refineMissing = true), ExperimentalDetection(enabled = true).applyTo(walk))
    }
}
