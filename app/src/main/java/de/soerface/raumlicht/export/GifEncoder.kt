package de.soerface.raumlicht.export

import java.io.ByteArrayOutputStream

/** The colours of a GIF frame: at most [MAX] (`0xRRGGBB` as written to the file); one more slot is kept for "unchanged". */
class GifPalette(val colors: IntArray) {
    init {
        require(colors.size in 1..MAX) { "${colors.size} colours" }
    }

    /** Index meaning "leave this pixel as it is". */
    val transparent: Int get() = colors.size

    /** Bits per index: the table has `1 shl bits` entries, the last used one is [transparent]. */
    val bits: Int = (2..8).first { (1 shl it) > colors.size }

    val tableBytes: Int get() = 3 shl bits

    companion object {
        const val MAX = 255
    }
}

/** The GIF got larger than the writer's limit. */
class GifTooLargeException(val framesWritten: Int, val bytes: Int) : Exception("GIF larger than the limit after $framesWritten frames")

/**
 * Writes an animated GIF for the decoder in WLED's "Image" effect (AnimatedGIF 1.4.7 without a
 * frame buffer): every frame draws over the one before (disposal 1), pixels that keep their colour
 * are transparent when that is smaller, only the changed rectangle is written, and a frame without
 * changes makes the one before last longer. The first frame is complete, so the loop restarts cleanly.
 *
 * @param global the palette of all frames, or null if every frame brings its own.
 * @param limit bytes the finished file may have; [add] throws [GifTooLargeException] beyond it.
 */
class GifWriter(private val width: Int, private val height: Int, private val global: GifPalette?, private val limit: Int = Int.MAX_VALUE) {
    private val out = ByteArrayOutputStream()
    private val shown = IntArray(width * height) { -1 }
    private val lzw = LzwEncoder()
    private val crop = IntArray(width * height)
    private var lastDelay = 0
    /** Where the last frame's delay is in the file, to make it longer. */
    private var delayAt = -1
    private var delayPatches = ArrayList<Pair<Int, Int>>()

    /** Frames in the file (unchanged ones are merged). */
    var frames = 0
        private set

    val size: Int get() = out.size() + 1

