package de.soerface.raumlicht.export

import de.soerface.raumlicht.wled.WledFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Save on WLED", as shown in its dialog. */
sealed interface GifExportState {
    data object Checking : GifExportState

    /**
     * Ready to start; [own] are the animations saved earlier, with the space each choice leaves (key null: a new one).
     * Without [canAdd] every preset number is taken: only replacing works.
     * The WLED starts with preset [boot] (0: none, null: unknown) named [bootName]; [bootFree]: it may become ours by default.
     */
    data class Ready(
        val own: List<WledPresets.Own>,
        val budgets: Map<Int?, Int>,
        val whiteLeds: Boolean,
        val canAdd: Boolean,
        val boot: Int?,
        val bootName: String?,
        val bootFree: Boolean,
    ) : GifExportState
    data class Rendering(val progress: Float) : GifExportState
    data class Uploading(val progress: Float) : GifExportState

    /** The preset is being saved: that cannot be cancelled. */
    data object Saving : GifExportState
    data class Done(val preset: Int, val seconds: Double, val fps: Double, val bytes: Int, val exact: Boolean, val start: StartPreset) : GifExportState

    /** [problem] null: [detail] is a network error. [oldRemoved]: the animation to replace is gone already. */
    data class Failed(val problem: GifProblem?, val detail: String?, val oldRemoved: Boolean = false) : GifExportState
}

/** Runs one export at a time in [scope], computing on [worker]; [state] is null while the dialog is closed. */
class GifExportJob(private val scope: CoroutineScope, private val worker: CoroutineDispatcher = Dispatchers.Default) {
    /** What to export, fixed when the dialog opens. */
    class Request(
        val wled: WledFiles,
        val source: GifSource,
        val colorCorrection: Boolean,
        val brightness: Float,
        val stopStream: () -> Unit,
    )

    private val _state = MutableStateFlow<GifExportState?>(null)
    val state: StateFlow<GifExportState?> = _state.asStateFlow()

    private var job: Job? = null
    private var request: Request? = null
    private var plan: WledGifInstaller.Plan? = null

    fun open(r: Request) = run(GifExportState.Checking) {
        request = r
        val p = WledGifInstaller(r.wled).inspect(r.source.ledCount)
        plan = p
        ensureActive()
        val canAdd = p.presets.free != null
        if (!canAdd && p.presets.own.isEmpty()) throw GifExportException(GifProblem.NO_FREE_PRESET)
        val choices: List<Int?> = p.presets.own.map { it.id } + null
        _state.value = GifExportState.Ready(p.presets.own, choices.associateWith { p.budget(it) }, p.info.leds.rgbw, canAdd, p.boot, p.boot?.let { p.presets.name(it) }, p.bootFree)
    }

    fun fail(problem: GifProblem) {
        _state.value = GifExportState.Failed(problem, null)
    }

    /** Renders, uploads and saves as preset [name], in place of our preset [replace] or as a new one; with [boot] as the start preset. */
    fun start(name: String, replace: Int?, boot: Boolean) {
        val r = request ?: return
        val p = plan ?: return
        val installer = WledGifInstaller(r.wled)
        run(GifExportState.Rendering(0f), { installer.oldRemoved }) {
            // known already: do not render for minutes first
            if (replace == null && p.presets.free == null) throw GifExportException(GifProblem.NO_FREE_PRESET)
            val colors = GifColors(r.colorCorrection, r.brightness, p.light.liveGamma, p.light.gamma)
            val gif = withContext(worker) {
                GifBuilder(r.source, p.layout, colors, p.budget(replace)) {
                    ensureActive()
                    // from another thread: must not open the dialog again after close()
                    _state.update { s -> if (s is GifExportState.Rendering) GifExportState.Rendering(it) else s }
                }.build()
            } ?: throw GifExportException(GifProblem.NO_SPACE)
            ensureActive()
            _state.value = GifExportState.Uploading(0f)
            r.stopStream()
            val saving = { _state.update { s -> if (s is GifExportState.Uploading) GifExportState.Saving else s } }
            val saved = installer.install(p, gif.bytes, name, replace, System.currentTimeMillis(), boot, saving) {
                // from another thread, as above
                _state.update { s -> if (s is GifExportState.Uploading) GifExportState.Uploading(it) else s }
            }
            // closed while the preset was being saved: that is finished, but the dialog stays closed
            ensureActive()
            _state.value = GifExportState.Done(saved.preset, gif.seconds, gif.fps, gif.bytes.size, gif.exact, saved.start)
        }
    }

    /** Cancels what runs (an upload is taken back, a preset being saved is finished) and closes the dialog. */
    fun close() {
        job?.cancel()
        _state.value = null
    }

    private fun run(first: GifExportState, oldRemoved: () -> Boolean = { false }, block: suspend CoroutineScope.() -> Unit) {
        val before = job
        before?.cancel()
        _state.value = first
        job = scope.launch {
            // a cancelled upload is still being taken back
            before?.join()
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // closed meanwhile: nobody to tell
                ensureActive()
                _state.value = if (e is GifExportException) {
                    GifExportState.Failed(e.problem, e.detail, oldRemoved())
                } else {
                    GifExportState.Failed(null, e.message ?: e.toString(), oldRemoved())
                }
            }
        }
    }
}
