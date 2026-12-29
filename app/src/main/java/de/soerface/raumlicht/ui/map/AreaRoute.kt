package de.soerface.raumlicht.ui.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.soerface.raumlicht.R
import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.map.MapGeometry3D
import de.soerface.raumlicht.map.OrbitCamera
import de.soerface.raumlicht.map.PaintTool
import de.soerface.raumlicht.map.Viewport
import de.soerface.raumlicht.rooms.Room
import de.soerface.raumlicht.rooms.RoomOpening
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.ui.LocalNetworkPermission
import de.soerface.raumlicht.ui.MapMode
import de.soerface.raumlicht.ui.common.BannerKind
import de.soerface.raumlicht.ui.common.StatusBanner
import de.soerface.raumlicht.ui.common.friendlyError
import de.soerface.raumlicht.ui.common.labelRes
import de.soerface.raumlicht.ui.rooms.RoomsViewModel
import de.soerface.raumlicht.ui.rooms.roomLabel
import de.soerface.raumlicht.ui.theme.RlIcons

/** The ViewModel's calls behind the maps, the effects, the scenes and the paths. */
private class AreaActions(vm: DeviceViewModel) {
    val colors = object : ColorActions {
        override fun picked(rgb: Int) = vm.colorPicked(rgb)
        override fun savePalette(p: de.soerface.raumlicht.effects.CustomPalette) = vm.savePalette(p)
        override fun deletePalette(id: String) = vm.deletePalette(id)
        override fun replaceRecent(old: Int, new: Int) = vm.replaceRecentColor(old, new)
        override fun deleteRecent(rgb: Int) = vm.deleteRecentColor(rgb)
    }

    val music = object : MusicActions {
        override fun setOn(on: Boolean) = vm.setMusic(on)
        override fun demoBeat(on: Boolean) = vm.setDemoBeat(on)
        override fun latency(ms: Int) = vm.setMusicLatency(ms)
        override fun flashTest(on: Boolean) = vm.setFlashTest(on)
    }

    val presets = object : PresetActions {
        override fun save(name: String?) = vm.savePreset(name)
        override fun apply(id: String) = vm.applyPreset(id)
        override fun update(id: String) = vm.updatePreset(id)
        override fun rename(id: String, name: String) = vm.renamePreset(id, name)
        override fun delete(id: String) = vm.deletePreset(id)
        override fun addToPlaylist(id: String) = vm.addToPlaylist(id)
        override fun removeFromPlaylist(index: Int) = vm.removeFromPlaylist(index)
        override fun move(index: Int, delta: Int) = vm.moveInPlaylist(index, delta)
        override fun seconds(index: Int, seconds: Float) = vm.setEntrySeconds(index, seconds)
        override fun shuffle(on: Boolean) = vm.setShuffle(on)
        override fun crossfade(seconds: Float) = vm.setCrossfade(seconds)
        override fun hold() = vm.toggleHold()
        override fun bars(bars: Int) = vm.setPlaylistBars(bars)
        override fun play(from: Int) = vm.playPlaylist(from)
        override fun next() = vm.nextInPlaylist()
        override fun stop() = vm.stopPlaylist()
    }

    val paths = object : PathActions {
        override fun select(id: String) = vm.selectPath(id)
        override fun create() = vm.newPath()
        override fun rename(name: String) = vm.renamePath(name)
        override fun delete() = vm.deletePath()
        override fun setEditing(on: Boolean) = vm.setPathEditing(on)
        override fun setClosed(closed: Boolean) = vm.setPathClosed(closed)
        override fun selectPoint(index: Int) = vm.pathSelectPoint(index)
        override fun deletePoint(index: Int) = vm.pathDeletePoint(index)
        override fun pointColor(color: Int) = vm.pathPointColor(color)
        override fun pointSpeed(speed: Float) = vm.pathPointSpeed(speed)
        override fun pointWidth(width: Float) = vm.pathPointWidth(width)
        override fun nudgeDepth(deltaM: Float) = vm.pathNudgeDepth(deltaM)
    }

