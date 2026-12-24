package de.soerface.raumlicht.effects

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlin.math.floor

/**
 * A palette the user made from [MIN_STOPS]..[MAX_STOPS] colours ([stops], `0xRRGGBB`), evenly
 * spaced and mixed in OKLab (even brightness, no grey middle between complementary colours);
 * cyclic like the built-in ones ([EffectPalette]): after the last colour it blends back into the
 * first. [sample] looks the colour up in a table of [LUT] entries (no work per LED).
 *
 * Saved app-wide (`data/ColorRepository`), and as a copy in [EffectParams.custom] (so a preset
 * keeps its palette even if it is edited or deleted later).
 */
@Serializable
data class CustomPalette(
    val id: String,
    val name: String,
    val stops: List<Int>,
) {
    @Transient
    private val lut: IntArray = build(stops)

    /** Colour at [f] (wrapped into 0..1), `0xRRGGBB`. */
    fun sample(f: Float): Int {
        val w = f - floor(f)
        return lut[(w * LUT).toInt().coerceIn(0, LUT - 1)]
    }

    companion object {
        const val MIN_STOPS = 2
        const val MAX_STOPS = 5
        const val LUT = 512

        private fun build(stops: List<Int>): IntArray {
            if (stops.isEmpty()) return IntArray(LUT)
            if (stops.size == 1) return IntArray(LUT) { stops[0] and 0xFFFFFF }
            val n = stops.size
            return IntArray(LUT) { i ->
                val p = i.toFloat() / LUT * n
                val k = p.toInt().coerceIn(0, n - 1)
                OkLab.mix(stops[k], stops[(k + 1) % n], p - k)
            }
        }

        /** Starting colours for a new palette. */
        val NEW_STOPS = listOf(0xFF1493, 0xFF8000, 0x00E5FF)
    }
}

/** The palette colour at [f]: the custom palette's if one is chosen, else the built-in [EffectParams.palette]'s. */
fun EffectParams.paletteAt(f: Float): Int = custom?.sample(f) ?: palette.sample(f)

/** The app's own colours: recently picked custom colours and the user's palettes (app-wide, `colors.json`). */
@Serializable
data class SavedColors(
    /** Custom colours picked lately, newest first (at most [MAX_RECENT]). */
    val recent: List<Int> = emptyList(),
    val palettes: List<CustomPalette> = emptyList(),
) {
    /** [rgb] as the newest recent colour (if it is not one of the [LedColors]). */
    fun withRecent(rgb: Int): SavedColors {
        val c = rgb and 0xFFFFFF
        if (c in LedColors.colors || c == 0) return this
        return copy(recent = (listOf(c) + recent.filter { it != c }).take(MAX_RECENT))
    }

    /** Recent colour [old] changed to [new] (in its place). */
    fun replacingRecent(old: Int, new: Int): SavedColors {
        val n = new and 0xFFFFFF
        if (n in LedColors.colors || n == 0) return withoutRecent(old)
        return copy(recent = recent.map { if (it == old) n else it }.distinct())
    }

    fun withoutRecent(rgb: Int): SavedColors = copy(recent = recent.filter { it != rgb })

    /** [p] added, or replacing the palette with its id. */
    fun withPalette(p: CustomPalette): SavedColors {
        val clean = p.copy(stops = p.stops.take(CustomPalette.MAX_STOPS).map { it and 0xFFFFFF })
        val i = palettes.indexOfFirst { it.id == p.id }
        return copy(palettes = if (i >= 0) palettes.toMutableList().also { it[i] = clean } else palettes + clean)
    }

    fun withoutPalette(id: String): SavedColors = copy(palettes = palettes.filter { it.id != id })

    companion object {
        const val MAX_RECENT = 8

        /** A name for a new palette: "My palette n" with the first n not taken. */
        fun newName(existing: List<CustomPalette>): String {
            var n = existing.size + 1
            while (existing.any { it.name == "My palette $n" }) n++
            return "My palette $n"
        }
    }
}
