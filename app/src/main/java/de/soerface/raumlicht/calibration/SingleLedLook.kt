package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
import de.soerface.raumlicht.wled.rgb
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What the single-LED look ([SingleLedLook]) shows: which missed LEDs ([targets]) light in which
 * frame ([groups]), where each can be ([regions]) and which found LEDs may serve as clock LEDs
 * ([markers], best first).
 */
class SinglePlan(
    /** The missed LEDs looked for, in priority order. */
    val targets: IntArray,
    /**
     * Where a target can be (reference pixels): within [Region.r] of a found LED near it by
     * index. Missing: it can be anywhere (no found LED on its strip); such a LED lights alone.
     */
    val regions: Map<Int, Region>,
    /** LEDs lit together in one frame: a single LED, or a few whose [regions] are far apart and that are far apart along the strip. */
    val groups: List<IntArray>,
    /** Found LEDs that can be lit as the clock ([SingleLedLook]), best first (at least 3). */
    val markers: IntArray,
) {
    /** A disc in reference pixels. */
    data class Region(val x: Float, val y: Float, val r: Float)

    companion object {
        /** Targets of a group keep at least this many LEDs apart along the strip. */
        const val MIN_INDEX_GAP = 8
        /** A target whose region is wider than this many spacings lights alone. */
        const val MAX_GROUP_REGION = 5f
        /** A clock candidate is isolated without other found LEDs (beyond its direct neighbours) within this many spacings. */
        const val ISOLATION = 2f

        /**
         * How crowded each of [pool] is: other found LEDs (not its direct neighbours by index)
         * within [ISOLATION] spacings, plus one if the capture was unsure of it (confidence below
         * 0.5). 0: isolated.
         */
        fun crowding(leds: List<DetectedLed>, found: BooleanArray, pool: List<Int>, spacing: Float): Map<Int, Int> = pool.associateWith { i ->
            val r = ISOLATION * spacing
            leds.indices.count { j -> found[j] && abs(j - i) > 1 && hypot(leds[j].x - leds[i].x, leds[j].y - leds[i].y) < r } +
                if (leds[i].confidence < 0.5f) 1 else 0
        }

        /** Clock LEDs: up to this many candidates are lit in the clock reference frame. */
        const val MARKER_CANDIDATES = 6

        /**
         * Null if there is nothing to look for (nothing missed, or fewer than 3 found LEDs for
         * the clock). The targets: missed LEDs as [RefinePlan] chooses them, with the limits of
         * [RefineMode.SINGLE] ([RefineConfig.singleMaxGap], [RefineConfig.singleBeyondEnds],
         * [RefineConfig.singleMaxLeds]).
         */
        fun of(leds: List<DetectedLed>, spacingPx: Float, stripBreaks: List<Int>, config: RefineConfig): SinglePlan? {
            if (spacingPx <= 0f) return null
            val found = BooleanArray(leds.size) { !leds[it].estimated }
            if (found.count { it } < 3) return null
            val targets = RefinePlan.choose(leds, stripBreaks, config.singleMaxGap, config.singleBeyondEnds, config.singleMaxLeds, config.only, config.preferred)
            if (targets.isEmpty()) return null
            val regions = HashMap<Int, Region>()
            for (t in targets) region(leds, found, stripBreaks, t, spacingPx)?.let { regions[t] = it }
            // where the strip lies over itself (a coil), the found LEDs say little about where a
            // missed one is: one at a time
            val groups = group(targets, regions, spacingPx, if (overlapping(leds, spacingPx)) 1 else config.singleGroup)
            val markers = markers(leds, found, targets, regions, spacingPx)
            if (markers.size < 3) return null
            return SinglePlan(targets.toIntArray(), regions, groups, markers)
        }

        /**
         * The strip lies over itself in the picture (a coil, a bundle): at least
         * [OVERLAP_FRACTION] of the found LEDs have a found LED within a spacing that is not their
         * neighbour along the strip (more than 3 LEDs away).
         */
        fun overlapping(leds: List<DetectedLed>, spacing: Float): Boolean {
            val f = leds.filter { !it.estimated }
            if (f.isEmpty()) return false
            val n = f.count { a -> f.any { b -> abs(a.index - b.index) > 3 && hypot(a.x - b.x, a.y - b.y) < spacing } }
            return n >= OVERLAP_FRACTION * f.size
        }

        const val OVERLAP_FRACTION = 0.1f

        /**
         * Where missed LED [i] can be: around its nearest found neighbour by index on its strip
         * (d LEDs away), within (1.3 d + 1) spacings (perspective and curvature make the step
         * vary, the projection only shortens it). The smaller of the two discs (below, above).
         */
        fun region(leds: List<DetectedLed>, found: BooleanArray, stripBreaks: List<Int>, i: Int, spacing: Float): Region? {
            val n = leds.size
            val start = stripBreaks.filter { it in 1..i }.maxOrNull() ?: 0
            val end = stripBreaks.filter { it in (i + 1) until n }.minOrNull() ?: n
            val below = (i - 1 downTo start).firstOrNull { found[it] }
            val above = (i + 1 until end).firstOrNull { found[it] }
            return listOfNotNull(below, above).map { j ->
                Region(leds[j].x, leds[j].y, (1.3f * abs(i - j) + 1f) * spacing)
            }.minByOrNull { it.r }
        }

        /**
         * Frames: greedily, each target (in order) with later ones that cannot be confused with it:
         * both have narrow regions ([MAX_GROUP_REGION] spacings), the regions keep 2 spacings
         * apart and the LEDs [MIN_INDEX_GAP] apart along the strip; at most [maxGroup] per frame.
         */
        fun group(targets: List<Int>, regions: Map<Int, Region>, spacing: Float, maxGroup: Int): List<IntArray> {
            fun narrow(t: Int) = regions[t]?.let { it.r <= MAX_GROUP_REGION * spacing } == true
            val done = HashSet<Int>()
            val out = ArrayList<IntArray>()
            for (t in targets) {
                if (t in done) continue
                done += t
                val g = arrayListOf(t)
                if (narrow(t)) {
                    for (u in targets) {
                        if (g.size >= maxGroup) break
                        if (u in done || !narrow(u)) continue
                        val ru = regions.getValue(u)
                        val fits = g.all { m ->
                            val rm = regions.getValue(m)
                            abs(u - m) >= MIN_INDEX_GAP && hypot(ru.x - rm.x, ru.y - rm.y) > ru.r + rm.r + 2f * spacing
                        }
                        if (fits) {
                            g += u
                            done += u
                        }
                    }
                }
                out += g.sorted().toIntArray()
            }
            return out
        }

        /**
         * Clock LED candidates: found LEDs not next to a target (2 LEDs by index), isolated first
         * (fewest other found LEDs within [ISOLATION] spacings, beyond its direct neighbours, and
         * found with confidence: where the capture's position is its own, not pulled by a
         * neighbour's glow, which in a coil made them disagree, #6), as far from the targets'
         * regions as possible and spread out (farthest point sampling, at least 4 spacings apart,
         * less if the strip is small), at most [MARKER_CANDIDATES].
         */
        fun markers(leds: List<DetectedLed>, found: BooleanArray, targets: List<Int>, regions: Map<Int, Region>, spacing: Float): IntArray {
            val near = targets.flatMap { (it - 2)..(it + 2) }.toSet()
            val pool = leds.indices.filter { found[it] && it !in near }
            if (pool.size < 3) return IntArray(0)
            fun clearance(i: Int): Float = targets.minOfOrNull { t ->
                val r = regions[t]
                if (r != null) hypot(leds[i].x - r.x, leds[i].y - r.y) - r.r
                else hypot(leds[i].x - leds[t].x, leds[i].y - leds[t].y) - 3f * spacing
            } ?: Float.MAX_VALUE
            val score = pool.associateWith { clearance(it) }
            val crowd = crowding(leds, found, pool, spacing)
            for (apart in floatArrayOf(4f, 2.5f, 1.5f)) {
                val out = ArrayList<Int>()
                val least = pool.minOf { crowd.getValue(it) }
                out += pool.filter { crowd.getValue(it) == least }.maxBy { score.getValue(it) }
                while (out.size < MARKER_CANDIDATES) {
                    val fits = pool.filter { i -> i !in out && out.all { o -> hypot(leds[i].x - leds[o].x, leds[i].y - leds[o].y) >= apart * spacing } }
                    if (fits.isEmpty()) break
                    val l = fits.minOf { crowd.getValue(it) }
                    out += fits.filter { crowd.getValue(it) == l }
                        .maxBy { i -> min(score.getValue(i), out.minOf { o -> hypot(leds[i].x - leds[o].x, leds[i].y - leds[o].y) }) }
                }
                if (out.size >= 3) return out.toIntArray()
            }
            return IntArray(0)
        }

        /**
         * The order of the frames once the three clock LEDs are known ([clock]: their positions,
         * reference pixels): frame k lights clock LED k mod 3, and a target close to another clock
         * LED would light it up too (the frame would look like a mix of two). So each frame takes
         * the first group none of whose targets is near a clock LED that is off in it; if none
         * fits, the first group. [first]: the clock phase of the first frame.
         */
        fun order(groups: List<IntArray>, regions: Map<Int, Region>, leds: List<DetectedLed>, clock: List<Pair<Float, Float>>, spacing: Float, first: Int = 0): List<IntArray> {
            val influence = 1.5f * spacing
            fun nearClock(t: Int, c: Int): Boolean {
                val (cx, cy) = clock[c]
                val r = regions[t]
                return if (r != null) hypot(cx - r.x, cy - r.y) <= r.r + influence
                else hypot(cx - leds[t].x, cy - leds[t].y) <= 3f * spacing
            }
            val left = groups.toMutableList()
            val out = ArrayList<IntArray>()
            var k = first
            while (left.isNotEmpty()) {
                val phase = k % clock.size
                val pick = left.firstOrNull { g -> g.all { t -> clock.indices.none { c -> c != phase && nearClock(t, c) } } } ?: left.first()
                left.remove(pick)
                out += pick
                k++
            }
            return out
        }
    }
}

