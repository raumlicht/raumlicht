package de.soerface.raumlicht.ui.calibration3d

import androidx.compose.ui.res.pluralStringResource
import de.soerface.raumlicht.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.font.FontFamily
import de.soerface.raumlicht.mapping3d.LedIssue
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.mapping3d.LedMap3D
import de.soerface.raumlicht.mapping3d.LedStatus
import de.soerface.raumlicht.mapping3d.Vec3
import de.soerface.raumlicht.ui.theme.Amber
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

val OneViewBlue = Color(0xFF5B9BFF)
val GuessedGrey = Color(0xFF8A8F9C)

/**
 * The 3D map as an orbitable point cloud: drag to orbit, pinch to zoom; y is up. LEDs are
 * coloured by quality (located amber, one view blue, guessed a grey ring), with the strip as a
 * faint line, a floor ring under it and the camera positions of the views as small dots.
 */
@Composable
fun LedMap3DView(map: LedMap3D, modifier: Modifier = Modifier, showViews: Boolean = true) {
    var yaw by remember { mutableFloatStateOf(0.5f) }
    var pitch by remember { mutableFloatStateOf(0.3f) }
    var zoom by remember { mutableFloatStateOf(1f) }
    val geometry = remember(map) {
        val pts = map.leds.map { it.position }
        val min = Vec3(pts.minOf { it.x }, pts.minOf { it.y }, pts.minOf { it.z })
        val max = Vec3(pts.maxOf { it.x }, pts.maxOf { it.y }, pts.maxOf { it.z })
        val center = (min + max) * 0.5
        val radius = max(0.05, pts.maxOf { (it - center).norm })
        val floorRadius = max(0.05, pts.maxOf { sqrt((it.x - center.x) * (it.x - center.x) + (it.z - center.z) * (it.z - center.z)) })
        Triple(center, radius, min.y to floorRadius)
    }
    val (center, radius, floor) = geometry
    Canvas(
        modifier.pointerInput(Unit) {
            detectTransformGestures { _, pan, gestureZoom, _ ->
                yaw -= pan.x * 0.008f  // same direction as the map's 3D view (OrbitCamera.orbitedBy)
                pitch = (pitch + pan.y * 0.008f).coerceIn(-1.45f, 1.45f)
                zoom = (zoom * gestureZoom).coerceIn(0.4f, 8f)
            }
        },
    ) {
        val cy = cos(yaw.toDouble())
        val sy = sin(yaw.toDouble())
        val cp = cos(pitch.toDouble())
        val sp = sin(pitch.toDouble())
        val dist = radius * 3.5
        val focal = 0.42 * min(size.width, size.height) * zoom * dist / radius
        val w2 = size.width / 2
        val h2 = size.height / 2

        /** Screen x, y and depth (towards the viewer) of a world point; null if behind the eye. */
        fun project(p: Vec3): Triple<Float, Float, Double>? {
            val x = p.x - center.x
            val y = p.y - center.y
            val z = p.z - center.z
            val x1 = cy * x - sy * z
            val z1 = sy * x + cy * z
            val y2 = cp * y - sp * z1
            val z2 = sp * y + cp * z1
            val d = dist - z2
            if (d <= dist * 0.05) return null
            val s = focal / d
            return Triple((w2 + x1 * s).toFloat(), (h2 - y2 * s).toFloat(), z2)
        }

        // floor ring under the strip (shows where "down" is)
        val (floorY, floorR) = floor
        val ring = Path()
        var first = true
        for (k in 0..64) {
            val a = k * 2 * Math.PI / 64
            val p = project(Vec3(center.x + floorR * cos(a), floorY, center.z + floorR * sin(a))) ?: continue
            if (first) ring.moveTo(p.first, p.second) else ring.lineTo(p.first, p.second)
            first = false
        }
        drawPath(ring, Color.White.copy(alpha = 0.12f), style = Stroke(width = 1.dp.toPx()))

        val projected = map.leds.map { project(it.position) }
        // the strip as a faint line
        val line = Path()
        var open = false
        for (p in projected) {
            if (p == null) { open = false; continue }
            if (!open) line.moveTo(p.first, p.second) else line.lineTo(p.first, p.second)
            open = true
        }
        drawPath(line, Color.White.copy(alpha = 0.16f), style = Stroke(width = 1.dp.toPx()))

        if (showViews) {
            for (v in map.views) {
                val p = project(v.position) ?: continue
                drawCircle(Color.White.copy(alpha = 0.55f), radius = 3.dp.toPx(), center = Offset(p.first, p.second))
            }
        }

        // LEDs back to front, bigger when nearer
        val base = 3.2.dp.toPx()
        val order = projected.indices.filter { projected[it] != null }.sortedBy { projected[it]!!.third }
        for (i in order) {
            val (x, y, z) = projected[i]!!
            val led = map.leds[i]
            val r = (base * (dist / (dist - z)).toFloat()).coerceIn(base * 0.5f, base * 2f)
            val fade = (0.55 + 0.45 * ((z / radius + 1) / 2).coerceIn(0.0, 1.0)).toFloat()
            val c = Offset(x, y)
            when {
                led.status == LedStatus.UNSEEN || led.estimated ->
                    drawCircle(GuessedGrey.copy(alpha = fade), radius = r, center = c, style = Stroke(width = 1.3.dp.toPx()))
                led.status == LedStatus.ONE_VIEW -> {
                    drawCircle(Color.Black.copy(alpha = 0.4f), radius = r * 1.25f, center = c)
                    drawCircle(OneViewBlue.copy(alpha = fade), radius = r, center = c)
                }
                else -> {
                    drawCircle(Color.Black.copy(alpha = 0.4f), radius = r * 1.25f, center = c)
                    drawCircle(Amber.copy(alpha = fade), radius = r, center = c)
                }
            }
        }
    }
}

