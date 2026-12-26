package de.soerface.raumlicht.calibration

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Tunables of the calibration. Defaults are what the app uses. */
data class CalibrationConfig(
    /** White level (0..255) of lit LEDs during the capture. */
    val ledLevel: Int = CalibrationPatterns.DEFAULT_LEVEL,
    /**
     * After showing a pattern, take no frame from before (show time + this): the earliest a change
     * can show up (UDP, WLED, camera pipeline). From then on the first frame in which the LEDs
     * changed is taken (see [CalibrationRunner]); phones show a change after ~100-200 ms.
     */
    val settleMillis: Long = 70,
    /**
     * If a frame still looks like the previous pattern, keep taking frames for up to this long
     * (adapts to a slow network or device).
     */
    val settleExtensionMillis: Long = 1_500,
    /** Additional camera frames to drop after the settle time (0 = take the first one). */
    val skipFrames: Int = 0,
    /** Downscale camera frames so the longer side is at most this many pixels. */
    val maxSide: Int = 640,
    /** Compensate small camera translations (hand shake) by registering every frame. */
    val tolerateShake: Boolean = true,
    /**
     * With [tolerateShake]: largest accepted shift, as a fraction of the longer image side (the
     * registration's search range; 10 % ≈ 64 px ≈ 8° at 640 px).
     */
    val maxShiftFraction: Float = 0.10f,
    /** Without [tolerateShake]: largest accepted shift in pixels. */
    val steadyShiftPx: Float = 1.5f,
    /** Below this NCC score a frame's registration is considered unreliable (shift ignored). */
    val minRegistrationScore: Float = 0.3f,
    /** Per pixel, every bit must be decided by at least this fraction of the LED brightness. */
    val minMargin: Float = 0.3f,
    /**
     * Light every k-th LED in k extra frames to refine positions (0 = off). Measured in the
     * simulation they improve the mean error by only ~0.05 px (see CaptureModeComparisonTest),
     * so only the robust mode uses them.
     */
    val refineEvery: Int = 0,
    /**
     * Show every bit pattern's inverse as well (robust mode). Without (fast mode), a pixel's bit is
     * decided against the all-on and all-off frames: on if (pattern - off) > 0.5 (on - off).
     * The inverses make each bit independent of brightness changes between frames (a flickering
     * LED, auto exposure), at the cost of twice the bit frames.
     */
    val inverseFrames: Boolean = false,
    /**
     * Adapt to the LEDs' brightness in the camera (see [CalibrationRunner]): if all-on clips,
     * lower the LED level and retake all-on and all-off; if they still clip, add the sparse
     * frames (and the inverse frames when most LED pixels clip).
     */
    val adaptiveBrightness: Boolean = true,
    /** Fail if fewer than this fraction of the LEDs were detected. */
    val minFoundFraction: Float = 0.3f,
    /** The strip stopped following the stream: wait this long for it to respond again. */
    val stripRecoverMillis: Long = 10_000,
    /**
     * When the device (not the image) says it stopped following, retake the frames of this many
     * seconds before (WLED's realtime timeout 2.5 s plus the 1 s poll and a margin).
     */
    val stripRollbackMillis: Long = 4_500,
    /** Abort after this many drop-outs in one capture. */
    val maxStripRecoveries: Int = 4,
    /**
     * Experimental: colour patterns, three bits per frame in the LEDs' red, green and blue
     * channels (see [CalibrationPatterns.color]); 8 frames instead of 11. If the camera cannot
     * tell the channels apart well enough, the capture adds the grayscale bit frames.
     */
    val colorPatterns: Boolean = false,
    /**
     * Colour patterns: the camera's response (rows: camera R, G, B) to the LED channels (columns),
     * row-major, if known from an earlier capture with the same camera settings; then the three
     * primary frames are left out. Null: measured in every capture.
     */
    val colorMatrix: List<Float>? = null,
    /**
     * Colour patterns with a known [colorMatrix]: the LEDs' white (all-on minus all-off on the
     * LED core pixels) unmixed with it, scaled to its largest channel, when the matrix was
     * measured. After all-off the runner checks it again: if a channel differs by more than
     * [colorWhiteTolerance] (white balance or exposure changed, other LEDs), it measures the
     * primaries in this capture after all. Null: no check.
     */
    val colorWhite: List<Float>? = null,
    val colorWhiteTolerance: Float = 0.1f,
    /**
     * Colour patterns: if more than this fraction of the LED core pixels cannot decide a channel
     * by [minMargin], the capture adds the grayscale bit frames (and decodes those).
     */
    val colorFallbackFraction: Float = 0.25f,
    /**
     * Colour patterns, two-channel stage: if one colour channel is what leaves the pixels
     * undecided, show its bits again in the other two channels ([PatternStep.ColorRepair], 1-2
     * frames) before falling back to the grayscale bit frames (8).
     */
    val colorRepair: Boolean = true,
    /**
     * The two-channel stage is taken if, without the worst channel, at most this fraction of the
     * LED core pixels stays undecided (stricter than [colorFallbackFraction]: the repeated bits
     * add to the other channels' load; if it still fails, the grayscale frames follow anyway).
     */
    val colorRepairMaxUndecided: Float = 0.15f,
    /**
     * Experimental: after the capture, look again for the LEDs it missed ([RefineMissing]): only
     * they blink, in a short code of their own, while the found ones stay dark except a few
     * dim anchor LEDs that show whether the camera moved.
     */
    val refineMissing: Boolean = false,
    val refine: RefineConfig = RefineConfig(),
    /**
     * Several strips in one capture (a room): the LED indices where a new strip begins. LEDs
     * across such a boundary are not neighbours, so the strip prior (outliers, interpolation,
     * spacing) works per strip.
     */
    val stripBreaks: List<Int> = emptyList(),
    /**
     * Several devices: they show a pattern at slightly different times (each its own network
     * path); every frame is taken only once the slowest has switched (see [CalibrationRunner]).
     */
    val waitForSlowestDevice: Boolean = false,
) {
    /** The same settings with the robust sequence: inverse frames and sparse refinement frames. */
    fun robust(): CalibrationConfig = copy(inverseFrames = true, refineEvery = CalibrationPatterns.DEFAULT_REFINE_EVERY)
}

enum class FailureReason { MOTION, NOT_ENOUGH_LEDS }

data class CalibrationFailure(val reason: FailureReason, val message: String)

