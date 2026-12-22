package de.soerface.ledstrip.wled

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
            for (packet in Ddp.encode(frame, sequence)) sender.send(packet)
            framesSent++
            if (_lastError.value != null) _lastError.value = null
        } catch (e: IOException) {
            _lastError.value = e.message ?: e.toString()
        }
    }

    override suspend fun show(frame: LedFrame) {
        require(frame.size == ledCount) { "frame has ${frame.size} LEDs, output has $ledCount" }
        current = frame
        _lastFrame.value = frame
        changed.trySend(Unit)
    }

    override fun release() {
        current = null
    }

    override fun close() {
        current = null
        job.cancel()
    }

    companion object {
        /** A [DdpOutput] sending to [host]:[port] with its own IO coroutine scope. */
        fun udp(host: String, ledCount: Int, port: Int = Ddp.PORT): DdpOutput {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            return DdpOutput(ledCount, UdpPacketSender(host, port), scope)
        }
    }
}
