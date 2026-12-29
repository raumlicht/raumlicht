package de.soerface.raumlicht.export

import kotlin.math.ceil
import kotlin.math.roundToInt

/** The finished GIF and what came out. */
class GifResult(
    val bytes: ByteArray,
    val seconds: Double,
    val fps: Double,
    /** The animation repeats by itself; false: its end is blended into its start. */
    val exact: Boolean,
    /** Every frame has its own palette. */
    val localPalettes: Boolean,
    /** Mean colour error of the palette (perceived values, 0..255). */
    val colorError: Double,
)

/**
 * Makes the GIF that uses [budget] bytes well. The size is measured, not guessed: a sample gives
 * the bytes per frame, then the whole loop is encoded and corrected until it fits.
 *
 * - An animation that repeats within [MAX_SECONDS]: exactly one round (or several, at least
 *   [MIN_LOOP_SECONDS]), at the highest frame rate that fits, at least 10 a second.
 * - Else as long as fits, up to [MAX_SECONDS], with a crossfade. The frame rate is the highest that
 *   still gives [GOOD_SECONDS]; if none does, the length shrinks, down to [MIN_FADE_SECONDS].
 */
class GifBuilder(
    private val source: GifSource,
    private val layout: GifLayout,
    private val colors: GifColors,
    private val budget: Int,
    /** Called often with 0..1; may throw to cancel. */
    private val progress: (Float) -> Unit = {},
) {
    private val delays = if (source.ledCount > MANY_LEDS) intArrayOf(5, 7, 10, 15) else intArrayOf(4, 5, 7, 10, 15)

    /** The GIF, or null if [budget] is too small even for the shortest one. */
    fun build(): GifResult? {
        val exact = GifLoop.exactLength(source, MAX_SECONDS * source.speed)
        progress(0.02f)
        if (exact == null) return faded()
        // a smooth round, else a smooth part of it with a crossfade, else the whole round with few frames
        return round(exact, delays.filter { it <= SMOOTH_DELAY }) ?: faded() ?: round(exact, delays.filter { it > SMOOTH_DELAY })
    }

    /** One round of [exact] effect seconds (or several) at the first of [delays] that fits, or null. */
    private fun round(exact: Double, delays: List<Int>): GifResult? {
        val rounds = ceil(MIN_LOOP_SECONDS * source.speed / exact - 1e-6).toInt().coerceAtLeast(1)
        val length = exact * rounds
        var bytesPerFrame = 0.0
        for (delay in delays) {
            val loop = GifLoop(source, length, frames(length, delay))
            if (bytesPerFrame == 0.0) bytesPerFrame = sample(loop)
            // clearly too large: the next frame rate
            if (bytesPerFrame * loop.frames * 0.8 > budget) continue
            try {
                return encode(loop, delay, true, 0.1f, 1f)
            } catch (e: GifTooLargeException) {
                bytesPerFrame = e.bytes.toDouble() / e.framesWritten.coerceAtLeast(1)
            }
        }
        return null
    }

    private fun frames(length: Double, delay: Int): Int = (length / source.speed * 100 / delay).roundToInt().coerceAtLeast(1)

    private fun faded(): GifResult? {
        var perFrame = sample(fadedLoop(GOOD_SECONDS, delays[0]))
        var best: GifResult? = null
        for (round in 0 until ROUNDS) {
            val frames = budget * 0.97 / perFrame
            val delay = delays.firstOrNull { frames * it / 100 >= GOOD_SECONDS } ?: delays.firstOrNull { it >= 10 && frames * it / 100 >= MIN_GOOD_SECONDS } ?: delays.last()
            val seconds = minOf(MAX_SECONDS, frames * delay / 100)
            if (seconds < MIN_FADE_SECONDS) return best
            val from = 0.1f + 0.9f * round / ROUNDS
            try {
                val r = encode(fadedLoop(seconds, delay), delay, false, from, from + 0.9f / ROUNDS)
                if (best == null || r.seconds > best.seconds) best = r
                // well used, or as long as it gets
                if (r.bytes.size > budget * 0.85 || r.seconds > MAX_SECONDS * 0.7) return best
                val measured = r.bytes.size / (r.seconds * r.fps)
                if (measured > perFrame * 0.97) return best
                perFrame = measured * 1.02
            } catch (e: GifTooLargeException) {
                if (best != null) return best
                perFrame = maxOf(perFrame * 1.08, e.bytes * 1.03 / e.framesWritten.coerceAtLeast(1))
            }
        }
        return best
    }

    private fun fadedLoop(seconds: Double, delay: Int): GifLoop {
        val length = GifLoop.fadeLength(source, seconds * source.speed)
        val n = frames(length, delay)
        val fade = (minOf(FADE_SECONDS, length / source.speed / 4) * 100 / delay).roundToInt()
        return GifLoop(source, length, n, fade)
    }

    private class Look(val global: IntArray, val local: Boolean)

    private var look: Look? = null

    /** Bytes per frame, measured on three stretches of [loop]; also decides about the palettes. */
    private fun sample(loop: GifLoop): Double {
        val global = globalPalette(loop)
        val n = minOf(loop.frames, SAMPLE)
        val ks = (0 until n).map { j -> if (loop.frames <= SAMPLE) j else j / (SAMPLE / 3) * (loop.frames / 3) + j % (SAMPLE / 3) }
        val one = write(loop, ks, 4, Look(global, false), Int.MAX_VALUE) {}
        var chosen = Look(global, false)
        var size = one.first.size
        // own palettes cost up to 768 bytes a frame: only where the shared one is visibly off
        if (one.second > VISIBLE_ERROR) {
            val own = write(loop, ks, 4, Look(global, true), Int.MAX_VALUE) {}
            if (own.second < one.second * 0.6 && own.first.size < one.first.size * 1.3) {
                chosen = Look(global, true)
                size = own.first.size
            }
        }
        look = chosen
        progress(0.1f)
        return size.toDouble() / n
    }

    private fun globalPalette(loop: GifLoop): IntArray {
        val q = GifQuantizer()
        val buf = IntArray(source.ledCount)
        val step = maxOf(1, loop.frames / PALETTE_FRAMES)
        for (k in 0 until loop.frames step step) {
            loop.frame(k, buf)
            colors.perceived(buf)
            q.add(buf)
            progress(0.02f)
        }
        return q.palette()
    }

    private fun encode(loop: GifLoop, delay: Int, exact: Boolean, from: Float, to: Float): GifResult {
        val l = look!!.let { if (it.local) it else Look(globalPalette(loop), false) }
        val (bytes, error) = write(loop, 0 until loop.frames, delay, l, budget) { progress(from + (to - from) * it) }
        return GifResult(bytes, loop.frames * delay / 100.0, 100.0 / delay, exact, l.local, error)
    }

    /** The GIF of frames [ks] of [loop], and the mean colour error. */
    private fun write(loop: GifLoop, ks: Iterable<Int>, delay: Int, look: Look, limit: Int, report: (Float) -> Unit): Pair<ByteArray, Double> {
        val shared = if (look.local) null else Mapped(look.global)
        val writer = GifWriter(layout.width, layout.height, shared?.palette, limit)
        val buf = IntArray(source.ledCount)
        val pixels = IntArray(layout.led.size)
        // both are large and used for every frame's own palette
        val quantizer = if (look.local) GifQuantizer() else null
        val nearest = if (look.local) NearestColor(IntArray(0)) else null
        // pixels without an LED are black
        val gaps = layout.led.any { it !in buf.indices }
        var error = 0.0
        var n = 0
        for (k in ks) {
            loop.frame(k, buf)
            colors.perceived(buf)
            val m = shared ?: run {
                quantizer!!.clear()
                quantizer.add(buf)
                if (gaps) quantizer.add(intArrayOf(0))
                val own = quantizer.palette()
                nearest!!.reset(own)
                Mapped(own, nearest)
            }
            for (i in pixels.indices) pixels[i] = m.index(layout.led[i].let { if (it in buf.indices) buf[it] else 0 })
            error += m.error(buf)
            writer.add(pixels, delay, m.palette)
            n++
            report(n.toFloat() / loop.frames)
        }
        return writer.finish() to error / n
    }

    /** A palette of perceived colours as it is written, without the entries that become the same. */
    private inner class Mapped(private val perceived: IntArray, private val nearest: NearestColor = NearestColor(perceived)) {
        private val written: List<Int> = perceived.map(colors::device)
        private val unique = written.distinct()
        private val slot = IntArray(perceived.size) { unique.indexOf(written[it]) }
        val palette = GifPalette(unique.toIntArray())

        fun index(c: Int): Int = slot[nearest.index(c)]

        fun error(frame: IntArray): Double = GifLoop.rms(frame, IntArray(frame.size) { perceived[nearest.index(frame[it])] })
    }

    companion object {
        const val MAX_SECONDS = 120.0
        const val GOOD_SECONDS = 20.0
        const val MIN_GOOD_SECONDS = 8.0
        const val MIN_FADE_SECONDS = 3.0
        const val MIN_LOOP_SECONDS = 2.0
        const val FADE_SECONDS = 1.5

        /** The longest frame (hundredths of a second) that still looks like movement. */
        const val SMOOTH_DELAY = 10

        /** Above this many LEDs at most 20 instead of 25 frames a second. */
        const val MANY_LEDS = 1000

        /** Mean colour error (0..255) from which palettes per frame are tried. */
        const val VISIBLE_ERROR = 3.0

        private const val SAMPLE = 24
        private const val PALETTE_FRAMES = 200
        private const val ROUNDS = 4
    }
}
