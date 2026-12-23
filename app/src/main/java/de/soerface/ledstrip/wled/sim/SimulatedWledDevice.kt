package de.soerface.ledstrip.wled.sim

import de.soerface.ledstrip.wled.DdpFrameAssembler
import de.soerface.ledstrip.wled.DdpOutput
import de.soerface.ledstrip.wled.LedFrame
import de.soerface.ledstrip.wled.LedOutput
import de.soerface.ledstrip.wled.WledDevice
import de.soerface.ledstrip.wled.WledException
import de.soerface.ledstrip.wled.WledInfo
import de.soerface.ledstrip.wled.WledState
import de.soerface.ledstrip.wled.rgb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * An in-app fake of a WLED device with a strip laid out in [layout].
 *
 * Behaves like WLED where it matters to the app:
 * - `/json/info` and power on/off (see [info], [setOn]),
 * - realtime frames (DDP) are displayed even when the device is off, and override its own effect,
 * - after [realtimeTimeoutMillis] without a frame it falls back to its own state: a solid orange
 *   (WLED's default color) at half brightness when on, dark when off; `live` in its info tells
 *   which,
 * - outages can be simulated: [dropRealtime] (frames get lost), [unreachable] (no HTTP either).
 *
 * With [Transport.UDP] (default) [openOutput] returns a real [DdpOutput] that streams over
 * loopback UDP into a [DdpUdpReceiver], so the demo mode exercises the same code path as real
 * hardware. [Transport.DIRECT] skips the network (for tests).
 */
class SimulatedWledDevice(
    val layout: VirtualLayout = VirtualLayout.create(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val transport: Transport = Transport.UDP,
    val realtimeTimeoutMillis: Long = 2_500,
) : WledDevice {
    enum class Transport { UDP, DIRECT }

    val ledCount: Int get() = layout.size

    override val label: String = "Demo device"

    private val _on = MutableStateFlow(true)
    val on: StateFlow<Boolean> = _on.asStateFlow()

    /** Last realtime frame, null when not in realtime mode. */
    private var realtimeFrame: LedFrame? = null
    private var timeoutJob: Job? = null
    private val lock = Any()

    private val _leds = MutableStateFlow(idleFrame(true))
    /** What the simulated LEDs show right now. */
    val leds: StateFlow<LedFrame> = _leds.asStateFlow()
    override val displayedLeds: StateFlow<LedFrame> get() = leds

    private val _framesReceived = MutableStateFlow(0L)
    val framesReceived: StateFlow<Long> = _framesReceived.asStateFlow()

    private val _inRealtime = MutableStateFlow(false)
    val inRealtime: StateFlow<Boolean> = _inRealtime.asStateFlow()

    private val assembler = DdpFrameAssembler(ledCount)
    private var receiver: DdpUdpReceiver? = null

    val info: WledInfo = WledInfo(
        ver = "0.15.0-sim",
        name = "Demo strip (simulated)",
        leds = WledInfo.Leds(count = layout.size, rgbw = false),
        arch = "simulator",
        brand = "WLED",
        product = "Simulator",
    )

    /** Realtime packets are lost (Wi-Fi trouble): frames are not displayed. */
    @Volatile var dropRealtime: Boolean = false
    /** The device does not answer HTTP either. */
    @Volatile var unreachable: Boolean = false

    override suspend fun info(): WledInfo {
        if (unreachable) throw WledException("Cannot reach the demo device (simulated outage)")
        val live = _inRealtime.value
        return info.copy(live = live, lm = if (live) "DDP" else "", lip = if (live) "127.0.0.1" else "")
    }
    override suspend fun state(): WledState = WledState(on = _on.value, bri = BRIGHTNESS)

    override suspend fun setOn(on: Boolean): WledState {
        _on.value = on
        refresh()
        return state()
    }

    /** Displays a realtime frame, as if it arrived over the network. */
    fun receiveFrame(frame: LedFrame) {
        if (dropRealtime) return
        synchronized(lock) {
            realtimeFrame = if (frame.size == ledCount) frame else LedFrame(ledCount) { if (it < frame.size) frame[it] else 0 }
            _framesReceived.update { it + 1 }
            timeoutJob?.cancel()
            timeoutJob = scope.launch {
                delay(realtimeTimeoutMillis)
                synchronized(lock) { realtimeFrame = null }
                refresh()
            }
        }
        refresh()
    }

    private fun refresh() {
        synchronized(lock) {
            val rt = realtimeFrame
            _inRealtime.value = rt != null
            _leds.value = rt ?: idleFrame(_on.value)
        }
    }

    private fun idleFrame(on: Boolean): LedFrame =
        if (on) LedFrame.solid(layout.size, rgb(255 * BRIGHTNESS / 255, 160 * BRIGHTNESS / 255, 0))
        else LedFrame.black(layout.size)

    override fun openOutput(ledCount: Int): LedOutput = when (transport) {
        Transport.DIRECT -> SimulatedLedOutput(ledCount, this)
        Transport.UDP -> {
            val r = synchronized(lock) {
                receiver ?: DdpUdpReceiver { packet ->
                    val frame = synchronized(assembler) { assembler.accept(packet) }
                    if (frame != null) receiveFrame(frame)
                }.also { receiver = it }
            }
            DdpOutput.udp(r.address.hostAddress!!, ledCount, r.port)
        }
    }

    override fun close() {
        synchronized(lock) {
            receiver?.close()
            receiver = null
        }
        scope.cancel()
    }

    companion object {
        const val BRIGHTNESS = 128
    }
}

/**
 * Puts frames directly into a [SimulatedWledDevice], without network. Sends no keep-alives, so
 * like real WLED the device leaves realtime mode [SimulatedWledDevice.realtimeTimeoutMillis] after
 * the last [show].
 */
class SimulatedLedOutput(override val ledCount: Int, private val device: SimulatedWledDevice) : LedOutput {
    private val _lastFrame = MutableStateFlow(LedFrame.black(ledCount))
    override val lastFrame: StateFlow<LedFrame> = _lastFrame.asStateFlow()

    override suspend fun show(frame: LedFrame) {
        _lastFrame.value = frame
        device.receiveFrame(frame)
    }

    override fun release() {}
    override fun close() {}
}
