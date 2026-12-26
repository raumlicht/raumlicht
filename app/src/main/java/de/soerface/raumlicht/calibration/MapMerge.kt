package de.soerface.raumlicht.calibration

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Recalibrating one strip of a room (or calibrating a strip added to it): the whole room is
 * captured again from wherever the phone is now; the LEDs of the other strips that both maps
 * have (anchors) give the transformation from the new picture into the saved map's picture, and
 * only the [target] strip's LEDs are replaced, transformed. The rest of the map stays as it was.
 *
 * The transformation is a homography (exact for strips on one wall, a good approximation
 * otherwise; the 2D map is a picture of the room anyway) fitted robustly (RANSAC, then least
 * squares on the inliers); with few anchors a similarity (rotation, scale, shift).
 */
object MapMerge {
    enum class Model { HOMOGRAPHY, SIMILARITY }

    /** Why a strip could not be placed (the UI words it; [Result.failure] is the English text). */
    enum class Failure { STRIP_NOT_SEEN, TOO_FEW_ANCHORS, MOVED }

    class Result(
        /** The merged map, or null if the strip could not be placed (see [failure]). */
        val map: LedMap?,
        val failure: String?,
        val anchors: Int,
        val inliers: Int,
        val model: Model?,
        /** RMS distance of the inlier anchors after the fit, in pixels of the saved map. */
        val rmsPx: Double,
        /** Target LEDs found in the new capture. */
        val targetFound: Int,
        val failureKind: Failure? = null,
    )

    const val MIN_ANCHORS_HOMOGRAPHY = 10
    const val MIN_ANCHORS_SIMILARITY = 4
    /** Most anchors must agree: if a large part does not, another strip moved too. */
    const val MIN_INLIER_FRACTION = 0.75
    private const val MOVED = "The other strips don't line up with the saved map (did one of them move too?). Calibrate the whole room instead."

    /**
     * [old]: the saved map in the room's current order, with [covered] false for LEDs it has no
     * position for (a new strip). [new]: the fresh capture of the whole room. [target]: the
     * strip's index range.
     */
    fun merge(old: LedMap, covered: BooleanArray, new: LedMap, target: IntRange, seed: Long = 1): Result {
        require(old.ledCount == new.ledCount && covered.size == old.ledCount)
        val ow = old.imageWidth.toDouble()
        val oh = old.imageHeight.toDouble()
        val nw = new.imageWidth.toDouble()
        val nh = new.imageHeight.toDouble()
        val anchors = (0 until old.ledCount).filter { i ->
            i !in target && covered[i] && !old.leds[i].estimated && !new.leds[i].estimated
        }
        val targetFound = target.count { !new.leds[it].estimated }
        fun fail(msg: String, kind: Failure = Failure.MOVED) = Result(null, msg, anchors.size, 0, null, Double.NaN, targetFound, kind)
        if (targetFound == 0) return fail("The strip itself was not in the picture.", Failure.STRIP_NOT_SEEN)
        if (anchors.size < MIN_ANCHORS_SIMILARITY) {
            return fail(
                "Only ${anchors.size} LEDs of the other strips were in the picture; at least $MIN_ANCHORS_SIMILARITY " +
                    "are needed to place this strip in the room's map. Keep part of another strip in view, or calibrate the whole room.",
                Failure.TOO_FEW_ANCHORS,
            )
        }
        val src = anchors.map { doubleArrayOf(new.leds[it].x * nw, new.leds[it].y * nh) }
        val dst = anchors.map { doubleArrayOf(old.leds[it].x * ow, old.leds[it].y * oh) }
        // inlier threshold: a few LED spacings of the saved map
        val spacing = medianSpacing(old, covered)
        val threshold = max(4.0, 1.5 * spacing)
        val useHomography = anchors.size >= MIN_ANCHORS_HOMOGRAPHY && spread(dst) > 4 * spacing
        val model = if (useHomography) Model.HOMOGRAPHY else Model.SIMILARITY
        val sample = if (useHomography) 4 else 2
        val random = java.util.Random(seed)
        var best: Transform? = null
        var bestInliers = emptyList<Int>()
        repeat(if (anchors.size <= sample) 1 else 300) {
            val pick = if (anchors.size <= sample) src.indices.toList() else pickDistinct(random, src.size, sample)
            val t = fit(model, pick.map { src[it] }, pick.map { dst[it] }) ?: return@repeat
            val inl = src.indices.filter { k -> dist(t.apply(src[k]), dst[k]) <= threshold }
            if (inl.size > bestInliers.size) {
                best = t
                bestInliers = inl
            }
        }
        if (best == null || bestInliers.size < max(MIN_ANCHORS_SIMILARITY, (MIN_INLIER_FRACTION * anchors.size).toInt())) {
            return fail(MOVED)
        }
        // refit on all inliers (and once more with the inliers of the refit)
        var t = fit(model, bestInliers.map { src[it] }, bestInliers.map { dst[it] }) ?: best
        bestInliers = src.indices.filter { k -> dist(t.apply(src[k]), dst[k]) <= threshold }
        t = fit(model, bestInliers.map { src[it] }, bestInliers.map { dst[it] }) ?: t
        if (bestInliers.size < max(MIN_ANCHORS_SIMILARITY, (MIN_INLIER_FRACTION * anchors.size).toInt())) return fail(MOVED)
        val rms = sqrt(bestInliers.sumOf { k -> dist(t.apply(src[k]), dst[k]).let { it * it } } / bestInliers.size)
        val leds = old.leds.mapIndexed { i, led ->
            if (i !in target) return@mapIndexed led
            val n = new.leds[i]
            val p = t.apply(doubleArrayOf(n.x * nw, n.y * nh))
            MappedLed(i, (p[0] / ow).toFloat(), (p[1] / oh).toFloat(), n.confidence, n.estimated)
        }
        return Result(old.copy(leds = leds), null, anchors.size, bestInliers.size, model, rms, targetFound)
    }

