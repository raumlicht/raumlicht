package de.soerface.raumlicht.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.navArgument
import androidx.navigation.compose.composable
import androidx.navigation.compose.dialog
import de.soerface.raumlicht.ui.calibration.RecalibrateDialog
import androidx.navigation.compose.rememberNavController
import de.soerface.raumlicht.ui.calibration.CalibrationRoute
import de.soerface.raumlicht.ui.calibration3d.Calibration3DRoute
import de.soerface.raumlicht.ui.calibration3d.Map3DRoute
import de.soerface.raumlicht.ui.map.MapRoute
import de.soerface.raumlicht.ui.rooms.FinderRoute
import de.soerface.raumlicht.ui.rooms.IdentifyDestination
import de.soerface.raumlicht.ui.rooms.RoomRoute
import de.soerface.raumlicht.ui.rooms.RoomsRoute
import de.soerface.raumlicht.ui.rooms.RoomsViewModel
import de.soerface.raumlicht.ui.test.TestRoute

object Routes {
    /** Start: the rooms. */
    const val ROOMS = "rooms"
    const val SETTINGS = "settings"
    /** A room's devices (`room/{id}`). */
    const val ROOM = "room/{roomId}"
    /** The WLED finder, adding to a room (`finder?room={id}`, without: a new room). */
    const val FINDER = "finder?room={roomId}"
    /** Camera identify: the room's devices, or (`finder=true`) the finder's, adding to the room. */
    const val IDENTIFY = "identify?room={roomId}&finder={finder}"
    /** The open room's main screen: the map if there is one, else the test screen. */
    const val DEVICE = "device"
    /** Device info and test patterns, opened from the map screen. */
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
    fun finder(roomId: String?) = if (roomId == null) "finder" else "finder?room=$roomId"
    fun identify(roomId: String?, finder: Boolean) = "identify?finder=$finder" + (roomId?.let { "&room=$it" } ?: "")
}

/** Screens before a room is open: opening one goes to its map. */
private val PRE_ROOM = setOf(Routes.ROOMS, Routes.ROOM, Routes.FINDER, Routes.IDENTIFY)

