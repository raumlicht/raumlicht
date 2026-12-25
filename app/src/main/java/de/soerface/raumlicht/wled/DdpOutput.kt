package de.soerface.raumlicht.wled

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/** Something held while LED frames are streamed (on Android: a Wi-Fi lock against power save). */
interface StreamLock {
    fun acquire()
    fun release()
}

/** Sends one UDP datagram. Blocking; called from the output's streaming coroutine. */
fun interface PacketSender : Closeable {
    @Throws(IOException::class)
    fun send(packet: ByteArray)

    override fun close() {}
}

/** [PacketSender] over a UDP socket. The host name is resolved on the first send. */
class UdpPacketSender(private val host: String, private val port: Int) : PacketSender {
    private var socket: DatagramSocket? = null
    private var address: InetAddress? = null

    override fun send(packet: ByteArray) {
        val addr = address ?: InetAddress.getByName(host).also { address = it }
        val s = socket ?: DatagramSocket().also { socket = it }
        s.send(DatagramPacket(packet, packet.size, addr, port))
    }

    override fun close() {
        socket?.close()
        socket = null
    }
}

/**
 * Streams LED frames to WLED as DDP over UDP.
 *
 * A single coroutine owns the socket. [show] only hands the frame over; the loop sends a new frame
 * immediately (but at most one frame per [minFrameIntervalMillis], intermediate frames are
 * dropped), and re-sends the current frame every [keepAliveMillis] while nothing changes, so WLED
 * stays in realtime mode (its realtime timeout is 2.5 s by default).
 *
 * While the device is offline ([setReachable] false, or the last send failed) the frames go on
 * being handed over (the effect keeps running in the app) but only the current one is sent now
 * and then, after [offlineDelayMillis] (1 s, doubling up to [maxOfflineDelayMillis]): it fails
 * quietly, costs next to nothing, and the stream resumes on its own once the device answers again
 * ([setReachable] true wakes it at once, a send that works ends the back-off too).
 */
class DdpOutput(
    override val ledCount: Int,
    private val sender: PacketSender,
    scope: CoroutineScope,
    private val keepAliveMillis: Long = 1_000,
    private val minFrameIntervalMillis: Long = 16, // ~60 fps
    /** Held while streaming (between the first [show] and [release]/[close]), e.g. a Wi-Fi lock. */
    private val streamLock: StreamLock? = null,
    /** Send RGBW (4 bytes per LED, DDP type 0x1B) for strips with a white channel. */
    private val rgbw: Boolean = false,
    /** First wait between sends while the device is offline; doubles with every further one. */
    private val offlineBaseMillis: Long = 1_000,
    /** Longest wait between sends while the device is offline. */
    private val maxOfflineDelayMillis: Long = 15_000,
) : LedOutput {
    private val _lastFrame = MutableStateFlow(LedFrame.black(ledCount))
    override val lastFrame: StateFlow<LedFrame> = _lastFrame.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    /** Last send error, null once sending works again. */
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    /** Null means "released": nothing to send, no keep-alive. */
    @Volatile private var current: LedFrame? = null
    private val changed = Channel<Unit>(Channel.CONFLATED)
    /** Wakes the back-off when the device is reachable again. */
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var sequence = 0

    /** False while the device is known not to answer (its status poll fails). */
    @Volatile private var reachable = true
    /** The last send failed. */
    @Volatile private var failing = false
    /** Sends since the device went offline (for the back-off). */
    private var offlineSends = 0

    /** True while the stream backs off (device offline or sending fails). */
    val backingOff: Boolean get() = !reachable || failing

    /** Number of frames sent so far (including keep-alive repeats). */
    @Volatile var framesSent: Long = 0
        private set

    /** Frames that could not be sent (e.g. no network), and the last such error. */
    @Volatile var sendErrors: Long = 0
        private set
    @Volatile var lastSendError: String? = null
        private set

    private val lockMutex = Any()
    private var lockHeld = false

    private fun setStreaming(on: Boolean) {
        val l = streamLock ?: return
        synchronized(lockMutex) {
            if (on == lockHeld) return
            lockHeld = on
            runCatching { if (on) l.acquire() else l.release() }
        }
    }

    /** DDP statistics for the calibration details. */
    fun describe(): String =
        "DDP frames sent $framesSent, send errors $sendErrors" + (lastSendError?.let { " (last: $it)" } ?: "")

    private val job: Job = scope.launch {
        try {
            while (isActive) {
                if (backingOff) {
                    withTimeoutOrNull(offlineDelayMillis(offlineSends, offlineBaseMillis, maxOfflineDelayMillis)) { wake.receive() }
                    changed.tryReceive() // frames handed over meanwhile: only the current one counts
                    val frame = current ?: continue
                    // still offline: one quiet try; reachable again (woken): the current frame at once
                    if (backingOff) offlineSends++ else offlineSends = 0
                    send(frame)
                    delay(minFrameIntervalMillis)
                    continue
                }
                offlineSends = 0
                withTimeoutOrNull(keepAliveMillis) { changed.receive() }
                val frame = current ?: continue
                send(frame)
                delay(minFrameIntervalMillis)
            }
        } finally {
            sender.close()
        }
    }

    private fun send(frame: LedFrame) {
        sequence = Ddp.nextSequence(sequence)
        try {
            for (packet in Ddp.encode(frame, sequence, rgbw)) sender.send(packet)
            framesSent++
            failing = false
            if (_lastError.value != null) _lastError.value = null
        } catch (e: IOException) {
            failing = true
            sendErrors++
            lastSendError = e.message ?: e.toString()
            _lastError.value = lastSendError
        }
    }

    override suspend fun show(frame: LedFrame) {
        require(frame.size == ledCount) { "frame has ${frame.size} LEDs, output has $ledCount" }
        current = frame
        setStreaming(true)
        _lastFrame.value = frame
        changed.trySend(Unit)
    }

    override fun release() {
        current = null
        setStreaming(false)
    }

    /**
     * Whether the device answers (its status poll): false makes the stream back off, true resumes
     * it at once with the current frame.
     */
    override fun setReachable(reachable: Boolean) {
        if (this.reachable == reachable) return
        this.reachable = reachable
        if (reachable) {
            failing = false
            wake.trySend(Unit)
        }
    }

    override fun close() {
        current = null
        setStreaming(false)
        job.cancel()
    }

    companion object {
        /** Wait before send number [sent] + 1 while offline: [base] doubling per send, at most [max]. */
        fun offlineDelayMillis(sent: Int, base: Long, max: Long): Long {
            var d = base
            repeat(sent.coerceAtMost(30)) { d = (d * 2).coerceAtMost(max) }
            return d.coerceAtMost(max)
        }

        /** A [DdpOutput] sending to [host]:[port] with its own IO coroutine scope. */
        fun udp(host: String, ledCount: Int, port: Int = Ddp.PORT, streamLock: StreamLock? = null, rgbw: Boolean = false): DdpOutput {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            return DdpOutput(ledCount, UdpPacketSender(host, port), scope, streamLock = streamLock, rgbw = rgbw)
        }
    }
}
