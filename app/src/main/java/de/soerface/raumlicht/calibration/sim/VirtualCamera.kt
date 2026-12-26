package de.soerface.raumlicht.calibration.sim

import de.soerface.raumlicht.calibration.ColorImage
import de.soerface.raumlicht.calibration.GrayImage
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.sim.VirtualLayout
import java.util.Random
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** How the virtual camera sees the simulated strip. */
data class VirtualCameraConfig(
    val width: Int = 480,
    val height: Int = 640,
    /** Fraction of the frame the strip's bounding box fills. */
    val fill: Float = 0.8f,
    /** In-plane rotation of the strip in the image. */
    val rotationDegrees: Float = 7f,
    /** Perspective tilt (0 = camera straight in front of the wall); ~0.2 is a clear tilt. */
    val tiltX: Float = 0.12f,
    val tiltY: Float = -0.08f,
    /** Peak luma of an LED at full white (it saturates at 255). */
    val ledBrightness: Float = 420f,
    /** Gaussian sigma of an LED's core glow, in pixels. */
    val ledSigma: Float = 1.4f,
    /** Wider, faint halo around each LED (bloom). */
    val haloSigma: Float = 4.5f,
    val haloGain: Float = 0.12f,
    /** Background: base level, texture amplitude, a bright window and a lamp. */
    val ambient: Float = 25f,
    val texture: Float = 14f,
    val brightSpots: Boolean = true,
    /** Sensor noise sigma (luma units). */
    val noise: Float = 2.5f,
    /** LEDs that flicker: each frame they shine at a random 25..100 % of their brightness. */
    val flicker: Set<Int> = emptySet(),
    /** LED indices hidden from the camera (e.g. behind furniture). */
    val occluded: Set<Int> = emptySet(),
    /** Partly hidden LEDs (behind a cable, a leaf, at a grazing angle): index to the fraction of their light that reaches the camera. */
    val dimmed: Map<Int, Float> = emptyMap(),
    /** Std deviation of the random per-frame camera shift (hand shake), in pixels. */
    val jitterPx: Float = 0f,
    val seed: Long = 1,
    /** Cheaper sensor noise (table lookup) for the demo mode; the tests keep the exact random sequence. */
    val fastNoise: Boolean = false,
    /** Render in colour (for the colour patterns); null = luma only. */
    val color: ColorCameraConfig? = null,
)

/**
 * How the virtual camera sees colour. [response]: the camera's R, G, B (rows) for the LED's red,
 * green and blue (columns), row-major: the filters overlap and green is the most sensitive.
 * The LED response is scaled so that white keeps the luma of [VirtualCameraConfig.ledBrightness].
 */
data class ColorCameraConfig(
    val response: List<Float> = listOf(
        0.90f, 0.20f, 0.04f,
        0.15f, 1.30f, 0.25f,
        0.03f, 0.22f, 0.85f,
    ),
    /** White balance (per camera channel gain), e.g. locked at a wrong tint. */
    val whiteBalance: List<Float> = listOf(1f, 1f, 1f),
    /** Std deviation of each LED's per-channel brightness (LEDs differ in colour). */
    val ledVariation: Float = 0.08f,
    /** Halo size per camera channel (chromatic bloom: red and blue spread more than green). */
    val haloScale: List<Float> = listOf(1.3f, 1f, 1.2f),
    /** Colour of the room light per channel (warm light: more red, less blue). */
    val ambientTint: List<Float> = listOf(1f, 1f, 1f),
    /** Coloured background: amplitude of the per-channel variation (0 = gray walls). */
    val backgroundHue: Float = 0f,
    val seed: Long = 7,
) {
    companion object {
        /** Warm room light (incandescent): red up, blue down, white balance locked for daylight. */
        val WARM = ColorCameraConfig(ambientTint = listOf(1.35f, 1f, 0.55f))
        /** Strongly coloured surroundings. */
        val COLOURED = ColorCameraConfig(backgroundHue = 0.6f)
        /** A strongly red room light (an LED lamp set to red): the red channel is bright and clips. */
        val RED_LIGHT = ColorCameraConfig(ambientTint = listOf(2.6f, 0.6f, 0.3f))
        /** A strongly blue room light. */
        val BLUE_LIGHT = ColorCameraConfig(ambientTint = listOf(0.3f, 0.7f, 2.8f))
    }
}

/**
 * Renders what a camera pointed at the simulated strip would see: the [layout] projected into the
 * image with rotation and perspective, a textured background with a bright window and a lamp,
 * gaussian LED glow with a halo, clipping at 255, sensor noise and optional per-frame jitter.
 * Pure Kotlin, used by the unit tests and by the demo mode.
 */
