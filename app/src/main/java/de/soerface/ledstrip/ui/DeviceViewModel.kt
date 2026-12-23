package de.soerface.ledstrip.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.soerface.ledstrip.calibration.GrayImage
import de.soerface.ledstrip.calibration.LedMap
import de.soerface.ledstrip.data.LedMapRepository
import de.soerface.ledstrip.data.PaintRepository
import de.soerface.ledstrip.data.Saved3D
import de.soerface.ledstrip.mapping3d.LedMap3D
import de.soerface.ledstrip.data.SavedPaint
import de.soerface.ledstrip.effects.EffectKind
import de.soerface.ledstrip.effects.EffectParams
import de.soerface.ledstrip.effects.EffectPlayer
import de.soerface.ledstrip.effects.EffectSpace
import de.soerface.ledstrip.map.MapGeometry
import de.soerface.ledstrip.map.MapPainter
import de.soerface.ledstrip.map.PaintSession
import de.soerface.ledstrip.map.PaintTool
import de.soerface.ledstrip.map.StrokeSize
import de.soerface.ledstrip.data.SettingsRepository
import de.soerface.ledstrip.ui.test.TestPattern
import de.soerface.ledstrip.ui.test.TestPatterns
import de.soerface.ledstrip.wled.DdpOutput
import de.soerface.ledstrip.wled.LedFrame
import de.soerface.ledstrip.wled.LedOutput
import de.soerface.ledstrip.wled.RealWledDevice
import de.soerface.ledstrip.wled.WledDevice
import de.soerface.ledstrip.wled.WledInfo
import de.soerface.ledstrip.wled.WledLinkMonitor
import de.soerface.ledstrip.wled.WifiStreamLock
import de.soerface.ledstrip.wled.sim.SimulatedWledDevice
import de.soerface.ledstrip.wled.sim.VirtualLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
    /** The calibration's reference photo (grayscale), if saved with the map. */
    val mapPhoto: Bitmap? = null,
    /** The 3D map of the connected device, if there is one. */
    val ledMap3D: LedMap3D? = null,
)

/** Settings and transient state of the map screen. */
data class PaintUiState(
    val tool: PaintTool = PaintTool.BRUSH,
    /** Colour to paint with, `0xRRGGBB`; 0 is the eraser. */
    val color: Int = Palette.WARM_WHITE,
    /** True if [color] comes from the hue slider. */
    val customSelected: Boolean = false,
    val hue: Float = 200f,
    /** Global brightness 0..1, applied when sending. */
    val brightness: Float = 0.7f,
    val showPhoto: Boolean = true,
    /** Stroke width of Brush and Light, in LED spacings (see [StrokeSize]). */
    val brushSize: Float = StrokeSize.DEFAULT_BRUSH,
    val lightSize: Float = StrokeSize.DEFAULT_LIGHT,
) {
    /** Stroke size of [tool] (Brush or Light). */
    fun sizeOf(tool: PaintTool): Float = if (tool == PaintTool.LIGHT) lightSize else brushSize
}

/** What the map screen does: paint by touch, or play an effect in space. */
enum class MapMode { PAINT, EFFECTS }

/** Effects on the map screen. */
data class EffectsUiState(
    val mode: MapMode = MapMode.PAINT,
    val kind: EffectKind = EffectKind.SWEEP,
    /** Parameters per effect, for those the user changed. */
    val params: Map<EffectKind, EffectParams> = emptyMap(),
) {
    /** Parameters of the selected effect. */
    val current: EffectParams get() = params[kind] ?: kind.defaults
}

/** The colour row of the map screen. */
object Palette {
    const val WARM_WHITE = 0xFFB060
    const val AMBER = 0xFF8C10
    const val RED = 0xFF0000
    const val GREEN = 0x00FF20
    const val BLUE = 0x0030FF
    const val VIOLET = 0x9000FF
    const val OFF = 0