/**
 * Finding lit LEDs in a frame against a dark one (pure, for [SingleLedLook]). The difference
 * frame minus dark is taken at an integer offset ([dx], [dy]: how far the view moved since the dark
 * frame), minus the known glow of the clock LEDs as bright as they showed; a 3x3 mean smooths it.
 */
object SingleLedDetector {
    /** The glow of a LED as it showed in a reference difference: pixel indices and values (reference frame coordinates). */
    class Patch(val pixels: IntArray, val values: FloatArray)

    /** A disc in the frame's pixels. */
    class Region(val x: Float, val y: Float, val r: Float)

    /**
     * A lit LED: position in the frame's pixels (its bright core), its peak (3x3 mean above dark)
     * and [halo]: how far the centroid of its whole glow lies from the core (px), a reflection on
     * one side pulls it away.
     */
    class Blob(val x: Float, val y: Float, val peak: Float, val halo: Float = 0f)

    sealed interface Single {
        data class Found(val blob: Blob) : Single
        /** Another spot nearly as bright: which one is the LED cannot be told. */
        data object Ambiguous : Single
        data object Dark : Single
    }

    /** Frame minus dark (at offset dx, dy) minus each glow times its weight, 3x3 mean. */
    fun difference(frame: GrayImage, dark: GrayImage, dx: Int, dy: Int, glows: List<Pair<Patch, Float>> = emptyList()): GrayImage {
        val w = frame.width
        val h = frame.height
        val d = GrayImage(w, h)
        for (y in 0 until h) {
            val sy = (y - dy).coerceIn(0, h - 1)
            for (x in 0 until w) {
                val sx = (x - dx).coerceIn(0, w - 1)
                d.data[y * w + x] = frame.data[y * w + x] - dark.data[sy * w + sx]
            }
        }
        for ((glow, weight) in glows) {
            if (weight == 0f) continue
            for (k in glow.pixels.indices) {
                val p = glow.pixels[k]
                val x = p % w + dx
                val y = p / w + dy
                if (x in 0 until w && y in 0 until h) d.data[y * w + x] -= weight * glow.values[k]
            }
        }
        return box3(d)
    }

    fun box3(img: GrayImage): GrayImage {
        val w = img.width
        val h = img.height
        val out = GrayImage(w, h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            var n = 0
            for (yy in max(0, y - 1)..min(h - 1, y + 1)) for (xx in max(0, x - 1)..min(w - 1, x + 1)) {
                s += img.data[yy * w + xx]
                n++
            }
            out.data[y * w + x] = s / n
        }
        return out
    }

    /**
     * The one lit LED in [diff] (from [difference]): its brightest spot above [threshold],
     * refined to the centroid of its core ([centroid]); [Single.Ambiguous] if a spot at least
     * [AMBIGUOUS] as bright lies more than 2 spacings away (a reflection, a LED that should be
     * dark, or what is left of the background where the view moved), except in [ignore] (the lit
     * clock LED: its glow was taken out, but its noise is stronger than the background's).
     */
    fun single(diff: GrayImage, threshold: Float, spacing: Float, ignore: Region? = null): Single {
        var best = -1
        var peak = threshold
        for (p in diff.data.indices) if (diff.data[p] > peak) {
            peak = diff.data[p]
            best = p
        }
        if (best < 0) return Single.Dark
        val w = diff.width
        val c = centroid(diff, (best % w).toFloat(), (best / w).toFloat(), spacing, threshold) ?: return Single.Dark
        val apart = max(4f, 2f * spacing)
        val bar = AMBIGUOUS * c.peak
        for (p in diff.data.indices) {
            if (diff.data[p] < bar) continue
            val x = p % w
            val y = p / w
            if (ignore != null && hypot(x - ignore.x, y - ignore.y) <= ignore.r) continue
            if (hypot(x - c.x, y - c.y) > apart) return Single.Ambiguous
        }
        return Single.Found(c)
    }

    /** The lit LED near ([x], [y]) within [radius], or null if nothing there is above [threshold]. */
    fun near(diff: GrayImage, x: Float, y: Float, radius: Float, threshold: Float, spacing: Float): Blob? {
        val w = diff.width
        var best = -1
        var peak = threshold
        val r2 = radius * radius
        for (yy in max(0, (y - radius).toInt())..min(diff.height - 1, (y + radius).toInt() + 1)) {
            for (xx in max(0, (x - radius).toInt())..min(w - 1, (x + radius).toInt() + 1)) {
                val dx = xx - x
                val dy = yy - y
                if (dx * dx + dy * dy > r2) continue
                val v = diff.data[yy * w + xx]
                if (v > peak) {
                    peak = v
                    best = yy * w + xx
                }
            }
        }
        if (best < 0) return null
        return centroid(diff, (best % w).toFloat(), (best / w).toFloat(), spacing, threshold)
    }

