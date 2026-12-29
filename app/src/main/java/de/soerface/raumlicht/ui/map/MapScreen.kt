package de.soerface.raumlicht.ui.map

import de.soerface.raumlicht.R
import androidx.compose.ui.res.stringResource
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.soerface.raumlicht.calibration.LedMap
import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.EffectParams
import de.soerface.raumlicht.effects.EffectSpace
import de.soerface.raumlicht.map.MapGeometry
import de.soerface.raumlicht.map.MapGeometry3D
import de.soerface.raumlicht.ui.BrushMode3D
import de.soerface.raumlicht.map.MapPainter
import de.soerface.raumlicht.map.PaintTool
import de.soerface.raumlicht.map.StrokeSize
import de.soerface.raumlicht.map.StrokeStart
import de.soerface.raumlicht.map.Viewport
import de.soerface.raumlicht.ui.DeviceUiState
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.ui.common.labelRes
import de.soerface.raumlicht.ui.rooms.OfflineRed
import de.soerface.raumlicht.ui.rooms.RoomViewBar
import de.soerface.raumlicht.ui.rooms.StatusDot
import de.soerface.raumlicht.ui.EffectsUiState
import de.soerface.raumlicht.ui.MapMode
import de.soerface.raumlicht.ui.Palette
import de.soerface.raumlicht.ui.PaintUiState
import de.soerface.raumlicht.ui.PathUiState
import de.soerface.raumlicht.ui.test.TestPattern
import de.soerface.raumlicht.ui.test.TestPatterns
import de.soerface.raumlicht.ui.theme.Amber
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.roundToInt

/** Touch input of the map, in map coordinates (see [MapGeometry]). */
interface MapInput {
    fun brush(x0: Float, y0: Float, x1: Float, y1: Float, radius: Float)
    fun tap(x: Float, y: Float, hitRadius: Float)
    fun light(x0: Float, y0: Float, x1: Float, y1: Float, radius: Float)
    fun lightEnd()
    /** Effects mode: a tap at (x, y). */
    fun effectTap(x: Float, y: Float)
    /** Effects mode: a drag from (x0, y0) (where the finger went down) to (x1, y1). */
    fun effectDrag(x0: Float, y0: Float, x1: Float, y1: Float, minLength: Float)
    /** Edit path: a tap at (x, y): a new point, on the LED within [hitRadius] if there is one. */
    fun pathTap(x: Float, y: Float, hitRadius: Float) {}
    /** Edit path: point [index] dropped at (x, y). */
    fun pathMove(index: Int, x: Float, y: Float, hitRadius: Float) {}
    fun pathSelect(index: Int) {}
    fun pathDelete(index: Int) {}
}

/**
 * A slider with its label in front and its value behind. Small type, and both may wrap to two
 * lines, so long labels ("Volume → light") and values ("every 2 beats") fit narrow screens.
 */
@Composable
internal fun LabeledSlider(label: String, value: Float, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, valueText: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.width(84.dp),
            maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
        Slider(value = value, onValueChange = onChange, valueRange = range, modifier = Modifier.weight(1f))
        Text(
            valueText,
            style = MaterialTheme.typography.labelSmall,
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
            modifier = Modifier.widthIn(min = 40.dp, max = 76.dp).padding(start = 6.dp),
            maxLines = 2,
        )
    }
}

/** A slider with its label and value on a line above it (for long labels, e.g. the music reactions). */
@Composable
internal fun StackedSlider(label: String, value: Float, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, valueText: String) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f), maxLines = 1)
            Text(valueText, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range, modifier = Modifier.fillMaxWidth().height(32.dp))
    }
}

internal fun ledColor(rgb: Int) = Color(0xFF000000.toInt() or (rgb and 0xFFFFFF))

@Composable
internal fun Swatch(selected: Boolean, onClick: () -> Unit, size: Int = 40, onLongClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    Box(
        Modifier
            .size(size.dp)
            .clip(CircleShape)
            .border(2.dp, if (selected) Amber else Color.Transparent, CircleShape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding((size / 8).dp)
            .clip(CircleShape),
    ) { content() }
}

@Composable
internal fun HueSlider(hue: Float, onHue: (Float) -> Unit) {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp)
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Brush.horizontalGradient((0..6).map { ledColor(TestPatterns.hsv(it * 60f, 1f, 1f)) })),
        )
        Slider(
            value = hue,
            onValueChange = onHue,
            valueRange = 0f..360f,
            colors = SliderDefaults.colors(
                thumbColor = ledColor(TestPatterns.hsv(hue, 1f, 1f)),
                activeTrackColor = Color.Transparent,
                inactiveTrackColor = Color.Transparent,
            ),
        )
    }
}

