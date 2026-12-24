package de.soerface.raumlicht.wled

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build

/**
 * Keeps Wi-Fi out of power save while LED frames are streamed: phone-side power save delays or
 * drops UDP packets in bursts, long enough for WLED's realtime timeout. Low-latency mode on
 * Android 10+, else high-performance mode. Needs the WAKE_LOCK permission.
 */
class WifiStreamLock(context: Context) : StreamLock {
    private val lock: WifiManager.WifiLock? = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.let { wifi ->
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifi.createWifiLock(mode, "raumlicht:ddp").apply { setReferenceCounted(false) }
    }

    override fun acquire() {
        lock?.acquire()
    }

    override fun release() {
        lock?.let { if (it.isHeld) it.release() }
    }
}
