package de.soerface.raumlicht.mapping3d

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Multi-view geometry with known gravity. World frame: y up. A camera's pose is the
 * world-to-camera rotation R and its centre C: p_cam = R (X - C).
 */
internal object Geometry3D {
    private val DOWN = Vec3(0.0, -1.0, 0.0)

    /**
     * A world-to-camera rotation that maps world down onto [gravityCam] (its heading is
     * arbitrary but fixed: the camera's x axis projected onto the horizontal plane is world x).
     * Every rotation consistent with the gravity is `levelling(g) * rotY(theta)`.
     */
    fun levelling(gravityCam: Vec3): Mat3 {
        val g = gravityCam.normalized()
        // columns: images of world x, y, z in camera coordinates
        val upCam = -g
        var xCam = Vec3(1.0, 0.0, 0.0)
        if (abs(xCam dot g) > 0.95) xCam = Vec3(0.0, 0.0, 1.0)
        val c0 = (xCam - g * (xCam dot g)).normalized()
        val c2 = c0 cross upCam
        return Mat3.fromCols(c0, upCam, c2)
    }

    /** Two unit vectors perpendicular to [g] and to each other (tilt directions for the gravity prior). */
    fun tangentBasis(g: Vec3): Pair<Vec3, Vec3> {
        val n = g.normalized()
        val a = if (abs(n.x) < 0.9) Vec3(1.0, 0.0, 0.0) else Vec3(0.0, 1.0, 0.0)
        val e1 = (a - n * (a dot n)).normalized()
        return e1 to (n cross e1)
    }

    /** Point closest to all rays (origins [centers], unit directions [dirs]); null if degenerate. */
    fun triangulate(centers: List<Vec3>, dirs: List<Vec3>): Vec3? {
        val a = DoubleArray(9)
        val b = DoubleArray(3)
        for (k in centers.indices) {
            val d = dirs[k]
            val c = centers[k]
            val m = doubleArrayOf(
                1 - d.x * d.x, -d.x * d.y, -d.x * d.z,
                -d.y * d.x, 1 - d.y * d.y, -d.y * d.z,
                -d.z * d.x, -d.z * d.y, 1 - d.z * d.z,
            )
            for (i in 0..8) a[i] += m[i]
            for (i in 0..2) b[i] += m[i * 3] * c.x + m[i * 3 + 1] * c.y + m[i * 3 + 2] * c.z
        }
        return if (choleskySolve(a, b, 3)) Vec3(b[0], b[1], b[2]) else null
    }

    /** Largest angle (radians) between the directions from the camera centres to [x]. */
    fun parallax(x: Vec3, centers: List<Vec3>): Double {
        var best = 0.0
        for (i in centers.indices) for (j in i + 1 until centers.size) {
            best = maxOf(best, Vec3.angle(x - centers[i], x - centers[j]))
        }
        return best
    }

    class RelativePose(val theta: Double, val center: Vec3, val inliers: List<Int>, val points: Map<Int, Vec3>, val medianParallax: Double)

