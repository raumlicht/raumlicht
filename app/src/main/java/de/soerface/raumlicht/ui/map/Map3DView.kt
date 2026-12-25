package de.soerface.raumlicht.ui.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.effects.Direction3D
import de.soerface.raumlicht.effects.EffectSpace
import de.soerface.raumlicht.map.MapGeometry3D
import de.soerface.raumlicht.map.LightTrail
import de.soerface.raumlicht.map.MapPainter
import de.soerface.raumlicht.map.OrbitCamera
import de.soerface.raumlicht.map.PaintTool
import de.soerface.raumlicht.map.Projection3D
import de.soerface.raumlicht.map.StrokeSize
import de.soerface.raumlicht.map.StrokeStart
import de.soerface.raumlicht.ui.BrushMode3D
import de.soerface.raumlicht.ui.EffectsUiState
import de.soerface.raumlicht.ui.theme.Amber
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Touch input of the 3D view, as LED indices (picked under the finger). */
interface Map3DInput {
    /** "Through" brush: a sphere around each of [centers]. */
    fun brush(centers: IntArray)
    /** Paint exactly [indices] (the "visible" brush). */
    fun paintLeds(indices: IntArray)
    fun tapLed(i: Int)
    /** Light: LEDs [indices] glow with [intensities]. */
    fun light(indices: IntArray, intensities: FloatArray)
    fun lightEnd()
    /** Effects mode: an LED was tapped. */
    fun effectTapLed(i: Int)
    /** Effects mode: a swipe set a direction in space ([x], [y], [z]: unit vector, room frame). */
    fun effectDirection(x: Float, y: Float, z: Float)
    /** Edit path: a tap on LED [led] adds a point there. */
    fun pathAddLed(led: Int) {}
    /** Edit path: point [index] dropped on LED [led]. */
    fun pathMoveToLed(index: Int, led: Int) {}
    fun pathSelect(index: Int) {}
    fun pathDelete(index: Int) {}
    /** Edit path: a free point in space at ([x], [y], [z]), metres in the room frame. */
    fun pathAddFree(x: Float, y: Float, z: Float) {}
    /** Edit path: point [index] dropped in space at ([x], [y], [z]), room frame. */
    fun pathMoveFree(index: Int, x: Float, y: Float, z: Float) {}
    /** The view's camera changed (for moving a free point nearer or farther). */
    fun viewCamera(cam: OrbitCamera?) {}
}

/**
 * The 3D map for painting and effects: the LEDs depth-sorted, nearer ones bigger and brighter,
 * guessed (unseen) ones hollow, with a floor ring and the room's front marked on it.
 *
 * Touch: two fingers turn (drag) and zoom (pinch), double tap goes back to the front view. One
 * finger paints with the tool, or turns the view with [orbit] and in effects mode, where a tap on
 * an LED moves the effect's origin there.
 */
