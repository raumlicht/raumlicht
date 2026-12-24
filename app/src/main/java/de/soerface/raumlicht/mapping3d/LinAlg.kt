package de.soerface.raumlicht.mapping3d

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** A 3D vector (doubles). Small and immutable; the reconstruction has at most a few thousand. */
@Serializable
data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Double) = Vec3(x * s, y * s, z * s)
    operator fun div(s: Double) = Vec3(x / s, y / s, z / s)
    operator fun unaryMinus() = Vec3(-x, -y, -z)
    infix fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    infix fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    val norm: Double get() = sqrt(x * x + y * y + z * z)
    fun normalized(): Vec3 = norm.let { if (it > 0) this / it else this }
    operator fun get(i: Int): Double = when (i) { 0 -> x; 1 -> y; else -> z }

    companion object {
        val ZERO = Vec3(0.0, 0.0, 0.0)
        val UP = Vec3(0.0, 1.0, 0.0)

        /** Angle between two directions, in radians. */
        fun angle(a: Vec3, b: Vec3): Double = acos(((a dot b) / (a.norm * b.norm)).coerceIn(-1.0, 1.0))
    }
}

/** A 3x3 matrix, row-major. Used for rotations. */
class Mat3(val m: DoubleArray = DoubleArray(9)) {
    operator fun get(r: Int, c: Int) = m[r * 3 + c]

    operator fun times(v: Vec3) = Vec3(
        m[0] * v.x + m[1] * v.y + m[2] * v.z,
        m[3] * v.x + m[4] * v.y + m[5] * v.z,
        m[6] * v.x + m[7] * v.y + m[8] * v.z,
    )

    operator fun times(o: Mat3): Mat3 {
        val r = DoubleArray(9)
        for (i in 0..2) for (j in 0..2) r[i * 3 + j] = m[i * 3] * o.m[j] + m[i * 3 + 1] * o.m[3 + j] + m[i * 3 + 2] * o.m[6 + j]
        return Mat3(r)
    }

    fun transposed() = Mat3(doubleArrayOf(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8]))

    /** Transposed times v (the inverse rotation). */
    fun tMul(v: Vec3) = Vec3(
        m[0] * v.x + m[3] * v.y + m[6] * v.z,
        m[1] * v.x + m[4] * v.y + m[7] * v.z,
        m[2] * v.x + m[5] * v.y + m[8] * v.z,
    )

    fun row(r: Int) = Vec3(m[r * 3], m[r * 3 + 1], m[r * 3 + 2])
    fun col(c: Int) = Vec3(m[c], m[3 + c], m[6 + c])

    /** Re-orthonormalizes (Gram-Schmidt on the rows) after many small updates. */
    fun orthonormalized(): Mat3 {
        val a = row(0).normalized()
        val b = (row(1) - a * (a dot row(1))).normalized()
        return fromRows(a, b, a cross b)
    }

    companion object {
        fun identity() = Mat3(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))
        fun fromRows(a: Vec3, b: Vec3, c: Vec3) = Mat3(doubleArrayOf(a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z))
        fun fromCols(a: Vec3, b: Vec3, c: Vec3) = Mat3(doubleArrayOf(a.x, b.x, c.x, a.y, b.y, c.y, a.z, b.z, c.z))

        /** Rotation about the y axis by [theta] (right-handed). */
        fun rotY(theta: Double): Mat3 {
            val c = cos(theta)
            val s = sin(theta)
            return Mat3(doubleArrayOf(c, 0.0, s, 0.0, 1.0, 0.0, -s, 0.0, c))
        }

        /** Rodrigues: rotation by the axis-angle vector [w]. */
        fun exp(w: Vec3): Mat3 {
            val t = w.norm
            if (t < 1e-12) return Mat3(doubleArrayOf(1.0, -w.z, w.y, w.z, 1.0, -w.x, -w.y, w.x, 1.0))
            val k = w / t
            val c = cos(t)
            val s = sin(t)
            val v = 1 - c
            return Mat3(
                doubleArrayOf(
                    c + k.x * k.x * v, k.x * k.y * v - k.z * s, k.x * k.z * v + k.y * s,
                    k.y * k.x * v + k.z * s, c + k.y * k.y * v, k.y * k.z * v - k.x * s,
                    k.z * k.x * v - k.y * s, k.z * k.y * v + k.x * s, c + k.z * k.z * v,
                ),
            )
        }
    }
}

/** A unit quaternion (w, x, y, z), e.g. from Android's rotation vector sensor. */
@Serializable
data class Quaternion(val w: Double, val x: Double, val y: Double, val z: Double) {
    /** The rotation matrix that rotates vectors by this quaternion. */
    fun toMatrix(): Mat3 {
        val n = sqrt(w * w + x * x + y * y + z * z).takeIf { it > 0 } ?: 1.0
        val a = w / n
        val b = x / n
        val c = y / n
        val d = z / n
        return Mat3(
            doubleArrayOf(
                1 - 2 * (c * c + d * d), 2 * (b * c - a * d), 2 * (b * d + a * c),
                2 * (b * c + a * d), 1 - 2 * (b * b + d * d), 2 * (c * d - a * b),
                2 * (b * d - a * c), 2 * (c * d + a * b), 1 - 2 * (b * b + c * c),
            ),
        )
    }

