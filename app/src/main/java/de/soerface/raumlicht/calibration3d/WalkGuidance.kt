package de.soerface.raumlicht.calibration3d

import de.soerface.raumlicht.mapping3d.LedIssue
import de.soerface.raumlicht.mapping3d.LedMap3D
import de.soerface.raumlicht.mapping3d.LedStatus
import de.soerface.raumlicht.mapping3d.Mat3
import de.soerface.raumlicht.mapping3d.Vec3
import de.soerface.raumlicht.mapping3d.ViewObservation
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/** Which way the walk screen's arrow points. */
enum class GuidanceArrow {
    /** Walk around the strip (to your left / right, facing it). */
    WALK_LEFT, WALK_RIGHT,

    /** Hold the phone higher / lower. */
    HIGHER, LOWER,

    /** Step closer / back. */
    CLOSER, BACK,

    /** Same spot: turn the phone towards the LEDs that need work. */
    AIM_LEFT, AIM_RIGHT, AIM_UP, AIM_DOWN,

    /** This spot is good: hold still. */
    HOLD,

    /** The last view could not be connected: back to where green LEDs are in view. */
    RECONNECT,

    /** Nothing to do (no view yet, or every LED located). */
    NONE,
}

/** What a [GuidanceDirective] says, for the UI to put it in words in the app's language. */
enum class GuidanceKind { NONE, SECOND_VIEW, WALK_ON, RECONNECT, ALL_LOCATED, SEARCH, WALK, HEIGHT, STEP_BACK, CLOSER, HOLD, AIM }

data class GuidanceDirective(
    val arrow: GuidanceArrow,
    /** One short sentence. */
    val text: String,
    /** Under it: "n LEDs still need a second angle" (null if nothing is left). */
    val detail: String? = null,
    val kind: GuidanceKind = GuidanceKind.NONE,
    /** [GuidanceKind.WALK]: only a little. */
    val little: Boolean = false,
    /** [GuidanceKind.WALK] / [GuidanceKind.HEIGHT]: hold the phone higher (1) or lower (-1), 0: as is. */
    val height: Int = 0,
    /** [GuidanceKind.AIM]: at the red (unseen) LEDs, else the amber ones. */
    val red: Boolean = false,
    /** For [detail]: LEDs seen in one view only, and unseen LEDs. */
    val oneView: Int = 0,
    val unseen: Int = 0,
)

/**
 * Where to go next on the 3D walk (docs/3d-mapping.md, "As built: round 2"), plain Kotlin.
 *
 * [WalkGuidance.Model.from] turns the current map into a plan: the needy LEDs (one view,
 * imprecise, inconsistent and unseen ones, the latter interpolated along the strip) and, for
 * every candidate spot around the strip (every 10° at three heights, at the usual distance),
 * how many of them a view from there would help: an LED seen before needs a ray 15–75° away
 * from all of its rays; an unseen one a direction ≥ 30° away from every view so far, on its
 * outer side. [Model.directive] then compares the best spot (ties: the nearest) with an
 * estimate of where the phone is now: the last linked view's position, turned around the strip
 * by the rotation sensor's change in heading since then (rough, but enough for a direction).
 */
object WalkGuidance {
    /** A linked view in model coordinates plus its sensor orientation (camera to sensor world), if any. */
    class ViewSpot(val id: Int, val position: Vec3, val cameraToModel: Mat3, val sensor: Mat3?, val gravityCam: Vec3?)

    /**
     * An LED that needs work: where it is, the linked views' positions it was seen from and,
     * for unseen ones, the horizontal direction away from the strip's centre (null if at it).
     */
    class Need(
        val index: Int,
        val position: Vec3,
        val status: LedStatus,
        val issue: LedIssue,
        val seenFrom: List<Vec3>,
        val outward: Vec3? = null,
        /** Linked views that did not see it (it is hidden or faces away there). */
        val missedFrom: List<Vec3> = emptyList(),
    )