    private fun pickDistinct(random: java.util.Random, n: Int, k: Int): List<Int> {
        val out = LinkedHashSet<Int>()
        while (out.size < k) out += random.nextInt(n)
        return out.toList()
    }

    private fun dist(a: DoubleArray, b: DoubleArray) = hypot(a[0] - b[0], a[1] - b[1])

    private fun spread(pts: List<DoubleArray>): Double {
        val xs = pts.map { it[0] }
        val ys = pts.map { it[1] }
        return min(xs.max() - xs.min(), ys.max() - ys.min()).let { m -> max(m, 0.25 * max(xs.max() - xs.min(), ys.max() - ys.min())) }
    }

    private fun medianSpacing(map: LedMap, covered: BooleanArray): Double {
        val w = map.imageWidth.toDouble()
        val h = map.imageHeight.toDouble()
        val d = (0 until map.ledCount - 1).filter { covered[it] && covered[it + 1] && !map.leds[it].estimated && !map.leds[it + 1].estimated }
            .map { hypot((map.leds[it].x - map.leds[it + 1].x) * w, (map.leds[it].y - map.leds[it + 1].y) * h) }
            .sorted()
        return if (d.isEmpty()) 5.0 else d[d.size / 2]
    }

    fun interface Transform {
        fun apply(p: DoubleArray): DoubleArray
    }

    private fun fit(model: Model, src: List<DoubleArray>, dst: List<DoubleArray>): Transform? =
        if (model == Model.HOMOGRAPHY) homography(src, dst) else similarity(src, dst)

