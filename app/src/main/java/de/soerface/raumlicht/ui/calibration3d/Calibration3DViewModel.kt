package de.soerface.raumlicht.ui.calibration3d

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.soerface.raumlicht.calibration.CameraFrame
import de.soerface.raumlicht.calibration.ExperimentalDetection
import de.soerface.raumlicht.calibration.ExperimentalDetectionSetting
import de.soerface.raumlicht.data.SettingsRepository
import de.soerface.raumlicht.calibration.GrayImage
import de.soerface.raumlicht.calibration.MotionMonitor
import de.soerface.raumlicht.calibration.MotionProbe
import de.soerface.raumlicht.calibration.StreamFrameSource
import de.soerface.raumlicht.calibration.sim.DemoScene3D
import de.soerface.raumlicht.calibration.sim.LedHistory
import de.soerface.raumlicht.calibration.sim.VirtualLayout3D
import de.soerface.raumlicht.calibration.sim.VirtualWalk
import de.soerface.raumlicht.calibration3d.WalkCamera
import de.soerface.raumlicht.calibration3d.WalkSensors
import de.soerface.raumlicht.calibration3d.WalkSession
import de.soerface.raumlicht.calibration3d.WalkState
import de.soerface.raumlicht.data.Saved3D
import de.soerface.raumlicht.data.SavedView3D
import de.soerface.raumlicht.mapping3d.CameraIntrinsics
import de.soerface.raumlicht.mapping3d.LedMap3D
import de.soerface.raumlicht.mapping3d.Mat3
import de.soerface.raumlicht.mapping3d.Quaternion
import de.soerface.raumlicht.mapping3d.Vec3
import de.soerface.raumlicht.mapping3d.ViewObservation
import de.soerface.raumlicht.ui.calibration.CameraCapture
import de.soerface.raumlicht.ui.calibration.MotionSensor
import de.soerface.raumlicht.wled.LedOutput
import de.soerface.raumlicht.wled.StripLinkMonitor
import de.soerface.raumlicht.wled.sim.SimulatedScene
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import de.soerface.raumlicht.ui.scan.ScanStep
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.tan

/** What a 3D scan covers: more views for the saved map, one strip of it located anew, or a new map. */
sealed interface Scan3DWhat {
    data object Add : Scan3DWhat
    data class Only(val deviceId: String) : Scan3DWhat
    data object Fresh : Scan3DWhat
}

data class Calibration3DUi(
    val step: ScanStep = ScanStep.ALIGN,
    /** What can be scanned (one entry: nothing to choose), and what is; fixed once capturing began. */
    val choices: List<Scan3DWhat> = listOf(Scan3DWhat.Fresh),
    val what: Scan3DWhat = Scan3DWhat.Fresh,
    /** Capture by itself at good spots (only from the capture step on). */
    val auto: Boolean = true,
    val result: LedMap3D? = null,
    /** Computing the result. */
    val finishing: Boolean = false,
    /** The views restored from the saved 3D map (their ids). */
    val restored: Set<Int> = emptySet(),
    /** Demo: orbit angles (degrees) of the captured views, for the walk ring. */
    val demoViewAngles: List<Double> = emptyList(),
    val demo: Boolean = false,
    /** The experimental detection for the captures (colour patterns, refine missing LEDs). */
    val detection: ExperimentalDetection = ExperimentalDetection(),
) {
    val colorPatterns: Boolean get() = detection.useColorPatterns

    /** [walk] has views that are not in the saved map: leaving would lose them. */
    fun hasNewViews(walk: WalkState?): Boolean = walk?.views.orEmpty().any { it.id !in restored }
}