    /**
     * Relative pose of view b against view a (a at the origin with rotation levelling(ga)),
     * from the levelled rays of shared LEDs: b has rotation levelling(gb) * rotY(theta) and
     * centre C with |C| = 1. Coplanarity C · (wa × Ry(-θ) vb) = 0 is linear in C for a fixed θ:
     * θ is searched on a grid (C = smallest eigenvector), then refined, outliers dropped
     * by reprojection error, and the sign of C chosen by cheirality.
     */
    fun relativePose(
        ids: List<Int>,
        wa: List<Vec3>, // levelled rays of view a (= world directions)
        vb: List<Vec3>, // levelled rays of view b
        project: (Int, Vec3, Double, Vec3) -> Double, // (k, X, theta, C) -> max reprojection error of point k in px
        inlierPx: Double,
    ): RelativePose? {
        if (ids.size < 6) return null
        fun cost(t: Double, use: List<Int>): Pair<Double, Vec3> {
            val r = Mat3.rotY(-t)
            val m = DoubleArray(9)
            for (k in use) {
                val v = wa[k] cross (r * vb[k])
                m[0] += v.x * v.x; m[1] += v.x * v.y; m[2] += v.x * v.z
                m[4] += v.y * v.y; m[5] += v.y * v.z; m[8] += v.z * v.z
            }
            m[3] = m[1]; m[6] = m[2]; m[7] = m[5]
            return smallestEigen(m)
        }
        // coarse grid over the yaw; a small, distant object has broad false minima (forward
        // motion), so every local minimum is refined and the one with the most inliers wins
        val all = ids.indices.toList()
        val grid = DoubleArray(180) { cost(it * 2 * PI / 180, all).first }
        val minima = (0 until 180).filter { s -> grid[s] <= grid[(s + 179) % 180] && grid[s] <= grid[(s + 1) % 180] }
            .sortedBy { grid[it] }.take(6)
        var best: Pair<RelativePose, Double>? = null
        for (s in minima) {
            val cand = refineRelative(ids, wa, vb, project, inlierPx, s * 2 * PI / 180, ::cost) ?: continue
            val b = best
            if (b == null || cand.first.inliers.size > b.first.inliers.size ||
                (cand.first.inliers.size == b.first.inliers.size && cand.second < b.second)
            ) best = cand
        }
        return best?.first
    }

    /** Refines a relative pose from the yaw [theta0]; returns it with its summed inlier reprojection error. */
    private fun refineRelative(
        ids: List<Int>,
        wa: List<Vec3>,
        vb: List<Vec3>,
        project: (Int, Vec3, Double, Vec3) -> Double,
        inlierPx: Double,
        theta0: Double,
        cost: (Double, List<Int>) -> Pair<Double, Vec3>,
    ): Pair<RelativePose, Double>? {
        var use = ids.indices.toList()
        var theta = theta0
        var center = Vec3.ZERO
        var errSum = 0.0
        fun oriented(t: Double, c: Vec3): Vec3 =
            listOf(c, -c).maxBy { cc -> use.count { k -> positiveDepths(wa[k], Mat3.rotY(-t) * vb[k], cc) } }
        // summed reprojection error (robust, capped at 3 × inlierPx) of the triangulated points
        fun reprojection(t: Double, c: Vec3): Double = use.sumOf { k ->
            val x = triangulate(listOf(Vec3.ZERO, c), listOf(wa[k], (Mat3.rotY(-t) * vb[k]).normalized()))
            if (x == null) 3 * inlierPx else minOf(3 * inlierPx, project(ids[k], x, t, c))
        }
        repeat(3) { pass ->
            var best = Double.MAX_VALUE
            val from = theta
            for (s in -60..60) {
                val t = from + s * Math.toRadians(if (pass == 0) 2.0 / 60 else 0.5 / 60)
                val (c, v) = cost(t, use)
                if (c < best) { best = c; theta = t; center = v }
            }
            center = oriented(theta, center)
            // the algebraic cost is flat along the rotation/translation ambiguity of a compact
            // object: settle the yaw by the reprojection error around its minimum
            if (pass > 0) {
                var bestErr = reprojection(theta, center)
                val from2 = theta
                for (s in -20..20) {
                    val t = from2 + s * Math.toRadians(0.1)
                    val c = oriented(t, cost(t, use).second)
                    val e = reprojection(t, c)
                    if (e < bestErr) { bestErr = e; theta = t; center = c }
                }
            }
            errSum = 0.0
            val inl = ids.indices.filter { k ->
                val x = triangulate(listOf(Vec3.ZERO, center), listOf(wa[k], (Mat3.rotY(-theta) * vb[k]).normalized())) ?: return@filter false
                if (!positiveDepths(wa[k], Mat3.rotY(-theta) * vb[k], center)) return@filter false
                val e = project(ids[k], x, theta, center)
                if (e < inlierPx) { errSum += e; true } else false
            }
            if (inl.size < 6) return null
            use = inl
        }
        val points = HashMap<Int, Vec3>()
        val parallaxes = ArrayList<Double>()
        for (k in use) {
            val db = (Mat3.rotY(-theta) * vb[k]).normalized()
            val x = triangulate(listOf(Vec3.ZERO, center), listOf(wa[k].normalized(), db)) ?: continue
            points[ids[k]] = x
            parallaxes += Vec3.angle(x, x - center)
        }
        parallaxes.sort()
        val med = if (parallaxes.isEmpty()) 0.0 else parallaxes[parallaxes.size / 2]
        return RelativePose(theta, center, use.map { ids[it] }, points, med) to errSum
    }

