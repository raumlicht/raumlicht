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
import de.soerface.ledstrip.data.RoomStore
import de.soerface.ledstrip.rooms.MapSegment
import de.soerface.ledstrip.rooms.Room
import de.soerface.ledstrip.rooms.RoomDevice
import de.soerface.ledstrip.rooms.RoomAddressing
import de.soerface.ledstrip.rooms.RoomMaps
import de.soerface.ledstrip.rooms.RoomsEditor
import de.soerface.ledstrip.wled.Blink
import de.soerface.ledstrip.wled.RoomLinkMonitor
import de.soerface.ledstrip.wled.RoomOutput
import de.soerface.ledstrip.wled.StripLinkMonitor
import de.soerface.ledstrip.wled.sim.LayoutShape
import de.soerface.ledstrip.wled.sim.SimulatedRoomScene
import de.soerface.ledstrip.wled.sim.SimulatedScene
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import de.soerface.ledstrip.ui.test.TestPattern
import de.soerface.ledstrip.ui.test.TestPatterns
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

/** A device of the open room, as shown in the UI. */
data class DeviceStatus(
    val deviceId: String,
    val label: String,
    val host: String,
    /** null while not known yet. */
    val online: Boolean?,
    val info: WledInfo? = null,
    val error: String? = null,
    /** LEDs of this device in the room's LED index (0 if it is not part of it: never seen). */
    val ledCount: Int = 0,
    val rgbw: Boolean = false,
    /** WLED says it shows our stream. */
    val live: Boolean = false,
    val simulated: Boolean = false,
)

/** The open room (or one strip of it), as shown in the UI. */
data class Session(
    val id: Long,
    /** Room name, or the strip's name in the single-strip view. */
    val label: String,
    /**
     * The device's `/json/info` if the view has one device; for several a summary (name = room,
     * LED count = all LEDs of the room).
     */
    val info: WledInfo,
    val on: Boolean?,
    val demo: Boolean,
    /** Ground-truth layout of the simulated strip(s); null for real hardware. */
    val layout: VirtualLayout?,
    /** Key under which this view's paint state is stored. */
    val mapKey: String,
    val roomId: String = "",
    /** The single-strip view of this device, null for the whole room. */
    val soloDeviceId: String? = null,
    /** The devices of the view, in LED order (offline ones too). */
    val devices: List<DeviceStatus> = emptyList(),
    /** The view's LED addressing (devices with LEDs, in order). */
    val addressing: RoomAddressing = RoomAddressing(emptyList()),
    /** All devices of the room (for the single-strip views). */
    val roomDevices: List<RoomDevice> = emptyList(),
) {
    /** Devices that do not answer, for the hint on the map screen. */
    val offline: List<DeviceStatus> get() = devices.filter { it.online == false }
}

