package de.soerface.raumlicht.ui.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.effects.OkLab
import de.soerface.raumlicht.effects.PathCurve
import de.soerface.raumlicht.effects.PathSpec
import de.soerface.raumlicht.rooms.LightPath
import de.soerface.raumlicht.rooms.LightPaths
import de.soerface.raumlicht.rooms.RoomAddressing
import de.soerface.raumlicht.ui.theme.Amber

/**
 * A point of the path overlay: its index in the path's points, its LED (room index), or
 * [PathSpec.FREE_2D] with its 2D position [u], [v], or [PathSpec.FREE_3D] with its room-frame
 * position [x], [y], [z] (metres); its colour.
 */
data class OverlayPoint(
    val stored: Int,
    val led: Int,
    val u: Float,
    val v: Float,
    val color: Int,
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
) {
    val free3D: Boolean get() = led == PathSpec.FREE_3D
}

/** The current path as the map draws it (and edits it, if [editing]). */
data class PathOverlay(
    val points: List<OverlayPoint>,
    val closed: Boolean,
    /** Selected point (index in the path's points), -1 for none. */
    val selected: Int,
    val editing: Boolean,
) {
    companion object {
        fun of(path: LightPath?, addressing: RoomAddressing, selected: Int, editing: Boolean, space: de.soerface.raumlicht.effects.EffectSpace? = null): PathOverlay {
            if (path == null) return PathOverlay(emptyList(), false, -1, editing)
            val r = LightPaths.resolve(path, addressing, space)
            val pts = r.stored.indices.map { k ->
                OverlayPoint(r.stored[k], r.spec.leds[k], r.spec.us[k], r.spec.vs[k], r.spec.colors[k], r.spec.xs[k], r.spec.ys[k], r.spec.zs[k])
            }
            return PathOverlay(pts, path.closed, selected, editing)
        }
    }
}

/**
 * The curve through [points] (positions in any 2D or 3D frame, [dims] per point) sampled for
 * drawing, with the keyframe colours mixed along it: positions and a colour per sample.
 */
internal fun overlayCurve(points: FloatArray, dims: Int, closed: Boolean, colors: IntArray): Pair<FloatArray, IntArray>? {
    val c = PathCurve.build(points, dims, closed, perSegment = 16) ?: return null
    val out = IntArray(c.samples) { i ->
        val k = (i / c.perSegment).coerceAtMost(c.segments - 1)
        val f = c.fractionIn(k, c.arc[i])
        OkLab.mix(colors[k % colors.size], colors[(k + 1) % colors.size], f)
    }
    return c.pos to out
}

/** Draws the path's curve ([screen]: a screen position per sample, null if not visible) in its colours. */
internal fun DrawScope.drawPathCurve(screen: List<Offset?>, colors: IntArray, editing: Boolean) {
    val w = (if (editing) 3.dp else 2.dp).toPx()
    val shadow = Color.Black.copy(alpha = 0.45f)
    for (i in 1 until screen.size) {
        val a = screen[i - 1] ?: continue
        val b = screen[i] ?: continue
        drawLine(shadow, a, b, w + 3.dp.toPx(), StrokeCap.Round)
    }
    for (i in 1 until screen.size) {
        val a = screen[i - 1] ?: continue
        val b = screen[i] ?: continue
        drawLine(ledColor(colors[i]).copy(alpha = if (editing) 0.95f else 0.6f), a, b, w, StrokeCap.Round)
    }
}

/** Draws the path's points: numbered circles in their colours, the selected one ringed in amber. */
internal fun DrawScope.drawPathPoints(overlay: PathOverlay, screen: List<Offset?>, drag: Pair<Int, Offset>?) {
    val r = (if (overlay.editing) 10.dp else 5.dp).toPx()
    val paint = android.graphics.Paint().apply {
        isAntiAlias = true
        textAlign = android.graphics.Paint.Align.CENTER
        textSize = 11.dp.toPx()
        isFakeBoldText = true
    }
    for ((k, p) in overlay.points.withIndex()) {
        val c = (if (drag?.first == p.stored) drag.second else screen.getOrNull(k)) ?: continue
        val selected = p.stored == overlay.selected
        drawCircle(Color.Black.copy(alpha = 0.55f), radius = r + 2.dp.toPx(), center = c)
        drawCircle(ledColor(p.color), radius = r, center = c)
        if (selected) drawCircle(Amber, radius = r + 4.dp.toPx(), center = c, style = Stroke(2.5.dp.toPx()))
        if (overlay.editing) {
            // dark digits on light colours, light on dark
            val lum = 0.3f * ((p.color shr 16) and 0xFF) + 0.59f * ((p.color shr 8) and 0xFF) + 0.11f * (p.color and 0xFF)
            paint.color = if (lum > 140) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            drawContext.canvas.nativeCanvas.drawText("${p.stored + 1}", c.x, c.y + paint.textSize * 0.36f, paint)
        }
    }
}

/** The point of [screen] nearest to ([x], [y]) within [maxPx]: its index in [PathOverlay.points], or -1. */
internal fun nearestPoint(screen: List<Offset?>, x: Float, y: Float, maxPx: Float): Int {
    var best = -1
    var bestD = maxPx
    for ((k, c) in screen.withIndex()) {
        if (c == null) continue
        val d = kotlin.math.hypot(c.x - x, c.y - y)
        if (d <= bestD) {
            bestD = d
            best = k
        }
    }
    return best
}
