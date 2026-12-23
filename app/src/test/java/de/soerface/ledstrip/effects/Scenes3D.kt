package de.soerface.ledstrip.effects

import de.soerface.ledstrip.calibration.sim.DemoScene3D
import de.soerface.ledstrip.calibration.sim.Layout3DShape
import de.soerface.ledstrip.calibration.sim.VirtualLayout3D
import de.soerface.ledstrip.map.MapGeometry3D

/** 3D test scenes: the simulation's layouts as [MapGeometry3D] (metres) and their effect spaces. */
object Scenes3D {
    fun geometry(layout: VirtualLayout3D, frontYaw: Double = 0.0): MapGeometry3D = MapGeometry3D(
        FloatArray(layout.size) { (layout.positions[it].x / 100).toFloat() },
        FloatArray(layout.size) { (layout.positions[it].y / 100).toFloat() },
        FloatArray(layout.size) { (layout.positions[it].z / 100).toFloat() },
        spacingM = (layout.spacingCm / 100).toFloat(),
        frontYaw = frontYaw,
    )

    fun shape(shape: Layout3DShape, leds: Int = 150) = geometry(VirtualLayout3D.create(shape, leds))

    /** The 3D demo room: a tree (150), a helix (100) and a shelf corner (100) side by side. */
    fun roomLayout(): VirtualLayout3D = DemoScene3D.layout(350, listOf(150, 250))

    /** The demo room as its ready-made 3D map gives it (metres, statuses: guessed LEDs hollow). */
    fun room() = MapGeometry3D.of(DemoScene3D.map(roomLayout()))

    /** A single shape as a ready-made 3D map. */
    fun mapped(shape: Layout3DShape, leds: Int = 150) = MapGeometry3D.of(DemoScene3D.map(VirtualLayout3D.create(shape, leds)))

    fun space(g: MapGeometry3D): EffectSpace = EffectSpace.of(g.frontProjection(), g)

    /** The scenes the images and the benchmark use. */
    fun all(): List<Pair<String, MapGeometry3D>> = listOf(
        "tree" to mapped(Layout3DShape.TREE),
        "helix" to mapped(Layout3DShape.HELIX),
        "shelf corner" to mapped(Layout3DShape.SHELF_CORNER),
        "room (3 strips)" to room(),
    )

    /** LEDs on a line from (x0, y0, z0) to (x1, y1, z1), metres. */
    fun line(n: Int, x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float): MapGeometry3D {
        fun at(a: Float, b: Float, i: Int) = a + (b - a) * i / (n - 1)
        return MapGeometry3D(FloatArray(n) { at(x0, x1, it) }, FloatArray(n) { at(y0, y1, it) }, FloatArray(n) { at(z0, z1, it) })
    }
}
