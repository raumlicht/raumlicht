package de.soerface.raumlicht.map

/**
 * The "light" tool's glow: an intensity (0..1) and colour per LED that fades out over
 * [fadeMillis] after its last touch, like a light trail behind the finger. Plain Kotlin; time is
 * passed in by the caller.
 */
class LightTrail(val size: Int, val fadeMillis: Long = DEFAULT_FADE_MILLIS) {
    private val peak = FloatArray(size)
    private val touchedAt = LongArray(size)
    private val colors = IntArray(size)
    /** Time after which every LED is dark again. */
    private var activeUntil = Long.MIN_VALUE

    /** Lights LED [i] with [intensity] in [color] at [now], unless it already glows brighter. */
    fun touch(i: Int, intensity: Float, color: Int, now: Long) {
        val v = intensity.coerceIn(0f, 1f)
        if (v <= 0f || v < value(i, now)) return
        peak[i] = v
        touchedAt[i] = now
        colors[i] = color and 0xFFFFFF
        if (now + fadeMillis > activeUntil) activeUntil = now + fadeMillis
    }

    /**
     * Intensity of LED [i] at [now]: the touch intensity, fading with an ease-out curve
     * (1 - smoothstep) to 0 at [fadeMillis] after the touch.
     */
    fun value(i: Int, now: Long): Float {
        val p = peak[i]
        if (p <= 0f) return 0f
        val dt = now - touchedAt[i]
        if (dt < 0) return p
        if (dt >= fadeMillis) return 0f
        val t = dt.toFloat() / fadeMillis
        return p * (1f - t * t * (3f - 2f * t))
    }

    fun color(i: Int): Int = colors[i]

    /** True while any LED may still glow. */
    fun isActive(now: Long): Boolean = now < activeUntil

    fun clear() {
        peak.fill(0f)
        activeUntil = Long.MIN_VALUE
    }

    companion object {
        const val DEFAULT_FADE_MILLIS = 500L

        /** Soft falloff of the glow around the finger: 1 at the center, 0 at [radius]. */
        fun falloff(distance: Float, radius: Float): Float {
            if (radius <= 0f || distance >= radius) return 0f
            val q = distance / radius
            val a = 1f - q * q
            return a * a
        }
    }
}