@Composable
fun RaumlichtNavHost() {
    val navController = rememberNavController()
    // The room's ViewModel lives in the process (it keeps playing without the activity, see AppScope);
    // the rooms' one is created here (outside the NavHost), scoped to the activity, shared by all screens.
    val app = LocalContext.current.applicationContext as android.app.Application
    val deviceViewModel: DeviceViewModel = remember(app) { de.soerface.raumlicht.AppScope.deviceViewModel(app) }
    val roomsViewModel: RoomsViewModel = viewModel()
    val state by deviceViewModel.state.collectAsStateWithLifecycle()
    val sessionId = state.session?.id

    // Go to the room's screen whenever a room is opened from the rooms screens.
    LaunchedEffect(sessionId) {
        if (sessionId != null && navController.currentDestination?.route in PRE_ROOM) {
            navController.navigate(Routes.DEVICE) { popUpTo(Routes.ROOMS) }
        }
    }

    val disconnect = {
        deviceViewModel.disconnect()
        navController.popBackStack(Routes.ROOMS, inclusive = false)
        Unit
    }
    // back from the room's screen: to the rooms; the room stays open (and keeps playing) if it streams
    val leave = {
        if (deviceViewModel.streaming) navController.popBackStack(Routes.ROOMS, inclusive = false) else disconnect()
        Unit
    }
    val calibrate = { navController.navigate(Routes.CALIBRATE) }
    val recalibrate = { navController.navigate(Routes.RECALIBRATE) }
    val calibrate3D = { navController.navigate(Routes.calibrate3D()) }
    val map3D = { navController.navigate(if (state.ledMap3D != null) Routes.MAP_3D else Routes.calibrate3D()) }
    val roomSetup = { state.session?.roomId?.let { navController.navigate(Routes.room(it)) }; Unit }

    NavHost(navController = navController, startDestination = Routes.ROOMS) {
        composable(Routes.ROOMS) {
            RoomsRoute(
                roomsViewModel = roomsViewModel,
                deviceViewModel = deviceViewModel,
                onRoomSetup = { navController.navigate(Routes.room(it)) },
                onFinder = { navController.navigate(Routes.finder(it)) },
                onOpenCurrent = { navController.navigate(Routes.DEVICE) { popUpTo(Routes.ROOMS) } },
                onSettings = { navController.navigate(Routes.SETTINGS) },
            )
        }
        composable(Routes.SETTINGS) {
            de.soerface.raumlicht.ui.rooms.SettingsRoute(roomsViewModel, deviceViewModel, onBack = { navController.popBackStack() })
        }
        composable(Routes.ROOM) { entry ->
            val id = entry.arguments?.getString("roomId") ?: return@composable
            val openAlready = navController.previousBackStackEntry?.destination?.route == Routes.DEVICE
            RoomRoute(
                roomId = id,
                roomsViewModel = roomsViewModel,
                deviceViewModel = deviceViewModel,
                onBack = { navController.popBackStack() },
                onFinder = { navController.navigate(Routes.finder(it)) },
                onIdentify = { navController.navigate(Routes.identify(it, finder = false)) },
                openAlready = openAlready,
            )
        }
        composable(
            Routes.IDENTIFY,
            arguments = listOf(
                navArgument("roomId") { type = NavType.StringType; nullable = true; defaultValue = null },
                navArgument("finder") { type = NavType.BoolType; defaultValue = false },
            ),
        ) { entry ->
            IdentifyDestination(
                roomId = entry.arguments?.getString("roomId"),
                fromFinder = entry.arguments?.getBoolean("finder") ?: false,
                roomsViewModel = roomsViewModel,
                deviceViewModel = deviceViewModel,
                onBack = { navController.popBackStack() },
            )
        }
        composable(
            Routes.FINDER,
            arguments = listOf(navArgument("roomId") { type = NavType.StringType; nullable = true; defaultValue = null }),
        ) { entry ->
            val id = entry.arguments?.getString("roomId")
            var created by remember { mutableStateOf<String?>(null) }
            FinderRoute(
                roomId = id,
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
        composable(Routes.DEVICE) {
            if ((state.ledMap != null || state.ledMap3D != null) && state.session != null) {
                MapRoute(
                    viewModel = deviceViewModel,
                    onDisconnect = disconnect,
                    onBack = leave,
                    onCalibrate = recalibrate,
                    onTests = { navController.navigate(Routes.TEST) },
                    onMap3D = map3D,
                    onCalibrate3D = calibrate3D,
                    onRoom = roomSetup,
                )
            } else {
                TestRoute(viewModel = deviceViewModel, onBack = disconnect, onCalibrate = calibrate, on3D = map3D, onRoom = roomSetup, backLabel = "Close", onRecalibrate = recalibrate, onCalibrate3D = calibrate3D)
            }
        }
        composable(Routes.TEST) {
            TestRoute(
                viewModel = deviceViewModel,
                onBack = { navController.popBackStack() },
                onCalibrate = calibrate,
                backLabel = "Back",
                on3D = map3D,
                onRecalibrate = recalibrate,
                onCalibrate3D = calibrate3D,
                onRoom = roomSetup,
            )
        }
        composable(
            Routes.CALIBRATE_3D,
            arguments = listOf(
                navArgument("redo") { type = NavType.StringType; nullable = true; defaultValue = null },
                navArgument("fresh") { type = NavType.BoolType; defaultValue = false },
            ),
        ) { entry ->
            Calibration3DRoute(
                deviceViewModel = deviceViewModel,
                redoDevice = entry.arguments?.getString("redo"),
                fresh = entry.arguments?.getBoolean("fresh") ?: false,
                onDone = { navController.popBackStack(Routes.DEVICE, inclusive = false) },
            )
        }
        composable(Routes.MAP_3D) {
            Map3DRoute(
                deviceViewModel = deviceViewModel,
                onBack = { navController.popBackStack() },
                onAddViews = calibrate3D,
                onRedo = { navController.navigate(Routes.calibrate3D(it)) },
            )
        }
        dialog(Routes.RECALIBRATE) {
            RecalibrateDialog(
                can2D = deviceViewModel.canCalibrate,
                has3D = state.ledMap3D != null,
                onDismiss = { navController.popBackStack() },
                on2D = { navController.navigate(Routes.CALIBRATE) { popUpTo(Routes.RECALIBRATE) { inclusive = true } } },
                on3D = { fresh -> navController.navigate(Routes.calibrate3D(fresh = fresh)) { popUpTo(Routes.RECALIBRATE) { inclusive = true } } },
            )
        }
        composable(Routes.CALIBRATE) {
            CalibrationRoute(
                deviceViewModel = deviceViewModel,
                onDone = { navController.popBackStack(Routes.DEVICE, inclusive = false) },
            )
        }
    }
}
