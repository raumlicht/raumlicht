package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
import de.soerface.raumlicht.wled.rgb
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** How the missed LEDs are looked for again. */
enum class RefineMode {
    /**
     * One LED at a time (or a few that cannot be confused), each against a dark frame
     * ([SingleLedLook]): unambiguous also where LEDs overlap in the picture (a coiled strip).
     */
    SINGLE,

    /** All of them at once with a short Gray code of their own and anchor LEDs ([RefineMissing]). */
    CODED,
}

/** Tunables of [RefineMissing]. Defaults are what the app uses. */
data class RefineConfig(
    val mode: RefineMode = RefineMode.SINGLE,
    /** At most this many missed LEDs are looked for again (the shortest gaps first). */
    val maxLeds: Int = 30,
    /**
     * Gaps of up to this many LEDs between found ones are looked into. Longer gaps are most
     * likely out of sight (the back of a tree in a 3D view, behind a cupboard).
     */
    val maxGap: Int = 16,
    /** Before the first and after the last found LED of a strip, this many LEDs are looked for. */
    val beyondEnds: Int = 4,
    /** Found LEDs lit dimly in every frame: where they show up tells whether the camera moved. */
    val anchors: Int = 6,
    /** Anchors keep at least this many LED spacings from the missed LEDs (their glow must not reach them). */
    val anchorClearance: Float = 4f,
    /** Brightness of the missed LEDs against the capture's LED level (at most 255): partly hidden ones show more. */
    val levelFactor: Float = 2f,
    /** The anchors' light against the capture's LED level, per channel (a dim blue: easy to tell apart, still seen in luma). */
    val anchorRgb: List<Float> = listOf(0f, 0.3f, 0.9f),
    /** After taking out their common shift, the anchors may disagree by this much (else the phone turned). */
    val maxAnchorSpreadPx: Float = 1.5f,
    /** How far the view may have moved from the capture's first frame (search range), in pixels. */
    val maxShiftPx: Int = 64,
    /** Attempts if the anchors show that the phone moved too much. */
    val attempts: Int = 2,
    /**
     * Only these LEDs may be looked for (the 3D walk: those that still need work, not those
     * already located from other views); null: every missed one.
     */
    val only: Set<Int>? = null,
    /** Of [only], these come first (the 3D walk: LEDs not seen in any view yet), then the shortest gaps. */
    val preferred: Set<Int> = emptySet(),
    /** [RefineMode.SINGLE]: at most this many missed LEDs (about 0.1 s each). */
    val singleMaxLeds: Int = 60,
    /** [RefineMode.SINGLE]: gaps of up to this many LEDs (the 3D walk: [maxGap]); the 2D capture looks into every gap. */
    val singleMaxGap: Int = Int.MAX_VALUE,
    /** [RefineMode.SINGLE]: this many LEDs beyond each found end of a strip. */
    val singleBeyondEnds: Int = Int.MAX_VALUE,
    /** [RefineMode.SINGLE]: at most this many LEDs light in one frame (only those that cannot be confused). */
    val singleGroup: Int = 4,
    /** [RefineMode.SINGLE]: found LEDs that do not fit the strip ([SinglePlan.suspects]) are looked for again too. */
    val relookSuspects: Boolean = true,
) {
    /**
     * Frames of one refine sequence at most: [RefineMode.CODED] all on, all off, the code bits
     * ([maxLeds] LEDs); [RefineMode.SINGLE] see [SingleLedLook.maxFrames].
     */
    val maxFrames: Int get() = when (mode) {
        RefineMode.CODED -> 2 + CalibrationPatterns.bitsFor(maxLeds + 1)
        RefineMode.SINGLE -> SingleLedLook.maxFrames(singleMaxLeds)
    }
}

/** Why the look for missed LEDs found nothing or did not run (the UI words it). */
enum class RefineIssue {
    /** The capture itself failed. */
    CAPTURE_FAILED,
    /** Every LED was found. */
    NOTHING_MISSED,
    /** Missed LEDs, but none this look can handle (e.g. no found LEDs to compare with). */
    NOTHING_TO_LOOK_FOR,
    /** The strip did not show the look's patterns. */
    STRIP_DID_NOT_SWITCH,
    /** The phone moved or turned too much since the capture. */
    MOVED,
    /** The picture could not be matched, and the phone seems much farther away than during the capture (or the LEDs run together). */
    TOO_FAR,
    /** The picture could not be matched, and the phone seems much nearer than during the capture. */
    TOO_NEAR,
    /** It ran, but none of the missed LEDs showed up (hidden, or out of the picture). */
    NONE_SEEN,
    /** Something went wrong (an exception; see the details). */
    FAILED,
}

