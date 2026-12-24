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
) : LedOutput {
    private val _lastFrame = MutableStateFlow(LedFrame.black(ledCount))
    override val lastFrame: StateFlow<LedFrame> = _lastFrame.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    /** Last send error, null once sending works again. */
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    /** Null means "released": nothing to send, no keep-alive. */
    @Volatile private var current: LedFrame? = null
    private val changed = Channel<Unit>(Channel.CONFLATED)
    private var sequence = 0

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
            if (_lastError.value != null) _lastError.value = null
        } catch (e: IOException) {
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

    override fun close() {
        current = null
        setStreaming(false)
        job.cancel()
    }

    companion object {
        /** A [DdpOutput] sending to [host]:[port] with its own IO coroutine scope. */
        fun udp(host: String, ledCount: Int, port: Int = Ddp.PORT, streamLock: StreamLock? = null, rgbw: Boolean = false): DdpOutput {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            return DdpOutput(ledCount, UdpPacketSender(host, port), scope, streamLock = streamLock, rgbw = rgbw)
        }
    }
}
