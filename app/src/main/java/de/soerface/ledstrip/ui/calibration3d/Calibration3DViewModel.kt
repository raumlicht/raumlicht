package de.soerface.ledstrip.ui.calibration3d

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.soerface.ledstrip.calibration.CameraFrame
import de.soerface.ledstrip.calibration.GrayImage
import de.soerface.ledstrip.calibration.MotionMonitor
import de.soerface.ledstrip.calibration.MotionProbe
import de.soerface.ledstrip.calibration.StreamFrameSource
import de.soerface.ledstrip.calibration.sim.Layout3DShape
import de.soerface.ledstrip.calibration.sim.LedHistory
import de.soerface.ledstrip.calibration.sim.VirtualLayout3D
import de.soerface.ledstrip.calibration.sim.VirtualWalk
import de.soerface.ledstrip.calibration3d.WalkCamera
import de.soerface.ledstrip.calibration3d.WalkSensors
import de.soerface.ledstrip.calibration3d.WalkSession
import de.soerface.ledstrip.calibration3d.WalkState
import de.soerface.ledstrip.data.Saved3D
import de.soerface.ledstrip.data.SavedView3D
import de.soerface.ledstrip.mapping3d.CameraIntrinsics
import de.soerface.ledstrip.mapping3d.LedMap3D
import de.soerface.ledstrip.mapping3d.Mat3
import de.soerface.ledstrip.mapping3d.Quaternion
import de.soerface.ledstrip.mapping3d.Vec3
import de.soerface.ledstrip.mapping3d.ViewObservation
import de.soerface.ledstrip.ui.calibration.CameraCapture
import de.soerface.ledstrip.ui.calibration.MotionSensor
import de.soerface.ledstrip.wled.LedOutput
import de.soerface.ledstrip.wled.StripLinkMonitor
import de.soerface.ledstrip.wled.sim.SimulatedScene
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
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

enum class Screen3D { WALK, RESULT }

data class Calibration3DUi(
    val screen: Screen3D = Screen3D.WALK,
    val result: LedMap3D? = null,
    /** Computing the result. */
    val finishing: Boolean = false,
    /** Views restored from the saved 3D map. */
    val restored: Int = 0,
    /** Demo: orbit angles (degrees) of the captured views, for the walk ring. */
    val demoViewAngles: List<Double> = emptyList(),
    val demo: Boolean = false,
    /** Experimental colour patterns for the captures. */
    val colorPatterns: Boolean = false,
)

/**
 * The 3D calibration walk on the phone: owns the [WalkSession], the motion sensors and, in demo
 * mode, the [VirtualWalk]. The real camera ([CameraCapture]) belongs to the screen (it is bound to
 * its lifecycle) and is attached with [attachCamera]; its frames go into [frames], which
 * outlives it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Calibration3DViewModel(application: Application) : AndroidViewModel(application) {
    val frames = StreamFrameSource()
    val monitor = MotionMonitor()
    private val sensor = MotionSensor(application, monitor, orientationSensors = true)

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

    /** Starts the walk once per screen (later calls are ignored), continuing [saved] views if given. */
    /** Creates a monitor of whether the device follows the stream, per capture. */
    private var linkFactory: () -> StripLinkMonitor? = { null }
    private var stripBreaks: List<Int> = emptyList()
    private var streamInfo: () -> String? = { null }

    fun setup(
        out: LedOutput,
        sim: SimulatedScene?,
        saved: Saved3D?,
        linkFactory: () -> StripLinkMonitor? = { null },
        streamInfo: () -> String? = { null },
        stripBreaks: List<Int> = emptyList(),
    ) {
        this.stripBreaks = stripBreaks
        this.linkFactory = linkFactory
        this.streamInfo = streamInfo
        _session.value?.let { s ->
            // the screen came back (e.g. rotated): resume where it was
            if (_ui.value.screen == Screen3D.WALK) s.start() else s.pause()
            return
        }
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
        } else if (!sensorsStarted) {
            sensor.start()
            sensorsStarted = true
        }
        startSession(saved?.views?.map { it.toObservation() }.orEmpty())
    }

    private fun startSession(restore: List<ViewObservation>) {
        val out = output ?: return
        val w = walk
        val link = linkFactory()
        val session = if (w != null) WalkSession(ledCount, out, w, w, viewModelScope, link = link, streamInfo = streamInfo, stripBreaks = stripBreaks)
        else WalkSession(ledCount, out, PhoneCamera(), PhoneSensors(), viewModelScope, link = link, streamInfo = streamInfo, stripBreaks = stripBreaks)
        session.colorPatterns = _ui.value.colorPatterns
        _session.value = session
        _ui.update { it.copy(screen = Screen3D.WALK, result = null, restored = restore.size) }
        viewModelScope.launch {
            session.restore(restore)
            session.start()
        }
    }

    /** Experimental colour patterns for the next captures. */
    fun setColorPatterns(on: Boolean) {
        _session.value?.colorPatterns = on
        _ui.update { it.copy(colorPatterns = on) }
    }

    /** Throws away all views and starts again. */
    fun startOver() {
        _session.value?.stop()
        _session.value = null
        startSession(emptyList())
    }

    fun finish() {
        val s = _session.value ?: return
        if (_ui.value.finishing) return
        _ui.update { it.copy(finishing = true) }
        viewModelScope.launch {
            val map = s.result()
            s.pause()
            _ui.update { it.copy(screen = Screen3D.RESULT, result = map, finishing = false) }
        }
    }

    /** From the result back to the walk ("Add view"). */
    fun addView() {
        _session.value?.start()
        _ui.update { it.copy(screen = Screen3D.WALK) }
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
        _session.value?.stop()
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

        /** The demo's room: a tree, or for several strips a tree, a helix, a wall … side by side. */
        fun demoLayout(ledCount: Int, breaks: List<Int>): VirtualLayout3D {
            val bounds = (listOf(0) + breaks.filter { it in 1 until ledCount } + ledCount).zipWithNext()
            if (bounds.size < 2) return VirtualLayout3D.create(Layout3DShape.TREE, ledCount)
            val shapes = listOf(Layout3DShape.TREE, Layout3DShape.HELIX, Layout3DShape.WAVY_WALL, Layout3DShape.FREEFORM)
            var x = 0.0
            val parts = bounds.mapIndexed { k, (a, b) ->
                val l = VirtualLayout3D.create(shapes[k % shapes.size], b - a)
                val minX = l.positions.minOf { it.x }
                val maxX = l.positions.maxOf { it.x }
                val part = l to Vec3(x - minX, 0.0, 0.0)
                x += maxX - minX + 40.0
                part
            }
            return VirtualLayout3D.combine(parts)
        }
    }
}