    val colors = listOf(WARM_WHITE, AMBER, RED, GREEN, BLUE, VIOLET)
}

/**
 * Activity-scoped: owns the active [WledDevice] and its [LedOutput], shared by all screens.
 */
class DeviceViewModel(application: Application) : AndroidViewModel(application) {
    private val settings = SettingsRepository(application)
    private val maps = LedMapRepository(application)
    private val paints = PaintRepository(application)
    /** For writes that must finish even when the ViewModel is cleared. */
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(DeviceUiState())
    val state: StateFlow<DeviceUiState> = _state.asStateFlow()

    private var device: WledDevice? = null
    private var output: LedOutput? = null
    private var patternJob: Job? = null
    private var nextSessionId = 1L

    private val previewSource = MutableStateFlow<StateFlow<LedFrame>?>(null)

    private val _paint = MutableStateFlow(PaintUiState())
    val paint: StateFlow<PaintUiState> = _paint.asStateFlow()

    /** Painting on the map of the connected device; null without a map. */
    private var paintSession: PaintSession? = null
    /** Effects on the map of the connected device; null without a map. */
    private var effectPlayer: EffectPlayer? = null
    /** What the map shows: the painted state or the effect. */
    private val displaySource = MutableStateFlow<StateFlow<IntArray>?>(null)

    private val _effects = MutableStateFlow(EffectsUiState())
    val effects: StateFlow<EffectsUiState> = _effects.asStateFlow()
    private var saveJob: Job? = null

    /** The geometry of the current map (for hit-testing in the UI); null without a map. */
    val geometry: StateFlow<MapGeometry?> get() = _geometry
    private val _geometry = MutableStateFlow<MapGeometry?>(null)

    /** Colours to draw on the map: the painted state (with the light trail) or the effect; null without a map. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val mapColors: StateFlow<IntArray?> = displaySource
        .flatMapLatest { it ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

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
            RealWledDevice(host, WifiStreamLock(getApplication()))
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
                val photo = if (map != null) maps.loadPhoto(mapKey) else null
                val saved = paints.load(mapKey)
                val map3D = maps.load3D(mapKey)?.map?.takeIf { it.ledCount == info.leds.count }
                _state.update { it.copy(loading = false, session = session, pattern = null, ledMap = map, mapPhoto = photo, ledMap3D = map3D) }
                saved?.let { restoreSettings(it) }
                setupPainting(map, saved?.colors?.toIntArray())
                // show the painted state or the effect again, so the strip looks as it was left
                if (_effects.value.mode == MapMode.EFFECTS) startEffects()
                else if (saved != null && saved.colors.any { it != 0 }) paintSession?.start()
            } catch (e: Exception) {
                d?.close()
                _state.update { it.copy(loading = false, session = null, error = e.message ?: e.toString()) }
            }
        }
    }

    fun disconnect() {
        flushSave()
        setupPainting(null, null)
        patternJob?.cancel()
        patternJob = null
        output?.close()
        output = null
        device?.close()
        device = null
        previewSource.value = null
        _state.update { it.copy(session = null, pattern = null, ledMap = null, mapPhoto = null, ledMap3D = null) }
        _effects.value = EffectsUiState()
    }

    /**
     * A monitor of whether the connected device follows our stream (polls `/json/info` while
     * its [WledLinkMonitor.run] runs), null when not connected.
     */
    fun linkMonitor(): WledLinkMonitor? = device?.let { d -> WledLinkMonitor({ d.info() }) }

    /** DDP send statistics of the current output (for the calibration details), null if none. */
    fun streamInfo(): String? = (output as? DdpOutput)?.describe()

    /** The simulated device in demo mode (for the virtual camera), else null. */
    val simulatedDevice: SimulatedWledDevice? get() = device as? SimulatedWledDevice