    /**
     * The LED at the brightest pixel ([x], [y]): the weighted centroid of its core, the pixels
     * above [CORE_LEVEL] of the peak within [CORE_RADIUS] spacings of it. Not of its whole glow:
     * a reflection beside the LED (on the strip, its backing, a wall) widens the glow on one side
     * and would pull the position outwards (anselm, #6). [Blob.halo]: how far the whole glow's
     * centroid lies from the core.
     */
    fun centroid(diff: GrayImage, x: Float, y: Float, spacing: Float, threshold: Float): Blob? {
        val w = diff.width
        val px = x.roundToInt().coerceIn(0, w - 1)
        val py = y.roundToInt().coerceIn(0, diff.height - 1)
        val peak = diff.data[py * w + px]
        if (peak <= threshold) return null
        val radius = max(1.5f, CORE_RADIUS * spacing)
        val t = max(CORE_LEVEL * peak, threshold)
        var sw = 0f
        var sx = 0f
        var sy = 0f
        val r = ceil(radius).toInt()
        for (yy in max(0, py - r)..min(diff.height - 1, py + r)) for (xx in max(0, px - r)..min(w - 1, px + r)) {
            if (hypot((xx - px).toFloat(), (yy - py).toFloat()) > radius) continue
            val v = diff.data[yy * w + xx] - t
            if (v <= 0f) continue
            sw += v
            sx += v * xx
            sy += v * yy
        }
        val cx = if (sw > 0f) sx / sw else px.toFloat()
        val cy = if (sw > 0f) sy / sw else py.toFloat()
        // the whole glow around it, down to the noise
        val hr = max(2f, HALO_RADIUS * spacing)
        val hri = ceil(hr).toInt()
        var hw = 0f
        var hx = 0f
        var hy = 0f
        for (yy in max(0, py - hri)..min(diff.height - 1, py + hri)) for (xx in max(0, px - hri)..min(w - 1, px + hri)) {
            if (hypot(xx - cx, yy - cy) > hr) continue
            val v = diff.data[yy * w + xx] - threshold
            if (v <= 0f) continue
            hw += v
            hx += v * xx
            hy += v * yy
        }
        val halo = if (hw > 0f) hypot(hx / hw - cx, hy / hw - cy) else 0f
        return Blob(cx, cy, peak, halo)
    }

    /** The core of a LED's spot: pixels within this many spacings of its brightest one ... */
    const val CORE_RADIUS = 0.5f
    /** ... and above this fraction of its peak. */
    const val CORE_LEVEL = 0.65f
    /** The whole glow, for [Blob.halo]: within this many spacings. */
    const val HALO_RADIUS = 1.5f
    /** A glow whose centroid lies this many spacings (at least 1.5 px) from the core is flagged (a reflection beside the LED?). */
    const val HALO_FLAG = 0.33f

    /** A second spot at least this bright (relative) makes a single LED ambiguous. */
    const val AMBIGUOUS = 0.5f
}

/**
 * The single-LED look for missed LEDs (issue #6): only the LEDs the capture missed light, one at a
 * time, or a few at once that cannot be confused ([SinglePlan.group]), each frame against a dark
 * one. That needs no code: whatever lights up in a frame is that LED, even where LEDs overlap in
 * the picture (a coiled strip), where the Gray code of the capture and of [RefineMissing] mixes
 * the codes of neighbouring LEDs.
 *
 * Sequence: all off (the dark frame; the first change of the found LEDs also shows that the strip
 * follows), the clock candidates on (where they are now against where the capture saw them: the
 * shift since the capture; a turned phone makes them disagree and nothing is merged), then one
 * frame per group, each held for about three camera frames ([holdNanos]) without waiting for the
 * camera: three found LEDs far from the missed ones are a clock, frame k lights clock LED k mod 3.
 * Every camera frame is read by the clock: one clock LED clearly on and the others off is a clean
 * frame of the frame whose phase that is; a change of phase is the next frame (or the one after,
 * if one was not seen cleanly). So the stream and camera latency, and its jitter, need not be
 * known, and a missed LED costs about 0.1 s (30 fps), not a round trip. The lit clock LED also
 * measures the drift of the view while the look runs. Frames the camera never showed cleanly are
 * shown again once.
 */