/**
 * Which missed LEDs to look for again, and which found LEDs serve as anchors.
 * [leds]: the missed LEDs, by index; LED leds[j] gets the code [code] (j). [anchors]: found LEDs,
 * far from the missed ones.
 */
class RefinePlan(val leds: IntArray, val anchors: IntArray) {
    /** Code bits: codes 1..n (never 0, every missed LED is lit at least once). */
    val bits: Int = CalibrationPatterns.bitsFor(leds.size + 1)

    /** The code of missed LED number [j]: the Gray code of j + 1 (neighbours in the list differ in one bit). */
    fun code(j: Int): Int = CalibrationPatterns.gray(j + 1)

    companion object {
        /**
         * Null if there is nothing to look for (every LED found, or too few found for anchors and
         * the strip prior). Missed LEDs in gaps of up to [RefineConfig.maxGap] between found ones,
         * and up to [RefineConfig.beyondEnds] beyond each found end of a strip, the shortest gaps
         * first, at most [RefineConfig.maxLeds].
         */
        fun of(leds: List<DetectedLed>, spacingPx: Float, stripBreaks: List<Int>, config: RefineConfig): RefinePlan? {
            val n = leds.size
            val found = BooleanArray(n) { !leds[it].estimated }
            if (found.count { it } < 4 || spacingPx <= 0f) return null
            val chosen = choose(leds, stripBreaks, config.maxGap, config.beyondEnds, config.maxLeds, config.only, config.preferred).sorted()
            if (chosen.isEmpty()) return null
            val anchors = anchors(leds, found, chosen, spacingPx, config) ?: return null
            return RefinePlan(chosen.toIntArray(), anchors)
        }

        /**
         * The missed LEDs to look for, in priority order: those in gaps of up to [maxGap] between
         * found ones and up to [beyondEnds] beyond each found end of a strip, the shortest gaps
         * first (whole gaps), at most [maxLeds]. With [only] (the 3D walk): single LEDs of those,
         * [preferred] first, then by gap.
         */
        internal fun choose(
            leds: List<DetectedLed>,
            stripBreaks: List<Int>,
            maxGap: Int,
            beyondEnds: Int,
            maxLeds: Int,
            only: Set<Int>?,
            preferred: Set<Int>,
        ): List<Int> {
            val n = leds.size
            val found = BooleanArray(n) { !leds[it].estimated }
            val gapLimit = min(maxGap, n)
            val beyond = min(beyondEnds, n)
            val breaks = (listOf(0) + stripBreaks.filter { it in 1 until n }.sorted() + n).distinct()
            // (priority, LEDs): interior gaps by length, then the ends
            val groups = ArrayList<Pair<Int, List<Int>>>()
            for ((a, b) in breaks.zipWithNext()) {
                val f = (a until b).filter { found[it] }
                if (f.isEmpty()) continue // a strip not in view at all
                for ((p, q) in f.zipWithNext()) {
                    val gap = q - p - 1
                    if (gap in 1..gapLimit) groups += gap to (p + 1 until q).toList()
                }
                val before = (max(a, f.first() - beyond) until f.first()).toList()
                if (before.isNotEmpty()) groups += (gapLimit + before.size) to before
                val after = (f.last() + 1..min(b - 1, f.last() + beyond)).toList()
                if (after.isNotEmpty()) groups += (gapLimit + after.size) to after
            }
            val chosen = ArrayList<Int>()
            if (only == null) {
                for ((_, g) in groups.sortedBy { it.first }) if (chosen.size + g.size <= maxLeds) chosen += g
            } else {
                // the 3D walk: single LEDs that still need work, the preferred first, then by gap
                chosen += groups.flatMap { (pri, g) -> g.filter { it in only }.map { it to pri } }
                    .sortedWith(compareBy({ if (it.first in preferred) 0 else 1 }, { it.second }, { it.first }))
                    .take(maxLeds).map { it.first }
            }
            return chosen
        }

        /** Found LEDs far from the missed ones, spread out (farthest point sampling); null if fewer than 2. */
        private fun anchors(leds: List<DetectedLed>, found: BooleanArray, missed: List<Int>, spacing: Float, config: RefineConfig): IntArray? {
            val near = missed.flatMap { (it - 2)..(it + 2) }.toSet()
            fun pool(clearance: Float) = leds.indices.filter { i ->
                found[i] && i !in near && missed.all { m -> hypot(leds[i].x - leds[m].x, leds[i].y - leds[m].y) >= clearance * spacing }
            }
            var pool = pool(config.anchorClearance)
            if (pool.size < 2) pool = pool(0.6f * config.anchorClearance)
            if (pool.size < 2) return null
            val mx = missed.map { leds[it].x }.average().toFloat()
            val my = missed.map { leds[it].y }.average().toFloat()
            val out = ArrayList<Int>()
            out += pool.maxBy { hypot(leds[it].x - mx, leds[it].y - my) }
            while (out.size < min(config.anchors, pool.size)) {
                out += pool.filter { it !in out }.maxBy { i -> out.minOf { a -> hypot(leds[i].x - leds[a].x, leds[i].y - leds[a].y) } }
            }
            return out.sorted().toIntArray()
        }
    }
}

