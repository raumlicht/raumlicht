package de.soerface.ledstrip.map

import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The 3D view's camera: orbits around the centre of a [MapGeometry3D] at [yaw] (radians; the
 * eye looks from the world direction (sin yaw, 0, cos yaw), so yaw = [MapGeometry3D.frontYaw] is
 * the front view) and [pitch] (radians, positive = from above), with a perspective projection
 * into a view of [viewWidth] x [viewHeight] pixels, zoomed by [zoom]. Plain Kotlin: the Compose
 * view, the touch picking and the JVM test renderer all use this.
 */
data class OrbitCamera(
    val yaw: Double,
    val pitch: Double = DEFAULT_PITCH,
    val zoom: Float = 1f,
    val viewWidth: Float,
    val viewHeight: Float,
    val centerX: Float,
    val centerY: Float,
    val centerZ: Float,
    /** Radius of the scene (metres): the eye sits [DISTANCE] radii from the centre. */
    val radius: Float,
) {
    private val cy = cos(yaw).toFloat()
    private val sy = sin(yaw).toFloat()
    private val cp = cos(pitch).toFloat()
    private val sp = sin(pitch).toFloat()

    /** Eye distance from the centre, metres. */
    val distance: Float = radius * DISTANCE

    /** Focal length in pixels per (metre / metre of distance): at the centre the scene radius spans [FILL] of the smaller view side. */
    val focal: Float = FILL * min(viewWidth, viewHeight) * zoom * DISTANCE

    // results of the last project()
    var sx = 0f
        private set
    var sy2 = 0f
        private set
    /** Depth towards the viewer, metres (positive = in front of the centre). */
    var depth = 0f
        private set

    /** Projects a world point; false if it is behind (or too close to) the eye. Results in [sx], [sy2], [depth]. */
    fun project(x: Float, y: Float, z: Float): Boolean {
        val px = x - centerX
        val py = y - centerY
        val pz = z - centerZ
        // the eye looks from (sin yaw, 0, cos yaw): turn that onto +z
        val x1 = cy * px - sy * pz
        val z1 = sy * px + cy * pz
        val y2 = cp * py - sp * z1
        val z2 = sp * py + cp * z1
        val d = distance - z2
        depth = z2
        if (d <= distance * 0.05f) return false
        val s = focal / d
        sx = viewWidth / 2f + x1 * s
        sy2 = viewHeight / 2f - y2 * s
        return true
    }

    /** Screen pixels per metre at [depth]. */
    fun scaleAt(depth: Float): Float = focal / (distance - depth).coerceAtLeast(distance * 0.05f)

    /** Orbited by a finger move of (dx, dy) pixels. */
    fun orbitedBy(dx: Float, dy: Float): OrbitCamera =
        copy(yaw = yaw - dx * ORBIT_PER_PX, pitch = (pitch + dy * ORBIT_PER_PX).coerceIn(-MAX_PITCH, MAX_PITCH))

    fun zoomedBy(factor: Float): OrbitCamera = copy(zoom = (zoom * factor).coerceIn(MIN_ZOOM, MAX_ZOOM))

    fun withView(width: Float, height: Float): OrbitCamera = copy(viewWidth = width, viewHeight = height)

    companion object {
        const val DISTANCE = 3.5f
        /** The scene radius fills this fraction of the smaller view side at zoom 1. */
        const val FILL = 0.42f
        const val DEFAULT_PITCH = 0.25
        const val MAX_PITCH = 1.45
        const val ORBIT_PER_PX = 0.008
        const val MIN_ZOOM = 0.4f
        const val MAX_ZOOM = 8f

        /** The front view of [g] (yaw = its front, a little from above). */
        fun front(g: MapGeometry3D, width: Float, height: Float): OrbitCamera =
            OrbitCamera(g.frontYaw, DEFAULT_PITCH, 1f, width, height, g.centerX, g.centerY, g.centerZ, g.radius)
    }
}

/**
 * All LEDs of a [MapGeometry3D] projected with an [OrbitCamera], plus the drawing order (far to
 * near) and touch picking. Reuses its arrays: [update] allocates nothing once sized.
 */
