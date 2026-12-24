package de.soerface.raumlicht.calibration.sim

import de.soerface.raumlicht.mapping3d.Vec3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** 3D shapes of the simulated strip. */
enum class Layout3DShape(val label: String) {
    /** A spiral around a cone (Christmas tree), on a solid cone. */
    TREE("Tree"),

    /** A helix around a solid cylinder (pole). */
    HELIX("Helix"),

    /** Rows on a wall with slight waviness: nearly planar. */
    WAVY_WALL("Wavy wall"),

    /** Rows across an inside corner of two walls at 90°. */
    SHELF_CORNER("Shelf corner"),

    /** A knotted free-form curve in space, LEDs facing outwards. */
    FREEFORM("Free-form 3D"),
}

/**
 * Ground truth for the 3D simulation: position and outward normal (direction of emission) of
 * every LED, in centimetres, y up. Visibility from a camera combines the emission angle with
 * occlusion by a solid core (the cone or cylinder the strip is wrapped on).
 */
class VirtualLayout3D(
    val shape: Layout3DShape,
    val positions: List<Vec3>,
    val normals: List<Vec3>,
    val spacingCm: Double,
    /** Signed distance to the solid core (negative inside), null = no core. */
    private val coreSdf: ((Vec3) -> Double)?,
    private val coreRadius: Double,
) {
    val size: Int get() = positions.size

    val centroid: Vec3 = positions.fold(Vec3.ZERO) { a, b -> a + b } / max(1, positions.size).toDouble()

    /** Cosine of the angle between LED [i]'s normal and the direction to [eye], or -1 if occluded. */
    fun facing(i: Int, eye: Vec3): Double {
        val p = positions[i]
        val toEye = eye - p
        val dist = toEye.norm
        val cos = (normals[i] dot toEye) / dist
        val sdf = coreSdf ?: return cos
        // march from the LED towards the eye until clear of the core
        val dir = toEye / dist
        var t = 1.0
        val limit = minOf(dist, (p - centroid).norm + coreRadius * 2 + 10)
        while (t < limit) {
            if (sdf(p + dir * t) < 0) return -1.0
            t += 0.7
        }
        return cos
    }

    companion object {
        const val MAX_EMISSION_DEGREES = 80.0

        /**
         * Several strips in one room: [parts] moved by their offsets (cm), in LED order (the
         * room's devices one after the other). Their cores all occlude.
         */
        fun combine(parts: List<Pair<VirtualLayout3D, Vec3>>): VirtualLayout3D {
            require(parts.isNotEmpty())
            val sdfs = parts.mapNotNull { (l, o) -> l.coreSdf?.let { f -> { q: Vec3 -> f(q - o) } } }
            return VirtualLayout3D(
                parts.first().first.shape,
                parts.flatMap { (l, o) -> l.positions.map { it + o } },
                parts.flatMap { it.first.normals },
                parts.first().first.spacingCm,
                if (sdfs.isEmpty()) null else { q -> sdfs.minOf { it(q) } },
                parts.maxOf { it.first.coreRadius },
            )
        }

        fun create(shape: Layout3DShape, ledCount: Int = 150, spacingCm: Double = 100.0 / 30): VirtualLayout3D {
            val length = (ledCount - 1) * spacingCm
            return when (shape) {
                Layout3DShape.TREE -> {
                    // cone of height h, base radius rb; spiral from 8% to 90% of the height
                    val turns = 3.2
                    val raw = (0..4000).map { k ->
                        val t = k / 4000.0
                        val y = 0.08 + 0.82 * t
                        val r = 0.42 * (1 - y)
                        val a = t * turns * 2 * PI
                        Vec3(r * cos(a), y, r * sin(a))
                    }
                    val (pts, scale) = placeAlong(raw, ledCount, length)
                    val h = scale
                    val rb = 0.42 * scale
                    val normals = pts.map { p ->
                        val radial = Vec3(p.x, 0.0, p.z).normalized()
                        (radial * h + Vec3(0.0, rb, 0.0)).normalized()
                    }
                    // the strip lies on the cone; the solid core is 1 cm smaller
                    val sdf = { q: Vec3 ->
                        val rr = sqrt(q.x * q.x + q.z * q.z)
                        if (q.y < 0 || q.y > h) 1.0 else (rr - rb * (1 - q.y / h)) * h / sqrt(h * h + rb * rb) + 1.0
                    }
                    VirtualLayout3D(shape, pts, normals, spacingCm, sdf, rb)
                }
                Layout3DShape.HELIX -> {
                    val turns = 6.0
                    val raw = (0..4000).map { k ->
                        val t = k / 4000.0
                        val a = t * turns * 2 * PI
                        Vec3(cos(a), t * 6.0, sin(a))
                    }
                    val (pts, scale) = placeAlong(raw, ledCount, length)
                    val radius = scale
                    val normals = pts.map { Vec3(it.x, 0.0, it.z).normalized() }
                    val height = 6.0 * scale
                    VirtualLayout3D(shape, pts, normals, spacingCm, { q ->
                        if (q.y < -5 || q.y > height + 5) 1.0 else sqrt(q.x * q.x + q.z * q.z) - radius + 1.0
                    }, radius)
                }
                Layout3DShape.WAVY_WALL -> {
                    // 4 serpentine rows on the wall z ≈ 0, facing +z, with a little waviness
                    val rows = 4
                    val corners = (0 until rows).flatMap { row ->
                        val y = 1.0 - row * 0.22
                        if (row % 2 == 0) listOf(Vec3(0.0, y, 0.0), Vec3(1.0, y, 0.0)) else listOf(Vec3(1.0, y, 0.0), Vec3(0.0, y, 0.0))
                    }
                    val (flat, _) = placeAlong(densify(corners), ledCount, length)
                    val pts = flat.map { Vec3(it.x, it.y + 40, 1.2 * sin(it.x / 9.0) + 0.8 * sin(it.y / 7.0)) }
                    VirtualLayout3D(shape, pts, pts.map { Vec3(0.0, 0.0, 1.0) }, spacingCm, null, 0.0)
                }
                Layout3DShape.SHELF_CORNER -> {
                    // inside corner: wall A at x = 0 (facing +x), wall B at z = 0 (facing +z)
                    val rows = 3
                    val corners = ArrayList<Vec3>()
                    for (row in 0 until rows) {
                        val y = 0.5 + row * 0.18
                        val path = listOf(Vec3(1.0, y, 0.0), Vec3(0.0, y, 0.0), Vec3(0.0, y, 1.0))
                        corners += if (row % 2 == 0) path else path.reversed()
                    }
                    val (pts, _) = placeAlong(densify(corners), ledCount, length)
                    val normals = pts.map { if (it.x < it.z) Vec3(1.0, 0.0, 0.0) else Vec3(0.0, 0.0, 1.0) }
                    VirtualLayout3D(shape, pts, normals, spacingCm, null, 0.0)
                }
                Layout3DShape.FREEFORM -> {
                    val raw = (0..4000).map { k ->
                        val t = k / 4000.0 * 2 * PI * 0.92
                        Vec3(sin(t) + 2 * sin(2 * t), cos(t) - 2 * cos(2 * t) + 4, -sin(3 * t) * 1.2)
                    }
                    val (pts, _) = placeAlong(raw, ledCount, length)
                    val c = pts.fold(Vec3.ZERO) { a, b -> a + b } / pts.size.toDouble()
                    VirtualLayout3D(shape, pts, pts.map { (it - c).normalized() }, spacingCm, null, 0.0)
                }
            }
        }

        private fun densify(corners: List<Vec3>, perSegment: Int = 500): List<Vec3> {
            val out = ArrayList<Vec3>()
            for (s in 0 until corners.size - 1) {
                for (k in 0 until perSegment) out += corners[s] + (corners[s + 1] - corners[s]) * (k.toDouble() / perSegment)
            }
            out += corners.last()
            return out
        }

        /**
         * Scales [curve] to about [length] and places [count] LEDs along it with exactly
         * [length] / (count - 1) between neighbours (straight-line distance, like a real strip);
         * returns them and the scale.
         */
        private fun placeAlong(curve: List<Vec3>, count: Int, length: Double): Pair<List<Vec3>, Double> {
            var total = 0.0
            for (i in 1 until curve.size) total += (curve[i] - curve[i - 1]).norm
            val spacing = length / (count - 1)
            var scale = length / total
            while (true) {
                val pts = chordWalk(curve.map { it * scale }, count, spacing)
                if (pts != null) return pts to scale
                scale *= 1.01
            }
        }

        private fun chordWalk(curve: List<Vec3>, count: Int, spacing: Double): List<Vec3>? {
            val out = ArrayList<Vec3>(count)
            out += curve[0]
            var seg = 0
            while (out.size < count) {
                val last = out.last()
                // first point on the curve (after seg) at distance >= spacing from the last LED
                while (seg < curve.size - 1 && (curve[seg + 1] - last).norm < spacing) seg++
                if (seg >= curve.size - 1) return null
                val a = curve[seg]
                val b = curve[seg + 1]
                // solve |a + (b - a) t - last| = spacing for t in [0, 1]
                val d = b - a
                val f = a - last
                val qa = d dot d
                val qb = 2 * (f dot d)
                val qc = (f dot f) - spacing * spacing
                val disc = (qb * qb - 4 * qa * qc).coerceAtLeast(0.0)
                val t = ((-qb + sqrt(disc)) / (2 * qa)).coerceIn(0.0, 1.0)
                out += a + d * t
            }
            return out
        }
    }
}
