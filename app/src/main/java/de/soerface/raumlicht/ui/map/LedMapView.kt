package de.soerface.raumlicht.ui.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.calibration.LedMap
import de.soerface.raumlicht.wled.LedFrame
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The calibrated strip: every LED at its mapped position, filled with its live color. LEDs that
 * were estimated rather than seen are drawn as rings. The view is cropped to the LEDs' extent.
 */
@Composable
fun LedMapView(map: LedMap, frame: LedFrame?, modifier: Modifier = Modifier) {
    // extent of the LEDs in image pixels (so the aspect ratio is right), with a margin
    val bounds = remember(map) { MapBounds.of(map) }
    Canvas(
        modifier
            .fillMaxWidth()
            .aspectRatio(bounds.aspect.coerceIn(0.5f, 2.5f))
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF111114)),
    ) {
        val scale = min(size.width / bounds.width, size.height / bounds.height)
        val ox = (size.width - bounds.width * scale) / 2f
        val oy = (size.height - bounds.height * scale) / 2f
        fun pos(i: Int): Offset {
            val led = map.leds[i]
            return Offset(ox + (led.x * map.imageWidth - bounds.minX) * scale, oy + (led.y * map.imageHeight - bounds.minY) * scale)
        }
        val r = (bounds.spacing * scale * 0.4f).coerceIn(2f, 18f)
        val stroke = Stroke(width = 1.5.dp.toPx())
        for (i in map.leds.indices) {
            val c = pos(i)
            val rgb = frame?.takeIf { i < it.size }?.get(i) ?: 0
            val lit = rgb != 0
            val color = Color(0xFF000000.toInt() or rgb)
            if (map.leds[i].estimated) {
                drawCircle(if (lit) color else Color(0xFF55524D), radius = r, center = c, style = stroke)
            } else {
                drawCircle(Color(0xFF2A2A2F), radius = r * 1.2f, center = c)
                if (lit) drawCircle(color, radius = r, center = c)
            }
        }
    }
}

private class MapBounds(val minX: Float, val minY: Float, val width: Float, val height: Float, val spacing: Float) {
    val aspect: Float get() = width / height

    companion object {
        fun of(map: LedMap): MapBounds {
            val xs = map.leds.map { it.x * map.imageWidth }
            val ys = map.leds.map { it.y * map.imageHeight }
            val d = (0 until map.leds.size - 1).map { hypot(xs[it + 1] - xs[it], ys[it + 1] - ys[it]) }.sorted()
            val spacing = d.getOrNull(d.size / 2)?.takeIf { it > 0f } ?: 5f
            val margin = spacing * 1.5f
            val minX = (xs.minOrNull() ?: 0f) - margin
            val minY = (ys.minOrNull() ?: 0f) - margin
            val w = max((xs.maxOrNull() ?: 1f) + margin - minX, 1f)
            val h = max((ys.maxOrNull() ?: 1f) + margin - minY, 1f)
            return MapBounds(minX, minY, w, h, spacing)
        }
    }
}
