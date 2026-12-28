package de.soerface.raumlicht.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.dialog
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import de.soerface.raumlicht.R
import de.soerface.raumlicht.playlist.PlaybackBridge
import de.soerface.raumlicht.rooms.RoomOpening
import de.soerface.raumlicht.ui.calibration.CalibrationRoute
import de.soerface.raumlicht.ui.calibration.RecalibrateDialog
import de.soerface.raumlicht.ui.calibration3d.Calibration3DRoute
import de.soerface.raumlicht.ui.calibration3d.Map3DRoute
import de.soerface.raumlicht.ui.map.AreaRoute
import de.soerface.raumlicht.ui.map.AreaTab
import de.soerface.raumlicht.ui.map.MapViews
import de.soerface.raumlicht.ui.rooms.FinderRoute
import de.soerface.raumlicht.ui.rooms.IdentifyDestination
import de.soerface.raumlicht.ui.rooms.NameDialog
import de.soerface.raumlicht.ui.rooms.RoomRoute
import de.soerface.raumlicht.ui.rooms.RoomsRoute
import de.soerface.raumlicht.ui.rooms.RoomsViewModel
import de.soerface.raumlicht.ui.rooms.SettingsRoute
import de.soerface.raumlicht.ui.rooms.rememberNetworkGate
import de.soerface.raumlicht.ui.test.TestRoute

object Routes {
    /** Start: the rooms. */
    const val ROOMS = "rooms"
    const val SETTINGS = "settings"
    /** A room's devices (`room/{id}`). */
    const val ROOM = "room/{roomId}"
    /** The WLED finder, adding to a room (`finder?room={id}`, without: a new room called `name`). */
    const val FINDER = "finder?room={roomId}&name={name}"
    /** Camera identify: the room's devices, or (`finder=true`) the finder's, adding to the room. */
    const val IDENTIFY = "identify?room={roomId}&finder={finder}"
    /** The 2D area and the 3D area of the open room. */
    const val FLAT = "2d"
    const val SPACE = "3d"
    /** Device info and test patterns, opened from the room's page. */
    const val TEST = "test"
    const val CALIBRATE = "calibrate"
    /** The 3D calibration walk (continues the saved 3D map's views, if any). */
    const val CALIBRATE_3D = "calibrate3d?redo={redo}&fresh={fresh}"
    /** "Recalibrate": choose 2D, 3D add views or 3D start over. */
    const val RECALIBRATE = "recalibrate"
    /** The saved 3D map, read-only. */
    const val MAP_3D = "map3d"

    fun room(id: String) = "room/$id"
    /**
     * The 3D walk; [redo]: a device whose LEDs are located anew (its old detections dropped);
     * [fresh]: start over without the saved 3D map's views (it stays saved until the new one is).
     */
    fun calibrate3D(redo: String? = null, fresh: Boolean = false) =
        "calibrate3d?fresh=$fresh" + (redo?.let { "&redo=$it" } ?: "")
    fun finder(roomId: String?, name: String? = null) =
        "finder" + (roomId?.let { "?room=$it" } ?: name?.let { "?name=${android.net.Uri.encode(it)}" } ?: "")
    fun area(in3D: Boolean) = if (in3D) SPACE else FLAT
    fun identify(roomId: String?, finder: Boolean) = "identify?finder=$finder" + (roomId?.let { "&room=$it" } ?: "")
}

/** A scan of a room's map that waits until the room is connected. */
private data class PendingScan(val roomId: String, val in3D: Boolean)

