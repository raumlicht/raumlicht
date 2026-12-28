package de.soerface.raumlicht.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.R
import de.soerface.raumlicht.calibration.LedMap
import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.EffectParams
import de.soerface.raumlicht.effects.EffectSpace
import de.soerface.raumlicht.map.MapGeometry
import de.soerface.raumlicht.map.MapGeometry3D
import de.soerface.raumlicht.map.PaintTool
import de.soerface.raumlicht.map.StrokeSize
import de.soerface.raumlicht.ui.BrushMode3D
import de.soerface.raumlicht.ui.DeviceUiState
import de.soerface.raumlicht.ui.EffectsUiState
import de.soerface.raumlicht.ui.MapMode
import de.soerface.raumlicht.ui.Palette
import de.soerface.raumlicht.ui.PaintUiState
import de.soerface.raumlicht.ui.PathUiState
import de.soerface.raumlicht.ui.Session
import de.soerface.raumlicht.ui.common.StatusBanner
import de.soerface.raumlicht.ui.common.rememberBannerState
import de.soerface.raumlicht.ui.common.labelRes
import de.soerface.raumlicht.ui.common.BannerKind
import de.soerface.raumlicht.ui.test.TestPattern
import de.soerface.raumlicht.ui.theme.Amber
import de.soerface.raumlicht.ui.theme.RlIcons
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** The four parts of an open room (bottom navigation). Paint and Effects share the map. */
enum class RoomTab { PAINT, EFFECTS, SCENES, SETUP }

