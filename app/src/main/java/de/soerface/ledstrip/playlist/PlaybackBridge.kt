package de.soerface.ledstrip.playlist

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Between the playlist (in the activity's ViewModel, which owns the DDP output) and the
 * foreground service that keeps the process running with the screen off: what plays (null: the
 * playlist stopped, the service goes away) and the notification's buttons.
 */
object PlaybackBridge {
    data class Status(
        val room: String,
        val preset: String,
        /** When the preset playing ends ([android.os.SystemClock.elapsedRealtime] millis). */
        val endsAt: Long,
        /** "Hold": the playlist stays on this preset. */
        val held: Boolean = false,
    )

    interface Controls {
        fun next()
        fun stop()
        /** Toggles "Hold" (stay on the preset playing). */
        fun hold()
    }

    val status = MutableStateFlow<Status?>(null)

    /** Set by the ViewModel; called on the main thread. */
    @Volatile
    var controls: Controls? = null
}
