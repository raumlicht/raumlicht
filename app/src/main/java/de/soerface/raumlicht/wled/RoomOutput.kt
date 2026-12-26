package de.soerface.raumlicht.wled

import de.soerface.raumlicht.rooms.RoomAddressing
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The LEDs of several devices as one [LedOutput]: global LED `i` is LED `i - offset(d)` of device
 * `d` ([addressing]). Every device has its own output (for WLED a [DdpOutput] with its own
 * keep-alive, sequence numbers and RGB/RGBW encoding), so one unreachable device does not hold up
 * the others: a send error stays in that device's output.
 *
 * A device can be taken over for a moment ([overlay], e.g. to blink it): while it is, frames of
 * the room are not sent to it; when the overlay ends it shows the room's current frame again (or
 * is released if the room is not streaming).
 *
 * A device that does not answer ([setReachable] false) gets the frames as usual; its output backs
 * off (see [DdpOutput]), and while no device answers the Wi-Fi lock is not held.
 *
 * With a single device whose output has all the room's LEDs, frames are passed through as they are.
 */
class RoomOutput(
    val addressing: RoomAddressing,
    /** One output per device of [addressing], with that device's LED count. */
    val outputs: List<LedOutput>,
    /** Held while the room streams (one Wi-Fi lock for all devices). */
    private val streamLock: StreamLock? = null,
) : LedOutput {
    init {
        require(outputs.size == addressing.size) { "${outputs.size} outputs for ${addressing.size} devices" }
        for (d in outputs.indices) require(outputs[d].ledCount == addressing.count(d)) {
            "device $d: output has ${outputs[d].ledCount} LEDs, addressing ${addressing.count(d)}"
        }
    }

    override val ledCount: Int = addressing.total

    private val _lastFrame = MutableStateFlow(LedFrame.black(ledCount))
    override val lastFrame: StateFlow<LedFrame> = _lastFrame.asStateFlow()

    private val lock = Any()
    /** The room streams (show was called after the last release). */
    private var streaming = false
    private val overlaid = BooleanArray(outputs.size)
    /** Devices that answer, as far as known ([setReachable]); the Wi-Fi lock is only held for those. */
    private val reachable = BooleanArray(outputs.size) { true }
    private var lockHeld = false

    /** The Wi-Fi lock is worth holding: something streams and a device can receive it. */
    private fun wantLock(): Boolean = synchronized(lock) { reachable.any { it } }

    private fun setLock(on: Boolean) {
        val l = streamLock ?: return
        synchronized(lock) {
            if (on == lockHeld) return
            lockHeld = on
        }
        runCatching { if (on) l.acquire() else l.release() }
    }

    private fun anyActive(): Boolean = synchronized(lock) { streaming || overlaid.any { it } }

    private fun part(frame: LedFrame, d: Int): LedFrame =
        if (outputs.size == 1) frame else frame.slice(addressing.offset(d), addressing.count(d))

    override suspend fun show(frame: LedFrame) {
        require(frame.size == ledCount) { "frame has ${frame.size} LEDs, room has $ledCount" }
        synchronized(lock) { streaming = true }
        setLock(wantLock())
        _lastFrame.value = frame
        for (d in outputs.indices) {
            if (synchronized(lock) { overlaid[d] }) continue
            outputs[d].show(part(frame, d))
        }
    }

    /** Waits for every device's output ([LedOutput.awaitSent]). */
    override suspend fun awaitSent() {
        for (o in outputs) o.awaitSent()
    }

    override fun release() {
        synchronized(lock) { streaming = false }
        for (d in outputs.indices) if (!synchronized(lock) { overlaid[d] }) outputs[d].release()
        if (!anyActive()) setLock(false)
    }

    /**
     * Shows [frame] (the device's LED count) on device [device] instead of the room's frames;
     * null ends the overlay and the device follows the room again.
     */
    suspend fun overlay(device: Int, frame: LedFrame?) {
        val out = outputs[device]
        if (frame != null) {
            synchronized(lock) { overlaid[device] = true }
            setLock(wantLock())
            out.show(frame)
            return
        }
        val resume = synchronized(lock) {
            overlaid[device] = false
            streaming
        }
        if (resume) out.show(part(_lastFrame.value, device)) else out.release()
        if (!anyActive()) setLock(false)
    }

    /** Device [device] answers or not ([LedOutput.setReachable]); the others are not affected. */
    fun setReachable(device: Int, reachable: Boolean) {
        val out = outputs.getOrNull(device) ?: return
        synchronized(lock) { this.reachable[device] = reachable }
        out.setReachable(reachable)
        // no Wi-Fi lock while every device is offline (the stream only tries now and then)
        if (anyActive()) setLock(wantLock())
    }

    override fun setReachable(reachable: Boolean) {
        for (d in outputs.indices) setReachable(d, reachable)
    }

    override fun close() {
        outputs.forEach { it.close() }
        setLock(false)
    }

    /** Send statistics per device (labels in device order), for the calibration details. */
    /** Each device's stream (null where the output does not measure it). */
    fun deviceStats(): List<StreamStats?> = outputs.map { it.stats() }

    fun describe(labels: List<String>): String =
        outputs.mapIndexedNotNull { d, o ->
            ((o as? DdpOutput)?.describe() ?: (o as? de.soerface.raumlicht.usb.SerialLedOutput)?.describe())?.let { if (outputs.size == 1) it else "${labels.getOrElse(d) { "#$d" }}: $it" }
        }.joinToString("; ")
}