/**
 * An open room: the map (or the scenes / setup page) with a bottom navigation, a top bar with the
 * strip choice, power and a short menu. See issue #7 for the design.
 */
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
    onBack: () -> Unit = onDisconnect,
    onMap3D: () -> Unit = {},
    /** The 3D calibration walk (continues the saved 3D map's views). */
    onCalibrate3D: () -> Unit = onMap3D,
    onRoom: () -> Unit = {},
    /** Whole room (null) or one strip of it. */
    onView: (String?) -> Unit = {},
    /** "Try again" when the room asks for its WLED access point differently ([Session.apRetry]). */
    onRetryAp: () -> Unit = {},
    onBlink: (String) -> Unit = {},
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
    /** The live stream's diagnostics in words ("Connection & diagnostics"), null: no such entry. */
    diagnostics: (() -> String)? = null,
    /** "Save on WLED" (see [WledGifDialog]). */
    onSaveOnWled: (() -> Unit)? = null,
) {
    var showDiagnostics by remember { mutableStateOf(false) }
    if (showDiagnostics && diagnostics != null) {
        de.soerface.raumlicht.ui.common.StreamDiagnosticsDialog(diagnostics) { showDiagnostics = false }
    }
    val show3D = geometry3D != null && input3D != null && (paint.view3D ?: true)
    val session = state.session
    var tab by rememberSaveable { mutableStateOf(if (effects.mode == MapMode.EFFECTS) RoomTab.EFFECTS else RoomTab.PAINT) }
    // the mode follows the tab; Scenes and Setup leave it as it is (an effect keeps playing)
    val select: (RoomTab) -> Unit = { t ->
        tab = t
        when (t) {
            RoomTab.PAINT -> if (effects.mode != MapMode.PAINT) onMode(MapMode.PAINT)
            RoomTab.EFFECTS -> if (effects.mode != MapMode.EFFECTS) onMode(MapMode.EFFECTS)
            else -> {}
        }
    }
    // a scene applied from the Scenes tab switches the room to effects: follow it when going back to the map
    LaunchedEffect(effects.mode) {
        if (tab == RoomTab.PAINT && effects.mode == MapMode.EFFECTS) tab = RoomTab.EFFECTS
        if (tab == RoomTab.EFFECTS && effects.mode == MapMode.PAINT) tab = RoomTab.PAINT
    }

    Scaffold(
        topBar = {
            RoomTopBar(
                state = state,
                ledCount = map?.ledCount ?: geometry.size,
                onBack = onBack,
                onView = onView,
                onPower = onPower,
                onPattern = onPattern,
                onDisconnect = onDisconnect,
                onDiagnostics = diagnostics?.let { { showDiagnostics = true } },
                diagnostics = diagnostics,
            )
        },
        bottomBar = {
            NavigationBar {
                RoomTab.entries.forEach { t ->
                    val (icon, label) = when (t) {
                        RoomTab.PAINT -> RlIcons.Brush to R.string.tab_paint
                        RoomTab.EFFECTS -> RlIcons.Effects to R.string.tab_effects
                        RoomTab.SCENES -> RlIcons.Scenes to R.string.tab_scenes
                        RoomTab.SETUP -> RlIcons.Tune to R.string.tab_setup
                    }
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { select(t) },
                        icon = { Icon(icon, contentDescription = null) },
                        label = { Text(stringResource(label)) },
                    )
                }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (session != null) {
                val offline = session.offline
                // both banners can be swiped away until what they report changes (BannerDismissal)
                val offlineBanner = rememberBannerState(offline.map { it.deviceId }.toSet().ifEmpty { null })
                val linkBanner = rememberBannerState(if (linkLost != null) session.soloDeviceId ?: ALL_STRIPS else null)
                if (offlineBanner.visible) {
                    val names = offline.joinToString { it.label }
                    val otherOnAp = offline.any { de.soerface.raumlicht.wled.DeviceIdentity.otherName(it.error) != null }
                    StatusBanner(
                        kind = BannerKind.WARNING,
                        icon = RlIcons.Wifi,
                        title = if (offline.size == 1) stringResource(R.string.room_strip_offline, names) else stringResource(R.string.room_strips_offline, names),
                        text = listOfNotNull(
                            // another WLED answers on the access point of a strip (wled/DeviceIdentity): nothing is sent to it
                            offline.mapNotNull { de.soerface.raumlicht.wled.DeviceIdentity.otherName(it.error) }.distinct().takeIf { it.isNotEmpty() }
                                ?.let { stringResource(R.string.err_ap_other_device, it.joinToString()) + "." },
                            // the room asked for its AP several times and another WLED still answers: the user decides
                            if (session.apGaveUp && otherOnAp) stringResource(R.string.room_ap_gave_up, de.soerface.raumlicht.discovery.WledAp.MAX_WRONG_AP_TRIES) else null,
                            // the saved BSSID of the strips' AP was not found: "Try again" asks by name
                            if (session.apBssidMissed) stringResource(R.string.room_ap_bssid_missed) else null,
                            // a strip on its own access point (WLED-AP) the phone is not connected to
                            if (offline.any { it.error?.contains(de.soerface.raumlicht.discovery.WledAp.NOT_CONNECTED) == true }) stringResource(R.string.room_ap_offline) else null,
                            if (offline.size < session.devices.size) stringResource(R.string.room_others_keep_playing) else null,
                        ).joinToString(" ").ifEmpty { null },
                        action = stringResource(R.string.action_try_again),
                        onAction = { if (session.apRetry) onRetryAp() else onView(session.soloDeviceId) },
                        onDismiss = offlineBanner.dismiss,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
                if (linkLost != null && linkBanner.visible) {
                    StatusBanner(
                        kind = BannerKind.ERROR,
                        icon = RlIcons.Wifi,
                        title = stringResource(R.string.room_link_lost),
                        text = linkLost,
                        action = stringResource(R.string.action_reconnect),
                        onAction = { onView(session.soloDeviceId) },
                        onDismiss = linkBanner.dismiss,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            }
            when (tab) {
                RoomTab.PAINT, RoomTab.EFFECTS -> MapAndControls(
                    state = state, geometry = geometry, paint = paint, effects = effects, colors = colors, input = input,
                    effectsMode = tab == RoomTab.EFFECTS, show3D = show3D, geometry3D = geometry3D, space = space, input3D = input3D,
                    radius3D = radius3D, onView3D = onView3D, onOrbit3D = onOrbit3D, onBrushMode3D = onBrushMode3D, onSetFront = onSetFront,
                    onCentre3D = onCentre3D, onEffect = onEffect, onEffectParams = onEffectParams, onResetEffect = onResetEffect,
                    onTool = onTool, onStrokeSize = onStrokeSize, onColor = onColor, onBrightness = onBrightness,
                    onShowPhoto = onShowPhoto, onFill = onFill, onClear = onClear, onResume = onResume,
                    paths = paths, pathActions = pathActions, presets = presets, presetActions = presetActions,
                    music = music, musicActions = musicActions, savedColors = savedColors, colorActions = colorActions,
                    onScenes = { select(RoomTab.SCENES) },
                    onSaveOnWled = onSaveOnWled,
                    modifier = Modifier.weight(1f),
                )
                RoomTab.SCENES -> ScenesPage(
                    state = presets,
                    actions = presetActions,
                    effectLabel = stringResource(effects.kind.labelRes()),
                    onShowEffects = { select(RoomTab.EFFECTS) },
                    modifier = Modifier.weight(1f),
                )
                RoomTab.SETUP -> RoomSetupPage(
                    state = state,
                    map = map,
                    canCalibrate = canCalibrate,
                    showPhoto = paint.showPhoto,
                    colorCorrection = colorCorrection,
                    onBlink = onBlink,
                    onRoom = onRoom,
                    onTests = onTests,
                    onCalibrate = onCalibrate,
                    onMap3D = onMap3D,
                    onCalibrate3D = onCalibrate3D,
                    onPattern = onPattern,
                    onShowPhoto = onShowPhoto,
                    onColorCorrection = onColorCorrection,
                    modifier = Modifier.weight(1f),
                )
            }
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
            }
        }
    }
}

/** Back, the room's name with the strip choice under it, power, and the short menu. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoomTopBar(
    state: DeviceUiState,
    ledCount: Int,
    onBack: () -> Unit,
    onView: (String?) -> Unit,
    onPower: (Boolean) -> Unit,
    onPattern: (TestPattern?) -> Unit,
    onDisconnect: () -> Unit,
    onDiagnostics: (() -> Unit)? = null,
    diagnostics: (() -> String)? = null,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val session = state.session
    var menu by remember { mutableStateOf(false) }
    var patterns by remember { mutableStateOf(false) }
    var strips by remember { mutableStateOf(false) }
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onBack) { Icon(RlIcons.Back, contentDescription = stringResource(R.string.action_back)) }
        },
        title = {
            Column {
                Text(roomTitle(session), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
                val many = (session?.roomDevices?.size ?: 0) > 1
                Box {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = if (many) Modifier.clickable { strips = true } else Modifier,
                    ) {
                        if (many) {
                            val solo = session?.roomDevices?.firstOrNull { it.id == session.soloDeviceId }
                            Text(
                                solo?.let { stringResource(R.string.room_only_strip, it.label) } ?: stringResource(R.string.room_all_strips),
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Icon(RlIcons.ExpandMore, contentDescription = stringResource(R.string.room_choose_strips), modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            stringResource(R.string.leds_count, ledCount) + if (session?.demo == true) " · " + stringResource(R.string.demo) else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (session != null) DropdownMenu(expanded = strips, onDismissRequest = { strips = false }) {
                        StripChoice(stringResource(R.string.room_all_strips), session.soloDeviceId == null) { strips = false; if (session.soloDeviceId != null) onView(null) }
                        session.roomDevices.forEach { d ->
                            StripChoice(stringResource(R.string.room_only_strip, d.label), session.soloDeviceId == d.id) { strips = false; if (session.soloDeviceId != d.id) onView(d.id) }
                        }
                    }
                }
            }
        },
        actions = {
            if (session?.on != null) {
                IconButton(onClick = { onPower(!session.on) }) {
                    Icon(
                        RlIcons.Power,
                        contentDescription = stringResource(if (session.on) R.string.action_switch_off else R.string.action_switch_on),
                        tint = if (session.on) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(RlIcons.More, contentDescription = stringResource(R.string.action_more)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false; patterns = false }) {
                    if (!patterns) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.menu_test_pattern)) },
                            leadingIcon = { Icon(RlIcons.Bulb, null) },
                            trailingIcon = { Icon(RlIcons.ChevronRight, null) },
                            onClick = { patterns = true },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.menu_back_to_wled)) },
                            leadingIcon = { Icon(RlIcons.Undo, null) },
                            onClick = { menu = false; onPattern(null) },
                        )
                        if (onDiagnostics != null) DropdownMenuItem(
                            text = { Text(stringResource(R.string.diag_title)) },
                            leadingIcon = { Icon(RlIcons.Info, null) },
                            onClick = { menu = false; onDiagnostics() },
                        )
                        if (de.soerface.raumlicht.ui.common.LogExport.available) DropdownMenuItem(
                            text = { Text(stringResource(R.string.log_export)) },
                            leadingIcon = { Icon(RlIcons.Share, null) },
                            onClick = { menu = false; de.soerface.raumlicht.ui.common.LogExport.share(context, diagnostics?.invoke()) },
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.menu_close_room)) },
                            leadingIcon = { Icon(RlIcons.Close, null) },
                            onClick = { menu = false; onDisconnect() },
                        )
                    } else {
                        listOf(TestPattern.RAINBOW, TestPattern.CHASE, TestPattern.WHITE).forEach { p ->
                            DropdownMenuItem(
                                text = { Text(stringResource(p.labelRes())) },
                                leadingIcon = { if (state.pattern == p) Icon(RlIcons.Check, null, tint = Amber) else Spacer(Modifier.size(24.dp)) },
                                onClick = { menu = false; patterns = false; onPattern(p) },
                            )
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun StripChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, color = if (selected) Amber else MaterialTheme.colorScheme.onSurface) },
        leadingIcon = { if (selected) Icon(RlIcons.Check, null, tint = Amber) else Spacer(Modifier.size(24.dp)) },
        onClick = onClick,
    )
}

@Composable
private fun roomTitle(session: Session?): String =
    (if (session?.demo == true && session.soloDeviceId == null) de.soerface.raumlicht.ui.rooms.demoRoomName(session.roomId) else null)
        ?: (if (session != null && (session.devices.size > 1 || session.soloDeviceId != null)) session.label else null)
        ?: session?.info?.name?.ifEmpty { null } ?: stringResource(R.string.room_default_title)

/** Key of the link-lost banner while all strips are shown (not one on its own). */
private const val ALL_STRIPS = "all"

/** Share of the height the pinned map gets in the Effects tab; the scrolling effects column takes the rest. */
private const val EFFECTS_MAP_WEIGHT = 0.42f

/** The map (2D or 3D) and, under it, the paint tools or the effects. */
@Composable
private fun MapAndControls(
    state: DeviceUiState,
    geometry: MapGeometry,
    paint: PaintUiState,
    effects: EffectsUiState,
    colors: IntArray?,
    input: MapInput,
    effectsMode: Boolean,
    show3D: Boolean,
    geometry3D: MapGeometry3D?,
    space: EffectSpace?,
    input3D: Map3DInput?,
    radius3D: Float,
    onView3D: (Boolean) -> Unit,
    onOrbit3D: (Boolean) -> Unit,
    onBrushMode3D: (BrushMode3D) -> Unit,
    onSetFront: (Double) -> Unit,
    onCentre3D: () -> Unit,
    onEffect: (EffectKind) -> Unit,
    onEffectParams: ((EffectParams) -> EffectParams) -> Unit,
    onResetEffect: () -> Unit,
    onTool: (PaintTool) -> Unit,
    onStrokeSize: (Float) -> Unit,
    onColor: (Int) -> Unit,
    onBrightness: (Float) -> Unit,
    onShowPhoto: (Boolean) -> Unit,
    onFill: () -> Unit,
    onClear: () -> Unit,
    onResume: () -> Unit,
    paths: PathUiState?,
    pathActions: PathActions?,
    presets: de.soerface.raumlicht.ui.PresetsUiState?,
    presetActions: PresetActions?,
    music: de.soerface.raumlicht.ui.MusicUiState?,
    musicActions: MusicActions?,
    savedColors: de.soerface.raumlicht.effects.SavedColors,
    colorActions: ColorActions?,
    onScenes: () -> Unit,
    onSaveOnWled: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    // the stroke size circle shows on the map for a moment after the slider moved
    var sizeChanges by remember { mutableIntStateOf(0) }
    var sizePreview by remember { mutableStateOf(false) }
    LaunchedEffect(sizeChanges) {
        if (sizeChanges == 0) return@LaunchedEffect
        sizePreview = true
        delay(1_200)
        sizePreview = false
    }
    // the gesture hint shows for a few seconds after the tool (or view) changed, then gets out of the way
    var hintVisible by remember { mutableStateOf(true) }
    LaunchedEffect(paint.tool, paint.orbit3D, show3D, effectsMode, effects.kind) {
        hintVisible = true
        delay(5_000)
        hintVisible = false
    }
    var canvasMenu by remember { mutableStateOf(false) }
    val session = state.session
    val addressing = session?.addressing
    val pathOverlay = if (effectsMode && effects.kind == EffectKind.PATH && paths != null && addressing != null) {
        remember(paths, addressing, space) { PathOverlay.of(paths.current, addressing, paths.selectedPoint, paths.editing, space) }
    } else null
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Effects: the map is pinned at a fixed share of the height (it never changes with the
        // settings or the scrolling under it); Paint: it takes what the tools leave
        Box(
            Modifier
                .fillMaxWidth()
                .weight(if (effectsMode) EFFECTS_MAP_WEIGHT else 1f)
                .padding(horizontal = 12.dp),
        ) {
            if (show3D) {
                InteractiveMap3D(
                    geometry = geometry3D!!,
                    space = space,
                    colors = colors,
                    tool = paint.tool,
                    orbit = paint.orbit3D,
                    brushMode = paint.brushMode3D,
                    radiusM = radius3D,
                    strokeSize = paint.sizeOf(paint.tool),
                    sizePreview = sizePreview && (paint.tool == PaintTool.BRUSH || paint.tool == PaintTool.LIGHT),
                    brightness = paint.brightness,
                    input = input3D!!,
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
                    pathOverlay = pathOverlay,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            // top right: what runs on the strip instead of the map, or the paint menu
            Row(Modifier.align(Alignment.TopEnd).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                state.pattern?.let { p ->
                    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 14.dp)) {
                            Text(stringResource(R.string.pattern_running, stringResource(p.labelRes())), style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = onResume) { Text(stringResource(R.string.action_stop)) }
                        }
                    }
                }
                if (!effectsMode) {
                    Box {
                        CanvasButton(RlIcons.More, stringResource(R.string.paint_menu)) { canvasMenu = true }
                        DropdownMenu(expanded = canvasMenu, onDismissRequest = { canvasMenu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.paint_fill_all)) }, leadingIcon = { Icon(RlIcons.Fill, null) }, onClick = { canvasMenu = false; onFill() })
                            DropdownMenuItem(text = { Text(stringResource(R.string.paint_clear_all)) }, leadingIcon = { Icon(RlIcons.Eraser, null) }, onClick = { canvasMenu = false; onClear() })
                        }
                    }
                }
            }
            // bottom: the gesture hint (for a moment) and the 2D / 3D switch
            Row(
                Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(6.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.weight(1f)) {
                    if (hintVisible) {
                        val hint = if (effectsMode) effectHint(effects.kind, show3D) else if (show3D) hint3D(paint) else hint(paint)
                        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.9f)) {
                            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                        }
                    }
                }
                if (geometry3D != null && input3D != null) {
                    FilterChip(selected = !show3D, onClick = { onView3D(false) }, label = { Text("2D") })
                    FilterChip(selected = show3D, onClick = { onView3D(true) }, label = { Text("3D") })
                }
            }
        }

        if (effectsMode) {
            EffectsQuickPanel(
                effects = effects,
                brightness = paint.brightness,
                onEffect = onEffect,
                onParams = onEffectParams,
                onReset = onResetEffect,
                onBrightness = onBrightness,
                has3D = show3D,
                roomHas3D = geometry3D != null,
                onCentre = onCentre3D,
                paths = paths,
                pathActions = pathActions,
                presets = presets,
                presetActions = presetActions,
                music = music,
                musicActions = musicActions,
                colors = savedColors,
                colorActions = colorActions,
                onScenes = onScenes,
                onSaveOnWled = onSaveOnWled,
                saveOnWledProblem = state.session?.let(::saveOnWledProblem),
                modifier = Modifier.weight(1f - EFFECTS_MAP_WEIGHT).padding(horizontal = 12.dp),
            )
        } else {
            PaintControls(
                paint = paint,
                show3D = show3D,
                radius3D = radius3D,
                savedColors = savedColors,
                colorActions = colorActions,
                onTool = onTool,
                onOrbit3D = onOrbit3D,
                onStrokeSize = { onStrokeSize(it); sizeChanges++ },
                onBrushMode3D = onBrushMode3D,
                onColor = onColor,
                onBrightness = onBrightness,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }
    }
}

