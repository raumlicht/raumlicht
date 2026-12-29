package de.soerface.raumlicht.export

/** A small GIF decoder written from the GIF89a specification, to check [GifWriter] independently. */
class GifReader(private val b: ByteArray) {
    /** The whole picture after a frame, and how long it is shown. */
    class Frame(val pixels: IntArray, val delayCs: Int)

    var width = 0
        private set
    var height = 0
        private set
    var loops = false
        private set
    private var at = 0

    fun frames(): List<Frame> {
        check(String(b, 0, 6, Charsets.US_ASCII) == "GIF89a")
        at = 6
        width = short()
        height = short()
        val flags = byte()
        at += 2
        val global = if (flags and 0x80 != 0) table(flags) else null
        val screen = IntArray(width * height)
        val frames = ArrayList<Frame>()
        var delay = 0
        var transparent = -1
        while (true) {
            when (val block = byte()) {
                0x21 -> {
                    val label = byte()
                    val data = blocks()
                    if (label == 0xF9) {
                        val f = data[0].toInt()
                        check((f shr 2) and 7 == 1) { "disposal" }
                        delay = (data[1].toInt() and 0xFF) or ((data[2].toInt() and 0xFF) shl 8)
                        transparent = if (f and 1 != 0) data[3].toInt() and 0xFF else -1
                    } else if (label == 0xFF && String(data, 0, 11, Charsets.US_ASCII) == "NETSCAPE2.0") {
                        loops = data[12].toInt() == 0 && data[13].toInt() == 0
                    }
                }
                0x2C -> {
                    val x0 = short()
                    val y0 = short()
                    val w = short()
                    val h = short()
                    check(x0 + w <= width && y0 + h <= height)
                    val f = byte()
                    check(f and 0x40 == 0) { "interlaced" }
                    val colors = if (f and 0x80 != 0) table(f) else global!!
                    val bits = byte()
                    val px = lzw(blocks(), bits, w * h)
                    for (i in px.indices) if (px[i] != transparent) screen[(y0 + i / w) * width + x0 + i % w] = colors[px[i]]
                    frames.add(Frame(screen.clone(), delay))
                }
                0x3B -> {
                    check(at == b.size) { "bytes after the end" }
                    return frames
                }
                else -> error("block $block at ${at - 1}")
            }
        }
    }

    private fun byte(): Int = b[at++].toInt() and 0xFF
    private fun short(): Int = byte() or (byte() shl 8)
    private fun table(flags: Int) = IntArray(2 shl (flags and 7)) { (byte() shl 16) or (byte() shl 8) or byte() }

    private fun blocks(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val n = byte()
            if (n == 0) return out.toByteArray()
            out.write(b, at, n)
            at += n
        }
    }

    private fun lzw(data: ByteArray, bits: Int, count: Int): IntArray {
        val clear = 1 shl bits
        val out = IntArray(count)
        var n = 0
        var acc = 0L
        var have = 0
        var p = 0
        var size = bits + 1
        val table = ArrayList<IntArray>()
        var last: IntArray? = null
        fun reset() {
            table.clear()
            repeat(clear + 2) { table.add(intArrayOf(it)) }
            size = bits + 1
            last = null
        }
        reset()
        while (true) {
            while (have < size) {
                acc = acc or ((data[p++].toLong() and 0xFF) shl have)
                have += 8
            }
            val code = (acc and ((1L shl size) - 1)).toInt()
            acc = acc shr size
            have -= size
            if (code == clear) {
                reset()
                continue
            }
            if (code == clear + 1) break
            val prev = last
            val s = when {
                code < table.size -> table[code]
                code == table.size && prev != null -> prev + prev[0]
                else -> error("code $code of ${table.size}")
            }
            if (prev != null && table.size < 4096) {
                table.add(prev + s[0])
                if (table.size == (1 shl size) && size < 12) size++
            }
            for (v in s) out[n++] = v
            last = s
        }
        check(n == count) { "$n of $count pixels" }
        check(p == data.size) { "${data.size - p} bytes left" }
        return out
    }
}
