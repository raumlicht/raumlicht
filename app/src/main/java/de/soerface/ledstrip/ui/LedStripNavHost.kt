package de.soerface.ledstrip.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import de.soerface.ledstrip.ui.calibration.CalibrationRoute
import de.soerface.ledstrip.ui.calibration3d.Calibration3DRoute
import de.soerface.ledstrip.ui.calibration3d.Map3DRoute
import de.soerface.ledstrip.ui.map.MapRoute
import de.soerface.ledstrip.ui.test.TestRoute

object Routes {
    const val CONNECT = "connect"
    /** The device's main screen: the map if there is one, else the test screen. */
    const val DEVICE = "device"
    /** Device info and test patterns, opened from the map screen. */
    const val TEST = "test"
    const val CALIBRATE = "calibrate"
    /** The 3D calibration walk (continues the saved 3D map's views, if any). */
    const val CALIBRATE_3D = "calibrate3d"
    /** The saved 3D map, read-only. */
    const val MAP_3D = "map3d"
}

@Composable
fun LedStripNavHost() {
    val navController = rememberNavController()
    // Created here (outside the NavHost), so it is scoped to the activity and shared by all screens.
    val deviceViewModel: DeviceViewModel = viewModel()
    val state by deviceViewModel.state.collectAsStateWithLifecycle()
    val sessionId = state.session?.id

    // Go to the device screen whenever a new connection is established.
    LaunchedEffect(sessionId) {
        if (sessionId != null && navController.currentDestination?.route == Routes.CONNECT) {
            navController.navigate(Routes.DEVICE)
        }
    }

    val disconnect = {
        deviceViewModel.disconnect()
        navController.popBackStack(Routes.CONNECT, inclusive = false)
        Unit
    }
    val calibrate = { navController.navigate(Routes.CALIBRATE) }
    val calibrate3D = { navController.navigate(Routes.CALIBRATE_3D) }
    val map3D = { navController.navigate(if (state.ledMap3D != null) Routes.MAP_3D else Routes.CALIBRATE_3D) }

    NavHost(navController = navController, startDestination = Routes.CONNECT) {
        composable(Routes.CONNECT) { ConnectRoute(deviceViewModel) }
        composable(Routes.DEVICE) {
            if (state.ledMap != null && state.session != null) {
                MapRoute(
                    viewModel = deviceViewModel,
                    onDisconnect = disconnect,
                    onCalibrate = calibrate,
                    onTests = { navController.navigate(Routes.TEST) },
                    onMap3D = map3D,
                )
            } else {
                TestRoute(viewModel = deviceViewModel, onBack = disconnect, onCalibrate = calibrate, on3D = map3D)
            }
        }
        composable(Routes.TEST) {
            TestRoute(
                viewModel = deviceViewModel,
                onBack = { navController.popBackStack() },
                onCalibrate = calibrate,
                backLabel = "Back",
                on3D = map3D,
            )
        }
        composable(Routes.CALIBRATE_3D) {
            Calibration3DRoute(
                deviceViewModel = deviceViewModel,
                onDone = { navController.popBackStack(Routes.DEVICE, inclusive = false) },
            )
        }
        composable(Routes.MAP_3D) {
            Map3DRoute(
                deviceViewModel = deviceViewModel,
                onBack = { navController.popBackStack() },
                onAddViews = calibrate3D,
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