    private fun positiveDepths(da: Vec3, db: Vec3, c: Vec3): Boolean {
        val x = triangulate(listOf(Vec3.ZERO, c), listOf(da.normalized(), db.normalized())) ?: return false
        return (x dot da) > 0 && ((x - c) dot db) > 0
    }

    class AbsolutePose(val theta: Double, val center: Vec3, val inliers: List<Int>)

    /**
     * Gravity-aligned PnP: the camera has rotation levelling(g) * rotY(θ); with the levelled
     * ray d (= levelling(g)ᵀ r) of a known point X, Ry(θ) X + T ∥ d with T = -Ry(θ) C, which is
     * linear in (cos θ, sin θ, T). RANSAC over 3-point samples, inliers by reprojection error.
     */
    fun absolutePose(
        ids: List<Int>,
        points: List<Vec3>,
        rays: List<Vec3>, // levelled rays
        reprojection: (Int, Vec3, Double, Vec3) -> Double, // (k, X, theta, C) -> px error
        inlierPx: Double,
        iterations: Int = 150,
        seed: Long = 7,
    ): AbsolutePose? {
        val n = ids.size
        if (n < 4) return null
        val random = Random(seed)
        var bestInliers: List<Int> = emptyList()
        var best: Pair<Double, Vec3>? = null
        fun evaluate(sol: Pair<Double, Vec3>): List<Int> =
            (0 until n).filter { k -> reprojection(k, points[k], sol.first, sol.second) < inlierPx }
        repeat(iterations) {
            val sample = IntArray(3)
            sample[0] = random.nextInt(n)
            do sample[1] = random.nextInt(n) while (sample[1] == sample[0])
            do sample[2] = random.nextInt(n) while (sample[2] == sample[0] || sample[2] == sample[1])
            val sol = solveLinear(sample.toList(), points, rays) ?: return@repeat
            val inl = evaluate(sol)
            if (inl.size > bestInliers.size) { bestInliers = inl; best = sol }
        }
        if (best == null) return null
        // refit on all inliers, twice
        repeat(2) {
            val sol = solveLinear(bestInliers, points, rays) ?: return@repeat
            val inl = evaluate(sol)
            if (inl.size >= bestInliers.size) { bestInliers = inl; best = sol }
        }
        val (theta, center) = best ?: return null
        return AbsolutePose(theta, center, bestInliers)
    }