data class CalibrationStats(
    val ledCount: Int,
    val found: Int,
    val estimated: Int,
    val outliersRemoved: Int,
    /** Largest camera shift of any frame against the first reference frame, in pixels. */
    val maxShiftPx: Float,
    /** Shift of the repeated reference frame at the end against the first one, in pixels. */
    val endShiftPx: Float,
    /** Median image distance between consecutive LEDs, in pixels. */
    val medianSpacingPx: Float,
    /** LEDs whose position the sparse refinement frames corrected or found. */
    val refined: Int = 0,
    /** Fraction of the LED pixels that are clipped (255) in the all-on frame: overexposure. */
    val saturation: Float = 0f,
    /** Colour patterns: how they were decoded ("colour", "grayscale fallback"); null without. */
    val colorMode: String? = null,
    /** Colour patterns: the crosstalk matrix used (rows camera R, G, B; columns LED R, G, B). */
    val colorMatrix: List<Float>? = null,
    /** Colour patterns: [colorMatrix] was measured in this capture (the primary frames), not reused. */
    val colorMatrixMeasured: Boolean = false,
    /** Colour patterns: the unmixed white ([CalibrationConfig.colorWhite]) of this capture. */
    val colorWhite: List<Float>? = null,
    /**
     * Colour patterns: per channel (R, G, B) the margin by which the LED core pixels decide it
     * (10th percentile; 1 = clean, below [CalibrationConfig.minMargin] = undecided).
     */
    val colorMargins: List<Float>? = null,
    /** Refine missing LEDs ([RefineMissing]): how many missed LEDs were looked for again, null if not run. */
    val refineTried: Int? = null,
    /** Refine missing LEDs: how many of them were found. */
    val recovered: Int = 0,
    /** Refine missing LEDs: found LEDs that did not fit the strip, looked at again and moved by more than a spacing. */
    val relocated: Int = 0,
)

/** Pixel position of one LED in the reference frame, before normalization. */
data class DetectedLed(
    val index: Int,
    val x: Float,
    val y: Float,
    val confidence: Float,
    val estimated: Boolean,
)

/** The pixels that decode to one index, see [CalibrationDecoder.decodeRegions]. */
data class IndexRegion(
    val index: Int,
    val pixels: Int,
    /** Sum of the pixels' brightness above the LED threshold. */
    val weight: Float,
    /** Brightness-weighted centroid (pixels of the reference frame). */
    val x: Float,
    val y: Float,
    val minX: Int,
    val minY: Int,
    val maxX: Int,
    val maxY: Int,
    /** Mean bit margin of its pixels (1 = clean). */
    val margin: Float,
)

class IndexRegions(
    /** Per index; null where no pixel decoded to it. */
    val regions: List<IndexRegion?>,
    val reference: GrayImage,
    val failure: CalibrationFailure?,
    /** Lit pixels whose code was not clear (mixed light, motion). */
    val undecided: Int = 0,
    val shifts: Map<PatternStep, Shift> = emptyMap(),
)

class CalibrationResult(
    /** Null if the calibration failed, see [failure]. */
    val map: LedMap?,
    val failure: CalibrationFailure?,
    val stats: CalibrationStats,
    /** Per LED in pixel coordinates of [reference]; empty on failure. */
    val leds: List<DetectedLed>,
    /** The all-on reference frame, for display. */
    val reference: GrayImage,
    /** Shift of each captured frame against the reference (for diagnostics). */
    val shifts: Map<PatternStep, Shift>,
) {
    val success: Boolean get() = map != null
}

/**
 * Decodes the captured structured-light frames (see [CalibrationPatterns]) into LED positions.
 *
 * 1. Every frame is registered (translation) against the all-on reference; too much motion fails.
 * 2. D = all-on - all-off: where LEDs are. For every bit, E = pattern - inverse (robust mode) or
 *    E = 2 (pattern - all-off) - D (fast mode, no inverse frames: the bit is set where the pattern
 *    is brighter than half way between all-off and all-on); per pixel the bit is the sign of E,
 *    and |E| / D is its margin (ambient light cancels in both differences).
 * 3. Every pixel that is bright in D and decided in every bit votes for its (Gray-decoded) LED
 *    index, weighted by brightness and margin. Each LED's position is the weighted centroid of
 *    its votes around their peak.
 * 4. Outliers are dropped using the strip prior: LEDs with nearby indices must be near each
 *    other in the image (relative to the median LED spacing).
 * 5. Missing LEDs are interpolated along the strip from their found neighbours.
 * 6. Optionally every k-th LED is lit alone (k frames) and its isolated glow's centroid refines
 *    the position; this fixes the bias where neighbouring LEDs bloom into each other.
 */
class CalibrationDecoder(private val ledCount: Int, private val config: CalibrationConfig = CalibrationConfig()) {
    private val patterns = CalibrationPatterns(ledCount, config)

    /** Strip number of every LED (see [CalibrationConfig.stripBreaks]). */
    private val stripOf = IntArray(ledCount).also { s ->
        val breaks = config.stripBreaks.filter { it in 1 until ledCount }.toSortedSet()
        var strip = 0
        for (i in 0 until ledCount) {
            if (i in breaks) strip++
            s[i] = strip
        }
    }

    /** LEDs [i] and [j] are on the same strip. */
    private fun same(i: Int, j: Int): Boolean = stripOf[i] == stripOf[j]

    /** Index ranges of the strips. */
    private val strips: List<IntRange> = run {
        val out = ArrayList<IntRange>()
        var start = 0
        for (i in 1..ledCount) if (i == ledCount || stripOf[i] != stripOf[i - 1]) {
            out += start until i
            start = i
        }
        out
    }