/** A frame of the refine sequence. */
sealed interface RefineStep {
    /** Every missed LED on (plus the anchors). */
    data object On : RefineStep

    /** Only the anchors. */
    data object Off : RefineStep

    /** The missed LEDs whose code has [bit] set (plus the anchors). */
    data class Bit(val bit: Int) : RefineStep
}

/** The refine sequence: on, off, one frame per code bit (fine and coarse alternating); 2 + ceil(log2(n + 1)) frames. */
class RefinePatterns(val ledCount: Int, val plan: RefinePlan, val level: Int, anchorRgb: List<Float>) {
    val steps: List<RefineStep> = listOf(RefineStep.On, RefineStep.Off) + CalibrationPatterns.bitOrder(plan.bits).map { RefineStep.Bit(it) }

    private val on = rgb(level, level, level)
    private val anchor = rgb(
        (anchorRgb[0] * level).roundToInt().coerceIn(0, 255),
        (anchorRgb[1] * level).roundToInt().coerceIn(0, 255),
        (anchorRgb[2] * level).roundToInt().coerceIn(0, 255),
    )
    private val slot = IntArray(ledCount) { -1 }.also { s -> plan.leds.forEachIndexed { j, i -> s[i] = j } }
    private val isAnchor = BooleanArray(ledCount).also { a -> for (i in plan.anchors) a[i] = true }

    fun frame(step: RefineStep): LedFrame = LedFrame(ledCount) { i ->
        val j = slot[i]
        when {
            isAnchor[i] -> anchor
            j < 0 -> 0
            step == RefineStep.On -> on
            step is RefineStep.Bit && (plan.code(j) shr step.bit) and 1 == 1 -> on
            else -> 0
        }
    }
}

/** What [RefineMissing.run] did. [result]: the calibration with the recovered LEDs (the input if none). */
class RefineOutcome(
    val result: CalibrationResult,
    /** Missed LEDs looked for (0: not run, see [message]). */
    val tried: Int,
    val recovered: Int,
    /** Decoded, but dropped by the plausibility checks (strip order, too close to a found LED). */
    val rejected: Int = 0,
    val frames: Int = 0,
    val millis: Double = 0.0,
    /** Where the anchors showed the view had moved since the capture. */
    val shift: Shift? = null,
    val retakes: Int = 0,
    /** Why it was not run or stopped; null if it ran (English, for the details). */
    val message: String? = null,
    /** [message] for the UI; null if it ran (see [issueShown]). */
    val issue: RefineIssue? = null,
    /** [RefineMode.SINGLE]: missed LEDs whose frame the camera never showed cleanly. */
    val unseenFrames: Int = 0,
    /** Run as [RefineMode.SINGLE]. */
    val single: Boolean = false,
    /** [RefineMode.SINGLE]: LEDs dropped because another spot was nearly as bright. */
    val ambiguous: Int = 0,
    /** [RefineMode.SINGLE]: found LEDs whose glow reached far to one side (a reflection?), kept at their core, trusted less. */
    val haloFlagged: Int = 0,
    /** [RefineMode.SINGLE]: the clock LEDs used, their disagreement, the gyroscope (for the details). */
    val clocks: String? = null,
    /** [RefineMode.SINGLE]: found LEDs that did not fit the strip, looked for again (not in [tried]). */
    val suspects: Int = 0,
    /** ... and how many of them were moved by more than a spacing. */
    val relocated: Int = 0,
) {
    /** What the Check step should say about a look that found nothing; null if it found some. */
    val issueShown: RefineIssue? get() = if (recovered > 0) null else issue ?: if (tried > 0) RefineIssue.NONE_SEEN else null

    fun summary(): String = if (tried == 0 && suspects == 0) "Refine missing LEDs: ${message ?: "nothing to look for"}" else buildString {
        append("Refine missing LEDs${if (single) " (single LEDs)" else ""}: looked for $tried, found $recovered")
        if (suspects > 0) append(", $suspects found LEDs that did not fit the strip looked at again, $relocated moved")
        if (rejected > 0) append(" ($rejected dropped by the strip order)")
        if (ambiguous > 0) append(", $ambiguous ambiguous")
        if (haloFlagged > 0) append(", $haloFlagged with a glow off to one side")
        if (unseenFrames > 0) append(", $unseenFrames never shown cleanly")
        append(", %d frames, %.1f s".format(frames, millis / 1000))
        shift?.let { append(", view moved %.1f px".format(it.magnitude)) }
        if (retakes > 0) append(", $retakes re-takes")
        message?.let { append(" – $it") }
        if (message == null) clocks?.let { append("; $it") }
    }
}

