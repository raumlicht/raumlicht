package de.soerface.raumlicht.ui.test

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.sim.VirtualLayout

private fun ledColor(rgb: Int) = Color(0xFF000000.toInt() or rgb)

/** All LEDs in strip order, as one row of colored cells. */
@Composable
fun StripPreview(frame: LedFrame?, modifier: Modifier = Modifier) {
    Canvas(
        modifier
            .fillMaxWidth()
            .height(28.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(Color(0xFF111111)),
    ) {
        val f = frame ?: return@Canvas
        if (f.size == 0) return@Canvas
        val w = size.width / f.size
        for (i in 0 until f.size) {
            drawRect(ledColor(f[i]), topLeft = Offset(i * w, 0f), size = Size(w + 0.5f, size.height))
        }
    }
}

/** The simulated strip in its physical shape, with the current LED colors. */
@Composable
fun LayoutPreview(layout: VirtualLayout, frame: LedFrame?) {
    val points = layout.normalized()
    Canvas(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF111111)),
    ) {
        val pad = 16.dp.toPx()
        val extent = size.minDimension - 2 * pad
        val radius = (extent / 80f).coerceAtLeast(2f)
        points.forEachIndexed { i, p ->
            val c = Offset(pad + p.x * extent, pad + p.y * extent)
            val rgb = frame?.takeIf { i < it.size }?.get(i) ?: 0
            drawCircle(Color(0xFF333333), radius = radius * 1.4f, center = c)
            if (rgb != 0) drawCircle(ledColor(rgb), radius = radius, center = c)
        }
    }
}
