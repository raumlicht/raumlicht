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
 * Busy moments are not losses: a frame WLED does not take in time is dropped
 * ([UsbTransientException]) for the caller, but its rest is sent before anything else goes out, so WLED's Adalight parser is back at a frame header and a `v` or JSON command
 * never lands inside a frame. While frames flow, status questions are answered from the last
 * reply without touching the port (the frames show the link works; a `v` would only cost time).
 * Three port errors or three unanswered requests in a row (WLED restarted, and so went back to
 * 115200 baud) make the link [Phase.LOST]: [connect] again. Unplugging is the hub's business
 * (Android's detach broadcast closes the link at once).
 */
class SerialWledLink(
    val port: SerialPort,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    /** Confirm every frame with `v` ([writeFrame]); off only to show in tests what it prevents. */
    private val confirmFrames: Boolean = true,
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
    private var portErrors = 0
    /** The rest of an Adalight frame that WLED did not take whole (sent before anything else). */
    private var pending: ByteArray? = null
    /** When the last frame went out whole (ms of [clock]); frames flow while it is recent. */
    @Volatile private var lastFrameAt = Long.MIN_VALUE / 2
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
        portErrors = 0
        try {
            // a frame cut off before (WLED reset or not, we cannot tell): try to complete it
            try {
                settle()
            } catch (e: UsbTransientException) {
                pending = null
            }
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
                if (round == 1) writeAll(ByteArray(FLUSH_BYTES), 500)
                (askVersion(250) ?: askVersion(250))?.let { return it }
            }
        }
        return null
    }

    /** Sends `v` and waits up to [timeoutMillis] for "WLED <build>". */
    private fun askVersion(timeoutMillis: Long): String? {
        port.purgeInput()
        reader.clear()
        if (!send(byteArrayOf(WledSerial.VERSION_COMMAND), 300)) return null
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
            send(byteArrayOf(code), 300)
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
            WledSerial.baudCommand(WledSerial.DEFAULT_BAUD)?.let { back -> send(byteArrayOf(back), 300) }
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
        if (!send(WledSerial.jsonCommand(json), 1_000)) return null
        // up to 16 KB of reply on the wire, plus WLED's own time
        return readLine(600 + WledSerial.wireMillis(16 * 1024, baud)) { WledSerial.parseReply(it) }
    }

    /**
     * Writes all of [bytes] within [timeoutMillis], in as many writes as the device needs;
     * returns how many went out.
     */
    private fun writeAll(bytes: ByteArray, timeoutMillis: Long): Int {
        val end = clock() + timeoutMillis
        // Native USB has no flow control towards WLED: the ESP32-C3/S3 USB-Serial/JTAG driver
        // (HWCDC) moves every USB packet into a 256-byte queue and drops what does not fit, and
        // WLED empties it only when its loop gets to handleSerial(). So no more than
        // [CHUNK_BYTES] at a time, with a pause for WLED to read them.
        val chunk = if (port.hasBaudRate) bytes.size else CHUNK_BYTES
        var off = 0
        while (off < bytes.size) {
            val left = end - clock()
            if (left <= 0) break
            if (off > 0 && chunk < bytes.size) sleep(CHUNK_PAUSE_MILLIS)
            val to = minOf(bytes.size, off + chunk)
            val part = if (off == 0 && to == bytes.size) bytes else bytes.copyOfRange(off, to)
            val n = port.write(part, left.coerceIn(1, 500).toInt())
            off += n
            if (n < part.size && end - clock() <= 0) break
        }
        return off
    }

    /**
     * Whether WLED is at a frame header and showed what came before: it answers `v` only in
     * that state (inside a frame the `v` is a pixel byte). Its answer also says the frame before
     * was read and shown (WLED shows a frame as soon as its last byte is read).
     */
    private fun confirmed(): Boolean {
        port.purgeInput()
        reader.clear()
        if (writeAll(byteArrayOf(WledSerial.VERSION_COMMAND), ACK_MILLIS) < 1) return false
        return readLine(ACK_MILLIS) { WledSerial.parseVersion(it) } != null
    }

    /**
     * Brings WLED's parser back to a frame header after bytes were lost: zeros (they finish the
     * broken frame; at a header WLED ignores them), each batch followed by a `v`, until WLED
     * answers one. Zeros may get lost too (its queue still full), so as many batches as it takes,
     * up to [RESYNC_MILLIS].
     */
    private fun resync(): Boolean {
        port.purgeInput()
        reader.clear()
        val zeros = ByteArray(RESYNC_ZEROS)
        val end = clock() + RESYNC_MILLIS
        while (clock() < end) {
            writeAll(zeros, ACK_MILLIS)
            writeAll(byteArrayOf(WledSerial.VERSION_COMMAND), ACK_MILLIS)
            // an answer that comes late is still read by the next round (the input is not purged)
            if (readLine(RESYNC_WAIT_MILLIS) { WledSerial.parseVersion(it) } != null) return true
        }
        return false
    }

    /** Writes a frame whole, else remembers the rest ([pending]) and throws [UsbTransientException]. */
    private fun sendFrame(bytes: ByteArray) {
        val n = writeAll(bytes, maxOf(FRAME_WRITE_MILLIS, wireMillis(bytes.size) * 3))
        if (n < bytes.size) {
            // none of it taken: nothing to finish; part of it: the rest goes first next time
            pending = if (n > 0) bytes.copyOfRange(n, bytes.size) else null
            throw UsbTransientException("USB: WLED took only $n of ${bytes.size} bytes in time")
        }
    }

    /**
     * Sends the rest of a frame cut off before ([pending]), so WLED's parser is back at a frame
     * header. Throws [UsbTransientException] if WLED still does not take it.
     */
    private fun settle() {
        val rest = pending ?: return
        val n = writeAll(rest, SETTLE_MILLIS)
        pending = if (n < rest.size) rest.copyOfRange(n, rest.size) else null
        pending?.let { throw UsbTransientException("USB: WLED is not taking data (${it.size} bytes of a frame still to send)") }
    }

    /** A command: the parser back at a frame header first, then [bytes] whole. False if they did not go out in time. */
    private fun send(bytes: ByteArray, timeoutMillis: Long): Boolean {
        settle()
        val n = writeAll(bytes, timeoutMillis)
        // a command cut off: WLED ignores what follows the idle state's bytes anyway, except a
        // JSON object it waits 100 ms for; nothing to complete
        return n == bytes.size
    }

    private fun remember(reply: SerialReply) {
        info = reply.info
        state = reply.state
        infoAt = clock()
    }

    /** Runs [block] on a ready link, waiting up to [lockMillis] for it. */
    private fun <T> ready(lockMillis: Long = 3_000, block: () -> T?): T {
        if (!lock.tryLock(lockMillis, TimeUnit.MILLISECONDS)) throw UsbTransientException("USB: busy")
        try {
            if (phase != Phase.READY) throw UsbWledException(if (phase == Phase.DETECTING) "USB: connecting to WLED" else "USB: connection lost")
            val r = try {
                block()
            } catch (e: UsbWledException) {
                throw e
            } catch (e: IOException) {
                // the port failed (cable pulled: the detach broadcast follows and closes the link)
                if (++portErrors >= 3) phase = Phase.LOST
                throw UsbWledException("USB: ${e.message ?: e}", e)
            }
            portErrors = 0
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

    /** Frames went out whole within the last [STREAMING_MILLIS]: the link works, no need to ask. */
    val streaming: Boolean get() = phase == Phase.READY && clock() - lastFrameAt < STREAMING_MILLIS

    private fun checkReady() {
        if (phase != Phase.READY) throw UsbWledException(if (phase == Phase.DETECTING) "USB: connecting to WLED" else "USB: connection lost")
    }

    /** Whether WLED answers `v` (or takes our frames). */
    fun ping(): Boolean = streaming || runCatching { ready { askVersion(300) } }.isSuccess

    /**
     * WLED's info: while frames flow the last reply (live, as WLED shows our frames), without a
     * request in between; else the JSON reply if the last one is older than [maxAgeMillis] (it is
     * 2-4 KB, the stream pauses meanwhile), else the last one after a `v` that shows WLED still
     * answers.
     */
    fun info(maxAgeMillis: Long = INFO_MAX_AGE_MILLIS): WledInfo {
        val cached = info
        if (cached != null && streaming) return withLive(cached)
        if (cached != null && clock() - infoAt < maxAgeMillis) {
            try {
                ready { askVersion(300) }
            } catch (e: UsbTransientException) {
                // a frame holds the link: WLED is fine
            }
            return withLive(cached)
        }
        return withLive(command("{\"v\":true}").info)
    }

    /**
     * [i] with `live` as WLED has it now: in realtime mode until [REALTIME_TIMEOUT_MILLIS] after
     * our last frame (a remembered reply's `live` is from when it came, not now).
     */
    private fun withLive(i: WledInfo): WledInfo {
        val live = phase == Phase.READY && clock() - lastFrameAt < REALTIME_TIMEOUT_MILLIS
        return when {
            live -> i.copy(live = true, lm = LIVE_MODE)
            // our stream ended (WLED's realtime timeout passed); live from another source stays
            i.lm == LIVE_MODE -> i.copy(live = false, lm = "")
            else -> i
        }
    }

    fun state(maxAgeMillis: Long = INFO_MAX_AGE_MILLIS): WledState {
        val cached = state
        if (cached != null && streaming) return cached
        if (cached != null && clock() - infoAt < maxAgeMillis) {
            try {
                ready { askVersion(300) }
            } catch (e: UsbTransientException) {
                // a frame holds the link: WLED is fine
            }
            return cached
        }
        return command("{\"v\":true}").state
    }

    /** A JSON command; `"v":true` is added, the reply (state and info) is returned and remembered. Goes between two frames. */
    fun command(json: String): SerialReply {
        val withV = if ("\"v\"" in json) json else json.trim().removeSuffix("}").trimEnd().let { if (it == "{") "{\"v\":true}" else "$it,\"v\":true}" }
        return ready { requestLocked(withV) }.also { remember(it) }
    }

    fun setOn(on: Boolean): WledState = command("{\"on\":$on}").state

    /** Wire time of [bytes] at the current rate (native USB: none to speak of). */
    fun wireMillis(bytes: Int): Long = if (port.hasBaudRate) WledSerial.wireMillis(bytes, baud) else 0

    /**
     * Writes one Adalight frame and makes sure WLED got it whole: a `v` after it must be
     * answered ([confirmed]). Bytes lost on the way (native USB: WLED's receive queue was full)
     * leave WLED's parser inside the frame, its pixels shifted (LEDs in random colours), and it
     * would take the next frame's first bytes as the rest of this one. Then the frame's length
     * in zeros brings the parser back to a header (they finish the broken frame; at a header
     * they are ignored), and the frame goes again. Commands go only between frames. A frame
     * WLED does not take or confirm in time is dropped ([UsbTransientException]). Blocking until
     * WLED showed it.
     */
    fun writeFrame(bytes: ByteArray) {
        if (!lock.tryLock(FRAME_LOCK_MILLIS, TimeUnit.MILLISECONDS)) {
            frameErrors++
            throw UsbTransientException("USB: busy")
        }
        try {
            checkReady()
            try {
                settle()
                sendFrame(bytes)
                if (confirmFrames && !confirmed()) {
                    unconfirmed++
                    if (!resync()) throw UsbTransientException("USB: WLED does not confirm frames (out of step)")
                    resyncs++
                    sendFrame(bytes)
                    if (!confirmed()) throw UsbTransientException("USB: WLED did not confirm the frame")
                }
            } catch (e: UsbWledException) {
                frameErrors++
                throw e
            } catch (e: IOException) {
                frameErrors++
                if (++portErrors >= 3) phase = Phase.LOST
                throw UsbWledException("USB: ${e.message ?: e}", e)
            }
            portErrors = 0
            framesSent++
            lastFrameAt = clock()
        } finally {
            lock.unlock()
        }
    }

    /** Frames WLED did not confirm at once (bytes lost or late), and how often its parser was brought back in step. */
    @Volatile var unconfirmed = 0L
        private set
    @Volatile var resyncs = 0L
        private set

    fun describe(): String =
        (if (port.hasBaudRate) "USB $baud baud" else "native USB") +
            ", frames confirmed $framesSent, errors $frameErrors, unconfirmed $unconfirmed, resynced $resyncs"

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
        /** Frames within this long count as "streaming": no status requests then. */
        const val STREAMING_MILLIS = 2_000L
        /** How long a frame waits for the link (a JSON reply, a reconnect) before it is dropped. */
        const val FRAME_LOCK_MILLIS = 300L
        /** How long WLED may take to accept one frame (native USB: it reads between LED updates). */
        const val FRAME_WRITE_MILLIS = 1_000L
        /** How long the rest of a cut frame may take. */
        const val SETTLE_MILLIS = 1_000L
        /** Native USB: bytes written at a time, and the pause after them (WLED's queue holds 256). */
        const val CHUNK_BYTES = 192
        const val CHUNK_PAUSE_MILLIS = 3L
        /** Resync: zeros per round, the wait for an answer after each, and the longest it may take. */
        const val RESYNC_ZEROS = 128
        const val RESYNC_WAIT_MILLIS = 30L
        const val RESYNC_MILLIS = 2_000L
        /** How long WLED may take to answer the `v` after a frame. */
        const val ACK_MILLIS = 250L
        /** WLED leaves realtime mode this long after the last whole frame. */
        const val REALTIME_TIMEOUT_MILLIS = 2_500L
        /** What WLED's info says while it shows Adalight frames. */
        const val LIVE_MODE = "USB Adalight/TPM2"
        /** Zeros sent to complete an Adalight frame cut off half-way (up to ~680 LEDs). */
        const val FLUSH_BYTES = 2048
    }
}