    class Candidate(val azimuth: Double, val height: Double, val position: Vec3, val gain: Double)

    class Model(
        val center: Vec3,
        val distance: Double,
        val views: List<ViewSpot>,
        val needs: List<Need>,
        /** Spots around the strip where a view would help, with how much. */
        val candidates: List<Candidate>,
        val oneView: Int,
        val unseen: Int,
        /** The most recent view is not connected. */
        val lastPending: Boolean,
        /** Views captured (linked or not). */
        val captured: Int,
        /** Heading offset from the sensor world to the model, radians (null: no rotation sensor). */
        private val sensorOffset: Double?,
        /** "Up" of the sensor's world (ENU: z; the simulation: y). */
        private val sensorUp: Vec3?,
    ) {
        /** Rough current camera position and camera-to-model rotation from the sensor orientation [now] (null: unknown). */
        fun current(now: Mat3?): Pair<Vec3, Mat3>? {
            val last = views.lastOrNull() ?: return null
            if (now == null || sensorOffset == null || sensorUp == null || last.sensor == null) return last.position to last.cameraToModel
            // the phone's heading changed by Δ since the last view: it walked Δ around the strip
            val delta = angleDiff(heading(now.col(2), sensorUp), heading(last.sensor.col(2), sensorUp))
            val rel = last.position - center
            val pos = center + Mat3.rotY(delta) * rel
            val rot = Mat3.rotY(sensorOffset) * sensorToModel(now, sensorUp)
            return pos to rot
        }

        fun directive(now: Mat3?): GuidanceDirective {
            if (views.isEmpty()) {
                // not started: the second view needs some angle to the first one
                return when (captured) {
                    0 -> GuidanceDirective(GuidanceArrow.NONE, "")
                    1 -> GuidanceDirective(GuidanceArrow.WALK_RIGHT, "Walk about 30° around the strip (either way) and capture the next view.", kind = GuidanceKind.SECOND_VIEW)
                    else -> GuidanceDirective(GuidanceArrow.WALK_RIGHT, "Walk on around the strip, about 30° from the first view, keeping most of the strip in the picture.", kind = GuidanceKind.WALK_ON)
                }
            }
            val second = if (oneView == 1) "1 LED still needs a second angle" else "$oneView LEDs still need a second angle"
            val detail = when {
                oneView == 0 && unseen == 0 -> null
                unseen == 0 -> second
                oneView == 0 -> "${leds(unseen)} not seen yet"
                else -> "$second · $unseen not seen yet"
            }
            if (lastPending) {
                val arrow = toward(now, views.last().position)
                return GuidanceDirective(arrow, "Couldn't connect this view – include some green LEDs in the picture.", detail, GuidanceKind.RECONNECT, oneView = oneView, unseen = unseen)
            }
            if (needs.isEmpty()) return GuidanceDirective(GuidanceArrow.NONE, "Every LED is located.", null, GuidanceKind.ALL_LOCATED)
            val (pos, rot) = current(now) ?: return GuidanceDirective(GuidanceArrow.NONE, "", detail, oneView = oneView, unseen = unseen)
            val azNow = azimuth(pos)
            val target = best(pos) ?: return GuidanceDirective(GuidanceArrow.NONE, "Walk around the strip and look for amber or red LEDs.", detail, GuidanceKind.SEARCH, oneView = oneView, unseen = unseen)
            val dAz = Math.toDegrees(angleDiff(target.azimuth, azNow))
            val dh = target.height - pos.y
            val heightWord = when {
                dh > HEIGHT_STEP -> "higher"
                dh < -HEIGHT_STEP -> "lower"
                else -> null
            }
            if (abs(dAz) >= WALK_DEGREES) {
                val right = dAz > 0
                val text = "Walk ${if (abs(dAz) < 20) "a little " else ""}${if (right) "right" else "left"} around the strip" +
                    (heightWord?.let { " and hold the phone $it." } ?: ".")
                return GuidanceDirective(
                    if (right) GuidanceArrow.WALK_RIGHT else GuidanceArrow.WALK_LEFT, text, detail, GuidanceKind.WALK,
                    little = abs(dAz) < 20, height = if (dh > HEIGHT_STEP) 1 else if (dh < -HEIGHT_STEP) -1 else 0, oneView = oneView, unseen = unseen,
                )
            }
            if (heightWord != null) {
                return GuidanceDirective(
                    if (dh > 0) GuidanceArrow.HIGHER else GuidanceArrow.LOWER,
                    "Move $heightWord – hold the phone $heightWord.", detail, GuidanceKind.HEIGHT,
                    height = if (dh > 0) 1 else -1, oneView = oneView, unseen = unseen,
                )
            }
            // the spot is right: distance and aim
            val helped = needs.filter { helps(it, target.position, views) > 0 }.ifEmpty { needs }
            val centroid = helped.fold(Vec3.ZERO) { a, n -> a + n.position } / helped.size.toDouble()
            val toTarget = centroid - pos
            val spread = helped.maxOf { Vec3.angle(it.position - pos, toTarget) }
            val dist = toTarget.norm
            if (spread > Math.toRadians(HALF_FOV_DEGREES * 0.9) || dist < 0.35) {
                return GuidanceDirective(GuidanceArrow.BACK, "Step back so the amber LEDs fit in the picture.", detail, GuidanceKind.STEP_BACK, oneView = oneView, unseen = unseen)
            }
            if (dist > max(1.6 * distance, 2.5)) {
                return GuidanceDirective(GuidanceArrow.CLOSER, "Step closer to the strip.", detail, GuidanceKind.CLOSER, oneView = oneView, unseen = unseen)
            }
            val f = rot.col(2)
            val dir = toTarget.normalized()
            if (Vec3.angle(f, dir) < Math.toRadians(AIM_DEGREES)) {
                return GuidanceDirective(GuidanceArrow.HOLD, "Good spot – hold still.", detail, GuidanceKind.HOLD, oneView = oneView, unseen = unseen)
            }
            val rightAxis = rot.col(0)
            val downAxis = rot.col(1)
            val x = dir dot rightAxis
            val y = dir dot downAxis
            val (arrow, word) = if (abs(x) >= abs(y)) {
                if (x > 0) GuidanceArrow.AIM_RIGHT to "on the right" else GuidanceArrow.AIM_LEFT to "on the left"
            } else {
                if (y > 0) GuidanceArrow.AIM_DOWN to "below" else GuidanceArrow.AIM_UP to "above"
            }
            val what = if (helped.all { it.status == LedStatus.UNSEEN }) "red" else "amber"
            return GuidanceDirective(arrow, "Same spot – aim at the $what LEDs $word.", detail, GuidanceKind.AIM, red = what == "red", oneView = oneView, unseen = unseen)
        }

        /** The spot that helps most, less a cost for getting there from [pos]. */
        fun best(pos: Vec3): Candidate? {
            val az = azimuth(pos)
            return candidates.maxByOrNull { it.gain - TRAVEL_COST * (abs(angleDiff(it.azimuth, az)) / PI + abs(it.height - pos.y)) }
        }

        private fun toward(now: Mat3?, place: Vec3): GuidanceArrow {
            val (pos, _) = current(now) ?: return GuidanceArrow.RECONNECT
            val d = Math.toDegrees(angleDiff(azimuth(place), azimuth(pos)))
            return when {
                d >= WALK_DEGREES -> GuidanceArrow.WALK_RIGHT
                d <= -WALK_DEGREES -> GuidanceArrow.WALK_LEFT
                else -> GuidanceArrow.RECONNECT
            }
        }

        /** Azimuth (radians) of [p] around the strip, as [CameraPose3D.orbit][de.soerface.raumlicht.calibration.sim.CameraPose3D] counts it. */
        fun azimuth(p: Vec3): Double = atan2(p.x - center.x, p.z - center.z)

        companion object {
            /**
             * Builds the plan from the current [map], the [observations] of the walk (for which
             * views saw which LED, and their sensor orientations, camera to sensor world).
             */
            fun from(map: LedMap3D, observations: List<ViewObservation>, sensorOrientations: Map<Int, Mat3>): Model {
                val obsById = observations.associateBy { it.id }
                val spots = map.views.mapNotNull { p ->
                    val o = obsById[p.id] ?: return@mapNotNull null
                    ViewSpot(p.id, p.position, p.rotation.toMatrix(), sensorOrientations[p.id], o.gravityCam)
                }.sortedBy { it.id }
                val lastPending = observations.isNotEmpty() && observations.maxOf { it.id } !in map.views.map { it.id }.toSet() && map.views.isNotEmpty()
                val measured = map.leds.filter { !it.estimated }
                val center = (measured.ifEmpty { map.leds }).let { l -> l.fold(Vec3.ZERO) { a, m -> a + m.position } / max(1, l.size).toDouble() }
                val distance = spots.map { hypot(it.position.x - center.x, it.position.z - center.z) }.sorted().let { if (it.isEmpty()) 2.0 else it[it.size / 2] }
                val spotById = spots.associateBy { it.id }
                val needs = map.leds.filter { it.status != LedStatus.LOCATED }.map { l ->
                    val (seen, notSeen) = spots.partition { s -> obsById[s.id]?.detectedIndices?.contains(l.index) == true }
                    // missed: it was in the picture (not just outside the frame) and still not seen
                    val missed = notSeen.filter { s -> Vec3.angle(s.cameraToModel.col(2), l.position - s.position) < Math.toRadians(HALF_FOV_DEGREES) }
                    val out = Vec3(l.position.x - center.x, 0.0, l.position.z - center.z)
                    Need(l.index, l.position, l.status, l.issue, seen.map { it.position }, out.takeIf { it.norm > 0.03 }?.normalized(), missed.map { it.position })
                }.filter { it.issue != LedIssue.ONLY_IN_UNLINKED_VIEW }
                // the sensor's world: its up axis and its heading offset to the model
                val ups = spots.mapNotNull { s -> s.sensor?.let { r -> s.gravityCam?.let { g -> r * (-g) } } }
                val sensorUp = if (ups.isEmpty()) null else ups.fold(Vec3.ZERO) { a, b -> a + b }.normalized()
                val offset = if (sensorUp == null) null else {
                    var sx = 0.0
                    var sy = 0.0
                    for (s in spots) {
                        val r = s.sensor ?: continue
                        val d = heading(s.cameraToModel.col(2), Vec3.UP) - heading(sensorToModel(r, sensorUp).col(2), Vec3.UP)
                        sx += cos(d); sy += sin(d)
                    }
                    atan2(sy, sx)
                }
                val heights = spots.map { it.position.y }.sorted().let { if (it.isEmpty()) center.y + 0.3 else it[it.size / 2] }
                val candidates = ArrayList<Candidate>()
                if (needs.isNotEmpty() && spots.isNotEmpty()) {
                    for (k in 0 until 36) {
                        val az = k * PI / 18
                        // a new view must overlap the model to connect: not too far from every view
                        val nearest = spots.minOf { abs(angleDiff(az, atan2(it.position.x - center.x, it.position.z - center.z))) }
                        if (nearest > Math.toRadians(MAX_STEP_DEGREES)) continue
                        for (dh in listOf(-HEIGHT_LEVEL, 0.0, HEIGHT_LEVEL)) {
                            val h = heights + dh
                            val q = Vec3(center.x + distance * sin(az), h, center.z + distance * cos(az))
                            val gain = needs.sumOf { helps(it, q, spots) }
                            if (gain > 0) candidates += Candidate(az, h, q, gain)
                        }
                    }
                }
                return Model(
                    center, distance, spots, needs, candidates,
                    oneView = map.leds.count { it.status == LedStatus.ONE_VIEW },
                    unseen = map.leds.count { it.status == LedStatus.UNSEEN },
                    lastPending = lastPending,
                    captured = observations.size,
                    sensorOffset = offset,
                    sensorUp = sensorUp,
                )
            }

        }
    }

