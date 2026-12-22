package de.soerface.ledstrip.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.soerface.ledstrip.calibration.LedMap
import de.soerface.ledstrip.data.LedMapRepository
import de.soerface.ledstrip.data.SettingsRepository
import de.soerface.ledstrip.ui.test.TestPattern
import de.soerface.ledstrip.ui.test.TestPatterns
import de.soerface.ledstrip.wled.LedFrame
import de.soerface.ledstrip.wled.LedOutput
import de.soerface.ledstrip.wled.RealWledDevice
import de.soerface.ledstrip.wled.WledDevice
import de.soerface.ledstrip.wled.WledInfo
import de.soerface.ledstrip.wled.sim.SimulatedWledDevice
import de.soerface.ledstrip.wled.sim.VirtualLayout
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** The connected device, as shown in the UI. */
data class Session(
    val id: Long,
    val label: String,
    val info: WledInfo,
    val on: Boolean?,
    val demo: Boolean,
    /** Ground-truth layout of the simulated strip; null for real hardware. */
    val layout: VirtualLayout?,
    /** Key under which this device's LED map is stored. */
    val mapKey: String,
)

data class DeviceUiState(
    val host: String = "",
    val loading: Boolean = false,
    val error: String? = null,
    val session: Session? = null,
    /** Pattern currently streamed, null when the app is not streaming. */
    val pattern: TestPattern? = null,
    /** The calibrated LED map of the connected device, if there is one. */
    val ledMap: LedMap? = null,
)

/**
 * Activity-scoped: owns the active [WledDevice] and its [LedOutput], shared by all screens.
 */
class DeviceViewModel(application: Application) : AndroidViewModel(application) {
    private val settings = SettingsRepository(application)
    private val maps = LedMapRepository(application)
    private val _state = MutableStateFlow(DeviceUiState())
    val state: StateFlow<DeviceUiState> = _state.asStateFlow()

    private var device: WledDevice? = null
    private var output: LedOutput? = null
    private var patternJob: Job? = null
    private var nextSessionId = 1L

    private val previewSource = MutableStateFlow<StateFlow<LedFrame>?>(null)

    /**
     * LED colors to preview: what the simulated strip shows, or for real hardware what we last
     * sent. Null when not connected.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val preview: StateFlow<LedFrame?> = previewSource
        .flatMapLatest { it ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        viewModelScope.launch {
            val saved = settings.host.first()
            _state.update { it.copy(host = saved) }
        }
    }

    fun onHostChange(host: String) {
        _state.update { it.copy(host = host) }
    }

    fun connect() {
        val host = _state.value.host.trim()
        if (host.isEmpty()) return
        open(demo = false, mapKey = host) {
            settings.setHost(host)
            RealWledDevice(host)
        }
    }

    fun connectDemo() {
        open(demo = true, mapKey = DEMO_MAP_KEY) { SimulatedWledDevice() }
    }

    private fun open(demo: Boolean, mapKey: String, create: suspend () -> WledDevice) {
        disconnect()
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            var d: WledDevice? = null
            try {
                d = create()
                val info = d.info()
                val st = d.state()
                val out = d.openOutput(info.leds.count.coerceAtLeast(1))
                device = d
                output = out
                previewSource.value = d.displayedLeds ?: out.lastFrame
                val session = Session(
                    id = nextSessionId++,
                    label = d.label,
                    info = info,
                    on = st.on,
                    demo = demo,
                    layout = (d as? SimulatedWledDevice)?.layout,
                    mapKey = mapKey,
                )
                val map = maps.load(mapKey)?.takeIf { it.ledCount == info.leds.count }
                _state.update { it.copy(loading = false, session = session, pattern = null, ledMap = map) }
            } catch (e: Exception) {
                d?.close()
                _state.update { it.copy(loading = false, session = null, error = e.message ?: e.toString()) }
            }
        }
    }

    fun disconnect() {
        patternJob?.cancel()
        patternJob = null
        output?.close()
        output = null
        device?.close()
        device = null
        previewSource.value = null
        _state.update { it.copy(session = null, pattern = null, ledMap = null) }
    }

    /** The simulated device in demo mode (for the virtual camera), else null. */
    val simulatedDevice: SimulatedWledDevice? get() = device as? SimulatedWledDevice

    /**
     * Hands the LED output to the calibration: stops any test pattern. The caller shows its own
     * frames and calls [endCalibration] when done.
     */
    fun beginCalibration(): LedOutput? {
        patternJob?.cancel()
        patternJob = null
        _state.update { it.copy(pattern = null) }
        return output
    }

    /** Stops streaming, so WLED resumes its own effect. */
    fun endCalibration() {
        output?.release()
    }

    fun saveMap(map: LedMap) {
        val key = _state.value.session?.mapKey ?: return
        _state.update { it.copy(ledMap = map) }
        viewModelScope.launch {
            try {
                maps.save(key, map)
            } catch (e: Exception) {
                _state.update { it.copy(error = "Could not save the map: ${e.message}") }
            }
        }
    }

    fun deleteMap() {
        val key = _state.value.session?.mapKey ?: return
        _state.update { it.copy(ledMap = null) }
        viewModelScope.launch { maps.delete(key) }
    }

    fun setOn(on: Boolean) {
        val d = device ?: return
        viewModelScope.launch {
            updateSession { it.copy(on = on) }
            _state.update { it.copy(error = null) }
            try {
                val st = d.setOn(on)
                updateSession { it.copy(on = st.on) }
            } catch (e: Exception) {
                updateSession { it.copy(on = !on) }
                _state.update { it.copy(error = e.message ?: e.toString()) }
            }
        }
    }

    /** Streams [pattern] to the strip; null stops streaming so WLED resumes its own effect. */
    fun setPattern(pattern: TestPattern?) {
        val out = output ?: return
        patternJob?.cancel()
        _state.update { it.copy(pattern = pattern) }
        if (pattern == null) {
            out.release()
            return
        }
        val n = out.ledCount
        patternJob = viewModelScope.launch {
            when (pattern) {
                TestPattern.OFF -> out.show(TestPatterns.allOff(n))
                TestPattern.WHITE -> out.show(TestPatterns.white(n))
                TestPattern.RAINBOW -> out.show(TestPatterns.rainbow(n))
                TestPattern.CHASE -> {
                    var step = 0
                    while (isActive) {
                        out.show(TestPatterns.chase(n, step++))
                        delay(TestPatterns.CHASE_STEP_MILLIS)
                    }
                }
            }
        }
    }

    private fun updateSession(f: (Session) -> Session) {
        _state.update { s -> s.copy(session = s.session?.let(f)) }
    }

    override fun onCleared() {
        disconnect()
    }

    companion object {
        const val DEMO_MAP_KEY = "demo"
    }
}
