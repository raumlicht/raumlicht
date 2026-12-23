package de.soerface.ledstrip.ui.calibration

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import de.soerface.ledstrip.BuildConfig

/**
 * Build and device line for the calibration details, so slow devices can be compared: the build
 * type, whether the app is debuggable (debuggable apps run largely interpreted on recent ART) and
 * a tiny CPU benchmark.
 */
object DeviceInfo {
    @Volatile private var sink = 0f

    fun describe(context: Context): String {
        val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        return "Build: ${BuildConfig.BUILD_TYPE} ${BuildConfig.VERSION_NAME}, " +
            (if (debuggable) "debuggable" else "not debuggable") +
            "; ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}); " +
            "CPU benchmark %.1f ms (5M float ops)".format(cpuBenchmarkMillis())
    }

    /** Time of a fixed 5M-iteration float loop in ms (a few ms when compiled). */
    fun cpuBenchmarkMillis(): Double {
        val start = System.nanoTime()
        var x = 1f
        var s = 0f
        for (i in 0 until 5_000_000) {
            x = x * 1.0000001f + 0.5f
            if (x > 1e6f) x = 1f
            s += x * 0.25f
        }
        sink = s
        return (System.nanoTime() - start) / 1e6
    }
}
