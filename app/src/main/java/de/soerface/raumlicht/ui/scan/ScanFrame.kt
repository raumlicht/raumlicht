package de.soerface.raumlicht.ui.scan

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.R
import de.soerface.raumlicht.calibration.Stability
import de.soerface.raumlicht.ui.theme.Amber
import de.soerface.raumlicht.ui.theme.RlIcons

/** The steps of a scan, the same in 2D and 3D. */
enum class ScanStep { ALIGN, CAPTURE, CHECK }

internal val ScanGreen = Color(0xFF6FCF7F)
internal val ScanRed = Color(0xFFFF6B5E)

/**
 * The frame of a scan, the same for 2D and 3D: X, what is scanned, the three steps, the picture at
 * one size through all of them (issue #7), [content] scrolling below it and the step's main
 * buttons ([buttons]) fixed at the bottom.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanFrame(
    title: String,
    /** The room and what of it is scanned. */
    subtitle: String?,
    step: ScanStep,
    onClose: () -> Unit,
    preview: @Composable BoxScope.() -> Unit,
    buttons: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    Scaffold(
        topBar = { ScanTopBar(title, subtitle, onClose) },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(
                    // as high without buttons, so that the picture keeps its size
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp).heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    content = buttons,
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            StepIndicator(step)
            FixedPreviewLayout(preview, content)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanTopBar(title: String, subtitle: String?, onClose: () -> Unit) {
    TopAppBar(
        navigationIcon = { IconButton(onClick = onClose) { Icon(RlIcons.Close, contentDescription = stringResource(R.string.action_close)) } },
        title = {
            Column {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                subtitle?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        },
    )
}

/** The picture's share of the height between the steps and the buttons (the rest scrolls below it). */
private const val PREVIEW_HEIGHT_FRACTION = 0.55f

/** Width / height of the picture: the camera's, upright. */
private const val PREVIEW_ASPECT = 3f / 4f

@Composable
private fun ColumnScope.FixedPreviewLayout(preview: @Composable BoxScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        val height = minOf(maxHeight * PREVIEW_HEIGHT_FRACTION, maxWidth / PREVIEW_ASPECT)
        Column(Modifier.fillMaxSize()) {
            Box(
                Modifier.height(height).width(height * PREVIEW_ASPECT).align(Alignment.CenterHorizontally).clip(RoundedCornerShape(12.dp)).background(Color.Black),
                contentAlignment = Alignment.Center,
                content = preview,
            )
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun StepIndicator(step: ScanStep) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(R.string.calib_step_frame, R.string.calib_step_capture, R.string.calib_step_check).forEachIndexed { i, label ->
            val active = i == step.ordinal
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { selected = active }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(if (i <= step.ordinal) Amber else MaterialTheme.colorScheme.surfaceContainerHighest))
                Text(
                    "${i + 1} " + stringResource(label),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (active) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** What to scan: all options at once, one of them chosen. Only shown if there is a choice. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ScanChoice(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    if (options.size < 2) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((value, label) in options) {
            FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) })
        }
    }
}

/** What to do now; tapping it unfolds [info]. */
@Composable
fun ScanTask(text: String, info: String?) {
    var open by rememberSaveable(text) { mutableStateOf(false) }
    Column(
        if (info == null) Modifier else Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = stringResource(R.string.action_details)) { open = !open },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (info != null) Icon(RlIcons.Info, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open && info != null) Text(info, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A line that unfolds [content] ("Advanced", "Details"). */
@Composable
fun ScanFold(label: String, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable(label) { mutableStateOf(false) }
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Icon(
                if (open) RlIcons.ExpandLess else RlIcons.ExpandMore,
                contentDescription = stringResource(if (open) R.string.state_open else R.string.state_closed),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (open) content()
    }
}

/** The capture's diagnostics (timings, sensors), folded away. */
@Composable
fun ScanDetails(details: String) = ScanFold(stringResource(R.string.action_details)) {
    SelectionContainer {
        Text(details, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A small label on the picture. */
@Composable
fun ScanChip(text: String, active: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = if (active) Color(0xFF7FE0A4) else Color(0xFFC9CCD4),
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(if (active) Color(0xE016301F) else ChipBackground).padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

private val ChipBackground = Color(0xC022252D)

/** Steady / slight movement / moving, on the picture. [onLongPress]: demo mode, shakes the virtual camera. */
@Composable
fun StabilityChip(stability: Stability, onLongPress: (() -> Unit)? = null) {
    val (label, color) = when (stability) {
        Stability.STEADY -> R.string.stab_steady to ScanGreen
        Stability.SLIGHT -> R.string.stab_slight to Amber
        Stability.MOVING -> R.string.stab_moving to ScanRed
    }
    Row(
        Modifier.clip(RoundedCornerShape(10.dp)).background(ChipBackground)
            .then(if (onLongPress == null) Modifier else Modifier.pointerInput(onLongPress) { detectTapGestures(onLongPress = { onLongPress() }) })
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Canvas(Modifier.size(8.dp)) { drawCircle(color) }
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = color)
    }
}

/** While the patterns run, over the picture: how far the capture is, with the X that stops it. */
@Composable
fun CaptureOverlay(progress: Float, text: String, problem: Boolean, onCancel: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        val cancel = stringResource(R.string.walk_cancel_capture)
        Box(
            Modifier.size(72.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onCancel).clearAndSetSemantics { contentDescription = cancel },
            contentAlignment = Alignment.Center,
        ) {
            ProgressRing(progress, Modifier.fillMaxSize(), Color.White)
            Icon(RlIcons.Close, null, tint = Color.White)
        }
        Text(text, color = if (problem) ScanRed else Color.White, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 8.dp))
    }
}

@Composable
fun ProgressRing(progress: Float, modifier: Modifier, color: Color = Amber) {
    Canvas(modifier) {
        val stroke = 6.dp.toPx()
        drawCircle(Color.Black.copy(alpha = 0.35f), radius = size.minDimension / 2)
        drawCircle(color.copy(alpha = 0.25f), radius = size.minDimension / 2 - stroke, style = Stroke(stroke))
        drawArc(
            color, startAngle = -90f, sweepAngle = 360f * progress.coerceIn(0f, 1f), useCenter = false,
            topLeft = Offset(stroke, stroke), size = Size(size.width - 2 * stroke, size.height - 2 * stroke),
            style = Stroke(stroke, cap = StrokeCap.Round),
        )
    }
}

/** Amber corner brackets over the camera picture. */
@Composable
fun CornerGuides() {
    Canvas(Modifier.fillMaxSize()) {
        val inset = size.minDimension * 0.06f
        val len = size.minDimension * 0.12f
        val width = 3.dp.toPx()
        fun corner(x: Float, y: Float, dx: Float, dy: Float) {
            drawLine(Amber, Offset(x, y), Offset(x + dx * len, y), width)
            drawLine(Amber, Offset(x, y), Offset(x, y + dy * len), width)
        }
        corner(inset, inset, 1f, 1f)
        corner(size.width - inset, inset, -1f, 1f)
        corner(inset, size.height - inset, 1f, -1f)
        corner(size.width - inset, size.height - inset, -1f, -1f)
    }
}

/** Asked before what was captured and not saved is thrown away. */
@Composable
fun DiscardScanDialog(onDismiss: () -> Unit, onDiscard: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.scan_discard_title)) },
    text = { Text(stringResource(R.string.scan_discard_text)) },
    confirmButton = { TextButton(onClick = onDiscard) { Text(stringResource(R.string.scan_discard), color = MaterialTheme.colorScheme.error) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.scan_go_on)) } },
)
