package de.soerface.raumlicht.ui.rooms

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.soerface.raumlicht.calibration.CaptureProgress
import de.soerface.raumlicht.calibration.DeviceIdentifier
import de.soerface.raumlicht.calibration.FrameSource
import de.soerface.raumlicht.calibration.IdentifyResult
import de.soerface.raumlicht.calibration.PatternStep
import de.soerface.raumlicht.calibration.sim.DemoCamera
import de.soerface.raumlicht.calibration.sim.VirtualCameraConfig
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.R
import de.soerface.raumlicht.usb.WledDevices
import de.soerface.raumlicht.wled.DdpOutput
import de.soerface.raumlicht.wled.OtherDeviceException
import de.soerface.raumlicht.wled.WledDevice
import de.soerface.raumlicht.wled.LedOutput
import de.soerface.raumlicht.wled.WledInfo
import de.soerface.raumlicht.wled.sim.SimulatedRoomScene
import de.soerface.raumlicht.wled.sim.SimulatedWledDevice
import de.soerface.raumlicht.wled.sim.VirtualLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeout

/** A device to look for: from a room (saved) or from the finder. */
data class IdentifyCandidate(
    /** Device id in the room, or the finder's key (MAC). */
    val key: String,
    val label: String,
    val host: String,
    val ledCount: Int,
    val rgbw: Boolean,
    val simulated: Boolean = false,
    /** The finder's info (for adding it to a room). */
    val info: WledInfo? = null,
    /** A device on the USB cable (its MAC): streamed over serial, not to [host]. */
    val usbMac: String? = null,
    /**
     * The saved device (from a room). One on a WLED access point is streamed to only once the
     * WLED at 4.3.2.1 reported its MAC ([de.soerface.raumlicht.wled.DeviceIdentity]).
     */
    val device: de.soerface.raumlicht.rooms.RoomDevice? = null,
    /** The MACs of the other saved devices (for [device]). */
    val taken: Set<String> = emptySet(),
)

enum class IdentifyPhase { FRAMING, CAPTURING, RESULT }

data class IdentifyUiState(
    val phase: IdentifyPhase = IdentifyPhase.FRAMING,
    val progress: CaptureProgress? = null,
    val totalFrames: Int = 0,
    val result: IdentifyResult? = null,
    val error: String? = null,
    /** None of the candidates reported its LED count (nothing to identify). */
    val noLedCount: Boolean = false,
    /** Another WLED answers on the access point of a saved strip: why it stays dark (checked again while the screen shows). */
    val apProblem: String? = null,
) {
    /** What to show: the error and the access point's problem. */
    val message: String? get() = listOfNotNull(error, apProblem).distinct().joinToString(" ").ifEmpty { null }
}

/**
 * Camera identify ([DeviceIdentifier]): while framing, every candidate is lit; then they all
 * blink their codes at once and the result says which are in the picture and where.
 */
class IdentifyViewModel : ViewModel() {
    private val _state = MutableStateFlow(IdentifyUiState())
    val state: StateFlow<IdentifyUiState> = _state.asStateFlow()

    var candidates: List<IdentifyCandidate> = emptyList()
        private set
    private var outputs: List<LedOutput> = emptyList()
    private var sims: List<SimulatedWledDevice> = emptyList()
    private var scene: SimulatedRoomScene? = null
    /** Demo: the virtual camera looking at the simulated devices. */
    var demoCamera: DemoCamera? = null
        private set
    private var identifier: DeviceIdentifier? = null
    private var job: Job? = null
    /** The WLED access point is held ([WledApConnector.IDENTIFY]) while this screen lives. */
    private var apConnector: de.soerface.raumlicht.discovery.WledApConnector? = null

    val demo: Boolean get() = candidates.isNotEmpty() && candidates.all { it.simulated }

