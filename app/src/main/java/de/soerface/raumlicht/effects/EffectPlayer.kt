package de.soerface.raumlicht.effects

import de.soerface.raumlicht.map.MapPainter
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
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
 * the speed does not make the effect jump. [crossfadeTo] blends from the current effect to
 * another over a few seconds (both keep running meanwhile, each with its own time and speed).
 * Live [inputs] (the music) modulate the parameters per frame and fire or step the effects on
 * the beat (see [Modulation], [MusicLayer]).
 *
 * The loop runs in [context] (in the app its own thread: on the main thread every slow UI frame
 * delayed an LED frame, and uneven frame times make moving light step unevenly, which looks like
 * flicker). The setters and actions may be called from any thread: they and the frame's work
 * share one lock.
 *
 * [space] has both maps of the room (for origins, taps and scenes); the effects render with the
 * one of the selected view ([view3D], see [EffectSpace.forView]), all of them: the current one,
 * the one fading out and the music's timing. Switching the view or the effect takes effect
 * between two frames, never within one.
 */
class EffectPlayer(
    val space: EffectSpace,
    private val output: LedOutput,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val frameMillis: Long = 20,
    private val context: kotlin.coroutines.CoroutineContext = kotlin.coroutines.EmptyCoroutineContext,
) {
    private val lock = Any()

    /** When frames were rendered and handed to the output: their rate and the longest gap. */
    val renderMeter = de.soerface.raumlicht.diag.StreamMeter()

    /** The effect's name for the log. */
    private fun nameOf(e: Effect): String = EffectKind.of(e)?.name ?: e::class.simpleName ?: "?"

    /** Runs [block] while no frame is being made (for changes to the effect object itself). */
    fun <T> locked(block: () -> T): T = synchronized(lock, block)

    /** Frames handed over a second and the longest gap between two, over the last seconds. */
    fun renderStats(): de.soerface.raumlicht.diag.StreamMeter.Snapshot = renderMeter.snapshot(clock())

    init {
        require(space.size == output.ledCount) { "space has ${space.size} LEDs, output ${output.ledCount}" }
    }

    var effect: Effect = SweepEffect()
        set(value) {
            synchronized(lock) {
                if (playing && value::class != field::class) de.soerface.raumlicht.diag.AppLog.i("effect", "now ${nameOf(value)}")
                field = value
                layer.reset(value)
                if (!playing && !switching) renderPreview()
            }
        }

    /** True while [crossfadeTo] sets the effect and its parameters (one preview for both). */
    private var switching = false

    /**
     * Switches to [next] with [nextParams] at once (no fade), in one step: no frame renders the
     * new effect with the old one's parameters (its origin, its direction in space, ...).
     */
    fun show(next: Effect, nextParams: EffectParams) = crossfadeTo(next, nextParams, 0.0, restart = false)

    /**
     * True: effects render in 3D (if [space] has a 3D map), false: on the 2D map ([EffectSpace.flat]).
     * The room's 2D | 3D view.
     */
    var view3D: Boolean = true
        set(value) {
            synchronized(lock) {
                if (field == value) return
                field = value
                de.soerface.raumlicht.diag.AppLog.i("effect", "view ${if (value) "3D" else "2D"}")
                if (!playing) renderPreview()
            }
        }

    /** The space the effects render with now (see [view3D]). */
    val renderSpace: EffectSpace get() = synchronized(lock) { space.forView(view3D) }

    var params: EffectParams = EffectParams()
        set(value) {
            synchronized(lock) {
                field = value
                if (!playing && !switching) renderPreview()
            }
        }

    /** Live inputs for the reactions to the music (see [Modulation]); [ModInputs.NONE] without music. */
    @Volatile var inputs: ModInputs = ModInputs.NONE

    /** Called once per frame with the clock (ms) for the live inputs (the music); null: [inputs] stays as set. */
    @Volatile var live: ((Long) -> ModInputs)? = null

    /** Sync test: instead of the effect, a white flash on every beat (to set the latency by eye). */
    @Volatile var flashTest: Boolean = false

    /** The music's effect on the current effect, and on the one fading out. */
    private var layer = MusicLayer(space.size)
    private var fromLayer = MusicLayer(space.size)
    /** The parameters of this frame (modulated), set by [advance]. */
    private var liveParams: EffectParams = params
    private var fromLiveParams: EffectParams = params

    /** The effect faded out by [crossfadeTo], with its parameters and time; null when no fade runs. */
    private var fromEffect: Effect? = null
    private var fromParams: EffectParams = EffectParams()
    private var fromTime: Double = 0.0
    /** Real seconds into the fade, and its length. */
    private var fadeAt: Double = 0.0
    private var fadeLength: Double = 0.0
    private val fromBuffer = IntArray(space.size)

    /** True while a crossfade runs. */
    val fading: Boolean get() = fromEffect != null

    /**
     * Switches to [next] with [nextParams], blending over [seconds] (real time; 0 or less: a hard
     * cut). The new effect starts at effect time 0.
     */
    fun crossfadeTo(next: Effect, nextParams: EffectParams, seconds: Double) = crossfadeTo(next, nextParams, seconds, restart = true)

    /** [crossfadeTo]; [restart] false: the effect time goes on (choosing an effect by hand). */
    private fun crossfadeTo(next: Effect, nextParams: EffectParams, seconds: Double, restart: Boolean) = synchronized(lock) {
        if (restart || seconds > 0.0) {
            de.soerface.raumlicht.diag.AppLog.i("effect", "crossfade ${"%.1f".format(java.util.Locale.ROOT, seconds)} s to ${nameOf(next)}: $nextParams")
        }
        if (seconds > 0.0) {
            fromEffect = effect
            fromParams = params
            fromTime = time
            fadeAt = 0.0
            fadeLength = seconds
            val m = fromLayer
            fromLayer = layer
            layer = m
        } else {
            fromEffect = null
        }
        if (restart) time = 0.0
        switching = true
        try {
            effect = next
            params = nextParams
        } finally {
            switching = false
        }
        if (!playing) renderPreview()
    }

    /** Send the colours corrected for the LEDs ([StripColor]): the strip then looks like the screen. */
    @Volatile var colorCorrection: Boolean = false

    /** Global brightness 0..1 (squared, like the painter's, see [MapPainter.scale]). */
    @Volatile var brightness: Float = 1f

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
        de.soerface.raumlicht.diag.AppLog.i("effect", "start ${nameOf(effect)}, brightness ${"%.2f".format(java.util.Locale.ROOT, brightness)}, colour correction $colorCorrection: $params")
        job = scope.launch(context) { loop() }
    }

    /** Stops sending; the output stays open for someone else. No frame is shown after this returns. */
    fun stop() {
        if (playing) de.soerface.raumlicht.diag.AppLog.i("effect", "stop ${nameOf(effect)} after $framesShown frames; render ${renderStats()}")
        job?.cancel()
        job = null
    }

    /** A tap at (u, v) in effect space, at the current effect time. */
    fun tap(u: Float, v: Float) = synchronized(lock) {
        effect.tap(u, v, time)
        if (!playing) renderPreview()
    }

    /** A live trigger: see [Effect.trigger]. */
    fun trigger() = synchronized(lock) {
        effect.trigger(time)
    }

    /** A tap on LED [i] (3D view): 2D effects get its 2D position, 3D effects its 3D one. */
    fun tapLed(i: Int) {
        if (i !in 0 until space.size) return
        synchronized(lock) {
            effect.tap(space.u[i], space.v[i], time)
            effect.tap3(space.x[i], space.y[i], space.z[i], time)
            if (!playing) renderPreview()
        }
    }

    private suspend fun loop() {
        var last = clock()
        var next = last
        while (true) {
            val now = clock()
            val frame = synchronized(lock) {
                live?.let { inputs = it(now) }
                advance((now - last) / 1000.0)
                nextFrame()
            }
            last = now
            output.show(frame)
            framesShown++
            renderMeter.record(clock())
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

    /** Moves the effect time(s) on by [seconds] of real time (and lets the music fire and step them). */
    internal fun advance(seconds: Double) {
        val space = space.forView(view3D)
        liveParams = layer.params(params, effect, inputs)
        time = layer.advance(seconds, time, effect, space, liveParams, inputs)
        val from = fromEffect
        if (from != null) {
            fromLiveParams = fromLayer.params(fromParams, from, inputs)
            fromTime = fromLayer.advance(seconds, fromTime, from, space, fromLiveParams, inputs)
            fadeAt += seconds
            if (fadeAt >= fadeLength) fromEffect = null
        }
    }

    /** Renders the current time and makes the frame to send (brightness, colour correction). */
    private fun nextFrame(): LedFrame {
        val shown = render()
        val f = (brightness.coerceIn(0f, 1f) * if (flashTest) 1f else layer.brightness(params, inputs)).let { it * it }
        val sent = when {
            colorCorrection -> IntArray(shown.size) { StripColor.toStrip(shown[it], f) }
            f >= 1f -> shown
            else -> IntArray(shown.size) { MapPainter.blend(0, shown[it], f) }
        }
        return LedFrame.fromColors(sent)
    }

    /** Renders the current time into a new display array (the only per-frame allocation besides the sent frame). */
    internal fun render(): IntArray {
        renderInto(buffer)
        val shown = buffer.copyOf()
        _display.value = shown
        return shown
    }

    /** Renders the current time into [out] (no allocation; for benchmarks and the images). */
    internal fun renderInto(out: IntArray) {
        if (flashTest) {
            val v = if (inputs.live > 0f) inputs.beat else 0f
            out.fill(scaleColor(0xFFFFFF, v * v))
            return
        }
        val space = space.forView(view3D)
        effect.listen(inputs)
        effect.render(time, space, liveParams, out)
        layer.sparkle(out, inputs)
        val from = fromEffect
        if (from != null) {
            from.listen(inputs)
            from.render(fromTime, space, fromLiveParams, fromBuffer)
            fromLayer.sparkle(fromBuffer, inputs)
            blend(fromBuffer, out, fadeLevel(fadeAt / fadeLength), out)
        }
    }

    private fun renderPreview() {
        liveParams = layer.params(params, effect, inputs)
        if (fromEffect != null) fromLiveParams = fromLayer.params(fromParams, fromEffect!!, inputs)
        render()
    }

    companion object {
        /** How far a fade [x] (0..1 of its time) is: smooth at both ends. */
        fun fadeLevel(x: Double): Float = smoothstep(0f, 1f, x.toFloat())

        /** [a] blended towards [b] by [f] (0 = a, 1 = b) per channel, into [out]. */
        fun blend(a: IntArray, b: IntArray, f: Float, out: IntArray) {
            val k = f.coerceIn(0f, 1f)
            for (i in out.indices) {
                val ca = a[i]
                val cb = b[i]
                val r = ((ca shr 16) and 0xFF) + (((cb shr 16) and 0xFF) - ((ca shr 16) and 0xFF)) * k
                val g = ((ca shr 8) and 0xFF) + (((cb shr 8) and 0xFF) - ((ca shr 8) and 0xFF)) * k
                val bl = (ca and 0xFF) + ((cb and 0xFF) - (ca and 0xFF)) * k
                out[i] = ((r + 0.5f).toInt() shl 16) or ((g + 0.5f).toInt() shl 8) or (bl + 0.5f).toInt()
            }
        }
    }
}
