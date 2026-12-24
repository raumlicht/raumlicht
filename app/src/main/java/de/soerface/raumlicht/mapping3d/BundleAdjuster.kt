package de.soerface.raumlicht.mapping3d

import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Weights of the bundle adjustment (sigmas: one unit of residual). */
data class BundleConfig(
    /** Reprojection: 1 px. Huber threshold in px. */
    val huberPx: Double = 2.0,
    /** Neighbour distance = spacing, sigma as a fraction of the spacing. */
    val spacingSigma: Double = 0.05,
    /** Second difference along the strip, sigma as a fraction of the spacing (weak). */
    val smoothSigma: Double = 0.5,
    /** Roll/pitch prior from the accelerometer, sigma in degrees. */
    val tiltSigmaDegrees: Double = 1.0,
    /**
     * Prior on the shared focal scale around 1. The focal length is only weakly observable;
     * Camera2 calibrations are usually good to ~1-2 %. With 0.08 a 5 % error is corrected to
     * within ~1 % (tested), while with few, weakly overlapping views and noisy detections the
     * focal can't drift far (0.15 let it drift by 4–8 % on the free-form test).
     */
    val focalSigma: Double = 0.08,
    val maxIterations: Int = 25,
)

/**
 * Levenberg–Marquardt bundle adjustment over camera poses (rotation increments on the left,
 * centres), LED points and one shared focal scale. Residuals: confidence-weighted reprojection
 * with a Huber loss, strip spacing, a weak second-difference smoothness, a gravity (tilt) prior
 * per view and a weak focal prior. The gauge is fixed by the reference camera's centre (not a
 * parameter) and heading (a stiff prior on the heading of its x axis); scale comes from the
 * spacing.
 *
 * Normal equations: the LED points come first and couple only with their neighbours along the
 * strip (half bandwidth 8), the camera parameters form a dense border. That arrowhead matrix is
 * factored without fill-in: banded Cholesky of the point block, then the dense Schur complement
 * of the (≤ 6 × views + 1) camera parameters. No linear algebra library needed.
 */