@Composable
private fun CanvasButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.9f)) {
        IconButton(onClick = onClick) { Icon(icon, contentDescription = description) }
    }
}

/** Tools (with icons), colours, brightness and, for Brush and Light, the size. */
@Composable
private fun PaintControls(
    paint: PaintUiState,
    show3D: Boolean,
    radius3D: Float,
    savedColors: de.soerface.raumlicht.effects.SavedColors,
    colorActions: ColorActions?,
    onTool: (PaintTool) -> Unit,
    onOrbit3D: (Boolean) -> Unit,
    onStrokeSize: (Float) -> Unit,
    onBrushMode3D: (BrushMode3D) -> Unit,
    onColor: (Int) -> Unit,
    onBrightness: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            // the 3D view has a "View" tool: one finger turns it
            val n = PaintTool.entries.size + if (show3D) 1 else 0
            if (show3D) {
                SegmentedButton(
                    selected = paint.orbit3D,
                    onClick = { onOrbit3D(true) },
                    shape = SegmentedButtonDefaults.itemShape(0, n),
                    icon = { Icon(RlIcons.Cube, null, Modifier.size(18.dp)) },
                    label = { Text(stringResource(R.string.tool_view), maxLines = 1) },
                )
            }
            PaintTool.entries.forEachIndexed { i, t ->
                SegmentedButton(
                    selected = paint.tool == t && !(show3D && paint.orbit3D),
                    onClick = { onTool(t) },
                    shape = SegmentedButtonDefaults.itemShape(i + n - PaintTool.entries.size, n),
                    icon = { Icon(t.icon(), null, Modifier.size(18.dp)) },
                    label = { Text(stringResource(t.labelRes()), maxLines = 1) },
                )
            }
        }
        ColorChoice(
            selected = paint.color,
            recent = savedColors.recent,
            onPick = onColor,
            onCustom = { c -> colorActions?.picked(c); onColor(c) },
            actions = colorActions,
        ) {
            Swatch(selected = paint.color == Palette.OFF, onClick = { onColor(Palette.OFF) }, size = 40) {
                Icon(RlIcons.Eraser, contentDescription = stringResource(R.string.paint_eraser), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(5.dp))
            }
        }
        val sizeTool = (paint.tool == PaintTool.BRUSH || paint.tool == PaintTool.LIGHT) && !(show3D && paint.orbit3D)
        if (sizeTool) {
            val size = paint.sizeOf(paint.tool)
            LabeledSlider(
                stringResource(R.string.paint_size),
                StrokeSize.toSlider(size),
                onStrokeSize.let { f -> { v: Float -> f(StrokeSize.fromSlider(v)) } },
                0f..1f,
                if (show3D) "%.0f cm".format(radius3D * 100) else "%.1f×".format(size),
            )
        }
        if (show3D && paint.tool == PaintTool.BRUSH && !paint.orbit3D) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.paint_reach), style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(84.dp))
                BrushMode3D.entries.forEach { m ->
                    FilterChip(selected = paint.brushMode3D == m, onClick = { onBrushMode3D(m) }, label = { Text(stringResource(m.labelRes())) })
                }
            }
        }
        BrightnessRow(paint.brightness, onBrightness)
    }
}

