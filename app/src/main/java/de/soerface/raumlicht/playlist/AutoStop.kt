package de.soerface.raumlicht.playlist

import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext

/**
 * Whether a device of the room playing can be reached now, as the app already knows it (no
 * requests of its own): [answered] is the device's last WLED poll (the room's opening, then
 * every [de.soerface.raumlicht.ui.DeviceViewModel.POLL_MILLIS]), the same that feeds
 * `RoomOutput.setReachable`; [backingOff] is its stream's back-off (the poll said offline, or
 * sending failed: `DdpOutput` / `SerialLedOutput.backingOff`); [usbLinked] is the USB link state
 * for a device on a cable (null for one on the network): plugged in and WLED found on it.
 */
data class DeviceReach(
    val label: String,
    val answered: Boolean,
    val backingOff: Boolean = false,
    val usbLinked: Boolean? = null,
) {
    /** A USB link counts as a connection by itself; else the poll answered and the stream does not back off. */
    val reachable: Boolean get() = usbLinked == true || (answered && !backingOff)

    fun describe(): String = label + ": " + when {
        reachable -> if (usbLinked == true) "USB connected" else "reachable"
        usbLinked == false -> "USB not connected" + if (answered) "" else ", no answer"
        !answered -> "no answer"
        else -> "stream backing off"
    }
}

/** The devices of the room playing; reachable if any one of them is. */
data class RoomReach(val devices: List<DeviceReach>) {
    val any: Boolean get() = devices.any { it.reachable }
    fun describe(): String = if (devices.isEmpty()) "no room open" else devices.joinToString("; ") { it.describe() }
}

/**
 * The playback service stops itself when for [limitMillis] none of the room's WLED devices could
 * be reached ([RoomReach.any]) while the app was not on screen: someone forgot the app, and it
 * would hold the wake and Wi-Fi locks all night for nothing.
 *
 * - Any one device reachable resets the timer; it starts again when the last one goes.
 * - While the app is visible the timer does not run (the user is looking at it); it starts once
 *   the app goes to the background (and nothing is reachable).
 * - Off ([Host.enabled] false): never stops.
 * - It only runs while the service does, that is while something streams: a room that was stopped
 *   (notification Stop, back to WLED) or closed has no service and nothing to stop.
 *
 * [clock] in milliseconds (`SystemClock.elapsedRealtime` in the app, virtual time in tests).
 */
class AutoStop(
    private val host: Host,
    private val clock: () -> Long,
    val limitMillis: Long = LIMIT_MILLIS,
) {
    /** The service's side. */
    interface Host {
        /** The setting "Stop automatically without a connection". */
        val enabled: Boolean
        /** An activity of the app is visible (started). */
        val uiVisible: Boolean
        fun reachability(): RoomReach
        /** To the app's log (`AppLog`). */
        fun log(message: String)
        /** Stops what streams and hands the strips back (the room's output releases the Wi-Fi lock). */
        fun stopOutput()
        fun releaseWakeLock()
        /** Out of the foreground: the notification goes, the service stops. */
        fun leaveForeground()
        /** The small notification "Raumlicht stopped: … no connection to WLED", opens the app. */
        fun postNotice()
    }

    /** Since when (clock) nothing was reachable with the app in the background; null while the timer does not run. */
    var since: Long? = null
        private set

    /** Stopped already (once per service). */
    var stopped = false
        private set

    /** One look: starts, resets or fires the timer. True if it stopped the service now. */
    fun check(): Boolean {
        if (stopped) return false
        val now = clock()
        val why = when {
            !host.enabled -> "auto-stop off"
            host.uiVisible -> "app on screen"
            else -> null
        }
        val reach = if (why == null) host.reachability() else null
        if (why != null || reach!!.any) {
            if (since != null) {
                host.log("auto-stop timer reset after ${seconds(now - since!!)}: ${why ?: reach!!.describe()}")
                since = null
            }
            return false
        }
        val start = since
        if (start == null) {
            since = now
            host.log("no WLED device reachable (${reach.describe()}): stopping in ${limitMillis / 60_000} min unless one answers")
            return false
        }
        if (now - start < limitMillis) return false
        stop("no WLED device reachable for ${seconds(now - start)} (${reach.describe()})")
        return true
    }

    /** Looks every [checkMillis] until it stops the service (or is cancelled with it). */
    suspend fun run(checkMillis: Long = CHECK_MILLIS) {
        while (coroutineContext.isActive && !check()) delay(checkMillis)
    }

    /** The stop path: log, output off, locks, notification off, the notice. */
    private fun stop(reason: String) {
        stopped = true
        since = null
        host.log("auto-stop: $reason")
        host.stopOutput()
        host.releaseWakeLock()
        host.leaveForeground()
        host.postNotice()
    }

    private fun seconds(ms: Long): String = if (ms >= 60_000) "${ms / 60_000} min ${ms % 60_000 / 1000} s" else "${ms / 1000} s"

    companion object {
        /** How long without any reachable device before the service stops. */
        const val LIMIT_MILLIS = 10L * 60 * 1000
        /** How often the service looks (the devices are polled every 4 s). */
        const val CHECK_MILLIS = 5_000L
    }
}
