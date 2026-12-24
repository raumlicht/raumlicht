package de.soerface.raumlicht.mapping3d

import kotlinx.serialization.Serializable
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
    val minInitParallaxDegrees: Double = 8.0,
    /** Known (triangulated) LEDs a view must see to be linked by PnP. */
    val minKnownToLink: Int = 7,
    /** PnP inliers a view needs, absolute and as a fraction of the known LEDs it sees. */
    val minInliers: Int = 6,
    /** The PnP inliers must span at least this many LED spacings (not a short, straight piece). */
    val minLinkExtentSpacings: Double = 5.0,
    /** Shared detections with a single linked view to link by the relative pose to it. */
    val minSharedToLinkRelative: Int = 10,
    /** Triangulated LEDs a pending cluster must share with the model to be merged. */
    val minSharedToMerge: Int = 6,
    val minInlierFraction: Double = 0.6,
    /** Reprojection error (px) below which a detection counts as an inlier when linking. */
    val inlierPx: Double = 6.0,
    /** After bundle adjustment, detections further off than this (px, and [outlierSigmas]) are dropped as outliers. */
    val outlierPx: Double = 6.0,
    /** Minimum angle between rays (degrees) to triangulate an LED. */
    val minTriangulationDegrees: Double = 2.0,
    /**
     * LOCATED: in at least two linked views, consistent, and its estimated position uncertainty
     * (1 σ along the worst direction, from the rays and each view's residual scale) is at most
     * this, in cm. Replaces round 1's hard "≥ 10° and RMS < 2.5 px" (docs/3d-mapping.md).
     */
    val locatedMaxUncertaintyCm: Double = 2.0,
    /** A detection further off than this many residual σ of its view (and [outlierPx]) is an outlier. */
    val outlierSigmas: Double = 4.0,
    /** Per-view residual scale (px per axis) is at least this (perfect detections do not exist). */
    val minResidualSigmaPx: Double = 0.5,
    /** Below this ray angle (degrees) an imprecise LED is reported as "needs a wider angle". */
    val wideAngleDegrees: Double = 15.0,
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

/** Why an LED is not (yet) [LedStatus.LOCATED]. */
@Serializable
enum class LedIssue {
    /** Located. */
    NONE,

    /** In no view at all. */
    NOT_SEEN,

    /** Only in views that are not connected to the model yet. */
    ONLY_IN_UNLINKED_VIEW,

    /** In one connected view: its depth is unknown. */
    NEEDS_SECOND_VIEW,

    /** In two or more views, but from too similar directions to fix the depth. */
    NEEDS_WIDER_ANGLE,

    /** Its detections in different views do not agree (reflection, overlap, a wrong decode). */
    INCONSISTENT,

    /** Wide enough angle, but its detections are too noisy (blur, far away) for the target accuracy. */
    IMPRECISE,
}

data class LedState(
    val index: Int,
    val status: LedStatus,
    /** Linked views it was detected in. */
    val views: Int,
    /** Detected in a view that is still pending. */
    val seenInPendingView: Boolean,
    /** Largest angle between its rays from the linked views, degrees (0 with fewer than 2). */
    val rayAngleDegrees: Double = 0.0,
    /** RMS reprojection error of its detections in the linked views, px (NaN if none). */
    val reprojectionErrorPx: Double = Double.NaN,
    /**
     * Estimated position uncertainty (1 σ along its worst direction), cm, from its rays: the
     * triangulation geometry, the number of views and each view's residual scale. Infinite with
     * fewer than two views.
     */
    val uncertaintyCm: Double = Double.POSITIVE_INFINITY,
    val issue: LedIssue = if (status == LedStatus.LOCATED) LedIssue.NONE else LedIssue.NOT_SEEN,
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
    /** Robust residual scale of its detections, px per axis (linked views only). */
    val residualSigmaPx: Double? = null,
    /** Fraction of its detections that lie close to a non-neighbouring LED in the image (self-overlap). */
    val crowdedFraction: Double = 0.0,
)