    /** Least-squares similarity (Umeyama in 2D). */
    fun similarity(src: List<DoubleArray>, dst: List<DoubleArray>): Transform? {
        if (src.size < 2) return null
        val n = src.size.toDouble()
        val msx = src.sumOf { it[0] } / n
        val msy = src.sumOf { it[1] } / n
        val mdx = dst.sumOf { it[0] } / n
        val mdy = dst.sumOf { it[1] } / n
        var a = 0.0
        var b = 0.0
        var v = 0.0
        for (k in src.indices) {
            val sx = src[k][0] - msx
            val sy = src[k][1] - msy
            val dx = dst[k][0] - mdx
            val dy = dst[k][1] - mdy
            a += sx * dx + sy * dy
            b += sx * dy - sy * dx
            v += sx * sx + sy * sy
        }
        if (v < 1e-9) return null
        val c = a / v
        val s = b / v
        return Transform { p ->
            val x = p[0] - msx
            val y = p[1] - msy
            doubleArrayOf(c * x - s * y + mdx, s * x + c * y + mdy)
        }
    }

    /** Least-squares homography (DLT with h33 = 1, on normalized points). */
    fun homography(src: List<DoubleArray>, dst: List<DoubleArray>): Transform? {
        if (src.size < 4) return null
        val (ns, ts) = normalize(src)
        val (nd, td) = normalize(dst)
        // A h = b, 2 rows per point, 8 unknowns; normal equations
        val ata = Array(8) { DoubleArray(8) }
        val atb = DoubleArray(8)
        val row = DoubleArray(8)
        for (k in ns.indices) {
            val x = ns[k][0]
            val y = ns[k][1]
            val u = nd[k][0]
            val v = nd[k][1]
            for (r in 0..1) {
                if (r == 0) {
                    row[0] = x; row[1] = y; row[2] = 1.0; row[3] = 0.0; row[4] = 0.0; row[5] = 0.0; row[6] = -u * x; row[7] = -u * y
                } else {
                    row[0] = 0.0; row[1] = 0.0; row[2] = 0.0; row[3] = x; row[4] = y; row[5] = 1.0; row[6] = -v * x; row[7] = -v * y
                }
                val rhs = if (r == 0) u else v
                for (i in 0 until 8) {
                    atb[i] += row[i] * rhs
                    for (j in 0 until 8) ata[i][j] += row[i] * row[j]
                }
            }
        }
        val h = solve(ata, atb) ?: return null
        // reject degenerate or mirroring fits (a sample of nearly collinear anchors)
        val det = h[0] * h[4] - h[1] * h[3]
        if (det <= 1e-6 || abs(h[6]) > 2 || abs(h[7]) > 2) return null
        return Transform { p ->
            val x = (p[0] - ts[0]) * ts[2]
            val y = (p[1] - ts[1]) * ts[2]
            val w = h[6] * x + h[7] * y + 1
            val u = (h[0] * x + h[1] * y + h[2]) / w
            val v = (h[3] * x + h[4] * y + h[5]) / w
            doubleArrayOf(u / td[2] + td[0], v / td[2] + td[1])
        }
    }

    /** Points moved to their centroid and scaled to mean distance √2; returns them and (cx, cy, scale). */
    private fun normalize(pts: List<DoubleArray>): Pair<List<DoubleArray>, DoubleArray> {
        val cx = pts.sumOf { it[0] } / pts.size
        val cy = pts.sumOf { it[1] } / pts.size
        val mean = pts.sumOf { hypot(it[0] - cx, it[1] - cy) } / pts.size
        val s = if (mean < 1e-9) 1.0 else sqrt(2.0) / mean
        return pts.map { doubleArrayOf((it[0] - cx) * s, (it[1] - cy) * s) } to doubleArrayOf(cx, cy, s)
    }

    /** Gaussian elimination with partial pivoting; null if singular. */
    private fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val n = b.size
        val m = Array(n) { i -> a[i].copyOf(n + 1).also { it[n] = b[i] } }
        for (c in 0 until n) {
            var p = c
            for (r in c + 1 until n) if (abs(m[r][c]) > abs(m[p][c])) p = r
            if (abs(m[p][c]) < 1e-12) return null
            val t = m[p]; m[p] = m[c]; m[c] = t
            for (r in 0 until n) if (r != c) {
                val f = m[r][c] / m[c][c]
                if (f != 0.0) for (k in c..n) m[r][k] -= f * m[c][k]
            }
        }
        return DoubleArray(n) { m[it][n] / m[it][it] }
    }
}