    /**
     * Hands the LED output to the calibration: stops any test pattern. The caller shows its own
     * frames and calls [endCalibration] when done.
     */
    fun beginCalibration(): LedOutput? {
        paintSession?.stop()
        effectPlayer?.stop()
        patternJob?.cancel()
        patternJob = null
        _state.update { it.copy(pattern = null) }
        return output
    }

    /** Shows the painted state again if anything is painted, else stops streaming (WLED resumes its own effect). */
    fun endCalibration() {
        if (_effects.value.mode == MapMode.EFFECTS && effectPlayer != null) {
            startEffects()
            return
        }
        val session = paintSession
        if (session != null && session.painter.painted().any { it != 0 }) session.start() else output?.release()
    }

    fun saveMap(map: LedMap, photo: GrayImage? = null) {
        val key = _state.value.session?.mapKey ?: return
        _state.update { it.copy(ledMap = map, mapPhoto = null) }
        setupPainting(map, paintSession?.painter?.painted())
        viewModelScope.launch {
            try {
                maps.save(key, map, photo)
                val bitmap = maps.loadPhoto(key)
                _state.update { if (it.ledMap === map) it.copy(mapPhoto = bitmap) else it }
            } catch (e: Exception) {
                _state.update { it.copy(error = "Could not save the map: ${e.message}") }
            }
        }
    }

    fun deleteMap() {
        val key = _state.value.session?.mapKey ?: return
        _state.update { it.copy(ledMap = null, mapPhoto = null) }
        setupPainting(null, null)
        viewModelScope.launch { maps.delete(key) }
    }

    /** The saved 3D map with its views (to continue the walk), or null. */
    suspend fun loadSaved3D(): Saved3D? {
        val key = _state.value.session?.mapKey ?: return null
        val count = _state.value.session?.info?.leds?.count
        return maps.load3D(key)?.takeIf { it.map.ledCount == count }
    }

    fun save3D(saved: Saved3D) {
        val key = _state.value.session?.mapKey ?: return
        _state.update { it.copy(ledMap3D = saved.map) }
        ioScope.launch {
            try {
                maps.save3D(key, saved)
            } catch (e: Exception) {
                _state.update { it.copy(error = "Could not save the 3D map: ${e.message}") }
            }
        }
    }

    fun delete3D() {
        val key = _state.value.session?.mapKey ?: return
        _state.update { it.copy(ledMap3D = null) }
        ioScope.launch { maps.delete3D(key) }
    }

    // ---- painting on the map ----

    private fun setupPainting(map: LedMap?, colors: IntArray?) {
        paintSession?.stop()
        val wasPlaying = effectPlayer?.playing == true
        effectPlayer?.stop()
        val out = output
        if (map == null || out == null || map.ledCount != out.ledCount) {
            paintSession = null
            effectPlayer = null
            displaySource.value = null
            _geometry.value = null
            return
        }
        val geometry = MapGeometry.of(map)
        val session = PaintSession(MapPainter(geometry, colors), out, viewModelScope)
        session.brightness = _paint.value.brightness
        paintSession = session
        val e = _effects.value
        effectPlayer = EffectPlayer(EffectSpace.of(geometry), out, viewModelScope).apply {
            effect = e.kind.create()
            params = e.current
            brightness = _paint.value.brightness
        }
        _geometry.value = geometry
        updateDisplaySource()
        if (wasPlaying) effectPlayer?.start()
    }

    private fun updateDisplaySource() {
        displaySource.value = if (_effects.value.mode == MapMode.EFFECTS) effectPlayer?.display else paintSession?.display
    }

    private fun stopPattern() {
        if (patternJob != null || _state.value.pattern != null) {
            patternJob?.cancel()
            patternJob = null
            _state.update { it.copy(pattern = null) }
        }
    }