    /** How much a view from [q] helps LED [n] (0, or a weight up to 1). */
    internal fun helps(n: Need, q: Vec3, views: List<ViewSpot>): Double {
        val toQ = q - n.position
        // a view from about there did not see it: hidden from there
        if (n.missedFrom.any { Math.toDegrees(Vec3.angle(toQ, it - n.position)) < 12.0 }) return 0.0
        if (n.seenFrom.isNotEmpty()) {
            val angles = n.seenFrom.map { Math.toDegrees(Vec3.angle(toQ, it - n.position)) }
            // a new angle, but still on the side it shines to
            return if (angles.min() >= 15.0 && angles.min() <= 75.0) 1.0 else 0.0
        }
        // unseen: somewhere no view has looked from, on its outer side
        if (views.any { Math.toDegrees(Vec3.angle(toQ, it.position - n.position)) < 30.0 }) return 0.0
        val out = n.outward ?: return UNSEEN_WEIGHT
        val flat = Vec3(toQ.x, 0.0, toQ.z)
        return if (flat.norm < 1e-9 || Math.toDegrees(Vec3.angle(flat, out)) <= 80.0) UNSEEN_WEIGHT else 0.0
    }

    private fun leds(n: Int) = if (n == 1) "1 LED" else "$n LEDs"

