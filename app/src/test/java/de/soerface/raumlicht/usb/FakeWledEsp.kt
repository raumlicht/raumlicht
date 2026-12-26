package de.soerface.raumlicht.usb

import de.soerface.raumlicht.wled.LedFrame
import java.io.IOException

/**
 * A simulated ESP running WLED, seen through a USB serial adapter: [SerialPort] for the link.
 * The parser follows handleSerial() in wled00/wled_serial.cpp (v, 0xB0..0xB7, '{' JSON with the
 * discarded byte after it, Adalight). Time is simulated: [now] advances when a read waits.
 *
 * Bytes sent at a baud rate other than WLED's are lost (framing errors), and WLED's answers then
 * arrive as garbage. [replyLimit]: the adapter garbles WLED's answers above this rate (bytes to
 * WLED still get through).
 *
 * A slow consumer (the ESP32-C3's USB-Serial/JTAG, WLED reading between LED updates):
 * [takePerMs] bytes per simulated ms at most, and nothing while [stallUntil]; a write then takes
 * only what fits in its timeout (a partial write, as usb-serial-for-android reports it).
 */
class FakeWledEsp(
    var leds: Int = 139,
    val mac: String = "a8032a1b2c3d",
    var name: String = "Wohnzimmer",
    /** Native USB (no baud rate). */
    val native: Boolean = false,
    /** WLED is booting until then (ms): input is ignored. */
    var bootUntil: Long = 0,
    /** WLED can send (serialCanTX: GPIO1 not used by LEDs). */
    var canTx: Boolean = true,
    var replyLimit: Int = Int.MAX_VALUE,
    /** Lines WLED's debug output puts before every answer. */
    var debugLines: List<String> = emptyList(),
    /** Bytes WLED takes per simulated ms (slow CDC). */
    var takePerMs: Int = Int.MAX_VALUE,
    /** WLED takes nothing until then (ms): busy with something else. */
    var stallUntil: Long = 0,
    /**
     * Native USB as the ESP32-C3 has it (Arduino core 2.0.x HWCDC): bytes go into a queue of
     * this size; what arrives while it is full is lost (no flow control). WLED empties it
     * whenever its loop is not busy ([busyUntil]).
     */
    var rxQueue: Int = Int.MAX_VALUE,
    /** After showing a frame, WLED's loop is busy this long (ms) before it reads again. */
    var showMillis: Long = 0,
    /** Called with every frame WLED shows (as its parser read it: misaligned bytes give wrong pixels). */
    val onFrame: ((LedFrame) -> Unit)? = null,
) : SerialPort {
    /** WLED's loop does something else until then (ms): bytes wait in the queue. */
    var busyUntil = 0L
    /** WLED's loop is busy for [busyFor] ms every [busyEvery] ms (Wi-Fi, the web server). */
    var busyEvery = 0L
    var busyFor = 0L
    /** Outside time (ms) the fake's clock never falls behind (a simulation's virtual time). */
    var timeSource: (() -> Long)? = null

    private fun sync() {
        timeSource?.let { now = maxOf(now, it()) }
        if (busyEvery > 0 && now % busyEvery < busyFor) busyUntil = maxOf(busyUntil, now - now % busyEvery + busyFor)
    }
    /** Bytes lost because the queue was full. */
    var lost = 0
    /** When bytes were lost (ms of [now]). */
    val lostAt = mutableListOf<Long>()
    private val queue = ArrayDeque<Byte>()

    /** WLED's loop reads what is queued, if it is not busy. */
    fun drain() {
        sync()
        while (queue.isNotEmpty() && now >= busyUntil) byte(queue.removeFirst().toInt() and 0xFF)
    }

    private fun arrive(b: Byte) {
        received += b
        if (queue.isEmpty() && now >= busyUntil) {
            byte(b.toInt() and 0xFF)
        } else if (queue.size < rxQueue) {
            queue.addLast(b)
        } else {
            if (lostAt.lastOrNull() != now) lostAt += now
            lost++
        }
    }
    var now = 0L
    var espBaud = WledSerial.DEFAULT_BAUD
    var hostBaud = WledSerial.DEFAULT_BAUD
    var unplugged = false
    var on = true
    var live = false
    val frames = mutableListOf<LedFrame>()
    val received = mutableListOf<Byte>()
    var jsonRequests = 0
    var versionRequests = 0
    var closed = false

    private val out = ArrayDeque<Byte>()

    private enum class St { A, D, AA, HI, LO, CHK, R, G, B, JSON, SKIP }
    private var st = St.A
    private var count = 0
    private var check = 0
    private var hi = 0
    private val pixels = ArrayList<Int>()
    private var r = 0
    private var g = 0
    private val json = StringBuilder()
    private var depth = 0

    override val hasBaudRate: Boolean get() = !native

    private fun matched(): Boolean = native || hostBaud == espBaud

    fun reboot() {
        espBaud = WledSerial.DEFAULT_BAUD
        st = St.A
        out.clear()
    }

    override fun setBaudRate(baud: Int) {
        if (unplugged) throw IOException("USB device gone")
        hostBaud = baud
    }

    /** Write calls that took less than they were given. */
    var partialWrites = 0

    override fun write(bytes: ByteArray, timeoutMillis: Int): Int {
        if (unplugged) throw IOException("USB device gone")
        sync()
        if (now < bootUntil || !matched()) return bytes.size
        val end = now + timeoutMillis
        if (now < stallUntil) {
            if (stallUntil >= end) {
                now = end
                partialWrites++
                return 0
            }
            now = stallUntil
        }
        val room = if (takePerMs == Int.MAX_VALUE) Long.MAX_VALUE else (end - now) * takePerMs
        val n = minOf(bytes.size.toLong(), room).toInt()
        if (takePerMs != Int.MAX_VALUE) now += (n + takePerMs - 1) / takePerMs
        drain()
        for (i in 0 until n) arrive(bytes[i])
        if (n < bytes.size) {
            now = end
            partialWrites++
        }
        return n
    }

    /** Whether WLED's Adalight parser waits for a frame header (not inside a frame or command). */
    val idle: Boolean get() = st == St.A && queue.isEmpty()

    override fun read(buffer: ByteArray, timeoutMillis: Int): Int {
        if (unplugged) throw IOException("USB device gone")
        drain()
        if (out.isEmpty() && queue.isNotEmpty()) {
            // WLED gets to the queue when its loop is free
            now = maxOf(now, busyUntil)
            drain()
        }
        if (out.isEmpty()) {
            now += timeoutMillis
            return 0
        }
        var n = 0
        while (n < buffer.size && out.isNotEmpty()) buffer[n++] = out.removeFirst()
        return n
    }

    override fun close() {
        closed = true
    }

    private fun send(text: String) {
        if (!canTx) return
        val garbled = !matched() || (!native && espBaud > replyLimit)
        for (c in debugLines.joinToString("") { "$it\r\n" } + text) {
            out.addLast(if (garbled) (c.code * 7 + 3).toByte().let { if (it == '\n'.code.toByte()) 0 else it } else c.code.toByte())
        }
    }

    private fun byte(b: Int) {
        when (st) {
            St.A -> when {
                b == 'A'.code -> st = St.D
                b == 'v'.code -> { versionRequests++; send("WLED 2612142\r\n") }
                b in 0xB0..0xB7 -> {
                    val rate = WledSerial.BAUD_RATES[b - 0xB0]
                    if (rate != espBaud) {
                        send("Baud is now $rate\r\n")
                        espBaud = rate
                    }
                }
                b == '{'.code -> { st = St.JSON; json.setLength(0); json.append('{'); depth = 1 }
            }
            St.D -> st = if (b == 'd'.code) St.AA else St.A
            St.AA -> st = if (b == 'a'.code) St.HI else St.A
            St.HI -> { hi = b; count = b * 256; check = b; st = St.LO }
            St.LO -> { count += b + 1; check = check xor b xor 0x55; st = St.CHK; pixels.clear() }
            St.CHK -> st = if (check == b) St.R else St.A
            St.R -> { r = b; st = St.G }
            St.G -> { g = b; st = St.B }
            St.B -> {
                pixels += (r shl 16) or (g shl 8) or b
                if (--count > 0) st = St.R else {
                    val f = LedFrame.fromColors(pixels.toIntArray())
                    frames += f
                    onFrame?.invoke(f)
                    live = true
                    st = St.A
                    if (showMillis > 0) busyUntil = now + showMillis
                }
            }
            St.JSON -> {
                json.append(b.toChar())
                if (b == '{'.code) depth++
                if (b == '}'.code && --depth == 0) {
                    st = St.SKIP // Serial.read() at the end of the loop discards the next byte
                    handleJson(json.toString())
                }
            }
            St.SKIP -> st = St.A
        }
    }

    private fun handleJson(s: String) {
        jsonRequests++
        if ("\"on\":true" in s) on = true
        if ("\"on\":false" in s) on = false
        if ("\"live\":false" in s) live = false
        if ("\"v\":true" !in s) return
        send(
            """{"state":{"on":$on,"bri":128,"transition":7,"seg":[{"id":0,"start":0,"stop":$leds}]},""" +
                """"info":{"ver":"16.1.0","vid":2612142,"leds":{"count":$leds,"rgbw":false,"fps":42},"name":"$name","live":$live,"lm":"${if (live) "USB Adalight/TPM2" else ""}","brand":"WLED","product":"FOSS","mac":"$mac","ip":""}}""" + "\r\n",
        )
    }
}