    /**
     * [hints]: per-frame shifts against the all-on frame measured during the capture (see
     * [CaptureOutcome.Completed.shifts]); used where frames that are registered as a group
     * (a pattern and its inverse, the sparse frames) moved against each other.
     */
    fun decode(
        captures: Map<PatternStep, GrayImage>,
        createdAtMillis: Long = 0,
        hints: Map<PatternStep, Shift>? = null,
        /** Colour patterns: the RGB frames of the colour steps and of all-on / all-off. */
        colors: Map<PatternStep, ColorImage>? = null,
    ): CalibrationResult {
        val on = requireNotNull(captures[PatternStep.AllOn]) { "missing all-on frame" }
        for (step in patterns.steps) requireNotNull(captures[step]) { "missing frame $step" }
        // colour patterns, unless the capture fell back to the grayscale bit frames
        val grayBits = (0 until patterns.bits).all { PatternStep.Bit(it, false) in captures }
        colorCapture = if (grayBits || colors == null) null else colors
        // the two-channel stage: one channel's bits shown again in the other two
        val repair = captures.keys.filterIsInstance<PatternStep.ColorRepair>().firstOrNull()?.channel ?: -1
        colorPatterns = if (repair >= 0) patterns.with(repairChannel = repair) else patterns
        colorFallback = grayBits && captures.keys.any { it is PatternStep.ColorCode }
        colorInfo = null
        // the capture may have added inverse and sparse frames (bright LEDs, see CalibrationRunner)
        sparseSteps = captures.keys.filterIsInstance<PatternStep.Sparse>().sortedBy { it.phase }
            .takeIf { s -> s.size >= 2 && s.all { it.every == s.size } && s.indices.all { s[it].phase == it } } ?: emptyList()
        val w = on.width
        val h = on.height
        val maxShift = max(2, (config.maxShiftFraction * max(w, h)).roundToInt())
        val limit = if (config.tolerateShake) maxShift - 1f else config.steadyShiftPx

        // Pass 1: coarse registration by content that should be identical, then locate.
        var shifts = coarseShifts(captures, maxShift, hints)
        motionFailure(shifts, limit)?.let { return failed(it, shifts, on, null) }
        var located = locate(align(captures, shifts), shifts)

        // Pass 2 (hand shake): now that we know where every LED is, register each frame on its
        // own against a synthetic image of exactly the LEDs it lights, then locate again.
        // Skipped if pass 1 saw no motion at all (it is slightly less exact on overexposed LEDs).
        val moved = shifts.values.any { it.score >= config.minRegistrationScore && it.magnitude > FINE_PASS_MIN_SHIFT }
        if (config.tolerateShake && moved && located.failure == null) {
            shifts = fineShifts(captures, shifts, located, maxShift)
            motionFailure(shifts, limit)?.let { return failed(it, shifts, on, located) }
            val second = locate(align(captures, shifts), shifts)
            if (second.failure == null) located = second
        }
        located.failure?.let { return failed(it, shifts, on, located) }

        val leds = (0 until ledCount).map { i ->
            DetectedLed(i, located.xs[i], located.ys[i], if (located.found[i]) located.conf[i] else 0f, !located.found[i])
        }
        val map = LedMap(
            ledCount = ledCount,
            imageWidth = w,
            imageHeight = h,
            leds = leds.map { MappedLed(it.index, (it.x + 0.5f) / w, (it.y + 0.5f) / h, it.confidence, it.estimated) },
            createdAtMillis = createdAtMillis,
        )
        return CalibrationResult(map, null, stats(shifts, located), leds, on, shifts)
    }

    /**
     * Where each index's light is, as a whole: every pixel that decodes to it counts (not only
     * the peak around one LED, as in [decode]). For identifying devices, where an "LED" is a
     * whole strip lit at once ([DeviceIdentifier]). No strip prior, no interpolation. Null on
     * too much motion (see [IndexRegions.failure]).
     */
    fun decodeRegions(captures: Map<PatternStep, GrayImage>, hints: Map<PatternStep, Shift>? = null): IndexRegions {
        val on = requireNotNull(captures[PatternStep.AllOn]) { "missing all-on frame" }
        colorCapture = null
        sparseSteps = emptyList()
        val w = on.width
        val h = on.height
        val maxShift = max(2, (config.maxShiftFraction * max(w, h)).roundToInt())
        val limit = if (config.tolerateShake) maxShift - 1f else config.steadyShiftPx
        val shifts = coarseShifts(captures, maxShift, hints)
        motionFailure(shifts, limit)?.let { return IndexRegions(List(ledCount) { null }, on, it) }
        val bits = Bits(align(captures, shifts))
        val d = bits.d
        val mm = config.minMargin
        val n = IntArray(ledCount)
        val sw = DoubleArray(ledCount)
        val sx = DoubleArray(ledCount)
        val sy = DoubleArray(ledCount)
        val margins = DoubleArray(ledCount)
        val minX = IntArray(ledCount) { Int.MAX_VALUE }
        val minY = IntArray(ledCount) { Int.MAX_VALUE }
        val maxX = IntArray(ledCount) { -1 }
        val maxY = IntArray(ledCount) { -1 }
        var undecided = 0
        for (y in 0 until h) for (x in 0 until w) {
            val p = y * w + x
            if (!bits.decide(p)) continue
            var code = 0
            var margin = Float.MAX_VALUE
            for (b in 0 until patterns.bits) {
                val r = bits.r[b]
                if (r > 0f) code = code or (1 shl b)
                margin = min(margin, abs(r))
            }
            if (margin < mm) { undecided++; continue }
            val i = CalibrationPatterns.fromGray(code)
            if (i >= ledCount) { undecided++; continue }
            val wt = (d.data[p] - bits.threshold).toDouble()
            n[i]++
            sw[i] += wt
            sx[i] += wt * x
            sy[i] += wt * y
            margins[i] += min(margin, 1f).toDouble()
            if (x < minX[i]) minX[i] = x
            if (y < minY[i]) minY[i] = y
            if (x > maxX[i]) maxX[i] = x
            if (y > maxY[i]) maxY[i] = y
        }
        val regions = (0 until ledCount).map { i ->
            if (n[i] == 0) null else IndexRegion(
                i, n[i], sw[i].toFloat(), (sx[i] / sw[i]).toFloat(), (sy[i] / sw[i]).toFloat(),
                minX[i], minY[i], maxX[i], maxY[i], (margins[i] / n[i]).toFloat(),
            )
        }
        return IndexRegions(regions, on, null, undecided, shifts)
    }