    private fun restoreSettings(saved: SavedPaint) {
        _effects.update {
            EffectsUiState(
                mode = MapMode.entries.firstOrNull { m -> m.name == saved.mode } ?: MapMode.PAINT,
                kind = EffectKind.entries.firstOrNull { k -> k.name == saved.effect } ?: it.kind,
                params = saved.effectParams.mapNotNull { (k, v) ->
                    EffectKind.entries.firstOrNull { e -> e.name == k }?.let { e -> e to v }
                }.toMap(),
            )
        }
        _paint.update {
            it.copy(
                tool = PaintTool.fromSaved(saved.tool),
                brushSize = saved.brushSize?.let(StrokeSize::clamp) ?: StrokeSize.DEFAULT_BRUSH,
                lightSize = saved.lightSize?.let(StrokeSize::clamp) ?: StrokeSize.DEFAULT_LIGHT,
                color = saved.color ?: it.color,
                hue = saved.hue ?: it.hue,
                customSelected = saved.customSelected,
                brightness = saved.brightness,
                showPhoto = saved.showPhoto,
            )
        }
    }

    /** A paint action happened: stop a test pattern, send, and save soon. */
    private inline fun painting(action: (MapPainter) -> Unit) {
        val session = paintSession ?: return
        stopPattern()
        if (_effects.value.mode != MapMode.PAINT) {
            effectPlayer?.stop()
            _effects.update { it.copy(mode = MapMode.PAINT) }
            updateDisplaySource()
        }
        action(session.painter)
        session.start()
        scheduleSave()
    }

    fun setTool(tool: PaintTool) {
        _paint.update { it.copy(tool = tool) }
        scheduleSave()
    }

    /** Stroke width of the selected tool (Brush or Light), in LED spacings. */
    fun setStrokeSize(size: Float) {
        val s = StrokeSize.clamp(size)
        _paint.update { if (it.tool == PaintTool.LIGHT) it.copy(lightSize = s) else it.copy(brushSize = s) }
        scheduleSave()
    }

    fun setColor(color: Int) {
        _paint.update { it.copy(color = color, customSelected = false) }
        scheduleSave()
    }

    fun setHue(hue: Float) {
        _paint.update { it.copy(hue = hue, customSelected = true, color = TestPatterns.hsv(hue, 1f, 1f)) }
        scheduleSave()
    }

    fun setBrightness(brightness: Float) {
        _paint.update { it.copy(brightness = brightness) }
        paintSession?.brightness = brightness
        effectPlayer?.brightness = brightness
        scheduleSave()
    }

    fun setShowPhoto(show: Boolean) {
        _paint.update { it.copy(showPhoto = show) }
        scheduleSave()
    }

    /** Brush: the finger moved from (x0, y0) to (x1, y1), map coordinates. */
    fun brush(x0: Float, y0: Float, x1: Float, y1: Float, radius: Float) =
        painting { it.brush(x0, y0, x1, y1, radius, _paint.value.color) }

    fun tap(x: Float, y: Float, hitRadius: Float) = painting { it.toggle(x, y, hitRadius, _paint.value.color) }

    /** Light: the finger moved (or rests, if equal) from (x0, y0) to (x1, y1). Nothing is saved. */
    fun light(x0: Float, y0: Float, x1: Float, y1: Float, radius: Float) {
        val session = paintSession ?: return
        stopPattern()
        session.lightMove(x0, y0, x1, y1, radius, _paint.value.color.takeIf { it != 0 } ?: Palette.WARM_WHITE)
    }

    fun lightEnd() {
        paintSession?.lightEnd()
    }

    fun fillAll() = painting { it.fillAll(_paint.value.color) }

    fun clearAll() = painting { it.clearAll() }

    /** Stops a running test pattern and shows the painted state or the effect again. */
    fun resumeMap() {
        if (_effects.value.mode == MapMode.EFFECTS) startEffects() else painting { }
    }

    // ---- effects ----