    /** Linear solve of (cos θ, sin θ, T) from point/ray pairs, then T again with θ fixed; returns (θ, C). */
    private fun solveLinear(use: List<Int>, points: List<Vec3>, rays: List<Vec3>): Pair<Double, Vec3>? {
        val rows = ArrayList<DoubleArray>()
        val rhs = ArrayList<Double>()
        for (k in use) {
            val (x, y, z) = points[k]
            val d = rays[k]
            // P = (c x + s z + Tx, y + Ty, -s x + c z + Tz);  P × d = 0
            rows += doubleArrayOf(-z * d.y, x * d.y, 0.0, d.z, -d.y); rhs += -y * d.z
            rows += doubleArrayOf(z * d.x - x * d.z, -x * d.x - z * d.z, -d.z, 0.0, d.x); rhs += 0.0
            rows += doubleArrayOf(x * d.y, z * d.y, d.y, -d.x, 0.0); rhs += y * d.x
        }
        val sol = leastSquares(rows, rhs, 5) ?: return null
        if (hypot(sol[0], sol[1]) < 1e-9) return null
        val theta = atan2(sol[1], sol[0])
        val ry = Mat3.rotY(theta)
        // T with θ fixed: (Ry X + T) × d = 0
        val rows2 = ArrayList<DoubleArray>()
        val rhs2 = ArrayList<Double>()
        for (k in use) {
            val p = ry * points[k]
            val d = rays[k]
            rows2 += doubleArrayOf(0.0, d.z, -d.y); rhs2 += -(p.y * d.z - p.z * d.y)
            rows2 += doubleArrayOf(-d.z, 0.0, d.x); rhs2 += -(p.z * d.x - p.x * d.z)
            rows2 += doubleArrayOf(d.y, -d.x, 0.0); rhs2 += -(p.x * d.y - p.y * d.x)
        }
        val t = leastSquares(rows2, rhs2, 3) ?: return null
        val center = -(ry.tMul(Vec3(t[0], t[1], t[2])))
        return theta to center
    }

    class YawSimilarity(val yaw: Double, val scale: Double, val translation: Vec3, val inliers: Int, val rms: Double) {
        fun apply(a: Vec3): Vec3 = Mat3.rotY(yaw) * a * scale + translation
    }

    /**
     * Gravity-aligned similarity b ≈ s Ry(yaw) a + t between two y-up point sets (closed form),
     * refitted on the pairs closer than max([tolerance], 2.5 × median residual), then
     * [tolerance]. Null if fewer than 3 pairs.
     */
    fun yawSimilarity(a: List<Vec3>, b: List<Vec3>, tolerance: Double): YawSimilarity? {
        if (a.size < 3) return null
        fun fit(use: List<Int>): YawSimilarity? {
            if (use.size < 3) return null
            val ma = use.fold(Vec3.ZERO) { acc, k -> acc + a[k] } / use.size.toDouble()
            val mb = use.fold(Vec3.ZERO) { acc, k -> acc + b[k] } / use.size.toDouble()
            var dot = 0.0
            var cross = 0.0
            var norm = 0.0
            for (k in use) {
                val p = a[k] - ma
                val q = b[k] - mb
                dot += q.x * p.x + q.z * p.z
                cross += q.x * p.z - q.z * p.x
                norm += p dot p
            }
            if (norm < 1e-12) return null
            val yaw = atan2(cross, dot)
            val r = Mat3.rotY(yaw)
            var proj = 0.0
            for (k in use) proj += (b[k] - mb) dot (r * (a[k] - ma))
            val scale = proj / norm
            val t = mb - r * ma * scale
            val res = use.map { k -> (r * a[k] * scale + t - b[k]).norm }
            return YawSimilarity(yaw, scale, t, use.size, rms(res))
        }
        var use = a.indices.toList()
        var best: YawSimilarity? = null
        for (round in 0 until 4) {
            val f = fit(use) ?: return best
            val res = a.indices.map { (f.apply(a[it]) - b[it]).norm }
            val med = res.sorted()[res.size / 2]
            val tol = if (round < 2) max(tolerance, 2.5 * med) else tolerance
            val next = a.indices.filter { res[it] < tol }
            best = f
            if (next == use) break
            use = next
        }
        val f = fit(use) ?: return null
        val inl = a.indices.count { (f.apply(a[it]) - b[it]).norm < tolerance }
        return YawSimilarity(f.yaw, f.scale, f.translation, inl, f.rms)
    }

    fun rms(values: List<Double>): Double = if (values.isEmpty()) 0.0 else sqrt(values.sumOf { it * it } / values.size)
}