/**
 * The app's frame: the main screens with the bar (Rooms, 2D, 3D, Settings) at the bottom, and the
 * full-screen flows (find strips, camera identify, scan) without it. Nothing connects by itself:
 * a room opens when an area is tapped, connected or scanned.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RaumlichtNavHost() {
    val navController = rememberNavController()
    // The room's ViewModel lives in the process (it keeps playing without the activity, see AppScope);
    // the rooms' one is created here (outside the NavHost), scoped to the activity, shared by all screens.
    val app = LocalContext.current.applicationContext as android.app.Application
    val deviceViewModel: DeviceViewModel = remember(app) { de.soerface.raumlicht.AppScope.deviceViewModel(app) }
    val roomsViewModel: RoomsViewModel = viewModel()
    val state by deviceViewModel.state.collectAsStateWithLifecycle()
    val data by roomsViewModel.rooms.collectAsStateWithLifecycle()
    val effects by deviceViewModel.effects.collectAsStateWithLifecycle()
    val playing by PlaybackBridge.status.collectAsStateWithLifecycle()
    val request by AppRequests.target.collectAsStateWithLifecycle()
    val entry by navController.currentBackStackEntryAsState()
    val (gate, denied) = rememberNetworkGate()
    val session = state.session

    // Paint / Effects / Scenes is one choice for both areas, so the screen shows what is on the strips
    var tab by rememberSaveable { mutableStateOf(AreaTab.PAINT) }
    var tabOf by rememberSaveable { mutableStateOf(-1L) }
    LaunchedEffect(session?.id, effects.mode) {
        if (session == null) return@LaunchedEffect
        if (tabOf != session.id) {
            tabOf = session.id
            tab = if (effects.mode == MapMode.EFFECTS) AreaTab.EFFECTS else AreaTab.PAINT
        } else if (effects.mode == MapMode.EFFECTS && tab == AreaTab.PAINT) tab = AreaTab.EFFECTS
    }
    // zoom and camera of each room (and single strip), as long as the app shows
    val viewsOf = remember { HashMap<String, MapViews>() }
    val views = viewsOf.getOrPut("${session?.roomId}~${session?.soloDeviceId}") { MapViews() }
    var newRoom by rememberSaveable { mutableStateOf(false) }
    var pendingScan by remember { mutableStateOf<PendingScan?>(null) }

    fun top(route: String) {
        if (route == Routes.ROOMS) navController.popBackStack(Routes.ROOMS, inclusive = false)
        else navController.navigate(route) { popUpTo(Routes.ROOMS); launchSingleTop = true }
    }

    fun open(roomId: String, solo: String?, in3D: Boolean) {
        pendingScan = null
        val demo = roomsViewModel.room(roomId)?.demo == true
        if (demo) deviceViewModel.openRoom(roomId, solo, in3D) else gate { deviceViewModel.openRoom(roomId, solo, in3D) }
    }

    /** To an area: of [roomId], or of the open room, else the one used last (if opening it only takes the network). */
    fun enterArea(in3D: Boolean, roomId: String? = null) {
        val now = deviceViewModel.state.value
        val open = now.session?.roomId ?: now.openingRoomId.takeIf { now.loading }
        val last = data?.let { d -> d.room(d.currentRoomId) ?: d.rooms.firstOrNull() }
        if (roomId != null && roomId != open) open(roomId, null, in3D)
        else if (open == null && last != null && RoomOpening.opensQuietly(last.devices)) open(last.id, null, in3D)
        else if (now.session != null) deviceViewModel.setView3D(in3D)
        top(Routes.area(in3D))
    }

    fun startScan(in3D: Boolean) = navController.navigate(
        // a 3D map can be continued, started over, or one strip of it done again
        if (in3D && deviceViewModel.state.value.ledMap3D != null) Routes.RECALIBRATE else if (in3D) Routes.calibrate3D() else Routes.CALIBRATE,
    )

    /** Scans a map of the whole room [roomId]; connects it first if it is not open (as it is now). */
    fun scan(roomId: String, in3D: Boolean) {
        val s = deviceViewModel.state.value.session
        val devices = roomsViewModel.room(roomId)?.devices.orEmpty()
        val ready = s != null && s.roomId == roomId && s.soloDeviceId == null &&
            !RoomOpening.changed(s.roomDevices, devices, s.offline.map { it.deviceId }.toSet())
        if (ready) startScan(in3D)
        else {
            open(roomId, null, in3D)
            pendingScan = PendingScan(roomId, in3D)
        }
    }
    LaunchedEffect(session?.id, state.error, pendingScan) {
        val p = pendingScan ?: return@LaunchedEffect
        if (session != null && session.roomId == p.roomId && session.soloDeviceId == null) {
            pendingScan = null
            startScan(p.in3D)
        } else if (state.error != null && !state.loading) pendingScan = null
    }
    val scanned: (Boolean, Boolean) -> Unit = { saved, in3D ->
        if (saved) enterArea(in3D)
        else if (navController.currentDestination?.route?.startsWith("calibrate") == true) navController.popBackStack()
    }

    // asked for from outside: the notification, a WLED plugged in with a USB cable
    LaunchedEffect(request, data != null) {
        val r = request ?: return@LaunchedEffect
        val d = data ?: return@LaunchedEffect
        AppRequests.target.value = null
        val inFlow = navController.currentDestination?.route?.let { MainTab.of(it) == null } == true
        when (r) {
            AppRequests.Target.PLAYING -> if (session != null && !inFlow) enterArea(deviceViewModel.runsIn3D)
            AppRequests.Target.USB_PLUGGED -> {
                val room = session?.roomId?.let { d.room(it) } ?: d.room(d.currentRoomId) ?: d.rooms.firstOrNull()
                when {
                    inFlow || d.rooms.any { x -> x.devices.any { it.usb } } -> {}
                    room == null -> newRoom = true
                    else -> navController.navigate(Routes.finder(room.id))
                }
            }
        }
    }

    val route = entry?.destination?.route
    val main = MainTab.of(route)
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // while typing the keyboard takes the bar's place
        val bar = main != null && !WindowInsets.isImeVisible
        Box(Modifier.weight(1f).then(if (bar) Modifier.consumeWindowInsets(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)) else Modifier)) {
            NavHost(
                navController = navController,
                startDestination = Routes.ROOMS,
                enterTransition = { fadeIn(tween(150)) },
                exitTransition = { fadeOut(tween(150)) },
            ) {
                composable(Routes.ROOMS) {
                    RoomsRoute(
                        roomsViewModel = roomsViewModel,
                        deviceViewModel = deviceViewModel,
                        denied = denied,
                        onRoom = { navController.navigate(Routes.room(it)) },
                        onNewRoom = { newRoom = true },
                        onArea = { id, in3D -> enterArea(in3D, id) },
                        onScan = ::scan,
                    )
                }
                listOf(false, true).forEach { in3D ->
                    composable(Routes.area(in3D)) {
                        AreaRoute(
                            in3D = in3D,
                            viewModel = deviceViewModel,
                            roomsViewModel = roomsViewModel,
                            tab = tab,
                            onTab = { tab = it },
                            views = views,
                            denied = denied,
                            onOpen = { id, solo -> open(id, solo, in3D) },
                            onNewRoom = { newRoom = true },
                            onEditRoom = { navController.navigate(Routes.room(it)) { popUpTo(Routes.ROOMS) } },
                            onScan = { scan(it, in3D) },
                        )
                    }
                }
                composable(Routes.SETTINGS) {
                    SettingsRoute(roomsViewModel, deviceViewModel)
                }
                composable(Routes.ROOM) { e ->
                    val id = e.arguments?.getString("roomId") ?: return@composable
                    RoomRoute(
                        roomId = id,
                        roomsViewModel = roomsViewModel,
                        deviceViewModel = deviceViewModel,
                        gate = gate,
                        onBack = { navController.popBackStack() },
                        onFinder = { gate { navController.navigate(Routes.finder(it)) } },
                        onIdentify = { navController.navigate(Routes.identify(it, finder = false)) },
                        onConnect = { open(id, null, deviceViewModel.state.value.ledMap3D != null) },
                        onArea = { in3D -> enterArea(in3D, id) },
                        onScan = { in3D -> scan(id, in3D) },
                        onMap3D = { navController.navigate(Routes.MAP_3D) },
                        onTest = { navController.navigate(Routes.TEST) },
                    )
                }
                composable(
                    Routes.IDENTIFY,
                    arguments = listOf(
                        navArgument("roomId") { type = NavType.StringType; nullable = true; defaultValue = null },
                        navArgument("finder") { type = NavType.BoolType; defaultValue = false },
                    ),
                ) { e ->
                    IdentifyDestination(
                        roomId = e.arguments?.getString("roomId"),
                        fromFinder = e.arguments?.getBoolean("finder") ?: false,
                        roomsViewModel = roomsViewModel,
                        deviceViewModel = deviceViewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
                composable(
                    Routes.FINDER,
                    arguments = listOf("roomId", "name").map { navArgument(it) { type = NavType.StringType; nullable = true; defaultValue = null } },
                ) { e ->
                    var created by rememberSaveable { mutableStateOf<String?>(null) }
                    FinderRoute(
                        roomId = e.arguments?.getString("roomId") ?: created,
                        newName = e.arguments?.getString("name"),
                        roomsViewModel = roomsViewModel,
                        deviceViewModel = deviceViewModel,
                        onBack = {
                            val c = created
                            if (c != null) navController.navigate(Routes.room(c)) { popUpTo(Routes.ROOMS) }
                            else navController.popBackStack()
                        },
                        onRoomCreated = { created = it },
                        onIdentify = { target -> navController.navigate(Routes.identify(target, finder = true)) },
                    )
                }
                composable(Routes.TEST) {
                    TestRoute(viewModel = deviceViewModel, onBack = { navController.popBackStack() }, onCalibrate = { scan(session?.roomId ?: return@TestRoute, false) }, closes = false, onCalibrate3D = null)
                }
                composable(
                    Routes.CALIBRATE_3D,
                    arguments = listOf(
                        navArgument("redo") { type = NavType.StringType; nullable = true; defaultValue = null },
                        navArgument("fresh") { type = NavType.BoolType; defaultValue = false },
                    ),
                ) { e ->
                    Calibration3DRoute(
                        deviceViewModel = deviceViewModel,
                        redoDevice = e.arguments?.getString("redo"),
                        fresh = e.arguments?.getBoolean("fresh") ?: false,
                        onDone = { saved -> scanned(saved, true) },
                    )
                }
                composable(Routes.MAP_3D) {
                    Map3DRoute(
                        deviceViewModel = deviceViewModel,
                        onBack = { navController.popBackStack() },
                        onAddViews = { navController.navigate(Routes.calibrate3D()) },
                        onRedo = { navController.navigate(Routes.calibrate3D(it)) },
                    )
                }
                dialog(Routes.RECALIBRATE) {
                    RecalibrateDialog(
                        can2D = false,
                        has3D = state.ledMap3D != null,
                        onDismiss = { navController.popBackStack() },
                        on2D = {},
                        on3D = { fresh -> navController.navigate(Routes.calibrate3D(fresh = fresh)) { popUpTo(Routes.RECALIBRATE) { inclusive = true } } },
                    )
                }
                composable(Routes.CALIBRATE) {
                    CalibrationRoute(deviceViewModel = deviceViewModel, onDone = { saved -> scanned(saved, false) })
                }
            }
        }
        if (bar && main != null) {
            val now = playing
            if (now != null && session != null && main in setOf(MainTab.ROOMS, MainTab.SETTINGS)) {
                MiniPlayer(now.title, session.label, deviceViewModel.runsIn3D, onOpen = { enterArea(deviceViewModel.runsIn3D) }, onStop = deviceViewModel::stopOutput)
            }
            MainBar(main) { t ->
                when (t) {
                    MainTab.ROOMS -> top(Routes.ROOMS)
                    MainTab.FLAT -> enterArea(false)
                    MainTab.SPACE -> enterArea(true)
                    MainTab.SETTINGS -> top(Routes.SETTINGS)
                }
            }
        }
    }

    if (newRoom) NameDialog(
        title = stringResource(R.string.home_new_room),
        initial = null,
        hint = stringResource(R.string.home_new_room_hint),
        confirmLabel = stringResource(R.string.action_next),
        onDismiss = { newRoom = false },
        onConfirm = { name ->
            newRoom = false
            gate { navController.navigate(Routes.finder(null, name)) }
        },
    )
}
