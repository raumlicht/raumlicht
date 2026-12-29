package de.soerface.raumlicht

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import android.graphics.Color
import androidx.lifecycle.lifecycleScope
import de.soerface.raumlicht.data.Backup
import de.soerface.raumlicht.playlist.PlaybackBridge
import de.soerface.raumlicht.playlist.PlaybackService
import de.soerface.raumlicht.ui.AppRequests
import de.soerface.raumlicht.ui.RaumlichtNavHost
import de.soerface.raumlicht.ui.theme.RaumlichtTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (de.soerface.raumlicht.ui.common.LogExport.available && de.soerface.raumlicht.diag.AppLog.mirror == null) {
            de.soerface.raumlicht.diag.AppLog.mirror = { level, tag, msg ->
                if (level == 'I') android.util.Log.i("Raumlicht/$tag", msg) else android.util.Log.w("Raumlicht/$tag", msg)
            }
        }
        if (savedInstanceState == null) de.soerface.raumlicht.diag.AppLog.i("app", de.soerface.raumlicht.ui.common.LogExport.deviceLine())
        // the app is always dark: light status/navigation bar icons
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        AppScope.deviceViewModel(application).uiOpened()
        // USB: plug/unplug broadcasts and the ESPs already plugged in (usb/UsbWled)
        de.soerface.raumlicht.usb.UsbWled.get(this)
        // calibration photos of older versions out of ledmaps/, so Android's backup leaves them out
        lifecycleScope.launch(Dispatchers.IO) { Backup.migratePhotos(filesDir) }
        if (savedInstanceState == null) takeRequest(intent)
        setContent {
            RaumlichtTheme {
                RaumlichtNavHost()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeRequest(intent)
    }

    /** The notification was tapped: to what plays. */
    private fun takeRequest(intent: Intent?) {
        // opened from the recent apps: Android repeats the intent the app was started with back then
        if (intent != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (intent?.getBooleanExtra(AppRequests.EXTRA_PLAYING, false) == true) AppRequests.target.value = AppRequests.Target.PLAYING
    }

    override fun onStart() {
        super.onStart()
        // visible: the playback service does not stop itself for want of a connection (playlist/AutoStop)
        PlaybackBridge.uiVisible.value = true
    }

    override fun onStop() {
        PlaybackBridge.uiVisible.value = false
        super.onStop()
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