class VirtualCamera(
    val layout: VirtualLayout,
    val config: VirtualCameraConfig = VirtualCameraConfig(),
    /** Image positions per LED computed elsewhere (VirtualCamera3D); null = project [layout]. */
    imagePositions: List<Pair<Float, Float>>? = null,
    /** Brightness factor per LED (e.g. its emission angle); null = 1 for all. */
    private val ledGains: List<Float>? = null,
) {
    private val random = Random(config.seed)
    private val noiseSeeds = Random(config.seed * 31 + 17)

    /** Ground truth: image position of every LED in an unshifted frame. */
    val positions: List<Pair<Float, Float>> = imagePositions ?: project()

    /** The static background, rendered once (it is the expensive part); shifted frames sample it. */
    private val backgroundImage: FloatArray by lazy {
        FloatArray(config.width * config.height) { k -> background((k % config.width).toFloat(), (k / config.width).toFloat()) }
    }

    /** Standard normal samples for the sensor noise (a table lookup is much cheaper per pixel). */
    private val gaussians: FloatArray by lazy {
        val r = Random(config.seed xor 0x5DEECE66DL)
        FloatArray(NOISE_TABLE) { r.nextGaussian().toFloat() }
    }

    class Rendered(val image: GrayImage, val dx: Float, val dy: Float, val color: ColorImage? = null)

    /**
     * Renders [leds]. The camera is shifted by ([dx], [dy]) pixels, i.e. the scene appears moved
     * by that amount, and rolled by [roll] radians around the image center; null picks a random
     * jitter per [VirtualCameraConfig.jitterPx].
     */
    fun render(leds: LedFrame, dx: Float? = null, dy: Float? = null, roll: Float = 0f, scale: Float = 1f): Rendered {
        val c = config
        val jx = dx ?: if (c.jitterPx > 0f) (random.nextGaussian() * c.jitterPx).toFloat() else 0f
        val jy = dy ?: if (c.jitterPx > 0f) (random.nextGaussian() * c.jitterPx).toFloat() else 0f
        if (c.color != null) {
            val (luma, color) = renderColorMix(listOf(Triple(leds, CameraPose(jx, jy, roll, scale), 1f)))
            return Rendered(luma, jx, jy, color)
        }
        val img = GrayImage(c.width, c.height)
        draw(leds, CameraPose(jx, jy, roll, scale), img.data, 1f, flickerGains())
        finish(img.data)
        return Rendered(img, jx, jy)
    }

    /**
     * [renderMix] in colour ([VirtualCameraConfig.color] must be set): the three channels, each
     * with its own noise and clipping, and their luma (what the camera's Y plane shows).
     */
    fun renderColorMix(parts: List<Triple<LedFrame, CameraPose, Float>>): Pair<GrayImage, ColorImage> {
        val cc = requireNotNull(config.color)
        val planes = Array(3) { GrayImage(config.width, config.height) }
        val gains = flickerGains()
        for (ch in 0 until 3) {
            for ((leds, pose, weight) in parts) draw(leds, pose, planes[ch].data, weight, gains, ch, cc)
            finish(planes[ch].data)
        }
        val color = ColorImage(planes[0], planes[1], planes[2])
        val luma = color.luma()
        for (k in luma.data.indices) luma.data[k] = luma.data[k].roundToInt().toFloat()
        return luma to color
    }

    /**
     * Renders [leds] while the camera moves through [poses] during the exposure (motion blur):
     * the average of the scene at every pose, with sensor noise added once.
     */
    fun renderMoving(leds: LedFrame, poses: List<CameraPose>): GrayImage {
        require(poses.isNotEmpty())
        return renderMix(poses.map { Triple(leds, it, 1f / poses.size) })
    }

    /**
     * Renders an exposure made of [parts] (what the LEDs showed, where the camera pointed, the
     * fraction of the exposure): motion blur, or LEDs that switched while the frame was exposed.
     * Sensor noise is added once.
     */
    fun renderMix(parts: List<Triple<LedFrame, CameraPose, Float>>): GrayImage {
        require(parts.isNotEmpty())
        if (config.color != null) return renderColorMix(parts).first
        val img = GrayImage(config.width, config.height)
        val gains = flickerGains()
        for ((leds, pose, weight) in parts) draw(leds, pose, img.data, weight, gains)
        finish(img.data)
        return img
    }

    /** This frame's brightness of each flickering LED (one draw per frame). */
    private fun flickerGains(): Map<Int, Float>? =
        if (config.flicker.isEmpty()) null else config.flicker.associateWith { 0.25f + 0.75f * random.nextFloat() }

    /** Per channel: the background (room light tint, coloured surfaces), rendered once. */
    private val colorBackgrounds: Array<FloatArray> by lazy {
        val cc = requireNotNull(config.color)
        val bg = backgroundImage
        Array(3) { ch ->
            val tint = cc.ambientTint[ch] * cc.whiteBalance[ch]
            FloatArray(bg.size) { k ->
                val x = (k % config.width).toFloat()
                val y = (k / config.width).toFloat()
                val hue = if (cc.backgroundHue > 0f) 1f + cc.backgroundHue * (2f * valueNoise(x / 61f + 13f * ch, y / 61f - 7f * ch) - 1f) else 1f
                bg[k] * tint * hue
            }
        }
    }

    /** The camera's response per channel (row) to the LED channels, scaled so that white keeps its luma. */
    private val colorResponse: FloatArray by lazy {
        val cc = requireNotNull(config.color)
        val m = FloatArray(9) { cc.response[it] * cc.whiteBalance[it / 3] }
        val white = FloatArray(3) { m[3 * it] + m[3 * it + 1] + m[3 * it + 2] }
        val luma = 0.299f * white[0] + 0.587f * white[1] + 0.114f * white[2]
        FloatArray(9) { m[it] / luma }
    }

    /** Each LED's brightness per channel (LEDs are not all the same colour). */
    private val ledColorGains: Array<FloatArray> by lazy {
        val cc = requireNotNull(config.color)
        val r = Random(cc.seed)
        Array(positions.size) { FloatArray(3) { (1f + cc.ledVariation * r.nextGaussian().toFloat()).coerceAtLeast(0.3f) } }
    }

    private fun draw(
        leds: LedFrame, pose: CameraPose, d: FloatArray, weight: Float, flicker: Map<Int, Float>? = null,
        /** Colour channel to render (0 red, 1 green, 2 blue), -1 = luma. */
        channel: Int = -1,
        cc: ColorCameraConfig? = null,
    ) {
        val c = config
        val w = c.width
        val h = c.height
        val cx0 = w / 2f
        val cy0 = h / 2f
        val cr = cos(pose.roll)
        val sr = sin(pose.roll)
        val sc = pose.scale
        val bg = if (channel >= 0) colorBackgrounds[channel] else backgroundImage
        for (y in 0 until h) for (x in 0 until w) {
            // image (x, y) back to scene coordinates: undo the shift, the scale, then the roll
            val ux = (x - pose.dx - cx0) / sc
            val uy = (y - pose.dy - cy0) / sc
            d[y * w + x] += weight * sample(bg, cr * ux + sr * uy + cx0, -sr * ux + cr * uy + cy0)
        }

        // nearer or farther: the spots grow or shrink with the scene
        val haloSigma = sc * if (channel >= 0 && cc != null) c.haloSigma * cc.haloScale[channel] else c.haloSigma
        val ledSigma = sc * c.ledSigma
        val core2 = 2f * ledSigma * ledSigma
        val halo2 = 2f * haloSigma * haloSigma
        val r = ceil(3f * max(haloSigma, ledSigma)).toInt()
        val resp = if (channel >= 0) colorResponse else null
        for (i in 0 until min(leds.size, positions.size)) {
            if (i in c.occluded) continue
            val rgb = leds[i]
            val luma = if (resp != null) {
                val g = ledColorGains[i]
                val o = 3 * channel
                (resp[o] * g[0] * (rgb shr 16 and 0xFF) + resp[o + 1] * g[1] * (rgb shr 8 and 0xFF) + resp[o + 2] * g[2] * (rgb and 0xFF)) / 255f
            } else {
                (0.299f * (rgb shr 16 and 0xFF) + 0.587f * (rgb shr 8 and 0xFF) + 0.114f * (rgb and 0xFF)) / 255f
            }
            if (luma <= 0f) continue
            val peak = weight * luma * c.ledBrightness * (ledGains?.getOrNull(i) ?: 1f) * (flicker?.get(i) ?: 1f) * (c.dimmed[i] ?: 1f)
            val (px0, py0) = positions[i]
            val px = sc * (cr * (px0 - cx0) - sr * (py0 - cy0)) + cx0 + pose.dx
            val py = sc * (sr * (px0 - cx0) + cr * (py0 - cy0)) + cy0 + pose.dy
            val cx = px.roundToInt()
            val cy = py.roundToInt()
            for (y in max(0, cy - r)..min(h - 1, cy + r)) for (x in max(0, cx - r)..min(w - 1, cx + r)) {
                val ddx = x - px
                val ddy = y - py
                val d2 = ddx * ddx + ddy * ddy
                d[y * w + x] += peak * (exp(-d2 / core2) + c.haloGain * exp(-d2 / halo2))
            }
        }
    }

    private fun finish(d: FloatArray) {
        val c = config
        val g = gaussians
        // fast: xorshift into a table, seeded once per frame, instead of the shared, synchronized
        // Random per pixel (slow, and contended when the preview renders at the same time)
        var s = if (c.fastNoise) noiseSeeds.nextLong() or 1L else 0L
        for (k in d.indices) {
            var v = d[k]
            if (c.noise > 0f) {
                if (c.fastNoise) {
                    s = s xor (s shl 13)
                    s = s xor (s ushr 7)
                    s = s xor (s shl 17)
                    v += g[(s ushr 40).toInt() and (NOISE_TABLE - 1)] * c.noise
                } else {
                    v += (random.nextGaussian() * c.noise).toFloat()
                }
            }
            d[k] = v.coerceIn(0f, 255f).roundToInt().toFloat()
        }
    }

    /** Bilinear sample of the cached background at scene (x, y), clamped at the edges. */
    private fun sample(bg: FloatArray, x: Float, y: Float): Float {
        val w = config.width
        val h = config.height
        val cx = x.coerceIn(0f, w - 1f)
        val cy = y.coerceIn(0f, h - 1f)
        val x0 = min(cx.toInt(), w - 2)
        val y0 = min(cy.toInt(), h - 2)
        val fx = cx - x0
        val fy = cy - y0
        val i = y0 * w + x0
        val a = bg[i] + (bg[i + 1] - bg[i]) * fx
        val b = bg[i + w] + (bg[i + w + 1] - bg[i + w]) * fx
        return a + (b - a) * fy
    }

    /** Static scene behind the strip, at scene coordinates (x, y). */
    private fun background(x: Float, y: Float): Float {
        val c = config
        val w = c.width.toFloat()
        val h = c.height.toFloat()
        var v = c.ambient
        if (c.texture > 0f) {
            v += c.texture * (0.45f * valueNoise(x / 23f, y / 23f) + 0.35f * valueNoise(x / 7f + 50f, y / 7f) - 0.4f +
                0.2f * sin(x * 0.045f + 0.3f) * sin(y * 0.031f))
        }
        if (c.brightSpots) {
            // a window: soft-edged bright rectangle in the upper right
            val wx = smooth((x - 0.66f * w) / 3f) * smooth((0.97f * w - x) / 3f)
            val wy = smooth((y - 0.04f * h) / 3f) * smooth((0.24f * h - y) / 3f)
            v += 150f * wx * wy
            // a lamp: big soft blob in the lower left
            val lx = x - 0.12f * w
            val ly = y - 0.88f * h
            val ls = 0.07f * w
            v += 110f * exp(-(lx * lx + ly * ly) / (2f * ls * ls))
        }
        return v
    }

    private companion object {
        const val NOISE_TABLE = 1 shl 16
    }

    private fun smooth(t: Float): Float = 1f / (1f + exp(-t))

    private fun hash(ix: Int, iy: Int): Float {
        var n = ix * 374761393 + iy * 668265263 + config.seed.toInt() * 1442695041
        n = (n xor (n ushr 13)) * 1274126177
        n = n xor (n ushr 16)
        return (n and 0xFFFFFF) / 16777216f
    }

    private fun valueNoise(x: Float, y: Float): Float {
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val fx = x - x0
        val fy = y - y0
        val sx = fx * fx * (3 - 2 * fx)
        val sy = fy * fy * (3 - 2 * fy)
        val a = hash(x0, y0) + (hash(x0 + 1, y0) - hash(x0, y0)) * sx
        val b = hash(x0, y0 + 1) + (hash(x0 + 1, y0 + 1) - hash(x0, y0 + 1)) * sx
        return a + (b - a) * sy
    }

    private fun project(): List<Pair<Float, Float>> {
        val pts = layout.positions
        if (pts.isEmpty()) return emptyList()
        val c = config
        val mx = (layout.minX + layout.maxX) / 2f
        val my = (layout.minY + layout.maxY) / 2f
        val ext = max(layout.width, layout.height).coerceAtLeast(1f)
        val a = c.rotationDegrees * PI.toFloat() / 180f
        val ca = cos(a)
        val sa = sin(a)
        // centered, rotated, in -0.5..0.5 units, then perspective
        val raw = pts.map { p ->
            val u = (p.x - mx) / ext
            val v = (p.y - my) / ext
            val ru = u * ca - v * sa
            val rv = u * sa + v * ca
            val den = 1f + c.tiltX * ru * 2f + c.tiltY * rv * 2f
            (ru / den) to (rv / den)
        }
        val minU = raw.minOf { it.first }
        val maxU = raw.maxOf { it.first }
        val minV = raw.minOf { it.second }
        val maxV = raw.maxOf { it.second }
        val s = min(c.fill * c.width / (maxU - minU).coerceAtLeast(1e-6f), c.fill * c.height / (maxV - minV).coerceAtLeast(1e-6f))
        val ou = (minU + maxU) / 2f
        val ov = (minV + maxV) / 2f
        return raw.map { (u, v) -> (c.width / 2f + (u - ou) * s) to (c.height / 2f + (v - ov) * s) }
    }
}
