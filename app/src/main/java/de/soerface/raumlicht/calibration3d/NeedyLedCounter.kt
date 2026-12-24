package de.soerface.raumlicht.calibration3d

import de.soerface.raumlicht.calibration.GrayImage
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Thresholds of [NeedyLedCounter], in luma units (0..255) of the half-resolution image. */
data class NeedyCounterConfig(
    /** The count is over the frames of the last [windowMillis] (statuses blink and pulse). */
    val windowMillis: Long = 1_000,
    /** Frames closer together than this are skipped (enough to see a 2 Hz blink). */
    val minIntervalMillis: Long = 60,
    /** Frames are box-downscaled by this factor first. */
    val downscale: Int = 2,
    /** [NeedyLedCounter.Mode.VARYING]: a needy LED changes at least this much within the window. */
    val minRange: Float = 35f,
    /** A spot must stand out by this much against a ring of [ringRadius] px around it ... */
    val minContrast: Float = 25f,
    /** ... and by this fraction of its own value (a compact spot, not a large bright area). */
    val compactFraction: Float = 0.4f,
    val ringRadius: Int = 3,
    /** Peaks closer than this (px, downscaled) to a stronger one are the same LED (glow halos). */
    val mergeRadius: Float = 2.2f,
    /** A needy LED is this bright (luma) at least once in the window. */
    val minPeak: Float = 60f,
)

/**
 * Counts the LEDs that "need work" in the live preview of the 3D walk (docs/3d-mapping.md):
 * between captures the strip blinks red (unseen) and pulses amber (one view), while located LEDs
 * are dim green and steady. So a needy LED is a small spot whose brightness **changes** over the
 * last second ([Mode.VARYING]: peaks in max − min over the window), which also ignores lamps,
 * windows and other static bright things. Before the first view all LEDs are steady dim white,
 * so [Mode.BRIGHT] counts small bright spots in the max over the window instead.
 *
 * Moving the camera smears edges into the range image: call [reset] when the phone moves.
 * Not thread-safe; plain Kotlin.
 */
class NeedyLedCounter(private val config: NeedyCounterConfig = NeedyCounterConfig()) {
    enum class Mode { VARYING, BRIGHT }

    private class Frame(val timeNanos: Long, val data: FloatArray)

    private val frames = ArrayDeque<Frame>()
    private var width = 0
    private var height = 0

    var mode: Mode = Mode.VARYING
        set(value) {
            if (field != value) reset()
            field = value
        }

    /** The last count (also returned by [add]). */
    var count: Int = 0
        private set

    /** Positions (downscaled px) of the counted spots, for tests and debugging. */
    var spots: List<Pair<Int, Int>> = emptyList()
        private set

    /** Time covered by the frames in the window, ms. */
    val coveredMillis: Long get() = if (frames.size < 2) 0 else (frames.last().timeNanos - frames.first().timeNanos) / 1_000_000

    fun reset() {
        frames.clear()
        count = 0
        spots = emptyList()
    }

    /** Adds a preview frame taken at [timeNanos] and returns the current count. */
    fun add(image: GrayImage, timeNanos: Long): Int {
        val last = frames.lastOrNull()
        if (last != null && timeNanos - last.timeNanos < config.minIntervalMillis * 1_000_000 && timeNanos >= last.timeNanos) return count
        val f = config.downscale.coerceAtLeast(1)
        val w = image.width / f
        val h = image.height / f
        if (w != width || h != height || (last != null && timeNanos < last.timeNanos)) {
            frames.clear()
            width = w
            height = h
        }
        frames.addLast(Frame(timeNanos, downscale(image, f, w, h)))
        while (frames.size > 1 && frames.first().timeNanos < timeNanos - config.windowMillis * 1_000_000) frames.removeFirst()
        count = countSpots()
        return count
    }

    private fun downscale(image: GrayImage, f: Int, w: Int, h: Int): FloatArray {
        if (f == 1) return image.data.copyOf()
        val out = FloatArray(w * h)
        val src = image.data
        val sw = image.width
        val inv = 1f / (f * f)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            for (yy in 0 until f) {
                val row = (y * f + yy) * sw + x * f
                for (xx in 0 until f) s += src[row + xx]
            }
            out[y * w + x] = s * inv
        }
        return out
    }

    private fun countSpots(): Int {
        val w = width
        val h = height
        val n = w * h
        val hi = FloatArray(n) { -1f }
        val lo = FloatArray(n) { 1e9f }
        for (fr in frames) {
            val d = fr.data
            for (k in 0 until n) {
                val v = d[k]
                if (v > hi[k]) hi[k] = v
                if (v < lo[k]) lo[k] = v
            }
        }
        val value = if (mode == Mode.VARYING) FloatArray(n) { hi[it] - lo[it] } else hi
        val threshold = if (mode == Mode.VARYING) config.minRange else config.minContrast
        val r = config.ringRadius
        val ring = (0 until 8).map { k ->
            val a = k * Math.PI / 4
            (r * cos(a)).roundToInt() to (r * sin(a)).roundToInt()
        }
        class Peak(val x: Int, val y: Int, val v: Float)
        val peaks = ArrayList<Peak>()
        val b = r + 1
        for (y in b until h - b) for (x in b until w - b) {
            val k = y * w + x
            val v = value[k]
            if (v < threshold) continue
            // local maximum; on plateaus only the first pixel in scan order counts
            if (!(v > value[k - w - 1] && v > value[k - w] && v > value[k - w + 1] && v > value[k - 1] &&
                    v >= value[k + 1] && v >= value[k + w - 1] && v >= value[k + w] && v >= value[k + w + 1])
            ) continue
            // against the third-brightest ring pixel (an edge crosses the ring twice, a glowing
            // strip neighbour once more), in the range and, while varying, in the max image too:
            // camera shake makes every edge of a bright area "vary", but such areas are not
            // small bright spots
            val rv = FloatArray(ring.size) { i -> value[k + ring[i].second * w + ring[i].first] }
            rv.sortDescending()
            val contrast = v - rv[2]
            if (hi[k] < config.minPeak) continue
            if (mode == Mode.VARYING) {
                val rh = FloatArray(ring.size) { i -> hi[k + ring[i].second * w + ring[i].first] }
                rh.sortDescending()
                if (hi[k] - rh[2] < config.compactFraction * hi[k]) continue
            }
            if (contrast < config.minContrast || contrast < config.compactFraction * v) continue
            peaks += Peak(x, y, v)
        }
        peaks.sortByDescending { it.v }
        val accepted = ArrayList<Peak>()
        val m2 = config.mergeRadius * config.mergeRadius
        for (p in peaks) {
            if (accepted.none { val dx = (it.x - p.x).toFloat(); val dy = (it.y - p.y).toFloat(); dx * dx + dy * dy <= m2 }) accepted += p
        }
        spots = accepted.map { it.x to it.y }
        return accepted.size
    }
}
