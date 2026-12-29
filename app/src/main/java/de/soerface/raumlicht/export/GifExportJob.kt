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

    data class Rendering(val progress: Float) : GifExportState
    data class Uploading(val progress: Float) : GifExportState

    /** The preset is being saved: that cannot be cancelled. */
    data object Saving : GifExportState
    data class Done(val preset: Int, val seconds: Double, val fps: Double, val bytes: Int, val exact: Boolean, val whiteLeds: Boolean, val start: StartPreset) : GifExportState

    /** [problem] null: [detail] is a network error. [oldRemoved]: the animation to replace is gone already. */
    data class Failed(val problem: GifProblem?, val detail: String?, val oldRemoved: Boolean = false) : GifExportState
}

/** Runs one export at a time in [scope], computing on [worker]; [state] is null while the dialog is closed. */
class GifExportJob(private val scope: CoroutineScope, private val worker: CoroutineDispatcher = Dispatchers.Default) {
    /** What to export, fixed when it starts. */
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

    fun fail(problem: GifProblem) {
        _state.value = GifExportState.Failed(problem, null)
    }

    /** Looks at the WLED, renders, uploads and saves as our preset and start preset, without asking anything. */
    fun start(r: Request) {
        val installer = WledGifInstaller(r.wled)
        run(GifExportState.Checking, { installer.oldRemoved }) {
            val p = installer.inspect(r.source.ledCount)
            val replace = p.target()
            ensureActive()
            _state.value = GifExportState.Rendering(0f)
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
            val saved = installer.install(p, gif.bytes, replace, System.currentTimeMillis(), saving) {
                // from another thread, as above
                _state.update { s -> if (s is GifExportState.Uploading) GifExportState.Uploading(it) else s }
            }
            // closed while the preset was being saved: that is finished, but the dialog stays closed
            ensureActive()
            _state.value = GifExportState.Done(saved.preset, gif.seconds, gif.fps, gif.bytes.size, gif.exact, p.info.leds.rgbw, saved.start)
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
