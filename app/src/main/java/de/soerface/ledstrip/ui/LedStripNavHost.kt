package de.soerface.ledstrip.ui

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController

object Routes {
    const val CONNECT = "connect"
    // Later: CALIBRATE, MAP, VISUALIZE
}

@Composable
fun LedStripNavHost() {
    val navController = rememberNavController()
    NavHost(navController = navController, startDestination = Routes.CONNECT) {
        composable(Routes.CONNECT) { ConnectRoute() }
    }
}
