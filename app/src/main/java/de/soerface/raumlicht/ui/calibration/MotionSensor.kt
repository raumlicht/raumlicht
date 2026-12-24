package de.soerface.raumlicht.ui.calibration

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import de.soerface.raumlicht.calibration.MotionMonitor
import kotlin.math.sqrt

/**
 * Feeds the phone's rotation rate into [monitor]: from the gyroscope if there is one, else
 * derived from the rotation vector, else (roughly) from the change of the gravity direction.
 * Sensor timestamps are moved to the [System.nanoTime] base of the camera frames.
 *
 * With [orientationSensors] (the 3D walk) it also listens to the accelerometer, for gravity
 * ([averageAccelerometer], [lowPassGravity]), and to the game rotation vector (else the rotation
 * vector), for the viewing direction ([rotationQuaternion]).
 */
class MotionSensor(
    context: Context,
    private val monitor: MotionMonitor,
    private val orientationSensors: Boolean = false,
) : SensorEventListener {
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

    /** Gravity and orientation for the 3D walk (only with [orientationSensors]). */
    private val accelSensor: Sensor? = if (orientationSensors) manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) else null
    private val rotationSensor: Sensor? = if (orientationSensors) {
        manager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: manager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    } else null

    private class Accel(val t: Long, val x: Float, val y: Float, val z: Float)
    private val accel = ArrayDeque<Accel>()
    private var lowPass: FloatArray? = null
    @Volatile private var quaternion: FloatArray? = null

    /** The sensor in use, for diagnostics. */
    fun describe(): String = (sensor?.let { "${kind.name.lowercase()} \"${it.name}\" (${it.vendor})" } ?: "no motion sensor") +
        (if (orientationSensors) ", orientation: " + (rotationSensor?.let { "\"${it.name}\"" } ?: "none") + ", gravity: " + (accelSensor?.let { "\"${it.name}\"" } ?: "none") else "")

    val hasRotation: Boolean get() = rotationSensor != null

    /** Mean accelerometer reading (device axes, m/s²) over (from, to] on the [System.nanoTime] base; null without samples. */
    fun averageAccelerometer(fromNanos: Long, toNanos: Long): FloatArray? = synchronized(accel) {
        var n = 0
        val sum = FloatArray(3)
        for (a in accel) if (a.t > fromNanos && a.t <= toNanos) {
            sum[0] += a.x; sum[1] += a.y; sum[2] += a.z; n++
        }
        if (n == 0) null else FloatArray(3) { sum[it] / n }
    }

    /** Low-pass filtered accelerometer (gravity) in device axes, or null. */
    fun lowPassGravity(): FloatArray? = synchronized(accel) { lowPass?.copyOf() }

    /** Latest rotation vector as a quaternion (w, x, y, z), device to world; null without one. */
    fun rotationQuaternion(): FloatArray? = quaternion?.copyOf()

    private var lastTime = 0L
    private var lastQ: FloatArray? = null
    private var gravity: FloatArray? = null

    fun start() {
        lastTime = 0L
        lastQ = null
        gravity = null
        sensor?.let { manager?.registerListener(this, it, SAMPLING_PERIOD_US) }
        accelSensor?.takeIf { it != sensor }?.let { manager?.registerListener(this, it, SAMPLING_PERIOD_US) }
        rotationSensor?.takeIf { it != sensor }?.let { manager?.registerListener(this, it, SAMPLING_PERIOD_US) }
    }

    fun stop() {
        manager?.unregisterListener(this)
        monitor.reset()
    }

    override fun onSensorChanged(event: SensorEvent) {
        val t = event.timestamp + (System.nanoTime() - SystemClock.elapsedRealtimeNanos())
        val v = event.values
        if (event.sensor == accelSensor) onAccelerometer(t, v)
        if (event.sensor == rotationSensor) {
            val q = FloatArray(4)
            SensorManager.getQuaternionFromVector(q, v)
            quaternion = q
        }
        if (event.sensor != sensor) return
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

    private fun onAccelerometer(t: Long, v: FloatArray) = synchronized(accel) {
        accel.addLast(Accel(t, v[0], v[1], v[2]))
        while (accel.size > 2 && accel.first().t < t - ACCEL_KEEP_NANOS) accel.removeFirst()
        val p = lowPass
        lowPass = if (p == null) floatArrayOf(v[0], v[1], v[2]) else FloatArray(3) { p[it] + LOW_PASS * (v[it] - p[it]) }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        const val SAMPLING_PERIOD_US = 10_000
        const val ACCEL_KEEP_NANOS = 20_000_000_000L
        const val LOW_PASS = 0.05f
    }
}