    val flat = object : MapInput {
        override fun brush(x0: Float, y0: Float, x1: Float, y1: Float, radius: Float) = vm.brush(x0, y0, x1, y1, radius)
        override fun tap(x: Float, y: Float, hitRadius: Float) = vm.tap(x, y, hitRadius)
        override fun light(x0: Float, y0: Float, x1: Float, y1: Float, radius: Float) = vm.light(x0, y0, x1, y1, radius)
        override fun lightEnd() = vm.lightEnd()
        override fun effectTap(x: Float, y: Float) = vm.effectTap(x, y)
        override fun effectDrag(x0: Float, y0: Float, x1: Float, y1: Float, minLength: Float) =
            vm.effectDrag(x0, y0, x1, y1, minLength)
        override fun pathTap(x: Float, y: Float, hitRadius: Float) = vm.pathTapMap(x, y, hitRadius)
        override fun pathMove(index: Int, x: Float, y: Float, hitRadius: Float) = vm.pathMoveOnMap(index, x, y, hitRadius)
        override fun pathSelect(index: Int) = vm.pathSelectPoint(index)
        override fun pathDelete(index: Int) = vm.pathDeletePoint(index)
    }

    val space = object : Map3DInput {
        override fun brush(centers: IntArray) = vm.brush3D(centers)
        override fun paintLeds(indices: IntArray) = vm.paintLeds(indices)
        override fun tapLed(i: Int) = vm.tapLed(i)
        override fun light(indices: IntArray, intensities: FloatArray) = vm.light3D(indices, intensities)
        override fun lightEnd() = vm.lightEnd()
        override fun effectTapLed(i: Int) = vm.effectTapLed(i)
        override fun effectDirection(x: Float, y: Float, z: Float) = vm.effectDirection3D(x, y, z)
        override fun pathAddLed(led: Int) = vm.pathAddLed(led)
        override fun pathMoveToLed(index: Int, led: Int) = vm.pathMoveToLed(index, led)
        override fun pathAddFree(x: Float, y: Float, z: Float) = vm.pathAddFree3D(x, y, z)
        override fun pathMoveFree(index: Int, x: Float, y: Float, z: Float) = vm.pathMoveFree3D(index, x, y, z)
        override fun viewCamera(cam: de.soerface.raumlicht.map.OrbitCamera?) = vm.setViewCamera(cam)
        override fun pathSelect(index: Int) = vm.pathSelectPoint(index)
        override fun pathDelete(index: Int) = vm.pathDeletePoint(index)
    }
}

/**
 * The 2D area or ([in3D]) the 3D area: the same screen over the room's 2D or 3D map. Without an
 * open room it offers to connect the one used last, without a map to scan it.
 */
