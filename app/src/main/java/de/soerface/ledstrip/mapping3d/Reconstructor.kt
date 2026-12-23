package de.soerface.ledstrip.mapping3d

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Thresholds of the reconstruction; defaults follow docs/3d-mapping.md. */
data class ReconstructionConfig(
    /** Shared detections two views need to start the reconstruction. */
    val minSharedToInit: Int = 12,
    /** Median triangulation angle (degrees) the first pair needs. */
    val minInitParallaxDegrees: Double = 4.0,
    /** Known (triangulated) LEDs a view must see to be linked ("can link" check). */
    val minKnownToLink: Int = 12,
    /** PnP inliers a view needs, absolute and as a fraction of the known LEDs it sees. */
    val minInliers: Int = 8,
    val minInlierFraction: Double = 0.6,
    /** Reprojection error (px) below which a detection counts as an inlier when linking. */
    val inlierPx: Double = 6.0,
    /** After bundle adjustment, detections further off than this (px) are dropped as outliers. */
    val outlierPx: Double = 6.0,
    /** Minimum angle between rays (degrees) to triangulate an LED. */
    val minTriangulationDegrees: Double = 2.0,
    /** LOCATED: at least this angle (degrees) between its rays ... */
    val locatedAngleDegrees: Double = 10.0,
    /** ... and an RMS reprojection error below this (px). */
    val locatedMaxErrorPx: Double = 2.5,
    /** Unseen LEDs at the strip ends are extrapolated at most this many spacings, then held. */
    val maxExtrapolated: Int = 3,
    val bundle: BundleConfig = BundleConfig(),
)

/** Why a view is not (yet) linked. */
enum class LinkProblem {
    /** The view's camera had no gravity reading; it can't be used. */
    NO_GRAVITY,

    /** Too few LEDs it sees are already known (or shared with another view, before the start). */
    TOO_FEW_SHARED,

    /** Enough shared LEDs, but no consistent pose (or, before the start, too little angle between the views). */
    NO_CONSISTENT_POSE,
}

data class LedState(
    val index: Int,
    val status: LedStatus,
    /** Linked views it was detected in. */
    val views: Int,
    /** Detected in a view that is still pending. */
    val seenInPendingView: Boolean,
)

data class StatusCounts(val located: Int, val oneView: Int, val unseen: Int) {
    val total: Int get() = located + oneView + unseen

    /** LEDs that still need work (bright on the strip). */
    val needy: Int get() = oneView + unseen
}

data class ViewInfo(
    val id: Int,
    val linked: Boolean,
    /** LEDs the decoder found in it. */
    val detections: Int,
    /** Of those, how many were known (triangulated) when it was last tried; null before the start. */
    val sharedKnown: Int?,
    /** RMS reprojection error of its detections, px (linked views only). */
    val reprojectionErrorPx: Double?,
    /** Why it is pending (null if linked). */
    val problem: LinkProblem?,
)

sealed interface ReconstructionMessage {
    /** Short UI text. */
    val text: String

    data class ViewLinked(val viewId: Int) : ReconstructionMessage {
        override val text get() = "View linked."
    }

    data class ViewPending(val viewId: Int, val problem: LinkProblem) : ReconstructionMessage {
        override val text get() = when (problem) {
            LinkProblem.NO_GRAVITY -> "This view has no gravity reading and can't be used."
            else -> "Couldn't connect this view yet – step back towards your last position."
        }
    }

    data class PendingViewsLinked(val viewIds: List<Int>) : ReconstructionMessage {
        override val text get() = if (viewIds.size == 1) "An earlier view is connected now." else "${viewIds.size} earlier views are connected now."
    }

    /** Waiting for a second view from a different angle to start the 3D reconstruction. */
    data object NeedSecondAngle : ReconstructionMessage {
        override val text get() = "Now step to the side, about a quarter turn around the setup."
    }