data class DeviceUiState(
    val loading: Boolean = false,
    /** The room being opened (for the progress and error on the rooms screen). */
    val openingRoomId: String? = null,
    val error: String? = null,
    val session: Session? = null,
    /** Pattern currently streamed, null when the app is not streaming. */
    val pattern: TestPattern? = null,
    /** The calibrated LED map of the open view, if there is one. */
    val ledMap: LedMap? = null,
    /** The calibration's reference photo (grayscale), if saved with the map. */
    val mapPhoto: Bitmap? = null,
    /** The 3D map of the open view, if there is one. */
    val ledMap3D: LedMap3D? = null,
    /** A device is blinking (its id). */
    val blinking: String? = null,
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
 * Activity-scoped: owns the open room (its devices, their [RoomOutput]) and the map screen's
 * painting and effects, shared by all screens.
 */
class DeviceViewModel(application: Application) : AndroidViewModel(application) {
    private val store = RoomStore.get(application)
    private val maps = LedMapRepository(application)
    private val paints = PaintRepository(application)
    /** For writes that must finish even when the ViewModel is cleared. */
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(DeviceUiState())
    val state: StateFlow<DeviceUiState> = _state.asStateFlow()

    /** The devices of the open view, in [Session.devices] order. */
    private var devices: List<WledDevice> = emptyList()
    /** Index into [devices] of each segment of the addressing (devices with LEDs). */
    private var segmentDevices: IntArray = IntArray(0)
    private var output: RoomOutput? = null
    private var scene: SimulatedScene? = null
    private var room: Room? = null
    private var patternJob: Job? = null
    private var pollJob: Job? = null
    private var openJob: Job? = null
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

    /** Opens [roomId] (all its devices), or only device [soloDeviceId] of it. */
    fun openRoom(roomId: String, soloDeviceId: String? = null) {
        disconnect()
        openJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, openingRoomId = roomId) }
            val created = ArrayList<WledDevice>()
            try {
                store.data()
                val r = store.room(roomId) ?: throw IllegalStateException("The room no longer exists")
                val inView = if (soloDeviceId != null) listOfNotNull(r.device(soloDeviceId)) else r.devices
                if (inView.isEmpty()) throw IllegalStateException("This room has no WLED devices yet: add one first")
                // the devices: simulated ones in demo rooms, else WLED over the network
                val sims = ArrayList<SimulatedWledDevice>()
                for ((i, d) in inView.withIndex()) {
                    created += if (d.simulated) {
                        val index = r.devices.indexOf(d)
                        SimulatedWledDevice(
                            layout = VirtualLayout.create(DEMO_SHAPES[index % DEMO_SHAPES.size], d.ledCount),
                            name = d.label,
                            mac = "02000000000${index + 1}",
                        ).also { sims += it }
                    } else RealWledDevice(d.host)
                    check(i == created.size - 1)
                }
                // ask every device at once; the room opens with those that answer
                val answers = coroutineScope {
                    created.map { dev -> async { runCatching { withTimeout(INFO_TIMEOUT_MILLIS) { dev.info() } } } }.awaitAll()
                }
                if (answers.all { it.isFailure }) {
                    val e = answers.first().exceptionOrNull()
                    throw IllegalStateException(
                        if (inView.size == 1) e?.message ?: e.toString()
                        else "None of the ${inView.size} devices answers. ${e?.message ?: ""}".trim(),
                    )
                }
                // remember what the devices said (MAC, LED count, RGBW)
                if (!r.demo) store.update { data ->
                    var d = data
                    inView.forEachIndexed { i, dev -> answers[i].getOrNull()?.let { d = RoomsEditor.updateFromInfo(d, dev.id, it) } }
                    d
                }
                val fresh = (store.room(roomId) ?: r)
                val viewDevices = inView.map { d -> fresh.device(d.id) ?: d }
                val statuses = viewDevices.mapIndexed { i, d ->
                    val info = answers[i].getOrNull()
                    DeviceStatus(
                        deviceId = d.id,
                        label = d.label,
                        host = d.host,
                        online = info != null,
                        info = info,
                        error = answers[i].exceptionOrNull()?.let { it.message ?: it.toString() },
                        ledCount = info?.leds?.count?.takeIf { it > 0 } ?: d.ledCount,
                        rgbw = info?.leds?.rgbw ?: d.rgbw,
                        simulated = d.simulated,
                    )
                }
                val withLeds = statuses.indices.filter { statuses[it].ledCount > 0 }
                val addressing = RoomAddressing(withLeds.map { MapSegment(statuses[it].deviceId, statuses[it].ledCount) })
                val outputs = withLeds.map { created[it].openOutput(statuses[it].ledCount, statuses[it].rgbw) }
                val out = RoomOutput(addressing, outputs, if (r.demo) null else WifiStreamLock(getApplication()))
                devices = created
                segmentDevices = withLeds.toIntArray()
                output = out
                room = fresh
                scene = when {
                    sims.size != created.size -> null
                    sims.size == 1 -> sims[0]
                    else -> SimulatedRoomScene(sims, viewModelScope)
                }
                previewSource.value = scene?.leds ?: out.lastFrame
                val on = coroutineScope {
                    created.mapIndexed { i, dev -> async { if (answers[i].isSuccess) runCatching { dev.state().on }.getOrNull() else null } }.awaitAll()
                }.filterNotNull()
                val single = statuses.size == 1
                val label = if (soloDeviceId != null) viewDevices[0].label else fresh.label(0)
                val info = if (single) statuses[0].info!! else WledInfo(
                    name = label,
                    leds = WledInfo.Leds(count = addressing.total),
                    brand = "WLED",
                )
                val storageKey = fresh.storageKey
                val paintKey = if (soloDeviceId != null) "$storageKey~$soloDeviceId" else storageKey
                val session = Session(
                    id = nextSessionId++,
                    label = label,
                    info = info,
                    on = if (on.isEmpty()) null else on.any { it },
                    demo = fresh.demo,
                    layout = scene?.layout,
                    mapKey = paintKey,
                    roomId = fresh.id,
                    soloDeviceId = soloDeviceId,
                    devices = statuses,
                    addressing = addressing,
                    roomDevices = fresh.devices,
                )
                val maps2D = loadMaps(fresh, soloDeviceId, addressing)
                val saved = paints.load(paintKey)
                if (!fresh.demo) store.update { RoomsEditor.select(it, fresh.id) }
                _state.update {
                    it.copy(
                        loading = false, openingRoomId = null, session = session, pattern = null,
                        ledMap = maps2D.first, mapPhoto = maps2D.second, ledMap3D = maps2D.third,
                    )
                }
                saved?.let { restoreSettings(it) }
                val colors = saved?.let { RoomMaps.adaptColors(it.colors, it.segments, addressing) }
                setupPainting(maps2D.first, colors)
                // show the painted state or the effect again, so the strip looks as it was left
                if (_effects.value.mode == MapMode.EFFECTS) startEffects()
                else if (colors != null && colors.any { it != 0 }) paintSession?.start()
                startPolling()
            } catch (e: CancellationException) {
                created.forEach { it.close() }
                throw e
            } catch (e: Exception) {
                created.forEach { it.close() }
                devices = emptyList()
                _state.update { it.copy(loading = false, session = null, error = e.message ?: e.toString()) }
            }
        }
    }

    /** The room's 2D map, photo and 3D map for the view (the device's part in the single-strip view). */
    private suspend fun loadMaps(r: Room, solo: String?, view: RoomAddressing): Triple<LedMap?, Bitmap?, LedMap3D?> {
        val key = r.storageKey
        val full = if (solo == null) view else RoomAddressing.of(r.devices.filter { it.ledCount > 0 })
        var map = maps.load(key)?.let { RoomMaps.adapt(it, full) }
        var map3D = maps.load3D(key)?.map?.let { RoomMaps.adapt(it, full) }
        if (solo != null) {
            val d = full.indexOf(solo)
            map = if (d >= 0) map?.let { RoomMaps.subset(it, full, d) } else null
            map3D = if (d >= 0) map3D?.let { RoomMaps.subset(it, full, d) } else null
        }
        map = map?.takeIf { it.ledCount == view.total }
        map3D = map3D?.takeIf { it.ledCount == view.total }
        val photo = if (map != null) maps.loadPhoto(key) else null
        return Triple(map, photo, map3D)
    }

    /** Polls the devices of the open view (online, live) every few seconds. */
    private fun startPolling() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive) {
                delay(POLL_MILLIS)
                val session = _state.value.session ?: break
                val answers = coroutineScope {
                    devices.map { dev -> async { runCatching { withTimeout(INFO_TIMEOUT_MILLIS) { dev.info() } } } }.awaitAll()
                }
                _state.update { st ->
                    val s = st.session ?: return@update st
                    if (s.id != session.id) return@update st
                    st.copy(session = s.copy(devices = s.devices.mapIndexed { i, d ->
                        val a = answers.getOrNull(i) ?: return@mapIndexed d
                        val info = a.getOrNull()
                        d.copy(
                            online = info != null,
                            info = info ?: d.info,
                            live = info?.live == true,
                            error = a.exceptionOrNull()?.let { it.message ?: it.toString() },
                        )
                    }))
                }
            }
        }
    }

    fun disconnect() {
        openJob?.cancel()
        openJob = null
        pollJob?.cancel()
        pollJob = null
        flushSave()
        setupPainting(null, null)
        patternJob?.cancel()
        patternJob = null
        output?.close()
        output = null
        devices.forEach { it.close() }
        devices = emptyList()
        segmentDevices = IntArray(0)
        (scene as? SimulatedRoomScene)?.close()
        scene = null
        room = null
        previewSource.value = null
        _state.update { it.copy(session = null, pattern = null, ledMap = null, mapPhoto = null, ledMap3D = null, loading = false, openingRoomId = null, blinking = null) }
        _effects.value = EffectsUiState()
    }

    /**
     * A monitor of whether the devices follow our stream (polls each device's `/json/info` while
     * its [StripLinkMonitor.run] runs), null when not connected. Devices that were offline when
     * the room was opened are left out.
     */
    fun linkMonitor(): StripLinkMonitor? {
        val s = _state.value.session ?: return null
        val links = segmentDevices.filter { s.devices.getOrNull(it)?.online == true }.map { i ->
            val d = devices[i]
            s.devices[i].label to WledLinkMonitor({ d.info() })
        }
        return if (links.isEmpty()) null else RoomLinkMonitor(links)
    }

    /** DDP send statistics of the current output (for the calibration details), null if none. */
    fun streamInfo(): String? {
        val out = output ?: return null
        val s = _state.value.session ?: return null
        return out.describe(segmentDevices.map { s.devices[it].label }).ifEmpty { null }
    }

    /** What the virtual camera looks at in demo rooms (one simulated device or several side by side), else null. */
    val simulatedScene: SimulatedScene? get() = scene

    /** Blinks device [deviceId] of the open view (the others go on), then it follows the room again. */
    fun blink(deviceId: String) {
        val out = output ?: return
        val s = _state.value.session ?: return
        val d = s.addressing.indexOf(deviceId)
        if (d < 0) return
        viewModelScope.launch {
            _state.update { it.copy(blinking = deviceId) }
            try {
                Blink.run(out.addressing.count(d)) { out.overlay(d, it) }
            } finally {
                out.overlay(d, null)
                _state.update { if (it.blinking == deviceId) it.copy(blinking = null) else it }
            }
        }
    }

    /** Whether device [deviceId] is part of the open view's output (so [blink] works). */
    fun isStreamingTo(deviceId: String): Boolean = _state.value.session?.addressing?.indexOf(deviceId)?.let { it >= 0 } == true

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

    /** Another screen streams to the devices for a moment (camera identify): this room stops sending. */
    fun pauseStreaming() {
        beginCalibration()
        output?.release()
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

    /** Key of the room's map files, null without a session or in the single-strip view (its map is the room's). */
    private fun roomMapKey(): String? {
        val s = _state.value.session ?: return null
        if (s.soloDeviceId != null) return null
        return room?.storageKey
    }

    /** Calibration in the single-strip view is not possible yet (the map belongs to the room). */
    val canCalibrate: Boolean get() = _state.value.session?.soloDeviceId == null

    fun saveMap(map: LedMap, photo: GrayImage? = null, keepPhoto: Boolean = false) {
        val key = roomMapKey() ?: return
        val segments = _state.value.session?.addressing?.segments
        val m = map.copy(segments = segments)
        _state.update { it.copy(ledMap = m, mapPhoto = null) }
        setupPainting(m, paintSession?.painter?.painted())
        viewModelScope.launch {
            try {
                maps.save(key, m, photo, keepPhoto)
                val bitmap = maps.loadPhoto(key)
                _state.update { if (it.ledMap === m) it.copy(mapPhoto = bitmap) else it }
            } catch (e: Exception) {
                _state.update { it.copy(error = "Could not save the map: ${e.message}") }
            }
        }
    }

    /**
     * For recalibrating one strip: the saved room map in the open room's order, also if it lacks
     * a strip (covered = false there). Null in the single-strip view, with one device, or
     * without a saved map.
     */
    suspend fun recalibrationBase(): Pair<LedMap, BooleanArray>? {
        val s = _state.value.session ?: return null
        val key = roomMapKey() ?: return null
        if (s.addressing.size < 2) return null
        val saved = maps.load(key) ?: return null
        return RoomMaps.adaptPartial(saved, s.addressing)
    }

    fun deleteMap() {
        val key = roomMapKey() ?: return
        _state.update { it.copy(ledMap = null, mapPhoto = null) }
        setupPainting(null, null)
        viewModelScope.launch { maps.delete(key) }
    }

    /** The saved 3D map with its views (to continue the walk), or null. */
    suspend fun loadSaved3D(redoDevice: String? = null): Saved3D? {
        val key = roomMapKey() ?: return null
        val addressing = _state.value.session?.addressing ?: return null
        val saved = maps.load3D(key) ?: return null
        // the views' detections are indexed like the saved map: as they are if nothing changed,
        // else moved to the current order (a new strip has none yet; a strip to redo loses its)
        val segs = saved.map.segments
        val same = (segs == null && addressing.size == 1 && saved.map.ledCount == addressing.total) || segs == addressing.segments
        if (same && redoDevice == null) return saved
        val views = RoomMaps.remapViews(saved.views, segs, saved.map.ledCount, addressing, redoDevice) ?: return null
        return saved.copy(views = views)
    }

    fun save3D(saved: Saved3D) {
        val key = roomMapKey() ?: return
        val s = saved.copy(map = saved.map.copy(segments = _state.value.session?.addressing?.segments))
        _state.update { it.copy(ledMap3D = s.map) }
        ioScope.launch {
            try {
                maps.save3D(key, s)
            } catch (e: Exception) {
                _state.update { it.copy(error = "Could not save the 3D map: ${e.message}") }
            }
        }
    }

    fun delete3D() {
        val key = roomMapKey() ?: return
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
            segments = _state.value.session?.addressing?.segments,
        )
        ioScope.launch {
            try {
                paints.save(key, saved)
            } catch (e: Exception) {
                // best effort
            }
        }
    }

    /** Switches all devices of the view on or off (those that answer). */
    fun setOn(on: Boolean) {
        val s = _state.value.session ?: return
        val targets = devices.filterIndexed { i, _ -> s.devices.getOrNull(i)?.online != false }
        if (targets.isEmpty()) return
        viewModelScope.launch {
            updateSession { it.copy(on = on) }
            _state.update { it.copy(error = null) }
            val results = coroutineScope { targets.map { d -> async { runCatching { d.setOn(on).on } } }.awaitAll() }
            val ok = results.mapNotNull { it.getOrNull() }
            val failed = results.mapNotNull { it.exceptionOrNull() }
            updateSession { it.copy(on = if (ok.isEmpty()) !on else ok.any { v -> v }) }
            failed.firstOrNull()?.let { e -> _state.update { it.copy(error = e.message ?: e.toString()) } }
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
        const val POLL_MILLIS = 4_000L
        const val INFO_TIMEOUT_MILLIS = 4_000L
        /** Layout of each simulated strip in a demo room, by its place in the room. */
        val DEMO_SHAPES = listOf(LayoutShape.FREEFORM, LayoutShape.S_CURVE, LayoutShape.SPIRAL, LayoutShape.ZIGZAG)
    }
}
