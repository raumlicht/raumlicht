package de.soerface.raumlicht.ui.calibration

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import de.soerface.raumlicht.BuildConfig

/**
 * Build and device line for the calibration details, so slow devices can be compared: the build
 * type, whether the app is debuggable (debuggable apps run largely interpreted on recent ART) and
 * a tiny CPU benchmark.
 */
object DeviceInfo {
    fun describe(context: Context): String {
        val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        val bench = cpuBenchmark()
        return "Build: ${BuildConfig.BUILD_TYPE} ${BuildConfig.VERSION_NAME}, " +
            (if (debuggable) "debuggable" else "not debuggable") +
            "; ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}); " +
            "CPU benchmark %.1f ms (5M float ops, checksum %.4g)".format(bench.millis, bench.checksum)
    }

    class Benchmark(val millis: Double, val checksum: Float)

    /**
     * Time of a fixed 5M-iteration float loop in ms (a few ms when compiled). The loop starts from
     * a value the compiler cannot know (the clock) and its result is printed, so neither R8 nor
     * ART can fold or drop it (an unused result was optimized away: "0.0 ms").
     */
    fun cpuBenchmark(): Benchmark {
        val start = System.nanoTime()
        var x = 1f + (start and 0xFF).toFloat() * 1e-6f
        var s = 0f
        for (i in 0 until 5_000_000) {
            x = x * 1.0000001f + 0.5f
            if (x > 1e6f) x = 1f
            s += x * 0.25f
        }
        return Benchmark((System.nanoTime() - start) / 1e6, s)
    }
}
