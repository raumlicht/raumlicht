package de.soerface.raumlicht.effects

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ColorsTest {
    private fun ch(c: Int, s: Int) = (c shr s) and 0xFF

    @Test
    fun stripColorDecodesToLinearLight() {
        assertEquals(0xFFFFFF, StripColor.toStrip(0xFFFFFF))
        assertEquals(0, StripColor.toStrip(0))
        // sRGB 128 is about 22 % light
        assertTrue(abs(ch(StripColor.toStrip(0x808080), 0) - 55) <= 1)
        // brightness scales the light: half the slider is a quarter of the light
        assertTrue(abs(ch(StripColor.frame(intArrayOf(0xFFFFFF), 0.5f)[0], 0) - 64) <= 1)
        // and back: what the strip shows looks like the screen colour
        for (x in LedColors.colors) {
            val back = StripColor.perceived(StripColor.toStrip(x))
            for (s in listOf(0, 8, 16)) assertTrue(abs(ch(back, s) - ch(x, s)) <= 12)
        }
    }

    @Test
    fun defaultColoursAreDistinct() {
        val c = LedColors.colors
        assertEquals(c.size, c.toSet().size)
        // apart from the two whites, every colour's weakest channel gives under 30 % light (nothing washes out to white on the strip)
        for (x in c.filter { it != LedColors.DEFAULT && it != 0xFFFFFF }) {
            assertTrue("%06X".format(x), listOf(0, 8, 16).minOf { StripColor.toLinear(ch(x, it)) } < 0.3f)
        }
    }

    @Test
    fun customPaletteBlendsInOkLabAndCycles() {
        val p = CustomPalette("a", "A", listOf(0xFF0000, 0x0000FF))
        assertEquals(0xFF0000, p.sample(0f))
        assertEquals(0x0000FF, p.sample(0.5f))
        // cyclic: back to the first stop at 1
        assertEquals(p.sample(0f), p.sample(1f))
        // the middle of red and blue is a purple, not a dark grey-violet: brighter than the sRGB average
        val mid = p.sample(0.25f)
        assertTrue(ch(mid, 16) > 128 && ch(mid, 0) > 128)
        // serialized without its table, and works again after reading
        val json = Json.encodeToString(CustomPalette.serializer(), p)
        assertTrue(!json.contains("lut"))
        assertEquals(p.sample(0.3f), Json.decodeFromString(CustomPalette.serializer(), json).sample(0.3f))
    }

    @Test
    fun savedColorsKeepTheRecentAndThePalettes() {
        var s = SavedColors()
        for (k in 1..10) s = s.withRecent(k)
        assertEquals(SavedColors.MAX_RECENT, s.recent.size)
        assertEquals(10, s.recent.first())
        s = s.withRecent(5)
        assertEquals(5, s.recent.first())
        assertEquals(1, s.recent.count { it == 5 })
        s = s.withPalette(CustomPalette("a", "A", listOf(1, 2, 3, 4, 5, 6)))
        assertEquals(CustomPalette.MAX_STOPS, s.palettes.single().stops.size)
        s = s.withPalette(CustomPalette("a", "B", listOf(1, 2)))
        assertEquals("B", s.palettes.single().name)
        assertTrue(s.withoutPalette("a").palettes.isEmpty())
        // a recent colour edited in place (long press), merged if it becomes another recent one, or deleted
        val r = SavedColors(recent = listOf(0x123456, 0x654321, 0x111111))
        assertEquals(listOf(0x123456, 0xABCDEF, 0x111111), r.replacingRecent(0x654321, 0xABCDEF).recent)
        assertEquals(listOf(0x123456, 0x111111), r.replacingRecent(0x654321, 0x111111).recent)
        assertEquals(listOf(0x123456, 0x111111), r.withoutRecent(0x654321).recent)
    }

    @Test
    fun effectUsesItsCustomPalette() {
        val p = CustomPalette("a", "A", listOf(0x00FF00, 0x00FF00))
        val e = EffectParams().copy(custom = p)
        assertEquals(0x00FF00, e.paletteAt(0.4f))
        assertEquals(EffectParams().palette.sample(0.4f), EffectParams().paletteAt(0.4f))
    }
}