    companion object {
        fun fromMatrix(r: Mat3): Quaternion {
            val tr = r[0, 0] + r[1, 1] + r[2, 2]
            return if (tr > 0) {
                val s = sqrt(tr + 1.0) * 2
                Quaternion(0.25 * s, (r[2, 1] - r[1, 2]) / s, (r[0, 2] - r[2, 0]) / s, (r[1, 0] - r[0, 1]) / s)
            } else if (r[0, 0] > r[1, 1] && r[0, 0] > r[2, 2]) {
                val s = sqrt(1.0 + r[0, 0] - r[1, 1] - r[2, 2]) * 2
                Quaternion((r[2, 1] - r[1, 2]) / s, 0.25 * s, (r[0, 1] + r[1, 0]) / s, (r[0, 2] + r[2, 0]) / s)
            } else if (r[1, 1] > r[2, 2]) {
                val s = sqrt(1.0 + r[1, 1] - r[0, 0] - r[2, 2]) * 2
                Quaternion((r[0, 2] - r[2, 0]) / s, (r[0, 1] + r[1, 0]) / s, 0.25 * s, (r[1, 2] + r[2, 1]) / s)
            } else {
                val s = sqrt(1.0 + r[2, 2] - r[0, 0] - r[1, 1]) * 2
                Quaternion((r[1, 0] - r[0, 1]) / s, (r[0, 2] + r[2, 0]) / s, (r[1, 2] + r[2, 1]) / s, 0.25 * s)
            }
        }
    }
}

/** Smallest eigenvalue and its eigenvector of a symmetric 3x3 matrix (Jacobi rotations). */
internal fun smallestEigen(a: DoubleArray): Pair<Double, Vec3> {
    val m = a.copyOf()
    val v = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
    repeat(30) {
        var off = 0.0
        for ((p, q) in PAIRS) off += m[p * 3 + q] * m[p * 3 + q]
        if (off < 1e-30) return@repeat
        for ((p, q) in PAIRS) {
            val apq = m[p * 3 + q]
            if (abs(apq) < 1e-300) continue
            val theta = (m[q * 3 + q] - m[p * 3 + p]) / (2 * apq)
            val t = (if (theta >= 0) 1.0 else -1.0) / (abs(theta) + sqrt(theta * theta + 1))
            val c = 1 / sqrt(t * t + 1)
            val s = t * c
            for (k in 0..2) {
                val mkp = m[k * 3 + p]
                val mkq = m[k * 3 + q]
                m[k * 3 + p] = c * mkp - s * mkq
                m[k * 3 + q] = s * mkp + c * mkq
            }
            for (k in 0..2) {
                val mpk = m[p * 3 + k]
                val mqk = m[q * 3 + k]
                m[p * 3 + k] = c * mpk - s * mqk
                m[q * 3 + k] = s * mpk + c * mqk
            }
            for (k in 0..2) {
                val vkp = v[k * 3 + p]
                val vkq = v[k * 3 + q]
                v[k * 3 + p] = c * vkp - s * vkq
                v[k * 3 + q] = s * vkp + c * vkq
            }
        }
    }
    var best = 0
    for (i in 1..2) if (m[i * 4] < m[best * 4]) best = i
    return m[best * 4] to Vec3(v[best], v[3 + best], v[6 + best])
}

private val PAIRS = listOf(0 to 1, 0 to 2, 1 to 2)

/** Solves the symmetric positive definite system [a] x = [b] (n x n, row-major) in place; false if not SPD. */
internal fun choleskySolve(a: DoubleArray, b: DoubleArray, n: Int): Boolean {
    for (j in 0 until n) {
        var d = a[j * n + j]
        for (k in 0 until j) d -= a[j * n + k] * a[j * n + k]
        if (d <= 0.0 || d.isNaN()) return false
        val l = sqrt(d)
        a[j * n + j] = l
        for (i in j + 1 until n) {
            var s = a[i * n + j]
            for (k in 0 until j) s -= a[i * n + k] * a[j * n + k]
            a[i * n + j] = s / l
        }
    }
    for (i in 0 until n) {
        var s = b[i]
        for (k in 0 until i) s -= a[i * n + k] * b[k]
        b[i] = s / a[i * n + i]
    }
    for (i in n - 1 downTo 0) {
        var s = b[i]
        for (k in i + 1 until n) s -= a[k * n + i] * b[k]
        b[i] = s / a[i * n + i]
    }
    return true
}

/** Solves a small least-squares problem min |A x - b| via the normal equations (A: rows x n). */
internal fun leastSquares(rows: List<DoubleArray>, rhs: List<Double>, n: Int): DoubleArray? {
    val ata = DoubleArray(n * n)
    val atb = DoubleArray(n)
    for ((k, r) in rows.withIndex()) {
        for (i in 0 until n) {
            atb[i] += r[i] * rhs[k]
            for (j in 0 until n) ata[i * n + j] += r[i] * r[j]
        }
    }
    for (i in 0 until n) ata[i * n + i] *= 1 + 1e-12
    return if (choleskySolve(ata, atb, n)) atb else null
}
