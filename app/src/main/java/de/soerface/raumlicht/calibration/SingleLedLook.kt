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
                (if (leds[i].confidence < 0.5f) 1 else 0) +
                (if (loose(leds, found, i, spacing)) LOOSE_PENALTY else 0)
        }

        /** [crowding]: a loose LED counts as this crowded. */
        const val LOOSE_PENALTY = 3
        /** [loose]: farther than this many spacings per LED from its found neighbours. */
        const val LOOSE_FACTOR = 2.5f

        /**
         * Whether found LED [i] lies far from its found neighbours by index (more than
         * [LOOSE_FACTOR] spacings per LED on every side that has one within 3 LEDs): the strip
         * runs loose there (its end lying around a reel), or the capture placed a run of LEDs on
         * a reflection (the glow around a reel on the table, anselm #6). Either way a poor clock
         * LED, and worth seeing alone.
         */
        fun loose(leds: List<DetectedLed>, found: BooleanArray, i: Int, spacing: Float): Boolean {
            var sides = 0
            for (dir in intArrayOf(-1, 1)) {
                val j = (1..3).map { i + dir * it }.firstOrNull { it in leds.indices && found[it] } ?: continue
                sides++
                if (hypot(leds[j].x - leds[i].x, leds[j].y - leds[i].y) <= LOOSE_FACTOR * spacing * abs(j - i)) return false
            }
            return sides > 0
        }

        /** Clock LEDs: up to this many candidates are lit in the clock reference frame. */
        const val MARKER_CANDIDATES = 8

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

        /** [suspects]: a run of at most this many LEDs. */
        const val MAX_SUSPECT_RUN = 8

        /**
         * Found LEDs that do not fit the strip: a short run (at most [MAX_SUSPECT_RUN] LEDs by
         * index) of found LEDs that jumps away at both ends (more than 2.5 spacings per LED
         * between, plus 2), while the found LEDs just before and after it fit together (1.5
         * spacings per LED, plus 1). In a coil the capture can place LEDs at the spot of a
         * neighbour in the next winding (anselm's quadrants, #6); the single-LED look sees them
         * alone and puts them right. [stripBreaks]: first LEDs of further strips.
         */
        fun suspects(leds: List<DetectedLed>, spacing: Float, stripBreaks: List<Int>): Set<Int> {
            if (spacing <= 0f) return emptySet()
            val f = leds.filter { !it.estimated }.map { it.index }
            fun strip(i: Int) = stripBreaks.count { it in 1..i }
            fun d(i: Int, j: Int) = hypot(leds[i].x - leds[j].x, leds[i].y - leds[j].y)
            fun jump(i: Int, j: Int) = d(i, j) > abs(j - i) * 2.5f * spacing + 2f * spacing
            fun fits(i: Int, j: Int) = d(i, j) <= abs(j - i) * 1.5f * spacing + spacing
            val breaks = (0 until f.size - 1).filter { k -> strip(f[k]) == strip(f[k + 1]) && jump(f[k], f[k + 1]) }
            val out = HashSet<Int>()
            for (m in 0 until breaks.size - 1) {
                val k1 = breaks[m]
                val k2 = breaks[m + 1]
                val run = f.subList(k1 + 1, k2 + 1)
                if (run.last() - run.first() + 1 > MAX_SUSPECT_RUN || k2 + 1 >= f.size) continue
                if (strip(f[k1]) != strip(f[k2 + 1]) || !fits(f[k1], f[k2 + 1])) continue
                out += run
            }
            return out
        }

        /** Found LEDs that are [loose]: seen alone, one the capture placed on a reflection moves to the LED itself, a really loose one stays. */
        fun looseLeds(leds: List<DetectedLed>, spacing: Float): Set<Int> {
            if (spacing <= 0f) return emptySet()
            val found = BooleanArray(leds.size) { !leds[it].estimated }
            return leds.indices.filter { found[it] && loose(leds, found, it, spacing) }.toSet()
        }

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
            // spread out first (4 spacings apart), then filled up closer together: the first ones
            // are lit first, the rest only if those do not agree on the view
            val out = ArrayList<Int>()
            val least = pool.minOf { crowd.getValue(it) }
            out += pool.filter { crowd.getValue(it) == least }.maxBy { score.getValue(it) }
            for (apart in floatArrayOf(4f, 2.5f, 1.5f)) {
                while (out.size < 2 * MARKER_CANDIDATES) {
                    val fits = pool.filter { i -> i !in out && out.all { o -> hypot(leds[i].x - leds[o].x, leds[i].y - leds[o].y) >= apart * spacing } }
                    if (fits.isEmpty()) break
                    val l = fits.minOf { crowd.getValue(it) }
                    out += fits.filter { crowd.getValue(it) == l }
                        .maxBy { i -> min(score.getValue(i), out.minOf { o -> hypot(leds[i].x - leds[o].x, leds[i].y - leds[o].y) }) }
                }
            }
            if (out.size < 3) return IntArray(0)
            // the first ones lit: the least crowded among them first, so are the rest
            val first = out.take(MARKER_CANDIDATES).sortedBy { crowd.getValue(it) }
            val rest = out.drop(MARKER_CANDIDATES).sortedBy { crowd.getValue(it) }
            return (first + rest).toIntArray()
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
 * view since the capture, a shift or also a turn and scale: [ViewFit]; clock LEDs the capture
 * placed wrongly are dropped), then one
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
        /** Camera frames of the first clock reference looked at before more clock LEDs are lit. */
        const val CLOCK_LOOKS = 3
        /** Nearer or farther than during the capture: the scales the coarse search tries (0.5 to 2, about 12 % apart). */
        val SCALES = FloatArray(13) { Math.pow(2.0, (it - 6) / 6.0).toFloat() }
        /** In the view, LEDs closer together than this (px) cannot be told apart: nearer. */
        const val MIN_VIEW_SPACING_PX = 3f
        /** The look failed, and the candidates' pattern fit best at this scale or less: farther than during the capture ... */
        const val FAR_SCALE = 0.75f
        /** ... or at this or more: nearer. */
        const val NEAR_SCALE = 1.4f
        /** The gyroscope calls the phone steady since the capture below this roll ... */
        const val STEADY_ROLL_DEGREES = 1f
        /** ... and this image shift (px; or 2 spacings). */
        const val STEADY_SHIFT_PX = 12f
        /** "Look again" after re-aiming: the clock LEDs are looked for up to this fraction of the picture away. */
        const val REAIM_FRACTION = 0.2f

        /** How far [offsets] lie from their median at most (px). */
        fun clockSpread(offsets: List<Pair<Float, Float>>): Float {
            if (offsets.isEmpty()) return 0f
            val mx = offsets.map { it.first }.sorted()[offsets.size / 2]
            val my = offsets.map { it.second }.sorted()[offsets.size / 2]
            return offsets.maxOf { hypot(it.first - mx, it.second - my) }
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
        /** Capture (reference) pixels to the clock reference frame: where the view is now. */
        val view: ViewFit,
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
        input: CalibrationResult,
        level: Int,
        latencyNanos: Long,
        onProgress: (frame: Int, total: Int) -> Unit = { _, _ -> },
    ): RefineOutcome {
        val spacing = input.stats.medianSpacingPx
        // found LEDs that do not fit the strip (in a coil: placed at a neighbour's spot) are looked for again, as if missed
        // (runs that jump away: not seen alone, they are not trusted any more; loose ones keep their place then)
        val jumping = if (config.relookSuspects) SinglePlan.suspects(input.leds, spacing, calibration.stripBreaks) else emptySet()
        val suspects = if (config.relookSuspects) jumping + SinglePlan.looseLeds(input.leds, spacing) else emptySet()
        val result = if (suspects.isEmpty()) input else CalibrationResult(
            input.map, input.failure, input.stats, input.leds.map { if (it.index in suspects) it.copy(estimated = true) else it }, input.reference, input.shifts,
        )
        val plan = SinglePlan.of(result.leds, spacing, calibration.stripBreaks, config) ?: run {
            val targets = RefinePlan.choose(result.leds, calibration.stripBreaks, config.singleMaxGap, config.singleBeyondEnds, config.singleMaxLeds, config.only, config.preferred)
            return RefineOutcome(
                input, 0, 0,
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
            return RefineOutcome(input, tried - suspects.count { it in plan.targets }, 0, frames = shown, millis = (clock() - start) / 1e6, message = setup.second, issue = setup.third, single = true, clocks = clockNote, suspects = suspects.count { it in plan.targets })
        }
        val s = setup.first!!
        val clockPos = s.clock.x.indices.map { s.view.inverse(s.clock.x[it], s.clock.y[it]) }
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
        val corrected = out.filterKeys { it in suspects }
        val recovered = out.filterKeys { it !in suspects }
        val relocated = corrected.count { (i, c) -> hypot(c[0] - input.leds[i].x, c[1] - input.leds[i].y) > spacing }
        // looked at and not seen alone where they fit: not trusted any more, estimated from their neighbours
        val unconfirmed = jumping.filter { it in plan.targets && it !in corrected }.toSet()
        val merged = if (out.isEmpty() && unconfirmed.isEmpty()) input else RefineMissing.merge(input, recovered, tried - suspects.count { it in plan.targets }, calibration, corrected, unconfirmed)
        return RefineOutcome(merged, tried - suspects.count { it in plan.targets }, recovered.size, outOfOrder, shown, millis, plan.targets.let { t -> s.view.shiftAt(t.map { result.leds[it].x }.average().toFloat(), t.map { result.leds[it].y }.average().toFloat()) }, 0, unseenFrames = unseenLeds, single = true, ambiguous = ambiguous.size, haloFlagged = haloFlagged, clocks = clockNote, suspects = suspects.count { it in plan.targets }, relocated = relocated)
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
        // the found LEDs' places did not go dark: the strip did not switch off, or the view
        // changed so much (aimed again, nearer or farther) that those places show something else;
        // the candidates lighting up below tell
        var notDark = false
        if (bright.size >= 3) {
            delay(calibration.settleMillis)
            f = frameAfter(shownAt + settle)
            stamps += f.timestampNanos
            val deadline = shownAt + calibration.settleExtensionMillis * 1_000_000
            while (!dark(f.image) && f.timestampNanos < deadline) {
                f = frameAfter(f.timestampNanos + 1)
                stamps += f.timestampNanos
            }
            notDark = !dark(f.image)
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
        var candidates = plan.markers.take(SinglePlan.MARKER_CANDIDATES)
        val markerLevel = level.coerceIn(1, 255)
        val white = rgb(markerLevel, markerLevel, markerLevel)
        val rise = max(10f, 6f * noise)
        // within a spacing: the capture may have placed a candidate a spacing off (a neighbour's glow in a coil)
        val riseR = max(3, ceil(spacing).toInt() + 1)
        fun risen(img: GrayImage): Boolean {
            if (candidates.count { i -> level(img, darkFrame, leds[i].x + lastShift.dx, leds[i].y + lastShift.dy, riseR) > rise } >= 0.6f * candidates.size) return true
            // aimed again: they lit up, just elsewhere (a few pixels each, anywhere; from far away just one)
            var n = 0
            for (k in img.data.indices) if (img.data[k] - darkFrame.data[k] > 2f * rise) n++
            return n >= candidates.size
        }
        // lights [candidates], waits for them: the first camera frame after they are on
        suspend fun lightUp(): CameraFrame {
            val candidateSet = candidates.toSet()
            shownAt = clock()
            output.show(LedFrame(output.ledCount) { if (it in candidateSet) white else 0 })
            progress()
            val timed = shownAt + max(settle, latency * 5 / 4 + WAIT_MARGIN_NANOS)
            delay(calibration.settleMillis)
            f = frameAfter(shownAt + settle)
            val deadline = shownAt + calibration.settleExtensionMillis * 1_000_000
            while (!risen(f.image) && f.timestampNanos < max(timed, if (bright.size >= 3) deadline else timed)) f = frameAfter(f.timestampNanos + 1)
            if (risen(f.image)) latency = max(latency, f.timestampNanos - shownAt)
            return frameAfter(f.timestampNanos + 1)
        }
        var maFrame = lightUp()
        if (notDark && !risen(f.image)) return Triple(null, "the strip did not switch off", RefineIssue.STRIP_DID_NOT_SWITCH)
        val radius = max(2f, 0.6f * spacing)
        val sigma = (0.3f * spacing).coerceIn(1f, 3f)
        // where each candidate is now: (index, x, y, peak) in the current view; the view that most agree on
        class Look(val d: GrayImage, val seen: List<FloatArray>, val view: ViewFit?, val agree: List<FloatArray>, val spread: Float)
        val tolerance = (CLOCK_SPREAD_SPACINGS * spacing).coerceIn(MAX_CLOCK_SPREAD_PX, MAX_CLOCK_TOLERANCE_PX)
        val searchShift = max(config.maxShiftPx, (REAIM_FRACTION * max(darkFrame.width, darkFrame.height)).roundToInt())
        // the scale found by the coarse search (1: as during the capture), for the issue if it fails
        var coarseScale = 1f
        fun look(frame: CameraFrame): Look {
            val d = frame.image - darkFrame
            val threshold0 = max(6f * CalibrationDecoder.robustSigma(d.data), 4f)
            // the candidates' centre: nearer or farther scales the picture around it
            val cx = candidates.map { leds[it].x }.average().toFloat()
            val cy = candidates.map { leds[it].y }.average().toFloat()
            // coarse: a synthetic image of the candidates against the difference (the phone may
            // have been aimed again for "Look again": a larger shift than during a capture, and
            // nearer or farther)
            fun coarse(scale: Float): Pair<ViewFit, Float> {
                val synthetic = GrayImage(d.width, d.height)
                for (i in candidates) splat(synthetic, cx + scale * (leds[i].x - cx), cy + scale * (leds[i].y - cy), sigma * scale)
                val prior = Shift(lastShift.dx, lastShift.dy, lastShift.score)
                val c = Registration.estimate(synthetic, d, searchShift, prior)
                val sh = if (c.score >= 0.2f) c else lastShift
                return ViewFit(scale, 0f, cx * (1 - scale) + sh.dx, cy * (1 - scale) + sh.dy) to c.score
            }
            // each one's brightest spot near where it should be (the capture may have placed it
            // a spacing off), then its glow
            fun measure(g: ViewFit): List<FloatArray> = candidates.mapNotNull { i ->
                val ex = g.x(leds[i].x, leds[i].y)
                val ey = g.y(leds[i].x, leds[i].y)
                val r = radius * g.scale
                val reach = g.scale * min(CLOCK_SEARCH_SPACINGS * spacing, 0.5f * (candidates.filter { it != i }.minOfOrNull { hypot(leds[it].x - leds[i].x, leds[it].y - leds[i].y) } ?: Float.MAX_VALUE)).coerceAtLeast(radius)
                val (px, py) = brightest(d, ex, ey, reach) ?: return@mapNotNull null
                val c = CalibrationDecoder.glowCentroid(d, px, py, max(1.5f, r), threshold0) ?: return@mapNotNull null
                floatArrayOf(i.toFloat(), c[0], c[1], c[2])
            }
            // the fit starts from the guess [g]: capture positions through it, then what is left
            fun fitOf(seen: List<FloatArray>, g: ViewFit): Pair<ViewFit, List<Int>>? =
                ViewFit.robust(seen.map { g.x(leds[it[0].toInt()].x, leds[it[0].toInt()].y) to g.y(leds[it[0].toInt()].x, leds[it[0].toInt()].y) }, seen.map { it[1] to it[2] }, tolerance * max(1f, g.scale))
                    ?.let { (f, agree) -> f.after(g) to agree }
            fun attempt(g: ViewFit): Triple<List<FloatArray>, Pair<ViewFit, List<Int>>?, ViewFit> {
                var seen = measure(g)
                var fit = fitOf(seen, g)
                // turned or scaled: the far ones are off the guess; look for all again where the fit puts them
                if (fit != null && fit.first.turned) {
                    val f = fit.first
                    val again = measure(f)
                    val fit2 = fitOf(again, f)
                    if (fit2 != null && fit2.second.size >= fit.second.size) {
                        seen = again
                        fit = fit2
                    }
                }
                return Triple(seen, fit, g)
            }
            var (seen, fit, _) = attempt(coarse(1f).first)
            if (fit == null) {
                // nearer or farther than during the capture: the scale that the candidates' pattern fits best
                val best = SCALES.filter { it != 1f }.map { coarse(it) }.maxBy { it.second }
                coarseScale = best.first.scale
                val (seen2, fit2, _) = attempt(best.first)
                if (fit2 != null || seen2.size > seen.size) {
                    seen = seen2
                    fit = fit2
                }
            }
            val spread = fit?.let { (f, _) -> seen.maxOf { hypot(f.x(leds[it[0].toInt()].x, leds[it[0].toInt()].y) - it[1], f.y(leds[it[0].toInt()].x, leds[it[0].toInt()].y) - it[2]) } }
                ?: clockSpread(seen.map { (it[1] - leds[it[0].toInt()].x) to (it[2] - leds[it[0].toInt()].y) })
            return Look(d, seen, fit?.first, fit?.second?.map { seen[it] } ?: emptyList(), spread)
        }
        var lk = look(maFrame)
        var looks = 1
        fun better(a: Look, b: Look) = (a.view != null && b.view == null) || (a.view != null) == (b.view != null) && (a.agree.size > b.agree.size || (a.agree.size == b.agree.size && a.seen.size > b.seen.size))
        // no view yet: the next camera frames (the first may have caught the clock still switching)
        while (lk.view == null && looks < CLOCK_LOOKS) {
            val next = frameAfter(maFrame.timestampNanos + 1)
            looks++
            val again = look(next)
            if (better(again, lk)) {
                lk = again
                maFrame = next
            }
        }
        // still none: more clock LEDs at once (the first ones may be where the capture placed
        // LEDs wrongly, e.g. on the glow around a reel), looked at twice
        if (lk.view == null && plan.markers.size > candidates.size) {
            candidates = plan.markers.take(2 * SinglePlan.MARKER_CANDIDATES)
            var frame = lightUp()
            for (k in 0 until 2) {
                if (k > 0) frame = frameAfter(frame.timestampNanos + 1)
                looks++
                val again = look(frame)
                // the more LEDs are lit, the more agree: take it if it has a view, or the first one had none either
                if (again.view != null || lk.view == null) {
                    lk = again
                    maFrame = frame
                }
                if (lk.view != null) break
            }
        }
        val retried = looks > 1
        var ma = maFrame.image
        var d = lk.d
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
        fun note(used: List<Int>?, dropped: Int, view: ViewFit?) = buildString {
            append("clock LEDs ")
            append((used ?: seen.map { it[0].toInt() }).joinToString(", "))
            append(" (${seen.size} of ${candidates.size} seen")
            if (dropped > 0) append(", $dropped off by more than %.1f px dropped".format(tolerance))
            if (retried) append(", looked $looks times")
            append("), disagreement %.1f px".format(lk.spread))
            if (view != null && view.turned) append(", view $view")
            gyro?.let { append(", gyro %.1f° %.0f px in %.1f s".format(it.rollDegrees, it.shiftPx, it.seconds) + if (it.sinceCapture) "" else " (not all since the capture)") }
        }
        clockNote = note(null, 0, null)
        if (seen.size < 3) {
            return Triple(null, "only ${seen.size} of ${candidates.size} clock LEDs seen (the phone points elsewhere, or the strip did not switch; $clockNote)", if (gyroSteady) RefineIssue.STRIP_DID_NOT_SWITCH else RefineIssue.MOVED)
        }
        val trusted: List<FloatArray>
        var view: ViewFit
        if (lk.view != null) {
            // most of them agree on how the view moved (shifted, a little turned or scaled: aimed
            // again); the others were placed wrongly by the capture (a neighbour's glow in a coil, #6)
            trusted = agree
            view = lk.view
        } else if (gyroSteady && coarseScale > FAR_SCALE && coarseScale < NEAR_SCALE) {
            // they disagree, but the phone did not move (nor, as far as the picture tells, nearer
            // or farther, which the gyroscope cannot see): which of them to believe cannot be
            // told, so no new compensation (where the capture ended)
            trusted = seen
            view = ViewFit.translation(lastShift.dx, lastShift.dy)
        } else {
            val issue = when {
                coarseScale <= FAR_SCALE -> RefineIssue.TOO_FAR
                coarseScale >= NEAR_SCALE -> RefineIssue.TOO_NEAR
                else -> RefineIssue.MOVED
            }
            val why = when (issue) {
                RefineIssue.TOO_FAR -> " (much farther than during the capture? best scale %.2f)".format(coarseScale)
                RefineIssue.TOO_NEAR -> " (much nearer than during the capture? best scale %.2f)".format(coarseScale)
                else -> ""
            }
            return Triple(null, "the view could not be matched to the capture$why: no 3 of the ${seen.size} clock LEDs seen agree ($clockNote)", issue)
        }
        // so far away that the LEDs run together
        if (spacing * view.scale < MIN_VIEW_SPACING_PX) {
            return Triple(null, "too far: the LEDs are %.1f px apart now (scale %.2f, $clockNote)".format(spacing * view.scale, view.scale), RefineIssue.TOO_FAR)
        }
        // from here on in the current view's pixels
        val viewSpacing = spacing * view.scale
        // three of them, spread out (the candidates come best first; the trusted ones first, bright ones before faint)
        val brightest = seen.maxOf { it[3] }
        val order = trusted.filter { it[3] >= 0.3f * brightest } + trusted.filter { it[3] < 0.3f * brightest } + seen.filter { it !in trusted }
        val chosen = ArrayList<Triple<Int, Float, Float>>()
        for (apart in floatArrayOf(2f, 1f)) {
            chosen.clear()
            for (c in order) {
                val i = c[0].toInt()
                val x = c[1]
                val y = c[2]
                if (chosen.size < 3 && chosen.all { o -> hypot(x - o.second, y - o.third) >= apart * spacing }) chosen += Triple(i, x, y)
            }
            if (chosen.size == 3) break
        }
        if (chosen.size < 3) return Triple(null, "the clock LEDs are too close together ($clockNote)", RefineIssue.NOTHING_TO_LOOK_FOR)
        clockNote = note(chosen.map { it.first }, seen.size - trusted.size, view)
        val glowR = max(3f, 2.5f * viewSpacing)
        // other lit candidates near a chosen one would be part of its glow and its brightness:
        // the three alone, once more (a clean clock reference frame)
        val chosenIds = chosen.map { it.first }.toSet()
        val near = chosen.any { (_, cx, cy) ->
            candidates.any { o -> o !in chosenIds && hypot(view.x(leds[o].x, leds[o].y) - cx, view.y(leds[o].x, leds[o].y) - cy) < glowR + 2f * viewSpacing }
        }
        if (near) {
            candidates = chosen.map { it.first }
            val frame = lightUp()
            val d2 = frame.image - darkFrame
            val threshold2 = max(6f * CalibrationDecoder.robustSigma(d2.data), 4f)
            val moved = ArrayList<Pair<Float, Float>>()
            for (c in chosen.indices) {
                val (i, cx, cy) = chosen[c]
                val r2 = max(1.5f, radius * view.scale)
                val (px, py) = brightest(d2, cx, cy, r2) ?: continue
                val g = CalibrationDecoder.glowCentroid(d2, px, py, r2, threshold2) ?: continue
                chosen[c] = Triple(i, g[0], g[1])
                moved += (g[0] - cx) to (g[1] - cy)
            }
            // the view drifted a little since (the hand): it goes with the clock LEDs
            if (moved.isNotEmpty()) view = ViewFit(view.a, view.b, view.tx + moved.map { it.first }.average().toFloat(), view.ty + moved.map { it.second }.average().toFloat())
            ma = frame.image
            d = d2
        }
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
        return Triple(Setup(plan, darkFrame, clk, view, threshold, viewSpacing, hold, latency, targetLevel, markerLevel, glowR), null, null)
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
        // frame pixels to reference pixels: minus the drift, then back through the view
        fun back(x: Float, y: Float) = s.view.inverse(x - driftX, y - driftY)
        if (group.size == 1) {
            val lit = SingleLedDetector.Region(s.clock.x[phase] + driftX, s.clock.y[phase] + driftY, s.glowRadius)
            when (val r = SingleLedDetector.single(diff, s.threshold, s.spacing, lit)) {
                is SingleLedDetector.Single.Found -> {
                    val (x, y) = back(r.blob.x, r.blob.y)
                    found[group[0]] = floatArrayOf(x, y, r.blob.peak, r.blob.halo)
                }
                SingleLedDetector.Single.Ambiguous -> ambiguous += group[0]
                SingleLedDetector.Single.Dark -> {}
            }
            return
        }
        for (t in group) {
            // regions in capture pixels, [Setup.spacing] in the view's
            val region = s.plan.regions[t] ?: result.leds[t].let { SinglePlan.Region(it.x, it.y, 3f * s.spacing / s.view.scale) }
            val b = SingleLedDetector.near(diff, s.view.x(region.x, region.y) + driftX, s.view.y(region.x, region.y) + driftY, region.r * s.view.scale + s.spacing, s.threshold, s.spacing) ?: continue
            val (x, y) = back(b.x, b.y)
            found[t] = floatArrayOf(x, y, b.peak, b.halo)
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

/**
 * How the view moved since the capture: capture (reference) pixels to the current view,
 * p' = s R(θ) p + t, with [a] = s cos θ and [b] = s sin θ. A phone aimed again at the strip
 * ("Look again" after the capture) is shifted, a little turned and nearer or farther.
 */
class ViewFit(val a: Float, val b: Float, val tx: Float, val ty: Float) {
    val scale: Float get() = hypot(a, b)
    val degrees: Float get() = Math.toDegrees(kotlin.math.atan2(b, a).toDouble()).toFloat()
    fun x(px: Float, py: Float): Float = a * px - b * py + tx
    fun y(px: Float, py: Float): Float = b * px + a * py + ty

    /** The capture pixel shown at ([qx], [qy]) now. */
    fun inverse(qx: Float, qy: Float): Pair<Float, Float> {
        val n = a * a + b * b
        val dx = qx - tx
        val dy = qy - ty
        return (a * dx + b * dy) / n to (-b * dx + a * dy) / n
    }

    /** This view after [g]: p -> this(g(p)). */
    fun after(g: ViewFit): ViewFit = ViewFit(a * g.a - b * g.b, a * g.b + b * g.a, x(g.tx, g.ty), y(g.tx, g.ty))

    /** Where the view moved at ([x], [y]) (capture pixels): as a [Shift]. */
    fun shiftAt(x: Float, y: Float, score: Float = 1f): Shift = Shift(x(x, y) - x, y(x, y) - y, score)

    /** Turned or scaled noticeably (worth naming in the details). */
    val turned: Boolean get() = abs(degrees) >= 0.3f || abs(scale - 1f) >= 0.01f

    override fun toString(): String = "turned %.1f°, scale %.3f".format(degrees, scale)

    companion object {
        /** A view turned by more than this, or scaled beyond [MIN_SCALE]..[MAX_SCALE], is not the same view. */
        const val MAX_DEGREES = 15f
        const val MIN_SCALE = 0.45f
        const val MAX_SCALE = 2.2f

        fun translation(dx: Float, dy: Float) = ViewFit(1f, 0f, dx, dy)

        /** Least squares similarity taking [p] to [q] (at least 2 points apart; 1 point: a shift). */
        fun fit(p: List<Pair<Float, Float>>, q: List<Pair<Float, Float>>): ViewFit? {
            if (p.isEmpty()) return null
            val pcx = p.map { it.first }.average()
            val pcy = p.map { it.second }.average()
            val qcx = q.map { it.first }.average()
            val qcy = q.map { it.second }.average()
            var sa = 0.0
            var sb = 0.0
            var n = 0.0
            for (k in p.indices) {
                val ax = p[k].first - pcx
                val ay = p[k].second - pcy
                val bx = q[k].first - qcx
                val by = q[k].second - qcy
                sa += ax * bx + ay * by
                sb += ax * by - ay * bx
                n += ax * ax + ay * ay
            }
            if (n < 1.0) return translation((qcx - pcx).toFloat(), (qcy - pcy).toFloat())
            val a = sa / n
            val b = sb / n
            return ViewFit(a.toFloat(), b.toFloat(), (qcx - (a * pcx - b * pcy)).toFloat(), (qcy - (b * pcx + a * pcy)).toFloat())
        }

        /**
         * The view that most of [p] → [q] agree on within [tolerance] px: Pair(fit, the indices
         * that agree), or null if fewer than [minAgree] do. Every single point (a shift) and
         * every pair (a shift, turn and scale within the limits) is a candidate; a shift wins
         * ties (the simpler view). Points the capture placed wrongly (a neighbour's glow in a
         * coil) disagree in their own directions and are left out.
         */
        fun robust(p: List<Pair<Float, Float>>, q: List<Pair<Float, Float>>, tolerance: Float, minAgree: Int = 3): Pair<ViewFit, List<Int>>? {
            fun agreeing(f: ViewFit) = p.indices.filter { hypot(f.x(p[it].first, p[it].second) - q[it].first, f.y(p[it].first, p[it].second) - q[it].second) <= tolerance }
            fun plausible(f: ViewFit) = abs(f.degrees) <= MAX_DEGREES && f.scale in MIN_SCALE..MAX_SCALE
            fun shiftOf(set: List<Int>) = translation(set.map { q[it].first - p[it].first }.average().toFloat(), set.map { q[it].second - p[it].second }.average().toFloat())
            fun rms(f: ViewFit, set: List<Int>) = kotlin.math.sqrt(set.sumOf { val dx = f.x(p[it].first, p[it].second) - q[it].first; val dy = f.y(p[it].first, p[it].second) - q[it].second; (dx * dx + dy * dy).toDouble() } / set.size)
            // a shift: the simple view, the usual one
            var shift: List<Int> = emptyList()
            for (i in p.indices) {
                val s = agreeing(translation(q[i].first - p[i].first, q[i].second - p[i].second))
                if (s.size > shift.size) shift = s
            }
            if (shift.isNotEmpty()) shift = agreeing(shiftOf(shift)).takeIf { it.size >= shift.size } ?: shift
            // turned or scaled: two points define it, so it needs more support than a shift (at
            // least [MIN_TURN_SUPPORT], and more than the best shift), or three points that fit
            // any view would pass for one (clock LEDs close together in a coil)
            var turn: List<Int> = emptyList()
            for (i in p.indices) for (j in i + 1 until p.size) {
                if (hypot(p[i].first - p[j].first, p[i].second - p[j].second) < 8f * tolerance) continue
                val f = fit(listOf(p[i], p[j]), listOf(q[i], q[j])) ?: continue
                if (!plausible(f)) continue
                val s = agreeing(f)
                if (s.size > turn.size) turn = s
            }
            if (turn.size >= max(MIN_TURN_SUPPORT, minAgree) && turn.size > shift.size) {
                val f = fit(turn.map { p[it] }, turn.map { q[it] })
                if (f != null && plausible(f)) {
                    val again = agreeing(f)
                    val g = if (again.size >= turn.size) fit(again.map { p[it] }, again.map { q[it] }) else null
                    return if (g != null && plausible(g)) g to again else f to turn
                }
            }
            if (shift.size < minAgree) return null
            val t = shiftOf(shift)
            // all agree on a shift, but a small turn fits them clearly better (by half, and by more than a pixel)
            if (shift.size >= MIN_TURN_SUPPORT) {
                val f = fit(shift.map { p[it] }, shift.map { q[it] })
                if (f != null && plausible(f) && rms(f, shift) < 0.5 * rms(t, shift) && rms(t, shift) > 1.0) return f to shift
            }
            return t to shift
        }

        /** [robust]: a turned or scaled view needs at least this many clock LEDs that agree. */
        const val MIN_TURN_SUPPORT = 4
    }
}