    /** Sets the candidates (once; the screen calls it on every composition). */
    fun setup(list: List<IdentifyCandidate>, context: Context) {
        if (candidates.isNotEmpty() || list.isEmpty()) return
        candidates = list.filter { it.ledCount > 0 }
        if (candidates.isEmpty()) {
            _state.update { it.copy(noLedCount = true) }
            return
        }
        if (demo) {
            sims = candidates.mapIndexed { i, c ->
                SimulatedWledDevice(
                    VirtualLayout.create(DeviceViewModel.DEMO_SHAPES[i % DeviceViewModel.DEMO_SHAPES.size], c.ledCount),
                    viewModelScope, SimulatedWledDevice.Transport.DIRECT, name = c.label,
                )
            }
            val s = SimulatedRoomScene(sims, viewModelScope)
            scene = s
            demoCamera = DemoCamera(s, viewModelScope, VirtualCameraConfig(jitterPx = 0.3f, noise = 3f, fastNoise = true))
            outputs = sims.mapIndexed { i, d -> d.openOutput(candidates[i].ledCount) }
        } else {
            // a strip on a WLED access point: the AP stays while this screen shows (not only while
            // the finder or the room hold it: it would go 20 s after them, mid-capture)
            if (candidates.any { it.device?.viaAp == true || de.soerface.raumlicht.discovery.WledAp.isApHost(it.host) }) {
                apConnector = de.soerface.raumlicht.discovery.WledApConnector.get(context).also {
                    it.hold(de.soerface.raumlicht.discovery.WledApConnector.IDENTIFY)
                }
            }
            // saved devices on a WLED access point: checked to be the WLED at 4.3.2.1 first
            val checks = ArrayList<WledDevice>()
            outputs = candidates.map { c ->
                val hub = c.usbMac?.let { de.soerface.raumlicht.usb.UsbWled.hubOrNull }
                val saved = c.device
                if (c.usbMac != null && hub != null) de.soerface.raumlicht.usb.UsbWledDevice(c.usbMac, hub).openOutput(c.ledCount)
                else if (saved != null && saved.viaAp) {
                    val dev = WledDevices.create(context, saved, taken = c.taken)
                    checks += dev
                    dev.openOutput(c.ledCount, c.rgbw)
                }
                // the address without port or brackets ("[fd00::5]:8080" -> fd00::5), as for blinking
                else DdpOutput.udp(
                    runCatching { de.soerface.raumlicht.wled.WledClient.parseHost(c.host).host }.getOrDefault(c.host), c.ledCount, rgbw = c.rgbw,
                    // a WLED on its own access point: bound to it
                    route = de.soerface.raumlicht.discovery.WledApConnector.routeFor(c.host),
                )
            }
            if (checks.isNotEmpty()) {
                val app = context.applicationContext
                viewModelScope.launch {
                    // every device first; then, while the screen shows, those not verified on the
                    // network they are reached through now (the AP was lost and came back, or is
                    // another one): their frames are refused until they answered as themselves
                    val others = HashMap<WledDevice, OtherDeviceException?>()
                    var first = true
                    while (isActive) {
                        val ask = if (first) checks else checks.filter { !it.identityVerified }
                        if (ask.isNotEmpty()) {
                            ask.map { dev -> async { dev to (runCatching { withTimeout(CHECK_MILLIS) { dev.info() } }.exceptionOrNull() as? OtherDeviceException) } }
                                .awaitAll().forEach { (dev, e) -> others[dev] = e }
                            // its frames are not sent (the guard refuses): say why it stays dark
                            val text = others.values.filterNotNull().joinToString(" ") { app.getString(R.string.err_ap_other_device, it.name ?: it.mac ?: "?") }.ifEmpty { null }
                            _state.update { it.copy(apProblem = text) }
                            // verified again while framing: lit like the others
                            if (!first && ask.any { it.identityVerified } && _state.value.phase == IdentifyPhase.FRAMING && job?.isActive != true) showAll()
                        }
                        if (first) showAll()
                        first = false
                        delay(RECHECK_MILLIS)
                    }
                }
                return
            }
        }
        showAll()
    }

    /** Lights every candidate (dim white) so they can be framed. */
    private fun showAll() {
        val id = DeviceIdentifier(outputs, NoFrames)
        viewModelScope.launch { id.output.show(id.patterns.frame(PatternStep.AllOn)) }
    }

    fun start(source: FrameSource, prepare: suspend () -> Unit = {}, finish: () -> Unit = {}) {
        if (job?.isActive == true || outputs.isEmpty()) return
        val id = DeviceIdentifier(outputs, source)
        identifier = id
        _state.update { IdentifyUiState(IdentifyPhase.CAPTURING, totalFrames = id.totalFrames, apProblem = it.apProblem) }
        job = viewModelScope.launch {
            try {
                prepare()
                val r = id.identify { p -> _state.update { it.copy(progress = p, totalFrames = id.totalFrames) } }
                _state.update { it.copy(phase = IdentifyPhase.RESULT, result = r, error = r.failure) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(phase = IdentifyPhase.RESULT, error = e.message ?: e.toString()) }
            } finally {
                finish()
                // the visible ones stay lit a moment longer: easier to match with the picture
                id.output.show(id.patterns.frame(PatternStep.AllOn))
            }
        }
    }

    fun retry() {
        job?.cancel()
        _state.update { IdentifyUiState(apProblem = it.apProblem) }
        showAll()
    }

    /** Stops streaming: the devices go back to their own effects. */
    fun release() {
        job?.cancel()
        for (o in outputs) o.release()
    }

    override fun onCleared() {
        job?.cancel()
        apConnector?.release(de.soerface.raumlicht.discovery.WledApConnector.IDENTIFY)
        for (o in outputs) o.close()
        demoCamera?.close()
        scene?.close()
        for (s in sims) s.close()
    }

    private companion object {
        const val CHECK_MILLIS = 3_000L

        /** How often devices on an access point that are not verified (any more) are asked again. */
        const val RECHECK_MILLIS = 3_000L
    }

    private object NoFrames : FrameSource {
        override suspend fun frameAfter(timeNanos: Long) = throw IllegalStateException("not capturing")
    }
}
