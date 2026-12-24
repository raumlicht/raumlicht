package de.soerface.raumlicht.map

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

/**
 * Stroke width of the Brush and Light tools: a radius as a multiple of the median LED spacing
 * ([MIN]..[MAX]), so it means the same on any strip and at any zoom. The slider works on a
 * logarithmic scale (small sizes get as much room as large ones).
 */
object StrokeSize {
    const val MIN = 0.5f
    const val MAX = 6f
    const val DEFAULT_BRUSH = 1.5f
    const val DEFAULT_LIGHT = 2.2f

    /** Smallest radius on screen at the default size (dp), so a fingertip always hits something. */
    const val MIN_BRUSH_DP = 12f
    const val MIN_LIGHT_DP = 32f

    fun clamp(size: Float): Float = if (size.isNaN()) DEFAULT_BRUSH else size.coerceIn(MIN, MAX)

    /** Slider position 0..1 to size. */
    fun fromSlider(position: Float): Float = MIN * (MAX / MIN).pow(position.coerceIn(0f, 1f))

    /** Size to slider position 0..1. */
    fun toSlider(size: Float): Float = (ln(clamp(size) / MIN) / ln(MAX / MIN)).coerceIn(0f, 1f)

    /** Radius in metres of the 3D brush / light for [size]: twice the LED spacing per size step (default brush 10 cm at 30 LEDs/m). */
    fun radiusM(size: Float, spacingM: Float): Float = clamp(size) * spacingM * 2f

    /**
     * Screen radius (px) of the 3D brush / light disc: the world radius [radiusM] at the scene
     * centre's scale ([pxPerMetre]), at least a fingertip ([minDefaultPx] at the default size,
     * scaled with the size like [radiusPx]).
     */
    fun discPx(radiusM: Float, pxPerMetre: Float, size: Float, defaultSize: Float, minDefaultPx: Float): Float =
        max(radiusM * pxPerMetre, minDefaultPx * clamp(size) / defaultSize)

    /**
     * Depth tolerance (metres) of the "visible" 3D brush: its radius, at least two LED spacings,
     * but at most [MAX_DEPTH_TOL_M] (the default brush), so a large brush does not reach the far
     * side of a small object (a helix 26 cm across) just because it is wide.
     */
    fun depthTolM(radiusM: Float, spacingM: Float): Float = max(minOf(radiusM, MAX_DEPTH_TOL_M), 2f * spacingM)

    const val MAX_DEPTH_TOL_M = 0.1f

    fun default(tool: PaintTool): Float = if (tool == PaintTool.LIGHT) DEFAULT_LIGHT else DEFAULT_BRUSH

    /**
     * Radius on screen in px for [size] × the LED spacing ([spacingPx], on screen). When zoomed
     * out the spacing is floored so that the default size is at least [minDefaultPx] (a fingertip);
     * the floor scales with the size, so changing it always has an effect.
     */
    fun radiusPx(size: Float, spacingPx: Float, defaultSize: Float, minDefaultPx: Float): Float {
        val s = clamp(size)
        return max(s * spacingPx, minDefaultPx * s / defaultSize)
    }
}