internal class BundleAdjuster(
    private val config: BundleConfig,
    private val spacing: Double,
    /** Several strips: no spacing or smoothness term across a boundary. */
    private val strips: StripBreaks = StripBreaks.NONE,
) {
    class Camera(
        var r: Mat3,
        var c: Vec3,
        val intrinsics: CameraIntrinsics,
        /** Tangent basis of the measured gravity, null = no tilt prior. */
        val tilt: Pair<Vec3, Vec3>?,
        val fixedCenter: Boolean,
        /** Heading (rad) of the camera x axis to keep (gauge), or null. */
        val heading: Double?,
    )

    class Observation(val camera: Int, val point: Int, val u: Double, val v: Double, val weight: Double)

    class Result(val iterations: Int, val cost: Double, val focal: Double)

    /**
     * Refines [cameras], [points] (indexed by position; [ledIndex] gives each point's LED index,
     * ascending) and the focal scale in place.
     */
    fun run(
        cameras: List<Camera>,
        points: Array<Vec3>,
        ledIndex: IntArray,
        observations: List<Observation>,
        focalStart: Double,
        iterations: Int = config.maxIterations,
    ): Result {
        val np = points.size
        val camOffset = IntArray(cameras.size)
        var nc = 0
        for ((k, cam) in cameras.withIndex()) {
            camOffset[k] = nc
            nc += if (cam.fixedCenter) 3 else 6
        }
        val focalParam = nc
        nc += 1
        val nP = 3 * np
        var focal = focalStart
        var lambda = 1e-3
        var cost = cost(cameras, points, ledIndex, observations, focal)
        var it = 0
        val sys = ArrowSystem(nP, BW, nc)
        while (it < iterations) {
            it++
            sys.clear()
            build(sys, cameras, camOffset, focalParam, points, ledIndex, observations, focal)
            var accepted = false
            var tries = 0
            while (!accepted && tries < 8) {
                tries++
                val delta = sys.solve(lambda)
                if (delta == null) {
                    lambda *= 10
                    continue
                }
                // apply on copies
                val newPoints = Array(np) { i -> points[i] + Vec3(delta[3 * i], delta[3 * i + 1], delta[3 * i + 2]) }
                val saved = cameras.map { it.r to it.c }
                for ((k, cam) in cameras.withIndex()) {
                    val o = nP + camOffset[k]
                    cam.r = (Mat3.exp(Vec3(delta[o], delta[o + 1], delta[o + 2])) * cam.r).orthonormalized()
                    if (!cam.fixedCenter) cam.c = cam.c + Vec3(delta[o + 3], delta[o + 4], delta[o + 5])
                }
                val newFocal = focal + delta[nP + focalParam]
                val newCost = cost(cameras, newPoints, ledIndex, observations, newFocal)
                if (newCost < cost) {
                    val rel = (cost - newCost) / max(cost, 1e-12)
                    for (i in 0 until np) points[i] = newPoints[i]
                    focal = newFocal
                    cost = newCost
                    lambda = max(lambda / 3, 1e-9)
                    accepted = true
                    if (rel < 1e-7) return Result(it, cost, focal)
                } else {
                    for ((k, cam) in cameras.withIndex()) { cam.r = saved[k].first; cam.c = saved[k].second }
                    lambda *= 6
                }
            }
            if (!accepted) break
        }
        return Result(it, cost, focal)
    }

    /** Reprojection error in px of a camera-frame point (u, v) or null if behind the camera. */
    private fun huber(e2: Double): Double {
        val k = config.huberPx
        return if (e2 <= k * k) e2 else 2 * k * sqrt(e2) - k * k
    }

    fun cost(cameras: List<Camera>, points: Array<Vec3>, ledIndex: IntArray, observations: List<Observation>, focal: Double): Double {
        var cost = 0.0
        for (o in observations) {
            val cam = cameras[o.camera]
            val p = cam.r * (points[o.point] - cam.c)
            val px = cam.intrinsics.scaled(focal).project(p)
            cost += if (px == null) 1e6 * o.weight else {
                val du = px.first - o.u
                val dv = px.second - o.v
                o.weight * huber(du * du + dv * dv)
            }
        }
        cost += priorCost(cameras, points, ledIndex, focal)
        return cost
    }

    private fun priorCost(cameras: List<Camera>, points: Array<Vec3>, ledIndex: IntArray, focal: Double): Double {
        var cost = 0.0
        val ss = config.spacingSigma * spacing
        val sm = config.smoothSigma * spacing
        for (i in 0 until points.size - 1) {
            if (ledIndex[i + 1] != ledIndex[i] + 1 || !strips.adjacent(ledIndex[i])) continue
            val r = ((points[i] - points[i + 1]).norm - spacing) / ss
            cost += r * r
        }
        for (i in 1 until points.size - 1) {
            if (ledIndex[i - 1] != ledIndex[i] - 1 || ledIndex[i + 1] != ledIndex[i] + 1 || !strips.adjacent(ledIndex[i - 1]) || !strips.adjacent(ledIndex[i])) continue
            val d = (points[i - 1] - points[i] * 2.0 + points[i + 1]) / sm
            cost += d dot d
        }
        val ts = Math.toRadians(config.tiltSigmaDegrees)
        for (cam in cameras) {
            val down = cam.r * DOWN
            cam.tilt?.let { (e1, e2) ->
                val a = (e1 dot down) / ts
                val b = (e2 dot down) / ts
                cost += a * a + b * b
            }
            cam.heading?.let { h0 ->
                val r = angleDiff(heading(cam.r), h0) / HEADING_SIGMA
                cost += r * r
            }
        }
        val f = (focal - 1) / config.focalSigma
        cost += f * f
        return cost
    }

    private fun build(
        sys: ArrowSystem,
        cameras: List<Camera>,
        camOffset: IntArray,
        focalParam: Int,
        points: Array<Vec3>,
        ledIndex: IntArray,
        observations: List<Observation>,
        focal: Double,
    ) {
        val nP = sys.nP
        val jp = Array(2) { DoubleArray(3) }
        val jc = Array(2) { DoubleArray(7) } // 6 camera params + focal
        val idxC = IntArray(7)
        for (o in observations) {
            val cam = cameras[o.camera]
            val k = cam.intrinsics
            val xw = points[o.point]
            val p = cam.r * (xw - cam.c)
            if (p.z <= 1e-9) continue
            val x = p.x / p.z
            val y = p.y / p.z
            val r2 = x * x + y * y
            val rad = 1 + r2 * (k.k1 + r2 * (k.k2 + r2 * k.k3))
            val drad = k.k1 + r2 * (2 * k.k2 + 3 * k.k3 * r2)
            val xd = x * rad + 2 * k.p1 * x * y + k.p2 * (r2 + 2 * x * x)
            val yd = y * rad + k.p1 * (r2 + 2 * y * y) + 2 * k.p2 * x * y
            val dxdx = rad + 2 * x * x * drad + 2 * k.p1 * y + 6 * k.p2 * x
            val dxdy = 2 * x * y * drad + 2 * k.p1 * x + 2 * k.p2 * y
            val dydx = 2 * x * y * drad + 2 * k.p1 * x + 2 * k.p2 * y
            val dydy = rad + 2 * y * y * drad + 6 * k.p1 * y + 2 * k.p2 * x
            val fx = k.fx * focal
            val fy = k.fy * focal
            val ru = fx * xd + k.cx - o.u
            val rv = fy * yd + k.cy - o.v
            // d(u,v)/dp
            val iz = 1 / p.z
            val a00 = fx * dxdx * iz
            val a01 = fx * dxdy * iz
            val a02 = -fx * (dxdx * x + dxdy * y) * iz
            val a10 = fy * dydx * iz
            val a11 = fy * dydy * iz
            val a12 = -fy * (dydx * x + dydy * y) * iz
            val e = sqrt(ru * ru + rv * rv)
            val w = o.weight * (if (e <= config.huberPx) 1.0 else config.huberPx / e)
            // dp/dX = R
            val rm = cam.r.m
            for (c in 0..2) {
                jp[0][c] = a00 * rm[c] + a01 * rm[3 + c] + a02 * rm[6 + c]
                jp[1][c] = a10 * rm[c] + a11 * rm[3 + c] + a12 * rm[6 + c]
            }
            // dp/dω = -[p]x : columns (0, -p.z, p.y), (p.z, 0, -p.x), (-p.y, p.x, 0)
            jc[0][0] = -a01 * p.z + a02 * p.y
            jc[0][1] = a00 * p.z - a02 * p.x
            jc[0][2] = -a00 * p.y + a01 * p.x
            jc[1][0] = -a11 * p.z + a12 * p.y
            jc[1][1] = a10 * p.z - a12 * p.x
            jc[1][2] = -a10 * p.y + a11 * p.x
            var n = 3
            if (!cam.fixedCenter) {
                // dp/dC = -R
                for (c in 0..2) {
                    jc[0][3 + c] = -jp[0][c]
                    jc[1][3 + c] = -jp[1][c]
                }
                n = 6
            }
            jc[0][n] = k.fx * xd
            jc[1][n] = k.fy * yd
            val base = nP + camOffset[o.camera]
            for (q in 0 until n) idxC[q] = base + q
            idxC[n] = nP + focalParam
            val res = doubleArrayOf(ru, rv)
            val pBase = 3 * o.point
            for (r in 0..1) {
                val wr = w * res[r]
                for (a in 0..2) {
                    sys.g[pBase + a] += jp[r][a] * wr
                    for (b in 0..a) sys.add(pBase + a, pBase + b, w * jp[r][a] * jp[r][b])
                }
                for (a in 0..n) {
                    sys.g[idxC[a]] += jc[r][a] * wr
                    for (b in 0..2) sys.addBorder(idxC[a] - nP, pBase + b, w * jc[r][a] * jp[r][b])
                    for (b in 0..a) sys.addCorner(idxC[a] - nP, idxC[b] - nP, w * jc[r][a] * jc[r][b])
                }
            }
        }
        // spacing
        val ss = config.spacingSigma * spacing
        for (i in 0 until points.size - 1) {
            if (ledIndex[i + 1] != ledIndex[i] + 1 || !strips.adjacent(ledIndex[i])) continue
            val d = points[i] - points[i + 1]
            val len = d.norm
            if (len < 1e-12) continue
            val r = (len - spacing) / ss
            val j = d / (len * ss) // d r / d X_i; d r / d X_{i+1} = -j
            for (a in 0..2) {
                sys.g[3 * i + a] += j[a] * r
                sys.g[3 * (i + 1) + a] -= j[a] * r
                for (b in 0..2) {
                    if (b <= a) {
                        sys.add(3 * i + a, 3 * i + b, j[a] * j[b])
                        sys.add(3 * (i + 1) + a, 3 * (i + 1) + b, j[a] * j[b])
                    }
                    sys.add(3 * (i + 1) + a, 3 * i + b, -j[a] * j[b])
                }
            }
        }
        // smoothness: (X_{i-1} - 2 X_i + X_{i+1}) / sm, per coordinate
        val sm = config.smoothSigma * spacing
        val w2 = 1 / (sm * sm)
        val coef = doubleArrayOf(1.0, -2.0, 1.0)
        for (i in 1 until points.size - 1) {
            if (ledIndex[i - 1] != ledIndex[i] - 1 || ledIndex[i + 1] != ledIndex[i] + 1 || !strips.adjacent(ledIndex[i - 1]) || !strips.adjacent(ledIndex[i])) continue
            val d = points[i - 1] - points[i] * 2.0 + points[i + 1]
            for (a in 0..2) {
                for (s in 0..2) {
                    sys.g[3 * (i - 1 + s) + a] += coef[s] * d[a] * w2
                    for (t in 0..s) sys.add(3 * (i - 1 + s) + a, 3 * (i - 1 + t) + a, coef[s] * coef[t] * w2)
                }
            }
        }
        // camera priors
        val ts = Math.toRadians(config.tiltSigmaDegrees)
        for ((k, cam) in cameras.withIndex()) {
            val o = camOffset[k]
            val down = cam.r * DOWN
            cam.tilt?.let { (e1, e2) ->
                for (e in listOf(e1, e2)) {
                    val r = (e dot down) / ts
                    val j = (down cross e) / ts // d/dω
                    accumulateCorner(sys, o, j, r)
                }
            }
            cam.heading?.let { h0 ->
                // heading of the camera x axis in the world: f = Rᵀ x̂; df/dω = Rᵀ [x̂]x
                val f = cam.r.row(0)
                val hz = f.x * f.x + f.z * f.z
                if (hz > 1e-6) {
                    val dh = Vec3(f.z / hz, 0.0, -f.x / hz) // dh/df
                    // dh/dω = dhᵀ Rᵀ [x̂]x = (R dh)ᵀ [x̂]x;  vᵀ[x̂]x ω = v·(x̂×ω) = ω·(v×x̂)
                    val v = cam.r * dh
                    val j = (v cross Vec3(1.0, 0.0, 0.0)) / HEADING_SIGMA
                    val r = angleDiff(heading(cam.r), h0) / HEADING_SIGMA
                    accumulateCorner(sys, o, j, r)
                }
            }
        }
        val fr = (focal - 1) / config.focalSigma
        val fj = 1 / config.focalSigma
        sys.g[nP + focalParam] += fj * fr
        sys.addCorner(focalParam, focalParam, fj * fj)
    }

    private fun accumulateCorner(sys: ArrowSystem, offset: Int, j: Vec3, r: Double) {
        for (a in 0..2) {
            sys.g[sys.nP + offset + a] += j[a] * r
            for (b in 0..a) sys.addCorner(offset + a, offset + b, j[a] * j[b])
        }
    }

    companion object {
        const val BW = 8
        private val DOWN = Vec3(0.0, -1.0, 0.0)
        private const val HEADING_SIGMA = 1e-4

        /** Heading (rad) of the camera's x axis in the world (horizontal plane). */
        fun heading(r: Mat3): Double {
            val f = r.row(0)
            return atan2(f.x, f.z)
        }

        fun angleDiff(a: Double, b: Double): Double {
            var d = a - b
            while (d > Math.PI) d -= 2 * Math.PI
            while (d < -Math.PI) d += 2 * Math.PI
            return d
        }
    }
}

