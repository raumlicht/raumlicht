package de.soerface.ledstrip.wled

/**
 * One frame of LED colors: an RGB color per LED, packed as `0xRRGGBB` ints.
 * Immutable; compare frames with [equals].
 */
class LedFrame private constructor(private val colors: IntArray) {
    val size: Int get() = colors.size

    /** Color of LED [index] as `0xRRGGBB`. */
    operator fun get(index: Int): Int = colors[index]

    /** Raw RGB bytes, 3 per LED (the DDP payload). */
    fun toRgbBytes(): ByteArray {
        val out = ByteArray(colors.size * 3)
        for (i in colors.indices) {
            val c = colors[i]
            out[i * 3] = (c shr 16).toByte()
            out[i * 3 + 1] = (c shr 8).toByte()
            out[i * 3 + 2] = c.toByte()
        }
        return out
    }

    fun toIntArray(): IntArray = colors.copyOf()

    override fun equals(other: Any?): Boolean = other is LedFrame && colors.contentEquals(other.colors)
    override fun hashCode(): Int = colors.contentHashCode()
    override fun toString(): String =
        "LedFrame(${colors.size} LEDs: ${colors.take(8).joinToString { "%06x".format(it) }}${if (colors.size > 8) ", ..." else ""})"

    companion object {
        /** Builds a frame of [count] LEDs, [color] returns `0xRRGGBB` for each index. */
        inline operator fun invoke(count: Int, color: (Int) -> Int): LedFrame =
            fromColors(IntArray(count) { color(it) and 0xFFFFFF })

        fun solid(count: Int, color: Int): LedFrame = LedFrame(count) { color }

        fun black(count: Int): LedFrame = fromColors(IntArray(count))

        /** Wraps [colors] without copying; the caller must not modify the array afterwards. */
        fun fromColors(colors: IntArray): LedFrame = LedFrame(colors)

        /** Decodes RGB bytes (3 per LED); missing trailing bytes are black. */
        fun fromRgbBytes(bytes: ByteArray, count: Int = bytes.size / 3): LedFrame = LedFrame(count) { i ->
            fun b(j: Int) = if (j < bytes.size) bytes[j].toInt() and 0xFF else 0
            (b(i * 3) shl 16) or (b(i * 3 + 1) shl 8) or b(i * 3 + 2)
        }
    }
}

fun rgb(r: Int, g: Int, b: Int): Int =
    ((r.coerceIn(0, 255)) shl 16) or ((g.coerceIn(0, 255)) shl 8) or b.coerceIn(0, 255)
