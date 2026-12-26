package de.soerface.raumlicht.usb

import de.soerface.raumlicht.wled.WledInfo
import de.soerface.raumlicht.wled.WledState
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * WLED on a serial port: finds it ([connect]: the baud rate it listens at, then its info over
 * the JSON API), switches to a rate fast enough for its LEDs, and then carries JSON commands and
 * Adalight frames, one at a time (a lock: a frame never cuts into a JSON reply).
 *
 * Blocking; call it from an IO thread. [clock] and [sleep] are injected so the tests run against a
 * simulated WLED without waiting.
 *
 * A port error (cable pulled) or three unanswered requests in a row (WLED restarted, and so went
 * back to 115200 baud) make the link [Phase.LOST]: [connect] again.
 */
class SerialWledLink(
    val port: SerialPort,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) : Closeable {
    enum class Phase { NEW, DETECTING, READY, LOST, CLOSED }

    @Volatile var phase: Phase = Phase.NEW
        private set

    /** The rate the port is set to (and, once [Phase.READY], WLED listens at). */
    @Volatile var baud: Int = WledSerial.DEFAULT_BAUD
        private set

    /** WLED's build from its answer to `v`. */
    @Volatile var version: String? = null
        private set

    @Volatile var info: WledInfo? = null
        private set
    @Volatile var state: WledState? = null
        private set
    @Volatile private var infoAt = 0L

    /** What [connect] did, step by step (shown in the finder's USB row). */
    @Volatile var steps: List<String> = emptyList()
        private set

    @Volatile var framesSent = 0L
        private set
    @Volatile var frameErrors = 0L
        private set

    private var noAnswers = 0
    private val lock = ReentrantLock()
    private val reader = LineReader()
    private val buf = ByteArray(4096)

    private fun step(s: String) {
        steps = (steps + s).takeLast(12)
    }

    /**
     * Finds WLED on the port and makes the link ready: `v` at 115200 baud for [bootMillis] (WLED
     * may just be booting: the cable powers it), then at the other rates; its info over JSON; then
     * the rate for its LED count ([WledSerial.rateFor]), checked with `v`, else the next lower one.
     * Throws [UsbWledException] with what went wrong.
     */
    fun connect(bootMillis: Long = 6_000): WledInfo = lock.withLock {
        phase = Phase.DETECTING
        steps = emptyList()
        noAnswers = 0
        try {
            val v = detect(bootMillis) ?: throw UsbWledException(
                if (port.hasBaudRate) "USB: no answer from WLED at any baud rate" else "USB: no answer from WLED on native USB",
            )
            version = v
            step("$baud: WLED $v")
            val reply = requestLocked("{\"v\":true}") ?: requestLocked("{\"v\":true}")
                ?: throw UsbWledException("USB: WLED $v answers, but not to JSON commands")
            remember(reply)
            step("${reply.info.name.ifBlank { "WLED" }}, ${reply.info.leds.count} LEDs")
            upgrade(WledSerial.rateFor(reply.info.leds.count.coerceAtLeast(1)))
            phase = Phase.READY
            reply.info
        } catch (e: IOException) {
            if (phase != Phase.CLOSED) phase = Phase.LOST
            if (e is UsbWledException) throw e
            throw UsbWledException("USB: ${e.message ?: e}", e)
        }
    }

    /** `v` at 115200 for [bootMillis], then once more at every rate; null if nothing answers. */
    private fun detect(bootMillis: Long): String? {
        setBaud(WledSerial.DEFAULT_BAUD)
        val end = clock() + bootMillis
        do {
            askVersion(300)?.let { return it }
        } while (clock() < end)
        if (!port.hasBaudRate) return null
        // the rate may still be switched from an earlier connection (WLED powered on its own),
        // or a frame cut off half-way swallows our bytes: a round with zeros first (ignored by
        // WLED's idle parser, they complete such a frame)
        for (round in 0..1) {
            for (rate in WledSerial.BAUD_RATES) {
                if (round == 0 && rate == WledSerial.DEFAULT_BAUD) continue
                setBaud(rate)
                if (round == 1) port.write(ByteArray(FLUSH_BYTES), 500)
                (askVersion(250) ?: askVersion(250))?.let { return it }
            }
        }
        return null
    }

    /** Sends `v` and waits up to [timeoutMillis] for "WLED <build>". */
    private fun askVersion(timeoutMillis: Long): String? {
        port.purgeInput()
        reader.clear()
        port.write(byteArrayOf(WledSerial.VERSION_COMMAND), 200)
        return readLine(timeoutMillis) { WledSerial.parseVersion(it) }
    }

    /** Reads lines until [match] returns non-null or [timeoutMillis] passed. */
    private fun <T> readLine(timeoutMillis: Long, match: (String) -> T?): T? {
        val end = clock() + timeoutMillis
        while (true) {
            val left = end - clock()
            if (left <= 0) return null
            val n = port.read(buf, left.coerceIn(1, 100).toInt())
            if (n > 0) for (line in reader.feed(buf, n)) match(line)?.let { return it }
        }
    }

    private fun setBaud(rate: Int) {
        if (port.hasBaudRate) port.setBaudRate(rate)
        baud = rate
    }

    /** Switches to [target] (or the next lower stream rate that works); stays where it is if that is fast enough. */
    private fun upgrade(target: Int) {
        if (!port.hasBaudRate) {
            step("native USB: no baud rate to switch")
            return
        }
        if (baud >= target) return
        for (rate in WledSerial.STREAM_RATES.filter { it in (baud + 1)..target }.sortedDescending()) {
            val code = WledSerial.baudCommand(rate) ?: continue
            port.purgeInput()
            reader.clear()
            port.write(byteArrayOf(code), 200)
            // "Baud is now <rate>", still at the old rate (not there if WLED cannot send)
            readLine(300) { it.takeIf { l -> "Baud is now" in l } }
            sleep(20)
            setBaud(rate)
            if ((askVersion(300) ?: askVersion(300)) != null) {
                step("→ $rate baud")
                return
            }
            step("$rate baud failed")
            // it switched, but its answers do not come through: ask it back to 115200 at this
            // rate (our bytes may still reach it), then see where it is
            WledSerial.baudCommand(WledSerial.DEFAULT_BAUD)?.let { back -> port.write(byteArrayOf(back), 200) }
            sleep(20)
            detect(1_000) ?: throw UsbWledException("USB: WLED stopped answering after switching to $rate baud")
            if (baud == rate) return
            step("back at $baud baud")
        }
    }

    /** Sends a JSON command (with `"v":true` to get state and info back) and waits for the reply. */
    private fun requestLocked(json: String): SerialReply? {
        port.purgeInput()
        reader.clear()
        port.write(WledSerial.jsonCommand(json), 500)
        // up to 16 KB of reply on the wire, plus WLED's own time
        return readLine(600 + WledSerial.wireMillis(16 * 1024, baud)) { WledSerial.parseReply(it) }
    }

    private fun remember(reply: SerialReply) {
        info = reply.info
        state = reply.state
        infoAt = clock()
    }

    /** Runs [block] on a ready link; a port error or the third unanswered request in a row loses it. */
    private fun <T> ready(block: () -> T?): T {
        if (!lock.tryLock(3, TimeUnit.SECONDS)) throw UsbWledException("USB: busy")
        try {
            if (phase != Phase.READY) throw UsbWledException(if (phase == Phase.DETECTING) "USB: connecting to WLED" else "USB: connection lost")
            val r = try {
                block()
            } catch (e: UsbWledException) {
                throw e
            } catch (e: IOException) {
                phase = Phase.LOST
                throw UsbWledException("USB: ${e.message ?: e}", e)
            }
            if (r == null) {
                if (++noAnswers >= 3) phase = Phase.LOST
                throw UsbWledException("USB: WLED did not answer (timeout)")
            }
            noAnswers = 0
            return r
        } finally {
            lock.unlock()
        }
    }

    /** Whether WLED answers `v`. */
    fun ping(): Boolean = runCatching { ready { askVersion(300) } }.isSuccess

    /**
     * WLED's info: the JSON reply if the last one is older than [maxAgeMillis] (it is 2-4 KB, the
     * stream pauses meanwhile), else the last one after a `v` that shows WLED still answers.
     */
    fun info(maxAgeMillis: Long = INFO_MAX_AGE_MILLIS): WledInfo {
        val cached = info
        if (cached != null && clock() - infoAt < maxAgeMillis) {
            ready { askVersion(300) }
            return cached
        }
        return command("{\"v\":true}").info
    }

    fun state(maxAgeMillis: Long = INFO_MAX_AGE_MILLIS): WledState {
        val cached = state
        if (cached != null && clock() - infoAt < maxAgeMillis) {
            ready { askVersion(300) }
            return cached
        }
        return command("{\"v\":true}").state
    }

    /** A JSON command; `"v":true` is added, the reply (state and info) is returned and remembered. */
    fun command(json: String): SerialReply {
        val withV = if ("\"v\"" in json) json else json.trim().removeSuffix("}").trimEnd().let { if (it == "{") "{\"v\":true}" else "$it,\"v\":true}" }
        return ready { requestLocked(withV) }.also { remember(it) }
    }

    fun setOn(on: Boolean): WledState = command("{\"on\":$on}").state

    /** Wire time of [bytes] at the current rate (native USB: none to speak of). */
    fun wireMillis(bytes: Int): Long = if (port.hasBaudRate) WledSerial.wireMillis(bytes, baud) else 0

    /** Writes one Adalight frame (whole, never cut by a JSON command). */
    fun writeFrame(bytes: ByteArray) {
        try {
            ready {
                port.write(bytes, (wireMillis(bytes.size) * 2 + 500).toInt())
                framesSent++
                Unit
            }
        } catch (e: IOException) {
            frameErrors++
            throw e
        }
    }

    fun describe(): String = "USB $baud baud, frames sent $framesSent, errors $frameErrors"

    override fun close() {
        phase = Phase.CLOSED
        try {
            port.close()
        } catch (e: Exception) {
            // gone already
        }
    }

    companion object {
        const val INFO_MAX_AGE_MILLIS = 10_000L
        /** Zeros sent to complete an Adalight frame cut off half-way (up to ~680 LEDs). */
        const val FLUSH_BYTES = 2048
    }
}
