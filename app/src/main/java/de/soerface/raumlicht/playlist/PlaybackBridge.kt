package de.soerface.raumlicht.playlist

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Between the ViewModel (process-scoped: it owns the open room, its DDP output and what plays on
 * it) and the foreground service that keeps the process running in the background and with the
 * screen off: what is streaming to the LEDs (null: nothing, the service goes away) and the
 * notification's buttons.
 */
object PlaybackBridge {
    enum class Kind { PLAYLIST, EFFECT, PAINT }

    data class Status(
        val kind: Kind,
        val room: String,
        /** What plays: the preset, the effect, or "Painting". */
        val title: String,
        /** When the playlist entry playing ends ([android.os.SystemClock.elapsedRealtime] millis), 0 if not a playlist. */
        val endsAt: Long = 0,
        /** Playlist "Hold": it stays on this preset. */
        val held: Boolean = false,
        /** Playlist switching by bars of the music: every this many (0: by time). */
        val bars: Int = 0,
    )

    interface Controls {
        fun next()
        /** Stops all output (playlist, effect, painting) and hands the strips back to WLED. */
        fun stop()
        /** Toggles "Hold" (stay on the preset playing). */
        fun hold()
        /** Whether the devices of the room playing can be reached (see [AutoStop]). */
        fun reachability(): RoomReach
        /**
         * The service stops itself for want of a connection ([AutoStop]): like [stop], but what
         * played comes back when the app is opened again.
         */
        fun autoStop()
    }

    val status = MutableStateFlow<Status?>(null)

    /** The microphone is in use (music reaction): the service then also declares the microphone type. */
    val micActive = MutableStateFlow(false)

    /**
     * An activity of the app is visible (between its onStart and onStop): the service does not
     * stop itself for want of a connection then ([AutoStop]).
     */
    val uiVisible = MutableStateFlow(false)

    /** Set by the ViewModel; called on the main thread. */
    @Volatile
    var controls: Controls? = null
}
