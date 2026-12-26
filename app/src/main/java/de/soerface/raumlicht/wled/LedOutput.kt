package de.soerface.raumlicht.wled

import kotlinx.coroutines.flow.StateFlow

/** Something that can display LED frames: a real WLED strip (via DDP) or a simulated one. */
interface LedOutput {
    val ledCount: Int

    /** The frame most recently passed to [show] (black before the first one). */
    val lastFrame: StateFlow<LedFrame>

    /** Displays [frame]. Returns quickly; actual sending happens asynchronously. */
    suspend fun show(frame: LedFrame)

    /**
     * Suspends until the frame passed to the last [show] has left the phone (written to the
     * network or the cable), so a caller that times what the strip shows (the calibration) can
     * take its timestamp after it. Outputs that send at once return at once (the default).
     */
    suspend fun awaitSent() {}

    /** What the stream does now (rate, errors), null if this output does not measure it. */
    fun stats(): StreamStats? = null

    /**
     * Stops streaming (no more keep-alives) without closing, so the device falls back to its own
     * effects after its realtime timeout. The next [show] resumes streaming.
     */
    fun release()

    /**
     * Whether the device answers (as its status poll finds): an output to a device that does not
     * may send less often (see [DdpOutput]); true again resumes at once. Ignored by default.
     */
    fun setReachable(reachable: Boolean) {}

    /** Stops streaming and frees resources. The output cannot be used afterwards. */
    fun close()
}