    private fun stats(shifts: Map<PatternStep, Shift>, located: Located?): CalibrationStats {
        val reliable = shifts.values.filter { it.score >= config.minRegistrationScore }
        val end = shifts[PatternStep.AllOnAgain]
        val found = located?.found?.count { it } ?: 0
        return CalibrationStats(
            ledCount = ledCount,
            found = found,
            estimated = if (located?.failure == null && located != null) ledCount - found else 0,
            outliersRemoved = located?.outliers ?: 0,
            maxShiftPx = reliable.maxOfOrNull { it.magnitude } ?: 0f,
            endShiftPx = if (end != null && end.score >= config.minRegistrationScore) end.magnitude else -1f,
            medianSpacingPx = located?.spacing ?: 0f,
            refined = located?.refined ?: 0,
            saturation = located?.saturation ?: 0f,
            colorMode = when {
                colorCapture != null && colorPatterns.repairChannel >= 0 -> "colour, ${CHANNEL_NAMES[colorPatterns.repairChannel]} bits repeated in the other two channels"
                colorCapture != null -> "colour"
                colorFallback -> "grayscale fallback"
                else -> null
            },
            colorMatrix = colorInfo?.matrix?.toList(),
            colorMatrixMeasured = colorInfo?.measured == true,
            colorWhite = colorInfo?.white?.toList(),
            colorMargins = colorInfo?.margins?.toList(),
        )
    }

    private fun failed(f: CalibrationFailure, shifts: Map<PatternStep, Shift>, on: GrayImage, located: Located?) =
        CalibrationResult(null, f, stats(shifts, located), emptyList(), on, shifts)

    private fun motionFailure(shifts: Map<PatternStep, Shift>, limit: Float): CalibrationFailure? {
        val reliable = shifts.values.filter { it.score >= config.minRegistrationScore }
        val end = shifts[PatternStep.AllOnAgain]
        val endShift = if (end == null) 0f else if (end.score >= config.minRegistrationScore) end.magnitude else Float.MAX_VALUE
        val maxSeen = reliable.maxOfOrNull { it.magnitude } ?: 0f
        if (maxSeen <= limit && endShift <= limit) return null
        return CalibrationFailure(
            FailureReason.MOTION,
            "The camera moved during the capture. Prop the phone up or hold it still, then retry.",
        )
    }

    /** The sparse refinement frames of the capture being decoded (all phases of one k), else empty. */
    private var sparseSteps: List<PatternStep.Sparse> = emptyList()

    /** The capture being decoded uses colour patterns: its RGB frames (unaligned); else null. */
    private var colorCapture: Map<PatternStep, ColorImage>? = null
    /** Colour patterns that fell back to the grayscale bit frames. */
    private var colorFallback = false
    /** The colour sequence of the capture being decoded (with its repaired channel, if any). */
    private var colorPatterns: CalibrationPatterns = patterns
    /** Matrix and margins of the last colour decoding. */
    private var colorInfo: ColorBits.Info? = null

    /**
     * Shifts from content that should be identical without motion: the repeated all-on frame
     * against the first; the sum of each pattern and its inverse (every LED lit once, plus twice
     * the ambient) against all-on + all-off, likewise the sum of the sparse frames. Frames of a
     * group share the shift. All-off is registered by the background against all-on (if the
     * room is dark that fails, but then misaligning it does not matter).
     */
    private fun coarseShifts(captures: Map<PatternStep, GrayImage>, maxShift: Int, hints: Map<PatternStep, Shift>?): Map<PatternStep, Shift> {
        fun hint(step: PatternStep) = hints?.get(step)?.takeIf { it.score >= config.minRegistrationScore }
        // frames of a group that moved against each other (slow drift) cannot share one shift
        fun spread(steps: List<PatternStep>): Boolean {
            val hs = steps.map { hint(it) ?: return false }
            return hs.any { a -> hs.any { b -> hypot(a.dx - b.dx, a.dy - b.dy) > GROUP_SPREAD_PX } }
        }
        val on = captures.getValue(PatternStep.AllOn)
        val off = captures.getValue(PatternStep.AllOff)
        val shifts = LinkedHashMap<PatternStep, Shift>()
        shifts[PatternStep.AllOn] = Shift.ZERO
        shifts[PatternStep.AllOff] = Registration.estimate(on, off, maxShift, hint(PatternStep.AllOff)).let { if (it.score >= config.minRegistrationScore) it else Shift(0f, 0f, it.score) }
        val onOff = on + off
        for (b in 0 until patterns.bits) {
            val p = PatternStep.Bit(b, false)
            val n = PatternStep.Bit(b, true)
            if (p !in captures) continue // colour patterns
            if (n !in captures) {
                // No frame with the same content: the capture's shift if it measured one, else
                // against all-on (by the background; in the dark by the LEDs, which a subset of
                // them matches near zero). Either is biased by up to ~1 px when the LEDs bloom
                // (another set of LEDs); the per-frame pass registers each frame against its LEDs.
                shifts[p] = hint(p) ?: Registration.estimate(on, captures.getValue(p), maxShift, Shift.ZERO)
                continue
            }
            if (spread(listOf(p, n))) {
                shifts[p] = hint(p)!!
                shifts[n] = hint(n)!!
                continue
            }
            val s = Registration.estimate(onOff, captures.getValue(p) + captures.getValue(n), maxShift, hint(p))
            shifts[p] = s
            shifts[n] = s
        }
        if (sparseSteps.isNotEmpty() && spread(sparseSteps)) {
            for (st in sparseSteps) shifts[st] = hint(st)!!
        } else if (sparseSteps.isNotEmpty()) {
            var sum = captures.getValue(sparseSteps[0])
            for (st in sparseSteps.drop(1)) sum += captures.getValue(st)
            var refSum = on
            repeat(sparseSteps.size - 1) { refSum += off }
            val s = Registration.estimate(refSum, sum, maxShift, hint(sparseSteps[0]))
            for (st in sparseSteps) shifts[st] = s
        }
        captures[PatternStep.AllOnAgain]?.let { shifts[PatternStep.AllOnAgain] = Registration.estimate(on, it, maxShift, hint(PatternStep.AllOnAgain)) }
        // colour frames: like a bit frame without inverse
        for ((st, img) in captures) if (st.isColor) {
            shifts[st] = hint(st) ?: Registration.estimate(on, img, maxShift, Shift.ZERO)
        }
        return LinkedHashMap<PatternStep, Shift>().also { ordered -> for (st in captures.keys) ordered[st] = shifts.getValue(st) }
    }