/** One line per kind of problem, for the result screen and the details: "5 LEDs need a wider angle". */
fun issueSummary(issues: List<LedIssue>): List<String> {
    val n = issues.groupingBy { it }.eachCount()
    fun leds(k: Int) = if (k == 1) "1 LED" else "$k LEDs"
    return listOfNotNull(
        n[LedIssue.NEEDS_SECOND_VIEW]?.let { "${leds(it)} need a second view" },
        n[LedIssue.NEEDS_WIDER_ANGLE]?.let { "${leds(it)} need a wider angle" },
        n[LedIssue.IMPRECISE]?.let { "${leds(it)} are blurry or far away in their views" },
        n[LedIssue.INCONSISTENT]?.let { "${leds(it)} have inconsistent views" },
        n[LedIssue.ONLY_IN_UNLINKED_VIEW]?.let { "${leds(it)} are only in views that aren't connected" },
        n[LedIssue.NOT_SEEN]?.let { "${leds(it)} were not seen" },
    )
}

/**
 * Fraction of the detections that lie closer than [factor] × the median neighbour spacing (in
 * the image) to an LED at least 3 indices away: the strip overlaps itself in this view (a rolled
 * up reel, a dense bundle). 0 with fewer than 10 detections.
 */
fun crowdedFraction(detections: List<Detection>, factor: Double = 0.5, strips: StripBreaks = StripBreaks.NONE): Double {
    if (detections.size < 10) return 0.0
    val byIndex = detections.associateBy { it.index }
    val steps = detections.mapNotNull { d -> byIndex[d.index + 1]?.takeIf { strips.adjacent(d.index) }?.let { kotlin.math.hypot(it.x - d.x, it.y - d.y) } }.sorted()
    if (steps.size < 5) return 0.0
    val limit = factor * steps[steps.size / 2]
    val crowded = detections.count { d ->
        detections.any { o -> (abs(o.index - d.index) >= 3 || !strips.same(o.index, d.index)) && kotlin.math.hypot(o.x - d.x, o.y - d.y) < limit }
    }
    return crowded.toDouble() / detections.size
}

/**
 * LEDs whose decoded index does not fit the strip: the strip's neighbours of an LED are always
 * close to it in the picture (one spacing), so an LED none of whose detected neighbours (index
 * ±1, ±2) lies within [factor] median neighbour steps was most likely decoded wrong (a missed or
 * corrupted bit). Only LEDs with at least one detected neighbour count.
 */
fun misfitIndices(detections: List<Detection>, factor: Double = 4.0, strips: StripBreaks = StripBreaks.NONE): Int {
    if (detections.size < 5) return 0
    val byIndex = detections.associateBy { it.index }
    val steps = detections.mapNotNull { d -> byIndex[d.index + 1]?.takeIf { strips.adjacent(d.index) }?.let { kotlin.math.hypot(it.x - d.x, it.y - d.y) } }.sorted()
    if (steps.size < 3) return 0
    val limit = factor * steps[steps.size / 2] + 3.0
    return detections.count { d ->
        val near = listOf(-2, -1, 1, 2).mapNotNull { byIndex[d.index + it]?.takeIf { o -> strips.same(o.index, d.index) } }
        near.isNotEmpty() && near.none { o -> kotlin.math.hypot(o.x - d.x, o.y - d.y) <= limit * abs(o.index - d.index) }
    }
}

sealed interface ReconstructionMessage {
    /** Short UI text. */
    val text: String

    data class ViewLinked(val viewId: Int) : ReconstructionMessage {
        override val text get() = "View linked."
    }