@Composable
fun AreaRoute(
    in3D: Boolean,
    viewModel: DeviceViewModel,
    roomsViewModel: RoomsViewModel,
    tab: AreaTab,
    onTab: (AreaTab) -> Unit,
    views: MapViews,
    /** Local network access was refused. */
    denied: Boolean,
    /** Opens a room (or one strip of it) in this area. */
    onOpen: (roomId: String, solo: String?) -> Unit,
    onNewRoom: () -> Unit,
    onEditRoom: (String) -> Unit,
    /** Scans this area's map of the open room. */
    onScan: (String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val data by roomsViewModel.rooms.collectAsStateWithLifecycle()
    val playing by de.soerface.raumlicht.playlist.PlaybackBridge.status.collectAsStateWithLifecycle()
    val linkLost by viewModel.linkLost.collectAsStateWithLifecycle()
    val effects by viewModel.effects.collectAsStateWithLifecycle()
    val paint by viewModel.paint.collectAsStateWithLifecycle()
    val geometry by viewModel.geometry.collectAsStateWithLifecycle()
    val geometry3D by viewModel.geometry3D.collectAsStateWithLifecycle()
    val rooms = data?.rooms.orEmpty()
    val session = state.session

    // the room whose name stands at the top: the open one, the one being opened, or the one used last
    val roomId = session?.roomId ?: state.openingRoomId ?: data?.currentRoomId
    val room = rooms.firstOrNull { it.id == roomId } ?: de.soerface.raumlicht.data.DemoRooms.all.firstOrNull { it.id == roomId } ?: rooms.firstOrNull()
    val title = room?.let { roomLabel(it, rooms.indexOf(it)) } ?: stringResource(R.string.room_default_title)
    LaunchedEffect(in3D, session?.id) {
        if (session == null) return@LaunchedEffect
        viewModel.setView3D(in3D)
        // the room's page changed its strips meanwhile: they count from now on
        val now = rooms.firstOrNull { it.id == session.roomId }?.devices ?: return@LaunchedEffect
        if (RoomOpening.changed(session.roomDevices, now, session.offline.map { it.deviceId }.toSet())) {
            onOpen(session.roomId, session.soloDeviceId?.takeIf { id -> now.any { it.id == id } })
        }
    }

    val hasMap = if (in3D) state.ledMap3D != null else state.ledMap != null || state.ledMap3D != null
    val painted by viewModel.painted.collectAsStateWithLifecycle()
    val topBar: @Composable () -> Unit = {
        AreaTopBar(
            title = title,
            session = session,
            ledCount = session?.addressing?.total ?: 0,
            playing = session != null && (playing != null || state.pattern != null),
            onPlay = when {
                session == null || !hasMap -> null
                tab == AreaTab.EFFECTS -> ({ if (effects.mode == MapMode.EFFECTS) viewModel.resumeMap() else viewModel.setMode(MapMode.EFFECTS) })
                tab == AreaTab.PAINT && painted -> viewModel::resumeMap
                else -> null
            },
            onStop = viewModel::stopOutput,
            onPower = viewModel::setOn,
            onView = { solo -> session?.let { onOpen(it.roomId, solo) } },
            others = rooms.filter { it.id != room?.id && it.devices.isNotEmpty() }.map { it to roomLabel(it, rooms.indexOf(it)) },
            onOpenRoom = { onOpen(it.id, null) },
            onEditRoom = room?.let { r -> { onEditRoom(r.id) } },
        )
    }

    if (session == null) {
        Scaffold(topBar = topBar) { padding -> NoSession(state.loading, state.error, denied, room, title, in3D, { onOpen(it, null) }, viewModel::disconnect, onNewRoom, onEditRoom, Modifier.padding(padding)) }
        return
    }
    if (!hasMap) {
        Scaffold(topBar = topBar) { padding ->
            Box(Modifier.padding(padding).fillMaxSize()) {
                val solo = !viewModel.canCalibrate
                AreaEmpty(
                    icon = if (in3D) RlIcons.Cube else RlIcons.Image,
                    title = stringResource(if (in3D) R.string.area_no_map_3d else R.string.area_no_map_2d),
                    text = stringResource(if (solo) R.string.setup_map_solo_hint else if (in3D) R.string.scan_what_3d else R.string.scan_what_2d),
                    action = stringResource(if (solo) R.string.room_all_strips else if (in3D) R.string.scan_3d else R.string.scan_2d),
                    actionIcon = if (solo) RlIcons.Strip else RlIcons.Camera,
                    onAction = { if (solo) onOpen(session.roomId, null) else onScan(session.roomId) },
                )
            }
        }
        return
    }
    val g = geometry ?: return
    val g3 = geometry3D
    val show3D = in3D && g3 != null

    val actions = remember(viewModel) { AreaActions(viewModel) }
    val colors by viewModel.mapColors.collectAsStateWithLifecycle()
    val preview by viewModel.preview.collectAsStateWithLifecycle()
    val space by viewModel.effectSpace.collectAsStateWithLifecycle()
    val paths by viewModel.paths.collectAsStateWithLifecycle()
    val presets by viewModel.presets.collectAsStateWithLifecycle()
    val music by viewModel.music.collectAsStateWithLifecycle()
    val savedColors by viewModel.colors.collectAsStateWithLifecycle()
    // while a test pattern runs the map shows its live colours, otherwise the painted state
    val shown: IntArray? = if (state.pattern != null) preview?.toIntArray() else colors
    // (a 3D map that no longer fits the strips shows as the 2D one: with that one's tools)
    val tools = paint.tools(show3D)
    val (sizePreview, sizeMoved) = rememberSizePreview()
    val sizeShown = sizePreview && !tools.move && tools.tool != PaintTool.TAP
    // in Scenes a finger only looks around: nothing there changes the scene or paints over it
    val move = tools.move || tab == AreaTab.SCENES
    val touchEffects = effects.takeIf { tab == AreaTab.EFFECTS }
    val pathOverlay = if (touchEffects != null && effects.kind == EffectKind.PATH) {
        remember(paths, session.addressing, space) { PathOverlay.of(paths.current, session.addressing, paths.selectedPoint, paths.editing, space) }
    } else null
    // an effect that was stopped plays again once it is picked or changed
    val playEffects = { if (effects.mode != MapMode.EFFECTS) viewModel.setMode(MapMode.EFFECTS) }

    AreaFrame(
        topBar = topBar,
        tab = tab,
        onTab = { t ->
            onTab(t)
            // Scenes leaves what plays as it is
            if (t == AreaTab.PAINT && effects.mode != MapMode.PAINT) viewModel.setMode(MapMode.PAINT)
            if (t == AreaTab.EFFECTS) playEffects()
        },
        banners = {
            AreaBanners(session, linkLost, onReconnect = { onOpen(session.roomId, session.soloDeviceId) }, onRetryAp = viewModel::retryAp)
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }
        },
        map = { modifier ->
            Box(modifier) {
                if (show3D) InteractiveMap3D(
                    geometry = g3!!, space = space, colors = shown, tool = tools.tool, orbit = move, brushMode = paint.brushMode3D,
                    radiusM = viewModel.radius3D(tools.tool), strokeSize = tools.sizeOf(tools.tool), sizePreview = sizeShown,
                    brightness = paint.brightness, input = actions.space, effects = touchEffects, views = views, pathOverlay = pathOverlay,
                    modifier = Modifier.fillMaxSize(),
                ) else InteractiveMap(
                    geometry = g, photo = state.mapPhoto.takeIf { paint.showPhoto }, colors = shown, tool = tools.tool,
                    strokeSize = tools.sizeOf(tools.tool), sizePreview = sizeShown, brightness = paint.brightness, input = actions.flat,
                    effects = touchEffects, pathOverlay = pathOverlay, move = move, views = views,
                    modifier = Modifier.fillMaxSize(),
                )
                MapOverlays(
                    options = if (show3D) viewOptions3D(views, g3!!, viewModel::setFront) else viewOptions2D(views, state.mapPhoto != null, paint.showPhoto, viewModel::setShowPhoto),
                    pattern = state.pattern?.let { stringResource(it.labelRes()) },
                    onStopPattern = viewModel::resumeMap,
                    hint = mapHint(tab, show3D, tools, paint.brushMode3D, effects.kind),
                    hintKey = listOf(tab, show3D, tools.tool, tools.move, effects.kind),
                    modifier = Modifier.fillMaxSize(),
                )
            }
        },
        controls = { modifier ->
            when (tab) {
                AreaTab.PAINT -> PaintControls(
                    in3D = show3D, paint = paint, tools = tools, radius3D = viewModel.radius3D(tools.tool), savedColors = savedColors, colorActions = actions.colors,
                    onTool = viewModel::setTool, onMove = viewModel::setMoveTool, onStrokeSize = { viewModel.setStrokeSize(it); sizeMoved() },
                    onBrushMode3D = viewModel::setBrushMode3D, onColor = viewModel::setColor, onBrightness = viewModel::setBrightness,
                    onFill = viewModel::fillAll, onClear = viewModel::clearAll, modifier = modifier,
                )
                AreaTab.EFFECTS -> EffectsQuickPanel(
                    effects = effects, brightness = paint.brightness, onEffect = { playEffects(); viewModel.setEffect(it) },
                    onParams = viewModel::updateEffect, onReset = viewModel::resetEffect, onBrightness = viewModel::setBrightness,
                    has3D = show3D, roomHas3D = g3 != null, onCentre = viewModel::centreOrigin, paths = paths, pathActions = actions.paths,
                    presets = presets, presetActions = actions.presets, music = music, musicActions = actions.music,
                    colors = savedColors, colorActions = actions.colors, onScenes = { onTab(AreaTab.SCENES) },
                    onSaveOnWled = viewModel::openGifExport, saveOnWledProblem = saveOnWledProblem(session),
                    modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp),
                )
                AreaTab.SCENES -> ScenesPage(
                    state = presets, actions = actions.presets, effectLabel = stringResource(effects.kind.labelRes()),
                    onShowEffects = { onTab(AreaTab.EFFECTS); playEffects() }, modifier = modifier,
                )
            }
        },
    )
    val export by viewModel.gifExportState.collectAsStateWithLifecycle()
    export?.let { WledGifDialog(it, stringResource(effects.kind.labelRes()), viewModel::startGifExport, viewModel::closeGifExport) }
}

