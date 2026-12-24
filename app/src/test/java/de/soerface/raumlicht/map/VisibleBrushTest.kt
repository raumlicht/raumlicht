package de.soerface.raumlicht.map

import de.soerface.raumlicht.calibration.sim.Layout3DShape
import de.soerface.raumlicht.calibration.sim.VirtualLayout3D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/** The "visible" 3D brush: only the LEDs at the front of what is under the finger. */
class VisibleBrushTest {
    private fun shape(shape: Layout3DShape, n: Int = 150): MapGeometry3D {
        val l = VirtualLayout3D.create(shape, n)
        return MapGeometry3D(
            FloatArray(l.size) { (l.positions[it].x / 100).toFloat() },
            FloatArray(l.size) { (l.positions[it].y / 100).toFloat() },
            FloatArray(l.size) { (l.positions[it].z / 100).toFloat() },
            spacingM = (l.spacingCm / 100).toFloat(),
        )
    }

    private fun camera(g: MapGeometry3D, turn: Double = 0.0) =
        OrbitCamera(g.frontYaw + turn, 0.1, 1f, 1000f, 1000f, g.centerX, g.centerY, g.centerZ, g.radius)

    private val radiusM = StrokeSize.radiusM(StrokeSize.DEFAULT_BRUSH, 1f / 30f)

    /**
     * The finger on the front-most LED around the middle height (in front of the tree's core),
     * a disc of [discM]; returns the hit, the projection and the LEDs under the disc at any depth.
     */
    private fun brushOnFront(g: MapGeometry3D, cam: OrbitCamera, discM: Float): Triple<IntArray, Projection3D, Set<Int>> {
        val p = Projection3D(g.size)
        p.update(g, cam)
        val f = (0 until g.size).filter { kotlin.math.abs(g.ys[it] - g.centerY) < 0.1f }.maxBy { p.depth[it] }
        val r = discM * cam.scaleAt(0f)
        val hit = p.visibleWithin(p.sx[f], p.sy[f], r, StrokeSize.depthTolM(radiusM, g.spacingM))
        return Triple(hit, p, p.withinScreen(p.sx[f], p.sy[f], r).toSet())
    }

    @Test
    fun twoStripsOneBehindTheOther() {
        // front strip at z = 0, back strip 25 cm behind, both horizontal at the same height
        val n = 40
        val s = 1f / 30f
        val g = MapGeometry3D(
            FloatArray(2 * n) { (it % n) * s - 0.65f },
            FloatArray(2 * n) { 1f },
            FloatArray(2 * n) { if (it < n) 0f else -0.25f },
        )
        val cam = OrbitCamera(0.0, 0.0, 1f, 1000f, 1000f, 0f, 1f, -0.125f, g.radius)
        val p = Projection3D(g.size)
        p.update(g, cam)
        val r = 0.1f * cam.scaleAt(0f)
        val hit = p.visibleWithin(500f, 500f, r, StrokeSize.depthTolM(radiusM, s)).toSet()
        val under = p.withinScreen(500f, 500f, r).toSet()
        assertTrue("the disc covers both strips", under.any { it < n } && under.any { it >= n })
        assertTrue(hit.isNotEmpty())
        assertTrue("only the front strip: $hit", hit.all { it < n })
        // the whole front strip under the disc is painted
        assertEquals(under.filter { it < n }.toSet(), hit)
        // a strip 3 cm behind is within the tolerance: painted too (it is not hidden)
        val close = MapGeometry3D(g.xs, g.ys, FloatArray(2 * n) { if (it < n) 0f else -0.03f })
        p.update(close, cam)
        assertTrue(p.visibleWithin(500f, 500f, r, StrokeSize.depthTolM(radiusM, s)).any { it >= n })
    }

    @Test
    fun treeFrontNotBack() {
        val g = shape(Layout3DShape.TREE)
        val (hit, p, under) = brushOnFront(g, camera(g), 0.15f)
        assertTrue(hit.isNotEmpty())
        assertTrue("the tree's back side is under the disc too", under.any { p.depth[it] < -0.1f })
        assertTrue("nothing of the back side: ${hit.map { p.depth[it] }}", hit.none { p.depth[it] < 0f })
        assertTrue(hit.size < under.size)
    }

    @Test
    fun helixFrontNotBack() {
        val g = shape(Layout3DShape.HELIX, 100)
        val (hit, p, under) = brushOnFront(g, camera(g), 0.08f)
        assertTrue(hit.isNotEmpty())
        assertTrue(under.any { p.depth[it] < -0.05f })
        assertTrue(hit.none { p.depth[it] < 0f })
    }

    @Test
    fun turnedHalfwayRoundPaintsTheOtherSide() {
        val g = shape(Layout3DShape.TREE)
        val (front, _, _) = brushOnFront(g, camera(g), 0.15f)
        val (back, _, _) = brushOnFront(g, camera(g, PI), 0.15f)
        assertTrue(back.isNotEmpty())
        // the front view paints LEDs on the +z side of the tree, the view from behind those on the -z side
        assertTrue(front.all { g.zs[it] > g.centerZ })
        assertTrue(back.all { g.zs[it] < g.centerZ })
        // and the same screen spot that hit the front from the front hits nothing of it from behind
        val p = Projection3D(g.size)
        val cam = camera(g, PI)
        p.update(g, cam)
        val f = front.first()
        val r = 0.15f * cam.scaleAt(0f)
        val mirrored = p.visibleWithin(p.sx[f], p.sy[f], r, StrokeSize.depthTolM(radiusM, g.spacingM))
        assertTrue(mirrored.none { it in front })
    }

    @Test
    fun stripCurvingAwayAtTheFrontIsPainted() {
        // an arc in front, bending away from the viewer: 30 cm radius, the disc covers ±10 cm of it
        val n = 60
        val g = MapGeometry3D(
            FloatArray(n) { (0.3 * kotlin.math.sin((it - n / 2) * 0.02)).toFloat() },
            FloatArray(n) { 1f },
            FloatArray(n) { (0.3 * kotlin.math.cos((it - n / 2) * 0.02)).toFloat() },
        )
        val cam = OrbitCamera(0.0, 0.0, 1f, 1000f, 1000f, 0f, 1f, 0f, 0.5f)
        val p = Projection3D(g.size)
        p.update(g, cam)
        val r = 0.1f * cam.scaleAt(0f)
        val under = p.withinScreen(p.sx[n / 2], p.sy[n / 2], r)
        val hit = p.visibleWithin(p.sx[n / 2], p.sy[n / 2], r, StrokeSize.depthTolM(radiusM, 1f / 30f))
        assertTrue(under.size > 5)
        assertEquals(under.toList(), hit.toList())
    }

    @Test
    fun alongAStrokeEachSampleHasItsOwnFront() {
        val g = shape(Layout3DShape.TREE)
        val cam = camera(g)
        val p = Projection3D(g.size)
        p.update(g, cam)
        val f = (0 until g.size).filter { kotlin.math.abs(g.ys[it] - g.centerY) < 0.1f }.maxBy { p.depth[it] }
        val r = 0.05f * cam.scaleAt(0f)
        // along the front strip, from 4 LEDs before to 4 after the front-most one
        val stroke = p.visibleAlong(p.sx[f - 4], p.sy[f - 4], p.sx[f + 4], p.sy[f + 4], r, StrokeSize.depthTolM(radiusM, g.spacingM), 6f)
        assertTrue(stroke.size >= 9)
        assertTrue(stroke.none { p.depth[it] < 0f })
        assertEquals(stroke.size, stroke.toSet().size)
    }
}