class SingleLedLook(
    private val output: LedOutput,
    private val source: FrameSource,
    private val calibration: CalibrationConfig,
    private val clock: () -> Long = System::nanoTime,
    /** Several devices: the largest time between the first and the last showing a pattern. */
    private val deviceSpreadNanos: Long = 0,
    /** The gyroscope: whether the phone turned since the capture, independent of the clock LEDs. */
    private val motion: MotionProbe? = null,
    private val motionConfig: MotionConfig = MotionConfig(),
    /** When the capture took its last frame ([clock] time), null if unknown. */
    private val captureEndNanos: Long? = null,
) {
    private val config = calibration.refine

    /** For the details: the clock LEDs used, how far they disagreed, what the gyroscope said. */
    private var clockNote: String? = null

    /** The gyroscope since the capture: roll (degrees), image shift (px) over [seconds]. */
    private class GyroCheck(val rollDegrees: Float, val shiftPx: Float, val seconds: Float, val sinceCapture: Boolean)

    companion object {
        /** Found neighbours at most this far apart by index: a LED between them must lie between them. */
        const val BETWEEN_GAP = 4

        /**
         * Whether a LED found at ([x], [y]) fits the strip ([below], [above]: its nearest found
         * neighbours by index on its strip, null if none). Near at least one of them (2.5
         * spacings per LED between, plus one; the spacing there, where the strip runs looser
         * than the median, e.g. its loose end around a reel); one is enough, since in a coil a
         * found neighbour may itself be misplaced. And if both are close by index
         * ([BETWEEN_GAP]) and agree with each other, between them: its distances to both add up
         * to at most 1.3 times theirs plus half a spacing (an ellipse around the two). A
         * reflection beside the strip, on the surface it lies on, is outside that.
         */
        internal fun fitsNeighbours(leds: List<DetectedLed>, i: Int, x: Float, y: Float, below: Int?, above: Int?, spacing: Float): Boolean {
            fun dist(j: Int) = hypot(x - leds[j].x, y - leds[j].y)
            // the spacing at a found LED [j], to its next found one away from i
            fun local(j: Int, away: Int): Float {
                var k = j + away
                while (k in leds.indices && abs(k - j) <= 3) {
                    if (!leds[k].estimated) return (hypot(leds[k].x - leds[j].x, leds[k].y - leds[j].y) / abs(k - j)).coerceIn(spacing, 6f * spacing)
                    k += away
                }
                return spacing
            }
            val sides = listOfNotNull(below?.let { it to local(it, -1) }, above?.let { it to local(it, 1) })
            if (sides.isEmpty()) return true
            if (sides.none { (j, sp) -> dist(j) <= abs(j - i) * sp * 2.5f + sp }) return false
            if (below == null || above == null || above - below > BETWEEN_GAP) return true
            val sp = max(sides[0].second, sides[1].second)
            val base = hypot(leds[above].x - leds[below].x, leds[above].y - leds[below].y)
            // the neighbours themselves do not fit together (one of them misplaced): the one-side rule
            if (base > (above - below) * sp * 2.5f) return true
            return dist(below) + dist(above) <= 1.3f * max(base, (above - below) * 0.5f * sp) + 0.5f * sp
        }

        /** Frames shown at most for [leds] missed LEDs: dark, clock, one per LED, the end, and a second chance for a quarter of them. */
        fun maxFrames(leds: Int): Int = 2 + leds + 1 + retryBudget(leds) + 1

        private fun retryBudget(leds: Int): Int = (leds + 3) / 4

        /** A frame is held at least this long, and at least [HOLD_CAMERA_FRAMES] camera frames. */
        const val MIN_HOLD_NANOS = 90_000_000L
        const val HOLD_CAMERA_FRAMES = 3
        /** Clock LED readings: on above this fraction of its own brightness, off below [OFF]. */
        const val ON = 0.7f
        const val OFF = 0.2f
        private const val WAIT_MARGIN_NANOS = 40_000_000L
        /** The clock LEDs agree on the shift within this much (px; or [CLOCK_SPREAD_SPACINGS], whichever is more). */
        const val MAX_CLOCK_SPREAD_PX = 3f
        const val CLOCK_SPREAD_SPACINGS = 0.25f
        /** ... but not more than this (px). */
        const val MAX_CLOCK_TOLERANCE_PX = 5f
        /** A clock candidate is looked for this many spacings around where the capture put it (less if another is closer). */
        const val CLOCK_SEARCH_SPACINGS = 1.5f
        /** The gyroscope is asked about this long before the clock frame at most (it remembers 15 s). */
        const val GYRO_WINDOW_NANOS = 14_000_000_000L
        /** The gyroscope calls the phone steady since the capture below this roll ... */
        const val STEADY_ROLL_DEGREES = 1f
        /** ... and this image shift (px; or 2 spacings). */
        const val STEADY_SHIFT_PX = 12f
        /** The gyroscope says the phone turned since the capture above this roll: stop. */
        const val TURNED_ROLL_DEGREES = 2f
        /** Without a (conclusive) gyroscope: clock LEDs whose offsets a turn by more than this explains ([clockTurn]) mean the phone turned. */
        const val MAX_CLOCK_TURN_DEGREES = 1.5f
        /** ... explains: takes out at least this fraction of what a shift alone leaves. */
        const val TURN_EXPLAINS = 0.5f

        /** The largest group of [offsets] within [tolerance] of their own mean (indices into [offsets]). */
        fun clockConsensus(offsets: List<Pair<Float, Float>>, tolerance: Float): List<Int> {
            var best: List<Int> = emptyList()
            for (c in offsets) {
                var members = offsets.indices.filter { hypot(offsets[it].first - c.first, offsets[it].second - c.second) <= tolerance }
                // centre on the group's mean, take who is within tolerance of it
                repeat(2) {
                    val mx = members.map { offsets[it].first }.average().toFloat()
                    val my = members.map { offsets[it].second }.average().toFloat()
                    members = offsets.indices.filter { hypot(offsets[it].first - mx, offsets[it].second - my) <= tolerance }
                    if (members.isEmpty()) return@repeat
                }
                if (members.size > best.size) best = members
            }
            return best
        }

        /** How far [offsets] lie from their median at most (px). */
        fun clockSpread(offsets: List<Pair<Float, Float>>): Float {
            if (offsets.isEmpty()) return 0f
            val mx = offsets.map { it.first }.sorted()[offsets.size / 2]
            val my = offsets.map { it.second }.sorted()[offsets.size / 2]
            return offsets.maxOf { hypot(it.first - mx, it.second - my) }
        }

        /**
         * Whether [offsets] of the clock LEDs at [points] look like a turn: Pair(the turn in
         * degrees, the fraction of the offsets' spread around their mean that it explains). A
         * clock LED the capture placed wrongly is off in its own direction, a turn moves all of
         * them around the centre.
         */
        fun clockTurn(points: List<Pair<Float, Float>>, offsets: List<Pair<Float, Float>>): Pair<Float, Float> {
            val deg = clockRotationDegrees(points, offsets)
            if (points.size < 3) return deg to 0f
            val a = Math.toRadians(deg.toDouble())
            val cx = points.map { it.first }.average()
            val cy = points.map { it.second }.average()
            val mx = offsets.map { it.first }.average()
            val my = offsets.map { it.second }.average()
            // what the turn alone moves each point by, about the centre
            val tx = points.map { (x, y) -> (x - cx) * kotlin.math.cos(a) - (y - cy) * kotlin.math.sin(a) - (x - cx) }
            val ty = points.map { (x, y) -> (x - cx) * kotlin.math.sin(a) + (y - cy) * kotlin.math.cos(a) - (y - cy) }
            val rx = offsets.indices.map { offsets[it].first - tx[it] }
            val ry = offsets.indices.map { offsets[it].second - ty[it] }
            val rmx = rx.average()
            val rmy = ry.average()
            val shiftOnly = offsets.sumOf { (x, y) -> (x - mx) * (x - mx) + (y - my) * (y - my) }
            val rigid = rx.indices.sumOf { (rx[it] - rmx) * (rx[it] - rmx) + (ry[it] - rmy) * (ry[it] - rmy) }
            return deg to if (shiftOnly <= 1e-6) 0f else (1.0 - rigid / shiftOnly).toFloat()
        }

        /** The rotation (degrees) that best takes [points] to [points] + [offsets] (least squares, about their centre). */
        fun clockRotationDegrees(points: List<Pair<Float, Float>>, offsets: List<Pair<Float, Float>>): Float {
            if (points.size < 2) return 0f
            val cx = points.map { it.first }.average()
            val cy = points.map { it.second }.average()
            val qx = points.indices.map { points[it].first + offsets[it].first }.average()
            val qy = points.indices.map { points[it].second + offsets[it].second }.average()
            var sin = 0.0
            var cos = 0.0
            for (k in points.indices) {
                val ax = points[k].first - cx
                val ay = points[k].second - cy
                val bx = points[k].first + offsets[k].first - qx
                val by = points[k].second + offsets[k].second - qy
                sin += ax * by - ay * bx
                cos += ax * bx + ay * by
            }
            return Math.toDegrees(kotlin.math.atan2(sin, cos)).toFloat()
        }

        /** The clock phase of a camera frame: the index of the one clock LED on, null if not clean ([levels]: each LED's brightness against its own on level). */
        fun clockPhase(levels: FloatArray): Int? {
            var on = -1
            for (i in levels.indices) {
                when {
                    levels[i] >= ON -> if (on >= 0) return null else on = i
                    levels[i] > OFF -> return null
                }
            }
            return on.takeIf { it >= 0 }
        }

        /** How far a clean camera frame of phase [p] is from showing only that frame: the other clock LEDs' light and the lit one's shortfall. */
        fun impurity(levels: FloatArray, p: Int): Float =
            levels.indices.sumOf { c -> if (c == p) max(0f, 1f - levels[c]).toDouble() else max(0f, levels[c]).toDouble() }.toFloat()

        /**
         * Which frame a camera frame belongs to: the clock went from [lastPhase] (frame [last]) to
         * [phase]: the next frame, or the one after if one was never seen cleanly.
         */
        fun advance(last: Int, lastPhase: Int, phase: Int, phases: Int = 3): Int = last + ((phase - lastPhase) % phases + phases) % phases
    }

    private class Clock(
        val leds: IntArray,
        /** Positions in the clock reference frame (current view). */
        val x: FloatArray,
        val y: FloatArray,
        /** Brightness above dark when on. */
        val on: FloatArray,
        val glow: Array<SingleLedDetector.Patch>,
    )

    private class Setup(
        val plan: SinglePlan,
        val dark: GrayImage,
        val clock: Clock,
        /** Clock reference frame against the capture (reference pixels): where the view is now. */
        val shift: Shift,
        val threshold: Float,
        val spacing: Float,
        val holdNanos: Long,
        val latencyNanos: Long,
        val targetLevel: Int,
        val markerLevel: Int,
        /** Around a clock LED its glow is taken out ([SingleLedDetector.Patch]). */
        val glowRadius: Float,
    )

    /** One frame's outcome per target: index to (x, y, peak) in reference pixels; or why not. */
    private class PassResult(val found: Map<Int, FloatArray>, val ambiguous: Set<Int>, val unseen: List<IntArray>, val shown: Int)

    private suspend fun frameAfter(t: Long): CameraFrame =
        withTimeoutOrNull(CalibrationRunner.FRAME_TIMEOUT_MILLIS) { source.frameAfter(t) } ?: throw NoCameraFramesException()

    suspend fun run(
        outcome: CaptureOutcome.Completed,
        result: CalibrationResult,
        level: Int,
        latencyNanos: Long,
        onProgress: (frame: Int, total: Int) -> Unit = { _, _ -> },
    ): RefineOutcome {
        val spacing = result.stats.medianSpacingPx
        val plan = SinglePlan.of(result.leds, spacing, calibration.stripBreaks, config) ?: run {
            val targets = RefinePlan.choose(result.leds, calibration.stripBreaks, config.singleMaxGap, config.singleBeyondEnds, config.singleMaxLeds, config.only, config.preferred)
            return RefineOutcome(
                result, 0, 0,
                message = if (targets.isEmpty()) "no missed LED to look for here" else "too few found LEDs for the clock",
                issue = RefineIssue.NOTHING_TO_LOOK_FOR,
            )
        }
        val start = clock()
        val tried = plan.targets.size
        var shown = 0
        val budget = maxFrames(config.singleMaxLeds)
        val planned = 2 + plan.groups.size + 1
        fun progress() {
            shown++
            onProgress(shown, max(planned, shown))
        }
        val setup = setUp(outcome, result, plan, level, latencyNanos, ::progress)
        if (setup.second != null) {
            return RefineOutcome(result, tried, 0, frames = shown, millis = (clock() - start) / 1e6, message = setup.second, issue = setup.third, single = true, clocks = clockNote)
        }
        val s = setup.first!!
        val clockPos = s.clock.x.indices.map { (s.clock.x[it] - s.shift.dx) to (s.clock.y[it] - s.shift.dy) }
        var groups = SinglePlan.order(plan.groups, plan.regions, result.leds, clockPos, spacing)
        val found = HashMap<Int, FloatArray>()
        val ambiguous = HashSet<Int>()
        var k = 0
        var unseen: List<IntArray> = emptyList()
        for (attempt in 0 until 2) {
            val r = pass(s, result, groups, k, ::progress)
            k += r.shown
            found += r.found
            ambiguous += r.ambiguous
            unseen = r.unseen
            if (unseen.isEmpty()) break
            // a second chance for frames the camera never showed cleanly, within the announced count
            val room = budget - shown - 1
            if (room <= 0) break
            groups = SinglePlan.order(unseen.take(room), plan.regions, result.leds, clockPos, spacing, k % 3)
        }
        // plausibility: near the nearest found LEDs by index (a reflection is not the LED)
        val decoder = CalibrationDecoder(result.leds.size, calibration)
        val leds = result.leds
        val accepted = HashMap<Int, FloatArray>()
        var outOfOrder = 0
        var haloFlagged = 0
        for ((i, c) in found) {
            val below = (i - 1 downTo 0).firstOrNull { !leds[it].estimated || !decoder.sameStrip(i, it) }?.takeIf { decoder.sameStrip(i, it) }
            val above = (i + 1 until leds.size).firstOrNull { !leds[it].estimated || !decoder.sameStrip(i, it) }?.takeIf { decoder.sameStrip(i, it) }
            if (!fitsNeighbours(leds, i, c[0], c[1], below, above, spacing)) {
                outOfOrder++
                continue
            }
            // its glow reaches far to one side of its core (a reflection beside it?): kept at the core, trusted less
            if (c.size > 3 && c[3] > max(1.5f, SingleLedDetector.HALO_FLAG * spacing)) {
                haloFlagged++
                c[2] = -abs(c[2])
            }
            accepted[i] = c
        }
        val peaks = accepted.values.map { abs(it[2]) }.sorted()
        val median = peaks.getOrNull(peaks.size / 2) ?: 1f
        val out = accepted.mapValues { (_, c) -> floatArrayOf(c[0], c[1], if (c[2] < 0f) 0.2f else (0.5f * (c[2] / median).coerceAtMost(1f)).coerceIn(0.2f, 0.5f)) }
        val millis = (clock() - start) / 1e6
        val unseenLeds = unseen.sumOf { it.size }
        val merged = if (out.isEmpty()) result else RefineMissing.merge(result, out, tried, calibration)
        return RefineOutcome(merged, tried, out.size, outOfOrder, shown, millis, s.shift, 0, unseenFrames = unseenLeds, single = true, ambiguous = ambiguous.size, haloFlagged = haloFlagged, clocks = clockNote)
    }

    /** The brightest pixel of [img] within [r] of ([x], [y]). */
    private fun brightest(img: GrayImage, x: Float, y: Float, r: Float): Pair<Float, Float>? {
        var best = -Float.MAX_VALUE
        var at: Pair<Float, Float>? = null
        val ri = ceil(r).toInt()
        for (yy in max(0, y.roundToInt() - ri)..min(img.height - 1, y.roundToInt() + ri)) for (xx in max(0, x.roundToInt() - ri)..min(img.width - 1, x.roundToInt() + ri)) {
            if (hypot(xx - x, yy - y) > r) continue
            if (img[xx, yy] > best) {
                best = img[xx, yy]
                at = xx.toFloat() to yy.toFloat()
            }
        }
        return at
    }

    /** Peak above [dark] within [r] pixels of (x, y) in [img] (dark sampled at the same place). */
    private fun level(img: GrayImage, dark: GrayImage, x: Float, y: Float, r: Int, dx: Int = 0, dy: Int = 0): Float {
        val cx = x.roundToInt()
        val cy = y.roundToInt()
        var best = -Float.MAX_VALUE
        for (yy in max(0, cy - r)..min(img.height - 1, cy + r)) for (xx in max(0, cx - r)..min(img.width - 1, cx + r)) {
            val sx = (xx - dx).coerceIn(0, img.width - 1)
            val sy = (yy - dy).coerceIn(0, img.height - 1)
            best = max(best, img[xx, yy] - dark[sx, sy])
        }
        return best
    }

    /**
     * The dark frame and the clock: Triple(setup, why not, issue). Shows all off (waits for the
     * found LEDs to go dark), then the clock candidates (waits for them to light), locates them.
     */
    private suspend fun setUp(
        outcome: CaptureOutcome.Completed,
        result: CalibrationResult,
        plan: SinglePlan,
        level: Int,
        latencyNanos: Long,
        progress: () -> Unit,
    ): Triple<Setup?, String?, RefineIssue?> {
        val spacing = result.stats.medianSpacingPx
        val leds = result.leds
        val on = outcome.captures.getValue(PatternStep.AllOn)
        val off = outcome.captures.getValue(PatternStep.AllOff).let { img ->
            val s = result.shifts[PatternStep.AllOff]
            if (s != null && s.magnitude > 0.05f && s.score > 0.3f) img.shifted(s.dx, s.dy) else img
        }
        val noise = CalibrationDecoder.robustSigma((on - off).data)
        val lastShift = outcome.captures.keys.lastOrNull()?.let { outcome.shifts[it] }?.takeIf { it.score >= 0.3f } ?: Shift.ZERO
        val skip = (plan.targets.toList() + plan.markers.toList()).toSet()
        val watch = leds.filter { !it.estimated && it.index !in skip }.let { f -> f.filterIndexed { k, _ -> k % max(1, f.size / 40) == 0 } }
        fun peak(img: GrayImage, x: Float, y: Float, r: Int): Float {
            var b = -Float.MAX_VALUE
            for (yy in max(0, y.roundToInt() - r)..min(img.height - 1, y.roundToInt() + r)) for (xx in max(0, x.roundToInt() - r)..min(img.width - 1, x.roundToInt() + r)) b = max(b, img[xx, yy])
            return b
        }
        fun lit(l: DetectedLed) = peak(on, l.x, l.y, 1) - peak(off, l.x, l.y, 1)
        val settle = calibration.settleMillis * 1_000_000
        val stamps = ArrayList<Long>()

        // 1. all off: the dark frame
        val before = frameAfter(clock())
        val bright = watch.filter { l ->
            val d = lit(l)
            d > max(10f, 6f * noise) && peak(before.image, l.x + lastShift.dx, l.y + lastShift.dy, 2) - peak(off, l.x, l.y, 1) > 0.5f * d
        }
        fun dark(img: GrayImage) = bright.count { l ->
            peak(img, l.x + lastShift.dx, l.y + lastShift.dy, 2) - peak(off, l.x, l.y, 2) < 0.35f * lit(l)
        } >= 0.7f * bright.size
        var shownAt = clock()
        output.show(LedFrame(output.ledCount) { 0 })
        progress()
        var latency = latencyNanos
        var f: CameraFrame
        if (bright.size >= 3) {
            delay(calibration.settleMillis)
            f = frameAfter(shownAt + settle)
            stamps += f.timestampNanos
            val deadline = shownAt + calibration.settleExtensionMillis * 1_000_000
            while (!dark(f.image) && f.timestampNanos < deadline) {
                f = frameAfter(f.timestampNanos + 1)
                stamps += f.timestampNanos
            }
            if (!dark(f.image)) return Triple(null, "the strip did not switch off", RefineIssue.STRIP_DID_NOT_SWITCH)
            latency = max(latency, f.timestampNanos - shownAt)
        } else {
            val wait = max(settle, latency * 5 / 4 + WAIT_MARGIN_NANOS)
            delay(max(0, (shownAt + wait - clock()) / 1_000_000))
            f = frameAfter(shownAt + wait)
            stamps += f.timestampNanos
        }
        // the frame after the first dark one: not exposed while the LEDs switched
        while (stamps.size < 4) {
            f = frameAfter(f.timestampNanos + 1)
            stamps += f.timestampNanos
        }
        val darkFrame = f.image
        val interval = stamps.zipWithNext { a, b -> b - a }.sorted().let { it[it.size / 2] }.coerceIn(5_000_000L, 200_000_000L)

        // 2. the clock candidates on: where they are now
        val candidates = plan.markers.take(SinglePlan.MARKER_CANDIDATES)
        val markerLevel = level.coerceIn(1, 255)
        val white = rgb(markerLevel, markerLevel, markerLevel)
        val candidateSet = candidates.toSet()
        shownAt = clock()
        output.show(LedFrame(output.ledCount) { if (it in candidateSet) white else 0 })
        progress()
        val rise = max(10f, 6f * noise)
        // within a spacing: the capture may have placed a candidate a spacing off (a neighbour's glow in a coil)
        val riseR = max(3, ceil(spacing).toInt() + 1)
        fun risen(img: GrayImage) = candidates.count { i -> level(img, darkFrame, leds[i].x + lastShift.dx, leds[i].y + lastShift.dy, riseR) > rise } >= 0.6f * candidates.size
        val timed = shownAt + max(settle, latency * 5 / 4 + WAIT_MARGIN_NANOS)
        delay(calibration.settleMillis)
        f = frameAfter(shownAt + settle)
        val deadline = shownAt + calibration.settleExtensionMillis * 1_000_000
        while (!risen(f.image) && f.timestampNanos < max(timed, if (bright.size >= 3) deadline else timed)) f = frameAfter(f.timestampNanos + 1)
        if (risen(f.image)) latency = max(latency, f.timestampNanos - shownAt)
        var maFrame = frameAfter(f.timestampNanos + 1)
        val radius = max(2f, 0.6f * spacing)
        val sigma = (0.3f * spacing).coerceIn(1f, 3f)
        // where each candidate is now: (index, x, y, peak), the shift taken from it, and the largest group that agrees
        class Look(val d: GrayImage, val seen: List<FloatArray>, val agree: List<FloatArray>, val spread: Float)
        val tolerance = (CLOCK_SPREAD_SPACINGS * spacing).coerceIn(MAX_CLOCK_SPREAD_PX, MAX_CLOCK_TOLERANCE_PX)
        fun look(frame: CameraFrame): Look {
            val d = frame.image - darkFrame
            val threshold0 = max(6f * CalibrationDecoder.robustSigma(d.data), 4f)
            // coarse: a synthetic image of the candidates against the difference, near where the capture ended
            val synthetic = GrayImage(d.width, d.height)
            for (i in candidates) splat(synthetic, leds[i].x, leds[i].y, sigma)
            val coarse = Registration.estimate(synthetic, d, config.maxShiftPx, lastShift)
            val guess = if (coarse.score >= 0.2f) coarse else lastShift
            val seen = candidates.mapNotNull { i ->
                // its brightest spot near where the capture put it (that may be a spacing off), then its glow
                val ex = leds[i].x + guess.dx
                val ey = leds[i].y + guess.dy
                val reach = min(CLOCK_SEARCH_SPACINGS * spacing, 0.5f * (candidates.filter { it != i }.minOfOrNull { hypot(leds[it].x - leds[i].x, leds[it].y - leds[i].y) } ?: Float.MAX_VALUE)).coerceAtLeast(radius)
                val (px, py) = brightest(d, ex, ey, reach) ?: return@mapNotNull null
                val c = CalibrationDecoder.glowCentroid(d, px, py, radius, threshold0) ?: return@mapNotNull null
                floatArrayOf(i.toFloat(), c[0] - leds[i].x, c[1] - leds[i].y, c[2])
            }
            val agree = clockConsensus(seen.map { it[1] to it[2] }, tolerance).map { seen[it] }
            return Look(d, seen, agree, clockSpread(seen.map { it[1] to it[2] }))
        }
        var lk = look(maFrame)
        var retried = false
        if (lk.seen.size < 3 || lk.agree.size < 3) {
            // once more, on the next camera frame (the first may have caught the clock still switching)
            retried = true
            val next = frameAfter(maFrame.timestampNanos + 1)
            val again = look(next)
            if (again.agree.size > lk.agree.size || (again.agree.size == lk.agree.size && again.seen.size > lk.seen.size)) {
                lk = again
                maFrame = next
            }
        }
        val ma = maFrame.image
        val d = lk.d
        val seen = lk.seen
        val agree = lk.agree
        // the gyroscope, independent of the picture: since the capture ended (as far as it remembers)
        val gyro = motion?.takeIf { it.available }?.let { m ->
            val now = maFrame.timestampNanos
            val from = max(captureEndNanos ?: Long.MIN_VALUE, now - GYRO_WINDOW_NANOS)
            GyroCheck(abs(Math.toDegrees(m.rollRad(from, now).toDouble()).toFloat()), m.netShiftPx(from, now), (now - from) / 1e9f, from == captureEndNanos && m.covers(from, now))
        }
        // steady only if it saw everything since the capture (it remembers that far, and ran all the time)
        val gyroSteady = gyro != null && gyro.sinceCapture && gyro.rollDegrees <= STEADY_ROLL_DEGREES && gyro.shiftPx <= max(STEADY_SHIFT_PX, 2f * spacing)
        fun note(used: List<Int>?, dropped: Int) = buildString {
            append("clock LEDs ")
            append((used ?: seen.map { it[0].toInt() }).joinToString(", "))
            append(" (${seen.size} of ${candidates.size} seen")
            if (dropped > 0) append(", $dropped off by more than %.1f px dropped".format(tolerance))
            if (retried) append(", looked twice")
            append("), disagreement %.1f px".format(lk.spread))
            gyro?.let { append(", gyro %.1f° %.0f px in %.1f s".format(it.rollDegrees, it.shiftPx, it.seconds) + if (it.sinceCapture) "" else " (not all since the capture)") }
        }
        clockNote = note(null, 0)
        if (gyro != null && (gyro.rollDegrees > TURNED_ROLL_DEGREES || gyro.shiftPx > config.maxShiftPx)) {
            return Triple(null, "the phone turned or moved since the capture (gyroscope: %.1f°, %.0f px; ${clockNote})".format(gyro.rollDegrees, gyro.shiftPx), RefineIssue.MOVED)
        }
        if (seen.size < 3) {
            return Triple(null, "only ${seen.size} of ${candidates.size} clock LEDs seen (the phone moved, or the strip did not switch; $clockNote)", if (gyroSteady) RefineIssue.STRIP_DID_NOT_SWITCH else RefineIssue.MOVED)
        }
        // the picture alone cannot tell a turned phone from clock LEDs the capture placed
        // wrongly (a neighbour's glow in a coil, #6); the gyroscope can. Without it: a turn moves
        // them all around the centre, a misplaced one is off in its own direction.
        if (!gyroSteady) {
            val (turn, explains) = clockTurn(seen.map { leds[it[0].toInt()].x to leds[it[0].toInt()].y }, seen.map { it[1] to it[2] })
            if (abs(turn) > MAX_CLOCK_TURN_DEGREES && explains >= TURN_EXPLAINS) {
                clockNote += ", turned %.1f°".format(turn)
                return Triple(null, "the clock LEDs moved against each other (the phone turned; $clockNote)", RefineIssue.MOVED)
            }
        }
        val trusted: List<FloatArray>
        val shift: Shift
        if (agree.size >= 3) {
            trusted = agree
            shift = Shift(agree.map { it[1] }.average().toFloat(), agree.map { it[2] }.average().toFloat(), agree.size.toFloat() / seen.size)
        } else if (!gyroSteady && gyro?.sinceCapture == true) {
            // the gyroscope saw some motion, and they disagree: do not guess
            return Triple(null, "the clock LEDs moved against each other (the phone moved or turned; $clockNote)", RefineIssue.MOVED)
        } else {
            // steady, or nothing says it turned: which of them to believe cannot be told (two
            // that agree may be two misplaced ones), so no new compensation: where the capture ended
            trusted = seen
            shift = lastShift
        }
        if (shift.magnitude > config.maxShiftPx) return Triple(null, "the view moved %.0f px ($clockNote)".format(shift.magnitude), RefineIssue.MOVED)
        // three of them, spread out (the candidates come best first; the trusted ones first, bright ones before faint)
        val brightest = seen.maxOf { it[3] }
        val order = trusted.filter { it[3] >= 0.3f * brightest } + trusted.filter { it[3] < 0.3f * brightest } + seen.filter { it !in trusted }
        val chosen = ArrayList<Triple<Int, Float, Float>>()
        for (apart in floatArrayOf(2f, 1f)) {
            chosen.clear()
            for (c in order) {
                val i = c[0].toInt()
                val x = leds[i].x + c[1]
                val y = leds[i].y + c[2]
                if (chosen.size < 3 && chosen.all { o -> hypot(x - o.second, y - o.third) >= apart * spacing }) chosen += Triple(i, x, y)
            }
            if (chosen.size == 3) break
        }
        if (chosen.size < 3) return Triple(null, "the clock LEDs are too close together ($clockNote)", RefineIssue.NOTHING_TO_LOOK_FOR)
        clockNote = note(chosen.map { it.first }, seen.size - trusted.size)
        val glowR = max(3f, 2.5f * spacing)
        val clockOn = FloatArray(3) { level(ma, darkFrame, chosen[it].second, chosen[it].third, 1) }
        val glow = Array(3) { c ->
            val (_, cx, cy) = chosen[c]
            val px = ArrayList<Int>()
            val vs = ArrayList<Float>()
            for (yy in max(0, (cy - glowR).toInt())..min(d.height - 1, (cy + glowR).toInt() + 1)) for (xx in max(0, (cx - glowR).toInt())..min(d.width - 1, (cx + glowR).toInt() + 1)) {
                if (hypot(xx - cx, yy - cy) > glowR) continue
                px += yy * d.width + xx
                vs += d[xx, yy]
            }
            SingleLedDetector.Patch(px.toIntArray(), vs.toFloatArray())
        }
        val clk = Clock(IntArray(3) { chosen[it].first }, FloatArray(3) { chosen[it].second }, FloatArray(3) { chosen[it].third }, clockOn, glow)
        // the noise of a dark difference, 3x3 mean (as the detector sees it), away from the clock LEDs
        val boxed = SingleLedDetector.box3(d)
        val threshold = max(6f * CalibrationDecoder.robustSigma(boxed.data), 4f)
        val hold = max(MIN_HOLD_NANOS, HOLD_CAMERA_FRAMES * interval) + if (deviceSpreadNanos > 0) deviceSpreadNanos + interval else 0
        val targetLevel = (level * config.levelFactor).roundToInt().coerceIn(1, 255)
        return Triple(Setup(plan, darkFrame, clk, shift, threshold, spacing, hold, latency, targetLevel, markerLevel, glowR), null, null)
    }

    /**
     * Shows [groups] (frame k = [k0] + j lights clock LED k mod 3), then an end frame (clock
     * only), and reads the camera frames meanwhile.
     */
    private suspend fun pass(s: Setup, result: CalibrationResult, groups: List<IntArray>, k0: Int, progress: () -> Unit): PassResult = coroutineScope {
        val n = groups.size
        val ledCount = output.ledCount
        val target = rgb(s.targetLevel, s.targetLevel, s.targetLevel)
        val white = rgb(s.markerLevel, s.markerLevel, s.markerLevel)
        val showEnd = java.util.concurrent.atomic.AtomicLong(Long.MAX_VALUE)
        val firstShow = clock()
        val show = launch {
            for (j in 0..n) {
                val k = k0 + j
                val lit = groups.getOrNull(j)?.toHashSet() ?: emptySet()
                val marker = s.clock.leds[k % 3]
                output.show(LedFrame(ledCount) { i -> if (i == marker) white else if (i in lit) target else 0 })
                progress()
                delay(s.holdNanos / 1_000_000)
            }
            showEnd.set(clock())
        }
        val tail = max(2 * s.latencyNanos, 600_000_000L) + s.holdNanos
        val found = HashMap<Int, FloatArray>()
        val ambiguous = HashSet<Int>()
        val seen = BooleanArray(n)
        var j = -1
        var phase = ((k0 - 1) % 3 + 3) % 3
        // the cleanest camera frame of the current frame's run: its clock levels, the drift
        var runFrame: GrayImage? = null
        var runLevels = FloatArray(3)
        var runImpurity = Float.MAX_VALUE
        var runDx = 0f
        var runDy = 0f
        var driftX = 0f
        var driftY = 0f
        val radius = max(2f, 0.6f * s.spacing)
        fun close() {
            val img = runFrame ?: return
            if (j !in 0 until n) return
            seen[j] = true
            detect(s, result, groups[j], img, ((k0 + j) % 3), runLevels, runDx, runDy, found, ambiguous)
        }
        var t = firstShow
        while (true) {
            val f = frameAfter(t)
            t = f.timestampNanos + 1
            if (f.exposureNanos != null && f.exposureNanos < firstShow) continue
            val levels = FloatArray(3) { c -> level(f.image, s.dark, s.clock.x[c] + driftX, s.clock.y[c] + driftY, 1, driftX.roundToInt(), driftY.roundToInt()) / s.clock.on[c] }
            val p = clockPhase(levels)
            if (p != null) {
                // the drift of the view: the lit clock LED against where it was in the clock frame
                val dx = driftX.roundToInt()
                val dy = driftY.roundToInt()
                val local = localCentroid(f.image, s.dark, s.clock.x[p] + driftX, s.clock.y[p] + driftY, radius, s.threshold, dx, dy)
                if (local != null && hypot(local[0] - s.clock.x[p], local[1] - s.clock.y[p]) <= 3f * s.spacing) {
                    driftX = local[0] - s.clock.x[p]
                    driftY = local[1] - s.clock.y[p]
                }
                // a frame exposed partly while the LEDs switched still shows the other clock LED a little
                val impurity = impurity(levels, p)
                if (p != phase) {
                    close()
                    j = advance(j, phase, p)
                    phase = p
                    runFrame = null
                    runImpurity = Float.MAX_VALUE
                    if (j >= n) break
                }
                if (j >= 0 && impurity <= runImpurity) {
                    runFrame = f.image
                    runLevels = levels
                    runImpurity = impurity
                    runDx = driftX
                    runDy = driftY
                }
            }
            val end = showEnd.get()
            if (end != Long.MAX_VALUE && f.timestampNanos > end + tail) break
        }
        close()
        show.join()
        PassResult(found, ambiguous, groups.indices.filter { !seen[it] }.map { groups[it] }, n + 1)
    }

    /** Finds the LEDs of [group] in [img] (taken with clock LED [phase] lit, the view drifted by dx, dy since the clock frame). */
    private fun detect(s: Setup, result: CalibrationResult, group: IntArray, img: GrayImage, phase: Int, levels: FloatArray, driftX: Float, driftY: Float, found: MutableMap<Int, FloatArray>, ambiguous: MutableSet<Int>) {
        val dx = driftX.roundToInt()
        val dy = driftY.roundToInt()
        // the clock LEDs' glow, as bright as they showed in this frame
        val diff = SingleLedDetector.difference(img, s.dark, dx, dy, s.clock.glow.indices.map { s.clock.glow[it] to levels[it].coerceIn(0f, 1.2f) })
        // frame pixels to reference pixels: minus where the view is now
        val ox = s.shift.dx + driftX
        val oy = s.shift.dy + driftY
        if (group.size == 1) {
            val lit = SingleLedDetector.Region(s.clock.x[phase] + driftX, s.clock.y[phase] + driftY, s.glowRadius)
            when (val r = SingleLedDetector.single(diff, s.threshold, s.spacing, lit)) {
                is SingleLedDetector.Single.Found -> found[group[0]] = floatArrayOf(r.blob.x - ox, r.blob.y - oy, r.blob.peak, r.blob.halo)
                SingleLedDetector.Single.Ambiguous -> ambiguous += group[0]
                SingleLedDetector.Single.Dark -> {}
            }
            return
        }
        for (t in group) {
            val region = s.plan.regions[t] ?: result.leds[t].let { SinglePlan.Region(it.x, it.y, 3f * s.spacing) }
            val b = SingleLedDetector.near(diff, region.x + ox, region.y + oy, region.r + s.spacing, s.threshold, s.spacing) ?: continue
            found[t] = floatArrayOf(b.x - ox, b.y - oy, b.peak, b.halo)
        }
    }

    /** Centroid of [img] minus [dark] (at offset dx, dy) near (x, y), null if nothing above [threshold]. */
    private fun localCentroid(img: GrayImage, dark: GrayImage, x: Float, y: Float, radius: Float, threshold: Float, dx: Int, dy: Int): FloatArray? {
        val r = ceil(radius).toInt() + 1
        val x0 = max(0, x.roundToInt() - r)
        val y0 = max(0, y.roundToInt() - r)
        val x1 = min(img.width - 1, x.roundToInt() + r)
        val y1 = min(img.height - 1, y.roundToInt() + r)
        if (x1 < x0 || y1 < y0) return null
        val patch = GrayImage(x1 - x0 + 1, y1 - y0 + 1)
        for (yy in y0..y1) for (xx in x0..x1) {
            val sx = (xx - dx).coerceIn(0, img.width - 1)
            val sy = (yy - dy).coerceIn(0, img.height - 1)
            patch[xx - x0, yy - y0] = img[xx, yy] - dark[sx, sy]
        }
        val c = CalibrationDecoder.glowCentroid(patch, x - x0, y - y0, radius, threshold) ?: return null
        return floatArrayOf(c[0] + x0, c[1] + y0)
    }

    private fun splat(img: GrayImage, cx: Float, cy: Float, sigma: Float) {
        val r = (3 * sigma).toInt() + 1
        val s2 = 2 * sigma * sigma
        for (y in max(0, cy.toInt() - r)..min(img.height - 1, cy.toInt() + r)) {
            for (x in max(0, cx.toInt() - r)..min(img.width - 1, cx.toInt() + r)) {
                val dx = x - cx
                val dy = y - cy
                img.data[y * img.width + x] += 100f * exp(-(dx * dx + dy * dy) / s2)
            }
        }
    }
}