/** No room is open: it is being opened, could not be, or waits for a tap (nothing connects by itself). */
@Composable
private fun NoSession(
    loading: Boolean,
    error: String?,
    denied: Boolean,
    room: Room?,
    title: String,
    in3D: Boolean,
    onOpen: (String) -> Unit,
    onCancel: () -> Unit,
    onNewRoom: () -> Unit,
    onEditRoom: (String) -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val icon = if (in3D) RlIcons.Cube else RlIcons.Image
    when {
        loading -> AreaEmpty(icon, stringResource(R.string.room_connecting, title), null, null, null, {}, busy = true, modifier = modifier) {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
        }
        room == null -> AreaEmpty(icon, stringResource(R.string.area_no_room), null, stringResource(R.string.welcome_setup), RlIcons.Add, onNewRoom, modifier = modifier)
        room.devices.isEmpty() -> AreaEmpty(icon, title, stringResource(R.string.home_room_no_devices), stringResource(R.string.room_edit), RlIcons.Edit, { onEditRoom(room.id) }, modifier = modifier)
        else -> AreaEmpty(icon, title, null, stringResource(if (error != null) R.string.action_try_again else R.string.room_connect), RlIcons.Wifi, { onOpen(room.id) }, modifier = modifier) {
            val permission = denied || (error != null && !LocalNetworkPermission.isGranted(context))
            if (error != null) {
                val e = friendlyError(error)
                StatusBanner(
                    BannerKind.ERROR, title = stringResource(e.title), text = e.text?.let { stringResource(it) }, details = e.details,
                    action = if (permission) stringResource(R.string.action_app_settings) else null,
                    onAction = { LocalNetworkPermission.openAppSettings(context) },
                )
            } else if (permission) StatusBanner(
                BannerKind.WARNING, title = stringResource(R.string.err_permission), text = stringResource(R.string.err_permission_hint),
                action = stringResource(R.string.action_app_settings), onAction = { LocalNetworkPermission.openAppSettings(context) },
            )
        }
    }
}