    init {
        require(width in 1..0xFFFF && height in 1..0xFFFF)
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        short(width)
        short(height)
        out.write(if (global != null) 0xF0 or (global.bits - 1) else 0x70)
        out.write(0)
        out.write(0)
        global?.let(::table)
        // loop forever (WLED always does; this is for viewers)
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 11))
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(3, 1, 0, 0, 0))
    }

    /** Adds a frame of palette [indices] (row by row), shown for [delayCs] hundredths of a second. */
    fun add(indices: IntArray, delayCs: Int, palette: GifPalette = global!!) {
        require(indices.size == shown.size)
        val first = frames == 0
        var x0 = width
        var x1 = -1
        var y0 = height
        var y1 = -1
        for (i in indices.indices) {
            if (first || palette.colors[indices[i]] != shown[i]) {
                val x = i % width
                val y = i / width
                if (x < x0) x0 = x
                if (x > x1) x1 = x
                if (y < y0) y0 = y
                if (y > y1) y1 = y
            }
        }
        if (x1 < 0 && lastDelay + delayCs <= 0xFFFF) {
            lastDelay += delayCs
            delayPatches[delayPatches.size - 1] = delayAt to lastDelay
            return
        }
        if (x1 < 0) {
            x0 = 0; x1 = 0; y0 = 0; y1 = 0
        }
        val w = x1 - x0 + 1
        val h = y1 - y0 + 1
        var n = 0
        var unchanged = 0
        for (y in y0..y1) for (x in x0..x1) {
            val i = y * width + x
            if (palette.colors[indices[i]] == shown[i]) unchanged++
            crop[n++] = indices[i]
        }
        var data = lzw.encode(crop, n, palette.bits)
        var transparency = false
        if (unchanged > 0) {
            n = 0
            for (y in y0..y1) for (x in x0..x1) {
                val i = y * width + x
                crop[n++] = if (palette.colors[indices[i]] == shown[i]) palette.transparent else indices[i]
            }
            val delta = lzw.encode(crop, n, palette.bits)
            if (delta.size < data.size) {
                data = delta
                transparency = true
            }
        }
        val local = palette !== global
        val bytes = 8 + 10 + 1 + (if (local) palette.tableBytes else 0) + data.size + (data.size + 254) / 255 + 1
        if (size + bytes > limit) throw GifTooLargeException(frames, size)

        out.write(byteArrayOf(0x21, 0xF9.toByte(), 4, if (transparency) 5 else 4))
        delayAt = out.size()
        lastDelay = delayCs
        delayPatches.add(delayAt to lastDelay)
        short(delayCs)
        out.write(if (transparency) palette.transparent else 0)
        out.write(0)
        out.write(0x2C)
        short(x0)
        short(y0)
        short(w)
        short(h)
        out.write(if (local) 0x80 or (palette.bits - 1) else 0)
        if (local) table(palette)
        out.write(palette.bits)
        var p = 0
        while (p < data.size) {
            val c = minOf(255, data.size - p)
            out.write(c)
            out.write(data, p, c)
            p += c
        }
        out.write(0)
        for (i in indices.indices) shown[i] = palette.colors[indices[i]]
        frames++
    }

    /** The finished file. */
    fun finish(): ByteArray {
        out.write(0x3B)
        val bytes = out.toByteArray()
        for ((at, delay) in delayPatches) {
            bytes[at] = delay.toByte()
            bytes[at + 1] = (delay shr 8).toByte()
        }
        return bytes
    }

    private fun short(v: Int) {
        out.write(v and 0xFF)
        out.write(v shr 8)
    }

    private fun table(p: GifPalette) {
        for (i in 0 until (1 shl p.bits)) {
            val c = if (i < p.colors.size) p.colors[i] else 0
            out.write(c shr 16)
            out.write((c shr 8) and 0xFF)
            out.write(c and 0xFF)
        }
    }
}

/** GIF's LZW with codes up to 12 bits; the dictionary starts over when it is full. */
internal class LzwEncoder {
    private val keys = IntArray(HASH)
    private val codes = IntArray(HASH)
    private var buf = ByteArray(1024)
    private var len = 0
    private var acc = 0
    private var accBits = 0

    /** The code stream for the first [n] of [pixels] (each below `1 shl bits`), not yet in blocks. */
    fun encode(pixels: IntArray, n: Int, bits: Int): ByteArray {
        len = 0
        acc = 0
        accBits = 0
        val clear = 1 shl bits
        var size = bits + 1
        var next = clear + 2
        keys.fill(-1)
        put(clear, size)
        var prefix = pixels[0]
        for (i in 1 until n) {
            val c = pixels[i]
            val key = (prefix shl 8) or c
            var h = (key * -1640531535) ushr 19
            while (keys[h] != -1 && keys[h] != key) h = (h + 1) and (HASH - 1)
            if (keys[h] == key) {
                prefix = codes[h]
                continue
            }
            put(prefix, size)
            if (next < 4096) {
                keys[h] = key
                codes[h] = next
                // the decoder is one entry behind: it needs the longer code one step later
                if (next == (1 shl size)) size++
                next++
            } else {
                put(clear, size)
                keys.fill(-1)
                size = bits + 1
                next = clear + 2
            }
            prefix = c
        }
        put(prefix, size)
        if (next == (1 shl size) && size < 12) size++
        put(clear + 1, size)
        if (accBits > 0) byte(acc)
        return buf.copyOf(len)
    }

    private fun put(code: Int, size: Int) {
        acc = acc or (code shl accBits)
        accBits += size
        while (accBits >= 8) {
            byte(acc)
            acc = acc ushr 8
            accBits -= 8
        }
    }

    private fun byte(v: Int) {
        if (len == buf.size) buf = buf.copyOf(len * 2)
        buf[len++] = v.toByte()
    }

    private companion object {
        const val HASH = 1 shl 13
    }
}
