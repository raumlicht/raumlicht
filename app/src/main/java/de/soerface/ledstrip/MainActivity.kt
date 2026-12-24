package de.soerface.ledstrip

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import android.graphics.Color
import de.soerface.ledstrip.playlist.PlaybackBridge
import de.soerface.ledstrip.playlist.PlaybackService
import de.soerface.ledstrip.ui.LedStripNavHost
import de.soerface.ledstrip.ui.theme.LedStripTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // the app is always dark: light status/navigation bar icons
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        AppScope.deviceViewModel(application).uiOpened()
        setContent {
            LedStripTheme {
                LedStripNavHost()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // in the foreground: (re)start the playback service if something streams, so that it runs
        // (and may use the microphone, Android 14+) even if starting it failed in the background
        if (PlaybackBridge.status.value != null) PlaybackService.start(this)
    }

    override fun onDestroy() {
        // finished for good (back out of the app), not just turned: the room stays open only if it streams
        if (isFinishing && !isChangingConfigurations) AppScope.deviceViewModel(application).uiClosed()
        super.onDestroy()
    }
}