/**
 * Symmetric normal equations [[P, Bᵀ], [B, C]] with P banded (lower half bandwidth [bw]),
 * B dense ([nC] x [nP]) and C dense; solved by an arrowhead Cholesky.
 */
internal class ArrowSystem(val nP: Int, private val bw: Int, val nC: Int) {
    private val w = bw + 1
    val band = DoubleArray(nP * w) // band[i * w + (i - j)] = P[i][j], j <= i
    val border = DoubleArray(nC * nP)
    val corner = DoubleArray(nC * nC) // lower triangle used
    val g = DoubleArray(nP + nC)

    fun clear() {
        band.fill(0.0); border.fill(0.0); corner.fill(0.0); g.fill(0.0)
    }

    /** P[i][j] += v for j <= i. */
    fun add(i: Int, j: Int, v: Double) {
        val d = i - j
        require(d in 0..bw) { "outside band: $i $j" }
        band[i * w + d] += v
    }

    fun addBorder(c: Int, p: Int, v: Double) {
        border[c * nP + p] += v
    }

    /** C[a][b] += v for b <= a. */
    fun addCorner(a: Int, b: Int, v: Double) {
        if (b <= a) corner[a * nC + b] += v else corner[b * nC + a] += v
    }

    /** Solves (H + λ diag(H)) δ = -g; null if not positive definite. */
    fun solve(lambda: Double): DoubleArray? {
        // banded Cholesky of P (damped)
        val l = DoubleArray(nP * w)
        for (i in 0 until nP) {
            val jMin = max(0, i - bw)
            for (j in jMin..i) {
                var s = band[i * w + (i - j)]
                if (i == j) s += lambda * s + 1e-9
                val kMin = max(jMin, max(0, j - bw))
                for (k in kMin until j) s -= l[i * w + (i - k)] * l[j * w + (j - k)]
                if (i == j) {
                    if (s <= 0.0 || s.isNaN()) return null
                    l[i * w] = sqrt(s)
                } else {
                    l[i * w + (i - j)] = s / l[j * w]
                }
            }
        }
        // W = B L^{-T}: each row of W solves L wᵀ = bᵀ (forward substitution)
        val wm = DoubleArray(nC * nP)
        for (c in 0 until nC) forward(l, border, c * nP, wm, c * nP)
        // S = C + damping - W Wᵀ
        val s = DoubleArray(nC * nC)
        for (a in 0 until nC) for (b in 0..a) {
            var v = corner[a * nC + b]
            if (a == b) v += lambda * v + 1e-9
            var dot = 0.0
            val ra = a * nP
            val rb = b * nP
            for (k in 0 until nP) dot += wm[ra + k] * wm[rb + k]
            s[a * nC + b] = v - dot
            s[b * nC + a] = v - dot
        }
        // y1 = L^{-1} (-g_p)
        val rhsP = DoubleArray(nP) { -g[it] }
        val y1 = DoubleArray(nP)
        forward(l, rhsP, 0, y1, 0)
        // x2 = S^{-1} (-g_c - W y1)
        val x2 = DoubleArray(nC) { c ->
            var v = -g[nP + c]
            for (k in 0 until nP) v -= wm[c * nP + k] * y1[k]
            v
        }
        if (!choleskySolve(s, x2, nC)) return null
        // x1 = L^{-T} (y1 - Wᵀ x2)
        val t = DoubleArray(nP) { k ->
            var v = y1[k]
            for (c in 0 until nC) v -= wm[c * nP + k] * x2[c]
            v
        }
        val x1 = DoubleArray(nP)
        for (i in nP - 1 downTo 0) {
            var v = t[i]
            for (k in i + 1..min(nP - 1, i + bw)) v -= l[k * w + (k - i)] * x1[k]
            x1[i] = v / l[i * w]
        }
        return x1 + x2
    }

    private fun forward(l: DoubleArray, b: DoubleArray, bOff: Int, out: DoubleArray, oOff: Int) {
        for (i in 0 until nP) {
            var v = b[bOff + i]
            for (k in max(0, i - bw) until i) v -= l[i * w + (i - k)] * out[oOff + k]
            out[oOff + i] = v / l[i * w]
        }
    }
}
