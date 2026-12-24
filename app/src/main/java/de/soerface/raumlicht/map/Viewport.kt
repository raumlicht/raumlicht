package de.soerface.raumlicht.map

import kotlin.math.min

/**
 * Maps between map coordinates and screen pixels: [content] is fitted into a view of
 * [viewWidth] x [viewHeight] with its aspect ratio kept (letterboxed, centered), then zoomed by
 * [zoom] around the view center and moved by ([panX], [panY]) screen pixels.
 */
data class Viewport(
    val content: MapRect,
    val viewWidth: Float,
    val viewHeight: Float,
    val zoom: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f,
) {
    /** Screen pixels per map unit at zoom 1. */
    val fitScale: Float = if (content.width <= 0f || content.height <= 0f) 1f
    else min(viewWidth / content.width, viewHeight / content.height)

    /** Screen pixels per map unit. */
    val scale: Float get() = fitScale * zoom

    fun toScreenX(x: Float): Float = viewWidth / 2f + (x - content.centerX) * scale + panX
    fun toScreenY(y: Float): Float = viewHeight / 2f + (y - content.centerY) * scale + panY
    fun toMapX(sx: Float): Float = content.centerX + (sx - viewWidth / 2f - panX) / scale
    fun toMapY(sy: Float): Float = content.centerY + (sy - viewHeight / 2f - panY) / scale

    /** Screen distance in map units. */
    fun toMapDistance(screenPx: Float): Float = screenPx / scale

    /** Zoomed by [factor] keeping the map point under ([focusX], [focusY]) in place; zoom kept in [minZoom]..[maxZoom]. */
    fun zoomedBy(factor: Float, focusX: Float, focusY: Float, minZoom: Float = 1f, maxZoom: Float = 8f): Viewport {
        val newZoom = (zoom * factor).coerceIn(minZoom, maxZoom)
        val k = newZoom / zoom
        val cx = viewWidth / 2f
        val cy = viewHeight / 2f
        return copy(
            zoom = newZoom,
            panX = focusX - cx - (focusX - cx - panX) * k,
            panY = focusY - cy - (focusY - cy - panY) * k,
        ).clamped()
    }

    fun pannedBy(dx: Float, dy: Float): Viewport = copy(panX = panX + dx, panY = panY + dy).clamped()

    /** Keeps the content's center within the view. */
    private fun clamped(): Viewport {
        val mx = content.width * scale / 2f
        val my = content.height * scale / 2f
        return copy(panX = panX.coerceIn(-mx, mx), panY = panY.coerceIn(-my, my))
    }

    fun withView(width: Float, height: Float): Viewport =
        if (width == viewWidth && height == viewHeight) this else copy(viewWidth = width, viewHeight = height, zoom = 1f, panX = 0f, panY = 0f)

    val isFitted: Boolean get() = zoom == 1f && panX == 0f && panY == 0f
}