class Projection3D(size: Int) {
    val sx = FloatArray(size)
    val sy = FloatArray(size)
    val depth = FloatArray(size)
    val visible = BooleanArray(size)
    /** LED indices sorted far to near (for drawing back to front). */
    val order = IntArray(size) { it }
    var camera: OrbitCamera? = null
        private set

    fun update(g: MapGeometry3D, cam: OrbitCamera) {
        camera = cam
        for (i in 0 until g.size) {
            visible[i] = cam.project(g.xs[i], g.ys[i], g.zs[i])
            sx[i] = cam.sx
            sy[i] = cam.sy2
            depth[i] = cam.depth
        }
        // insertion sort: the order changes little between frames, so this is almost linear
        for (k in 1 until order.size) {
            val v = order[k]
            val d = depth[v]
            var j = k - 1
            while (j >= 0 && depth[order[j]] > d) {
                order[j + 1] = order[j]
                j--
            }
            order[j + 1] = v
        }
    }

    /**
     * The LED nearest to the finger at ([x], [y]) on screen, within [maxPx]; among LEDs at about
     * the same screen distance (within [tiePx] of the nearest) the one nearest to the camera
     * wins, so the front strip is hit rather than one right behind it. Null if none is near.
     */
    fun pick(x: Float, y: Float, maxPx: Float, tiePx: Float = 0f): Int? {
        var best = -1
        var bestD = Float.MAX_VALUE
        for (i in sx.indices) {
            if (!visible[i]) continue
            val dx = sx[i] - x
            val dy = sy[i] - y
            val d = kotlin.math.sqrt(dx * dx + dy * dy)
            if (d < bestD) {
                bestD = d
                best = i
            }
        }
        if (best < 0 || bestD > maxPx) return null
        var pick = best
        for (i in sx.indices) {
            if (!visible[i]) continue
            val dx = sx[i] - x
            val dy = sy[i] - y
            val d = kotlin.math.sqrt(dx * dx + dy * dy)
            if (d <= bestD + tiePx && depth[i] > depth[pick]) pick = i
        }
        return pick
    }

    /**
     * The LEDs picked along a finger's move from ([x0], [y0]) to ([x1], [y1]): [pick] every
     * [stepPx] so a fast stroke leaves no gaps. Distinct, in the order they were hit.
     */
    fun pickAlong(x0: Float, y0: Float, x1: Float, y1: Float, maxPx: Float, tiePx: Float, stepPx: Float): IntArray {
        val len = kotlin.math.hypot(x1 - x0, y1 - y0)
        val steps = (len / stepPx.coerceAtLeast(1f)).toInt().coerceIn(0, 200)
        val out = LinkedHashSet<Int>()
        for (k in 0..steps) {
            val f = if (steps == 0) 1f else k.toFloat() / steps
            pick(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, maxPx, tiePx)?.let { out += it }
        }
        return out.toIntArray()
    }

    /** All visible LEDs within [radiusPx] of ([x], [y]) on screen, whatever their depth (the "screen" brush). */
    fun withinScreen(x: Float, y: Float, radiusPx: Float): IntArray {
        val r2 = radiusPx * radiusPx
        val out = ArrayList<Int>()
        for (i in sx.indices) {
            if (!visible[i]) continue
            val dx = sx[i] - x
            val dy = sy[i] - y
            if (dx * dx + dy * dy <= r2) out += i
        }
        return out.toIntArray()
    }

    /**
     * Depth cue of an LED for drawing: 0 at the far side of the scene, 1 at the near side
     * (LEDs nearer the viewer are drawn bigger and brighter).
     */
    fun nearness(i: Int, radius: Float): Float = ((depth[i] / radius + 1f) / 2f).coerceIn(0f, 1f)

    companion object {
        /** LED dot radius (px) for [base] at nearness [near] (0 far .. 1 near). */
        fun dotRadius(base: Float, near: Float): Float = base * (0.65f + 0.7f * near)

        /** Brightness factor 0..1 for nearness [near]: far LEDs are dimmed. */
        fun dotAlpha(near: Float): Float = 0.45f + 0.55f * near
    }
}