    /** Heading (radians, counter-clockwise seen from above) of direction [f] about [up]. */
    internal fun heading(f: Vec3, up: Vec3): Double {
        val u = up.normalized()
        val e1 = (if (abs(u.z) < 0.9) Vec3(0.0, 0.0, 1.0) else Vec3(1.0, 0.0, 0.0)).let { (it - u * (it dot u)).normalized() }
        val e2 = u cross e1
        return atan2(f dot e2, f dot e1)
    }

    /** A sensor camera-to-world rotation expressed with the model's axes (y up), heading arbitrary. */
    internal fun sensorToModel(r: Mat3, up: Vec3): Mat3 {
        val u = up.normalized()
        val e1 = (if (abs(u.z) < 0.9) Vec3(0.0, 0.0, 1.0) else Vec3(1.0, 0.0, 0.0)).let { (it - u * (it dot u)).normalized() }
        val e2 = u cross e1
        // sensor world (e2, u, e1) -> model (x, y, z): heading about up from e1 towards e2 = model heading from z towards x
        val toModel = Mat3.fromRows(e2, u, e1)
        return toModel * r
    }

    fun angleDiff(a: Double, b: Double): Double {
        var d = a - b
        while (d > PI) d -= 2 * PI
        while (d < -PI) d += 2 * PI
        return d
    }

    /** Candidate spots are at most this far around the strip from a view so far (to overlap), degrees. */
    const val MAX_STEP_DEGREES = 40.0

    /** Unseen LEDs count less (where they are is only interpolated). */
    const val UNSEEN_WEIGHT = 0.7

    /** Cost of walking half way around (or a metre up or down), in LEDs helped. */
    const val TRAVEL_COST = 3.0

    /** Walking around by less than this (degrees) is "same spot". */
    const val WALK_DEGREES = 8.0

    /** Height levels of the candidate spots, metres around the usual height. */
    const val HEIGHT_LEVEL = 0.45

    /** A height difference above this (m) is worth saying. */
    const val HEIGHT_STEP = 0.25

    /** Roughly half the camera's narrower field of view, degrees. */
    const val HALF_FOV_DEGREES = 25.0

    /** Aimed well enough when the LEDs are within this angle of the image centre, degrees. */
    const val AIM_DEGREES = 12.0
}
