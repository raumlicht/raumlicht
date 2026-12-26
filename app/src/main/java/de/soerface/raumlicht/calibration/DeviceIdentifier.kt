package de.soerface.raumlicht.calibration

import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
import de.soerface.raumlicht.wled.StripLink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Several devices as "LEDs" of one output: LED k + 1 is all LEDs of device k (in that LED's
 * colour). LED 0 belongs to no device and never lights, so every device's Gray code has a bit
 * set: a pixel that is lit in all-on but dark in every bit frame is noise, not a device.
 */
class DeviceGroupOutput(val devices: List<LedOutput>) : LedOutput {
    override val ledCount: Int = devices.size + 1

    private val _lastFrame = MutableStateFlow(LedFrame.black(ledCount))
    override val lastFrame: StateFlow<LedFrame> = _lastFrame.asStateFlow()

    override suspend fun show(frame: LedFrame) {
        require(frame.size == ledCount)
        _lastFrame.value = frame
        for ((k, d) in devices.withIndex()) d.show(LedFrame.solid(d.ledCount, frame[k + 1]))
    }

    override suspend fun awaitSent() {
        for (d in devices) d.awaitSent()
    }

    override fun release() {
        for (d in devices) d.release()
    }

    override fun close() {
        for (d in devices) d.close()
    }
}

/** A device seen by [DeviceIdentifier]: where its light is in the picture (0..1 of the frame). */
data class IdentifiedDevice(
    /** Index into the identifier's devices. */
    val device: Int,
    val x: Float,
    val y: Float,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    /** Lit pixels that decoded to it (analysis resolution). */
    val pixels: Int,
    /** Mean bit margin of those pixels (1 = clean). */
    val margin: Float,
)

class IdentifyResult(
    /** Devices whose light was seen, brightest first. */
    val visible: List<IdentifiedDevice>,
    /** Devices that were not seen (out of view, off, not following the stream). */
    val notSeen: List<Int>,
    /** The all-on frame, for display; null if the capture failed before. */
    val reference: GrayImage?,
    /** Why nothing could be decoded (motion, the camera stopped), else null. */
    val failure: String?,
    val frames: Int,
    val timings: String,
) {
    val success: Boolean get() = failure == null
}

/**
 * Finds out which of several devices are in the camera's view, and where: every device blinks a
 * code of its own at the same time (all of its LEDs at once): all-on, all-off, then
 * ceil(log2(n + 1)) Gray-code bit frames, captured with [CalibrationRunner] (registration, motion
 * checks, waiting for the slowest device). Every lit pixel decodes to a device; a device whose
 * pixels add up to enough light is visible, at the centroid of its light.
 *
 * With 1–3 devices that is 4–5 frames, with up to 7 six: about 2–3 s, independent of the LED
 * counts.
 */
class DeviceIdentifier(
    private val devices: List<LedOutput>,
    private val source: FrameSource,
    private val clock: () -> Long = System::nanoTime,
    private val link: StripLink? = null,
    config: CalibrationConfig = CalibrationConfig(),
) {
    init {
        require(devices.isNotEmpty())
    }

    private val config = config.copy(
        refineEvery = 0,
        colorPatterns = false,
        minFoundFraction = 0f,
        // nothing in view looks like a device that stopped following: don't wait long for it
        stripRecoverMillis = 3_000,
        maxStripRecoveries = 1,
        // a "strip" per device: no prior across devices
        stripBreaks = (1..devices.size).toList(),
        waitForSlowestDevice = devices.size > 1,
    )

    val output = DeviceGroupOutput(devices)
    private val runner = CalibrationRunner(output, source, this.config, clock, link = link)

    /** The patterns (for showing all-on before the capture). */
    val patterns: CalibrationPatterns get() = runner.patterns

    val totalFrames: Int get() = runner.totalFrames

    suspend fun identify(onProgress: (CaptureProgress) -> Unit = {}): IdentifyResult {
        val outcome = try {
            runner.capture(onProgress)
        } catch (e: NoCameraFramesException) {
            return IdentifyResult(emptyList(), devices.indices.toList(), null, "The camera stopped delivering frames.", 0, runner.timings.summary())
        }
        val completed = when (outcome) {
            is CaptureOutcome.Aborted -> {
                val message = if (outcome.reason == CaptureAbort.STRIP_NOT_RESPONDING) NOTHING_SEEN else outcome.message
                return IdentifyResult(emptyList(), devices.indices.toList(), null, message, outcome.frame, runner.timings.summary())
            }
            is CaptureOutcome.Completed -> outcome
        }
        val decoded = CalibrationDecoder(output.ledCount, config).decodeRegions(completed.captures, completed.shifts)
        decoded.failure?.let {
            return IdentifyResult(emptyList(), devices.indices.toList(), decoded.reference, it.message, completed.captures.size, runner.timings.summary())
        }
        val visible = classify(decoded)
        return IdentifyResult(
            visible, devices.indices.filter { d -> visible.none { it.device == d } },
            decoded.reference, null, completed.captures.size, runner.timings.summary(),
        )
    }

    private fun classify(decoded: IndexRegions): List<IdentifiedDevice> {
        val w = decoded.reference.width.toFloat()
        val h = decoded.reference.height.toFloat()
        val regions = decoded.regions.drop(1).filterNotNull()
        val strongest = regions.maxOfOrNull { it.weight } ?: return emptyList()
        return regions
            // stray pixels with a wrong code (noise, an edge that moved) are few and dim
            .filter { it.pixels >= MIN_PIXELS && it.weight >= MIN_WEIGHT_FRACTION * strongest && it.margin >= MIN_MARGIN }
            .sortedByDescending { it.weight }
            .map { r ->
                IdentifiedDevice(
                    r.index - 1, (r.x + 0.5f) / w, (r.y + 0.5f) / h,
                    r.minX / w, r.minY / h, (r.maxX + 1) / w, (r.maxY + 1) / h, r.pixels, r.margin,
                )
            }
    }

    companion object {
        const val MIN_PIXELS = 6
        const val MIN_WEIGHT_FRACTION = 0.02f
        const val MIN_MARGIN = 0.45f
        const val NOTHING_SEEN = "None of the devices lit up in the picture. Point the camera at them and check that they are on and reachable."
    }
}