/** Located / one view / guessed legend. */
@Composable
fun Map3DLegend() {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        LegendDot(Amber, stringResource(R.string.map3d_located))
        LegendDot(OneViewBlue, stringResource(R.string.map3d_one_view))
        LegendDot(GuessedGrey, stringResource(R.string.map3d_guessed), ring = true)
    }
}

@Composable
private fun LegendDot(color: Color, label: String, ring: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (ring) {
            Canvas(Modifier.size(10.dp)) { drawCircle(color, style = Stroke(width = 1.5.dp.toPx())) }
        } else {
            Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Numbers of a 3D map: statuses, accuracy, strip length check and the flat-setup notice. */
@Composable
fun Map3DStats(map: LedMap3D) {
    val guessed = map.leds.count { it.status == LedStatus.UNSEEN || it.estimated }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(R.string.map3d_counts, map.locatedCount, map.oneViewCount, guessed),
            style = MaterialTheme.typography.titleMedium,
        )
        val sub = MaterialTheme.colorScheme.onSurfaceVariant
        val views = pluralStringResource(R.plurals.map3d_views, map.views.size, map.views.size)
        val reproj = if (!map.meanReprojectionErrorPx.isNaN()) " · " + stringResource(R.string.map3d_reprojection, "%.2f".format(map.meanReprojectionErrorPx)) else ""
        val cmText = map.meanErrorCm.takeIf { !it.isNaN() }?.let { " · " + stringResource(R.string.map3d_about_cm, "%.1f".format(it)) } ?: ""
        val accuracy = views + reproj + cmText
        Text(accuracy, style = MaterialTheme.typography.bodyMedium, color = sub)
        val ratio = map.stripLengthRatio
        if (!ratio.isNaN()) {
            val ok = abs(ratio - 1) <= 0.03
            Text(
                stringResource(R.string.map3d_length_check, "%.1f".format(ratio * 100), (1 / map.spacingM).toInt()) + " – " +
                    if (ok) stringResource(R.string.map3d_length_ok) else stringResource(R.string.map3d_length_off, 3),
                style = MaterialTheme.typography.bodyMedium,
                color = if (ok) sub else MaterialTheme.colorScheme.error,
            )
        }
        val summary = issueSummaryText(map.leds.map { it.issue })
        if (summary.isNotEmpty()) {
            Text(summary.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = Amber)
        }
        LedDiagnostics(map)
        if (map.isFlat && map.locatedCount >= 6) {
            Text(
                stringResource(R.string.map3d_flat),
                style = MaterialTheme.typography.bodyMedium,
                color = Amber,
            )
        }
    }
}