/**
 * The map: reference photo (dimmed), LEDs with their colour and glow, and touch input for the
 * tools; two fingers zoom and pan.
 */
@Composable
fun InteractiveMap(
    geometry: MapGeometry,
    photo: Bitmap?,
    colors: IntArray?,
    tool: PaintTool,
    /** Stroke width of Brush / Light in LED spacings. */
    strokeSize: Float,
    /** Show the stroke size as a circle in the middle of the map (while it is adjusted). */
    sizePreview: Boolean,
    brightness: Float,
    input: MapInput,
    /** Non-null in effects mode: touches go to the effect, and its direction or origin is drawn. */
    effects: EffectsUiState? = null,
    /** The Path effect's path, drawn (and edited) on the map. */
    pathOverlay: PathOverlay? = null,
    /** One finger moves the map instead of painting (without [effects]). */
    move: Boolean = false,
    views: MapViews = remember { MapViews() },
    modifier: Modifier = Modifier,
) {
    val space = remember(geometry) { EffectSpace.of(geometry) }
    val currentSpace by rememberUpdatedState(space)
    val currentPath by rememberUpdatedState(pathOverlay)
    /** A path point being dragged: its index and where the finger is. */
    var drag by remember { mutableStateOf<Pair<Int, Offset>?>(null) }
    val currentEffects by rememberUpdatedState(effects)
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    val currentViews by rememberUpdatedState(views)
    val viewport = views.viewport
    LaunchedEffect(geometry, viewSize, views) {
        if (viewSize == IntSize.Zero) return@LaunchedEffect
        // the same map in the same place (back from the 3D area) keeps its zoom
        val fitted = Viewport(geometry.bounds, viewSize.width.toFloat(), viewSize.height.toFloat())
        views.viewport = views.viewport?.takeIf { it.content == fitted.content }?.withView(fitted.viewWidth, fitted.viewHeight) ?: fitted
    }
    var finger by remember { mutableStateOf<Offset?>(null) }
    val image: ImageBitmap? = remember(photo) { photo?.asImageBitmap() }
    val currentTool by rememberUpdatedState(tool)
    val currentSize by rememberUpdatedState(strokeSize)
    val currentInput by rememberUpdatedState(input)
    val currentGeometry by rememberUpdatedState(geometry)
    val currentMove by rememberUpdatedState(move)

    Box(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF0A0A0C))
            .onSizeChanged { viewSize = it }
            .pointerInput(Unit) {
                fun vp() = currentViews.viewport
                fun change(f: (Viewport) -> Viewport) {
                    currentViews.viewport = currentViews.viewport?.let(f)
                }
                fun strokeRadius(v: Viewport): Float =
                    v.toMapDistance(strokeRadiusPx(currentTool, currentSize, currentGeometry.spacing * v.scale, density))
                fun hitRadius(v: Viewport): Float =
                    v.toMapDistance(max(1.0f * currentGeometry.spacing * v.scale, 22.dp.toPx()))
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val t = currentTool
                    val fx = currentEffects
                    val moving = currentMove && fx == null
                    val pe = currentPath?.takeIf { it.editing && fx != null }
                    if (pe != null) {
                        // edit path: tap adds a point, drag moves one, long press deletes it, two fingers zoom
                        val pts = vp()?.let { pathScreen(pe, currentGeometry, currentSpace, it) } ?: emptyList()
                        val grab = nearestPoint(pts, down.position.x, down.position.y, 24.dp.toPx())
                        var moved = false
                        var transform = false
                        var lastPos = down.position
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
                                if (pressed >= 2) {
                                    val c = event.calculateCentroid()
                                    change { it.zoomedBy(event.calculateZoom(), c.x, c.y).pannedBy(event.calculatePan().x, event.calculatePan().y) }
                                }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                                continue
                            }
                            val ch = event.changes.first { it.pressed }
                            if ((ch.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                            lastPos = ch.position
                            if (grab >= 0 && moved) drag = pe.points[grab].stored to ch.position
                            ch.consume()
                        }
                        drag = null
                        val v = vp() ?: return@awaitEachGesture
                        if (transform) return@awaitEachGesture
                        val hit = hitRadius(v)
                        if (grab >= 0) {
                            val index = pe.points[grab].stored
                            when {
                                moved -> currentInput.pathMove(index, v.toMapX(lastPos.x), v.toMapY(lastPos.y), hit)
                                lastTime - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis -> currentInput.pathDelete(index)
                                else -> currentInput.pathSelect(index)
                            }
                        } else if (!moved) {
                            currentInput.pathTap(v.toMapX(down.position.x), v.toMapY(down.position.y), hit)
                        }
                        return@awaitEachGesture
                    }
                    var transform = false
                    var moved = false
                    var last = down.position
                    fun stroke(a: Offset, b: Offset) {
                        if (moving) {
                            if (moved) change { it.pannedBy(b.x - a.x, b.y - a.y) }
                            return
                        }
                        val v = vp() ?: return
                        if (fx != null) {
                            if (moved) {
                                currentInput.effectDrag(
                                    v.toMapX(down.position.x), v.toMapY(down.position.y), v.toMapX(b.x), v.toMapY(b.y),
                                    v.toMapDistance(16.dp.toPx()),
                                )
                            }
                            return
                        }
                        val r = strokeRadius(v)
                        val x0 = v.toMapX(a.x)
                        val y0 = v.toMapY(a.y)
                        val x1 = v.toMapX(b.x)
                        val y1 = v.toMapY(b.y)
                        when (t) {
                            PaintTool.BRUSH -> currentInput.brush(x0, y0, x1, y1, r)
                            PaintTool.LIGHT -> currentInput.light(x0, y0, x1, y1, r)
                            else -> {}
                        }
                    }
                    // the first finger of a pinch must not paint: wait until it is known to be alone
                    val (start, decided) = awaitStrokeStart(down, viewConfiguration.touchSlop)
                    var pending = decided
                    if (start != StrokeStart.Decision.PINCH) {
                        finger = down.position.takeIf { fx == null && !moving }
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
                                if (t == PaintTool.LIGHT) currentInput.lightEnd()
                            }
                            if (pressed >= 2) {
                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                val c = event.calculateCentroid()
                                change { it.zoomedBy(zoom, c.x, c.y).pannedBy(pan.x, pan.y) }
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                            continue
                        }
                        val change = event.changes.first { it.pressed }
                        val pos = change.position
                        if ((pos - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                        if (pos != last) stroke(last, pos)
                        last = pos
                        if (fx == null && !moving) finger = pos
                        change.consume()
                    }
                    finger = null
                    if (t == PaintTool.LIGHT) currentInput.lightEnd()
                    if (!transform && !moved && !moving) {
                        val v = vp()
                        if (v != null && fx != null) {
                            currentInput.effectTap(v.toMapX(down.position.x), v.toMapY(down.position.y))
                        } else if (v != null) {
                            if (t == PaintTool.TAP) currentInput.tap(v.toMapX(down.position.x), v.toMapY(down.position.y), hitRadius(v))
                        }
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val v = viewport ?: return@Canvas
            if (image != null) {
                drawImage(
                    image,
                    dstOffset = IntOffset(v.toScreenX(0f).roundToInt(), v.toScreenY(0f).roundToInt()),
                    dstSize = IntSize(
                        (geometry.imageWidth * v.scale).roundToInt().coerceAtLeast(1),
                        (geometry.imageHeight * v.scale).roundToInt().coerceAtLeast(1),
                    ),
                    alpha = 0.32f,
                )
            }
            drawLeds(geometry, v, colors, brightness)
            effects?.let { drawEffectOverlay(it, space, v) }
            if (effects != null && pathOverlay != null) {
                val pts = pathScreen(pathOverlay, geometry, space, v)
                // free points in space have no place on the 2D map: the curve is drawn without them
                val flat = pathOverlay.points.filter { !it.free3D }
                val n = flat.size
                val map = FloatArray(2 * n)
                for (k in 0 until n) {
                    val p = flat[k]
                    map[2 * k] = if (p.led in 0 until geometry.size) geometry.xs[p.led] else space.toMapX(p.u)
                    map[2 * k + 1] = if (p.led in 0 until geometry.size) geometry.ys[p.led] else space.toMapY(p.v)
                }
                overlayCurve(map, 2, pathOverlay.closed, IntArray(n) { flat[it].color })?.let { (pos, cols) ->
                    drawPathCurve(List(cols.size) { Offset(v.toScreenX(pos[2 * it]), v.toScreenY(pos[2 * it + 1])) }, cols, pathOverlay.editing)
                }
                drawPathPoints(pathOverlay, pts, drag)
            }
            if (effects == null && !move && (tool == PaintTool.BRUSH || tool == PaintTool.LIGHT)) {
                val r = strokeRadiusPx(tool, strokeSize, geometry.spacing * v.scale, density)
                finger?.let { f -> drawCircle(Color.White.copy(alpha = 0.25f), radius = r, center = f, style = Stroke(1.dp.toPx())) }
                if (sizePreview && finger == null) {
                    val c = Offset(size.width / 2f, size.height / 2f)
                    drawCircle(Amber.copy(alpha = 0.12f), radius = r, center = c)
                    drawCircle(Amber.copy(alpha = 0.8f), radius = r, center = c, style = Stroke(1.5.dp.toPx()))
                }
            }
        }
    }
}

