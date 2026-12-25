package de.soerface.raumlicht.ui.map

import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import de.soerface.raumlicht.map.StrokeStart

/**
 * Waits after [down] until the touch is known to be a one-finger stroke, a tap or a pinch
 * ([StrokeStart]). Returns the decision and the pointer event that decided it, for the caller's
 * gesture loop to handle next (null if the delay ran out with the finger still). One-finger moves
 * within the slop before that are consumed.
 */
suspend fun AwaitPointerEventScope.awaitStrokeStart(down: PointerInputChange, slop: Float): Pair<StrokeStart.Decision, PointerEvent?> {
    var elapsed = 0L
    while (true) {
        val remaining = StrokeStart.DELAY_MILLIS - elapsed
        if (remaining <= 0) return StrokeStart.Decision.PAINT to null
        val event = withTimeoutOrNull(remaining) { awaitPointerEvent() } ?: return StrokeStart.Decision.PAINT to null
        val pressed = event.changes.count { it.pressed }
        val first = event.changes.firstOrNull { it.id == down.id } ?: event.changes.first()
        elapsed = first.uptimeMillis - down.uptimeMillis
        val decision = StrokeStart.decide(pressed, (first.position - down.position).getDistance(), slop, elapsed)
        if (decision != StrokeStart.Decision.WAIT) return decision to event
        event.changes.forEach { if (it.pressed) it.consume() }
    }
}