private fun PaintTool.icon(): ImageVector = when (this) {
    PaintTool.BRUSH -> RlIcons.Brush
    PaintTool.TAP -> RlIcons.Tap
    PaintTool.LIGHT -> RlIcons.Light
}

@Composable
private fun hint3D(paint: PaintUiState): String = stringResource(
    when {
        paint.orbit3D -> R.string.hint3d_view
        paint.tool == PaintTool.BRUSH && paint.brushMode3D == BrushMode3D.THROUGH -> R.string.hint3d_brush_through
        paint.tool == PaintTool.BRUSH -> R.string.hint3d_brush
        paint.tool == PaintTool.TAP -> R.string.hint3d_tap
        else -> R.string.hint3d_light
    },
)

@Composable
private fun hint(paint: PaintUiState): String = stringResource(
    when (paint.tool) {
        PaintTool.BRUSH -> R.string.hint_brush
        PaintTool.TAP -> R.string.hint_tap
        PaintTool.LIGHT -> R.string.hint_light
    },
)

@Composable
private fun effectHint(kind: EffectKind, show3D: Boolean): String = stringResource(
    when {
        kind == EffectKind.PATH -> R.string.hint_fx_path
        kind.usesDirection && show3D -> R.string.hint_fx_direction_3d
        kind.usesDirection -> R.string.hint_fx_direction
        kind.usesOrigin -> R.string.hint_fx_origin
        show3D -> R.string.hint3d_view
        else -> R.string.hint_fx_watch
    },
)

@Composable
internal fun BrightnessRow(brightness: Float, onBrightness: (Float) -> Unit) {
    LabeledSlider(stringResource(R.string.brightness), brightness, onBrightness, 0.05f..1f, "${(brightness * 100).roundToInt()} %")
}