    data class ViewPending(val viewId: Int, val problem: LinkProblem) : ReconstructionMessage {
        override val text get() = when (problem) {
            LinkProblem.NO_GRAVITY -> "This view has no gravity reading and can't be used."
            else -> "Couldn't connect this view – include some green LEDs in the picture."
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

    /** Many LEDs overlap in the image, or many have inconsistent views. */
    data object HeavyOverlap : ReconstructionMessage {
        override val text get() = "This shape overlaps itself a lot – the 2D map may work better."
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
    /** The strip overlaps itself a lot (see [ReconstructionMessage.HeavyOverlap]). */
    val heavyOverlap: Boolean = false,
) {
    /** "n LEDs need a wider angle", … for the LEDs that are not located. */
    val issueSummary: List<String> get() = issueSummary(leds.map { it.issue }.filter { it != LedIssue.NONE })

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
    /** Several strips (a room): LEDs across a boundary are not neighbours (spacing, interpolation). */
    val strips: StripBreaks = StripBreaks.NONE,
) {
    private inner class View(val obs: ViewObservation) {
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
        /** Robust residual scale of its detections, px per axis. */
        var sigma: Double = 1.0
        val crowded = crowdedFraction(obs.detections, strips = strips)

        fun uses(i: Int) = linked && i in det && i !in outliers
    }

    private val views = ArrayList<View>()
    private val points = arrayOfNulls<Vec3>(ledCount)
    private val triangulated = BooleanArray(ledCount)
    private var initialized = false
    private var refHeading = 0.0
    private var reference: View? = null
    private var focal = 1.0
    private val bundle = BundleAdjuster(config.bundle, spacingM, strips)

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
        val overlap = heavyOverlap(states)
        if (overlap) messages += ReconstructionMessage.HeavyOverlap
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
            heavyOverlap = overlap,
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
        clusterKey = null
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
        val dists = rp.points.keys.filter { it + 1 in rp.points && strips.adjacent(it) }.map { (rp.points.getValue(it) - rp.points.getValue(it + 1)).norm }.sorted()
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

    /**
     * Links pending views until nothing changes: each by PnP against the triangulated LEDs, else
     * by its relative pose to any linked view it shares enough LEDs with; then pending views
     * that overlap each other are reconstructed as a cluster and merged in ([mergeCluster]).
     */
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
            if (!progress && clustersEnabled && mergeCluster()) progress = true
        }
    }

    private fun tryLink(v: View): Boolean {
        val ids = v.det.keys.filter { known(it) }.sorted()
        v.sharedKnown = ids.size
        if (ids.size >= config.minKnownToLink && linkByPnP(v, ids)) return true
        val partners = linkedViews().map { u -> u to v.det.keys.filter { it in u.det && it !in u.outliers }.sorted() }
            .filter { it.second.size >= config.minSharedToLinkRelative }
            .sortedByDescending { it.second.size }
        if (linkByRelativePose(v, partners)) return true
        v.problem = if (ids.size < config.minKnownToLink && partners.isEmpty()) LinkProblem.TOO_FEW_SHARED else LinkProblem.NO_CONSISTENT_POSE
        return false
    }

    /** Gravity-aligned PnP against the triangulated LEDs [ids] that [v] sees. */
    private fun linkByPnP(v: View, ids: List<Int>): Boolean {
        val lev = v.levelling!!
        val pts = ids.map { points[it]!! }
        val rays = ids.map { lev.tMul(ray(v, it)) }
        val pose = Geometry3D.absolutePose(ids, pts, rays, { k, x, theta, c ->
            reprojectionError(v, ids[k], x, lev * Mat3.rotY(theta), c)
        }, config.inlierPx)
        val inl = pose?.inliers?.map { ids[it] }.orEmpty()
        if (pose == null || inl.size < config.minInliers || inl.size < config.minInlierFraction * ids.size || extent(inl.map { points[it]!! }) < config.minLinkExtentSpacings * spacingM) {
            return false
        }
        v.r = lev * Mat3.rotY(pose.theta)
        v.c = pose.center
        val inSet = inl.toSet()
        v.outliers.clear()
        for (i in ids) if (i !in inSet) v.outliers += i
        v.linked = true
        v.problem = null
        return true
    }