/**
 * Experimental "refine missing LEDs": after a capture, the LEDs it did not find (likely partly
 * hidden or hard to see, see [RefinePlan]) get a short code of their own while every found LED
 * stays dark, so their light no longer competes with their neighbours' glow; they shine brighter
 * than in the capture ([RefineConfig.levelFactor]). A few found LEDs far from them light dimly in
 * blue in every frame: anchors. Where they show up against where the capture found them gives
 * each frame's shift (compensated), and if they disagree among themselves the phone turned:
 * the sequence is taken again, at most [RefineConfig.attempts] times. LEDs decoded here are
 * merged into the result only if they fit the strip (near their nearest found neighbours by
 * index, as in [CalibrationDecoder]) and do not sit on a found LED.
 *
 * Timing: the first frame waits for the found LEDs to go dark (that also measures the latency);
 * the others wait 1.25 times the slowest latency seen, and a frame that differs from the next one
 * (exposed while the LEDs switched) is replaced by it. The missed LEDs may be invisible, so their
 * own change cannot be waited for.
 */
class RefineMissing(
    private val output: LedOutput,
    private val source: FrameSource,
    private val calibration: CalibrationConfig,
    private val clock: () -> Long = System::nanoTime,
    private val motion: MotionProbe? = null,
    private val motionConfig: MotionConfig = MotionConfig(),
    /** Several devices: the largest time between the first and the last showing a pattern (see [CalibrationRunner]). */
    private val deviceSpreadNanos: Long = 0,
) {
    private val config = calibration.refine

    /**
     * Looks for the LEDs [result] missed. [outcome]: its capture (all-on and all-off locate the
     * anchors); [level]: the LED level the capture ended with; [latencyNanos]: its slowest
     * pattern-to-frame time.
     */
    suspend fun run(
        outcome: CaptureOutcome.Completed,
        result: CalibrationResult,
        level: Int,
        latencyNanos: Long,
        onProgress: (frame: Int, total: Int) -> Unit = { _, _ -> },
    ): RefineOutcome {
        if (!result.success) return RefineOutcome(result, 0, 0, message = "the capture failed", issue = RefineIssue.CAPTURE_FAILED)
        val suspects = config.mode == RefineMode.SINGLE && config.relookSuspects &&
            (SinglePlan.suspects(result.leds, result.stats.medianSpacingPx, calibration.stripBreaks).isNotEmpty() || SinglePlan.looseLeds(result.leds, result.stats.medianSpacingPx).isNotEmpty())
        if (result.leds.none { it.estimated } && !suspects) return RefineOutcome(result, 0, 0, message = "every LED was found", issue = RefineIssue.NOTHING_MISSED)
        if (config.mode == RefineMode.SINGLE) {
            return SingleLedLook(output, source, calibration, clock, deviceSpreadNanos, motion, motionConfig, outcome.endNanos).run(outcome, result, level, latencyNanos, onProgress)
        }
        val spacing = result.stats.medianSpacingPx
        // null also if no found LED is far enough from every missed one to serve as an anchor:
        // in a compact, coiled strip every found LED is near some missed one (issue #6)
        val plan = RefinePlan.of(result.leds, spacing, calibration.stripBreaks, config)
            ?: return RefineOutcome(result, 0, 0, message = "no missed LED near found ones, or no anchor LEDs far from them", issue = RefineIssue.NOTHING_TO_LOOK_FOR)
        val patterns = RefinePatterns(output.ledCount, plan, (level * config.levelFactor).roundToInt().coerceIn(1, 255), config.anchorRgb)
        val scene = Scene(outcome, result, plan, spacing)
        val start = clock()
        var frames = 0
        var retakes = 0
        var last: Decoded? = null
        for (attempt in 0 until config.attempts) {
            val captured = capture(patterns, scene, latencyNanos, onProgress) ?: return RefineOutcome(
                result, plan.leds.size, 0, frames = frames, millis = (clock() - start) / 1e6, message = "the strip did not switch",
                issue = RefineIssue.STRIP_DID_NOT_SWITCH,
            )
            frames += captured.frames
            retakes += captured.retakes
            val d = decode(captured.images, scene, patterns)
            last = d
            if (d.moved == null) break
        }
        val d = last!!
        val millis = (clock() - start) / 1e6
        if (d.moved != null) return RefineOutcome(result, plan.leds.size, 0, 0, frames, millis, null, retakes, d.moved, RefineIssue.MOVED)
        val merged = merge(result, d.positions, plan.leds.size, calibration)
        return RefineOutcome(merged, plan.leds.size, d.positions.size, d.rejected, frames, millis, d.shift, retakes)
    }

    /** The capture's view of the scene, for locating the anchors. */
    private class Scene(outcome: CaptureOutcome.Completed, val result: CalibrationResult, val plan: RefinePlan, val spacing: Float) {
        val on: GrayImage = outcome.captures.getValue(PatternStep.AllOn)
        /** All-off aligned with all-on (the ambient light, reference coordinates). */
        val off: GrayImage = outcome.captures.getValue(PatternStep.AllOff).let { img ->
            val s = result.shifts[PatternStep.AllOff]
            if (s != null && s.magnitude > 0.05f && s.score > 0.3f) img.shifted(s.dx, s.dy) else img
        }
        val noise = CalibrationDecoder.robustSigma((on - off).data)
        /** Where the capture's last frame was (the view drifts on from there), as measured while capturing. */
        val lastShift: Shift = outcome.captures.keys.lastOrNull()?.let { outcome.shifts[it] }?.takeIf { it.score >= 0.3f } ?: Shift.ZERO
        val leds = result.leds
        /** Found LEDs that go dark in the refine frames (sampled), to see the strip switch. */
        val watchDark: List<DetectedLed> = run {
            val skip = (plan.leds.toList() + plan.anchors.toList()).toSet()
            val f = leds.filter { !it.estimated && it.index !in skip }
            val step = max(1, f.size / 40)
            f.filterIndexed { k, _ -> k % step == 0 }
        }
        /** Pixels near the missed LEDs and the found ones: a frame exposed while the LEDs switched differs there from the next. */
        val watch: IntArray = run {
            val w = on.width
            val h = on.height
            val r = max(2, ceil(0.6f * spacing).toInt())
            val set = HashSet<Int>()
            val pts = plan.leds.map { leds[it] } + watchDark
            for (l in pts) {
                val cx = l.x.roundToInt()
                val cy = l.y.roundToInt()
                for (y in max(0, cy - r)..min(h - 1, cy + r)) for (x in max(0, cx - r)..min(w - 1, cx + r)) set += y * w + x
            }
            set.toIntArray()
        }
    }

    private class Captured(val images: Map<RefineStep, GrayImage>, val frames: Int, val retakes: Int)

    private suspend fun frameAfter(t: Long): CameraFrame =
        withTimeoutOrNull(CalibrationRunner.FRAME_TIMEOUT_MILLIS) { source.frameAfter(t) } ?: throw NoCameraFramesException()

    /** Shows every refine pattern and takes its frame; null if the strip did not switch at all. */
    private suspend fun capture(patterns: RefinePatterns, scene: Scene, latencyNanos: Long, onProgress: (Int, Int) -> Unit): Captured? {
        val images = LinkedHashMap<RefineStep, GrayImage>()
        var latency = latencyNanos
        var retakes = 0
        var shots = 0
        val settle = calibration.settleMillis * 1_000_000
        for ((k, step) in patterns.steps.withIndex()) {
            var tries = 0
            while (true) {
                val before = if (k == 0) frameAfter(clock()) else null
                val shownAt = clock()
                output.show(patterns.frame(step))
                shots++
                var f: CameraFrame
                val bright = before?.let { brightFound(it.image, scene) }
                if (bright != null && bright.size >= 3) {
                    // wait for the found LEDs to go dark: the strip follows, and how fast
                    delay(calibration.settleMillis)
                    f = frameAfter(shownAt + settle)
                    val deadline = shownAt + calibration.settleExtensionMillis * 1_000_000
                    while (!dark(f.image, bright, scene) && f.timestampNanos < deadline) f = frameAfter(f.timestampNanos + 1)
                    if (!dark(f.image, bright, scene)) return null
                    latency = max(latency, f.timestampNanos - shownAt)
                } else {
                    val wait = max(settle, latency * 5 / 4 + WAIT_MARGIN_NANOS)
                    val ms = (shownAt + wait - clock()) / 1_000_000
                    if (ms > 0) delay(ms)
                    f = frameAfter(shownAt + wait)
                    while (f.exposureNanos != null && f.exposureNanos < shownAt + settle) f = frameAfter(f.timestampNanos + 1)
                }
                var next = frameAfter(f.timestampNanos + 1)
                if (differs(f.image, next.image, scene)) {
                    f = next
                    next = frameAfter(f.timestampNanos + 1)
                }
                val speed = motion?.takeIf { it.available }?.let { m ->
                    val from = f.exposureNanos ?: (f.timestampNanos - motionConfig.exposureWindowMillis * 1_000_000)
                    val to = next.exposureNanos ?: next.timestampNanos
                    if (to > from) m.pathPx(from, to) / ((to - from) / 1e9f) else 0f
                } ?: 0f
                if (speed > motionConfig.retakeSpeed && tries < MAX_TRIES) {
                    tries++
                    retakes++
                    waitUntilSteady()
                    continue
                }
                images[step] = f.image
                break
            }
            onProgress(k + 1, patterns.steps.size)
        }
        return Captured(images, shots, retakes)
    }

    private suspend fun waitUntilSteady() {
        val m = motion?.takeIf { it.available } ?: run { delay(300); return }
        val until = clock() + motionConfig.maxRetakeMillis * 1_000_000
        var since: Long? = null
        while (clock() < until) {
            val now = clock()
            if (m.speed() < motionConfig.steadySpeed) {
                val s = since ?: now.also { since = it }
                if (now - s >= motionConfig.steadyHoldMillis * 1_000_000) return
            } else {
                since = null
            }
            delay(30)
        }
    }

    /** Brightest value within [r] pixels of (x, y). */
    private fun peak(img: GrayImage, x: Float, y: Float, r: Int): Float {
        val cx = x.roundToInt()
        val cy = y.roundToInt()
        var best = -Float.MAX_VALUE
        for (yy in max(0, cy - r)..min(img.height - 1, cy + r)) for (xx in max(0, cx - r)..min(img.width - 1, cx + r)) best = max(best, img[xx, yy])
        return best
    }

    /** Found LEDs that are clearly lit in [img] (more than half of their all-on brightness). */
    private fun brightFound(img: GrayImage, scene: Scene): List<DetectedLed> = scene.watchDark.filter { l ->
        val d = peak(scene.on, l.x, l.y, 1) - peak(scene.off, l.x, l.y, 1)
        d > max(10f, 6f * scene.noise) && peak(img, l.x, l.y, 2) - peak(scene.off, l.x, l.y, 1) > 0.5f * d
    }

    /** Most of [bright] went dark in [img]. */
    private fun dark(img: GrayImage, bright: List<DetectedLed>, scene: Scene): Boolean {
        val n = bright.count { l ->
            val d = peak(scene.on, l.x, l.y, 1) - peak(scene.off, l.x, l.y, 1)
            peak(img, l.x, l.y, 2) - peak(scene.off, l.x, l.y, 2) < 0.35f * d
        }
        return n >= 0.7f * bright.size
    }

    /** [a] and [b] differ near the LEDs (one was exposed while they switched). */
    private fun differs(a: GrayImage, b: GrayImage, scene: Scene): Boolean {
        if (a.width != b.width || a.height != b.height || scene.watch.isEmpty()) return false
        val t = max(20f, 5f * scene.noise)
        var n = 0
        for (p in scene.watch) if (abs(a.data[p] - b.data[p]) > t) n++
        return n > PARTIAL_FRACTION * scene.watch.size
    }

    private class Decoded(
        /** Recovered LEDs: index to (x, y, confidence) in reference coordinates. */
        val positions: Map<Int, FloatArray>,
        val rejected: Int,
        val shift: Shift?,
        /** Why the frames could not be used (the anchors moved or were not seen), else null. */
        val moved: String?,
    )

    /**
     * Where the anchors are in [img], relative to where the capture found them, searching around
     * [guess]: the median offset; null with a reason if too few are seen or they disagree.
     */
    private fun anchorShift(img: GrayImage, scene: Scene, guess: Shift): Pair<Shift?, String?> {
        val ambient = if (guess.magnitude > 0.05f) scene.off.shifted(-guess.dx, -guess.dy) else scene.off
        val d = img - ambient
        val radius = max(2f, 0.6f * scene.spacing)
        val threshold = max(6f * scene.noise, 4f)
        val offsets = scene.plan.anchors.toList().mapNotNull { a ->
            val l = scene.leds[a]
            val c = CalibrationDecoder.glowCentroid(d, l.x + guess.dx, l.y + guess.dy, radius, threshold) ?: return@mapNotNull null
            floatArrayOf(c[0] - l.x, c[1] - l.y)
        }
        val need = max(2, (scene.plan.anchors.size + 1) / 2)
        if (offsets.size < need) return null to "only ${offsets.size} of ${scene.plan.anchors.size} anchor LEDs where expected (the phone moved or turned)"
        val mx = offsets.map { it[0] }.sorted()[offsets.size / 2]
        val my = offsets.map { it[1] }.sorted()[offsets.size / 2]
        val consistent = offsets.count { hypot(it[0] - mx, it[1] - my) <= config.maxAnchorSpreadPx }
        if (consistent < max(2, ceil(0.6 * offsets.size).toInt())) {
            return null to "the anchor LEDs moved against each other (the phone moved or turned)"
        }
        val inl = offsets.filter { hypot(it[0] - mx, it[1] - my) <= config.maxAnchorSpreadPx }
        return Shift(inl.map { it[0] }.average().toFloat(), inl.map { it[1] }.average().toFloat(), consistent.toFloat() / offsets.size) to null
    }

    private fun decode(images: Map<RefineStep, GrayImage>, scene: Scene, patterns: RefinePatterns): Decoded {
        val plan = scene.plan
        val offImg = images.getValue(RefineStep.Off)
        // coarse: the room (the capture's all-off against the off frame: ambient plus the dim
        // anchors), near where the capture ended; in a dark room (nothing but LEDs) the anchors
        // (a synthetic image of them) against the off frame minus the ambient
        val prior = scene.lastShift
        val room = Registration.estimate(scene.off, offImg, config.maxShiftPx, prior)
        var guess = if (room.score >= calibration.minRegistrationScore) room else {
            val synthetic = GrayImage(offImg.width, offImg.height)
            val sigma = (0.3f * scene.spacing).coerceIn(1f, 3f)
            for (a in plan.anchors) splat(synthetic, scene.leds[a].x, scene.leds[a].y, sigma)
            val ambient = if (prior.magnitude > 0.05f) scene.off.shifted(-prior.dx, -prior.dy) else scene.off
            val coarse = Registration.estimate(synthetic, offImg - ambient, config.maxShiftPx, prior)
            if (coarse.score >= 0.2f) coarse else prior
        }
        val shifts = HashMap<RefineStep, Shift>()
        // the off frame first, then the others from where the last one was
        for (step in listOf(RefineStep.Off) + patterns.steps.filter { it != RefineStep.Off }) {
            val (s, why) = anchorShift(images.getValue(step), scene, guess)
            if (s == null) return Decoded(emptyMap(), 0, null, why)
            if (s.magnitude > config.maxShiftPx) return Decoded(emptyMap(), 0, s, "the view moved %.0f px".format(s.magnitude))
            shifts[step] = s
            guess = s
        }
        val aligned = images.mapValues { (step, img) -> shifts.getValue(step).let { if (it.magnitude > 0.05f) img.shifted(it.dx, it.dy) else img } }
        val off = aligned.getValue(RefineStep.Off)
        val d = (aligned.getValue(RefineStep.On) - off).blurred(0.8f)
        val e = (0 until plan.bits).map { (aligned.getValue(RefineStep.Bit(it)) - off).blurred(0.8f) }
        val noise = CalibrationDecoder.robustSigma(d.data)
        val threshold = max(6f * noise, 3f)
        val w = d.width
        val h = d.height
        val n = plan.leds.size
        // votes per missed LED, away from the anchors (their glow cancels only up to the alignment)
        val anchorClear = 1.5f * scene.spacing
        val votes = Array(n) { ArrayList<FloatArray>() }
        val mm = calibration.minMargin
        for (y in 0 until h) for (x in 0 until w) {
            val p = y * w + x
            val dv = d.data[p]
            if (dv <= threshold) continue
            var code = 0
            var margin = Float.MAX_VALUE
            for (b in 0 until plan.bits) {
                val m = 2f * e[b].data[p] / dv - 1f
                if (m > 0f) code = code or (1 shl b)
                margin = min(margin, abs(m))
            }
            if (margin < mm) continue
            val j = CalibrationPatterns.fromGray(code) - 1
            if (j !in 0 until n) continue
            if (plan.anchors.any { a -> hypot(x - scene.leds[a].x, y - scene.leds[a].y) < anchorClear }) continue
            votes[j] += floatArrayOf(x.toFloat(), y.toFloat(), (dv - threshold) * min(margin, 1f), min(margin, 1f))
        }
        // each LED: the weighted centroid around its strongest votes
        val radius = (0.7f * scene.spacing).coerceAtLeast(1.5f)
        val candidates = HashMap<Int, FloatArray>()
        for (j in 0 until n) {
            val v = votes[j]
            if (v.size < MIN_PIXELS) continue
            val r2 = radius * radius
            val best = v.maxBy { a -> v.sumOf { b -> if ((a[0] - b[0]).let { it * it } + (a[1] - b[1]).let { it * it } <= r2) b[2].toDouble() else 0.0 } }
            var sw = 0f
            var sx = 0f
            var sy = 0f
            var sm = 0f
            var px = 0
            for (b in v) {
                val dx = b[0] - best[0]
                val dy = b[1] - best[1]
                if (dx * dx + dy * dy > r2) continue
                sw += b[2]
                sx += b[2] * b[0]
                sy += b[2] * b[1]
                sm += b[2] * b[3]
                px++
            }
            if (px < MIN_PIXELS || sw <= 0f) continue
            candidates[plan.leds[j]] = floatArrayOf(sx / sw, sy / sw, sw, sm / sw)
        }
        // plausibility: fit between the nearest found LEDs by index, not on top of a found LED
        val decoder = CalibrationDecoder(scene.leds.size, calibration)
        val leds = scene.leds
        val spacing = scene.spacing
        fun consistent(i: Int, x: Float, y: Float, j: Int) = hypot(x - leds[j].x, y - leds[j].y) <= abs(j - i) * spacing * 2.5f + spacing
        val accepted = HashMap<Int, FloatArray>()
        var rejected = 0
        for ((i, c) in candidates) {
            val below = (i - 1 downTo 0).firstOrNull { !leds[it].estimated || !decoder.sameStrip(i, it) }?.takeIf { decoder.sameStrip(i, it) }
            val above = (i + 1 until leds.size).firstOrNull { !leds[it].estimated || !decoder.sameStrip(i, it) }?.takeIf { decoder.sameStrip(i, it) }
            val sides = listOfNotNull(below, above)
            val fits = sides.isNotEmpty() && sides.all { consistent(i, c[0], c[1], it) }
            val onFound = leds.any { !it.estimated && it.index != i && hypot(c[0] - it.x, c[1] - it.y) < 0.5f * spacing }
            if (fits && !onFound) accepted[i] = c else rejected++
        }
        // two recovered LEDs on one spot: keep the stronger
        for (i in accepted.keys.toList()) {
            val a = accepted[i] ?: continue
            for (j in accepted.keys.toList()) {
                if (j == i) continue
                val b = accepted[j] ?: continue
                if (hypot(a[0] - b[0], a[1] - b[1]) < 0.5f * spacing) {
                    accepted.remove(if (a[2] >= b[2]) j else i)
                    rejected++
                }
            }
        }
        val strengths = accepted.values.map { it[2] }.sorted()
        val median = strengths.getOrNull(strengths.size / 2) ?: 1f
        val out = accepted.mapValues { (_, c) ->
            floatArrayOf(c[0], c[1], (0.5f * c[3] * (c[2] / median).coerceAtMost(1f)).coerceIn(0.1f, 0.5f))
        }
        return Decoded(out, rejected, shifts[RefineStep.Off], null)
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

    internal companion object {
        /** [result] with [recovered] (index to x, y, confidence) found; the rest interpolated again. */
        internal fun merge(
            result: CalibrationResult,
            recovered: Map<Int, FloatArray>,
            tried: Int,
            calibration: CalibrationConfig,
            /** Found LEDs looked at again and seen elsewhere. */
            corrected: Map<Int, FloatArray> = emptyMap(),
            /** Found LEDs that did not fit the strip and were not seen again: estimated now. */
            unconfirmed: Set<Int> = emptySet(),
        ): CalibrationResult {
            val ref = result.reference
            val base = result.leds.map { l ->
                (recovered[l.index] ?: corrected[l.index])?.let { DetectedLed(l.index, it[0], it[1], it[2], false) }
                    ?: if (l.index in unconfirmed) l.copy(estimated = true, confidence = 0f) else l
            }
            val leds = CalibrationDecoder(base.size, calibration).interpolated(base, ref.width, ref.height)
            val old = result.map!!
            val map = old.copy(leds = leds.map { MappedLed(it.index, (it.x + 0.5f) / ref.width, (it.y + 0.5f) / ref.height, it.confidence, it.estimated) })
            val stats = result.stats.copy(
                found = result.stats.found + recovered.size - unconfirmed.size,
                estimated = max(0, result.stats.estimated - recovered.size + unconfirmed.size),
                refineTried = tried,
                recovered = recovered.size,
                relocated = corrected.count { (i, c) -> hypot(c[0] - result.leds[i].x, c[1] - result.leds[i].y) > result.stats.medianSpacingPx },
            )
            return CalibrationResult(map, null, stats, leds, ref, result.shifts)
        }

        const val WAIT_MARGIN_NANOS = 40_000_000L
        const val PARTIAL_FRACTION = 0.02f
        const val MAX_TRIES = 3
        const val MIN_PIXELS = 3
    }
}
