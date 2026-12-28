package de.soerface.raumlicht.ui

import kotlinx.coroutines.flow.MutableStateFlow

/** Where the app should go, asked for from outside its screens (notification, USB plug). The navigation takes it and clears it. */
object AppRequests {
    enum class Target {
        /** The area (2D or 3D) of what plays: a tap on the notification. */
        PLAYING,

        /** "Find strips": a WLED was plugged in with a USB cable. */
        USB_PLUGGED,
    }

    val target = MutableStateFlow<Target?>(null)

    /** Extra of the notification's intent for the main activity. */
    const val EXTRA_PLAYING = "de.soerface.raumlicht.PLAYING"
}
