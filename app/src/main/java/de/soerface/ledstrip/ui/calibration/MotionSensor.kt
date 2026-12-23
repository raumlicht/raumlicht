package de.soerface.ledstrip.ui.calibration

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import de.soerface.ledstrip.calibration.MotionMonitor
import kotlin.math.sqrt

/**
 * Feeds the phone's rotation rate into [monitor]: from the gyroscope if there is one, else
 * derived from the rotation vector, else (roughly) from the change of the gravity direction.
 * Sensor timestamps are moved to the [System.nanoTime] base of the camera frames.
 */
class MotionSensor(context: Context, private val monitor: MotionMonitor) : SensorEventListener {
    enum class Kind { GYROSCOPE, ROTATION_VECTOR, ACCELEROMETER, NONE }

    private val manager = context.getSystemService(SensorManager::class.java)
    private val sensor: Sensor?
    val kind: Kind

    init {
        val gyro = manager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val rotation = manager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: manager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        val accel = manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        when {
            gyro != null -> { sensor = gyro; kind = Kind.GYROSCOPE }
            rotation != null -> { sensor = rotation; kind = Kind.ROTATION_VECTOR }
            accel != null -> { sensor = accel; kind = Kind.ACCELEROMETER }
            else -> { sensor = null; kind = Kind.NONE }
        }
    }

    /** The sensor in use, for diagnostics. */
    fun describe(): String = sensor?.let { "${kind.name.lowercase()} \"${it.name}\" (${it.vendor})" } ?: "no motion sensor"

    private var lastTime = 0L
    private var lastQ: FloatArray? = null
    private var gravity: FloatArray? = null

    fun start() {
        val s = sensor ?: return
        lastTime = 0L
        lastQ = null
        gravity = null
        manager?.registerListener(this, s, SAMPLING_PERIOD_US)
    }

    fun stop() {
        manager?.unregisterListener(this)
        monitor.reset()
    }

    override fun onSensorChanged(event: SensorEvent) {
        val t = event.timestamp + (System.nanoTime() - SystemClock.elapsedRealtimeNanos())
        val v = event.values
        when (kind) {
            Kind.GYROSCOPE -> monitor.onAngularVelocity(t, v[0], v[1], v[2])
            Kind.ROTATION_VECTOR -> {
                val q = FloatArray(4)
                SensorManager.getQuaternionFromVector(q, v) // w, x, y, z
                val p = lastQ
                val dt = (t - lastTime) / 1e9f
                if (p != null && dt > 0f && dt < 0.2f) {
                    // relative rotation conj(p) * q, small angle: omega = 2 * vector part / dt
                    val w = p[0] * q[0] + p[1] * q[1] + p[2] * q[2] + p[3] * q[3]
                    val x = p[0] * q[1] - p[1] * q[0] - p[2] * q[3] + p[3] * q[2]
                    val y = p[0] * q[2] + p[1] * q[3] - p[2] * q[0] - p[3] * q[1]
                    val z = p[0] * q[3] - p[1] * q[2] + p[2] * q[1] - p[3] * q[0]
                    val sign = if (w < 0f) -2f else 2f
                    monitor.onAngularVelocity(t, sign * x / dt, sign * y / dt, sign * z / dt)
                }
                lastQ = q
                lastTime = t
            }
            Kind.ACCELEROMETER -> {
                // low-passed gravity direction; its rotation approximates the phone's (not around
                // the vertical axis), and shaking shows up as well
                val n = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).takeIf { it > 1e-3f } ?: return
                val g = floatArrayOf(v[0] / n, v[1] / n, v[2] / n)
                val prev = gravity
                val dt = (t - lastTime) / 1e9f
                if (prev == null || dt <= 0f || dt >= 0.2f) {
                    gravity = g
                } else {
                    val a = 0.3f
                    val f = FloatArray(3) { prev[it] + a * (g[it] - prev[it]) }
                    val fn = sqrt(f[0] * f[0] + f[1] * f[1] + f[2] * f[2])
                    for (i in 0..2) f[i] /= fn
                    val cx = prev[1] * f[2] - prev[2] * f[1]
                    val cy = prev[2] * f[0] - prev[0] * f[2]
                    val cz = prev[0] * f[1] - prev[1] * f[0]
                    monitor.onAngularVelocity(t, cx / dt, cy / dt, cz / dt)
                    gravity = f
                }
                lastTime = t
            }
            Kind.NONE -> Unit
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        const val SAMPLING_PERIOD_US = 10_000
    }
}