    data object FlatSetup : ReconstructionMessage {
        override val text get() = "Your strip is flat – the 2D map is all you need."
    }

    data object AllLocated : ReconstructionMessage {
        override val text get() = "Every LED is located."
    }
}

data class ReconstructionUpdate(
    /** The view this update was for. */
    val viewId: Int,
    val leds: List<LedState>,
    val counts: StatusCounts,
    val views: List<ViewInfo>,
    /** Views that became linked in this update (the new one and/or pending ones). */
    val newlyLinked: List<Int>,
    val messages: List<ReconstructionMessage>,
    val focalScale: Double,
    val meanReprojectionErrorPx: Double,
    val flatness: Double,
    /** Wall time of the update (diagnostics). */
    val millis: Double,
) {
    val statuses: List<LedStatus> get() = leds.map { it.status }
    val linkedViews: List<Int> get() = views.filter { it.linked }.map { it.id }
    val pendingViews: List<Int> get() = views.filter { !it.linked }.map { it.id }
    val viewLinked: Boolean get() = views.firstOrNull { it.id == viewId }?.linked == true

    /** LED indices that still need work, for the status stream and the "needy in view" counter. */
    val needyLeds: Set<Int> get() = leds.filter { it.status.needsWork }.mapTo(HashSet()) { it.index }
    val complete: Boolean get() = counts.needy == 0
    val isFlat: Boolean get() = flatness < LedMap3D.FLAT_THRESHOLD
}

/**
 * Incremental multi-view reconstruction of the LED positions (see docs/3d-mapping.md).
 * Add views one by one with [addView]; every call returns the new per-LED statuses, which views
 * are linked or pending and messages for the user. [result] gives the current [LedMap3D].
 * Not thread-safe: call from one thread (it takes well under a second per view).
 *
 * @param spacingM distance between neighbouring LEDs on the strip, metres (30 LEDs/m by default).
 */
