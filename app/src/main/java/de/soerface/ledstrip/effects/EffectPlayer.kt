package de.soerface.ledstrip.effects

import de.soerface.ledstrip.map.MapPainter
import de.soerface.ledstrip.wled.LedFrame
import de.soerface.ledstrip.wled.LedOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/**
 * Plays an [Effect] on an [LedOutput]: renders a frame every [frameMillis] (50 fps by default) on
 * a coroutine in [scope] and shows it. The output does the rest (its own frame cap and keep-alive
 * for WLED's realtime mode).
 *
 * Effect time advances with real time times the speed ([EffectParams.speedFactor]), so changing
 * the speed does not make the effect jump. Not thread safe: use from the [scope]'s (single)
 * thread, in the app the main thread.
 */
class EffectPlayer(
    val space: EffectSpace,
    private val output: LedOutput,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val frameMillis: Long = 20,
) {
    init {
        require(space.size == output.ledCount) { "space has ${space.size} LEDs, output ${output.ledCount}" }
    }

    var effect: Effect = SweepEffect()
        set(value) {
            field = value
            if (!playing) renderPreview()
        }

    var params: EffectParams = EffectParams()
        set(value) {
            field = value
            if (!playing) renderPreview()
        }

    /** Global brightness 0..1 (squared, like the painter's, see [MapPainter.scale]). */
    var brightness: Float = 1f

    /** Effect time in seconds (scaled by the speed). */
    var time: Double = 0.0
        private set

    private val buffer = IntArray(space.size)
    private val _display = MutableStateFlow(IntArray(space.size))
    /** What the strip shows (before the brightness), for drawing the map. */
    val display: StateFlow<IntArray> = _display.asStateFlow()

    /** Number of frames sent to the output. */
    var framesShown: Long = 0
        private set

    private var job: Job? = null

    val playing: Boolean get() = job?.isActive == true

    fun start() {
        if (playing) return
        job = scope.launch { loop() }
    }

    /** Stops sending; the output stays open for someone else. No frame is shown after this returns. */
    fun stop() {
        job?.cancel()
        job = null
    }

    /** A tap at (u, v) in effect space, at the current effect time. */
    fun tap(u: Float, v: Float) {
        effect.tap(u, v, time)
        if (!playing) renderPreview()
    }

    /** A tap on LED [i] (3D view): 2D effects get its 2D position, 3D effects its 3D one. */
    fun tapLed(i: Int) {
        if (i !in 0 until space.size) return
        effect.tap(space.u[i], space.v[i], time)
        effect.tap3(space.x[i], space.y[i], space.z[i], time)
        if (!playing) renderPreview()
    }

    private suspend fun loop() {
        var last = clock()
        var next = last
        while (true) {
            val now = clock()
            time += (now - last) / 1000.0 * params.speedFactor
            last = now
            showFrame()
            next += frameMillis
            val wait = next - clock()
            if (wait > 0) {
                delay(wait)
            } else {
                // too slow: don't try to catch up, just keep going
                next = clock()
                yield()
            }
        }
    }

    private suspend fun showFrame() {
        val shown = render()
        val f = brightness.coerceIn(0f, 1f).let { it * it }
        val sent = if (f >= 1f) shown else IntArray(shown.size) { MapPainter.blend(0, shown[it], f) }
        output.show(LedFrame.fromColors(sent))
        framesShown++
    }

    /** Renders the current time into a new display array (the only per-frame allocation besides the sent frame). */
    private fun render(): IntArray {
        effect.render(time, space, params, buffer)
        val shown = buffer.copyOf()
        _display.value = shown
        return shown
    }

    private fun renderPreview() {
        render()
    }
}
