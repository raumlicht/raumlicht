package de.soerface.raumlicht.usb

import de.soerface.raumlicht.wled.DdpOutput
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** Where a [SerialLedOutput] writes its frames: the USB link of a device (which may come and go). */
interface FrameSink {
    /** Writes one whole frame; throws while the device is not connected. Blocking. */
    @Throws(IOException::class)
    fun write(frame: ByteArray)

    /** Time [bytes] take on the wire now (0 if unknown). */
    fun wireMillis(bytes: Int): Long

    /** The link's own statistics, for the details ("" if none). */
    fun describe(): String = ""
}

/**
 * Streams LED frames to WLED over a serial link as Adalight ([WledSerial.adalight]), like
 * [DdpOutput] over UDP: [show] only hands the frame over; the loop sends the newest one (frames
 * in between are dropped, never queued) at most once per [minFrameIntervalMillis] and never
 * faster than the cable carries it ([FrameSink.wireMillis]), and repeats the current one every
 * [keepAliveMillis] so WLED stays in realtime mode (its timeout is 2.5 s).
 *
 * A frame the link could not take this time ([UsbTransientException]: busy, WLED slow) is
 * dropped and the next one tried as usual. While the device is offline ([setReachable] false:
 * cable pulled; or a write failed otherwise) only the current frame is tried now and then (1 s,
 * doubling up to 15 s); true resumes at once.
 */
class SerialLedOutput(
    override val ledCount: Int,
    private val sink: FrameSink,
    scope: CoroutineScope,
    private val keepAliveMillis: Long = 1_000,
    private val minFrameIntervalMillis: Long = 16,
    private val offlineBaseMillis: Long = 1_000,
    private val maxOfflineDelayMillis: Long = 15_000,
) : LedOutput {
    private val _lastFrame = MutableStateFlow(LedFrame.black(ledCount))
    override val lastFrame: StateFlow<LedFrame> = _lastFrame.asStateFlow()

    /** The frame to send, numbered by [show] (for [awaitSent]). */
    private class Shown(val frame: LedFrame, val seq: Long)

    @Volatile private var current: Shown? = null
    private var shows = 0L
    /** Number of the last frame written whole, or tried and dropped. */
    private val doneSeq = MutableStateFlow(0L)
    private val changed = Channel<Unit>(Channel.CONFLATED)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var reachable = true
    @Volatile private var failing = false
    private var offlineSends = 0

    val backingOff: Boolean get() = !reachable || failing

    @Volatile var framesSent: Long = 0
        private set
    @Volatile var sendErrors: Long = 0
        private set
    @Volatile var lastSendError: String? = null
        private set

    private val meter = de.soerface.raumlicht.diag.StreamMeter()
    private var loggedError: String? = null

    override fun stats(): de.soerface.raumlicht.wled.StreamStats = de.soerface.raumlicht.wled.StreamStats(
        transport = "USB",
        framesSent = framesSent,
        rate = meter.snapshot(System.nanoTime() / 1_000_000),
        sendErrors = sendErrors,
        lastError = lastSendError,
        backingOff = backingOff,
        extra = sink.describe(),
    )

    fun describe(): String =
        "USB frames sent $framesSent, send errors $sendErrors" + (lastSendError?.let { " (last: $it)" } ?: "") +
            sink.describe().let { if (it.isEmpty()) "" else " [$it]" }

    private val job: Job = scope.launch {
        while (isActive) {
            if (backingOff) {
                withTimeoutOrNull(DdpOutput.offlineDelayMillis(offlineSends, offlineBaseMillis, maxOfflineDelayMillis)) { wake.receive() }
                changed.tryReceive()
                val shown = current ?: continue
                if (backingOff) offlineSends++ else offlineSends = 0
                send(shown)
                continue
            }
            offlineSends = 0
            withTimeoutOrNull(keepAliveMillis) { changed.receive() }
            val shown = current ?: continue
            send(shown)
        }
    }

    /** Sends [frame] and waits until the next one may go (frame interval, wire time). */
    private suspend fun send(shown: Shown) {
        val bytes = WledSerial.adalight(shown.frame)
        try {
            sink.write(bytes)
            framesSent++
            meter.record(System.nanoTime() / 1_000_000)
            if (loggedError != null) {
                de.soerface.raumlicht.diag.AppLog.i("usb", "frames go through again after: $loggedError")
                loggedError = null
            }
            failing = false
        } catch (e: UsbTransientException) {
            // busy this time: dropped, the next frame goes as usual
            sendErrors++
            lastSendError = e.message ?: e.toString()
            logError()
        } catch (e: IOException) {
            failing = true
            sendErrors++
            lastSendError = e.message ?: e.toString()
            logError()
        }
        if (shown.seq > doneSeq.value) doneSeq.value = shown.seq
        delay(maxOf(minFrameIntervalMillis, sink.wireMillis(bytes.size) + 1))
    }

    private fun logError() {
        if (lastSendError == loggedError) return
        loggedError = lastSendError
        de.soerface.raumlicht.diag.AppLog.w("usb", "frame not sent: $lastSendError (error $sendErrors) [${sink.describe()}]")
    }

    override suspend fun show(frame: LedFrame) {
        require(frame.size == ledCount) { "frame has ${frame.size} LEDs, output has $ledCount" }
        val seq = synchronized(this) { ++shows }
        current = Shown(frame, seq)
        _lastFrame.value = frame
        changed.trySend(Unit)
    }

    /**
     * Waits until the frame of the last [show] was written (or tried, and dropped), at most
     * [AWAIT_MILLIS]; at once while the device is offline.
     */
    override suspend fun awaitSent() {
        val target = current?.seq ?: return
        if (backingOff) return
        withTimeoutOrNull(AWAIT_MILLIS) { doneSeq.first { it >= target } }
    }

    override fun release() {
        current = null
    }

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
        job.cancel()
    }

    companion object {
        const val AWAIT_MILLIS = 1_500L
    }
}
