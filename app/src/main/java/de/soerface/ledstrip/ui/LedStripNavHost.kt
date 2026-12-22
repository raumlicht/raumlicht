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
import de.soerface.ledstrip.ui.test.TestRoute

object Routes {
    const val CONNECT = "connect"
    const val TEST = "test"
    const val CALIBRATE = "calibrate"
    // Later: MAP, VISUALIZE
}

@Composable
fun LedStripNavHost() {
    val navController = rememberNavController()
    // Created here (outside the NavHost), so it is scoped to the activity and shared by all screens.
    val deviceViewModel: DeviceViewModel = viewModel()
    val state by deviceViewModel.state.collectAsStateWithLifecycle()
    val sessionId = state.session?.id

    // Go to the test screen whenever a new connection is established.
    LaunchedEffect(sessionId) {
        if (sessionId != null && navController.currentDestination?.route == Routes.CONNECT) {
            navController.navigate(Routes.TEST)
        }
    }

    NavHost(navController = navController, startDestination = Routes.CONNECT) {
        composable(Routes.CONNECT) { ConnectRoute(deviceViewModel) }
        composable(Routes.TEST) {
            TestRoute(
                viewModel = deviceViewModel,
                onBack = {
                    deviceViewModel.disconnect()
                    navController.popBackStack(Routes.CONNECT, inclusive = false)
                },
                onCalibrate = { navController.navigate(Routes.CALIBRATE) },
            )
        }
        composable(Routes.CALIBRATE) {
            CalibrationRoute(
                deviceViewModel = deviceViewModel,
                onDone = { navController.popBackStack(Routes.TEST, inclusive = false) },
            )
        }
    }
}
