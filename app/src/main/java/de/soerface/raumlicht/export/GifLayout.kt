package de.soerface.raumlicht.export

/**
 * Which LED each pixel of the GIF is ([led], row by row; -1: none), so that WLED's "Image" effect
 * puts every LED's colour exactly where the app's live stream puts it (WLED 16, `image_loader.cpp`):
 *
 * - 2D matrix: the GIF has the matrix' size, pixel (x, y) is LED `y * w + x`. The live stream uses the same
 *   logical index as long as WLED applies its LED map to realtime data (its default, "Respect LED maps").
 * - strip: the pixels run row by row along the strip. If there are as many as LEDs (or one more, which WLED drops)
 *   they are copied one to one. Else WLED scales: pixel `i` of `T` goes to LED `i * n / T` (rounded down), and
 *   the first pixel of an LED wins; with `T >= n` every LED gets a pixel, and all of an LED's pixels are the same here.
 */
class GifLayout(val width: Int, val height: Int, val led: IntArray) {
    companion object {
        /**
         * Widest row for a strip. The decoder refills its 1.5 KB buffer only every 4 rows, so
         * rows must be short enough for 4 of them to fit even if they hardly compress.
         */
        const val MAX_STRIP_WIDTH = 160

        /** Widest matrix (see [MAX_STRIP_WIDTH]: 4 rows at 12 bits per pixel stay below the refill mark). */
        const val MAX_MATRIX_WIDTH = 200

        /** WLED sets its decoder up for 320 x 320 pixels. */
        const val MAX_HEIGHT = 320

        fun strip(n: Int): GifLayout {
            require(n > 0)
            if (n <= MAX_STRIP_WIDTH) return GifLayout(n, 1, IntArray(n) { it })
            for (total in n..n + 1) {
                val w = (MAX_STRIP_WIDTH downTo 8).firstOrNull { total % it == 0 && total / it <= MAX_HEIGHT } ?: continue
                return GifLayout(w, total / w, IntArray(total) { if (it < n) it else -1 })
            }
            val w = (MAX_STRIP_WIDTH downTo 64).minByOrNull { (n + it - 1) / it * it }!!
            val h = (n + w - 1) / w
            val total = w * h
            return GifLayout(w, h, IntArray(total) { (it.toLong() * n / total).toInt() })
        }

        fun matrix(w: Int, h: Int, ledCount: Int): GifLayout =
            GifLayout(w, h, IntArray(w * h) { if (it < ledCount) it else -1 })
    }
}