/**
 * The 3D scan on the phone: owns the [WalkSession], the motion sensors and, in demo
 * mode, the [VirtualWalk]. The real camera ([CameraCapture]) belongs to the screen (it is bound to
 * its lifecycle) and is attached with [attachCamera]; its frames go into [frames], which
 * outlives it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Calibration3DViewModel(application: Application) : AndroidViewModel(application) {
    val frames = StreamFrameSource()
    val monitor = MotionMonitor()
    private val sensor = MotionSensor(application, monitor, orientationSensors = true)
    private val settings = SettingsRepository(application)
    /** The saved experimental detection; applied to [_ui] and the session at the end of the constructor. */
    private val detection = ExperimentalDetectionSetting(viewModelScope, { settings.experimentalDetection.first() }, settings::setExperimentalDetection)

    private var capture: CameraCapture? = null
    private var camera3D: Camera3D? = null

    private val _session = MutableStateFlow<WalkSession?>(null)
    val session: WalkSession? get() = _session.value

    /** The walk's state (null before [setup]). */
    val walkState: StateFlow<WalkState?> = _session
        .flatMapLatest { it?.state ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The latest analysed preview frame (the demo shows it). */
    val previewFrame: StateFlow<CameraFrame?> = _session
        .flatMapLatest { it?.preview ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _ui = MutableStateFlow(Calibration3DUi())
    val ui: StateFlow<Calibration3DUi> = _ui.asStateFlow()

    /** Demo mode: the virtual camera walking around the simulated tree. */
    var walk: VirtualWalk? = null
        private set

    private var output: LedOutput? = null
    private var ledCount = 0
    private var demoJobs: List<Job> = emptyList()
    private var sensorsStarted = false

    /** Creates a monitor of whether the device follows the stream, per capture. */
    private var linkFactory: () -> StripLinkMonitor? = { null }
    private var stripBreaks: List<Int> = emptyList()
    private var streamInfo: () -> String? = { null }

    /** The saved 3D map's views to go on with: all, or without those of one strip (its device id). */
    private var savedViews: suspend (without: String?) -> Saved3D? = { null }

    /**
     * Starts the scan once per screen (a later call only resumes it). [savedViews] loads what the
     * room's 3D map was made from; [strips]: the room's devices, to scan one of them anew.
     */
    suspend fun setup(
        out: LedOutput,
        sim: SimulatedScene?,
        savedViews: suspend (without: String?) -> Saved3D?,
        strips: List<String>,
        linkFactory: () -> StripLinkMonitor? = { null },
        streamInfo: () -> String? = { null },
        stripBreaks: List<Int> = emptyList(),
    ) {
        this.stripBreaks = stripBreaks
        this.linkFactory = linkFactory
        this.streamInfo = streamInfo
        _session.value?.let { s ->
            // the screen came back (e.g. rotated): resume where it was
            if (_ui.value.step != ScanStep.CHECK) s.start() else s.pause()
            return
        }
        this.savedViews = savedViews
        output = out
        ledCount = out.ledCount
        if (sim != null && walk == null) {
            val clock: () -> Long = System::nanoTime
            val history = LedHistory(sim.leds.value, clock)
            val layout = demoLayout(ledCount, stripBreaks)
            val w = VirtualWalk(layout, history, clock)
            walk = w
            demoJobs = listOf(
                viewModelScope.launch(Dispatchers.Unconfined) { sim.leds.collect { history.record(it) } },
                viewModelScope.launch(Dispatchers.Default) { w.feedSensors() },
            )
            _ui.update { it.copy(demo = true) }
            // the walk ring shows where the views were taken
            viewModelScope.launch {
                walkState.collect {
                    val angles = _session.value?.observations().orEmpty().mapNotNull { o -> o.orientation?.toMatrix()?.let(::orbitAngle) }
                    if (angles != _ui.value.demoViewAngles) _ui.update { u -> u.copy(demoViewAngles = angles) }
                }
            }
        } else if (sim == null && !sensorsStarted) {
            sensor.start()
            sensorsStarted = true
        }
        if (_ui.value.choices.size < 2) {
            // what the saved map allows: nothing to choose without one
            val choices = if (savedViews(null)?.views.isNullOrEmpty()) listOf(Scan3DWhat.Fresh)
            else listOf(Scan3DWhat.Add) + (if (strips.size > 1) strips.map { Scan3DWhat.Only(it) } else emptyList()) + Scan3DWhat.Fresh
            _ui.update { it.copy(choices = choices, what = choices.first()) }
        }
        startOver()
    }

    /** What to scan (only before the first capture): starts again with the views that go with it. */
    fun choose(what: Scan3DWhat) {
        if (_ui.value.step != ScanStep.ALIGN || what == _ui.value.what || what !in _ui.value.choices) return
        _ui.update { it.copy(what = what) }
        startOver()
    }

    /** The job that starts a session; cancelled by the next one, so an earlier choice cannot start late. */
    private var starting: Job? = null

    /** Throws away the new views: back to aligning, with the saved views of the choice. */
    fun startOver() {
        starting?.cancel()
        _session.value?.stop()
        _session.value = null
        _ui.update { it.copy(step = ScanStep.ALIGN, result = null, finishing = false, restored = emptySet()) }
        starting = viewModelScope.launch {
            val saved = when (val w = _ui.value.what) {
                Scan3DWhat.Add -> savedViews(null)
                is Scan3DWhat.Only -> savedViews(w.deviceId)
                Scan3DWhat.Fresh -> null
            }
            ensureActive()
            startSession(saved?.views?.map { it.toObservation() }.orEmpty())
        }
    }

    private suspend fun startSession(restore: List<ViewObservation>) {
        val out = output ?: return
        val w = walk
        val link = linkFactory()
        val session = if (w != null) WalkSession(ledCount, out, w, w, viewModelScope, link = link, streamInfo = streamInfo, stripBreaks = stripBreaks)
        else WalkSession(ledCount, out, PhoneCamera(), PhoneSensors(), viewModelScope, link = link, streamInfo = streamInfo, stripBreaks = stripBreaks)
        session.colorPatterns = _ui.value.detection.useColorPatterns
        session.refineMissing = _ui.value.detection.useRefineMissing
        // aligning first: nothing is captured before [begin]
        session.setAutoEnabled(false)
        session.restore(restore)
        currentCoroutineContext().ensureActive()
        _session.value = session
        _ui.update { it.copy(restored = restore.map { v -> v.id }.toSet()) }
        session.start()
    }

    /** "Capture": the choice is fixed now. The first view is taken at once, further ones where they help. */
    fun begin() {
        val s = _session.value ?: return
        if (_ui.value.step != ScanStep.ALIGN) return
        _ui.update { it.copy(step = ScanStep.CAPTURE) }
        s.setAutoEnabled(_ui.value.auto)
        if (!s.state.value.started) s.captureNow()
    }

    fun setAuto(on: Boolean) {
        _ui.update { it.copy(auto = on) }
        if (_ui.value.step == ScanStep.CAPTURE) _session.value?.setAutoEnabled(on)
    }

    /** The experimental detection for the next captures (kept for the next calibrations). */
    fun setDetection(d: ExperimentalDetection) = detection.set(d)

    private fun applyDetection(d: ExperimentalDetection) {
        _session.value?.let {
            it.colorPatterns = d.useColorPatterns
            it.refineMissing = d.useRefineMissing
        }
        _ui.update { it.copy(detection = d) }
    }

    fun finish() {
        val s = _session.value ?: return
        if (_ui.value.finishing) return
        _ui.update { it.copy(finishing = true) }
        viewModelScope.launch {
            val map = s.result()
            // started over meanwhile: this result is no longer wanted
            if (_session.value !== s) return@launch
            s.pause()
            _ui.update { it.copy(step = ScanStep.CHECK, result = map, finishing = false) }
        }
    }

    /** From the result back to the walk ("Add view"). */
    fun addView() {
        _session.value?.start()
        _ui.update { it.copy(step = ScanStep.CAPTURE) }
    }

    /** What to save: the result and the views it was made from. */
    fun toSave(): Saved3D? {
        val map = _ui.value.result ?: return null
        val views = _session.value?.observations().orEmpty().map { SavedView3D.of(it) }
        return Saved3D(map, views)
    }

    // ---- the real camera ----

    fun attachCamera(c: CameraCapture, model: Camera3D) {
        capture = c
        camera3D = model
        monitor.pxPerRad = MotionMonitor.pxPerRadian(c.fieldOfViewDegrees ?: MotionMonitor.DEFAULT_FOV_DEGREES, 640)
    }

    fun detachCamera(c: CameraCapture) {
        if (capture === c) {
            capture = null
            camera3D = null
        }
    }

    fun stop() {
        starting?.cancel()
        _session.value?.stop()
    }

    // last in the constructor: every field above exists when the (saved) setting arrives
    init {
        viewModelScope.launch { detection.value.collect { applyDetection(it) } }
    }

    override fun onCleared() {
        _session.value?.stop()
        demoJobs.forEach { it.cancel() }
        if (sensorsStarted) sensor.stop()
    }

    private inner class PhoneCamera : WalkCamera {
        override suspend fun frameAfter(timeNanos: Long): CameraFrame = frames.frameAfter(timeNanos)

        override suspend fun nextPreview(afterNanos: Long): CameraFrame = frames.latest.first { it.timestampNanos > afterNanos }

        override suspend fun lock() {
            capture?.colorFrames = _ui.value.colorPatterns
            capture?.lock()
        }

        override fun unlock() {
            capture?.unlock()
            capture?.colorFrames = false
        }

        override fun intrinsics(image: GrayImage): CameraIntrinsics = camera3D?.intrinsics(image) ?: run {
            val f = max(image.width, image.height) / 2.0 / tan(Math.toRadians(35.0))
            CameraIntrinsics(image.width, image.height, f, f, (image.width - 1) / 2.0, (image.height - 1) / 2.0)
        }

        override fun diagnostics(): String = listOfNotNull(capture?.diagnostics(), camera3D?.diagnostics()).joinToString("\n")
    }

    private inner class PhoneSensors : WalkSensors {
        override val motion: MotionProbe get() = monitor

        private fun rotation() = camera3D?.displayRotationDegrees() ?: 0

        override fun gravityCam(fromNanos: Long, toNanos: Long): Vec3? {
            val a = sensor.averageAccelerometer(fromNanos, toNanos) ?: sensor.lowPassGravity() ?: return null
            return ViewObservation.gravityFromAccelerometer(a[0], a[1], a[2], rotation())
        }

        override fun orientation(): Mat3? {
            val q = sensor.rotationQuaternion() ?: return null
            return ViewObservation.cameraOrientation(Quaternion(q[0].toDouble(), q[1].toDouble(), q[2].toDouble(), q[3].toDouble()), rotation())
        }

        override fun describe(): String = "Motion: " + sensor.describe() + ", %.1f px per degree".format(monitor.pxPerRad * Math.PI.toFloat() / 180f)
    }

    companion object {
        /** Demo: the orbit angle (degrees, as [VirtualWalk.walkTo]) of a camera-to-world rotation looking at the centre. */
        fun orbitAngle(cameraToWorld: Mat3): Double {
            val f = cameraToWorld.col(2)
            return (Math.toDegrees(atan2(-f.x, -f.z)) + 360) % 360
        }

        /** The demo's room: a tree, or for several strips a tree, a helix, a shelf corner … side by side. */
        fun demoLayout(ledCount: Int, breaks: List<Int>): VirtualLayout3D = DemoScene3D.layout(ledCount, breaks)
    }
}
