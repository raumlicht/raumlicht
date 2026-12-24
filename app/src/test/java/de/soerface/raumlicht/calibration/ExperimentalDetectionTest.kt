package de.soerface.raumlicht.calibration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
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

    /**
     * 0.1.105 crashed on opening the 3D walk: the saved setting arrived during the view model's
     * construction (DataStore had it in memory, Main.immediate ran the load at once) and was
     * applied to fields that did not exist yet. The setting must work when the load returns at
     * once, inside its own constructor, and touch nothing else.
     */
    @Test
    fun savedValueArrivingDuringConstructionIsSafe() {
        val saved = ExperimentalDetection(enabled = true, refineMissing = false)
        val stored = ArrayList<ExperimentalDetection>()
        // an immediate dispatcher: the load runs inside the constructor, like Main.immediate
        val s = ExperimentalDetectionSetting(CoroutineScope(Dispatchers.Unconfined), { saved }, { stored += it })
        assertEquals(saved, s.value.value)
        assertTrue(stored.isEmpty())
        s.set(ExperimentalDetection())
        assertEquals(ExperimentalDetection(), s.value.value)
        assertEquals(listOf(ExperimentalDetection()), stored)
        // a failing store: the default
        assertEquals(ExperimentalDetection(), ExperimentalDetectionSetting(CoroutineScope(Dispatchers.Unconfined), { error("no store") }, {}).value.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aChangeBeforeTheSavedValueArrivesWins() = runTest(UnconfinedTestDispatcher()) {
        val gate = CompletableDeferred<ExperimentalDetection>()
        val s = ExperimentalDetectionSetting(backgroundScope, { gate.await() }, {})
        assertEquals(ExperimentalDetection(), s.value.value)
        s.set(ExperimentalDetection(enabled = true))
        gate.complete(ExperimentalDetection(enabled = false, colorPatterns = false))
        assertEquals(ExperimentalDetection(enabled = true), s.value.value)
    }
}
