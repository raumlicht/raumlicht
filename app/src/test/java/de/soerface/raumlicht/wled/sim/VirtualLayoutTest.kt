package de.soerface.raumlicht.wled.sim

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class VirtualLayoutTest {
    private fun dist(a: VirtualLayout.Point, b: VirtualLayout.Point) = hypot(a.x - b.x, a.y - b.y)

    @Test
    fun allShapesHave150EvenlySpacedSeparateLeds() {
        for (shape in LayoutShape.entries) {
            val layout = VirtualLayout.create(shape)
            val p = layout.positions
            assertEquals(shape.name, 150, p.size)
            for (i in 1 until p.size) {
                val d = dist(p[i - 1], p[i])
                // corners (zigzag) cut a little, otherwise 3.33 cm along the strip
                assertTrue("$shape LED $i spacing $d", d in 2.3f..3.5f)
            }
            for (i in p.indices) for (j in i + 2 until p.size) {
                assertTrue("$shape LEDs $i and $j overlap", dist(p[i], p[j]) > 2f)
            }
            assertTrue(p.all { it.x >= 0f && it.y >= 0f })
        }
    }

    @Test
    fun normalizedFitsUnitSquare() {
        val n = VirtualLayout.create(LayoutShape.S_CURVE).normalized()
        assertTrue(n.all { it.x in 0f..1f && it.y in 0f..1f })
        assertEquals(1f, n.maxOf { it.x } - n.minOf { it.x }, 1e-4f)
    }
}
