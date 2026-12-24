package de.soerface.raumlicht.calibration.sim

import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Random

/**
 * An [LedOutput] whose frames reach the strip after a random delay of [minMillis]..[maxMillis]
 * (Wi-Fi, WLED's update loop), in order: like UDP on a busy network. For the simulations.
 */
class LaggyLedOutput(
    private val inner: LedOutput,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val minMillis: Long,
    private val maxMillis: Long,
    seed: Long = 1,
) : LedOutput {
    private val random = Random(seed)
    private var lastArrival = Long.MIN_VALUE
    private val _lastFrame = MutableStateFlow(LedFrame.black(inner.ledCount))
    override val lastFrame: StateFlow<LedFrame> = _lastFrame.asStateFlow()
    override val ledCount: Int get() = inner.ledCount

    override suspend fun show(frame: LedFrame) {
        _lastFrame.value = frame
        val lag = minMillis + (random.nextDouble() * (maxMillis - minMillis)).toLong()
        val arrival = synchronized(this) {
            maxOf(clock() + lag * 1_000_000, lastArrival + 1).also { lastArrival = it }
        }
        scope.launch {
            val wait = (arrival - clock()) / 1_000_000
            if (wait > 0) delay(wait)
            inner.show(frame)
        }
    }

    override fun release() = inner.release()
    override fun close() = inner.close()
}
