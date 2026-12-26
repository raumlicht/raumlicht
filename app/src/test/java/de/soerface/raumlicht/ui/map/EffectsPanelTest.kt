package de.soerface.raumlicht.ui.map

import de.soerface.raumlicht.effects.EffectKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Effects tab shows Speed and Size once: as main sliders, or in the settings under them. */
class EffectsPanelTest {
    @Test
    fun everyEffectButPathHasTheMainSlidersAbove() {
        EffectKind.entries.filter { it != EffectKind.PATH }.forEach { k ->
            assertTrue(k.name, coreSlidersShown(k, pathTools = true))
            assertTrue(k.name, coreSlidersShown(k, pathTools = false))
        }
    }

    @Test
    fun pathWithItsToolsKeepsSpeedAndSizeInTheSettings() {
        assertFalse(coreSlidersShown(EffectKind.PATH, pathTools = true))
        // without path tools (no room state yet) the main sliders stand in for them
        assertTrue(coreSlidersShown(EffectKind.PATH, pathTools = false))
    }
}