class Reconstructor(
    val ledCount: Int,
    val spacingM: Double = 1.0 / 30,
    val config: ReconstructionConfig = ReconstructionConfig(),
) {
    private class View(val obs: ViewObservation) {
        val det: Map<Int, Detection> = obs.detections.associateBy { it.index }
        val levelling: Mat3? = obs.gravityCam?.let { Geometry3D.levelling(it) }
        val tilt = obs.gravityCam?.let { Geometry3D.tangentBasis(it) }
        var linked = false
        var r: Mat3 = Mat3.identity()
        var c: Vec3 = Vec3.ZERO
        val outliers = HashSet<Int>()
        var problem: LinkProblem? = null
        var sharedKnown: Int? = null
        var rms: Double? = null

        fun uses(i: Int) = linked && i in det && i !in outliers
    }

    private val views = ArrayList<View>()
    private val points = arrayOfNulls<Vec3>(ledCount)
    private val triangulated = BooleanArray(ledCount)
    private var initialized = false
    private var refHeading = 0.0
    private var reference: View? = null
    private var focal = 1.0
    private val bundle = BundleAdjuster(config.bundle, spacingM)

    /** Time spent in bundle adjustment during the last [addView], ms (diagnostics). */
    var lastBundleMillis = 0.0
        private set

    val viewIds: List<Int> get() = views.map { it.obs.id }
    val isStarted: Boolean get() = initialized

    fun addView(observation: ViewObservation): ReconstructionUpdate {
        require(views.none { it.obs.id == observation.id }) { "duplicate view id ${observation.id}" }
        val started = System.nanoTime()
        lastBundleMillis = 0.0
        val linkedBefore = views.filter { it.linked }.map { it.obs.id }.toSet()
        val view = View(observation)
        views += view
        if (view.levelling == null) view.problem = LinkProblem.NO_GRAVITY
        if (!initialized) tryInitialize()
        if (initialized) linkPending()
        val newly = views.filter { it.linked && it.obs.id !in linkedBefore }.map { it.obs.id }
        val messages = ArrayList<ReconstructionMessage>()
        if (view.linked) messages += ReconstructionMessage.ViewLinked(view.obs.id)
        else if (initialized || views.size > 1 || view.problem == LinkProblem.NO_GRAVITY) {
            messages += ReconstructionMessage.ViewPending(view.obs.id, view.problem ?: LinkProblem.TOO_FEW_SHARED)
        }
        if (!initialized && views.any { it.levelling != null }) messages += ReconstructionMessage.NeedSecondAngle
        val older = newly.filter { it != view.obs.id }
        if (older.isNotEmpty()) messages += ReconstructionMessage.PendingViewsLinked(older)
        val states = ledStates()
        val counts = StatusCounts(
            states.count { it.status == LedStatus.LOCATED },
            states.count { it.status == LedStatus.ONE_VIEW },
            states.count { it.status == LedStatus.UNSEEN },
        )
        val flat = flatness(states)
        if (initialized && counts.located >= 10 && flat < LedMap3D.FLAT_THRESHOLD) messages += ReconstructionMessage.FlatSetup
        if (counts.needy == 0) messages += ReconstructionMessage.AllLocated
        return ReconstructionUpdate(
            viewId = observation.id,
            leds = states,
            counts = counts,
            views = viewInfos(),
            newlyLinked = newly,
            messages = messages,
            focalScale = focal,
            meanReprojectionErrorPx = meanReprojection(),
            flatness = flat,
            millis = (System.nanoTime() - started) / 1e6,
        )
    }

    /** Removes a view and rebuilds from the remaining ones (e.g. "delete this view"). */
    fun removeView(id: Int): ReconstructionUpdate? {
        val remaining = views.map { it.obs }.filter { it.id != id }
        reset()
        var last: ReconstructionUpdate? = null
        for (o in remaining) last = addView(o)
        return last
    }

    private fun reset() {
        views.clear()
        points.fill(null)
        triangulated.fill(false)
        initialized = false
        reference = null
        focal = 1.0
    }

    // --- geometry helpers -------------------------------------------------------------------

    private fun ray(v: View, i: Int): Vec3 {
        val d = v.det.getValue(i)
        return v.obs.intrinsics.scaled(focal).ray(d.x, d.y)
    }

    private fun reprojectionError(v: View, i: Int, x: Vec3, r: Mat3 = v.r, c: Vec3 = v.c): Double {
        val d = v.det.getValue(i)
        val px = v.obs.intrinsics.scaled(focal).project(r * (x - c)) ?: return Double.MAX_VALUE
        return kotlin.math.hypot(px.first - d.x, px.second - d.y)
    }

    private fun linkedViews() = views.filter { it.linked }

    /** LEDs whose position is triangulated from at least two linked views. */
    private fun known(i: Int): Boolean = points[i] != null && triangulated[i] && linkedViews().count { it.uses(i) } >= 2

    // --- initialization ---------------------------------------------------------------------

    private fun tryInitialize() {
        val usable = views.filter { it.levelling != null }
        var best: Triple<View, View, Geometry3D.RelativePose>? = null
        var bestScore = 0.0
        val minPar = Math.toRadians(config.minInitParallaxDegrees)
        for (a in usable.indices) for (b in a + 1 until usable.size) {
            val va = usable[a]
            val vb = usable[b]
            val shared = va.det.keys.filter { it in vb.det }.sorted()
            if (shared.size < config.minSharedToInit) continue
            val la = va.levelling!!
            val lb = vb.levelling!!
            val wa = shared.map { la.tMul(ray(va, it)) }
            val wb = shared.map { lb.tMul(ray(vb, it)) }
            val rp = Geometry3D.relativePose(shared, wa, wb, { i, x, theta, c ->
                max(reprojectionError(va, i, x, la, Vec3.ZERO), reprojectionError(vb, i, x, lb * Mat3.rotY(theta), c))
            }, config.inlierPx) ?: continue
            if (rp.inliers.size < config.minSharedToInit || rp.medianParallax < minPar) continue
            val score = rp.inliers.size * min(1.0, rp.medianParallax / Math.toRadians(15.0))
            if (score > bestScore) { bestScore = score; best = Triple(va, vb, rp) }
        }
        val (va, vb, rp) = best ?: run {
            for (v in views) if (v.levelling != null) {
                val shared = views.filter { it !== v }.maxOfOrNull { o -> o.det.keys.count { it in v.det } } ?: 0
                v.problem = if (shared < config.minSharedToInit) LinkProblem.TOO_FEW_SHARED else LinkProblem.NO_CONSISTENT_POSE
            }
            return
        }
        // scale from the strip spacing
        val dists = rp.points.keys.filter { it + 1 in rp.points }.map { (rp.points.getValue(it) - rp.points.getValue(it + 1)).norm }.sorted()
        val scale = if (dists.isNotEmpty()) spacingM / dists[dists.size / 2] else spacingM
        va.r = va.levelling!!
        va.c = Vec3.ZERO
        vb.r = vb.levelling!! * Mat3.rotY(rp.theta)
        vb.c = rp.center * scale
        for ((i, x) in rp.points) {
            points[i] = x * scale
            triangulated[i] = true
        }
        val inl = rp.inliers.toSet()
        for (i in va.det.keys) if (i in vb.det && i !in inl) { va.outliers += i; vb.outliers += i }
        va.linked = true
        vb.linked = true
        va.problem = null
        vb.problem = null
        reference = va
        refHeading = BundleAdjuster.heading(va.r)
        initialized = true
        placePoints()
        adjust()
    }

    // --- linking ----------------------------------------------------------------------------

    private fun linkPending() {
        var progress = true
        while (progress) {
            progress = false
            for (v in views) {
                if (v.linked || v.levelling == null) continue
                if (tryLink(v)) {
                    progress = true
                    placePoints()
                    adjust()
                }
            }
        }
    }

    private fun tryLink(v: View): Boolean {
        val ids = v.det.keys.filter { known(it) }.sorted()
        v.sharedKnown = ids.size
        if (ids.size < config.minKnownToLink) {
            v.problem = LinkProblem.TOO_FEW_SHARED
            return false
        }
        val lev = v.levelling!!
        val pts = ids.map { points[it]!! }
        val rays = ids.map { lev.tMul(ray(v, it)) }
        val pose = Geometry3D.absolutePose(ids, pts, rays, { k, x, theta, c ->
            reprojectionError(v, ids[k], x, lev * Mat3.rotY(theta), c)
        }, config.inlierPx)
        if (pose == null || pose.inliers.size < config.minInliers || pose.inliers.size < config.minInlierFraction * ids.size) {
            v.problem = LinkProblem.NO_CONSISTENT_POSE
            return false
        }
        v.r = lev * Mat3.rotY(pose.theta)
        v.c = pose.center
        val inl = pose.inliers.map { ids[it] }.toSet()
        v.outliers.clear()
        for (i in ids) if (i !in inl) v.outliers += i
        v.linked = true
        v.problem = null
        return true
    }

    /** Triangulates LEDs seen in two or more linked views, puts one-view LEDs on their ray. */
    private fun placePoints() {
        val linked = linkedViews()
        val minAngle = Math.toRadians(config.minTriangulationDegrees)
        for (i in 0 until ledCount) {
            if (triangulated[i]) continue
            val obs = linked.filter { it.uses(i) }
            if (obs.size >= 2) {
                val centers = obs.map { it.c }
                val dirs = obs.map { it.r.tMul(ray(it, i)) }
                val x = Geometry3D.triangulate(centers, dirs)
                if (x != null && Geometry3D.parallax(x, centers) >= minAngle && obs.all { (it.r * (x - it.c)).z > 0 }) {
                    points[i] = x
                    triangulated[i] = true
                    continue
                }
            }
            if (obs.isNotEmpty() && points[i] == null) {
                val v = obs.first()
                val depth = neighbourDepth(v, i)
                val r = ray(v, i)
                points[i] = v.c + v.r.tMul(r * (depth / r.z))
            }
        }
    }

    /** Depth for an LED seen only in [v]: from its nearest placed neighbours along the strip. */
    private fun neighbourDepth(v: View, i: Int): Double {
        val depths = ArrayList<Double>()
        for (dir in listOf(-1, 1)) {
            for (k in 1..15) {
                val j = i + dir * k
                if (j !in 0 until ledCount) break
                val p = points[j] ?: continue
                depths += (v.r * (p - v.c)).z
                break
            }
        }
        if (depths.isNotEmpty()) return depths.average()
        val all = points.filterNotNull().map { (v.r * (it - v.c)).z }.filter { it > 0 }.sorted()
        return if (all.isEmpty()) 1.0 else all[all.size / 2]
    }

    // --- bundle adjustment ------------------------------------------------------------------

    private fun adjust() {
        val t0 = System.nanoTime()
        for (round in 0 until 3) {
            if (runBundle(if (round == 0) config.bundle.maxIterations else 10) == 0) break
        }
        finish(t0)
    }

    private fun finish(t0: Long) {
        // LEDs that lost all their detections are no longer placed
        for (i in 0 until ledCount) {
            val n = views.count { it.uses(i) }
            if (n == 0) { points[i] = null; triangulated[i] = false }
            if (n < 2) triangulated[i] = false
        }
        for (v in linkedViews()) {
            val errs = v.det.keys.filter { v.uses(it) && points[it] != null }.map { reprojectionError(v, it, points[it]!!) }
            v.rms = Geometry3D.rms(errs)
        }
        lastBundleMillis += (System.nanoTime() - t0) / 1e6
    }

    /** One bundle adjustment; returns the number of new outlier detections. */
    private fun runBundle(iterations: Int): Int {
        val linked = linkedViews()
        val ref = reference ?: return 0
        val leds = (0 until ledCount).filter { i -> points[i] != null && linked.any { it.uses(i) } }
        if (leds.isEmpty()) return 0
        val pos = HashMap<Int, Int>()
        leds.forEachIndexed { k, i -> pos[i] = k }
        val cams = linked.map { v ->
            BundleAdjuster.Camera(v.r, v.c, v.obs.intrinsics, v.tilt, fixedCenter = v === ref, heading = if (v === ref) refHeading else null)
        }
        val obs = ArrayList<BundleAdjuster.Observation>()
        for ((k, v) in linked.withIndex()) for ((i, d) in v.det) {
            if (i in v.outliers) continue
            val p = pos[i] ?: continue
            obs += BundleAdjuster.Observation(k, p, d.x, d.y, d.confidence.coerceIn(0.2, 1.0))
        }
        val pts = Array(leds.size) { points[leds[it]]!! }
        val res = bundle.run(cams, pts, leds.toIntArray(), obs, focal, iterations)
        focal = res.focal
        for ((k, v) in linked.withIndex()) { v.r = cams[k].r; v.c = cams[k].c }
        for ((k, i) in leds.withIndex()) points[i] = pts[k]
        // outliers: far off, or behind the camera
        var added = 0
        for (v in linked) for (i in v.det.keys) {
            if (!v.uses(i)) continue
            val x = points[i] ?: continue
            if (reprojectionError(v, i, x) > config.outlierPx) { v.outliers += i; added++ }
        }
        return added
    }

    // --- status and result ------------------------------------------------------------------

    private fun ledStates(): List<LedState> {
        val linked = linkedViews()
        val pending = views.filter { !it.linked }
        val minAngle = Math.toRadians(config.locatedAngleDegrees)
        return (0 until ledCount).map { i ->
            val obs = linked.filter { it.uses(i) }
            val inPending = pending.any { i in it.det }
            val status = when {
                obs.isEmpty() || points[i] == null -> if (inPending) LedStatus.ONE_VIEW else LedStatus.UNSEEN
                obs.size >= 2 && triangulated[i] &&
                    Geometry3D.parallax(points[i]!!, obs.map { it.c }) >= minAngle &&
                    Geometry3D.rms(obs.map { reprojectionError(it, i, points[i]!!) }) < config.locatedMaxErrorPx -> LedStatus.LOCATED
                else -> LedStatus.ONE_VIEW
            }
            LedState(i, status, obs.size, inPending)
        }
    }

    private fun viewInfos() = views.map { v ->
        ViewInfo(v.obs.id, v.linked, v.det.size, v.sharedKnown, if (v.linked) v.rms else null, if (v.linked) null else (v.problem ?: LinkProblem.TOO_FEW_SHARED))
    }

    private fun meanReprojection(): Double {
        val errs = ArrayList<Double>()
        for (v in linkedViews()) for (i in v.det.keys) if (v.uses(i)) points[i]?.let { errs += reprojectionError(v, i, it) }
        return if (errs.isEmpty()) Double.NaN else errs.average()
    }

    private fun flatness(states: List<LedState>): Double {
        val located = states.filter { it.status == LedStatus.LOCATED }.mapNotNull { points[it.index] }
        return planeFit(located)
    }

    /**
     * The current map. Before the reconstruction has started (one view, or no pair with
     * enough angle), the first view's LEDs are placed on their rays at a common depth that
     * makes the median neighbour distance equal the spacing.
     */
    fun result(createdAtMillis: Long = 0): LedMap3D {
        val states = ledStates()
        val pos = arrayOfNulls<Vec3>(ledCount)
        val linked = linkedViews()
        if (initialized) {
            for (i in 0 until ledCount) if (linked.any { it.uses(i) }) pos[i] = points[i]
        } else {
            views.firstOrNull()?.let { v -> singleView(v, pos) }
        }
        val measured = BooleanArray(ledCount) { pos[it] != null }
        interpolate(pos)
        val locatedPts = (0 until ledCount).filter { states[it].status == LedStatus.LOCATED }.mapNotNull { pos[it] }
        val anchor = locatedPts.ifEmpty { pos.filterNotNull() }
        val origin = if (anchor.isEmpty()) Vec3.ZERO else anchor.fold(Vec3.ZERO) { a, b -> a + b } / anchor.size.toDouble()
        val minAngle = Math.toRadians(config.locatedAngleDegrees)
        val leds = (0 until ledCount).map { i ->
            val p = (pos[i] ?: Vec3.ZERO) - origin
            val st = states[i]
            val err = when {
                !measured[i] -> spacingM * 100 * (1 + distanceToMeasured(measured, i))
                st.status == LedStatus.LOCATED -> {
                    val obs = linked.filter { it.uses(i) }
                    val x = points[i]!!
                    val depth = obs.map { (it.r * (x - it.c)).z }.average()
                    val f = obs.first().obs.intrinsics.fx * focal
                    val px = max(0.5, Geometry3D.rms(obs.map { reprojectionError(it, i, x) }))
                    val angle = max(minAngle, Geometry3D.parallax(x, obs.map { it.c }))
                    100 * depth * px / f * sqrt(1 + 1 / (sin(angle) * sin(angle))) / sqrt(obs.size / 2.0)
                }
                // depth along the ray comes from the strip prior: good next to located LEDs, poor
                // for chains far from any (they can tilt along the line of sight)
                else -> spacingM * 100 * min(1.5 + distanceToLocated(states, i), 30.0)
            }
            MappedLed3D(i, p.x, p.y, p.z, st.status, st.views, err, !measured[i])
        }
        val pairs = (0 until ledCount - 1).filter { states[it].status == LedStatus.LOCATED && states[it + 1].status == LedStatus.LOCATED }
        val ratio = if (pairs.isEmpty()) Double.NaN else pairs.sumOf { (pos[it]!! - pos[it + 1]!!).norm } / (pairs.size * spacingM)
        val poses = linked.map { v ->
            ViewPose(v.obs.id, v.c - origin, Quaternion.fromMatrix(v.r.transposed()), v.rms ?: Double.NaN, v.det.size - v.outliers.size)
        }
        return LedMap3D(
            ledCount = ledCount,
            leds = leds,
            views = poses,
            spacingM = spacingM,
            focalScale = focal,
            meanReprojectionErrorPx = meanReprojection(),
            stripLengthRatio = ratio,
            flatness = planeFit(locatedPts),
            createdAtMillis = createdAtMillis,
        )
    }

    private fun singleView(v: View, out: Array<Vec3?>) {
        val r = v.levelling ?: Mat3.fromRows(Vec3(1.0, 0.0, 0.0), Vec3(0.0, -1.0, 0.0), Vec3(0.0, 0.0, -1.0))
        val ids = v.det.keys.sorted()
        val rays = ids.associateWith { ray(v, it).let { d -> d / d.z } }
        val dists = ids.filter { it + 1 in rays }.map { (rays.getValue(it) - rays.getValue(it + 1)).norm }.sorted()
        val depth = if (dists.isEmpty()) 1.0 else spacingM / dists[dists.size / 2]
        for (i in ids) out[i] = r.tMul(rays.getValue(i) * depth)
    }

    private fun distanceToLocated(states: List<LedState>, i: Int): Int {
        var best = ledCount
        for (j in 0 until ledCount) if (states[j].status == LedStatus.LOCATED) best = min(best, abs(j - i))
        return best
    }

    private fun distanceToMeasured(measured: BooleanArray, i: Int): Int {
        var best = ledCount
        for (j in 0 until ledCount) if (measured[j]) best = min(best, abs(j - i))
        return best
    }

    /** Fills unmeasured LEDs: linear between measured neighbours, extrapolated a little at the ends. */
    private fun interpolate(pos: Array<Vec3?>) {
        val known = (0 until ledCount).filter { pos[it] != null }
        if (known.isEmpty()) return
        for (k in 0 until known.size - 1) {
            val a = known[k]
            val b = known[k + 1]
            for (i in a + 1 until b) pos[i] = pos[a]!! + (pos[b]!! - pos[a]!!) * ((i - a).toDouble() / (b - a))
        }
        fun extend(from: Int, step: Int) {
            val last = pos[from]!!
            val prev = pos.getOrNull(from - step)
            val dir = if (prev != null) (last - prev).normalized() else Vec3.ZERO
            var i = from + step
            var n = 1
            while (i in 0 until ledCount) {
                pos[i] = last + dir * (spacingM * min(n, config.maxExtrapolated))
                i += step
                n++
            }
        }
        extend(known.first(), -1)
        extend(known.last(), 1)
    }

    companion object {
        /** RMS distance from the best-fit plane divided by the extent along the main axis. */
        internal fun planeFit(pts: List<Vec3>): Double {
            if (pts.size < 4) return Double.NaN
            val mean = pts.fold(Vec3.ZERO) { a, b -> a + b } / pts.size.toDouble()
            val cov = DoubleArray(9)
            for (p in pts) {
                val d = p - mean
                for (a in 0..2) for (b in 0..2) cov[a * 3 + b] += d[a] * d[b]
            }
            for (k in 0..8) cov[k] /= pts.size.toDouble()
            val (minEig, _) = smallestEigen(cov)
            val (negMax, axis) = smallestEigen(DoubleArray(9) { -cov[it] })
            if (-negMax <= 0) return Double.NaN
            val proj = pts.map { (it - mean) dot axis }
            val extent = proj.max() - proj.min()
            return sqrt(max(0.0, minEig)) / extent
        }
    }
}