    /**
     * Links [v] through any single linked view it shares enough detections with, even if those
     * LEDs are only one-view so far: the gravity-aligned relative pose (as for the first pair),
     * the baseline's length from the strip spacing of the triangulated shared LEDs. Checked
     * against the triangulated LEDs [v] sees, if any.
     */
    private fun linkByRelativePose(v: View, candidates: List<Pair<View, List<Int>>>): Boolean {
        val lev = v.levelling ?: return false
        val minPar = Math.toRadians(config.minInitParallaxDegrees)
        for ((u, shared) in candidates.take(3)) {
            val wa = shared.map { u.r.tMul(ray(u, it)) }
            val wb = shared.map { lev.tMul(ray(v, it)) }
            val rp = Geometry3D.relativePose(shared, wa, wb, { i, x, theta, c ->
                max(reprojectionError(u, i, u.c + x, u.r, u.c), reprojectionError(v, i, u.c + x, lev * Mat3.rotY(theta), u.c + c))
            }, config.inlierPx)
            if (rp == null) continue
            if (rp.inliers.size < config.minInliers || rp.inliers.size < config.minInlierFraction * shared.size || rp.medianParallax < minPar) continue
            val dists = rp.points.keys.filter { it + 1 in rp.points && strips.adjacent(it) }.map { (rp.points.getValue(it) - rp.points.getValue(it + 1)).norm }.sorted()
            if (dists.size < 3) continue
            val scale = spacingM / dists[dists.size / 2]
            val r = lev * Mat3.rotY(rp.theta)
            val c = u.c + rp.center * scale
            // must agree with what is already triangulated
            val known = v.det.keys.filter { known(it) }
            if (known.size >= 3) {
                val errs = known.map { reprojectionError(v, it, points[it]!!, r, c) }.sorted()
                if (errs[errs.size / 2] > config.inlierPx) continue
            }
            v.r = r
            v.c = c
            val inSet = rp.inliers.toSet()
            v.outliers.clear()
            for (i in shared) if (i !in inSet) v.outliers += i
            v.linked = true
            v.problem = null
            return true
        }
        return false
    }

    /** Largest distance between any two of [pts]. */
    private fun extent(pts: List<Vec3>): Double {
        var best = 0.0
        for (a in pts.indices) for (b in a + 1 until pts.size) best = max(best, (pts[a] - pts[b]).norm)
        return best
    }

    // --- pending clusters -------------------------------------------------------------------

    /** Sub-reconstructions don't look for clusters themselves. */
    private var clustersEnabled = true

    /** Pending views and model state of the last cluster attempt (it is not repeated unchanged). */
    private var clusterKey: Any? = null

