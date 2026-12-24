package de.soerface.raumlicht.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportTest {
    @Test
    fun wideContentInTallViewIsLetterboxedVertically() {
        // 200 x 100 content into a 400 x 800 view: scale 2, 200 px bars above and below
        val v = Viewport(MapRect(0f, 0f, 200f, 100f), 400f, 800f)
        assertEquals(2f, v.scale, 1e-5f)
        assertEquals(0f, v.toScreenX(0f), 1e-4f)
        assertEquals(400f, v.toScreenX(200f), 1e-4f)
        assertEquals(300f, v.toScreenY(0f), 1e-4f)
        assertEquals(500f, v.toScreenY(100f), 1e-4f)
        // and back
        assertEquals(50f, v.toMapX(100f), 1e-4f)
        assertEquals(25f, v.toMapY(350f), 1e-4f)
        // a touch in the bar maps outside the content
        assertTrue(v.toMapY(100f) < 0f)
        assertEquals(10f, v.toMapDistance(20f), 1e-5f)
    }

    @Test
    fun tallContentInWideViewIsLetterboxedHorizontally() {
        val v = Viewport(MapRect(100f, 50f, 150f, 150f), 300f, 100f)
        assertEquals(1f, v.scale, 1e-5f)
        assertEquals(125f, v.toScreenX(100f), 1e-4f)
        assertEquals(0f, v.toScreenY(50f), 1e-4f)
        assertEquals(150f, v.toMapX(175f), 1e-4f)
    }

    @Test
    fun roundTripWithZoomAndPan() {
        val v = Viewport(MapRect(-20f, 10f, 180f, 90f), 360f, 640f).zoomedBy(2.5f, 100f, 200f).pannedBy(-30f, 12f)
        for ((x, y) in listOf(0f to 20f, 150f to 80f, -20f to 10f)) {
            assertEquals(x, v.toMapX(v.toScreenX(x)), 1e-3f)
            assertEquals(y, v.toMapY(v.toScreenY(y)), 1e-3f)
        }
    }

    @Test
    fun zoomKeepsThePointUnderTheFingers() {
        val v = Viewport(MapRect(0f, 0f, 200f, 100f), 400f, 800f)
        val mx = v.toMapX(120f)
        val my = v.toMapY(380f)
        val z = v.zoomedBy(3f, 120f, 380f)
        assertEquals(3f, z.zoom, 1e-5f)
        assertEquals(120f, z.toScreenX(mx), 1e-3f)
        assertEquals(380f, z.toScreenY(my), 1e-3f)
        // zoom is limited
        assertEquals(1f, v.zoomedBy(0.2f, 0f, 0f).zoom, 1e-5f)
        assertEquals(8f, z.zoomedBy(100f, 0f, 0f).zoom, 1e-5f)
    }

    @Test
    fun newViewSizeRefits() {
        val v = Viewport(MapRect(0f, 0f, 200f, 100f), 400f, 800f).zoomedBy(2f, 0f, 0f)
        val w = v.withView(800f, 400f)
        assertTrue(w.isFitted)
        assertEquals(4f, w.scale, 1e-5f)
    }
}