/** Screen positions of the path's points on the 2D map. */
private fun pathScreen(o: PathOverlay, g: MapGeometry, space: EffectSpace, v: Viewport): List<Offset?> = o.points.map { p ->
    if (p.led in 0 until g.size) Offset(v.toScreenX(g.xs[p.led]), v.toScreenY(g.ys[p.led]))
    else if (p.led == de.soerface.raumlicht.effects.PathSpec.FREE_2D) Offset(v.toScreenX(space.toMapX(p.u)), v.toScreenY(space.toMapY(p.v)))
    else null
}

/** Brush / Light radius on screen in px for [size] LED spacings ([spacingPx] on screen). */
private fun strokeRadiusPx(tool: PaintTool, size: Float, spacingPx: Float, density: Float): Float {
    val minDp = if (tool == PaintTool.LIGHT) StrokeSize.MIN_LIGHT_DP else StrokeSize.MIN_BRUSH_DP
    return StrokeSize.radiusPx(size, spacingPx, StrokeSize.default(tool), minDp * density)
}

private fun DrawScope.ledRadius(geometry: MapGeometry, v: Viewport): Float =
    (geometry.spacing * v.scale * 0.32f).coerceIn(2.5.dp.toPx(), 14.dp.toPx())

private fun DrawScope.drawLeds(geometry: MapGeometry, v: Viewport, colors: IntArray?, brightness: Float) {
    val r = ledRadius(geometry, v)
    val glowR = r * 3.2f
    val glowAlpha = 0.25f + 0.4f * brightness
    val stroke = Stroke(1.5.dp.toPx())
    val off = Color(0xFF34343A)
    val offRing = Color(0xFF6A665F)
    // glows first (additive), then the LEDs on top
    for (i in 0 until geometry.size) {
        val rgb = colors?.getOrNull(i) ?: 0
        if (rgb == 0) continue
        val c = Offset(v.toScreenX(geometry.xs[i]), v.toScreenY(geometry.ys[i]))
        val color = ledColor(rgb)
        drawCircle(
            Brush.radialGradient(listOf(color.copy(alpha = glowAlpha), color.copy(alpha = 0f)), center = c, radius = glowR),
            radius = glowR,
            center = c,
            blendMode = BlendMode.Plus,
        )
    }
    for (i in 0 until geometry.size) {
        val rgb = colors?.getOrNull(i) ?: 0
        val c = Offset(v.toScreenX(geometry.xs[i]), v.toScreenY(geometry.ys[i]))
        if (geometry.estimated[i]) {
            // not seen by the camera: a ring
            drawCircle(if (rgb != 0) ledColor(rgb) else offRing, radius = r, center = c, style = stroke)
        } else if (rgb == 0) {
            drawCircle(off, radius = r * 0.8f, center = c)
        } else {
            drawCircle(ledColor(rgb), radius = r, center = c)
            drawCircle(ledColor(MapPainter.blend(rgb, 0xFFFFFF, 0.55f)), radius = r * 0.45f, center = c)
        }
    }
}