    /**
     * Pending views that overlap each other but not the model are reconstructed on their own
     * (a sub-model with its own first pair). As soon as it shares enough triangulated LEDs with
     * the model, it is merged by a gravity-aligned similarity (yaw, translation and a scale
     * that the strip spacing already fixes in both, so it is nearly rigid) and its views are
     * linked. If the sub-model has more views than the model itself (a weak first pair, e.g.
     * from two views at almost the same spot), the reconstruction starts over from the
     * sub-model's views and keeps whichever links more views.
     */
    private fun mergeCluster(): Boolean {
        val pend = views.filter { !it.linked && it.levelling != null }
        if (pend.size < 2) return false
        val key = pend.map { it.obs.id } to linkedViews().map { it.obs.id }
        if (key == clusterKey) return false
        clusterKey = key
        val sub = Reconstructor(ledCount, spacingM, config, strips).also { it.clustersEnabled = false }
        for (v in pend) sub.addView(v.obs)
        if (!sub.initialized) return false
        val subLinked = sub.views.filter { it.linked }
        if (subLinked.size < 2) return false
        val shared = (0 until ledCount).filter { known(it) && sub.known(it) }
        if (shared.size >= config.minSharedToMerge) {
            val t = Geometry3D.yawSimilarity(shared.map { sub.points[it]!! }, shared.map { points[it]!! }, max(3 * spacingM, 0.03))
            if (t != null && t.inliers >= config.minSharedToMerge && t.inliers >= config.minInlierFraction * shared.size && abs(t.scale - 1) < 0.2) {
                val ry = Mat3.rotY(t.yaw)
                for (sv in subLinked) {
                    val v = views.first { it.obs.id == sv.obs.id }
                    v.r = sv.r * ry.transposed()
                    v.c = ry * sv.c * t.scale + t.translation
                    v.outliers.clear()
                    v.outliers += sv.outliers
                    v.linked = true
                    v.problem = null
                }
                placePoints()
                adjust()
                return true
            }
        }
        if (subLinked.size > linkedViews().size) {
            // start over from the cluster's views first; keep it if it links more
            val order = subLinked.map { it.obs } + views.map { it.obs }.filter { o -> subLinked.none { it.obs.id == o.id } }
            val alt = Reconstructor(ledCount, spacingM, config, strips).also { it.clustersEnabled = false }
            for (o in order) alt.addView(o)
            if (alt.views.count { it.linked } > linkedViews().size) {
                adopt(alt, views.map { it.obs.id })
                return true
            }
        }
        return false
    }