@Composable
private fun viewOptions2D(views: MapViews, hasPhoto: Boolean, showPhoto: Boolean, onShowPhoto: (Boolean) -> Unit): List<ViewOption> = listOfNotNull(
    ViewOption(RlIcons.OpenInFull, stringResource(R.string.map_fit), enabled = views.viewport?.isFitted == false) {
        views.viewport = views.viewport?.let { Viewport(it.content, it.viewWidth, it.viewHeight) }
    },
    if (hasPhoto) ViewOption(RlIcons.Image, stringResource(R.string.setup_show_photo), checked = showPhoto) { onShowPhoto(!showPhoto) } else null,
)

@Composable
private fun viewOptions3D(views: MapViews, g: MapGeometry3D, onSetFront: (Double) -> Unit): List<ViewOption> {
    val cam = views.camera
    val front = cam?.let { OrbitCamera.front(g, it.viewWidth, it.viewHeight) }
    val atFront = cam == null || front == null ||
        (kotlin.math.abs(MapGeometry3D.wrap(cam.yaw - front.yaw)) < 0.03 && kotlin.math.abs(cam.pitch - front.pitch) < 0.03 && cam.zoom == 1f)
    val facingFront = cam == null || kotlin.math.abs(MapGeometry3D.wrap(cam.yaw - g.frontYaw)) < Math.toRadians(3.0)
    return listOf(
        ViewOption(RlIcons.OpenInFull, stringResource(R.string.map3d_front_view), enabled = !atFront) { views.camera = front },
        ViewOption(RlIcons.Cube, stringResource(R.string.map3d_set_front), enabled = !facingFront) { cam?.let { onSetFront(it.yaw) } },
    )
}
