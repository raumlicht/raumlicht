package de.soerface.raumlicht.ui

import de.soerface.raumlicht.ui.common.labelRes
import de.soerface.raumlicht.R
import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.soerface.raumlicht.calibration.GrayImage
import de.soerface.raumlicht.calibration.LedMap
import de.soerface.raumlicht.data.LedMapRepository
import de.soerface.raumlicht.data.PaintRepository
import de.soerface.raumlicht.data.PathRepository
import de.soerface.raumlicht.data.PresetRepository
import de.soerface.raumlicht.playlist.PlaybackBridge
import de.soerface.raumlicht.data.ColorRepository
import de.soerface.raumlicht.effects.CustomPalette
import de.soerface.raumlicht.effects.LedColors
import de.soerface.raumlicht.effects.SavedColors
import de.soerface.raumlicht.data.SettingsRepository
import de.soerface.raumlicht.effects.ModInputs
import de.soerface.raumlicht.music.DemoAudioInput
import de.soerface.raumlicht.music.MicAudioInput
import de.soerface.raumlicht.music.MusicEngine
import de.soerface.raumlicht.music.MusicReactor
import de.soerface.raumlicht.music.MusicState
import de.soerface.raumlicht.playlist.PlaylistRunner
import de.soerface.raumlicht.playlist.PlaybackService
import de.soerface.raumlicht.rooms.DemoPresets
import de.soerface.raumlicht.rooms.PlaylistEntry
import de.soerface.raumlicht.rooms.Preset
import de.soerface.raumlicht.rooms.Presets
import de.soerface.raumlicht.rooms.SavedPresets
import android.os.SystemClock
import de.soerface.raumlicht.effects.PathEffect
import de.soerface.raumlicht.rooms.DemoPaths
import de.soerface.raumlicht.rooms.LightPath
import de.soerface.raumlicht.rooms.LightPaths
import de.soerface.raumlicht.rooms.PathPoint
import de.soerface.raumlicht.rooms.SavedPaths
import de.soerface.raumlicht.data.Saved3D
import de.soerface.raumlicht.mapping3d.LedMap3D
import de.soerface.raumlicht.data.SavedPaint
import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.EffectMigration
import de.soerface.raumlicht.effects.EffectParams
import de.soerface.raumlicht.effects.resetTo
import de.soerface.raumlicht.effects.withMapAngle
import de.soerface.raumlicht.effects.withRoomDirection
import de.soerface.raumlicht.effects.EffectPlayer
import de.soerface.raumlicht.effects.EffectSpace
import de.soerface.raumlicht.map.MapGeometry
import de.soerface.raumlicht.map.MapPainter
import de.soerface.raumlicht.map.PaintSession
import de.soerface.raumlicht.map.PaintTool
import de.soerface.raumlicht.map.StrokeSize
import de.soerface.raumlicht.data.RoomStore
import de.soerface.raumlicht.discovery.WledAp
import de.soerface.raumlicht.discovery.WledApConnector
import de.soerface.raumlicht.data.DemoRooms
import de.soerface.raumlicht.calibration.sim.DemoScene3D
import de.soerface.raumlicht.calibration.sim.VirtualLayout3D
import de.soerface.raumlicht.map.MapGeometry3D
import de.soerface.raumlicht.rooms.MapSegment
import de.soerface.raumlicht.rooms.Room
import de.soerface.raumlicht.rooms.RoomDevice
import de.soerface.raumlicht.rooms.RoomAddressing
import de.soerface.raumlicht.rooms.RoomMaps
import de.soerface.raumlicht.rooms.RoomOpening
import de.soerface.raumlicht.rooms.RoomsEditor
import de.soerface.raumlicht.wled.Blink
import de.soerface.raumlicht.wled.RoomLinkMonitor
import de.soerface.raumlicht.wled.RoomOutput
import de.soerface.raumlicht.wled.StreamLinkWatch
import de.soerface.raumlicht.wled.StripLinkMonitor
import de.soerface.raumlicht.wled.sim.LayoutShape
import de.soerface.raumlicht.wled.sim.SimulatedRoomScene
import de.soerface.raumlicht.wled.sim.SimulatedScene
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import de.soerface.raumlicht.ui.test.TestPattern
import de.soerface.raumlicht.ui.test.TestPatterns
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
import de.soerface.raumlicht.wled.RealWledDevice
import de.soerface.raumlicht.wled.WledDevice
import de.soerface.raumlicht.wled.WledInfo
import de.soerface.raumlicht.wled.WledLinkMonitor
import de.soerface.raumlicht.wled.WifiStreamLock
import de.soerface.raumlicht.wled.sim.SimulatedWledDevice
import de.soerface.raumlicht.wled.sim.VirtualLayout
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
    /**
     * Another WLED kept answering on the access point after the room asked Android for its AP
     * [WledAp.MAX_WRONG_AP_TRIES] times in a row: it no longer asks until the user tries again ([DeviceViewModel.retryAp]).
     */
    val apGaveUp: Boolean = false,
    /**
     * Android found no access point with the saved BSSID of the room's strips there (or its
     * dialog was cancelled): "Try again" asks by name only ([DeviceViewModel.retryAp]).
     */
    val apBssidMissed: Boolean = false,
) {
    /** Devices that do not answer, for the hint on the map screen. */
    val offline: List<DeviceStatus> get() = devices.filter { it.online == false }

    /** "Try again" is [DeviceViewModel.retryAp] (not just opening the room again): it asks for the AP differently. */
    val apRetry: Boolean
        get() = apBssidMissed || (apGaveUp && offline.any { de.soerface.raumlicht.wled.DeviceIdentity.otherName(it.error) != null })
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

/** The paint tools of one area (2D or 3D): each area has its own. */
data class AreaTools(
    val tool: PaintTool = PaintTool.BRUSH,
    /** One finger moves the view (2D: pans, 3D: turns it) instead of painting. */
    val move: Boolean = false,
    /** Stroke width of Brush and Light, in LED spacings (see [StrokeSize]). */
    val brushSize: Float = StrokeSize.DEFAULT_BRUSH,
    val lightSize: Float = StrokeSize.DEFAULT_LIGHT,
) {
    /** Stroke size of [tool] (Brush or Light). */
    fun sizeOf(tool: PaintTool): Float = if (tool == PaintTool.LIGHT) lightSize else brushSize

    /** [size] for the selected tool (Brush or Light). */
    fun withSize(size: Float): AreaTools = StrokeSize.clamp(size).let { if (tool == PaintTool.LIGHT) copy(lightSize = it) else copy(brushSize = it) }
}

/** Settings and transient state of the 2D and 3D areas. */
data class PaintUiState(
    /** The tools of the 2D area ... */
    val flat: AreaTools = AreaTools(),
    /** ... and of the 3D area. */
    val space: AreaTools = AreaTools(),
    /** Colour to paint with, `0xRRGGBB`; 0 is the eraser. */
    val color: Int = Palette.WARM_WHITE,
    /** True if [color] comes from the hue slider. */
    val customSelected: Boolean = false,
    val hue: Float = 200f,
    /** Global brightness 0..1, applied when sending. */
    val brightness: Float = 0.7f,
    val showPhoto: Boolean = true,
    /** The room is used in the 3D area (true) or the 2D one; null = not chosen yet (3D if there is a 3D map). */
    val view3D: Boolean? = null,
    /** What the 3D brush reaches. */
    val brushMode3D: BrushMode3D = BrushMode3D.VISIBLE,
) {
    fun tools(in3D: Boolean): AreaTools = if (in3D) space else flat

    fun withTools(in3D: Boolean, change: (AreaTools) -> AreaTools): PaintUiState =
        if (in3D) copy(space = change(space)) else copy(flat = change(flat))
}

/** The areas' tools as saved: before there were two areas, one set was for both. */
object SavedTools {
    fun flat(s: SavedPaint) = AreaTools(
        tool = PaintTool.fromSaved(s.tool),
        brushSize = s.brushSize?.let(StrokeSize::clamp) ?: StrokeSize.DEFAULT_BRUSH,
        lightSize = s.lightSize?.let(StrokeSize::clamp) ?: StrokeSize.DEFAULT_LIGHT,
    )

    fun space(s: SavedPaint): AreaTools = flat(
        s.copy(tool = s.tool3D ?: s.tool, brushSize = s.brushSize3D ?: s.brushSize, lightSize = s.lightSize3D ?: s.lightSize),
    )
}

/** What the brush reaches in the 3D view. */
enum class BrushMode3D(val label: String) {
    /**
     * The LEDs under the finger (a disc on screen of the brush's size) that are at the front, as
     * seen from the current angle: strips behind them are not painted (see [de.soerface.raumlicht.map.Projection3D.visibleWithin]).
     */
    VISIBLE("Visible"),
    /** The LED under the finger and every LED within the brush radius around it in space (also strips behind). */
    THROUGH("Through");

    companion object {
        /** The saved mode; anything else (also the old "SPHERE" / "SCREEN", saved as defaults) is [VISIBLE]. */
        fun fromSaved(name: String?): BrushMode3D = if (name == THROUGH.name) THROUGH else VISIBLE
    }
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

/** The open room's light paths (Path effect) and their editing on the map. */
data class PathUiState(
    val saved: SavedPaths = SavedPaths(),
    /** "Edit path": touches on the map add, move and select the current path's points. */
    val editing: Boolean = false,
    /** Selected point (index in the current path's points), -1 for none. */
    val selectedPoint: Int = -1,
) {
    val current: LightPath? get() = saved.current
}

/** The open room's presets and playlist. */
data class PresetsUiState(
    val saved: SavedPresets = SavedPresets(),
    /** Index (in the playlist's entries) of the entry playing, -1 while the playlist is stopped. */
    val playingEntry: Int = -1,
    /** When the entry playing ends ([SystemClock.elapsedRealtime] millis). */
    val entryEndsAt: Long = 0,
    /** The preset applied last (shown as selected until the effect is changed by hand). */
    val activePreset: String? = null,
    /** "Hold": the playlist stays on the entry playing (its time stands still) until resumed or Next. */
    val held: Boolean = false,
    /** Switching by bars of the music: bars left of the entry playing (-1: by time). */
    val barsLeft: Int = -1,
) {
    val playing: Boolean get() = playingEntry >= 0
}

/** Music reaction ("React to music"), as shown in the UI. */
data class MusicUiState(
    val on: Boolean = false,
    /** The demo beat was chosen (true) or the microphone (false); null: the room's default (demo rooms: the beat). */
    val demoChoice: Boolean? = null,
    /** The open room is a demo room (the demo beat is offered). */
    val demoRoom: Boolean = false,
    /** Audio is being analysed (an effect plays with music on). */
    val listening: Boolean = false,
    val locked: Boolean = false,
    /** Beats are coming (heard in the last seconds). */
    val beating: Boolean = false,
    val bpm: Float = 0f,
    /** How sure the beat clock is, 0..1 (while locked). */
    val confidence: Float = 0f,
    val level: Float = 0f,
    val silent: Boolean = true,
    val latencyMs: Int = (MusicReactor.DEFAULT_LATENCY * 1000).toInt(),
    /** Sync test: a white flash on every beat instead of the effect. */
    val flashTest: Boolean = false,
    val error: String? = null,
) {
    /** The synthetic demo beat is used instead of the microphone. */
    val demoBeat: Boolean get() = demoRoom && (demoChoice ?: true)

    /** The microphone is on. */
    val micActive: Boolean get() = listening && !demoBeat
}

/** The painting colours: the default colours ([LedColors]) and the eraser. */
object Palette {
    const val WARM_WHITE = LedColors.DEFAULT
    const val OFF = 0

    val colors = LedColors.colors
}

/**
 * Activity-scoped: owns the open room (its devices, their [RoomOutput]) and the map screen's
 * painting and effects, shared by all screens.
 */
class DeviceViewModel(application: Application) : AndroidViewModel(application) {
    private fun str(@androidx.annotation.StringRes id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    private val store = RoomStore.get(application)
    private val maps = LedMapRepository(application)
    private val paints = PaintRepository(application)
    private val pathRepo = PathRepository(application)
    private val presetRepo = PresetRepository(application)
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
    /** Writes the stream statistics to the log once a second while frames go out. */
    private var statsJob: Job? = null

    /**
     * The effects' own thread (high priority): on the main thread every slow UI frame delayed an
     * LED frame, and uneven frame times make moving light step unevenly.
     */
    // scheduled: a delay resumes right on this thread, not via kotlinx' DefaultExecutor thread
    private val effectDispatcher = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread({
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) }
            r.run()
        }, "effects").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    /**
     * While painting, an effect or a test pattern streams to the strips: why they do not follow
     * it (a device stopped answering or left realtime mode), null while they do. The map screen
     * shows it with "Reconnect", like the calibration's "Lost connection to the strip".
     */
    private val linkWatch = StreamLinkWatch(
        streaming = { paintSession?.streaming == true || effectPlayer?.playing == true || _state.value.pattern != null },
        monitor = ::linkMonitor,
    )
    val linkLost: StateFlow<String?> get() = linkWatch.lost
    private var linkJob: Job? = null
    private var openJob: Job? = null
    private var nextSessionId = 1L

    private val previewSource = MutableStateFlow<StateFlow<LedFrame>?>(null)

    private val _paint = MutableStateFlow(PaintUiState())
    val paint: StateFlow<PaintUiState> = _paint.asStateFlow()

    /** Painting on the map of the connected device; null without a map. */
    private var paintSession: PaintSession? = null
    private val _painted = MutableStateFlow(false)
    /** Something is painted (it can be shown again after a stop). */
    val painted: StateFlow<Boolean> = _painted.asStateFlow()
    /** Effects on the map of the connected device; null without a map. */
    private var effectPlayer: EffectPlayer? = null
    /** What the map shows: the painted state or the effect (nothing after a hand-back). */
    private val displaySource = MutableStateFlow<StateFlow<IntArray>?>(null)
    /**
     * The strips were handed back to WLED ("Hand back to WLED", Stop in the notification): they
     * show WLED's own effect, so the map no longer shows our colours until something of ours
     * streams again (painting, an effect, a preset).
     */
    private var handedBack = false

    private val _effects = MutableStateFlow(EffectsUiState())
    val effects: StateFlow<EffectsUiState> = _effects.asStateFlow()
    private var saveJob: Job? = null

    private val _paths = MutableStateFlow(PathUiState())
    /** The room's light paths for the Path effect. */
    val paths: StateFlow<PathUiState> = _paths.asStateFlow()
    private var pathSaveJob: Job? = null
    /** Storage key of the room the paths belong to. */
    private var pathKey: String? = null

    private val _presets = MutableStateFlow(PresetsUiState())
    /** The room's presets and playlist. */
    val presets: StateFlow<PresetsUiState> = _presets.asStateFlow()
    /** Storage key of the room the presets belong to. */
    private var presetKey: String? = null
    private var playlistJob: Job? = null
    private var runner: PlaylistRunner? = null
    /** The playlist entries the [runner] plays (a snapshot, rebuilt when the playlist changes). */
    private var playing: List<PlaylistEntry> = emptyList()
    /** Bars of music the playlist entry has played (switching by bars). */
    private var barsInEntry = 0

    private val settings = SettingsRepository(application)
    private val colorRepo = ColorRepository(application)
    private val _colors = MutableStateFlow(SavedColors())
    /** The app's custom colours and palettes. */
    val colors: StateFlow<SavedColors> = _colors.asStateFlow()
    private val _colorCorrection = MutableStateFlow(true)
    /** Colours are corrected for the LEDs ([de.soerface.raumlicht.effects.StripColor]). */
    val colorCorrection: StateFlow<Boolean> = _colorCorrection.asStateFlow()
    private val _music = MutableStateFlow(MusicUiState())
    /** Music reaction. */
    val music: StateFlow<MusicUiState> = _music.asStateFlow()
    private var engine: MusicEngine? = null
    /** The engine runs the demo beat (true) or the microphone. */
    private var engineDemo = false
    private val musicSnap = MusicState()
    private val reactor = MusicReactor().apply { onBar = { onMusicBar() } }

    init {
        viewModelScope.launch {
            settings.musicLatencyMs.first()?.let { ms -> _music.update { it.copy(latencyMs = ms) } }
            reactor.latency = _music.value.latencyMs / 1000.0
        }
        // starts and stops the audio as needed (music on and an effect playing), and shows what it hears
        viewModelScope.launch {
            while (isActive) {
                updateMusic()
                syncPlayback()
                delay(250)
            }
        }
    }

    init {
        viewModelScope.launch {
            _colors.value = colorRepo.load()
            setColorCorrection(settings.colorCorrection.first(), save = false)
        }
    }

    // ---- custom colours and palettes ----

    /** A custom colour was picked: it joins the recent ones. */
    fun colorPicked(rgb: Int) = changeColors { it.withRecent(rgb) }

    /** A recent custom colour was edited (it keeps its place) … */
    fun replaceRecentColor(old: Int, new: Int) = changeColors { it.replacingRecent(old, new) }

    /** … or removed from the recent ones. */
    fun deleteRecentColor(rgb: Int) = changeColors { it.withoutRecent(rgb) }

    /** Saves palette [p] (new or edited); effects using it get the new colours. */
    fun savePalette(p: CustomPalette) {
        changeColors { it.withPalette(p) }
        val saved = _colors.value.palettes.firstOrNull { it.id == p.id } ?: return
        _effects.update { st -> st.copy(params = st.params.mapValues { (_, e) -> if (e.custom?.id == p.id) e.copy(custom = saved) else e }) }
        effectPlayer?.params = _effects.value.current
        scheduleSave()
    }

    /** Deletes palette [id] from the app's list (effects and presets using it keep their copy). */
    fun deletePalette(id: String) = changeColors { it.withoutPalette(id) }

    private fun changeColors(f: (SavedColors) -> SavedColors) {
        val next = f(_colors.value)
        if (next == _colors.value) return
        _colors.value = next
        ioScope.launch { runCatching { colorRepo.save(next) } }
    }

    /** Colour correction for the LEDs on or off (app-wide). */
    fun setColorCorrection(on: Boolean, save: Boolean = true) {
        _colorCorrection.value = on
        paintSession?.let { it.colorCorrection = on; if (it.streaming) it.start() }
        effectPlayer?.colorCorrection = on
        if (save) ioScope.launch { runCatching { settings.setColorCorrection(on) } }
    }

    init {
        PlaybackBridge.controls = object : PlaybackBridge.Controls {
            override fun next() = nextInPlaylist()
            override fun stop() = stopOutput()
            override fun hold() = toggleHold()
            override fun reachability() = this@DeviceViewModel.reachability()
            override fun autoStop() = this@DeviceViewModel.autoStop()
        }
        // back on screen after the service stopped itself: what played plays again
        viewModelScope.launch {
            PlaybackBridge.uiVisible.collect { visible -> if (visible) resumeAfterAutoStop() }
        }
    }

    /** The geometry of the current map (for hit-testing in the UI); null without a map. */
    val geometry: StateFlow<MapGeometry?> get() = _geometry
    private val _geometry = MutableStateFlow<MapGeometry?>(null)

    /** The 3D map's geometry with the room's front, null without a 3D map. */
    val geometry3D: StateFlow<MapGeometry3D?> get() = _geometry3D
    private val _geometry3D = MutableStateFlow<MapGeometry3D?>(null)

    /** The effect space of the current maps (for the effect overlays), null without a map. */
    val effectSpace: StateFlow<EffectSpace?> get() = _effectSpace
    private val _effectSpace = MutableStateFlow<EffectSpace?>(null)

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
    fun openRoom(
        roomId: String,
        soloDeviceId: String? = null,
        /** The area it is opened in (3D or 2D); null: where it was used last. */
        view3D: Boolean? = _paint.value.view3D.takeIf { _state.value.session?.roomId == roomId },
    ) {
        disconnect()
        // before the effect player is made, so that not a single frame runs in the other area
        _paint.update { it.copy(view3D = view3D) }
        de.soerface.raumlicht.diag.AppLog.i("room", "open $roomId" + (soloDeviceId?.let { ", only $it" } ?: ""))
        openJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, openingRoomId = roomId) }
            val created = ArrayList<WledDevice>()
            try {
                val savedData = store.data()
                val r = store.room(roomId) ?: throw IllegalStateException(str(R.string.err_room_gone))
                val inView = if (soloDeviceId != null) listOfNotNull(r.device(soloDeviceId)) else r.devices
                if (inView.isEmpty()) throw IllegalStateException(str(R.string.err_room_empty))
                // strips on a WLED's own access point: ask Android for it (once: one AP at a time);
                // by name only after the user's "try again" when its saved BSSID was not found
                val byName = roomId in apByName
                fun apLink(d: RoomDevice) = if (byName) d.ap?.copy(bssid = null) else d.ap
                var askedAp = inView.firstOrNull { it.viaAp }?.let { holdAp(apLink(it)) } == true
                // the 3D demo room: its strips' 2D layouts are the front view of its 3D scene
                val demo3D = if (r.id == DemoRooms.three.id) demo3DLayout(r) else null
                // the devices: simulated ones in demo rooms, else WLED over the network
                val sims = ArrayList<SimulatedWledDevice>()
                for ((i, d) in inView.withIndex()) {
                    created += if (d.simulated) {
                        val index = r.devices.indexOf(d)
                        SimulatedWledDevice(
                            layout = demo3D?.let { DemoScene3D.frontLayout(it, demoRange(r, index)) }
                                ?: VirtualLayout.create(DEMO_SHAPES[index % DEMO_SHAPES.size], d.ledCount),
                            name = d.label,
                            mac = "02000000000${index + 1}",
                        ).also { sims += it }
                    } else de.soerface.raumlicht.usb.WledDevices.create(getApplication(), d, taken = savedData.macsExcept(d.id))
                    check(i == created.size - 1)
                }
                // ask every device at once; the room opens with those that answer
                var answers = coroutineScope {
                    created.map { dev -> async { runCatching { withTimeout(INFO_TIMEOUT_MILLIS) { dev.info() } } } }.awaitAll()
                }
                // on a WLED access point another WLED answered: the phone is on another one's AP.
                // Ask Android for this room's AP (holding the one there would keep it forever) and
                // ask again, at most MAX_WRONG_AP_TRIES times in a row (then the user decides)
                val retries = apRetries.getOrPut(roomId) { WledAp.WrongApRetries() }
                val apIdx = inView.indices.filter { inView[it].viaAp }
                fun otherOnAp() = apIdx.filter { answers[it].exceptionOrNull() is de.soerface.raumlicht.wled.OtherDeviceException }
                fun rightOnAp() = apIdx.any { answers[it].isSuccess }
                while (WledAp.shouldAskAgain(otherOnAp().isNotEmpty(), rightOnAp(), retries) && retries.next()) {
                    val otherAp = otherOnAp()
                    askedAp = true
                    if (!askApAgain(apLink(inView[otherAp[0]]), retries)) break
                    val again = coroutineScope {
                        otherAp.associateWith { i -> async { runCatching { withTimeout(INFO_TIMEOUT_MILLIS) { created[i].info() } } } }
                            .mapValues { it.value.await() }
                    }
                    answers = answers.mapIndexed { i, a -> again[i] ?: a }
                }
                if (rightOnAp()) {
                    retries.rightDevice()
                    apByName -= roomId
                }
                val apGaveUp = otherOnAp().isNotEmpty() && !rightOnAp() && retries.exhausted
                // the request with the saved BSSID ended without a network: offered by name (not
                // asked by itself: Android also ends it so when its dialog is cancelled)
                val apBssidMissed = askedAp && !rightOnAp() &&
                    (WledApConnector.get(getApplication()).state.value as? WledApConnector.State.Unavailable)?.bssid != null
                if (apGaveUp) de.soerface.raumlicht.diag.AppLog.w("room", "another WLED still answers on the access point after ${retries.count} requests: not asking again")
                // none answers: the room still opens if its LEDs are known (it works offline and
                // the stream reaches the strips once they answer); devices never seen cannot
                if (!RoomOpening.canOpen(answers.map { it.isSuccess }, inView.map { it.ledCount })) {
                    val e = answers.first().exceptionOrNull()
                    throw IllegalStateException(
                        if (inView.size == 1) e?.message ?: e.toString()
                        else (str(R.string.err_none_answers, inView.size) + " " + (e?.message ?: "")).trim(),
                    )
                }
                // remember what the devices said (MAC, LED count, RGBW) and the AP where they were confirmed
                if (!r.demo) store.update { data ->
                    var d = data
                    inView.forEachIndexed { i, dev -> answers[i].getOrNull()?.let { d = RoomsEditor.updateFromInfo(d, dev.id, it) } }
                    inView.forEachIndexed { i, dev -> if (answers[i].isSuccess) d = RoomsEditor.setApBssid(d, dev.id, created[i].verifiedApBssid) }
                    d
                }
                val fresh = (store.room(roomId) ?: r)
                val viewDevices = inView.map { d -> fresh.device(d.id) ?: d }
                val statuses = viewDevices.mapIndexed { i, d ->
                    val info = answers[i].getOrNull()
                    DeviceStatus(
                        deviceId = d.id,
                        label = d.label,
                        host = d.address,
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
                // devices that did not answer: their streams back off until they do
                withLeds.forEachIndexed { seg, i -> if (statuses[i].online == false) out.setReachable(seg, false) }
                devices = created
                segmentDevices = withLeds.toIntArray()
                output = out
                room = fresh
                scene = when {
                    sims.size != created.size -> null
                    sims.size == 1 -> sims[0]
                    // the 3D demo's strips stay where they are in its 3D scene
                    else -> SimulatedRoomScene(sims, viewModelScope, offsets = if (demo3D != null) sims.map { VirtualLayout.Point(0f, 0f) } else null)
                }
                previewSource.value = scene?.leds ?: out.lastFrame
                val on = coroutineScope {
                    created.mapIndexed { i, dev -> async { if (answers[i].isSuccess) runCatching { dev.state().on }.getOrNull() else null } }.awaitAll()
                }.filterNotNull()
                val single = statuses.size == 1
                val label = if (soloDeviceId != null) viewDevices[0].label else fresh.label(0)
                val info = statuses[0].info?.takeIf { single } ?: WledInfo(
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
                    apGaveUp = apGaveUp,
                    apBssidMissed = apBssidMissed,
                )
                val maps2D = loadMaps(fresh, soloDeviceId, addressing)
                val saved = paints.load(paintKey)
                // the room's paths (a demo room starts with an example)
                val savedPaths = pathRepo.load(storageKey) ?: DemoPaths.forRoom(fresh)?.also { pathRepo.save(storageKey, it) } ?: SavedPaths()
                pathKey = storageKey
                _paths.value = PathUiState(savedPaths)
                if (!fresh.demo) store.update { RoomsEditor.select(it, fresh.id) }
                de.soerface.raumlicht.diag.AppLog.i("room", "opened ${session.label}: " + session.devices.joinToString { d ->
                    "${d.label} ${d.host} ${if (d.online == true) "online, WLED ${d.info?.ver}, ${d.info?.leds?.count} LEDs, MAC ${d.info?.mac}" else "offline${d.error?.let { " ($it)" } ?: ""}"}"
                })
                _state.update {
                    it.copy(
                        loading = false, openingRoomId = null, session = session, pattern = null,
                        ledMap = maps2D.first, mapPhoto = maps2D.second, ledMap3D = maps2D.third,
                    )
                }
                val heightRange = maps2D.third?.let { m ->
                    val g = MapGeometry3D.of(m)
                    EffectSpace.of(g.frontProjection(), g).let { it.maxY - it.minY }
                } ?: 1f
                val leftovers = saved?.let { restoreSettings(it, heightRange) }.orEmpty()
                val colors = saved?.let { RoomMaps.adaptColors(it.colors, it.segments, addressing) }
                setupPainting(maps2D.first, maps2D.third, colors)
                loadPresets(fresh, storageKey, soloDeviceId == null, leftovers)
                // show the painted state or the effect again, so the strip looks as it was left
                if (_effects.value.mode == MapMode.EFFECTS) startEffects()
                else if (colors != null && colors.any { it != 0 }) paintSession?.start()
                startPolling()
                linkJob?.cancel()
                linkJob = viewModelScope.launch { linkWatch.run() }
            } catch (e: CancellationException) {
                created.forEach { it.close() }
                throw e
            } catch (e: Exception) {
                created.forEach { it.close() }
                devices = emptyList()
                de.soerface.raumlicht.diag.AppLog.w("room", "open failed: ${e.message ?: e}")
                _state.update { it.copy(loading = false, session = null, error = e.message ?: e.toString()) }
            }
        }
    }

    /** The room's 2D map, photo and 3D map for the view (the device's part in the single-strip view). */
    private suspend fun loadMaps(r: Room, solo: String?, view: RoomAddressing): Triple<LedMap?, Bitmap?, LedMap3D?> {
        val key = r.storageKey
        val full = if (solo == null) view else RoomAddressing.of(r.devices.filter { it.ledCount > 0 })
        var map = maps.load(key)?.let { RoomMaps.adapt(it, full) }
        var saved3D = maps.load3D(key)
        if (saved3D == null && r.id == DemoRooms.three.id) {
            // the 3D demo room comes with a ready-made 3D map of its scene (a walk replaces it)
            saved3D = Saved3D(DemoScene3D.map(demo3DLayout(r)).copy(segments = full.segments))
            maps.save3D(key, saved3D)
        }
        var map3D = saved3D?.map?.let { RoomMaps.adapt(it, full) }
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
        startStatsLog()
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive) {
                delay(POLL_MILLIS)
                val session = _state.value.session ?: break
                val answers = coroutineScope {
                    devices.map { dev -> async { runCatching { withTimeout(INFO_TIMEOUT_MILLIS) { dev.info() } } } }.awaitAll()
                }
                if (_state.value.session?.id != session.id) break
                logPolls(session, answers)
                rememberApBssids(session, answers)
                // the streams follow: an offline device's backs off, one that answers again resumes at once
                output?.let { out ->
                    segmentDevices.forEachIndexed { seg, i -> answers.getOrNull(i)?.let { out.setReachable(seg, it.isSuccess) } }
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

    /**
     * Devices on a WLED access point that answered as themselves: the room may ask for its AP
     * again ([apRetries]), and the AP (its BSSID, if Android tells it) is remembered for them.
     */
    private suspend fun rememberApBssids(session: Session, answers: List<Result<WledInfo>>) {
        if (session.demo) return
        val devs = devices
        val onAp = session.devices.indices.filter { i ->
            answers.getOrNull(i)?.isSuccess == true && session.roomDevices.firstOrNull { it.id == session.devices[i].deviceId }?.viaAp == true
        }
        if (onAp.isEmpty()) return
        apRetries[session.roomId]?.rightDevice()
        val found = onAp.mapNotNull { i -> devs.getOrNull(i)?.verifiedApBssid?.let { session.devices[i].deviceId to it } }
        if (found.isEmpty()) return
        val data = store.data()
        if (found.all { (id, b) -> RoomsEditor.setApBssid(data, id, b) === data }) return
        store.update { d -> found.fold(d) { acc, (id, b) -> RoomsEditor.setApBssid(acc, id, b) } }
    }

    /** The room holds a WLED access point ([WledApConnector.ROOM]) while it is open. */
    private var apHeld = false

    /** Per room: how often in a row it asked for its AP while another WLED answered there. */
    private val apRetries = HashMap<String, WledAp.WrongApRetries>()

    /** Rooms whose AP is asked for by name only (its saved BSSID was not found, [Session.apBssidMissed]), until a strip there answers. */
    private val apByName = HashSet<String>()

    /**
     * The user's "try again" after the room stopped asking for its AP ([Session.apGaveUp]): asks
     * again (up to the limit); after its saved BSSID was not found ([Session.apBssidMissed]): by
     * name only.
     */
    fun retryAp() {
        val s = _state.value.session ?: return
        apRetries[s.roomId]?.reset()
        if (s.apBssidMissed) apByName += s.roomId
        openRoom(s.roomId, s.soloDeviceId)
    }

    /**
     * Makes sure the WLED access point [link] is connected while the room is open: holds the one
     * that is there (the finder's request, or joined in the settings), else asks Android for it
     * (Android 10+; it may show its dialog) and waits for it. Without it the strips there are
     * offline. True if it asked Android.
     */
    private suspend fun holdAp(link: de.soerface.raumlicht.rooms.ApLink?): Boolean {
        val c = WledApConnector.get(getApplication())
        apHeld = true
        if (c.network(link) != null) {
            c.hold(WledApConnector.ROOM)
            return false
        }
        if (!c.supported) return false
        c.connect(WledApConnector.ROOM, WledAp.requestFor(link))
        if (c.awaitConnected(AP_WAIT_MILLIS)) delay(500) // the network's address may come a moment later
        return true
    }

    /**
     * Another WLED answered on the access point the phone is on: asks Android for the AP [link]
     * anew (Android 10+; it may show its dialog; by its saved BSSID first, [WledAp.requestAgain])
     * and waits for it. True if connected.
     */
    private suspend fun askApAgain(link: de.soerface.raumlicht.rooms.ApLink?, retries: WledAp.WrongApRetries): Boolean {
        val c = WledApConnector.get(getApplication())
        if (!c.supported) return false
        apHeld = true
        val request = WledAp.requestAgain(link, c.currentBssid(link), retries)
        de.soerface.raumlicht.diag.AppLog.w(
            "room",
            "another WLED answers on the access point: asking for ${link?.ssid ?: "a WLED AP"}${request.bssid?.let { " at $it" } ?: ""} again (${retries.count}/${retries.max})",
        )
        c.connect(WledApConnector.ROOM, request, again = true)
        if (!c.awaitConnected(AP_WAIT_MILLIS)) return false
        delay(AP_SETTLE_MILLIS) // its address may come a moment later; ApRoute looks the network up once a second
        return true
    }

    fun disconnect() {
        resumeOnReturn = false
        if (apHeld) {
            apHeld = false
            WledApConnector.get(getApplication()).release(WledApConnector.ROOM)
        }
        stopPlaylist()
        openJob?.cancel()
        openJob = null
        pollJob?.cancel()
        pollJob = null
        statsJob?.cancel()
        statsJob = null
        linkJob?.cancel()
        linkJob = null
        flushSave()
        handedBack = false
        setupPainting(null, null, null)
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
        _paint.update { it.copy(view3D = null, flat = it.flat.copy(move = false), space = it.space.copy(move = false)) }
        _effects.value = EffectsUiState()
        flushPathSave()
        pathKey = null
        _paths.value = PathUiState()
        presetKey = null
        _presets.value = PresetsUiState()
        syncPlayback()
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

    /** Whether a strip of the open view hangs on a USB cable (texts name the cable instead of the Wi-Fi). */
    fun usesUsb(): Boolean = _state.value.session?.devices?.any { it.host == de.soerface.raumlicht.rooms.RoomDevice.USB_HOST } == true

    /** Writes what changed in the devices' answers (online, live, the error) to the log. */
    private fun logPolls(session: Session, answers: List<Result<WledInfo>>) {
        session.devices.forEachIndexed { i, d ->
            val a = answers.getOrNull(i) ?: return@forEachIndexed
            val info = a.getOrNull()
            val now = if (info != null) "online, live ${info.live}${if (info.lm.isNotBlank()) " (${info.lm})" else ""}"
            else "no answer: ${a.exceptionOrNull()?.message ?: a.exceptionOrNull()}"
            if (lastPollLog[d.deviceId] != now) {
                lastPollLog[d.deviceId] = now
                de.soerface.raumlicht.diag.AppLog.i("poll", "${d.label} (${d.host}): $now")
            }
        }
    }

    private val lastPollLog = HashMap<String, String>()

    /** While frames go out: the streams' statistics to the log, once a second. */
    private fun startStatsLog() {
        statsJob?.cancel()
        statsJob = viewModelScope.launch {
            while (isActive) {
                delay(1_000)
                val out = output ?: continue
                val s = _state.value.session ?: continue
                val stats = out.deviceStats()
                if (stats.none { it != null && it.rate.frames > 0 }) continue
                val labels = segmentDevices.map { s.devices.getOrNull(it)?.label ?: "?" }
                val render = effectPlayer?.takeIf { it.playing }?.let { " | effect render ${it.renderStats()}" } ?: ""
                de.soerface.raumlicht.diag.AppLog.i(
                    "stream",
                    stats.mapIndexedNotNull { i, st -> st?.let { "${labels.getOrElse(i) { "#$i" }}: ${it.format()}" } }.joinToString("; ") + render,
                )
            }
        }
    }

    /**
     * The live stream in words, for the diagnostics view: per device the transport and its
     * statistics, the effect's own frame rate, and what WLED answered last.
     */
    fun streamDiagnostics(): String {
        val s = _state.value.session ?: return "No room open."
        val out = output
        val stats = out?.deviceStats().orEmpty()
        return buildString {
            append("Raumlicht ${de.soerface.raumlicht.BuildConfig.VERSION_NAME}\n")
            append("Room: ${s.label}, ${s.devices.size} device(s)\n")
            val e = effectPlayer
            when {
                e != null && e.playing -> append("Effect ${EffectKind.of(e.effect)?.name ?: "?"}: rendering ${e.renderStats()}\n")
                _state.value.pattern != null -> append("Test pattern ${_state.value.pattern}\n")
                else -> append("No effect playing\n")
            }
            segmentDevices.forEachIndexed { seg, i ->
                val d = s.devices.getOrNull(i) ?: return@forEachIndexed
                append("\n${d.label} (${d.host})\n")
                append("  Stream: ${stats.getOrNull(seg)?.format() ?: "not streaming"}\n")
                val poll = when (d.online) {
                    null -> "not asked yet"
                    true -> "answers, live ${d.live}${d.info?.lm?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""}"
                    false -> "no answer${d.error?.let { ": $it" } ?: ""}"
                }
                append("  WLED: $poll\n")
                d.info?.let { append("  WLED ${it.ver}, ${it.leds.count} LEDs, ${it.leds.fps} fps, MAC ${it.mac}\n") }
            }
        }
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
        stopPlaylist()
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
        if (session != null && session.painter.painted().any { it != 0 }) {
            streamingAgain()
            session.start()
        } else output?.release()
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
        setupPainting(m, _state.value.ledMap3D, paintSession?.painter?.painted())
        viewModelScope.launch {
            try {
                maps.save(key, m, photo, keepPhoto)
                val bitmap = maps.loadPhoto(key)
                _state.update { if (it.ledMap === m) it.copy(mapPhoto = bitmap) else it }
            } catch (e: Exception) {
                _state.update { it.copy(error = str(R.string.err_save_map, e.message ?: e.toString())) }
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
        setupPainting(null, _state.value.ledMap3D, paintSession?.painter?.painted())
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
        // the front follows the map if the reconstruction turned (views added), else the first view's again
        val old = _state.value.ledMap3D
        val front = old?.frontYaw?.let { f -> MapGeometry3D.yawChange(old, saved.map)?.let { MapGeometry3D.wrap(f + it) } }
        val s = saved.copy(map = saved.map.copy(segments = _state.value.session?.addressing?.segments, frontYaw = front))
        _state.update { it.copy(ledMap3D = s.map) }
        setupPainting(_state.value.ledMap, s.map, paintSession?.painter?.painted())
        ioScope.launch {
            try {
                maps.save3D(key, s)
            } catch (e: Exception) {
                _state.update { it.copy(error = str(R.string.err_save_map3d, e.message ?: e.toString())) }
            }
        }
    }

    fun delete3D() {
        val key = roomMapKey() ?: return
        _state.update { it.copy(ledMap3D = null) }
        setupPainting(_state.value.ledMap, null, paintSession?.painter?.painted())
        ioScope.launch { maps.delete3D(key) }
    }

    /**
     * Sets the room's front to [yaw] (radians, see [MapGeometry3D.frontYaw]): saved with the
     * room's 3D map, also from the single-strip view.
     */
    fun setFront(yaw: Double) {
        val map = _state.value.ledMap3D ?: return
        val key = room?.storageKey ?: return
        val front = MapGeometry3D.wrap(yaw)
        _state.update { it.copy(ledMap3D = map.copy(frontYaw = front)) }
        setupPainting(_state.value.ledMap, _state.value.ledMap3D, paintSession?.painter?.painted())
        ioScope.launch {
            try {
                val saved = maps.load3D(key) ?: return@launch
                maps.save3D(key, saved.copy(map = saved.map.copy(frontYaw = front)))
            } catch (e: Exception) {
                _state.update { it.copy(error = str(R.string.err_save_front, e.message ?: e.toString())) }
            }
        }
    }

    // ---- painting on the map ----

    /**
     * Paint session and effect player for the view's maps: the 2D map (or, without one, the 3D
     * map's front projection) and the 3D map, keeping [colors] (painted state, room order).
     */
    private fun setupPainting(map: LedMap?, map3D: LedMap3D?, colors: IntArray?) {
        val wasStreaming = paintSession?.streaming == true
        paintSession?.stop()
        val wasPlaying = effectPlayer?.playing == true
        val oldSpace = effectPlayer?.space
        effectPlayer?.stop()
        val out = output
        val g3 = map3D?.takeIf { out != null && it.ledCount == out.ledCount }?.let(MapGeometry3D::of)
        val geometry = map?.takeIf { out != null && it.ledCount == out.ledCount }?.let(MapGeometry::of) ?: g3?.frontProjection()
        if (geometry == null || out == null) {
            paintSession = null
            effectPlayer = null
            displaySource.value = null
            _geometry.value = null
            _geometry3D.value = null
            _effectSpace.value = null
            return
        }
        val session = PaintSession(MapPainter(geometry, colors), out, viewModelScope)
        session.brightness = _paint.value.brightness
        session.colorCorrection = _colorCorrection.value
        paintSession = session
        val space = EffectSpace.of(geometry, g3)
        // a new map (recalibration, new front): origins and free path points stay with their LEDs
        val addressing = _state.value.session?.addressing
        if (oldSpace != null && addressing != null && oldSpace.size == space.size && addressing.total == space.size) {
            relocate(oldSpace, space, addressing)
        }
        effectPlayer = EffectPlayer(space, out, viewModelScope, context = effectDispatcher).apply {
            view3D = effects3D(g3)
            show(_effects.value.kind.create(), _effects.value.current)
            brightness = _paint.value.brightness
            live = ::musicInputs
            flashTest = _music.value.flashTest
            colorCorrection = _colorCorrection.value
        }
        updatePathEffect()
        _geometry.value = geometry
        _geometry3D.value = g3
        _effectSpace.value = space
        updateDisplaySource()
        if (wasPlaying) effectPlayer?.start()
        else if (wasStreaming) session.start()
    }

    /** The effects' origins and the paths' free points moved from [old] to the new map [new] of the same LEDs. */
    private fun relocate(old: EffectSpace, new: EffectSpace, addressing: RoomAddressing) {
        _effects.update { st -> st.copy(params = st.params.mapValues { (k, p) -> Presets.relocate(k, p, old, new, addressing) }) }
        val paths = _paths.value.saved
        val moved = paths.copy(paths = paths.paths.map { path ->
            path.copy(points = path.points.map { p ->
                if (p.snapped) p else LightPaths.relocated(if (p.anchor == null) LightPaths.anchored(p, old, addressing) else p, new, addressing)
            })
        })
        if (moved != paths) {
            _paths.update { it.copy(saved = moved) }
            pathSaveJob?.cancel()
            pathSaveJob = viewModelScope.launch { delay(500); flushPathSave() }
        }
        scheduleSave()
    }

    private fun updateDisplaySource() {
        displaySource.value = when {
            handedBack -> null
            _effects.value.mode == MapMode.EFFECTS -> effectPlayer?.display
            else -> paintSession?.display
        }
    }

    /** The strips went back to WLED: the map shows them unlit (our colours are not on them). */
    private fun handBack() {
        handedBack = true
        updateDisplaySource()
    }

    /** Something of ours streams again after a hand-back: the map shows it. */
    private fun streamingAgain() {
        if (!handedBack) return
        handedBack = false
        updateDisplaySource()
    }

    private fun stopPattern() {
        if (patternJob != null || _state.value.pattern != null) {
            patternJob?.cancel()
            patternJob = null
            _state.update { it.copy(pattern = null) }
        }
    }

    /**
     * Restores the map screen's settings. Effects that were merged into others (Wave, Rise →
     * Sweep, …) are converted ([EffectMigration]); [heightRange]: the room's LED height in 3D
     * effect units, for Rise. Returns old settings that gave way (to keep as presets).
     */
    private fun restoreSettings(saved: SavedPaint, heightRange: Float): List<Triple<String, EffectKind, EffectParams>> {
        val migrated = EffectMigration.migrate(saved.effect, saved.effectParams, heightRange)
        _effects.update {
            EffectsUiState(
                mode = MapMode.entries.firstOrNull { m -> m.name == saved.mode } ?: MapMode.PAINT,
                kind = migrated.kind ?: it.kind,
                params = migrated.params,
            )
        }
        _paint.update {
            it.copy(
                flat = SavedTools.flat(saved),
                space = SavedTools.space(saved),
                color = saved.color ?: it.color,
                hue = saved.hue ?: it.hue,
                customSelected = saved.customSelected,
                brightness = saved.brightness,
                showPhoto = saved.showPhoto,
                view3D = it.view3D ?: saved.view3D,
                brushMode3D = BrushMode3D.fromSaved(saved.brushMode3D),
            )
        }
        return migrated.leftovers
    }

    /** A paint action happened: stop a test pattern, send, and save soon. */
    private inline fun painting(action: (MapPainter) -> Unit) {
        val session = paintSession ?: return
        stopPattern()
        stopPlaylist()
        if (_effects.value.mode != MapMode.PAINT) {
            effectPlayer?.stop()
            _effects.update { it.copy(mode = MapMode.PAINT) }
            updateDisplaySource()
        }
        action(session.painter)
        streamingAgain()
        session.start()
        scheduleSave()
    }

    /** Paint tool of the current area. */
    fun setTool(tool: PaintTool) {
        _paint.update { st -> st.withTools(runsIn3D) { it.copy(tool = tool, move = false) } }
        scheduleSave()
    }

    /** The current area's "Move" (2D) / "Turn" (3D) tool: one finger moves the view. */
    fun setMoveTool() = _paint.update { st -> st.withTools(runsIn3D) { it.copy(move = true) } }

    /** Stroke width of the current area's selected tool (Brush or Light), in LED spacings. */
    fun setStrokeSize(size: Float) {
        _paint.update { st -> st.withTools(runsIn3D) { it.withSize(size) } }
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
        stopPlaylist()
        session.lightMove(x0, y0, x1, y1, radius, _paint.value.color.takeIf { it != 0 } ?: Palette.WARM_WHITE)
    }

    fun lightEnd() {
        paintSession?.lightEnd()
    }

    // ---- painting on the 3D view ----

    /** Brush / Light radius in the 3D view, metres (the size control times twice the LED spacing). */
    fun radius3D(tool: PaintTool = _paint.value.space.tool): Float =
        StrokeSize.radiusM(_paint.value.space.sizeOf(tool), _geometry3D.value?.spacingM ?: EffectSpace.DEFAULT_SPACING_M)

    /** 3D brush, "Through": paints the spheres around the LEDs [centers] (picked under the finger). */
    fun brush3D(centers: IntArray) {
        val g = _geometry3D.value ?: return
        val r = radius3D(PaintTool.BRUSH)
        painting { p -> for (c in centers) p.brushSphere(g, c, r, _paint.value.color) }
    }

    /** Paints exactly the LEDs [indices] (the "visible" 3D brush: picked by the view). */
    fun paintLeds(indices: IntArray) = painting { it.paint(indices, _paint.value.color) }

    /** Tap tool on the 3D view: toggles LED [i]. */
    fun tapLed(i: Int) = painting { it.toggleLed(i, _paint.value.color) }

    /** Light tool on the 3D view: LEDs [indices] (visible under the finger) glow with [intensities]. */
    fun light3D(indices: IntArray, intensities: FloatArray) {
        val session = paintSession ?: return
        stopPattern()
        stopPlaylist()
        session.lightLeds(indices, intensities, _paint.value.color.takeIf { it != 0 } ?: Palette.WARM_WHITE)
    }

    /** The room is used in the 3D ([on]) or 2D area from now on: what plays goes on there, without a jump. */
    fun setView3D(on: Boolean) {
        if (_paint.value.view3D == on) return
        _paint.update { it.copy(view3D = on) }
        effectPlayer?.view3D = effects3D()
        scheduleSave()
    }

    /**
     * Effects run in 3D: the room has a 3D map ([g3]) and is used in the 3D area (the default). The
     * area (2D or 3D) is the one place that decides, for every effect (see [EffectPlayer.view3D]).
     */
    private fun effects3D(g3: MapGeometry3D? = _geometry3D.value): Boolean = g3 != null && (_paint.value.view3D ?: true)

    /** What is on the strips runs in the 3D area (else in the 2D one). */
    val runsIn3D: Boolean get() = effects3D()

    fun setBrushMode3D(mode: BrushMode3D) {
        _paint.update { it.copy(brushMode3D = mode) }
        scheduleSave()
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
            stopPlaylist()
            effectPlayer?.stop()
            stopPattern()
            val session = paintSession
            if (session != null && session.painter.painted().any { it != 0 }) {
                handedBack = false
                session.start()
            } else output?.release()
            updateDisplaySource()
        }
        scheduleSave()
    }

    private fun startEffects() {
        val player = effectPlayer ?: return
        stopPattern()
        paintSession?.stop()
        handedBack = false
        updateDisplaySource()
        player.start()
    }

    fun setEffect(kind: EffectKind) {
        stopPlaylist()
        _presets.update { it.copy(activePreset = null) }
        _effects.update { it.copy(kind = kind) }
        // effect and parameters in one step: no frame of the new effect with the old one's origin or direction
        effectPlayer?.show(kind.create(), _effects.value.current)
        updatePathEffect()
        if (kind != EffectKind.PATH) _paths.update { it.copy(editing = false) }
        if (_effects.value.mode == MapMode.EFFECTS && effectPlayer?.playing != true) startEffects()
        scheduleSave()
    }

    /** Changes the selected effect's parameters. */
    fun updateEffect(change: (EffectParams) -> EffectParams) {
        _effects.update { it.copy(params = it.params + (it.kind to change(it.current))) }
        effectPlayer?.params = _effects.value.current
        scheduleSave()
    }

    /** A tap on LED [i] in the 3D view in effects mode: moves the 3D origin there and fires a shell. */
    fun effectTapLed(i: Int) {
        val player = effectPlayer ?: return
        val s = player.space
        if (i !in 0 until s.size) return
        val kind = _effects.value.kind
        if (kind.usesOrigin3D) updateEffect { it.copy(origin3X = s.x[i], origin3Y = s.y[i], origin3Z = s.z[i]) }
        if (!player.playing) startEffects()
        player.tapLed(i)
    }

    /**
     * A swipe on the 3D view in effects mode set the direction ([x], [y], [z]: a unit vector in
     * the room frame) of Sweep / Rainbow: from now on they run through the room along it.
     */
    fun effectDirection3D(x: Float, y: Float, z: Float) {
        if (!_effects.value.kind.usesDirection) return
        updateEffect { it.withRoomDirection(x, y, z) }
        if (effectPlayer?.playing != true) startEffects()
    }

    /** The current area's origin back to the middle (of the room, or of the map). */
    fun centreOrigin() = updateEffect {
        if (runsIn3D) it.copy(origin3X = 0.5f, origin3Y = 0.5f, origin3Z = 0.5f) else it.copy(originX = 0.5f, originY = 0.5f)
    }

    /** Resets the selected effect's parameters to its defaults (the other area keeps its direction and centre). */
    fun resetEffect() = updateEffect { it.resetTo(_effects.value.kind.defaults, runsIn3D) }

    /** A tap on the map (map coordinates) in effects mode: moves the origin and fires a ripple there. */
    fun effectTap(x: Float, y: Float) {
        val player = effectPlayer ?: return
        val kind = _effects.value.kind
        val u = player.space.toEffectX(x)
        val v = player.space.toEffectY(y)
        if (kind.usesOrigin) updateEffect { it.copy(originX = u, originY = v) }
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
            updateEffect { it.withMapAngle(deg) }
        } else if (kind.usesOrigin) {
            updateEffect { it.copy(originX = player.space.toEffectX(x1), originY = player.space.toEffectY(y1)) }
        }
    }

    // ---- light paths (Path effect) ----

    /** Gives the Path effect the current path, resolved to the view's LEDs (it restarts). */
    private fun updatePathEffect() {
        val player = effectPlayer ?: return
        val effect = player.effect as? PathEffect ?: return
        val addressing = _state.value.session?.addressing ?: return
        val spec = _paths.value.current?.let { LightPaths.resolve(it, addressing, player.space).spec }
        player.locked { effect.spec = spec }
        if (!player.playing) player.effect = effect
    }

    /** Changes the current path (creating one if there is none), saves it soon and plays it. */
    private fun changePath(select: Int? = null, change: (LightPath) -> LightPath) {
        _paths.update { st ->
            var saved = st.saved
            val cur = saved.current ?: LightPath(id = newPathId(), name = LightPaths.newName(saved.paths)).also {
                saved = saved.copy(paths = saved.paths + it, selected = it.id)
            }
            val changed = change(cur).let { c ->
                // free points placed or moved now: anchored to the LEDs near them
                val space = effectPlayer?.space
                val addressing = _state.value.session?.addressing
                if (space == null || addressing == null) c
                else c.copy(points = c.points.map { p -> if (!p.snapped && p.anchor == null) LightPaths.anchored(p, space, addressing) else p })
            }
            saved = saved.copy(paths = saved.paths.map { if (it.id == cur.id) changed else it }, selected = cur.id)
            val sel = (select ?: st.selectedPoint).takeIf { it in changed.points.indices } ?: -1
            st.copy(saved = saved, selectedPoint = sel)
        }
        pathsChanged()
    }

    private fun pathsChanged() {
        updatePathEffect()
        if (_effects.value.mode == MapMode.EFFECTS && effectPlayer?.playing != true) startEffects()
        pathSaveJob?.cancel()
        pathSaveJob = viewModelScope.launch {
            delay(500)
            flushPathSave()
        }
    }

    private fun flushPathSave() {
        pathSaveJob?.cancel()
        pathSaveJob = null
        val key = pathKey ?: return
        val saved = _paths.value.saved
        ioScope.launch {
            try {
                pathRepo.save(key, saved)
            } catch (e: Exception) {
                // best effort
            }
        }
    }

    private fun newPathId(): String = java.util.UUID.randomUUID().toString().take(8)

    /** A new point for room LED [led] (or the free 2D point [u], [v] if [led] < 0): colour and speed like the last point's. */
    private fun newPoint(led: Int, u: Float = 0.5f, v: Float = 0.5f): PathPoint? {
        val cur = _paths.value.current
        val last = cur?.points?.lastOrNull()
        val n = cur?.points?.size ?: 0
        val color = if (n == 0) LightPaths.COLORS[0] else last?.color ?: LightPaths.COLORS[n % LightPaths.COLORS.size]
        val speed = last?.speed ?: 0.5f
        val width = last?.width ?: PathPoint.DEFAULT_WIDTH
        if (led < 0) return PathPoint(u = u, v = v, color = color, speed = speed, width = width)
        val addressing = _state.value.session?.addressing ?: return null
        return LightPaths.snapTo(addressing, led, color, speed, width)
    }

    /** The 3D view's camera, for moving a free point nearer or farther ([pathNudgeDepth]). */
    private var viewCamera: de.soerface.raumlicht.map.OrbitCamera? = null

    fun setViewCamera(cam: de.soerface.raumlicht.map.OrbitCamera?) {
        viewCamera = cam
    }

    /** Edit path in the 3D view: a tap on empty space adds a free point at ([x], [y], [z]), metres in the room frame. */
    fun pathAddFree3D(x: Float, y: Float, z: Float) {
        val p = newPoint(-1)?.copy(free3D = true, x = x, y = y, z = z) ?: return
        changePath(select = (_paths.value.current?.points?.size ?: 0)) { it.copy(points = it.points + p) }
    }

    /** Point [index] dropped in space at ([x], [y], [z]), room frame: it becomes (or stays) a free point there. */
    fun pathMoveFree3D(index: Int, x: Float, y: Float, z: Float) {
        changePath(select = index) { path ->
            val old = path.points.getOrNull(index) ?: return@changePath path
            val p = PathPoint(free3D = true, x = x, y = y, z = z, color = old.color, speed = old.speed, width = old.width)
            path.copy(points = path.points.toMutableList().also { it[index] = p })
        }
    }

    /** Moves the selected free point in space [deltaM] metres towards the viewer (negative: away), as seen in the 3D view. */
    fun pathNudgeDepth(deltaM: Float) {
        val i = _paths.value.selectedPoint
        val g = _geometry3D.value ?: return
        val cam = viewCamera ?: return
        val p = _paths.value.current?.points?.getOrNull(i)?.takeIf { it.free3D } ?: return
        val d = FloatArray(3)
        cam.towardsViewer(d)
        g.toRoomDir(d)
        pathMoveFree3D(i, p.x + d[0] * deltaM, p.y + d[1] * deltaM, p.z + d[2] * deltaM)
    }

    /** Width (m) of the selected point. */
    fun pathPointWidth(width: Float) {
        val i = _paths.value.selectedPoint
        if (i < 0) return
        val w = width.coerceIn(LightPaths.MIN_WIDTH, LightPaths.MAX_WIDTH)
        changePath { path -> path.copy(points = path.points.mapIndexed { k, p -> if (k == i) p.copy(width = w) else p }) }
    }

    /** Edit path: a tap on LED [led] (3D view, or near an LED on the 2D map) adds a point there. */
    fun pathAddLed(led: Int) {
        val p = newPoint(led) ?: return
        changePath(select = (_paths.value.current?.points?.size ?: 0)) { it.copy(points = it.points + p) }
    }

    /** Edit path on the 2D map: a tap at (x, y), map coordinates: on an LED within [hitRadius] it snaps there, else a free point. */
    fun pathTapMap(x: Float, y: Float, hitRadius: Float) {
        val led = _geometry.value?.nearest(x, y, hitRadius)
        if (led != null) return pathAddLed(led)
        val space = effectPlayer?.space ?: return
        val p = newPoint(-1, space.toEffectX(x), space.toEffectY(y)) ?: return
        changePath(select = (_paths.value.current?.points?.size ?: 0)) { it.copy(points = it.points + p) }
    }

    /** Point [index] of the current path moves onto LED [led] (it keeps its colour and speed). */
    fun pathMoveToLed(index: Int, led: Int) {
        val addressing = _state.value.session?.addressing ?: return
        changePath(select = index) { path ->
            val old = path.points.getOrNull(index) ?: return@changePath path
            val p = LightPaths.snapTo(addressing, led, old.color, old.speed, old.width) ?: return@changePath path
            path.copy(points = path.points.toMutableList().also { it[index] = p })
        }
    }

    /** On the 2D map: point [index] dropped at (x, y), map coordinates: onto an LED within [hitRadius], else free there. */
    fun pathMoveOnMap(index: Int, x: Float, y: Float, hitRadius: Float) {
        val led = _geometry.value?.nearest(x, y, hitRadius)
        if (led != null) return pathMoveToLed(index, led)
        val space = effectPlayer?.space ?: return
        changePath(select = index) { path ->
            val old = path.points.getOrNull(index) ?: return@changePath path
            val p = PathPoint(u = space.toEffectX(x), v = space.toEffectY(y), color = old.color, speed = old.speed, width = old.width)
            path.copy(points = path.points.toMutableList().also { it[index] = p })
        }
    }

    fun pathSelectPoint(index: Int) {
        _paths.update { it.copy(selectedPoint = if (it.current?.points?.indices?.contains(index) == true) index else -1) }
    }

    fun pathDeletePoint(index: Int) {
        changePath(select = (index - 1).coerceAtLeast(0)) { path ->
            if (index !in path.points.indices) path else path.copy(points = path.points.filterIndexed { k, _ -> k != index })
        }
    }

    /** Colour of the selected point. */
    fun pathPointColor(color: Int) {
        val i = _paths.value.selectedPoint
        if (i < 0) return
        changePath { path -> path.copy(points = path.points.mapIndexed { k, p -> if (k == i) p.copy(color = color and 0xFFFFFF) else p }) }
    }

    /** Speed (m/s) of the selected point. */
    fun pathPointSpeed(speed: Float) {
        val i = _paths.value.selectedPoint
        if (i < 0) return
        val v = speed.coerceIn(LightPaths.MIN_SPEED, LightPaths.MAX_SPEED)
        changePath { path -> path.copy(points = path.points.mapIndexed { k, p -> if (k == i) p.copy(speed = v) else p }) }
    }

    fun setPathClosed(closed: Boolean) = changePath { it.copy(closed = closed) }

    fun setPathEditing(on: Boolean) {
        _paths.update { it.copy(editing = on, selectedPoint = if (on) it.selectedPoint else -1) }
    }

    /** A new, empty path (selected, in edit mode). */
    fun newPath() {
        _paths.update { st ->
            val p = LightPath(id = newPathId(), name = LightPaths.newName(st.saved.paths))
            st.copy(saved = st.saved.copy(paths = st.saved.paths + p, selected = p.id), editing = true, selectedPoint = -1)
        }
        pathsChanged()
    }

    fun selectPath(id: String) {
        _paths.update { it.copy(saved = it.saved.copy(selected = id), selectedPoint = -1) }
        pathsChanged()
    }

    fun renamePath(name: String) {
        val n = name.trim().take(40)
        if (n.isEmpty()) return
        changePath { it.copy(name = n) }
    }

    fun deletePath() {
        _paths.update { st ->
            val cur = st.saved.current ?: return@update st
            val rest = st.saved.paths.filter { it.id != cur.id }
            st.copy(saved = SavedPaths(rest, rest.firstOrNull()?.id), selectedPoint = -1)
        }
        pathsChanged()
    }

    // ---- presets and playlist ----

    /** Loads the room's presets (a demo room starts with examples) and keeps [leftovers] of the effect merge as presets. */
    private suspend fun loadPresets(r: Room, key: String, wholeRoom: Boolean, leftovers: List<Triple<String, EffectKind, EffectParams>>) {
        presetKey = key
        val space = effectPlayer?.space
        val addressing = _state.value.session?.addressing
        var saved = presetRepo.load(key)
        if (saved == null && wholeRoom && space != null && addressing != null) {
            saved = DemoPresets.forRoom(r, space, addressing, _paths.value.saved)?.also { presetRepo.save(key, it) }
        }
        var s = saved ?: SavedPresets()
        if (leftovers.isNotEmpty() && space != null && addressing != null) {
            for ((label, kind, params) in leftovers) {
                val name = Presets.newName(str(R.string.preset_before_merge, label), s.presets)
                s = s.copy(presets = s.presets + Presets.capture(newPathId(), name, kind, params, space, addressing))
            }
            presetRepo.save(key, s)
            // the converted settings are saved too, so this happens once
            scheduleSave()
        }
        _presets.value = PresetsUiState(s)
    }

    private fun changePresets(change: (SavedPresets) -> SavedPresets) {
        val before = _presets.value.saved
        _presets.update { it.copy(saved = change(it.saved)) }
        val after = _presets.value.saved
        if (after == before) return
        val key = presetKey ?: return
        ioScope.launch {
            try {
                presetRepo.save(key, after)
            } catch (e: Exception) {
                _state.update { it.copy(error = str(R.string.err_save_presets, e.message ?: e.toString())) }
            }
        }
        if (after.playlist != before.playlist && _presets.value.playing) playlistChanged()
    }

    /** Saves the current effect with all its settings as a preset named [name] (a default name if blank). */
    fun savePreset(name: String?) {
        val player = effectPlayer ?: return
        val addressing = _state.value.session?.addressing ?: return
        val e = _effects.value
        val n = name?.trim()?.take(40)?.ifEmpty { null } ?: Presets.newName(e.kind.label, _presets.value.saved.presets)
        val path = if (e.kind == EffectKind.PATH) _paths.value.current else null
        val preset = Presets.capture(newPathId(), n, e.kind, e.current, player.space, addressing, path)
        changePresets { it.copy(presets = it.presets + preset) }
        _presets.update { it.copy(activePreset = preset.id) }
    }

    fun renamePreset(id: String, name: String) {
        val n = name.trim().take(40)
        if (n.isEmpty()) return
        changePresets { s -> s.copy(presets = s.presets.map { if (it.id == id) it.copy(name = n) else it }) }
    }

    /** Overwrites preset [id] with the current effect and its settings (keeping its name). */
    fun updatePreset(id: String) {
        val player = effectPlayer ?: return
        val addressing = _state.value.session?.addressing ?: return
        val old = _presets.value.saved.preset(id) ?: return
        val e = _effects.value
        val path = if (e.kind == EffectKind.PATH) _paths.value.current else null
        val p = Presets.capture(id, old.name, e.kind, e.current, player.space, addressing, path)
        changePresets { s -> s.copy(presets = s.presets.map { if (it.id == id) p else it }) }
    }

    /** Deletes preset [id] and its playlist entries. */
    fun deletePreset(id: String) {
        changePresets { s ->
            s.copy(presets = s.presets.filter { it.id != id }, playlist = s.playlist.copy(entries = s.playlist.entries.filter { it.presetId != id }))
        }
        if (_presets.value.activePreset == id) _presets.update { it.copy(activePreset = null) }
    }

    /** Plays preset [id] (stops the playlist). */
    fun applyPreset(id: String) {
        stopPlaylist()
        showPreset(id, 0.0)
    }

    /**
     * Shows preset [id]: its effect and settings (positions resolved for the current maps), as the
     * selected effect; crossfades over [fade] seconds if an effect is playing. False if it cannot
     * play here (gone, or no map).
     */
    private fun showPreset(id: String, fade: Double): Boolean {
        val player = effectPlayer ?: return false
        val addressing = _state.value.session?.addressing ?: return false
        val preset = _presets.value.saved.preset(id) ?: return false
        val kind = preset.effectKind ?: return false
        val params = Presets.resolve(preset, player.space, addressing)
        val effect = kind.create()
        if (kind == EffectKind.PATH) {
            presetPath(preset)
            if (effect is PathEffect) effect.spec = _paths.value.current?.let { LightPaths.resolve(it, addressing, player.space).spec }
        }
        _effects.update { it.copy(mode = MapMode.EFFECTS, kind = kind, params = it.params + (kind to params)) }
        _paths.update { it.copy(editing = false) }
        _presets.update { it.copy(activePreset = id) }
        stopPattern()
        paintSession?.stop()
        if (player.playing) player.crossfadeTo(effect, params, fade) else {
            player.crossfadeTo(effect, params, 0.0)
        }
        handedBack = false
        updateDisplaySource()
        player.start()
        scheduleSave()
        return true
    }

    /** Selects the path of [preset]: the referenced one if it still exists, else its embedded copy (added back). */
    private fun presetPath(preset: Preset) {
        val saved = _paths.value.saved
        val existing = saved.paths.firstOrNull { it.id == preset.pathId }
        val path = when {
            existing != null -> existing
            preset.path != null -> {
                val p = preset.path.let { if (saved.paths.any { o -> o.id == it.id }) it.copy(id = newPathId()) else it }
                _paths.update { it.copy(saved = it.saved.copy(paths = it.saved.paths + p)) }
                p
            }
            else -> return
        }
        _paths.update { it.copy(saved = it.saved.copy(selected = path.id), selectedPoint = -1) }
        pathSaveJob?.cancel()
        pathSaveJob = viewModelScope.launch { delay(500); flushPathSave() }
    }

    fun addToPlaylist(presetId: String) =
        changePresets { it.copy(playlist = it.playlist.copy(entries = it.playlist.entries + PlaylistEntry(presetId))) }

    fun removeFromPlaylist(index: Int) =
        changePresets { s -> s.copy(playlist = s.playlist.copy(entries = s.playlist.entries.filterIndexed { k, _ -> k != index })) }

    /** Moves playlist entry [index] by [delta] places. */
    fun moveInPlaylist(index: Int, delta: Int) = changePresets { s ->
        val list = s.playlist.entries.toMutableList()
        val to = index + delta
        if (index !in list.indices || to !in list.indices) return@changePresets s
        list.add(to, list.removeAt(index))
        s.copy(playlist = s.playlist.copy(entries = list))
    }

    fun setEntrySeconds(index: Int, seconds: Float) = changePresets { s ->
        val v = seconds.coerceIn(PlaylistEntry.MIN_SECONDS, PlaylistEntry.MAX_SECONDS)
        s.copy(playlist = s.playlist.copy(entries = s.playlist.entries.mapIndexed { k, e -> if (k == index) e.copy(seconds = v) else e }))
    }

    fun setShuffle(on: Boolean) = changePresets { it.copy(playlist = it.playlist.copy(shuffle = on)) }

    /** The transition between presets: [seconds] of crossfade, 0 = a hard cut (keeps the crossfade length for later). */
    fun setCrossfade(seconds: Float) = changePresets {
        if (seconds <= 0f) it.copy(playlist = it.playlist.copy(hardCut = true))
        else it.copy(playlist = it.playlist.copy(crossfade = seconds.coerceAtMost(de.soerface.raumlicht.rooms.Playlist.MAX_CROSSFADE), hardCut = false))
    }

    private fun nowSeconds(): Double = SystemClock.elapsedRealtime() / 1000.0

    /** Plays the playlist (from entry [from], or the first); it keeps playing with the screen off (foreground service). */
    fun playPlaylist(from: Int = 0) {
        val entries = _presets.value.saved.playable
        if (entries.isEmpty() || effectPlayer == null) return
        stopPlaylist()
        val list = _presets.value.saved.playlist
        // the entry asked for, as an index into the playable entries
        val wanted = list.entries.getOrNull(from)?.let { e -> entries.indexOf(e) }?.takeIf { it >= 0 } ?: 0
        val r = PlaylistRunner(entries.map { it.seconds.toDouble() }, list.shuffle)
        runner = r
        playing = entries
        val first = r.start(nowSeconds(), wanted.takeIf { from > 0 || !list.shuffle })
        if (!playEntry(first, list.fadeSeconds)) return
        syncPlayback()
        playlistJob = viewModelScope.launch {
            while (isActive) {
                delay(250)
                // switching by bars while the music has a beat, else by time
                if (r.paused != (_presets.value.held || barsLive())) syncPause()
                val i = r.update(nowSeconds())
                if (i >= 0) playEntry(i, _presets.value.saved.playlist.fadeSeconds)
            }
        }
    }

    /** Shows entry [i] of [playing]; entries that cannot play here are skipped. False if none can (the playlist stops). */
    private fun playEntry(i: Int, fade: Double): Boolean {
        val r = runner ?: return false
        var k = i
        repeat(playing.size) {
            if (showPreset(playing[k].presetId, fade)) {
                barsInEntry = 0
                val e = playing[k]
                val index = _presets.value.saved.playlist.entries.indexOf(e)
                val ends = SystemClock.elapsedRealtime() + (r.remaining(nowSeconds()) * 1000).toLong()
                val bars = if (barsLive()) _presets.value.saved.playlist.bars else -1
                _presets.update { it.copy(playingEntry = index.coerceAtLeast(0), entryEndsAt = ends, barsLeft = bars) }
                publishPlayback()
                return true
            }
            k = r.next(nowSeconds())
        }
        stopPlaylist()
        _state.update { it.copy(error = str(R.string.err_playlist_none)) }
        return false
    }

    /** Skips to the next playlist entry (and ends a hold). */
    fun nextInPlaylist() {
        val r = runner ?: return
        _presets.update { it.copy(held = false) }
        playEntry(r.next(nowSeconds()), _presets.value.saved.playlist.fadeSeconds)
        syncPause()
    }

    /** "Hold" / resume: stay on the entry playing (the playlist's time stands still), or go on with it. */
    fun toggleHold() {
        if (runner == null) return
        _presets.update { it.copy(held = !it.held) }
        syncPause()
    }

    /** Pauses or resumes the runner's time to match the hold, and shows when the entry ends. */
    private fun syncPause() {
        val r = runner ?: return
        val now = nowSeconds()
        val bars = barsLive()
        if (_presets.value.held || bars) r.pause(now) else r.resume(now)
        val left = if (bars) (_presets.value.saved.playlist.bars - barsInEntry).coerceAtLeast(1) else -1
        _presets.update { it.copy(entryEndsAt = SystemClock.elapsedRealtime() + (r.remaining(now) * 1000).toLong(), barsLeft = left) }
        publishPlayback()
    }

    fun stopPlaylist() {
        playlistJob?.cancel()
        playlistJob = null
        runner = null
        playing = emptyList()
        if (_presets.value.playing || _presets.value.held) _presets.update { it.copy(playingEntry = -1, entryEndsAt = 0, held = false, barsLeft = -1) }
        syncPlayback()
    }

    /** The playlist was edited while playing: go on with the new one from the entry playing. */
    private fun playlistChanged() {
        val entries = _presets.value.saved.playable
        if (entries.isEmpty()) return stopPlaylist()
        val cur = playing.getOrNull(runner?.current ?: -1)
        val r = PlaylistRunner(entries.map { it.seconds.toDouble() }, _presets.value.saved.playlist.shuffle)
        val at = entries.indexOf(cur).takeIf { it >= 0 }
        r.start(nowSeconds(), at ?: 0)
        if (_presets.value.held) r.pause(nowSeconds())
        runner = r
        playing = entries
        if (at == null) playEntry(r.current, _presets.value.saved.playlist.fadeSeconds) else {
            val index = _presets.value.saved.playlist.entries.indexOf(entries[at])
            _presets.update { it.copy(playingEntry = index, entryEndsAt = SystemClock.elapsedRealtime() + (r.remaining(nowSeconds()) * 1000).toLong()) }
            publishPlayback()
        }
    }

    // ---- music reaction ----

    /** The live inputs for the player's frame at [clockMillis] (monotonic). */
    private fun musicInputs(clockMillis: Long): ModInputs {
        val fresh = _music.value.on && engine?.snapshot(musicSnap) == true
        return reactor.update(clockMillis / 1000.0, musicSnap, fresh)
    }

    /** "React to music" on or off (the UI asked for the microphone permission before). */
    fun setMusic(on: Boolean) {
        _music.update { it.copy(on = on, error = null) }
        if (!on) {
            _music.update { it.copy(flashTest = false) }
            effectPlayer?.flashTest = false
        }
        updateMusic()
    }

    /** Demo rooms: the synthetic beat (true) or the microphone. */
    fun setDemoBeat(on: Boolean) {
        _music.update { it.copy(demoChoice = on) }
        updateMusic()
    }

    fun setMusicLatency(ms: Int) {
        val v = ms.coerceIn(0, MAX_LATENCY_MS)
        _music.update { it.copy(latencyMs = v) }
        reactor.latency = v / 1000.0
        ioScope.launch { runCatching { settings.setMusicLatencyMs(v) } }
    }

    fun setFlashTest(on: Boolean) {
        _music.update { it.copy(flashTest = on) }
        effectPlayer?.flashTest = on
    }

    /** Runs the audio while music is on and an effect plays (else stops it: the mic is off), and shows what it hears. */
    private fun updateMusic() {
        val m = _music.value
        val demoRoom = _state.value.session?.demo == true
        if (demoRoom != m.demoRoom) _music.update { it.copy(demoRoom = demoRoom) }
        val want = m.on && effectPlayer?.playing == true && _effects.value.mode == MapMode.EFFECTS
        val demo = _music.value.demoBeat
        var e = engine
        if (e != null && (!want || engineDemo != demo || !e.running)) {
            val failed = e.error
            e.stop()
            engine = null
            e = null
            if (failed != null) _music.update { it.copy(on = false, error = failed) }
        }
        if (e == null && want && _music.value.on) {
            val app = getApplication<Application>()
            e = MusicEngine { if (demo) DemoAudioInput() else MicAudioInput(app) }
            engineDemo = demo
            engine = e
            e.start()
        }
        val listening = engine != null
        val st = musicSnap
        _music.update {
            it.copy(
                listening = listening,
                locked = listening && reactor.inputs.locked,
                beating = listening && reactor.inputs.beating,
                bpm = if (listening) st.bpm else 0f,
                confidence = if (listening) st.confidence else 0f,
                level = if (listening) st.level else 0f,
                silent = !listening || st.silent,
            )
        }
        val mic = _music.value.micActive
        if (PlaybackBridge.micActive.value != mic) {
            PlaybackBridge.micActive.value = mic
            // the playlist's service then declares (or drops) the microphone
            if (PlaybackBridge.status.value != null) PlaybackService.start(getApplication())
        }
    }

    /** Switching presets by bars: the music has a beat, music is on and the playlist has a bar count. */
    private fun barsLive(): Boolean =
        runner != null && _presets.value.saved.playlist.bars > 0 && _music.value.on && reactor.inputs.locked && reactor.inputs.live > 0.5f

    /** A new bar of music (from the player's frame): counts it for the playlist and switches on the last. */
    private fun onMusicBar() {
        val r = runner ?: return
        if (!barsLive() || _presets.value.held) return
        barsInEntry++
        val bars = _presets.value.saved.playlist.bars
        if (barsInEntry >= bars) {
            playEntry(r.next(nowSeconds()), _presets.value.saved.playlist.fadeSeconds)
            syncPause()
        } else {
            _presets.update { it.copy(barsLeft = bars - barsInEntry) }
            publishPlayback()
        }
    }

    fun setPlaylistBars(bars: Int) = changePresets { it.copy(playlist = it.playlist.copy(bars = bars.coerceAtLeast(0))) }

    /** What the notification shows. */
    private fun publishPlayback() = syncPlayback()

    /**
     * What streams to the LEDs now, for the foreground service and its notification: the
     * playlist, an effect, or a painting with something lit (null: nothing; the service stops).
     * Starts the service when something starts streaming (the app is in the foreground then).
     */
    private fun syncPlayback() {
        _painted.value = paintSession?.painter?.painted()?.any { it != 0 } == true
        val room = _state.value.session?.label ?: ""
        val st = _presets.value
        val entry = st.saved.playlist.entries.getOrNull(st.playingEntry)
        val effect = effectPlayer?.takeIf { it.playing && _effects.value.mode == MapMode.EFFECTS }
        val paint = paintSession?.takeIf { it.streaming && _effects.value.mode == MapMode.PAINT && it.painter.painted().any { c -> c != 0 } }
        val next = when {
            runner != null && entry != null -> PlaybackBridge.Status(
                kind = PlaybackBridge.Kind.PLAYLIST,
                room = room,
                title = st.saved.preset(entry.presetId)?.name ?: str(R.string.playlist),
                endsAt = st.entryEndsAt,
                held = st.held,
                bars = if (st.barsLeft >= 0) st.saved.playlist.bars else 0,
            )
            effect != null -> PlaybackBridge.Status(
                kind = PlaybackBridge.Kind.EFFECT,
                room = room,
                title = st.activePreset?.let { id -> st.saved.preset(id)?.name } ?: str(_effects.value.kind.labelRes()),
            )
            paint != null && _state.value.pattern == null -> PlaybackBridge.Status(PlaybackBridge.Kind.PAINT, room, str(R.string.playing_painting))
            else -> null
        }
        val before = PlaybackBridge.status.value
        if (next == before) return
        PlaybackBridge.status.value = next
        if (next != null && before == null) PlaybackService.start(getApplication())
    }

    /** Whether something streams to the LEDs (an effect, the playlist, a painting). */
    val streaming: Boolean get() {
        syncPlayback()
        return PlaybackBridge.status.value != null
    }

    /**
     * Stop from the notification: the playlist, the effect and the painting stop and the strips
     * go back to WLED (its own effect). Without the app on screen the room is closed too.
     */
    fun stopOutput() {
        resumeOnReturn = false
        stopPlaylist()
        effectPlayer?.stop()
        paintSession?.stop()
        patternJob?.cancel()
        patternJob = null
        if (_effects.value.mode == MapMode.EFFECTS) {
            _effects.update { it.copy(mode = MapMode.PAINT) }
            scheduleSave()
        }
        _state.update { it.copy(pattern = null) }
        handBack()
        output?.release()
        syncPlayback()
        if (!uiOpen) disconnect()
    }

    private val gifExport = de.soerface.raumlicht.export.GifExportJob(viewModelScope)

    /** "Save on WLED": its dialog, null while closed. */
    val gifExportState: StateFlow<de.soerface.raumlicht.export.GifExportState?> get() = gifExport.state

    /** Opens "Save on WLED" for the selected effect as it is set now: looks at the WLED, changes nothing yet. */
    fun openGifExport() {
        val player = effectPlayer ?: return
        val kind = _effects.value.kind
        val path = (player.effect as? PathEffect)?.spec
        val files = devices.singleOrNull()?.files
        val problem = when {
            devices.size > 1 -> de.soerface.raumlicht.export.GifProblem.SEVERAL_DEVICES
            files == null -> de.soerface.raumlicht.export.GifProblem.NO_NETWORK
            else -> de.soerface.raumlicht.export.EffectGif.problem(kind, path)
        }
        if (problem != null || files == null) return gifExport.fail(problem!!)
        gifExport.open(
            de.soerface.raumlicht.export.GifExportJob.Request(
                wled = files,
                source = de.soerface.raumlicht.export.EffectGif.source(kind, _effects.value.current, player.renderSpace, path),
                colorCorrection = _colorCorrection.value,
                brightness = _paint.value.brightness,
                stopStream = ::stopOutput,
            ),
        )
    }

    fun startGifExport(name: String, replace: Int?, boot: Boolean) = gifExport.start(name, replace, boot)

    fun closeGifExport() = gifExport.close()

    /**
     * Whether the devices of the open view can be reached, for the service's auto-stop
     * ([de.soerface.raumlicht.playlist.AutoStop]): each device's last poll, its stream's back-off
     * and, on a USB cable, its link.
     */
    fun reachability(): de.soerface.raumlicht.playlist.RoomReach {
        val s = _state.value.session ?: return de.soerface.raumlicht.playlist.RoomReach(emptyList())
        val outputs = output?.outputs
        return de.soerface.raumlicht.playlist.RoomReach(devices.mapIndexed { i, dev ->
            val st = s.devices.getOrNull(i)
            val seg = segmentDevices.indexOf(i)
            val out = if (seg >= 0) outputs?.getOrNull(seg) else null
            de.soerface.raumlicht.playlist.DeviceReach(
                label = st?.let { "${it.label} (${it.host})" } ?: "#$i",
                answered = st?.online == true,
                backingOff = (out as? de.soerface.raumlicht.wled.DdpOutput)?.backingOff
                    ?: (out as? de.soerface.raumlicht.usb.SerialLedOutput)?.backingOff ?: false,
                usbLinked = (dev as? de.soerface.raumlicht.usb.UsbWledDevice)?.linked,
            )
        })
    }

    /**
     * The room stopped streaming by itself (the service's auto-stop: no device reachable for a
     * while, the app in the background). Like [stopOutput], but the room keeps its mode (effect
     * or painting) for when the app is opened again: with the activity still there the room stays
     * open and plays again once it is visible ([resumeAfterAutoStop]); without it the room is
     * closed and plays again when it is opened, as always.
     */
    fun autoStop() {
        stopPlaylist()
        effectPlayer?.stop()
        paintSession?.stop()
        stopPattern()
        handBack()
        output?.release()
        syncPlayback()
        if (uiOpen && _state.value.session != null) resumeOnReturn = true else disconnect()
    }

    /** Set by [autoStop] while the room stays open: plays again when the app is visible. */
    private var resumeOnReturn = false

    private fun resumeAfterAutoStop() {
        if (!resumeOnReturn) return
        resumeOnReturn = false
        if (_state.value.session == null || _state.value.pattern != null) return
        de.soerface.raumlicht.diag.AppLog.i("playback", "app opened after the auto-stop: playing again")
        if (_effects.value.mode == MapMode.EFFECTS) startEffects()
        else paintSession?.takeIf { it.painter.painted().any { c -> c != 0 } }?.let {
            streamingAgain()
            it.start()
        }
        syncPlayback()
    }

    /** The activity is there (created) or gone (finished): without it, a room that streams nothing is closed. */
    private var uiOpen = false

    fun uiOpened() {
        uiOpen = true
    }

    fun uiClosed() {
        uiOpen = false
        syncPlayback()
        if (!streaming) {
            disconnect()
            engine?.stop()
            engine = null
            PlaybackBridge.micActive.value = false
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
            tool = p.flat.tool.name,
            color = p.color,
            hue = p.hue,
            customSelected = p.customSelected,
            showPhoto = p.showPhoto,
            brushSize = p.flat.brushSize,
            lightSize = p.flat.lightSize,
            tool3D = p.space.tool.name,
            brushSize3D = p.space.brushSize,
            lightSize3D = p.space.lightSize,
            view3D = p.view3D,
            brushMode3D = p.brushMode3D.name,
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
        stopPlaylist()
        paintSession?.stop()
        effectPlayer?.stop()
        patternJob?.cancel()
        _state.update { it.copy(pattern = pattern) }
        if (pattern == null) {
            // handed back to WLED: nothing of ours runs, so the map no longer shows our colours
            if (_effects.value.mode == MapMode.EFFECTS) {
                _effects.update { it.copy(mode = MapMode.PAINT) }
                scheduleSave()
            }
            handBack()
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
        statsJob?.cancel()
        effectDispatcher.close()
        engine?.stop()
        engine = null
        PlaybackBridge.micActive.value = false
        disconnect()
    }

    companion object {
        /** Largest latency offset for the music, ms. */
        const val MAX_LATENCY_MS = 300
        const val POLL_MILLIS = 4_000L
        const val INFO_TIMEOUT_MILLIS = 4_000L

        /** How long opening a room waits for Android's WLED AP dialog and the connection. */
        const val AP_WAIT_MILLIS = 60_000L

        /** How long after the AP connected the devices there are asked again. */
        const val AP_SETTLE_MILLIS = 1_200L

        /** Layout of each simulated strip in a demo room, by its place in the room. */
        val DEMO_SHAPES = listOf(LayoutShape.FREEFORM, LayoutShape.S_CURVE, LayoutShape.SPIRAL, LayoutShape.ZIGZAG)

        /** The 3D demo room's scene (cm): its strips one after the other (see [DemoScene3D.layout]). */
        fun demo3DLayout(r: Room): VirtualLayout3D {
            val counts = r.devices.map { it.ledCount }
            val breaks = counts.runningFold(0) { a, b -> a + b }.drop(1).dropLast(1)
            return DemoScene3D.layout(counts.sum(), breaks)
        }

        /** LEDs of device number [index] of [r] in the room's order. */
        fun demoRange(r: Room, index: Int): IntRange {
            val start = r.devices.take(index).sumOf { it.ledCount }
            return start until start + r.devices[index].ledCount
        }
    }
}