    /** Takes over [other]'s state, keeping the view order [order]. */
    private fun adopt(other: Reconstructor, order: List<Int>) {
        views.clear()
        views += order.map { id -> other.views.first { it.obs.id == id } }
        for (i in 0 until ledCount) { points[i] = other.points[i]; triangulated[i] = other.triangulated[i] }
        initialized = other.initialized
        refHeading = other.refHeading
        reference = other.reference?.let { r -> views.first { it.obs.id == r.obs.id } }
        focal = other.focal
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
                if (j !in 0 until ledCount || !strips.same(i, j)) break
                val p = points[j] ?: continue
                depths += (v.r * (p - v.c)).z
                break
            }
        }
        if (depths.isNotEmpty()) return depths.average()
        // nothing placed on this strip yet (another strip of a room): from its LED spacing in
        // this view, as for the first view; the median depth of the other strips can be far off
        if (!strips.isEmpty) spacingDepth(v, i)?.let { return it }
        val all = points.filterNotNull().map { (v.r * (it - v.c)).z }.filter { it > 0 }.sorted()
        return if (all.isEmpty()) 1.0 else all[all.size / 2]
    }

    /** Depth at which [v]'s detections of [i]'s strip are one spacing apart (median), null with < 3 pairs. */
    private fun spacingDepth(v: View, i: Int): Double? {
        val ids = v.det.keys.filter { strips.same(it, i) && it !in v.outliers }.sorted()
        val rays = ids.associateWith { ray(v, it).let { d -> d / d.z } }
        val dists = ids.filter { it + 1 in rays && strips.adjacent(it) }.map { (rays.getValue(it) - rays.getValue(it + 1)).norm }.sorted()
        if (dists.size < 3) return null
        return spacingM / dists[dists.size / 2]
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
        updateResidualScales()
        lastBundleMillis += (System.nanoTime() - t0) / 1e6
    }

    /** One bundle adjustment; returns how many detections changed their outlier state. */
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
        // outliers: far off for their view's residual scale (or behind the camera); decided
        // afresh every round, so a detection that fits after the adjustment counts again
        updateResidualScales()
        var changed = 0
        for (v in linked) {
            val limit = max(config.outlierPx, config.outlierSigmas * v.sigma)
            for (i in v.det.keys) {
                val x = points[i] ?: continue
                val out = reprojectionError(v, i, x) > limit
                if (out != (i in v.outliers)) {
                    if (out) v.outliers += i else v.outliers -= i
                    changed++
                }
            }
        }
        return changed
    }

    /**
     * Each linked view's robust residual scale (px per axis): the median reprojection error of
     * its detections of LEDs in ≥ 2 views / 1.1774 (median of a 2D gaussian error), corrected
     * for the degrees of freedom the fit absorbed, at least
     * [ReconstructionConfig.minResidualSigmaPx]. A slightly blurred view gets a larger scale, so
     * its detections count with less weight instead of not at all.
     */
    private fun updateResidualScales() {
        val linked = linkedViews()
        val n = IntArray(ledCount) { i -> if (points[i] == null) 0 else linked.count { it.uses(i) } }
        // degrees of freedom: each LED in k ≥ 2 views has 2k coordinates and 3 parameters
        var coords = 0
        var params = 4 * linked.size
        for (k in n) if (k >= 2) { coords += 2 * k; params += 3 }
        val dofFactor = if (coords > params) sqrt(coords.toDouble() / (coords - params)).coerceIn(1.0, 1.5) else 1.5
        for (v in linked) {
            val used = v.det.keys.filter { v.uses(it) && points[it] != null }
            v.rms = Geometry3D.rms(used.map { reprojectionError(v, it, points[it]!!) })
            val errs = used.filter { n[it] >= 2 }.map { reprojectionError(v, it, points[it]!!) }.sorted()
            v.sigma = if (errs.size < 3) max(config.minResidualSigmaPx, 1.0)
            else max(config.minResidualSigmaPx, errs[errs.size / 2] / MEDIAN_2D * dofFactor)
        }
    }

    // --- status and result ------------------------------------------------------------------

    private fun ledStates(): List<LedState> {
        val linked = linkedViews()
        val pending = views.filter { !it.linked }
        return (0 until ledCount).map { i -> ledState(i, linked, pending.any { i in it.det }) }
    }

    private fun ledState(i: Int, linked: List<View>, inPending: Boolean): LedState {
        val x = points[i]
        val obs = linked.filter { it.uses(i) }
        val dropped = linked.any { i in it.det && i in it.outliers }
        if (obs.isEmpty() || x == null) {
            val issue = when {
                inPending -> LedIssue.ONLY_IN_UNLINKED_VIEW
                dropped -> LedIssue.INCONSISTENT
                else -> LedIssue.NOT_SEEN
            }
            return LedState(i, if (inPending || dropped) LedStatus.ONE_VIEW else LedStatus.UNSEEN, 0, inPending, issue = issue)
        }
        val rmsPx = Geometry3D.rms(obs.map { reprojectionError(it, i, x) })
        val angle = Math.toDegrees(Geometry3D.parallax(x, obs.map { it.c }))
        if (obs.size < 2) {
            return LedState(i, LedStatus.ONE_VIEW, 1, inPending, 0.0, rmsPx, Double.POSITIVE_INFINITY,
                if (dropped) LedIssue.INCONSISTENT else LedIssue.NEEDS_SECOND_VIEW)
        }
        if (!triangulated[i]) {
            return LedState(i, LedStatus.ONE_VIEW, obs.size, inPending, angle, rmsPx, Double.POSITIVE_INFINITY, LedIssue.NEEDS_WIDER_ANGLE)
        }
        val (unc, chi) = uncertainty(i, x, obs)
        val consistent = chi <= INCONSISTENT_CHI2
        val located = consistent && unc <= config.locatedMaxUncertaintyCm
        val issue = when {
            located -> LedIssue.NONE
            !consistent -> LedIssue.INCONSISTENT
            angle < config.wideAngleDegrees -> LedIssue.NEEDS_WIDER_ANGLE
            else -> LedIssue.IMPRECISE
        }
        return LedState(i, if (located) LedStatus.LOCATED else LedStatus.ONE_VIEW, obs.size, inPending, angle, rmsPx, unc, issue)
    }

    /**
     * Position uncertainty of LED [i] at [x] from its rays (cm, 1 σ along the worst direction)
     * and its normalized residual χ² (≈ 1 if its detections agree as well as the views' residual
     * scales predict). Each view constrains the point perpendicular to its ray with
     * σ = distance × σ_view / f; the information matrices add up, the covariance is the
     * inverse, inflated by χ² if that is above 1.
     */
    private fun uncertainty(i: Int, x: Vec3, obs: List<View>): Pair<Double, Double> {
        val info = DoubleArray(9)
        var chi = 0.0
        for (v in obs) {
            val toX = x - v.c
            val dist = toX.norm
            val d = toX / dist
            val f = v.obs.intrinsics.fx * focal
            val sp = dist * v.sigma / f
            val w = 1 / (sp * sp)
            for (a in 0..2) for (b in 0..2) info[a * 3 + b] += w * ((if (a == b) 1.0 else 0.0) - d[a] * d[b])
            val e = reprojectionError(v, i, x) / v.sigma
            chi += e * e
        }
        val chiN = chi / max(1, 2 * obs.size - 3)
        for (a in 0..2) info[a * 4] += 1e-2 // σ 10 m: keeps it invertible
        val cov = DoubleArray(9)
        for (c in 0..2) {
            val col = DoubleArray(3).also { it[c] = 1.0 }
            if (!choleskySolve(info.copyOf(), col, 3)) return Double.POSITIVE_INFINITY to chiN
            for (r in 0..2) cov[r * 3 + c] = col[r]
        }
        val maxEig = -smallestEigen(DoubleArray(9) { -cov[it] }).first
        return 100 * sqrt(max(0.0, maxEig) * max(1.0, chiN)) to chiN
    }

    private fun viewInfos() = views.map { v ->
        ViewInfo(
            v.obs.id, v.linked, v.det.size, v.sharedKnown, if (v.linked) v.rms else null,
            if (v.linked) null else (v.problem ?: LinkProblem.TOO_FEW_SHARED),
            if (v.linked) v.sigma else null, v.crowded,
        )
    }

    /**
     * The strip overlaps itself: in a view with ≥ 20 detections at least [OVERLAP_CROWDED] of
     * them are crowded, or at least [OVERLAP_INCONSISTENT] of the measured LEDs (≥ 8) have
     * inconsistent views.
     */
    private fun heavyOverlap(states: List<LedState>): Boolean {
        if (views.any { it.det.size >= 20 && it.crowded >= OVERLAP_CROWDED }) return true
        val measured = states.count { it.views >= 1 }
        val inconsistent = states.count { it.issue == LedIssue.INCONSISTENT }
        return inconsistent >= 8 && inconsistent >= OVERLAP_INCONSISTENT * measured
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
        val leds = (0 until ledCount).map { i ->
            val p = (pos[i] ?: Vec3.ZERO) - origin
            val st = states[i]
            val err = when {
                !measured[i] -> spacingM * 100 * (1 + distanceToMeasured(measured, i))
                st.uncertaintyCm.isFinite() && st.status == LedStatus.LOCATED -> st.uncertaintyCm
                // depth along the ray comes from the strip prior: good next to located LEDs, poor
                // for chains far from any (they can tilt along the line of sight)
                else -> spacingM * 100 * min(1.5 + distanceToLocated(states, i), 30.0)
            }
            MappedLed3D(
                i, p.x, p.y, p.z, st.status, st.views, err, !measured[i],
                rayAngleDegrees = st.rayAngleDegrees, reprojectionErrorPx = st.reprojectionErrorPx, issue = st.issue,
            )
        }
        val pairs = (0 until ledCount - 1).filter { strips.adjacent(it) && states[it].status == LedStatus.LOCATED && states[it + 1].status == LedStatus.LOCATED }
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
        val dists = ids.filter { it + 1 in rays && strips.adjacent(it) }.map { (rays.getValue(it) - rays.getValue(it + 1)).norm }.sorted()
        val depth = if (dists.isEmpty()) 1.0 else spacingM / dists[dists.size / 2]
        for (i in ids) out[i] = r.tMul(rays.getValue(i) * depth)
    }

    private fun distanceToLocated(states: List<LedState>, i: Int): Int {
        var best = ledCount
        for (j in 0 until ledCount) if (states[j].status == LedStatus.LOCATED && strips.same(i, j)) best = min(best, abs(j - i))
        return best
    }

    private fun distanceToMeasured(measured: BooleanArray, i: Int): Int {
        var best = ledCount
        for (j in 0 until ledCount) if (measured[j] && strips.same(i, j)) best = min(best, abs(j - i))
        return best
    }

    /** Fills unmeasured LEDs: linear between measured neighbours, extrapolated a little at the ends. */
    private fun interpolate(pos: Array<Vec3?>) {
        // each strip on its own; a strip with nothing measured stays at the origin
        for (r in strips.ranges(ledCount)) interpolate(pos, r)
    }

    private fun interpolate(pos: Array<Vec3?>, range: IntRange) {
        val known = range.filter { pos[it] != null }
        if (known.isEmpty()) return
        for (k in 0 until known.size - 1) {
            val a = known[k]
            val b = known[k + 1]
            for (i in a + 1 until b) pos[i] = pos[a]!! + (pos[b]!! - pos[a]!!) * ((i - a).toDouble() / (b - a))
        }
        fun extend(from: Int, step: Int) {
            val last = pos[from]!!
            val prev = (from - step).takeIf { it in range }?.let { pos[it] }
            val dir = if (prev != null) (last - prev).normalized() else Vec3.ZERO
            var i = from + step
            var n = 1
            while (i in range) {
                pos[i] = last + dir * (spacingM * min(n, config.maxExtrapolated))
                i += step
                n++
            }
        }
        extend(known.first(), -1)
        extend(known.last(), 1)
    }

    companion object {
        /** Median of |e| for a 2D gaussian error with σ = 1 per axis (√(2 ln 2)). */
        private const val MEDIAN_2D = 1.1774

        /** Heavy overlap: crowded fraction of a view, fraction of inconsistent LEDs. */
        internal const val OVERLAP_CROWDED = 0.2
        internal const val OVERLAP_INCONSISTENT = 0.15

        /** Normalized χ² above which an LED's views count as inconsistent. */
        internal const val INCONSISTENT_CHI2 = 9.0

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

/**
 * Where new strips begin in a room's LED index (several devices): consecutive indices across a
 * boundary are not neighbours on a strip.
 */
class StripBreaks(breaks: Collection<Int>) {
    private val sorted = breaks.filter { it > 0 }.toSortedSet().toIntArray()

    val isEmpty: Boolean get() = sorted.isEmpty()

    /** Strip number of LED [i]. */
    fun stripOf(i: Int): Int {
        var k = java.util.Arrays.binarySearch(sorted, i)
        if (k < 0) k = -k - 1 else k += 1
        return k
    }

    fun same(i: Int, j: Int): Boolean = sorted.isEmpty() || stripOf(i) == stripOf(j)

    /** LED [i] and [i] + 1 are neighbours on one strip. */
    fun adjacent(i: Int): Boolean = sorted.isEmpty() || java.util.Arrays.binarySearch(sorted, i + 1) < 0

    /** The strips as index ranges of 0 until [ledCount]. */
    fun ranges(ledCount: Int): List<IntRange> {
        val starts = listOf(0) + sorted.filter { it < ledCount }
        return starts.mapIndexed { k, a -> a until (starts.getOrNull(k + 1) ?: ledCount) }.filter { !it.isEmpty() }
    }

    override fun toString(): String = "StripBreaks(${sorted.toList()})"

    companion object {
        val NONE = StripBreaks(emptyList())
    }
}
