package de.soerface.raumlicht.ui.map

import de.soerface.raumlicht.effects.Direction3D
import de.soerface.raumlicht.effects.EffectKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sections without controls are left out; help moves into the effect's info popup. */
class EffectSettingsLayoutTest {
    private fun controls(kind: EffectKind, has3D: Boolean = true, coreAbove: Boolean = true, music: Boolean = true, p: de.soerface.raumlicht.effects.EffectParams = kind.defaults) =
        settingsControls(kind, p, has3D = has3D, coreAbove = coreAbove, music = music)

    @Test
    fun plasmaHasNoMotionSectionOnceSpeedIsAbove() {
        assertFalse(controls(EffectKind.PLASMA).motion)
        // without the main sliders above, Speed is its motion control
        assertTrue(controls(EffectKind.PLASMA, coreAbove = false).motion)
    }

    @Test
    fun sweepHasMotionControlsButNoHelpText() {
        val c = controls(EffectKind.SWEEP, has3D = false)
        assertTrue(c.motion)
        assertTrue(c.directionSlider)
        assertFalse(c.speed)
        assertFalse(c.directionsInRoom)
    }

    @Test
    fun sweepInSpaceShowsChipsAndTheDirectionOnlyWhenNoChipMatches() {
        val up = Direction3D.entries.first()
        val onChip = EffectKind.SWEEP.defaults.copy(inSpace = true, dir3X = up.dx, dir3Y = up.dy, dir3Z = up.dz)
        val c = controls(EffectKind.SWEEP, p = onChip)
        assertTrue(c.directionsInRoom)
        assertFalse(c.directionSlider)
        assertFalse(c.directionInSpace)
        val swiped = onChip.copy(dir3X = 0.3f, dir3Y = 0.5f, dir3Z = 0.81f)
        assertTrue(controls(EffectKind.SWEEP, p = swiped).directionInSpace)
    }

    @Test
    fun trailOnlyWithASingleWave() {
        assertTrue(controls(EffectKind.SWEEP, p = EffectKind.SWEEP.defaults.copy(waves = 1f)).trail)
        assertFalse(controls(EffectKind.SWEEP, p = EffectKind.SWEEP.defaults.copy(waves = 3f)).trail)
    }

    @Test
    fun lookIsAlwaysThereMusicOnlyWhenOffered() {
        EffectKind.entries.forEach { k -> assertTrue(k.name, controls(k).look) }
        assertFalse(controls(EffectKind.SWEEP, music = false).music)
    }

    @Test
    fun everyKindWithOnlyMainSlidersInMotionLosesTheSection() {
        EffectKind.entries.forEach { k ->
            val c = controls(k)
            val any = c.alongStrip || c.directionsInRoom || c.directionInSpace || c.directionSlider || c.kindDirections || c.centre
            assertEquals(k.name, any, c.motion)
        }
    }

    @Test
    fun tipsCarryTheOldHelpTexts() {
        assertEquals(
            listOf(EffectTip.DIRECTION_FLAT, EffectTip.MORE_WITH_3D),
            effectTips(EffectKind.SWEEP, EffectKind.SWEEP.defaults.copy(inSpace = false), has3D = false, musicOn = false),
        )
        assertEquals(
            listOf(EffectTip.DIRECTION_FLAT_3D, EffectTip.MUSIC_SYNC),
            effectTips(EffectKind.SWEEP, EffectKind.SWEEP.defaults.copy(inSpace = false), has3D = true, musicOn = true),
        )
        assertTrue(EffectTip.AXIS in effectTips(EffectKind.SPIN, EffectKind.SPIN.defaults, has3D = true, musicOn = false))
    }

    @Test
    fun foldingAdvancedSwitchesTheBeatTestOff() {
        assertTrue(beatTestOffOnFold(nowOpen = false, flashTest = true))
        assertFalse(beatTestOffOnFold(nowOpen = false, flashTest = false))
        assertFalse(beatTestOffOnFold(nowOpen = true, flashTest = true))
    }
}
