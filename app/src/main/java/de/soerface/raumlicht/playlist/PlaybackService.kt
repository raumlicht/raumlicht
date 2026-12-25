package de.soerface.raumlicht.playlist

import androidx.compose.material3.Icon
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import de.soerface.raumlicht.MainActivity
import de.soerface.raumlicht.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the LEDs going in the background and with the screen off, whenever something streams to
 * them (a playlist, an effect, a painting): a foreground service (type connectedDevice, as it
 * streams to the WLED controllers over Wi-Fi, and microphone while the music reaction listens) with the notification "Raumlicht: <what plays>"
 * (Stop; for a playlist also Hold/Resume and Next) and a partial wake lock, so the CPU keeps
 * computing frames. The frames themselves come from the process-scoped ViewModel (see
 * [PlaybackBridge]); its output keeps the Wi-Fi lock and the DDP keep-alive. The service stops
 * when nothing streams any more.
 */
class PlaybackService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        // the channel of older versions (playlist only)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel("playlist") != null) nm.deleteNotificationChannel("playlist")
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW).apply {
                    description = getString(R.string.notif_channel_desc)
                    setShowBadge(false)
                },
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_NEXT -> PlaybackBridge.controls?.next()
            ACTION_STOP -> PlaybackBridge.controls?.stop()
            ACTION_HOLD -> PlaybackBridge.controls?.hold()
        }
        val status = PlaybackBridge.status.value
        // in the foreground first in any case (startForegroundService requires it), then maybe stop
        enterForeground(status)
        if (status == null) {
            stop()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "raumlicht:playback").apply {
                setReferenceCounted(false)
                acquire(MAX_WAKE_MILLIS)
            }
            scope.launch {
                PlaybackBridge.status.collect { s ->
                    if (s == null) stop() else getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(s))
                }
            }
            scope.launch {
                // the microphone on or off: declare it (or not) as a type of the service
                PlaybackBridge.micActive.collect { PlaybackBridge.status.value?.let { s -> enterForeground(s) } }
            }
        }
        return START_NOT_STICKY
    }

    /**
     * In the foreground as connectedDevice (the DDP stream to the WLED controllers; Android 14+
     * also wants CHANGE_NETWORK_STATE in the manifest for it), plus microphone while the music
     * reaction listens (Android 11+; allowed only while the app is in the foreground, as when the
     * user turns music on: if not, it stays connectedDevice and the mic hears silence in the
     * background).
     */
    private fun enterForeground(status: PlaybackBridge.Status?) {
        val device = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        val mic = Build.VERSION.SDK_INT >= 30 && PlaybackBridge.micActive.value &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(status), if (mic) device or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else device)
        } catch (e: Exception) {
            // not allowed now (in the background): without the microphone
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(status), device)
        }
    }

    private fun stop() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    /** The app's task (or a new one) when the notification is tapped. */
    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun action(action: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, PlaybackService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun notification(s: PlaybackBridge.Status?): Notification {
        val playlist = s?.kind == PlaybackBridge.Kind.PLAYLIST
        val where = s?.room?.takeIf { it.isNotBlank() }
        val text = when (s?.kind) {
            PlaybackBridge.Kind.PLAYLIST -> (where?.let { getString(R.string.notif_playlist_in, it) } ?: getString(R.string.playlist)) +
                (if (s.held) " · " + getString(R.string.notif_holding) else if (s.bars > 0) " · " + resources.getQuantityString(R.plurals.playlist_every_bars, s.bars, s.bars) else "")
            PlaybackBridge.Kind.EFFECT -> where?.let { getString(R.string.notif_effect_in, it) } ?: getString(R.string.tab_effects)
            PlaybackBridge.Kind.PAINT -> where?.let { getString(R.string.notif_painted_in, it) } ?: getString(R.string.playing_painting)
            null -> ""
        } + if (PlaybackBridge.micActive.value) " · " + getString(R.string.notif_listening) else ""
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_playlist)
            .setContentTitle(if (s != null) "Raumlicht: ${s.title}" else "Raumlicht")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openApp())
        if (playlist) {
            b.addAction(0, getString(if (s.held) R.string.notif_resume else R.string.playlist_hold), action(ACTION_HOLD, 3))
            b.addAction(0, getString(R.string.notif_next), action(ACTION_NEXT, 1))
        }
        b.addAction(0, getString(R.string.action_stop), action(ACTION_STOP, 2))
        return b.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE).build()
    }

    companion object {
        private const val CHANNEL = "playback"
        private const val NOTIFICATION_ID = 17
        private const val ACTION_NEXT = "de.soerface.raumlicht.playlist.NEXT"
        private const val ACTION_STOP = "de.soerface.raumlicht.playlist.STOP"
        private const val ACTION_HOLD = "de.soerface.raumlicht.playlist.HOLD"

        /** The wake lock's safety timeout: a long evening of playlist. */
        private const val MAX_WAKE_MILLIS = 12L * 60 * 60 * 1000

        /**
         * Starts the service, or updates its types (the microphone). Works while the app is in
         * the foreground (Android 12+ does not allow it from the background; the activity calls
         * it again when it comes back); false if not allowed now.
         */
        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java))
            true
        } catch (e: Exception) {
            false
        }
    }
}