    /** Switches between painting and effects. Back to painting shows the painted state again. */
    fun setMode(mode: MapMode) {
        if (_effects.value.mode == mode) return
        _effects.update { it.copy(mode = mode) }
        if (mode == MapMode.EFFECTS) {
            startEffects()
        } else {
            effectPlayer?.stop()
            stopPattern()
            updateDisplaySource()
            val session = paintSession
            if (session != null && session.painter.painted().any { it != 0 }) session.start() else output?.release()
        }
        scheduleSave()
    }

    private fun startEffects() {
        val player = effectPlayer ?: return
        stopPattern()
        paintSession?.stop()
        updateDisplaySource()
        player.start()
    }

    fun setEffect(kind: EffectKind) {
        _effects.update { it.copy(kind = kind) }
        effectPlayer?.let {
            it.effect = kind.create()
            it.params = _effects.value.current
        }
        if (_effects.value.mode == MapMode.EFFECTS && effectPlayer?.playing != true) startEffects()
        scheduleSave()
    }

    /** Changes the selected effect's parameters. */
    fun updateEffect(change: (EffectParams) -> EffectParams) {
        _effects.update { it.copy(params = it.params + (it.kind to change(it.current))) }
        effectPlayer?.params = _effects.value.current
        scheduleSave()
    }

    /** Resets the selected effect's parameters to its defaults. */
    fun resetEffect() = updateEffect { _effects.value.kind.defaults }

    /** A tap on the map (map coordinates) in effects mode: moves the origin and fires a ripple there. */
    fun effectTap(x: Float, y: Float) {
        val player = effectPlayer ?: return
        val u = player.space.toEffectX(x)
        val v = player.space.toEffectY(y)
        if (_effects.value.kind.usesOrigin) updateEffect { it.copy(originX = u, originY = v) }
        if (!player.playing) startEffects()
        player.tap(u, v)
    }

    /**
     * A drag on the map in effects mode from (x0, y0) to (x1, y1), map coordinates: sets the
     * direction (along the drag) or moves the origin, depending on the effect.
     */
    fun effectDrag(x0: Float, y0: Float, x1: Float, y1: Float, minLength: Float) {
        val player = effectPlayer ?: return
        val kind = _effects.value.kind
        if (kind.usesDirection) {
            val dx = x1 - x0
            val dy = y1 - y0
            if (dx * dx + dy * dy < minLength * minLength) return
            val deg = Math.toDegrees(kotlin.math.atan2(-dy.toDouble(), dx.toDouble())).toFloat()
            updateEffect { it.copy(angle = (deg + 360f) % 360f) }
        } else if (kind.usesOrigin) {
            updateEffect { it.copy(originX = player.space.toEffectX(x1), originY = player.space.toEffectY(y1)) }
        }
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(800)
            flushSave()
        }
    }

    private fun flushSave() {
        saveJob?.cancel()
        saveJob = null
        val key = _state.value.session?.mapKey ?: return
        val painter = paintSession?.painter ?: return
        val p = _paint.value
        val e = _effects.value
        val saved = SavedPaint(
            colors = painter.painted().toList(),
            brightness = p.brightness,
            tool = p.tool.name,
            color = p.color,
            hue = p.hue,
            customSelected = p.customSelected,
            showPhoto = p.showPhoto,
            brushSize = p.brushSize,
            lightSize = p.lightSize,
            mode = e.mode.name,
            effect = e.kind.name,
            effectParams = e.params.mapKeys { it.key.name },
        )
        ioScope.launch {
            try {
                paints.save(key, saved)
            } catch (e: Exception) {
                // best effort
            }
        }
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
        paintSession?.stop()
        effectPlayer?.stop()
        patternJob?.cancel()
        _state.update { it.copy(pattern = pattern) }
        if (pattern == null) {
            // handed back to WLED: nothing of ours runs, so the map shows the painting again
            if (_effects.value.mode == MapMode.EFFECTS) {
                _effects.update { it.copy(mode = MapMode.PAINT) }
                updateDisplaySource()
                scheduleSave()
            }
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
