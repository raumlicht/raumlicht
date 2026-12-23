package de.soerface.ledstrip.effects

import kotlin.math.sin

/**
 * Spectrum: the music's frequency bands ([ModInputs.bands], bass to highs) laid out along a
 * direction (2D angle or a direction in space, see [along]; or along the wiring order with
 * [EffectParams.alongStrip]), coloured from the palette along the way.
 *
 * - Brightness (default): each LED as bright as the band at its place, with the band's held peak
 *   as a faint glow.
 * - Bars ([EffectParams.bars]): each band's level is a height (up in the room, or up on the
 *   map): LEDs below it light, the held peak is a bright line.
 *
 * The bands come from the sound already heard, so they are a little late (the latency); the
 * lowest [KICK_BANDS] also light on the predicted beat, so the kick shows on time.
 * The size setting smooths across neighbouring bands. Without music ([ModInputs.live] 0) a slow
 * idle wave keeps it alive. Allocates nothing per frame.
 */
class SpectrumEffect : Effect {
    private var inputs: ModInputs = ModInputs.NONE
    private val level = FloatArray(BANDS)
    private val peak = FloatArray(BANDS)

    override fun listen(inputs: ModInputs) {
        this.inputs = inputs
    }

    override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
        val n = space.size
        if (n == 0) return
        val live = inputs.live.coerceIn(0f, 1f)
        for (b in 0 until BANDS) {
            val idle = 0.3f + 0.22f * sin((t * 1.1 + b * 0.55).toFloat()) + 0.12f * sin((t * 2.3 - b * 0.9).toFloat())
            // the kick shows on the predicted beat (the bands themselves come ~latency late)
            val kick = if (inputs.locked && b < KICK_BANDS) inputs.beat * (1f - b / KICK_BANDS.toFloat() * 0.5f) else 0f
            level[b] = idle + (maxOf(inputs.bands[b], kick) - idle) * live
            peak[b] = idle + (maxOf(inputs.peaks[b], level[b]) - idle) * live
        }
        val dx = dirX(params.angle)
        val dy = dirY(params.angle)
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        if (!params.alongStrip) {
            for (i in 0 until n) {
                val p = space.along(i, params, dx, dy)
                if (p < lo) lo = p
                if (p > hi) hi = p
            }
        }
        // heights for the bars: up in the room, or up on the map
        var hLo = Float.MAX_VALUE
        var hHi = -Float.MAX_VALUE
        if (params.bars) {
            for (i in 0 until n) {
                val h = height(space, i)
                if (h < hLo) hLo = h
                if (h > hHi) hHi = h
            }
        }
        val blur = 0.6f + 3f * params.size.coerceIn(0f, 1f)
        for (i in 0 until n) {
            val x = when {
                params.alongStrip -> if (n > 1) i / (n - 1f) else 0.5f
                hi - lo > 1e-6f -> (space.along(i, params, dx, dy) - lo) / (hi - lo)
                else -> 0.5f
            }
            val f = x * BANDS - 0.5f
            var sum = 0f
            var pk = 0f
            var wsum = 0f
            val b0 = (f - blur).toInt().coerceAtLeast(0)
            val b1 = (f + blur + 1).toInt().coerceAtMost(BANDS - 1)
            for (b in b0..b1) {
                val w = bump((f - b) / blur)
                sum += w * level[b]
                pk += w * peak[b]
                wsum += w
            }
            val v = if (wsum > 0f) (sum / wsum).coerceIn(0f, 1f) else 0f
            val pv = if (wsum > 0f) (pk / wsum).coerceIn(0f, 1f) else 0f
            out[i] = if (params.bars) {
                val h = if (hHi - hLo > 1e-6f) (height(space, i) - hLo) / (hHi - hLo) else 0.5f
                when {
                    h <= v -> scaleColor(params.palette.sample(0.05f + 0.6f * h), 0.35f + 0.65f * h)
                    kotlin.math.abs(h - pv) < PEAK_LINE -> scaleColor(params.palette.sample(0.05f + 0.6f * pv), 1f)
                    else -> 0
                }
            } else {
                val c = params.palette.sample(x * 0.8f)
                scaleColor(c, maxOf(v * v * (3f - 2f * v), PEAK_GLOW * pv))
            }
        }
    }

    private fun height(space: EffectSpace, i: Int): Float = if (space.is3D) space.y[i] else -space.v[i]

    companion object {
        const val BANDS = ModInputs.BANDS
        /** The lowest bands, which light up on the beat itself. */
        const val KICK_BANDS = 3
        /** Brightness of the held peak (brightness mode). */
        const val PEAK_GLOW = 0.3f
        /** Half thickness of the peak line (bars), part of the height. */
        const val PEAK_LINE = 0.045f
    }
}