@Composable
fun InteractiveMap3D(
    geometry: MapGeometry3D,
    space: EffectSpace?,
    colors: IntArray?,
    tool: PaintTool,
    orbit: Boolean,
    brushMode: BrushMode3D,
    /** Brush / Light radius, metres. */
    radiusM: Float,
    /** Stroke size of the tool, in LED spacings (for the fingertip minimum of the brush disc). */
    strokeSize: Float,
    /** Show the brush sphere in the middle (while its size is adjusted). */
    sizePreview: Boolean,
    brightness: Float,
    input: Map3DInput,
    effects: EffectsUiState? = null,
    onSetFront: (Double) -> Unit,
    /** The Path effect's path, drawn (and edited) on the view. */
    pathOverlay: PathOverlay? = null,
    modifier: Modifier = Modifier,
) {
    val currentPath by rememberUpdatedState(pathOverlay)
    /** A path point being dragged: its index and where the finger is. */
    var drag by remember { mutableStateOf<Pair<Int, Offset>?>(null) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    var camera by remember { mutableStateOf<OrbitCamera?>(null) }
    // a new geometry (front set, map saved) keeps the view's angle and zoom
    LaunchedEffect(geometry, viewSize) {
        if (viewSize == IntSize.Zero) return@LaunchedEffect
        val w = viewSize.width.toFloat()
        val h = viewSize.height.toFloat()
        camera = camera?.copy(viewWidth = w, viewHeight = h, centerX = geometry.centerX, centerY = geometry.centerY, centerZ = geometry.centerZ, radius = geometry.radius)
            ?: OrbitCamera.front(geometry, w, h)
    }
    val projection = remember(geometry.size) { Projection3D(geometry.size) }
    LaunchedEffect(camera) { input.viewCamera(camera) }
    /** The LED the "through" brush is on, for the sphere preview. */
    var touchedLed by remember { mutableStateOf<Int?>(null) }
    var finger by remember { mutableStateOf<Offset?>(null) }
    val currentTool by rememberUpdatedState(tool)
    val currentOrbit by rememberUpdatedState(orbit)
    val currentMode by rememberUpdatedState(brushMode)
    val currentInput by rememberUpdatedState(input)
    val currentEffects by rememberUpdatedState(effects)
    val currentGeometry by rememberUpdatedState(geometry)
    val currentSize by rememberUpdatedState(strokeSize)
    val currentRadius by rememberUpdatedState(radiusM)
    var lastTap by remember { mutableStateOf(0L to Offset.Zero) }

    Box(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF0A0A0C))
            .onSizeChanged { viewSize = it }
            .pointerInput(projection) {
                val hitPx = 28.dp.toPx()
                val tiePx = 6.dp.toPx()
                val stepPx = 6.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val fx = currentEffects
                    val t = currentTool
                    val pe = currentPath?.takeIf { it.editing && fx != null }
                    if (pe != null) {
                        // edit path: tap an LED adds a point, drag a point onto another LED moves it,
                        // long press deletes it; dragging elsewhere turns the view, two fingers too
                        val pts = projection.camera?.let { pathScreen3D(pe, projection, currentGeometry, it) } ?: emptyList()
                        val grab = nearestPoint(pts, down.position.x, down.position.y, 24.dp.toPx())
                        var moved = false
                        var transform = false
                        var last = down.position
                        var lastTime = down.uptimeMillis
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.count { it.pressed }
                            if (pressed == 0) {
                                lastTime = event.changes.first().uptimeMillis
                                break
                            }
                            if (pressed >= 2 || transform) {
                                transform = true
                                drag = null
                                if (pressed >= 2) camera = camera?.orbitedBy(event.calculatePan().x, event.calculatePan().y)?.zoomedBy(event.calculateZoom())
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                                continue
                            }
                            val ch = event.changes.first { it.pressed }
                            if ((ch.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                            if (grab >= 0) {
                                if (moved) drag = pe.points[grab].stored to ch.position
                            } else if (moved) {
                                camera = camera?.orbitedBy(ch.position.x - last.x, ch.position.y - last.y)
                            }
                            last = ch.position
                            ch.consume()
                        }
                        drag = null
                        if (transform) return@awaitEachGesture
                        val cam = projection.camera ?: return@awaitEachGesture
                        val g = currentGeometry
                        val snapPx = 14.dp.toPx()
                        val w = FloatArray(3)
                        /** The room-frame point under ([x], [y]) on screen at the depth of world point [ref]. */
                        fun inSpace(x: Float, y: Float, ref: FloatArray): FloatArray {
                            cam.project(ref[0], ref[1], ref[2])
                            cam.unproject(x, y, cam.depth, w)
                            g.toRoomDir(w)
                            return w
                        }
                        if (grab >= 0) {
                            val index = pe.points[grab].stored
                            when {
                                // onto an LED: snapped there; elsewhere: free in space at the point's depth
                                moved -> projection.pick(last.x, last.y, snapPx, tiePx)?.let { currentInput.pathMoveToLed(index, it) }
                                    ?: pathWorld(pe.points[grab], g)?.let { ref -> inSpace(last.x, last.y, ref).let { currentInput.pathMoveFree(index, it[0], it[1], it[2]) } }
                                lastTime - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis -> currentInput.pathDelete(index)
                                else -> currentInput.pathSelect(index)
                            }
                        } else if (!moved) {
                            val led = projection.pick(down.position.x, down.position.y, 20.dp.toPx(), tiePx)
                            if (led != null) currentInput.pathAddLed(led)
                            else {
                                // empty space: a free point on the plane parallel to the screen through the
                                // selected point, else the LED nearest on screen, else the room's centre
                                val ref = pe.points.firstOrNull { it.stored == pe.selected }?.let { pathWorld(it, g) }
                                    ?: projection.pick(down.position.x, down.position.y, Float.MAX_VALUE, 0f)?.let { floatArrayOf(g.xs[it], g.ys[it], g.zs[it]) }
                                    ?: floatArrayOf(g.centerX, g.centerY, g.centerZ)
                                inSpace(down.position.x, down.position.y, ref).let { currentInput.pathAddFree(it[0], it[1], it[2]) }
                            }
                        }
                        return@awaitEachGesture
                    }
                    // Sweep / Rainbow: one finger sets the direction in space, two turn
                    val swipeDirection = fx != null && fx.kind.usesDirection
                    val turnOnly = currentOrbit || fx != null
                    var transform = false
                    var moved = false
                    var last = down.position
                    fun stroke(a: Offset, b: Offset) {
                        if (turnOnly) return
                        val cam = projection.camera ?: return
                        val g = currentGeometry
                        val r = discRadiusPx(t, currentRadius, currentSize, cam, density)
                        val tol = StrokeSize.depthTolM(currentRadius, g.spacingM)
                        when (t) {
                            PaintTool.BRUSH -> if (currentMode == BrushMode3D.THROUGH) {
                                val picks = projection.pickAlong(a.x, a.y, b.x, b.y, hitPx, tiePx, stepPx)
                                if (picks.isNotEmpty()) {
                                    currentInput.brush(picks)
                                    touchedLed = picks.last()
                                }
                            } else {
                                val hit = projection.visibleAlong(a.x, a.y, b.x, b.y, r, tol, stepPx)
                                if (hit.isNotEmpty()) currentInput.paintLeds(hit)
                            }
                            PaintTool.LIGHT -> {
                                val hit = projection.visibleAlong(a.x, a.y, b.x, b.y, r, tol, stepPx)
                                val k = FloatArray(hit.size) { LightTrail.falloff(projection.screenDistance(hit[it], a.x, a.y, b.x, b.y), r) }
                                currentInput.light(hit, k)
                            }
                            PaintTool.TAP -> {}
                        }
                    }
                    // the first finger of a pinch must not paint: wait until it is known to be alone
                    val (start, decided) = awaitStrokeStart(down, viewConfiguration.touchSlop)
                    var pending = decided
                    if (start != StrokeStart.Decision.PINCH) {
                        finger = down.position.takeIf { !turnOnly }
                        stroke(last, last)
                    }
                    while (true) {
                        val event = pending ?: awaitPointerEvent()
                        pending = null
                        val pressed = event.changes.count { it.pressed }
                        if (pressed == 0) break
                        if (pressed >= 2 || transform) {
                            if (!transform) {
                                transform = true
                                finger = null
                                touchedLed = null
                                if (t == PaintTool.LIGHT) currentInput.lightEnd()
                            }
                            if (pressed >= 2) {
                                val pan = event.calculatePan()
                                camera = camera?.orbitedBy(pan.x, pan.y)?.zoomedBy(event.calculateZoom())
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                            continue
                        }
                        val change = event.changes.first { it.pressed }
                        val pos = change.position
                        if ((pos - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                        if (swipeDirection) {
                            val d = pos - down.position
                            if (moved && d.getDistance() > 16.dp.toPx()) projection.camera?.let { cam ->
                                val v = FloatArray(3)
                                cam.screenToWorldDir(d.x, d.y, v)
                                currentGeometry.toRoomDir(v)
                                currentInput.effectDirection(v[0], v[1], v[2])
                            }
                        } else if (turnOnly) {
                            if (moved) camera = camera?.orbitedBy(pos.x - last.x, pos.y - last.y)
                        } else if (pos != last) {
                            stroke(last, pos)
                            finger = pos
                        }
                        last = pos
                        change.consume()
                    }
                    finger = null
                    touchedLed = null
                    if (t == PaintTool.LIGHT) currentInput.lightEnd()
                    if (!transform && !moved) {
                        val now = down.uptimeMillis
                        val (prevTime, prevPos) = lastTap
                        if (now - prevTime < viewConfiguration.doubleTapTimeoutMillis && (down.position - prevPos).getDistance() < 40.dp.toPx()) {
                            // double tap: back to the front view
                            camera = camera?.let { OrbitCamera.front(currentGeometry, it.viewWidth, it.viewHeight) }
                            lastTap = 0L to Offset.Zero
                        } else {
                            lastTap = now to down.position
                            val hit = projection.pick(down.position.x, down.position.y, hitPx, tiePx)
                            if (hit != null) {
                                if (fx != null) currentInput.effectTapLed(hit)
                                else if (!turnOnly && t == PaintTool.TAP) currentInput.tapLed(hit)
                            }
                        }
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val cam = camera ?: return@Canvas
            projection.update(geometry, cam)
            drawFloor(geometry, cam)
            drawLeds3D(geometry, projection, colors, brightness)
            if (effects != null && space != null && pathOverlay == null) drawEffectOverlay3D(effects, space, geometry, projection, cam)
            if (effects != null && pathOverlay != null) {
                // the curve in space through the points on LEDs (free 2D points have no place in 3D)
                val snapped = pathOverlay.points.filter { pathWorld(it, geometry) != null }
                val pos = FloatArray(snapped.size * 3)
                for ((k, p) in snapped.withIndex()) pathWorld(p, geometry)!!.copyInto(pos, 3 * k)
                overlayCurve(pos, 3, pathOverlay.closed, IntArray(snapped.size) { snapped[it].color })?.let { (c, cols) ->
                    drawPathCurve(List(cols.size) { if (cam.project(c[3 * it], c[3 * it + 1], c[3 * it + 2])) Offset(cam.sx, cam.sy2) else null }, cols, pathOverlay.editing)
                }
                drawPathPoints(pathOverlay, pathScreen3D(pathOverlay, projection, geometry, cam), drag)
            }
            if (effects == null && (tool == PaintTool.BRUSH || tool == PaintTool.LIGHT) && !orbit) {
                val sphere = tool == PaintTool.BRUSH && brushMode == BrushMode3D.THROUGH
                val r = discRadiusPx(tool, radiusM, strokeSize, cam, density)
                val led = touchedLed
                if (sphere && led != null && projection.visible[led]) {
                    drawSphere(Offset(projection.sx[led], projection.sy[led]), radiusM * cam.scaleAt(projection.depth[led]))
                } else if (!sphere) {
                    finger?.let { drawDisc(it, r, strong = false) }
                }
                if (sizePreview && finger == null) {
                    val c = Offset(size.width / 2f, size.height / 2f)
                    if (sphere) drawSphere(c, radiusM * cam.scaleAt(0f)) else drawDisc(c, r, strong = true)
                }
            }
        }
        val cam = camera
        if (cam != null) {
            val front = OrbitCamera.front(geometry, cam.viewWidth, cam.viewHeight)
            val atFront = abs(MapGeometry3D.wrap(cam.yaw - front.yaw)) < 0.03 && abs(cam.pitch - front.pitch) < 0.03 && cam.zoom == 1f
            val facingFront = abs(MapGeometry3D.wrap(cam.yaw - geometry.frontYaw)) < Math.toRadians(3.0)
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
            ) {
                if (!atFront) FilterChip(selected = false, onClick = { camera = front }, label = { Text("Front view") })
                if (!facingFront) FilterChip(selected = false, onClick = { onSetFront(cam.yaw) }, label = { Text("Set as front") })
            }
        }
        Text(
            when {
                pathOverlay?.editing == true -> "Tap an LED or empty space to add a point · drag a point · long press deletes"
                effects != null && effects.kind.usesDirection -> "Swipe: direction in space · two fingers turn · double tap: front"
                orbit || effects != null -> "Drag to turn · pinch to zoom · double tap: front"
                else -> "Two fingers turn and zoom · double tap: front"
            },
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.45f),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp, start = 84.dp, end = 8.dp),
        )
    }
}

/** World position of a path point: its LED, or a free point in space; null for a free 2D point. */
internal fun pathWorld(p: OverlayPoint, g: MapGeometry3D): FloatArray? = when {
    p.led in 0 until g.size -> floatArrayOf(g.xs[p.led], g.ys[p.led], g.zs[p.led])
    p.free3D -> floatArrayOf(p.x, p.y, p.z).also { g.toWorldDir(it) }
    else -> null
}

/** Screen positions of the path's points on the 3D view (null: a free 2D point, or not visible). */
private fun pathScreen3D(o: PathOverlay, p: Projection3D, g: MapGeometry3D, cam: OrbitCamera): List<Offset?> = o.points.map { pt ->
    when {
        pt.led in 0 until p.sx.size -> if (p.visible[pt.led]) Offset(p.sx[pt.led], p.sy[pt.led]) else null
        pt.free3D -> pathWorld(pt, g)?.let { w -> if (cam.project(w[0], w[1], w[2])) Offset(cam.sx, cam.sy2) else null }
        else -> null
    }
}

/** Radius on screen of the 3D brush / light disc of [tool]: its world radius at the scene centre, at least a fingertip. */
private fun discRadiusPx(tool: PaintTool, radiusM: Float, size: Float, cam: OrbitCamera, density: Float): Float {
    val minDp = if (tool == PaintTool.LIGHT) StrokeSize.MIN_LIGHT_DP else StrokeSize.MIN_BRUSH_DP
    return StrokeSize.discPx(radiusM, cam.scaleAt(0f), size, StrokeSize.default(tool), minDp * density)
}

/** The brush disc on screen: a ring (while painting) or a filled amber disc (while the size changes). */
private fun DrawScope.drawDisc(c: Offset, r: Float, strong: Boolean) {
    if (r <= 0f || r.isNaN()) return
    if (strong) {
        drawCircle(Amber.copy(alpha = 0.12f), radius = r, center = c)
        drawCircle(Amber.copy(alpha = 0.8f), radius = r, center = c, style = Stroke(1.5.dp.toPx()))
    } else {
        drawCircle(Color.White.copy(alpha = 0.07f), radius = r, center = c)
        drawCircle(Color.White.copy(alpha = 0.35f), radius = r, center = c, style = Stroke(1.dp.toPx()))
    }
}

/** The brush sphere: a translucent ball with a rim. */
private fun DrawScope.drawSphere(c: Offset, r: Float) {
    if (r <= 0f || r.isNaN()) return
    drawCircle(
        Brush.radialGradient(listOf(Color.White.copy(alpha = 0.06f), Amber.copy(alpha = 0.16f), Amber.copy(alpha = 0.3f)), center = Offset(c.x - r * 0.3f, c.y - r * 0.3f), radius = r * 1.4f),
        radius = r,
        center = c,
    )
    drawCircle(Amber.copy(alpha = 0.7f), radius = r, center = c, style = Stroke(1.2.dp.toPx()))
}

/** The floor ring under the LEDs and the room's front on it (a small amber arrow pointing to the viewer's side). */
private fun DrawScope.drawFloor(g: MapGeometry3D, cam: OrbitCamera) {
    val ring = Path()
    var first = true
    val r = g.floorRadius * 1.1f
    for (k in 0..72) {
        val a = k * 2 * Math.PI / 72
        if (!cam.project(g.centerX + r * cos(a).toFloat(), g.floorY, g.centerZ + r * sin(a).toFloat())) { first = true; continue }
        if (first) ring.moveTo(cam.sx, cam.sy2) else ring.lineTo(cam.sx, cam.sy2)
        first = false
    }
    drawPath(ring, Color.White.copy(alpha = 0.12f), style = Stroke(width = 1.dp.toPx()))
    // the front: an arrow on the floor from the ring outwards
    val fx = g.frontX
    val fz = g.frontZ
    val inner = r * 0.92f
    val outer = r * 1.18f
    if (!cam.project(g.centerX + fx * inner, g.floorY, g.centerZ + fz * inner)) return
    val a = Offset(cam.sx, cam.sy2)
    if (!cam.project(g.centerX + fx * outer, g.floorY, g.centerZ + fz * outer)) return
    val b = Offset(cam.sx, cam.sy2)
    val side = r * 0.08f
    if (!cam.project(g.centerX + fx * inner + g.rightX * side, g.floorY, g.centerZ + fz * inner + g.rightZ * side)) return
    val c1 = Offset(cam.sx, cam.sy2)
    if (!cam.project(g.centerX + fx * inner - g.rightX * side, g.floorY, g.centerZ + fz * inner - g.rightZ * side)) return
    val c2 = Offset(cam.sx, cam.sy2)
    val arrow = Path().apply { moveTo(b.x, b.y); lineTo(c1.x, c1.y); lineTo(c2.x, c2.y); close() }
    drawPath(arrow, Amber.copy(alpha = 0.55f))
    drawLine(Amber.copy(alpha = 0.55f), a, b, 1.5.dp.toPx())
}

/**
 * The LEDs back to front: nearer ones bigger and brighter; lit ones with a glow, off ones dark,
 * guessed (unseen) ones as rings; the strip as a faint line between neighbours.
 */
private fun DrawScope.drawLeds3D(g: MapGeometry3D, p: Projection3D, colors: IntArray?, brightness: Float) {
    val cam = p.camera ?: return
    // the strip: consecutive LEDs that are neighbours (not across strips)
    val line = Path()
    var open = false
    val maxStep2 = (g.spacingM * 3f).let { it * it }
    for (i in 0 until g.size) {
        if (!p.visible[i]) { open = false; continue }
        if (open && g.distance2(i - 1, i) <= maxStep2) line.lineTo(p.sx[i], p.sy[i]) else line.moveTo(p.sx[i], p.sy[i])
        open = true
    }
    drawPath(line, Color.White.copy(alpha = 0.1f), style = Stroke(width = 1.dp.toPx()))

    // LED size: about a third of the spacing on screen, within limits
    val base = (g.spacingM * cam.scaleAt(0f) * 0.32f).coerceIn(2.2.dp.toPx(), 9.dp.toPx())
    val glowAlpha = 0.2f + 0.35f * brightness
    val stroke = Stroke(1.3.dp.toPx())
    for (i in p.order) {
        if (!p.visible[i]) continue
        val rgb = colors?.getOrNull(i) ?: 0
        if (rgb == 0) continue
        val near = p.nearness(i, g.radius)
        val r = Projection3D.dotRadius(base, near) * 3f
        val color = ledColor(rgb)
        val c = Offset(p.sx[i], p.sy[i])
        drawCircle(
            Brush.radialGradient(listOf(color.copy(alpha = glowAlpha * Projection3D.dotAlpha(near)), color.copy(alpha = 0f)), center = c, radius = r),
            radius = r,
            center = c,
            blendMode = BlendMode.Plus,
        )
    }
    val off = Color(0xFF34343A)
    val offRing = Color(0xFF6A665F)
    for (i in p.order) {
        if (!p.visible[i]) continue
        val rgb = colors?.getOrNull(i) ?: 0
        val near = p.nearness(i, g.radius)
        val r = Projection3D.dotRadius(base, near)
        val a = Projection3D.dotAlpha(near)
        val c = Offset(p.sx[i], p.sy[i])
        when {
            g.estimated[i] -> drawCircle((if (rgb != 0) ledColor(rgb) else offRing).copy(alpha = a), radius = r, center = c, style = stroke)
            rgb == 0 -> drawCircle(off.copy(alpha = 0.6f + 0.4f * a), radius = r * 0.8f, center = c)
            else -> {
                drawCircle(ledColor(rgb).copy(alpha = a), radius = r, center = c)
                drawCircle(ledColor(MapPainter.blend(rgb, 0xFFFFFF, 0.55f)).copy(alpha = a), radius = r * 0.45f, center = c)
            }
        }
    }
}

/** World position of a point of the normalized 3D effect space (inverse of [EffectSpace]'s room frame). */
private fun worldOf(g: MapGeometry3D, x: Float, y: Float, z: Float, out: FloatArray) {
    val e = g.roomExtent
    val rx = (x - 0.5f) * e + g.roomMidX
    val ry = (y - 0.5f) * e + g.roomMidY
    val rz = (z - 0.5f) * e + g.roomMidZ
    out[0] = rx * g.rightX + rz * g.frontX
    out[1] = ry
    out[2] = rx * g.rightZ + rz * g.frontZ
}

/** Effects mode on the 3D view: the 3D origin (Ripple's and Breathe's centre, Spin's axis) or the direction of Sweep / Rainbow. */
private fun DrawScope.drawEffectOverlay3D(effects: EffectsUiState, space: EffectSpace, g: MapGeometry3D, p: Projection3D, cam: OrbitCamera) {
    val kind = effects.kind
    val params = effects.current
    val shadow = Color.Black.copy(alpha = 0.5f)
    val w = FloatArray(3)
    fun screen(x: Float, y: Float, z: Float): Offset? {
        worldOf(g, x, y, z, w)
        return if (cam.project(w[0], w[1], w[2])) Offset(cam.sx, cam.sy2) else null
    }
    fun marker(c: Offset) {
        drawCircle(shadow, radius = 13.dp.toPx(), center = c, style = Stroke(5.dp.toPx()))
        drawCircle(Amber.copy(alpha = 0.9f), radius = 13.dp.toPx(), center = c, style = Stroke(2.dp.toPx()))
        drawCircle(Amber, radius = 3.dp.toPx(), center = c)
    }
    fun arrow(a: Offset, b: Offset) {
        val d = b - a
        val len = d.getDistance().takeIf { it > 1f } ?: return
        val dx = d.x / len
        val dy = d.y / len
        val head = 14.dp.toPx()
        val path = Path().apply {
            moveTo(b.x, b.y); lineTo(b.x - dx * head - dy * head * 0.6f, b.y - dy * head + dx * head * 0.6f)
            moveTo(b.x, b.y); lineTo(b.x - dx * head + dy * head * 0.6f, b.y - dy * head - dx * head * 0.6f)
        }
        drawLine(shadow, a, b, 6.dp.toPx(), StrokeCap.Round)
        drawPath(path, shadow, style = Stroke(6.dp.toPx(), cap = StrokeCap.Round))
        drawLine(Amber.copy(alpha = 0.9f), a, b, 2.5.dp.toPx(), StrokeCap.Round)
        drawPath(path, Amber.copy(alpha = 0.9f), style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
    }
    when {
        kind == de.soerface.raumlicht.effects.EffectKind.SPIN -> {
            // the axis: a vertical line through the origin
            val top = screen(params.origin3X, space.maxY + 0.05f, params.origin3Z)
            val bottom = screen(params.origin3X, space.minY - 0.05f, params.origin3Z)
            if (top != null && bottom != null) {
                drawLine(shadow, bottom, top, 5.dp.toPx(), StrokeCap.Round)
                drawLine(Amber.copy(alpha = 0.85f), bottom, top, 2.dp.toPx(), StrokeCap.Round)
            }
        }
        kind.usesOrigin3D -> screen(params.origin3X, params.origin3Y, params.origin3Z)?.let(::marker)
        kind.usesDirection -> {
            // in space: along the 3D direction; else the 2D angle on the front (x right, y up)
            val l = 0.32f
            var dx = params.dir3X
            var dy = params.dir3Y
            var dz = params.dir3Z
            if (!params.inSpace) {
                val a = Math.toRadians(params.angle.toDouble())
                dx = cos(a).toFloat(); dy = sin(a).toFloat(); dz = 0f
            }
            val a = screen(0.5f - dx * l, 0.5f - dy * l, 0.5f - dz * l)
            val b = screen(0.5f + dx * l, 0.5f + dy * l, 0.5f + dz * l)
            if (a != null && b != null) arrow(a, b)
        }
        kind.directions3D.isNotEmpty() -> {
            val d: Direction3D = params.direction3D
            val l = 0.32f
            val a = screen(0.5f - d.dx * l, 0.5f - d.dy * l, 0.5f - d.dz * l)
            val b = screen(0.5f + d.dx * l, 0.5f + d.dy * l, 0.5f + d.dz * l)
            if (a != null && b != null) arrow(a, b)
        }
        kind.usesOrigin -> {
            val i = space.nearest2D(params.originX, params.originY)
            if (i >= 0 && p.visible[i]) marker(Offset(p.sx[i], p.sy[i]))
        }
    }
}
