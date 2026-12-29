package de.soerface.raumlicht.export

/**
 * Finds the up to [GifPalette.MAX] colours that represent an animation best: a histogram of the
 * colours it really shows (6 bits per channel, each bin with its mean), split where the error is
 * largest (median cut by variance), then refined by k-means. Rare colours count more than their
 * share (square root of the count), so that a small bright light keeps its colour next to a large
 * dark surface. Black stays exactly black: LEDs that are off must not glow.
 *
 * About 7 MB large: for many palettes use one with [clear].
 *
 * No dithering: neighbouring LEDs are single visible points, the pattern would show as noise.
 */
class GifQuantizer {
    private val count = IntArray(BINS)
    private val sumR = LongArray(BINS)
    private val sumG = LongArray(BINS)
    private val sumB = LongArray(BINS)
    private var black = false

    /** The bins with a count, in the order they came. */
    private var used = IntArray(1024)
    private var usedCount = 0

    /** Forgets all colours. */
    fun clear() {
        for (k in 0 until usedCount) {
            val b = used[k]
            count[b] = 0
            sumR[b] = 0
            sumG[b] = 0
            sumB[b] = 0
        }
        usedCount = 0
        black = false
    }

    fun add(colors: IntArray) {
        for (c in colors) {
            if (c == 0) {
                black = true
                continue
            }
            val b = bin(c)
            if (count[b]++ == 0) {
                if (usedCount == used.size) used = used.copyOf(usedCount * 2)
                used[usedCount++] = b
            }
            sumR[b] += ((c shr 16) and 0xFF).toLong()
            sumG[b] += ((c shr 8) and 0xFF).toLong()
            sumB[b] += (c and 0xFF).toLong()
        }
    }

    /** The palette, at most [max] colours. */
    fun palette(max: Int = GifPalette.MAX): IntArray {
        val used = used.copyOf(usedCount).also { it.sort() }
        val room = if (black) max - 1 else max
        val n = used.size
        val ch = Array(3) { FloatArray(n) }
        val weight = FloatArray(n)
        used.forEachIndexed { k, b ->
            ch[0][k] = sumR[b].toFloat() / count[b]
            ch[1][k] = sumG[b].toFloat() / count[b]
            ch[2][k] = sumB[b].toFloat() / count[b]
            weight[k] = kotlin.math.sqrt(count[b].toFloat())
        }
        val centres = if (n <= room) Array(n) { k -> FloatArray(3) { ch[it][k] } } else refine(ch, weight, split(ch, weight, room))
        val colors = centres.map { pack(it) }.toMutableList()
        if (black || colors.isEmpty()) colors.add(0, 0)
        return colors.distinct().toIntArray()
    }

    private class Box(val items: IntArray, val error: Float, val axis: Int, val mean: FloatArray)

    private fun box(ch: Array<FloatArray>, w: FloatArray, items: IntArray): Box {
        val mean = FloatArray(3)
        val variance = FloatArray(3)
        var total = 0f
        for (k in items) total += w[k]
        for (a in 0..2) {
            var s = 0.0
            for (k in items) s += w[k] * ch[a][k]
            mean[a] = (s / total).toFloat()
            var v = 0.0
            for (k in items) v += w[k] * (ch[a][k] - mean[a]) * (ch[a][k] - mean[a])
            variance[a] = v.toFloat() * WEIGHTS[a]
        }
        val axis = (0..2).maxByOrNull { variance[it] }!!
        return Box(items, if (items.size < 2) 0f else variance.sum(), axis, mean)
    }

    private fun split(ch: Array<FloatArray>, w: FloatArray, k: Int): Array<FloatArray> {
        val boxes = arrayListOf(box(ch, w, IntArray(w.size) { it }))
        while (boxes.size < k) {
            val at = boxes.indices.maxByOrNull { boxes[it].error }!!
            val b = boxes[at]
            if (b.error <= 0f) break
            val (lo, hi) = b.items.partition { ch[b.axis][it] <= b.mean[b.axis] }
            if (lo.isEmpty() || hi.isEmpty()) break
            boxes[at] = box(ch, w, lo.toIntArray())
            boxes.add(box(ch, w, hi.toIntArray()))
        }
        return Array(boxes.size) { boxes[it].mean }
    }

    private fun refine(ch: Array<FloatArray>, w: FloatArray, centres: Array<FloatArray>): Array<FloatArray> {
        repeat(ROUNDS) {
            val sum = Array(centres.size) { FloatArray(3) }
            val total = FloatArray(centres.size)
            for (k in w.indices) {
                var best = 0
                var bestD = Float.MAX_VALUE
                for (c in centres.indices) {
                    val m = centres[c]
                    val dr = ch[0][k] - m[0]
                    val dg = ch[1][k] - m[1]
                    val db = ch[2][k] - m[2]
                    val d = WEIGHTS[0] * dr * dr + WEIGHTS[1] * dg * dg + WEIGHTS[2] * db * db
                    if (d < bestD) {
                        bestD = d
                        best = c
                    }
                }
                for (a in 0..2) sum[best][a] += w[k] * ch[a][k]
                total[best] += w[k]
            }
            for (c in centres.indices) if (total[c] > 0f) for (a in 0..2) centres[c][a] = sum[c][a] / total[c]
        }
        return centres
    }

    private fun pack(c: FloatArray): Int =
        ((c[0] + 0.5f).toInt().coerceIn(0, 255) shl 16) or ((c[1] + 0.5f).toInt().coerceIn(0, 255) shl 8) or (c[2] + 0.5f).toInt().coerceIn(0, 255)

    private fun bin(c: Int): Int = ((c shr 18) and 0x3F shl 12) or ((c shr 10) and 0x3F shl 6) or ((c shr 2) and 0x3F)

    companion object {
        private const val BINS = 1 shl 18
        private const val ROUNDS = 4

        /** How much an error in red, green and blue counts. */
        internal val WEIGHTS = floatArrayOf(2f, 4f, 3f)
    }
}

/** Looks up the nearest of [colors] for a colour (with a cache: animations repeat colours a lot). */
class NearestColor(private var colors: IntArray) {
    private val keys = IntArray(CACHE) { -1 }
    private val values = IntArray(CACHE)

    /** Starts over with other colours. */
    fun reset(colors: IntArray) {
        this.colors = colors
        keys.fill(-1)
    }

    fun index(c: Int): Int {
        val h = (c * -1640531535) ushr (32 - CACHE_BITS)
        if (keys[h] == c) return values[h]
        var best = 0
        var bestD = Int.MAX_VALUE
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        for (i in colors.indices) {
            val p = colors[i]
            val dr = r - ((p shr 16) and 0xFF)
            val dg = g - ((p shr 8) and 0xFF)
            val db = b - (p and 0xFF)
            val d = 2 * dr * dr + 4 * dg * dg + 3 * db * db
            if (d < bestD) {
                bestD = d
                best = i
            }
        }
        keys[h] = c
        values[h] = best
        return best
    }

    private companion object {
        const val CACHE_BITS = 15
        const val CACHE = 1 shl CACHE_BITS
    }
}
