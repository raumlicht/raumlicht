package de.soerface.raumlicht.calibration.sim

import de.soerface.raumlicht.mapping3d.LedIssue
import de.soerface.raumlicht.mapping3d.LedMap3D
import de.soerface.raumlicht.mapping3d.LedStatus
import de.soerface.raumlicht.mapping3d.MappedLed3D
import de.soerface.raumlicht.mapping3d.Quaternion
import de.soerface.raumlicht.mapping3d.Vec3
import de.soerface.raumlicht.mapping3d.ViewPose
import de.soerface.raumlicht.wled.sim.LayoutShape
import de.soerface.raumlicht.wled.sim.VirtualLayout
import kotlin.math.cos
import kotlin.random.Random

/** The demo rooms' 3D scenes: the layout the virtual walk looks at, and a ready-made 3D map of it. */
object DemoScene3D {
    /** Shapes of the strips of a demo room, by their place in the room. */
    val SHAPES = listOf(Layout3DShape.TREE, Layout3DShape.HELIX, Layout3DShape.SHELF_CORNER, Layout3DShape.FREEFORM)

    /**
     * The demo's room in cm (y up): a tree, or for several strips (they begin at [breaks]) a
     * tree, a helix, a shelf corner … side by side, 40 cm apart.
     */
    fun layout(ledCount: Int, breaks: List<Int>): VirtualLayout3D {
        val bounds = (listOf(0) + breaks.filter { it in 1 until ledCount } + ledCount).zipWithNext()
        if (bounds.size < 2) return VirtualLayout3D.create(Layout3DShape.TREE, ledCount)
        var x = 0.0
        val parts = bounds.mapIndexed { k, (a, b) ->
            val l = VirtualLayout3D.create(SHAPES[k % SHAPES.size], b - a)
            val minX = l.positions.minOf { it.x }
            val maxX = l.positions.maxOf { it.x }
            val part = l to Vec3(x - minX, 0.0, 0.0)
            x += maxX - minX + 40.0
            part
        }
        return VirtualLayout3D.combine(parts)
    }

    /** One strip of [layout] (LEDs [range]) seen from the front, as the 2D layout of a simulated device (x right, y down, cm). */
    fun frontLayout(layout: VirtualLayout3D, range: IntRange): VirtualLayout = VirtualLayout(
        LayoutShape.FREEFORM,
        range.map { VirtualLayout.Point(layout.positions[it].x.toFloat(), -layout.positions[it].y.toFloat()) },
        layout.spacingCm.toFloat(),
    )

    /**
     * A 3D map of [layout] as a walk in front of it would give it, without the walk: views every
     * 30° from -60° to +60° around the front (+z), the first straight in front, 2.2 m beyond the scene's radius, at 1.4 m.
     * LEDs seen from two views at least 10° apart are LOCATED (a few mm of noise), from one view
     * ONE_VIEW, from none UNSEEN (estimated: hollow in the views). Metres, origin at the centroid.
     */
    fun map(layout: VirtualLayout3D, seed: Int = 1): LedMap3D {
        val random = Random(seed)
        val c = layout.centroid
        val radiusCm = layout.positions.maxOf { (it - c).norm }
        val eyes = listOf(0.0, -30.0, 30.0, -60.0, 60.0).map { az ->
            val a = Math.toRadians(az)
            val d = radiusCm + 220.0
            Vec3(c.x + d * kotlin.math.sin(a), 140.0, c.z + d * cos(a))
        }
        val minCos = cos(Math.toRadians(VirtualLayout3D.MAX_EMISSION_DEGREES))
        val leds = layout.positions.indices.map { i ->
            val seen = eyes.indices.filter { layout.facing(i, eyes[it]) > minCos }
            val p = layout.positions[i]
            val angle = if (seen.size < 2) 0.0 else seen.maxOf { a ->
                seen.maxOf { b -> Math.toDegrees(Vec3.angle(eyes[a] - p, eyes[b] - p)) }
            }
            val status = when {
                seen.size >= 2 && angle >= 10.0 -> LedStatus.LOCATED
                seen.isNotEmpty() -> LedStatus.ONE_VIEW
                else -> LedStatus.UNSEEN
            }
            val noise = when (status) {
                LedStatus.LOCATED -> 0.3
                LedStatus.ONE_VIEW -> 1.5
                LedStatus.UNSEEN -> 0.0
            }
            fun n() = random.nextDouble(-1.0, 1.0) * noise
            MappedLed3D(
                index = i,
                x = (p.x - c.x + n()) / 100.0,
                y = (p.y - c.y + n()) / 100.0,
                z = (p.z - c.z + n()) / 100.0,
                status = status,
                views = seen.size,
                errorCm = noise + 0.2,
                estimated = status == LedStatus.UNSEEN,
                rayAngleDegrees = angle,
                reprojectionErrorPx = if (seen.isEmpty()) Double.NaN else 0.6,
                issue = when (status) {
                    LedStatus.LOCATED -> LedIssue.NONE
                    LedStatus.ONE_VIEW -> LedIssue.NEEDS_SECOND_VIEW
                    LedStatus.UNSEEN -> LedIssue.NOT_SEEN
                },
            )
        }
        val views = eyes.mapIndexed { k, eye ->
            val pose = CameraPose3D.lookAt(eye, c)
            ViewPose(
                id = k,
                position = (eye - c) / 100.0,
                rotation = Quaternion.fromMatrix(pose.rotation.transposed()),
                reprojectionErrorPx = 0.6,
                detections = leds.count { k in eyes.indices && layout.facing(it.index, eye) > minCos },
            )
        }
        return LedMap3D(
            ledCount = layout.size,
            leds = leds,
            views = views,
            spacingM = layout.spacingCm / 100.0,
            focalScale = 1.0,
            meanReprojectionErrorPx = 0.6,
            stripLengthRatio = 1.0,
            flatness = 0.2,
        )
    }
}
