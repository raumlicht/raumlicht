package de.soerface.raumlicht.effects

import de.soerface.raumlicht.calibration.sim.DemoScene3D
import de.soerface.raumlicht.calibration.sim.Layout3DShape
import de.soerface.raumlicht.calibration.sim.VirtualLayout3D
import de.soerface.raumlicht.map.MapGeometry3D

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

    /**
     * An example path over [n] LEDs: a point every [step] LEDs, four colours, slowing down to a
     * third in the middle.
     */
    fun examplePath(n: Int, step: Int = maxOf(6, n / 25)): PathSpec {
        val leds = (0 until n step step).toList().toIntArray()
        val colors = intArrayOf(0xFF8C10, 0xFF2060, 0x3060FF, 0x20FF80)
        return PathSpec(
            leds,
            FloatArray(leds.size),
            FloatArray(leds.size),
            IntArray(leds.size) { colors[it * colors.size / leds.size] },
            FloatArray(leds.size) { k -> if (kotlin.math.abs(k - leds.size / 2) <= 1) 0.15f else 0.6f },
            false,
        )
    }

    /** [kind]'s effect, with [examplePath] for the Path effect. */
    fun create(kind: EffectKind, n: Int): Effect = kind.create().also { if (it is PathEffect) it.spec = examplePath(n) }
}
