package de.soerface.raumlicht.usb

import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.WledClient
import de.soerface.raumlicht.wled.WledInfo
import de.soerface.raumlicht.wled.WledState
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.Closeable
import java.io.IOException
import kotlin.math.ceil

/**
 * A serial port, blocking. On the phone a USB serial adapter (usb-serial-for-android, see
 * [AndroidSerialPort]); in tests a simulated WLED.
 */
interface SerialPort : Closeable {
    /** False for native USB CDC (ESP32-S2/S3/C3): there is no real baud rate, nothing to switch. */
    val hasBaudRate: Boolean

    @Throws(IOException::class)
    fun setBaudRate(baud: Int)

    /**
     * Writes [bytes]; returns how many the device took within [timeoutMillis] (fewer: it did not
     * keep up, the rest was not sent). Throws only if the port is gone.
     */
    @Throws(IOException::class)
    fun write(bytes: ByteArray, timeoutMillis: Int): Int

    /** Reads what has arrived, waiting at most [timeoutMillis] for the first byte; 0 on timeout. */
    @Throws(IOException::class)
    fun read(buffer: ByteArray, timeoutMillis: Int): Int

    /** Drops input that has not been read yet (best effort). */
    fun purgeInput() {}
}

/** Errors of the USB connection; the message starts with "USB:" (see `friendlyError`). */
open class UsbWledException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * A frame or request that did not get through this time (the link is busy, WLED did not take
 * the bytes in time); the link itself is fine. An output drops the frame and goes on.
 */
class UsbTransientException(message: String) : UsbWledException(message)

/** What WLED answers to a JSON command with `"v":true` over serial. */
@Serializable
data class SerialReply(val state: WledState = WledState(), val info: WledInfo = WledInfo())

/**
 * WLED's serial protocol (wled00/wled_serial.cpp): one command byte in the parser's idle state.
 * `v` answers "WLED <build>", 0xB0..0xB7 switch the baud rate (not saved), `{` starts a JSON
 * command, `A` an Adalight frame. Pure functions, unit-tested.
 */
object WledSerial {
    const val DEFAULT_BAUD = 115_200

    /** The rates of the command bytes 0xB0..0xB7, in that order. */
    val BAUD_RATES = listOf(115_200, 230_400, 460_800, 500_000, 576_000, 921_600, 1_000_000, 1_500_000)

    /**
     * Rates the app switches to for streaming: the smallest that carries [STREAM_FPS] is used
     * (WLED's receive buffer is 256 bytes: the faster the rate, the less time it has to empty
     * it). Not above 921600: CP2102 and many CH340 boards are unreliable there.
     */
    val STREAM_RATES = listOf(230_400, 460_800, 921_600)
    const val STREAM_FPS = 50

    const val VERSION_COMMAND = 'v'.code.toByte()

    /** The command byte that switches WLED to [baud], or null if WLED has none for it. */
    fun baudCommand(baud: Int): Byte? = BAUD_RATES.indexOf(baud).takeIf { it >= 0 }?.let { (0xB0 + it).toByte() }

    private val VERSION = Regex("WLED ([0-9A-Za-z._\\-]+)")

    /** The build from WLED's answer to `v` ("WLED 2612142"), null if [line] is not one. */
    fun parseVersion(line: String): String? = VERSION.find(line)?.groupValues?.get(1)

    /** Bytes of one Adalight frame of [leds] LEDs. */
    fun frameBytes(leds: Int): Int = 6 + 3 * leds

    /** Bits on the wire per byte (start, 8 data, stop). */
    private const val BITS_PER_BYTE = 10

    /** Time one frame of [bytes] takes on the wire at [baud], in ms (rounded up). */
    fun wireMillis(bytes: Int, baud: Int): Long = ceil(bytes * BITS_PER_BYTE * 1000.0 / baud).toLong()

    /** The rate that streams [leds] LEDs at [fps] (the smallest of [STREAM_RATES] that does, else the largest). */
    fun rateFor(leds: Int, fps: Int = STREAM_FPS): Int {
        val need = frameBytes(leds).toLong() * BITS_PER_BYTE * fps
        return STREAM_RATES.firstOrNull { it >= need } ?: STREAM_RATES.last()
    }

    /**
     * An Adalight frame: "Ada", LED count - 1 (high, low byte), checksum high ^ low ^ 0x55, then
     * R, G, B per LED. (Not TPM2: WLED computes its LED count as hi*256/3 + lo/3, which is
     * wrong for many lengths.)
     */
    fun adalight(frame: LedFrame): ByteArray {
        val n = frame.size
        require(n in 1..65536) { "Adalight carries 1..65536 LEDs, not $n" }
        val out = ByteArray(frameBytes(n))
        val hi = ((n - 1) shr 8) and 0xFF
        val lo = (n - 1) and 0xFF
        out[0] = 'A'.code.toByte()
        out[1] = 'd'.code.toByte()
        out[2] = 'a'.code.toByte()
        out[3] = hi.toByte()
        out[4] = lo.toByte()
        out[5] = (hi xor lo xor 0x55).toByte()
        val rgb = frame.toRgbBytes()
        System.arraycopy(rgb, 0, out, 6, rgb.size)
        return out
    }

    /**
     * A JSON command as sent: the object, then one byte more (WLED discards one byte after the
     * JSON: `Serial.read()` at the end of its parser loop).
     */
    fun jsonCommand(json: String): ByteArray {
        require(json.startsWith("{")) { "not a JSON object: $json" }
        return (json + "\n").toByteArray(Charsets.UTF_8)
    }

    /**
     * WLED's answer to a JSON command, if [line] is one: null for other lines (debug output),
     * an exception for `{"error":n}`.
     */
    fun parseReply(line: String): SerialReply? {
        val t = line.trim()
        if (!t.startsWith("{")) return null
        val obj: JsonObject = try {
            WledClient.json.parseToJsonElement(t).jsonObject
        } catch (e: Exception) {
            return null // a line cut off or garbled
        }
        obj["error"]?.let { throw UsbWledException("USB: WLED reports JSON error ${it.jsonPrimitive.content}") }
        if ("info" !in obj && "state" !in obj) return null
        return try {
            WledClient.json.decodeFromJsonElement(SerialReply.serializer(), obj)
        } catch (e: Exception) {
            null
        }
    }
}

/** Splits received bytes into lines ("\n", a "\r" before it is dropped). Bytes are read as Latin-1, so garbage never fails. */
class LineReader(private val maxLine: Int = 64 * 1024) {
    private val buf = StringBuilder()

    /** Adds [n] bytes of [bytes] and returns the lines completed by them. */
    fun feed(bytes: ByteArray, n: Int = bytes.size): List<String> {
        var out: MutableList<String>? = null
        for (i in 0 until n) {
            val c = (bytes[i].toInt() and 0xFF).toChar()
            if (c == '\n') {
                val line = if (buf.endsWith('\r')) buf.substring(0, buf.length - 1) else buf.toString()
                buf.setLength(0)
                (out ?: mutableListOf<String>().also { out = it }) += line
            } else if (buf.length < maxLine) {
                buf.append(c)
            }
        }
        return out ?: emptyList()
    }

    fun clear() = buf.setLength(0)
}