/** [issueSummary] in the app's language: "3 LEDs need a second view", one line per kind of issue. */
@Composable
fun issueSummaryText(issues: List<LedIssue>): List<String> {
    val n = issues.groupingBy { it }.eachCount()
    return listOfNotNull(
        n[LedIssue.NEEDS_SECOND_VIEW]?.let { pluralStringResource(R.plurals.issue_second_view, it, it) },
        n[LedIssue.NEEDS_WIDER_ANGLE]?.let { pluralStringResource(R.plurals.issue_wider_angle, it, it) },
        n[LedIssue.IMPRECISE]?.let { pluralStringResource(R.plurals.issue_imprecise, it, it) },
        n[LedIssue.INCONSISTENT]?.let { pluralStringResource(R.plurals.issue_inconsistent, it, it) },
        n[LedIssue.ONLY_IN_UNLINKED_VIEW]?.let { pluralStringResource(R.plurals.issue_unlinked, it, it) },
        n[LedIssue.NOT_SEEN]?.let { pluralStringResource(R.plurals.issue_not_seen, it, it) },
    )
}

/** Why an LED is not located, in a few words (the per-LED diagnostics table, kept in English). */
fun issueText(issue: LedIssue): String = when (issue) {
    LedIssue.NONE -> "located"
    LedIssue.NOT_SEEN -> "not seen"
    LedIssue.ONLY_IN_UNLINKED_VIEW -> "only in unconnected views"
    LedIssue.NEEDS_SECOND_VIEW -> "needs a second view"
    LedIssue.NEEDS_WIDER_ANGLE -> "needs a wider angle"
    LedIssue.INCONSISTENT -> "views disagree"
    LedIssue.IMPRECISE -> "blurry or far away"
}

/** One line per LED: views, widest angle between them, reprojection error, uncertainty, issue. */
fun ledDiagnostics(map: LedMap3D): String = buildString {
    appendLine("LED  views  angle   px     ±cm   ")
    for (l in map.leds) {
        append("%3d  %5d  %4.0f°  %5s  %5s  %s".format(
            l.index,
            l.views,
            l.rayAngleDegrees,
            if (l.reprojectionErrorPx.isNaN()) "–" else "%.1f".format(l.reprojectionErrorPx),
            if (l.errorCm.isNaN() || l.errorCm.isInfinite() || l.status == LedStatus.UNSEEN) "–" else "%.1f".format(l.errorCm),
            if (l.status == LedStatus.LOCATED) "" else issueText(l.issue),
        ))
        appendLine()
    }
}

/** A collapsed per-LED table (for finding out why LEDs stay amber). */
@Composable
private fun LedDiagnostics(map: LedMap3D) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(
            stringResource(if (open) R.string.map3d_hide_details else R.string.map3d_details),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clickable { open = !open }.padding(vertical = 2.dp),
        )
        if (open) {
            val text = remember(map) { ledDiagnostics(map) }
            SelectionContainer {
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()),
                )
            }
        }
    }
}

/** The viewer on a dark rounded background with the legend under it. */
@Composable
fun Map3DPanel(map: LedMap3D, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier
                .weight(1f)
                .clip(MaterialTheme.shapes.large)
                .background(Color(0xFF101114)),
        ) {
            LedMap3DView(map, Modifier.fillMaxSize())
            Text(
                stringResource(R.string.map3d_orbit_hint),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.5f),
                modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp),
            )
        }
        Map3DLegend()
    }
}
