package de.soerface.raumlicht.export

import de.soerface.raumlicht.effects.EffectPlayer
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * An animation to export: [render] writes the screen colours at an effect time (any order).
 *
 * @param cycle effect-time seconds of one round, NaN if it has none (only a hint: whether it really repeats is measured).
 * @param speed effect-time seconds per real second.
 */
class GifSource(val ledCount: Int, val cycle: Double, val speed: Double, val render: (Double, IntArray) -> Unit)

/**
 * A stretch of the animation that repeats without a jump: [length] effect-time seconds in [frames]
 * frames. If it does not repeat by itself, the last [fadeFrames] frames blend into what comes
 * right before the first one, so the last frame leads into the first.
 */
class GifLoop(private val source: GifSource, val length: Double, val frames: Int, val fadeFrames: Int = 0) {
    private val before = IntArray(source.ledCount)

    fun frame(k: Int, out: IntArray) {
        val t = START + k * length / frames
        source.render(t, out)
        val into = k - (frames - fadeFrames)
        if (into >= 0) {
            source.render(t - length, before)
            EffectPlayer.blend(out, before, EffectPlayer.fadeLevel((into + 1.0) / (fadeFrames + 1)), out)
        }
    }

    companion object {
        /** Effect time of the first frame: late enough that rings and tails of earlier rounds are there. */
        const val START = 30.0

        /** Frames this far apart (root mean square per channel) count as the same. */
        private const val SAME = 2.0

        /** Root mean square difference per channel (0..255) between a round and the one [length] later, the worst of some moments. */
        fun difference(source: GifSource, length: Double, giveUpAt: Double = Double.MAX_VALUE): Double {
            val a = IntArray(source.ledCount)
            val b = IntArray(source.ledCount)
            var worst = 0.0
            for (j in 0 until 12) {
                val x = j * 0.6180339887
                val t = START + (x - floor(x)) * length
                source.render(t, a)
                source.render(t + length, b)
                worst = maxOf(worst, rms(a, b))
                if (worst > giveUpAt) break
            }
            return worst
        }

        /** The shortest length (effect time, up to [max]) after which the animation repeats, or null. */
        fun exactLength(source: GifSource, max: Double): Double? {
            val c = source.cycle
            if (c.isNaN() || c <= 0.0) return null
            return (1..minOf(200, floor(max / c + 1e-6).toInt())).firstOrNull { difference(source, it * c, SAME) <= SAME }?.let { it * c }
        }

        /**
         * The best length for a crossfade: whole rounds, so that the movement fits and only what
         * drifts slowly (colours) has to fade; the best match in the upper part of [max].
         */
        fun fadeLength(source: GifSource, max: Double): Double {
            val c = source.cycle
            if (c.isNaN() || c <= 0.0 || c > max) return max
            val most = floor(max / c + 1e-6).toInt()
            val least = maxOf(1, (most * 0.7).toInt())
            // at most 20 candidates, the longest ones
            return (maxOf(least, most - 19)..most).minByOrNull { difference(source, it * c) }!! * c
        }

        fun rms(a: IntArray, b: IntArray): Double {
            var s = 0L
            for (i in a.indices) {
                val dr = ((a[i] shr 16) and 0xFF) - ((b[i] shr 16) and 0xFF)
                val dg = ((a[i] shr 8) and 0xFF) - ((b[i] shr 8) and 0xFF)
                val db = (a[i] and 0xFF) - (b[i] and 0xFF)
                s += (dr * dr + dg * dg + db * db).toLong()
            }
            return if (a.isEmpty()) 0.0 else sqrt(s / (3.0 * a.size))
        }
    }
}
