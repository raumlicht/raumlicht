package de.soerface.raumlicht.ui.map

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

@Composable
fun MapRoute(viewModel: DeviceViewModel, onDisconnect: () -> Unit, onBack: () -> Unit = onDisconnect, onCalibrate: () -> Unit, onTests: () -> Unit, onMap3D: () -> Unit = {}, onRoom: () -> Unit = {}, onCalibrate3D: () -> Unit = onMap3D) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val paint by viewModel.paint.collectAsStateWithLifecycle()
    val geometry by viewModel.geometry.collectAsStateWithLifecycle()
    val colors by viewModel.mapColors.collectAsStateWithLifecycle()
    val preview by viewModel.preview.collectAsStateWithLifecycle()
    val effects by viewModel.effects.collectAsStateWithLifecycle()
    val geometry3D by viewModel.geometry3D.collectAsStateWithLifecycle()
    val space by viewModel.effectSpace.collectAsStateWithLifecycle()
    val paths by viewModel.paths.collectAsStateWithLifecycle()
    val presets by viewModel.presets.collectAsStateWithLifecycle()
    val music by viewModel.music.collectAsStateWithLifecycle()
    val savedColors by viewModel.colors.collectAsStateWithLifecycle()
    val correction by viewModel.colorCorrection.collectAsStateWithLifecycle()
    val linkLost by viewModel.linkLost.collectAsStateWithLifecycle()
    val colorActions = remember(viewModel) {
        object : ColorActions {
            override fun picked(rgb: Int) = viewModel.colorPicked(rgb)
            override fun savePalette(p: de.soerface.raumlicht.effects.CustomPalette) = viewModel.savePalette(p)
            override fun deletePalette(id: String) = viewModel.deletePalette(id)
            override fun replaceRecent(old: Int, new: Int) = viewModel.replaceRecentColor(old, new)
            override fun deleteRecent(rgb: Int) = viewModel.deleteRecentColor(rgb)
        }
    }
    val musicActions = remember(viewModel) {
        object : MusicActions {
            override fun setOn(on: Boolean) = viewModel.setMusic(on)
            override fun demoBeat(on: Boolean) = viewModel.setDemoBeat(on)
            override fun latency(ms: Int) = viewModel.setMusicLatency(ms)
            override fun flashTest(on: Boolean) = viewModel.setFlashTest(on)
        }
    }
    val presetActions = remember(viewModel) {
        object : PresetActions {
            override fun save(name: String?) = viewModel.savePreset(name)
            override fun apply(id: String) = viewModel.applyPreset(id)
            override fun update(id: String) = viewModel.updatePreset(id)
            override fun rename(id: String, name: String) = viewModel.renamePreset(id, name)
            override fun delete(id: String) = viewModel.deletePreset(id)
            override fun addToPlaylist(id: String) = viewModel.addToPlaylist(id)
            override fun removeFromPlaylist(index: Int) = viewModel.removeFromPlaylist(index)
            override fun move(index: Int, delta: Int) = viewModel.moveInPlaylist(index, delta)
            override fun seconds(index: Int, seconds: Float) = viewModel.setEntrySeconds(index, seconds)
            override fun shuffle(on: Boolean) = viewModel.setShuffle(on)
            override fun crossfade(seconds: Float) = viewModel.setCrossfade(seconds)
            override fun hold() = viewModel.toggleHold()
            override fun bars(bars: Int) = viewModel.setPlaylistBars(bars)
            override fun play(from: Int) = viewModel.playPlaylist(from)
            override fun next() = viewModel.nextInPlaylist()
            override fun stop() = viewModel.stopPlaylist()
        }
    }
    BackHandler(onBack = onBack)
    val pathActions = remember(viewModel) {
        object : PathActions {
            override fun select(id: String) = viewModel.selectPath(id)
            override fun create() = viewModel.newPath()
            override fun rename(name: String) = viewModel.renamePath(name)
            override fun delete() = viewModel.deletePath()
            override fun setEditing(on: Boolean) = viewModel.setPathEditing(on)
            override fun setClosed(closed: Boolean) = viewModel.setPathClosed(closed)
            override fun selectPoint(index: Int) = viewModel.pathSelectPoint(index)
            override fun deletePoint(index: Int) = viewModel.pathDeletePoint(index)
            override fun pointColor(color: Int) = viewModel.pathPointColor(color)
            override fun pointSpeed(speed: Float) = viewModel.pathPointSpeed(speed)
            override fun pointWidth(width: Float) = viewModel.pathPointWidth(width)
            override fun nudgeDepth(deltaM: Float) = viewModel.pathNudgeDepth(deltaM)
        }
    }
    val input = remember(viewModel) {
        object : MapInput {
            override fun brush(x0: Float, y0: Float, x1: Float, y1: Float, radius: Float) = viewModel.brush(x0, y0, x1, y1, radius)
            override fun tap(x: Float, y: Float, hitRadius: Float) = viewModel.tap(x, y, hitRadius)
            override fun light(x0: Float, y0: Float, x1: Float, y1: Float, radius: Float) = viewModel.light(x0, y0, x1, y1, radius)
            override fun lightEnd() = viewModel.lightEnd()
            override fun effectTap(x: Float, y: Float) = viewModel.effectTap(x, y)
            override fun effectDrag(x0: Float, y0: Float, x1: Float, y1: Float, minLength: Float) =
                viewModel.effectDrag(x0, y0, x1, y1, minLength)
            override fun pathTap(x: Float, y: Float, hitRadius: Float) = viewModel.pathTapMap(x, y, hitRadius)
            override fun pathMove(index: Int, x: Float, y: Float, hitRadius: Float) = viewModel.pathMoveOnMap(index, x, y, hitRadius)
            override fun pathSelect(index: Int) = viewModel.pathSelectPoint(index)
            override fun pathDelete(index: Int) = viewModel.pathDeletePoint(index)
        }
    }
    val input3D = remember(viewModel) {
        object : Map3DInput {
            override fun brush(centers: IntArray) = viewModel.brush3D(centers)
            override fun paintLeds(indices: IntArray) = viewModel.paintLeds(indices)
            override fun tapLed(i: Int) = viewModel.tapLed(i)
            override fun light(indices: IntArray, intensities: FloatArray) = viewModel.light3D(indices, intensities)
            override fun lightEnd() = viewModel.lightEnd()
            override fun effectTapLed(i: Int) = viewModel.effectTapLed(i)
            override fun effectDirection(x: Float, y: Float, z: Float) = viewModel.effectDirection3D(x, y, z)
            override fun pathAddLed(led: Int) = viewModel.pathAddLed(led)
            override fun pathMoveToLed(index: Int, led: Int) = viewModel.pathMoveToLed(index, led)
            override fun pathAddFree(x: Float, y: Float, z: Float) = viewModel.pathAddFree3D(x, y, z)
            override fun pathMoveFree(index: Int, x: Float, y: Float, z: Float) = viewModel.pathMoveFree3D(index, x, y, z)
            override fun viewCamera(cam: de.soerface.raumlicht.map.OrbitCamera?) = viewModel.setViewCamera(cam)
            override fun pathSelect(index: Int) = viewModel.pathSelectPoint(index)
            override fun pathDelete(index: Int) = viewModel.pathDeletePoint(index)
        }
    }
    val map = state.ledMap
    val g = geometry ?: return
    // while a test pattern runs the map shows its live colours, otherwise the painted state
    val shown: IntArray? = if (state.pattern != null) preview?.toIntArray() else colors
    MapScreen(
        state = state,
        map = map,
        geometry = g,
        paint = paint,
        effects = effects,
        colors = shown,
        input = input,
        onMode = viewModel::setMode,
        onEffect = viewModel::setEffect,
        onEffectParams = viewModel::updateEffect,
        onResetEffect = viewModel::resetEffect,
        onTool = viewModel::setTool,
        onStrokeSize = viewModel::setStrokeSize,
        onColor = viewModel::setColor,
        onHue = viewModel::setHue,
        onBrightness = viewModel::setBrightness,
        onShowPhoto = viewModel::setShowPhoto,
        onFill = viewModel::fillAll,
        onClear = viewModel::clearAll,
        onPattern = viewModel::setPattern,
        onResume = viewModel::resumeMap,
        onPower = viewModel::setOn,
        onCalibrate = onCalibrate,
        onTests = onTests,
        onDisconnect = onDisconnect,
        onMap3D = onMap3D,
        onCalibrate3D = onCalibrate3D,
        onRoom = onRoom,
        onView = { solo -> state.session?.let { viewModel.openRoom(it.roomId, solo) } },
        linkLost = linkLost,
        canCalibrate = viewModel.canCalibrate,
        geometry3D = geometry3D,
        space = space,
        input3D = input3D,
        radius3D = viewModel.radius3D(paint.tool),
        onView3D = viewModel::setView3D,
        onOrbit3D = viewModel::setOrbit3D,
        onBrushMode3D = viewModel::setBrushMode3D,
        onSetFront = viewModel::setFront,
        onCentre3D = viewModel::centreOrigin3D,
        paths = paths,
        pathActions = pathActions,
        presets = presets,
        presetActions = presetActions,
        music = music,
        musicActions = musicActions,
        savedColors = savedColors,
        colorActions = colorActions,
        colorCorrection = correction,
        onColorCorrection = viewModel::setColorCorrection,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(
    state: DeviceUiState,
    /** The 2D map; null if the room has only a 3D map (the 2D view then shows its front projection). */
    map: LedMap?,
    geometry: MapGeometry,
    paint: PaintUiState,
    effects: EffectsUiState,
    colors: IntArray?,
    input: MapInput,
    onMode: (MapMode) -> Unit,
    onEffect: (EffectKind) -> Unit,
    onEffectParams: ((EffectParams) -> EffectParams) -> Unit,
    onResetEffect: () -> Unit,
    onTool: (PaintTool) -> Unit,
    onStrokeSize: (Float) -> Unit,
    onColor: (Int) -> Unit,
    onHue: (Float) -> Unit,
    onBrightness: (Float) -> Unit,
    onShowPhoto: (Boolean) -> Unit,
    onFill: () -> Unit,
    onClear: () -> Unit,
    onPattern: (TestPattern?) -> Unit,
    onResume: () -> Unit,
    onPower: (Boolean) -> Unit,
    onCalibrate: () -> Unit,
    onTests: () -> Unit,
    onDisconnect: () -> Unit,
    onMap3D: () -> Unit = {},
    /** The 3D calibration walk (continues the saved 3D map's views). */
    onCalibrate3D: () -> Unit = onMap3D,
    onRoom: () -> Unit = {},
    /** Whole room (null) or one strip of it. */
    onView: (String?) -> Unit = {},
    /** The strips stopped following our stream (why), null while they follow or nothing streams. */
    linkLost: String? = null,
    canCalibrate: Boolean = true,
    geometry3D: MapGeometry3D? = null,
    space: EffectSpace? = null,
    input3D: Map3DInput? = null,
    /** Brush / Light radius in the 3D view, metres. */
    radius3D: Float = 0.1f,
    onView3D: (Boolean) -> Unit = {},
    onOrbit3D: (Boolean) -> Unit = {},
    onBrushMode3D: (BrushMode3D) -> Unit = {},
    onSetFront: (Double) -> Unit = {},
    onCentre3D: () -> Unit = {},
    paths: PathUiState? = null,
    pathActions: PathActions? = null,
    presets: de.soerface.raumlicht.ui.PresetsUiState? = null,
    presetActions: PresetActions? = null,
    music: de.soerface.raumlicht.ui.MusicUiState? = null,
    musicActions: MusicActions? = null,
    savedColors: de.soerface.raumlicht.effects.SavedColors = de.soerface.raumlicht.effects.SavedColors(),
    colorActions: ColorActions? = null,
    /** Colours are corrected for the LEDs (see StripColor). */
    colorCorrection: Boolean = true,
    onColorCorrection: (Boolean) -> Unit = {},
) {
    val show3D = geometry3D != null && input3D != null && (paint.view3D ?: true)
    val session = state.session
    var menu by remember { mutableStateOf(false) }
    // the stroke size circle shows on the map for a moment after the slider moved
    var sizeChanges by remember { mutableIntStateOf(0) }
    var sizePreview by remember { mutableStateOf(false) }
    LaunchedEffect(sizeChanges) {
        if (sizeChanges == 0) return@LaunchedEffect
        sizePreview = true
        delay(1_200)
        sizePreview = false
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            (if (session != null && session.devices.size > 1 || session?.soloDeviceId != null) session.label else null)
                                ?: session?.info?.name?.ifEmpty { null } ?: "LED map",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            (if (map != null) "${map.ledCount} LEDs · ${map.foundCount} seen" else "${geometry.size} LEDs · 3D map") +
                                if (session?.demo == true) " · demo" else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    // small indicator: this device has a 3D map (tap to view it)
                    if (state.ledMap3D != null) {
                        TextButton(onClick = onMap3D) { Text("3D", color = Amber, fontWeight = FontWeight.SemiBold) }
                    }
                    Box {
                        TextButton(onClick = { menu = true }) { Text("⋮", fontSize = 22.sp) }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            Text(
                                "Test patterns",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                            listOf(TestPattern.RAINBOW, TestPattern.CHASE, TestPattern.WHITE).forEach { p ->
                                DropdownMenuItem(
                                    text = { Text(p.label + if (state.pattern == p) "  ✓" else "") },
                                    onClick = { menu = false; onPattern(p) },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Hand back to WLED") },
                                onClick = { menu = false; onPattern(null) },
                            )
                            HorizontalDivider()
                            if (session?.on != null) {
                                DropdownMenuItem(
                                    text = { Text(if (session.on) "Switch WLED off" else "Switch WLED on") },
                                    onClick = { menu = false; onPower(!session.on) },
                                )
                            }
                            if (state.mapPhoto != null) DropdownMenuItem(
                                text = { Text(if (paint.showPhoto) "Hide photo" else "Show photo") },
                                onClick = { menu = false; onShowPhoto(!paint.showPhoto) },
                            )
                            DropdownMenuItem(
                                text = { Text("LED colour correction" + if (colorCorrection) "  ✓" else "") },
                                onClick = { menu = false; onColorCorrection(!colorCorrection) },
                            )
                            DropdownMenuItem(text = { Text("Strips & room") }, onClick = { menu = false; onRoom() })
                            DropdownMenuItem(text = { Text("Device & tests") }, onClick = { menu = false; onTests() })
                            if (canCalibrate) DropdownMenuItem(text = { Text("Recalibrate") }, onClick = { menu = false; onCalibrate() })
                            if (state.ledMap3D != null) DropdownMenuItem(text = { Text("3D map") }, onClick = { menu = false; onMap3D() })
                            if (canCalibrate || state.ledMap3D != null) DropdownMenuItem(text = { Text("3D calibration") }, onClick = { menu = false; onCalibrate3D() })
                            DropdownMenuItem(text = { Text("Close room") }, onClick = { menu = false; onDisconnect() })
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (session != null && (session.roomDevices.size > 1 || session.offline.isNotEmpty())) {
                RoomViewBar(
                    session = session,
                    roomDevices = session.roomDevices,
                    onSelect = onView,
                    onRetry = { onView(session.soloDeviceId) },
                )
            }
            if (linkLost != null && session != null) {
                LinkLostBar(linkLost, onReconnect = { onView(session.soloDeviceId) })
            }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                MapMode.entries.forEachIndexed { i, m ->
                    SegmentedButton(
                        selected = effects.mode == m,
                        onClick = { onMode(m) },
                        shape = SegmentedButtonDefaults.itemShape(i, MapMode.entries.size),
                        icon = {},
                        label = { Text(if (m == MapMode.PAINT) "Paint" else "Effects") },
                    )
                }
            }
            val effectsMode = effects.mode == MapMode.EFFECTS
            val addressing = session?.addressing
            val pathOverlay = if (effectsMode && effects.kind == EffectKind.PATH && paths != null && addressing != null) {
                remember(paths, addressing, space) { PathOverlay.of(paths.current, addressing, paths.selectedPoint, paths.editing, space) }
            } else null
            Box(Modifier.fillMaxWidth().weight(1f)) {
                if (show3D) {
                    InteractiveMap3D(
                        geometry = geometry3D,
                        space = space,
                        colors = colors,
                        tool = paint.tool,
                        orbit = paint.orbit3D,
                        brushMode = paint.brushMode3D,
                        radiusM = radius3D,
                        strokeSize = paint.sizeOf(paint.tool),
                        sizePreview = sizePreview && (paint.tool == PaintTool.BRUSH || paint.tool == PaintTool.LIGHT),
                        brightness = paint.brightness,
                        input = input3D,
                        effects = effects.takeIf { effectsMode },
                        onSetFront = onSetFront,
                        pathOverlay = pathOverlay,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    InteractiveMap(
                        geometry = geometry,
                        photo = state.mapPhoto.takeIf { paint.showPhoto },
                        colors = colors,
                        tool = paint.tool,
                        strokeSize = paint.sizeOf(paint.tool),
                        sizePreview = sizePreview && (paint.tool == PaintTool.BRUSH || paint.tool == PaintTool.LIGHT),
                        brightness = paint.brightness,
                        input = input,
                        effects = effects.takeIf { effectsMode },
                        has3D = geometry3D != null,
                        pathOverlay = pathOverlay,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (geometry3D != null && input3D != null) {
                    // 2D / 3D view switch
                    Row(Modifier.align(Alignment.TopStart).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilterChip(selected = !show3D, onClick = { onView3D(false) }, label = { Text("2D") })
                        FilterChip(selected = show3D, onClick = { onView3D(true) }, label = { Text("3D") })
                    }
                }
                state.pattern?.let { p ->
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                        modifier = Modifier.align(Alignment.TopCenter).padding(8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 14.dp)) {
                            Text("${p.label} running", style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = onResume) { Text("Stop") }
                        }
                    }
                }
                if (state.mapPhoto != null && !show3D) {
                    FilterChip(
                        selected = paint.showPhoto,
                        onClick = { onShowPhoto(!paint.showPhoto) },
                        label = { Text("Photo") },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
                    )
                }
            }

            if (effectsMode) {
                EffectsPanel(
                    effects = effects,
                    brightness = paint.brightness,
                    onEffect = onEffect,
                    onParams = onEffectParams,
                    onReset = onResetEffect,
                    onBrightness = onBrightness,
                    has3D = geometry3D != null,
                    onCentre = onCentre3D,
                    paths = paths,
                    pathActions = pathActions,
                    presets = presets,
                    presetActions = presetActions,
                    music = music,
                    musicActions = musicActions,
                    colors = savedColors,
                    colorActions = colorActions,
                )
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                return@Column
            }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                // the 3D view has a "View" tool: one finger turns it
                val n = PaintTool.entries.size + if (show3D) 1 else 0
                if (show3D) {
                    SegmentedButton(
                        selected = paint.orbit3D,
                        onClick = { onOrbit3D(true) },
                        shape = SegmentedButtonDefaults.itemShape(0, n),
                        icon = {},
                        label = { Text("View") },
                    )
                }
                PaintTool.entries.forEachIndexed { i, t ->
                    SegmentedButton(
                        selected = paint.tool == t && !(show3D && paint.orbit3D),
                        onClick = { onTool(t) },
                        shape = SegmentedButtonDefaults.itemShape(i + n - PaintTool.entries.size, n),
                        icon = {},
                        label = { Text(t.label) },
                    )
                }
            }
            val sizeTool = (paint.tool == PaintTool.BRUSH || paint.tool == PaintTool.LIGHT) && !(show3D && paint.orbit3D)
            if (sizeTool) {
                val size = paint.sizeOf(paint.tool)
                val metric = show3D
                LabeledSlider(
                    "Size",
                    StrokeSize.toSlider(size),
                    {
                        onStrokeSize(StrokeSize.fromSlider(it))
                        sizeChanges++
                    },
                    0f..1f,
                    if (metric) "%.0f cm".format(radius3D * 100) else "%.1f×".format(size),
                )
            }
            if (show3D && paint.tool == PaintTool.BRUSH && !paint.orbit3D) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Reach", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(88.dp))
                    BrushMode3D.entries.forEach { m ->
                        FilterChip(selected = paint.brushMode3D == m, onClick = { onBrushMode3D(m) }, label = { Text(m.label) })
                    }
                }
            }
            Text(
                if (show3D) hint3D(paint) else hint(paint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ColorChoice(
                selected = paint.color,
                recent = savedColors.recent,
                onPick = onColor,
                onCustom = { c -> colorActions?.picked(c); onColor(c) },
                actions = colorActions,
            ) {
                Swatch(selected = paint.color == Palette.OFF, onClick = { onColor(Palette.OFF) }, size = 36) {
                    // eraser: an off LED with a slash
                    Canvas(Modifier.fillMaxSize()) {
                        drawCircle(Color(0xFF2A2A2F))
                        drawCircle(Color(0xFF6A665F), style = Stroke(1.5.dp.toPx()))
                        val d = size.minDimension * 0.28f
                        drawLine(Color(0xFFB4AFA8), Offset(center.x - d, center.y + d), Offset(center.x + d, center.y - d), 2.dp.toPx())
                    }
                }
            }
            BrightnessRow(paint.brightness, onBrightness)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                OutlinedButton(onClick = onFill, modifier = Modifier.weight(1f)) { Text("Fill all") }
                OutlinedButton(onClick = onClear, modifier = Modifier.weight(1f)) { Text("Clear all") }
                if (canCalibrate) OutlinedButton(onClick = onCalibrate, modifier = Modifier.weight(1f)) { Text("Recalibrate", maxLines = 1) }
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

private fun hint3D(paint: PaintUiState): String = when {
    paint.orbit3D -> "Drag to turn the model, pinch to zoom. \"Set as front\" makes the current side the room's front."
    paint.tool == PaintTool.BRUSH && paint.brushMode3D == BrushMode3D.THROUGH ->
        "Drag over the LEDs: the one under your finger and all within the sphere around it are painted, also strips behind. Two fingers turn."
    paint.tool == PaintTool.BRUSH -> "Drag over the LEDs: what you see under the disc is painted, not the strips hidden behind it. Two fingers turn."
    paint.tool == PaintTool.TAP -> "Tap an LED to switch it on or off. Two fingers turn."
    else -> "Swipe over the strip: the LEDs you see under your finger light up and fade out behind it. Two fingers turn."
}

private fun hint(paint: PaintUiState): String = when (paint.tool) {
    PaintTool.BRUSH -> "Drag over the LEDs to paint them. Two fingers zoom and move the map."
    PaintTool.TAP -> "Tap an LED to switch it on or off."
    PaintTool.LIGHT -> "Swipe over the strip: the LEDs under your finger light up and fade out behind it. Nothing is painted."
}

@Composable
internal fun BrightnessRow(brightness: Float, onBrightness: (Float) -> Unit) {
    LabeledSlider("Brightness", brightness, onBrightness, 0.05f..1f, "${(brightness * 100).roundToInt()} %")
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
 * The strips stopped following what we stream (painting, effect, test pattern): [reason] (which
 * device, no answer or left realtime mode). The stream goes on, so they follow again by themselves
 * once they are back; "Reconnect" opens the view again.
 */
@Composable
private fun LinkLostBar(reason: String, onReconnect: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(false)
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text("Lost connection to the strip – reconnecting…", style = MaterialTheme.typography.titleSmall, color = OfflineRed)
            Text(reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onReconnect) { Text("Reconnect") }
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
    /** The room has a 3D map (a direction set in space is drawn as seen from the front). */
    has3D: Boolean = false,
    /** The Path effect's path, drawn (and edited) on the map. */
    pathOverlay: PathOverlay? = null,
    modifier: Modifier = Modifier,
) {
    val space = remember(geometry) { EffectSpace.of(geometry) }
    val currentSpace by rememberUpdatedState(space)
    val currentPath by rememberUpdatedState(pathOverlay)
    /** A path point being dragged: its index and where the finger is. */
    var drag by remember { mutableStateOf<Pair<Int, Offset>?>(null) }
    val currentEffects by rememberUpdatedState(effects)
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    // one state object for the whole lifetime: the gesture handler below keeps a reference to it
    var viewport by remember { mutableStateOf<Viewport?>(null) }
    LaunchedEffect(geometry, viewSize) {
        viewport = viewSize.takeIf { it != IntSize.Zero }?.let { Viewport(geometry.bounds, it.width.toFloat(), it.height.toFloat()) }
    }
    var finger by remember { mutableStateOf<Offset?>(null) }
    val image: ImageBitmap? = remember(photo) { photo?.asImageBitmap() }
    val currentTool by rememberUpdatedState(tool)
    val currentSize by rememberUpdatedState(strokeSize)
    val currentInput by rememberUpdatedState(input)
    val currentGeometry by rememberUpdatedState(geometry)

    Box(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF0A0A0C))
            .onSizeChanged { viewSize = it }
            .pointerInput(Unit) {
                fun vp() = viewport
                fun strokeRadius(v: Viewport): Float =
                    v.toMapDistance(strokeRadiusPx(currentTool, currentSize, currentGeometry.spacing * v.scale, density))
                fun hitRadius(v: Viewport): Float =
                    v.toMapDistance(max(1.0f * currentGeometry.spacing * v.scale, 22.dp.toPx()))
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val t = currentTool
                    val fx = currentEffects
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
                                    viewport = viewport?.zoomedBy(event.calculateZoom(), c.x, c.y)?.pannedBy(event.calculatePan().x, event.calculatePan().y)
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
                        finger = down.position.takeIf { fx == null }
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
                                viewport = viewport?.zoomedBy(zoom, c.x, c.y)?.pannedBy(pan.x, pan.y)
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                            continue
                        }
                        val change = event.changes.first { it.pressed }
                        val pos = change.position
                        if ((pos - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                        if (pos != last) stroke(last, pos)
                        last = pos
                        if (fx == null) finger = pos
                        change.consume()
                    }
                    finger = null
                    if (t == PaintTool.LIGHT) currentInput.lightEnd()
                    if (!transform && !moved) {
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
            effects?.let { drawEffectOverlay(it, space, v, has3D) }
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
            if (effects == null && (tool == PaintTool.BRUSH || tool == PaintTool.LIGHT)) {
                val r = strokeRadiusPx(tool, strokeSize, geometry.spacing * v.scale, density)
                finger?.let { f -> drawCircle(Color.White.copy(alpha = 0.25f), radius = r, center = f, style = Stroke(1.dp.toPx())) }
                if (sizePreview && finger == null) {
                    val c = Offset(size.width / 2f, size.height / 2f)
                    drawCircle(Amber.copy(alpha = 0.12f), radius = r, center = c)
                    drawCircle(Amber.copy(alpha = 0.8f), radius = r, center = c, style = Stroke(1.5.dp.toPx()))
                }
            }
        }
        if (viewport?.isFitted == false) {
            FilterChip(
                selected = false,
                onClick = { viewport = viewport?.let { Viewport(geometry.bounds, it.viewWidth, it.viewHeight) } },
                label = { Text("Fit") },
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
            )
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
