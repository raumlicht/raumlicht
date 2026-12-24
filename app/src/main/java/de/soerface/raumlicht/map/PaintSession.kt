package de.soerface.raumlicht.map

import de.soerface.raumlicht.effects.StripColor
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Streams a [MapPainter] to an [LedOutput]: after every change, and at [frameMillis] intervals
 * while the light trail animates or a finger rests on the map with the light tool. The output
 * itself limits the rate (~60 fps) and keeps WLED in realtime mode with keep-alives.
 *
 * Not thread safe: use the painter and this session from the [scope]'s (single) thread, in the
 * app the main thread.
 */
class PaintSession(
    val painter: MapPainter,
    private val output: LedOutput,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val frameMillis: Long = 16,
) {
    private val _display = MutableStateFlow(painter.display(clock()))
    /** What the strip shows (before the brightness scale), for drawing the map. */
    val display: StateFlow<IntArray> = _display.asStateFlow()

    /** Send the colours corrected for the LEDs ([StripColor]). */
    var colorCorrection: Boolean = false

    /** Global brightness 0..1 applied to what is sent. */
    var brightness: Float = 1f
        set(value) {
            field = value
            if (streaming) invalidate()
        }

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null
    /** While a light-tool finger rests: lights its spot again every frame (at the given time). */
    private var held: ((Long) -> Unit)? = null

    /** True while this session drives the output. */
    val streaming: Boolean get() = job?.isActive == true

    /** Starts (or keeps) streaming and sends the current state. */
    fun start() {
        if (!streaming) job = scope.launch { loop() }
        invalidate()
    }

    /** Stops sending (the output stays open; someone else may use it now). */
    fun stop() {
        job?.cancel()
        job = null
        held = null
    }

    /** Something changed: redraw and, if streaming, send. */
    fun invalidate() {
        if (streaming) wake.trySend(Unit) else _display.value = painter.display(clock())
    }

    /** Light tool: the finger moved from (x0, y0) to (x1, y1) and rests there until [lightEnd]. */
    fun lightMove(x0: Float, y0: Float, x1: Float, y1: Float, radius: Float, color: Int) {
        painter.light(x0, y0, x1, y1, radius, color, clock())
        held = { now -> painter.light(x1, y1, x1, y1, radius, color, now) }
        start()
    }

    /** Light tool in 3D: the finger is on LED [center] of [g] (and rests there until [lightEnd]). */
    fun lightSphere(g: MapGeometry3D, center: Int, radiusM: Float, color: Int) {
        painter.lightSphere(g, center, radiusM, color, clock())
        held = { now -> painter.lightSphere(g, center, radiusM, color, now) }
        start()
    }

    /** Light tool in 3D: LEDs [indices] under the finger glow with [intensities] (and keep glowing while it rests, until [lightEnd]). */
    fun lightLeds(indices: IntArray, intensities: FloatArray, color: Int) {
        painter.lightLeds(indices, intensities, color, clock())
        held = { now -> painter.lightLeds(indices, intensities, color, now) }
        start()
    }

    fun lightEnd() {
        held = null
    }

    private suspend fun loop() {
        while (true) {
            wake.receive()
            do {
                val now = clock()
                held?.invoke(now)
                val shown = painter.display(now)
                output.show(if (colorCorrection) LedFrame.fromColors(StripColor.frame(shown, brightness)) else painter.frame(now, brightness))
                _display.value = shown
                val animating = held != null || painter.trail.isActive(now)
                if (animating) delay(frameMillis)
            } while (animating || wake.tryReceive().isSuccess)
        }
    }
}