    /** Per-frame shifts against a synthetic image of the LEDs each frame lights. */
    private fun fineShifts(
        captures: Map<PatternStep, GrayImage>,
        coarse: Map<PatternStep, Shift>,
        located: Located,
        maxShift: Int,
    ): Map<PatternStep, Shift> {
        val on = captures.getValue(PatternStep.AllOn)
        val sigma = (0.3f * located.spacing).coerceIn(1f, 3f)
        val shifts = LinkedHashMap(coarse)
        // the ambient light, in reference coordinates; each frame minus it (moved along with
        // the frame) leaves only its LEDs
        val offShift = coarse.getValue(PatternStep.AllOff)
        val off = captures.getValue(PatternStep.AllOff).let { if (offShift.magnitude > 0.05f) it.shifted(offShift.dx, offShift.dy) else it }
        fun register(step: PatternStep): Shift {
            val frame = patterns.frame(step)
            val synthetic = GrayImage(on.width, on.height)
            // decoded positions: the sparse refinement used frames that may be misaligned
            for (i in 0 until ledCount) {
                if (located.decodedFound[i] && frame[i] != 0) splat(synthetic, located.decodedXs[i], located.decodedYs[i], sigma)
            }
            val c = coarse.getValue(step)
            // the ambient moved to where it is in this frame (approximately, by the coarse shift)
            val ambient = if (c.magnitude > 0.05f) off.shifted(-c.dx, -c.dy) else off
            // near the coarse shift: a strip is periodic, a match a few LEDs away can score as well
            return Registration.estimate(synthetic, captures.getValue(step) - ambient, maxShift, c)
        }
        // The LED positions from pass 1 may be off as a whole; the all-on frame is the reference
        // by definition, so measure that offset on it and remove it from every frame's shift.
        val anchor = register(PatternStep.AllOn)
        if (anchor.score < config.minRegistrationScore) return coarse
        for (step in captures.keys) {
            if (step == PatternStep.AllOn || step == PatternStep.AllOff || step == PatternStep.AllOnAgain) continue
            val s = register(step)
            // keep the coarse shift if this frame shows too little to register on
            if (s.score >= config.minRegistrationScore) shifts[step] = Shift(s.dx - anchor.dx, s.dy - anchor.dy, s.score)
        }
        return shifts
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

    private fun align(captures: Map<PatternStep, GrayImage>, shifts: Map<PatternStep, Shift>): Map<PatternStep, GrayImage> =
        captures.mapValues { (step, img) ->
            val s = shifts[step] ?: Shift.ZERO
            if (s.score >= config.minRegistrationScore && s.magnitude > 0.05f) img.shifted(s.dx, s.dy) else img
        }

    /** LED positions found in aligned frames. Arrays are indexed by LED. */
    private class Located(
        val xs: FloatArray,
        val ys: FloatArray,
        val found: BooleanArray,
        val conf: FloatArray,
        val spacing: Float,
        val outliers: Int,
        val refined: Int,
        val saturation: Float,
        val failure: CalibrationFailure? = null,
        /** Decoded positions before the sparse refinement (for registration). */
        val decodedXs: FloatArray = xs,
        val decodedYs: FloatArray = ys,
        val decodedFound: BooleanArray = found,
    )

    private fun locate(aligned: Map<PatternStep, GrayImage>, shifts: Map<PatternStep, Shift>): Located {
        val on = aligned.getValue(PatternStep.AllOn)
        val off = aligned.getValue(PatternStep.AllOff)
        val w = on.width
        val h = on.height

        // 2. differences
        val bits: BitDecider = colorCapture?.let { colors ->
            val alignedColors = colors.mapValues { (step, img) ->
                val s = shifts[step] ?: Shift.ZERO
                if (s.score >= config.minRegistrationScore && s.magnitude > 0.05f) img.shifted(s.dx, s.dy) else img
            }
            ColorBits(colorPatterns, config, aligned, alignedColors).also { colorInfo = it.info(config.minMargin) }
        } ?: Bits(aligned)
        val d = bits.d
        val noise = bits.noise
        val threshold = bits.threshold
        var lit = 0
        var clipped = 0
        for (p in d.data.indices) if (d.data[p] > threshold) {
            lit++
            if (on.data[p] >= 250f) clipped++
        }
        val saturation = if (lit == 0) 0f else clipped.toFloat() / lit

        // 3. per-pixel votes
        val votes = Array(ledCount) { ArrayList<Vote>() }
        val mm = config.minMargin
        for (y in 0 until h) for (x in 0 until w) {
            val p = y * w + x
            val dv = d.data[p]
            if (!bits.decide(p)) continue
            var code = 0
            var margin = Float.MAX_VALUE
            for (b in 0 until patterns.bits) {
                val r = bits.r[b]
                if (r > 0f) code = code or (1 shl b)
                margin = min(margin, abs(r))
            }
            if (margin < mm) continue
            val index = CalibrationPatterns.fromGray(code)
            if (index >= ledCount) continue
            val m = min(margin, 1f)
            val weight = (dv - threshold) * ((m - mm) / (1f - mm) + 0.05f)
            votes[index] += Vote(x.toFloat(), y.toFloat(), weight, m)
        }

        // first pass with a generous radius to learn the LED spacing, then a tighter one
        val r1 = max(3f, 0.03f * max(w, h))
        var clusters = cluster(votes, r1)
        val spacing1 = medianSpacing(clusters)
        if (spacing1 > 0f) clusters = cluster(votes, (0.7f * spacing1).coerceIn(1.5f, r1))

        val strengths = clusters.filterNotNull().map { it.strength }.sorted()
        val medianStrength = if (strengths.isEmpty()) 0f else strengths[strengths.size / 2]
        for (i in clusters.indices) {
            val c = clusters[i] ?: continue
            if (c.strength < 0.1f * medianStrength) clusters[i] = null
        }

        // 4. outliers by the adjacency prior
        var outliers = 0
        var spacing = medianSpacing(clusters)
        val support = FloatArray(ledCount) { 1f }
        if (spacing > 0f) {
            fun consistent(i: Int, j: Int): Boolean {
                val a = clusters[i]!!
                val b = clusters[j]!!
                return hypot(a.x - b.x, a.y - b.y) <= abs(j - i) * spacing * 2.5f + spacing
            }
            /** Found LEDs within the index window around [i] consistent with it, and how many there are. */
            fun windowSupport(i: Int): Pair<Int, Int> {
                var neighbours = 0
                var ok = 0
                for (j in max(0, i - WINDOW)..min(ledCount - 1, i + WINDOW)) {
                    if (j == i || clusters[j] == null || !same(i, j)) continue
                    neighbours++
                    if (consistent(i, j)) ok++
                }
                return neighbours to ok
            }
            for (iteration in 0 until 4) {
                var removed = false
                for (i in 0 until ledCount) {
                    val c = clusters[i] ?: continue
                    val (neighbours, ok) = windowSupport(i)
                    support[i] = if (neighbours == 0) 0.5f else ok.toFloat() / neighbours
                    var outlier = neighbours >= 2 && ok == 0
                    if (!outlier && neighbours < 2) {
                        // Few neighbours by index (e.g. next to a hidden stretch): check against
                        // the nearest found LEDs on both sides, however far by index.
                        val far = nearestFound(clusters, i, 2)
                        if (far.isNotEmpty() && far.none { consistent(i, it) }) outlier = true
                    }
                    if (!outlier && ok == 0) {
                        // Unsupported and sitting on a well supported LED of a far-off index: most
                        // likely light of two overlapping LEDs (coils) decoding to a mixed code.
                        for (j in 0 until ledCount) {
                            if (same(i, j) && abs(j - i) <= 2 * WINDOW) continue
                            val o = clusters[j] ?: continue
                            if (hypot(c.x - o.x, c.y - o.y) > 0.75f * spacing) continue
                            if (windowSupport(j).second >= 2) {
                                outlier = true
                                break
                            }
                        }
                    }
                    if (outlier) {
                        clusters[i] = null
                        outliers++
                        removed = true
                    }
                }
                if (!removed) break
            }
            spacing = medianSpacing(clusters)
        }

        val xs = FloatArray(ledCount)
        val ys = FloatArray(ledCount)
        val conf = FloatArray(ledCount)
        val isFound = BooleanArray(ledCount)
        for (i in 0 until ledCount) {
            val c = clusters[i] ?: continue
            xs[i] = c.x
            ys[i] = c.y
            isFound[i] = true
            val strength = (c.strength / (0.5f * medianStrength)).coerceIn(0f, 1f)
            conf[i] = (strength * c.margin * (0.5f + 0.5f * support[i])).coerceIn(0f, 1f)
        }
        val foundCount = isFound.count { it }
        if (foundCount < max(2f, config.minFoundFraction * ledCount)) {
            return Located(
                xs, ys, isFound, conf, spacing, outliers, 0, saturation,
                CalibrationFailure(
                    FailureReason.NOT_ENOUGH_LEDS,
                    "Only $foundCount of $ledCount LEDs were found. Make sure the whole strip is " +
                        "inside the frame and the room is not too bright, then retry.",
                ),
            )
        }

        val decodedXs = xs.copyOf()
        val decodedYs = ys.copyOf()
        val decodedFound = isFound.copyOf()

        // 5. interpolation of the missing LEDs, 6. refinement with the sparse frames
        interpolateMissing(xs, ys, isFound, w, h)
        var refined = 0
        if (sparseSteps.isNotEmpty() && spacing > 0f) {
            val sparse = sparseSteps.map { (aligned.getValue(it) - off).blurred(0.6f) }
            refined = refine(sparse, xs, ys, isFound, conf, spacing, max(6f * noise, 2f), max(w, h))
            interpolateMissing(xs, ys, isFound, w, h)
            spacing = medianSpacing(xs, ys, isFound)
        }
        return Located(xs, ys, isFound, conf, spacing, outliers, refined, saturation, null, decodedXs, decodedYs, decodedFound)
    }

    /**
     * Per-pixel bit decisions from aligned frames. A bit whose inverse frame was captured is the
     * sign of E = pattern - inverse, its margin |E| / D (D = all-on - all-off). The other bits
     * (fast mode) are split per pixel: the pixel's level (minus all-off) in every such bit frame,
     * with 0 and D as the anchors of "own LED off" and "own LED on", sorted and split at the
     * largest gap; margin = distance from the split over half the range. Not simply at D / 2:
     * a dimmer frame (a flickering LED) still falls on the right side of the gap, and where
     * all-on clips the gap adapts as far as the levels allow.
     */
    private inner class Bits(aligned: Map<PatternStep, GrayImage>) : BitDecider {
        private val off = aligned.getValue(PatternStep.AllOff)
        override val d: GrayImage = (aligned.getValue(PatternStep.AllOn) - off).blurred(0.8f)
        val hasInverse = BooleanArray(patterns.bits) { aligned.containsKey(PatternStep.Bit(it, true)) }
        private val e = Array(patterns.bits) { b ->
            val pattern = aligned.getValue(PatternStep.Bit(b, false))
            if (hasInverse[b]) (pattern - aligned.getValue(PatternStep.Bit(b, true))).blurred(0.8f) else (pattern - off).blurred(0.8f)
        }
        override val noise = robustSigma(d.data)
        override val threshold = ledThreshold(d, noise)
        private val split = hasInverse.count { !it }
        private val levels = FloatArray(split + 2)

        override val r = FloatArray(patterns.bits)

        override fun decide(p: Int): Boolean {
            val dv = d.data[p]
            if (dv <= threshold) return false
            var mid = 0.5f * dv
            var half = 0.5f * dv
            if (split > 0) {
                var n = 0
                for (b in 0 until patterns.bits) if (!hasInverse[b]) levels[n++] = e[b].data[p]
                levels[n++] = 0f
                levels[n] = dv
                levels.sort()
                var gap = 0f
                for (k in 1 until levels.size) {
                    val g = levels[k] - levels[k - 1]
                    if (g > gap) {
                        gap = g
                        mid = 0.5f * (levels[k] + levels[k - 1])
                    }
                }
                half = 0.5f * (levels.last() - levels.first())
            }
            for (b in 0 until patterns.bits) r[b] = if (hasInverse[b]) e[b].data[p] / dv else (e[b].data[p] - mid) / half
            return true
        }
    }

    private class Vote(val x: Float, val y: Float, val w: Float, val margin: Float)
    private class Cluster(val x: Float, val y: Float, val strength: Float, val margin: Float)

    /** Per index: weighted centroid of the votes within [radius] of the strongest vote. */
    private fun cluster(votes: Array<ArrayList<Vote>>, radius: Float): Array<Cluster?> = Array(votes.size) { i ->
        val v = votes[i]
        if (v.isEmpty()) return@Array null
        // the peak: the vote with the most weight in its neighbourhood (robust against single noisy pixels)
        var best: Vote = v[0]
        var bestScore = -1f
        val r2 = radius * radius
        val candidates = if (v.size > 400) v.sortedByDescending { it.w }.take(400) else v
        for (a in candidates) {
            var s = 0f
            for (b in v) {
                val dx = a.x - b.x
                val dy = a.y - b.y
                if (dx * dx + dy * dy <= r2) s += b.w
            }
            if (s > bestScore) {
                bestScore = s
                best = a
            }
        }
        var sw = 0f
        var sx = 0f
        var sy = 0f
        var sm = 0f
        for (b in v) {
            val dx = best.x - b.x
            val dy = best.y - b.y
            if (dx * dx + dy * dy > r2) continue
            sw += b.w
            sx += b.w * b.x
            sy += b.w * b.y
            sm += b.w * b.margin
        }
        if (sw <= 0f) null else Cluster(sx / sw, sy / sw, sw, sm / sw)
    }

    private fun medianSpacing(clusters: Array<Cluster?>): Float {
        val d = ArrayList<Float>()
        for (i in 0 until clusters.size - 1) {
            if (!same(i, i + 1)) continue
            val a = clusters[i] ?: continue
            val b = clusters[i + 1] ?: continue
            d += hypot(a.x - b.x, a.y - b.y)
        }
        if (d.isEmpty()) return 0f
        d.sort()
        return d[d.size / 2]
    }

    private fun medianSpacing(xs: FloatArray, ys: FloatArray, found: BooleanArray): Float {
        val d = ArrayList<Float>()
        for (i in 0 until xs.size - 1) if (found[i] && found[i + 1] && same(i, i + 1)) d += hypot(xs[i] - xs[i + 1], ys[i] - ys[i + 1])
        if (d.isEmpty()) return 0f
        d.sort()
        return d[d.size / 2]
    }

    /** Up to [perSide] nearest found LEDs by index below and above [i] (outside the window too). */
    private fun nearestFound(clusters: Array<Cluster?>, i: Int, perSide: Int): List<Int> {
        val out = ArrayList<Int>()
        var j = i - 1
        while (j >= 0 && same(i, j) && out.size < perSide) { if (clusters[j] != null) out += j; j-- }
        val below = out.size
        j = i + 1
        while (j < clusters.size && same(i, j) && out.size - below < perSide) { if (clusters[j] != null) out += j; j++ }
        return out
    }

    /**
     * [leds] with the positions of the estimated ones filled in again from the found ones (see
     * [interpolateMissing]), e.g. after more LEDs were found ([RefineMissing]).
     */
    fun interpolated(leds: List<DetectedLed>, width: Int, height: Int): List<DetectedLed> {
        val xs = FloatArray(ledCount) { leds[it].x }
        val ys = FloatArray(ledCount) { leds[it].y }
        val found = BooleanArray(ledCount) { !leds[it].estimated }
        interpolateMissing(xs, ys, found, width, height)
        return leds.map { if (it.estimated) it.copy(x = xs[it.index], y = ys[it.index]) else it }
    }

    /** Whether LEDs [i] and [j] are on the same strip ([CalibrationConfig.stripBreaks]). */
    fun sameStrip(i: Int, j: Int): Boolean = same(i, j)

    /**
     * Fills in the positions of LEDs that were not found: linearly between the nearest found
     * neighbours by index. Beyond the first or last found LED the strip is continued only
     * conservatively (the end may be hidden, rolled up or simply not there): at most
     * [MAX_EXTRAPOLATED] LEDs in its last direction, with steps no longer than the median
     * spacing; LEDs further out stay at the last extrapolated position. Everything is clamped
     * to the image.
     */
    private fun interpolateMissing(xs: FloatArray, ys: FloatArray, found: BooleanArray, w: Int, h: Int) {
        val median = medianSpacing(xs, ys, found)
        // each strip on its own; a strip with no LED found at all keeps its (0, 0) estimates
        for (r in strips) interpolateMissing(xs, ys, found, w, h, r, median)
    }

    private fun interpolateMissing(xs: FloatArray, ys: FloatArray, found: BooleanArray, w: Int, h: Int, range: IntRange, median: Float) {
        val f = range.filter { found[it] }
        if (f.isEmpty()) return
        for (i in range) {
            if (found[i]) continue
            val pos = -(f.binarySearch(i) + 1)
            val before = f.getOrNull(pos - 1)
            val after = f.getOrNull(pos)
            var x: Float
            var y: Float
            if (before != null && after != null) {
                val t = (i - before).toFloat() / (after - before)
                x = xs[before] + (xs[after] - xs[before]) * t
                y = ys[before] + (ys[after] - ys[before]) * t
            } else {
                // the end: direction from the last found LED to one a few indices inward
                val end = before ?: after!!
                val inward = if (before != null) -1 else 1
                x = xs[end]
                y = ys[end]
                val ref = (1..4).map { end + inward * it }.lastOrNull { it in range && found[it] }
                if (ref != null && median > 0f) {
                    val dx = xs[end] - xs[ref]
                    val dy = ys[end] - ys[ref]
                    val len = hypot(dx, dy)
                    val gap = abs(end - ref)
                    // local spacing of the last stretch, but never more than the median spacing
                    val step = min(len / gap, median)
                    if (len > 0f && step > 0f) {
                        val k = min(abs(i - end), MAX_EXTRAPOLATED)
                        x += dx / len * step * k
                        y += dy / len * step * k
                    }
                }
            }
            xs[i] = x.coerceIn(0f, w - 1f)
            ys[i] = y.coerceIn(0f, h - 1f)
        }
    }

    /**
     * Refines positions with the sparse frames (every k-th LED lit, so each glow is isolated
     * even when the LEDs bloom into each other in the all-on frame): the centroid of the glow
     * around the current estimate, within a radius that cannot reach the next lit LED.
     * LEDs that were not found by decoding but show up clearly here count as found.
     * Returns the number of LEDs changed.
     */
    private fun refine(
        sparse: List<GrayImage>,
        xs: FloatArray, ys: FloatArray, found: BooleanArray, conf: FloatArray,
        spacing: Float, noiseThreshold: Float, maxSide: Int,
    ): Int {
        val k = sparse.size
        val n = xs.size
        val results = arrayOfNulls<FloatArray>(n)
        for (i in 0 until n) {
            var nearest = Float.MAX_VALUE
            var j = i % k
            while (j < n) {
                if (j != i) nearest = min(nearest, hypot(xs[i] - xs[j], ys[i] - ys[j]))
                j += k
            }
            val radius = min(0.45f * k * spacing, 0.5f * nearest).coerceIn(1.5f, 0.05f * maxSide)
            results[i] = glowCentroid(sparse[i % k], xs[i], ys[i], radius, noiseThreshold)
        }
        val peaks = (0 until n).filter { found[it] }.mapNotNull { results[it]?.get(2) }.sorted()
        if (peaks.isEmpty()) return 0
        val refPeak = peaks[peaks.size / 2]
        var changed = 0
        for (i in 0 until n) {
            val r = results[i] ?: continue
            val moved = hypot(r[0] - xs[i], r[1] - ys[i])
            // the glow must be closer to this LED's estimate than to any other LED of the phase
            var j = i % k
            var closerToOther = false
            while (j < n) {
                if (j != i && hypot(r[0] - xs[j], r[1] - ys[j]) < moved) closerToOther = true
                j += k
            }
            if (closerToOther) continue
            if (found[i]) {
                if (r[2] >= 0.3f * refPeak) {
                    if (moved > 0.05f) changed++
                    xs[i] = r[0]
                    ys[i] = r[1]
                }
            } else if (r[2] >= 0.4f * refPeak && moved <= spacing) {
                xs[i] = r[0]
                ys[i] = r[1]
                found[i] = true
                conf[i] = (0.5f * r[2] / refPeak).coerceIn(0.1f, 0.5f)
                changed++
            }
        }
        // grow along the strip into stretches that could not be decoded at all (e.g. beyond the
        // last decoded LED, where extrapolating far is unreliable): predict one LED ahead from its
        // two found predecessors and look for its glow there
        var grew = true
        var rounds = 0
        while (grew && rounds++ < n) {
            grew = false
            for (i in 0 until n) {
                if (found[i]) continue
                val prev = if (i >= 2 && found[i - 1] && found[i - 2] && same(i, i - 2)) intArrayOf(i - 1, i - 2)
                else if (i + 2 < n && found[i + 1] && found[i + 2] && same(i, i + 2)) intArrayOf(i + 1, i + 2)
                else continue
                val px = 2 * xs[prev[0]] - xs[prev[1]]
                val py = 2 * ys[prev[0]] - ys[prev[1]]
                val r = glowCentroid(sparse[i % k], px, py, (0.6f * spacing).coerceAtLeast(1.5f), noiseThreshold) ?: continue
                val moved = hypot(r[0] - px, r[1] - py)
                if (r[2] < 0.4f * refPeak || moved > 0.6f * spacing) continue
                var closerToOther = false
                var j = i % k
                while (j < n) {
                    if (j != i && found[j] && hypot(r[0] - xs[j], r[1] - ys[j]) < 0.5f * spacing) closerToOther = true
                    j += k
                }
                if (closerToOther) continue
                xs[i] = r[0]
                ys[i] = r[1]
                found[i] = true
                conf[i] = (0.4f * r[2] / refPeak).coerceIn(0.1f, 0.4f)
                changed++
                grew = true
            }
        }
        return changed
    }


    companion object {
        /** Mean-shift style centroid of the bright glow near (x, y): [x, y, peak], null if dark. */
        internal fun glowCentroid(img: GrayImage, x0: Float, y0: Float, radius: Float, noiseThreshold: Float): FloatArray? {
            var cx = x0
            var cy = y0
            var peak = 0f
            val r2 = radius * radius
            repeat(4) {
                val xa = max(0, (cx - radius).toInt())
                val xb = min(img.width - 1, (cx + radius).toInt() + 1)
                val ya = max(0, (cy - radius).toInt())
                val yb = min(img.height - 1, (cy + radius).toInt() + 1)
                peak = 0f
                for (y in ya..yb) for (x in xa..xb) {
                    val dx = x - cx
                    val dy = y - cy
                    if (dx * dx + dy * dy <= r2) peak = max(peak, img[x, y])
                }
                if (peak <= noiseThreshold) return null
                val t = max(0.3f * peak, noiseThreshold)
                var sw = 0f
                var sx = 0f
                var sy = 0f
                for (y in ya..yb) for (x in xa..xb) {
                    val dx = x - cx
                    val dy = y - cy
                    if (dx * dx + dy * dy > r2) continue
                    val v = img[x, y] - t
                    if (v <= 0f) continue
                    sw += v
                    sx += v * x
                    sy += v * y
                }
                if (sw <= 0f) return null
                cx = sx / sw
                cy = sy / sw
            }
            return floatArrayOf(cx, cy, peak)
        }

        /** Above this in all-on minus all-off a pixel is lit by an LED. */
        fun ledThreshold(d: GrayImage, noise: Float): Float = max(6f * noise, 0.08f * percentile(d.data, 0.999f)).coerceAtLeast(2f)

        val CHANNEL_NAMES = listOf("red", "green", "blue")

        /** Index distance for the adjacency check. */
        private const val WINDOW = 3

        /** At the ends of the strip, continue at most this many LEDs past the last found one. */
        const val MAX_EXTRAPOLATED = 3

        /** Pixels of coarse motion above which the per-frame registration pass runs. */
        private const val FINE_PASS_MIN_SHIFT = 0.4f
        /** Frames of a registration group whose capture-time shifts differ more than this are registered on their own. */
        private const val GROUP_SPREAD_PX = 1.5f

        /**
         * Fraction of the LED pixels (clearly brighter in [on] than in [off]) that are clipped in
         * [on]: how overexposed the LEDs are. As in [CalibrationStats.saturation].
         */
        fun saturation(on: GrayImage, off: GrayImage): Float {
            if (on.width != off.width || on.height != off.height) return 0f
            val d = on - off
            val threshold = max(6f * robustSigma(d.data), 0.08f * percentile(d.data, 0.999f)).coerceAtLeast(2f)
            var lit = 0
            var clipped = 0
            for (p in d.data.indices) if (d.data[p] > threshold) {
                lit++
                if (on.data[p] >= 250f) clipped++
            }
            return if (lit == 0) 0f else clipped.toFloat() / lit
        }

        /** Noise level of the mostly-background difference image (MAD based). */
        fun robustSigma(values: FloatArray): Float {
            val sample = sampleOf(values)
            sample.sort()
            val med = sample[sample.size / 2]
            for (k in sample.indices) sample[k] = abs(sample[k] - med)
            sample.sort()
            return 1.4826f * sample[sample.size / 2]
        }

        fun percentile(values: FloatArray, q: Float): Float {
            val sample = values.copyOf()
            sample.sort()
            return sample[((sample.size - 1) * q).toInt()]
        }

        private fun sampleOf(values: FloatArray): FloatArray {
            val step = max(1, values.size / 50_000)
            return FloatArray(values.size / step) { values[it * step] }
        }
    }
}
