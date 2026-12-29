package de.soerface.raumlicht.ui.calibration3d

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.soerface.raumlicht.R
import de.soerface.raumlicht.calibration.ExperimentalDetection
import de.soerface.raumlicht.calibration.sim.VirtualWalk
import de.soerface.raumlicht.calibration3d.AutoPhase
import de.soerface.raumlicht.calibration3d.GuidanceArrow
import de.soerface.raumlicht.calibration3d.GuidanceDirective
import de.soerface.raumlicht.calibration3d.GuidanceKind
import de.soerface.raumlicht.calibration3d.WalkHint
import de.soerface.raumlicht.calibration3d.WalkPhase
import de.soerface.raumlicht.calibration3d.WalkState
import de.soerface.raumlicht.mapping3d.LedMap3D
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.ui.calibration.CameraCapture
import de.soerface.raumlicht.ui.calibration.CameraPermissionGate
import de.soerface.raumlicht.ui.calibration.ExperimentalDetectionSettings
import de.soerface.raumlicht.ui.calibration.toBitmap
import de.soerface.raumlicht.ui.common.stripText
import de.soerface.raumlicht.ui.map.QualityBadge
import de.soerface.raumlicht.ui.map.quality
import de.soerface.raumlicht.ui.scan.CaptureOverlay
import de.soerface.raumlicht.ui.scan.CornerGuides
import de.soerface.raumlicht.ui.scan.DiscardScanDialog
import de.soerface.raumlicht.ui.scan.ProgressRing
import de.soerface.raumlicht.ui.scan.ScanChip
import de.soerface.raumlicht.ui.scan.ScanChoice
import de.soerface.raumlicht.ui.scan.ScanDetails
import de.soerface.raumlicht.ui.scan.ScanFold
import de.soerface.raumlicht.ui.scan.ScanFrame
import de.soerface.raumlicht.ui.scan.ScanStep
import de.soerface.raumlicht.ui.scan.ScanTask
import de.soerface.raumlicht.ui.scan.StabilityChip
import de.soerface.raumlicht.ui.theme.Amber
import de.soerface.raumlicht.ui.theme.RlIcons
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private val LocatedGreen = Color(0xFF3FB56E)
private val UnseenRed = Color(0xFFE5484D)
private val Panel = Color(0xFF1A1B1F)

/** The 3D scan: align, walk around and capture views, then check and save the 3D map. */
@Composable
fun Calibration3DRoute(deviceViewModel: DeviceViewModel, onDone: (saved: Boolean) -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(de.soerface.raumlicht.ui.common.LocalUsbStrips provides deviceViewModel.usesUsb()) {
        Calibration3DRouteContent(deviceViewModel, onDone)
    }
}

@Composable
private fun Calibration3DRouteContent(deviceViewModel: DeviceViewModel, onDone: (saved: Boolean) -> Unit) {
    val deviceState by deviceViewModel.state.collectAsStateWithLifecycle()
    val session = deviceState.session
    if (session == null) {
        LaunchedEffect(Unit) { onDone(false) }
        return
    }
    val vm: Calibration3DViewModel = viewModel()
    val output = remember { deviceViewModel.beginCalibration() }
    DisposableEffect(Unit) {
        onDispose {
            vm.stop()
            deviceViewModel.endCalibration()
        }
    }
    val sim = if (session.demo) deviceViewModel.simulatedScene else null
    LaunchedEffect(output) {
        val out = output ?: return@LaunchedEffect
        vm.setup(
            out, sim, savedViews = deviceViewModel::loadSaved3D, strips = session.addressing.segments.map { it.deviceId },
            deviceViewModel::linkMonitor, deviceViewModel::streamInfo, session.addressing.breaks.sorted(),
        )
    }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val walk by vm.walkState.collectAsStateWithLifecycle()
    // new views are only thrown away after asking: by leaving, or by starting over
    var discarding by remember { mutableStateOf<(() -> Unit)?>(null) }
    val guarded: (() -> Unit) -> Unit = { action -> if (ui.hasNewViews(walk)) discarding = action else action() }
    val close = { guarded { onDone(false) } }
    BackHandler { if (ui.step == ScanStep.CHECK) vm.addView() else close() }
    discarding?.let { action -> DiscardScanDialog(onDismiss = { discarding = null }, onDiscard = { discarding = null; action() }) }

    val labels = session.devices.associate { it.deviceId to it.label }
    val actions = Scan3DActions(
        onClose = close,
        onChoose = vm::choose,
        onBegin = vm::begin,
        onCapture = { vm.session?.captureNow() },
        onCancelCapture = { vm.session?.cancelCapture() },
        onAuto = vm::setAuto,
        onRemove = { id -> vm.session?.removeView(id) },
        onRetry = { vm.session?.retryLastView() },
        onFinish = vm::finish,
        onStartOver = { guarded(vm::startOver) },
        onDetection = vm::setDetection,
        onAddView = vm::addView,
        onSave = {
            vm.toSave()?.let { deviceViewModel.save3D(it) }
            onDone(true)
        },
    )
    val demoWalk = vm.walk
    if (sim != null) {
        val frame by vm.previewFrame.collectAsStateWithLifecycle()
        Scan3DScreen(
            walk = walk,
            ui = ui,
            room = session.label,
            labelOf = { labels[it] ?: it },
            actions = actions,
            camera = {
                val bitmap = remember(frame) { frame?.image?.toBitmap() }
                bitmap?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            },
            demoControl = demoWalk?.let { dw -> { DemoWalkControl(dw, ui.demoViewAngles) } },
        )
    } else {
        CameraPermissionGate(stringResource(R.string.scan_3d), onClose = close) {
            val context = LocalContext.current
            val resources = androidx.compose.ui.platform.LocalResources.current
            val lifecycleOwner = LocalLifecycleOwner.current
            val capture = remember { CameraCapture(context.applicationContext, 640, vm.frames) }
            val camera3D = remember { Camera3D(context.applicationContext, capture) }
            val previewView = remember {
                PreviewView(context).apply {
                    scaleType = PreviewView.ScaleType.FIT_CENTER
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                }
            }
            var cameraError by remember { mutableStateOf<String?>(null) }
            // unlike the 2D scan, the camera keeps running between captures: the user walks on
            val cameraOn = ui.step != ScanStep.CHECK
            LaunchedEffect(capture, cameraOn) {
                if (!cameraOn) {
                    capture.unbind()
                    return@LaunchedEffect
                }
                try {
                    capture.bind(lifecycleOwner, previewView.surfaceProvider, camera3D::configure)
                    vm.attachCamera(capture, camera3D)
                } catch (e: Exception) {
                    cameraError = resources.getString(R.string.camera_unavailable, e.message ?: e.toString())
                }
            }
            DisposableEffect(capture) {
                onDispose {
                    vm.detachCamera(capture)
                    capture.close()
                }
            }
            Scan3DScreen(
                walk = walk,
                ui = ui,
                room = session.label,
                labelOf = { labels[it] ?: it },
                actions = actions,
                camera = { AndroidView({ previewView }, Modifier.fillMaxSize()) },
                demoControl = null,
                cameraError = cameraError,
            )
        }
    }
}

/** What the 3D scan's screen can ask for. */
class Scan3DActions(
    val onClose: () -> Unit,
    val onChoose: (Scan3DWhat) -> Unit,
    val onBegin: () -> Unit,
    val onCapture: () -> Unit,
    /** The X on the capture progress. */
    val onCancelCapture: () -> Unit,
    val onAuto: (Boolean) -> Unit,
    val onRemove: (Int) -> Unit,
    val onRetry: () -> Unit,
    val onFinish: () -> Unit,
    val onStartOver: () -> Unit,
    val onDetection: (ExperimentalDetection) -> Unit,
    val onAddView: () -> Unit,
    val onSave: () -> Unit,
)

@Composable
private fun whatLabel(what: Scan3DWhat, labelOf: (String) -> String): String = when (what) {
    Scan3DWhat.Add -> stringResource(R.string.scan_add)
    is Scan3DWhat.Only -> stringResource(R.string.room_only_strip, labelOf(what.deviceId))
    Scan3DWhat.Fresh -> stringResource(R.string.scan_fresh)
}

/** The 3D scan's screen, in the frame it shares with the 2D scan ([ScanFrame]). */
@Composable
fun Scan3DScreen(
    /** Null while the saved views are loaded. */
    walk: WalkState?,
    ui: Calibration3DUi,
    room: String,
    labelOf: (String) -> String,
    actions: Scan3DActions,
    camera: @Composable () -> Unit,
    demoControl: (@Composable () -> Unit)?,
    cameraError: String? = null,
) {
    val state = walk ?: WalkState()
    val view = LocalView.current
    LaunchedEffect(state.auto.ticks) {
        if (state.auto.ticks > 0) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }
    LaunchedEffect(state.phase == WalkPhase.CAPTURING) {
        if (state.phase == WalkPhase.CAPTURING) {
            view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
        }
    }
    val result = ui.result?.takeIf { ui.step == ScanStep.CHECK }
    val capturing = state.phase == WalkPhase.CAPTURING
    ScanFrame(
        title = stringResource(R.string.scan_3d),
        subtitle = room + if (ui.step != ScanStep.ALIGN && ui.choices.size > 1) " · " + whatLabel(ui.what, labelOf) else "",
        step = ui.step,
        onClose = actions.onClose,
        preview = {
            if (result != null) {
                LedMap3DView(result, Modifier.fillMaxSize())
                Text(
                    stringResource(R.string.map3d_orbit_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.5f),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp),
                )
            } else {
                camera()
                if (ui.step == ScanStep.ALIGN) CornerGuides()
                PreviewOverlay(state, actions.onCancelCapture)
            }
        },
        buttons = {
            val full = Modifier.weight(1f).heightIn(min = 48.dp)
            when {
                ui.step == ScanStep.ALIGN -> Button(onClick = actions.onBegin, enabled = walk != null && cameraError == null, modifier = full) { Text(stringResource(R.string.calib_step_capture)) }
                result != null -> {
                    OutlinedButton(onClick = actions.onAddView, modifier = full) { Text(stringResource(R.string.walk_add_view), maxLines = 1) }
                    Button(onClick = actions.onSave, modifier = full) { Text(stringResource(R.string.calib_save_map), maxLines = 1) }
                }
                capturing -> OutlinedButton(onClick = actions.onCancelCapture, modifier = full) { Text(stringResource(R.string.action_cancel)) }
                else -> CaptureButtons(state, ui, actions, full)
            }
        },
    ) {
        cameraError?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        when {
            result != null -> ResultPanel(result)
            ui.step == ScanStep.ALIGN -> AlignPanel(walk, ui, labelOf, actions, demoControl)
            else -> CapturePanel(state, ui, actions, demoControl)
        }
    }
}

/** "Capture now" and "Finish": the one that is next is filled. */
@Composable
private fun RowScope.CaptureButtons(state: WalkState, ui: Calibration3DUi, actions: Scan3DActions, modifier: Modifier) {
    val capture: @Composable RowScope.() -> Unit = {
        Text(stringResource(if (state.captureQueued) R.string.walk_queued else if (state.phase == WalkPhase.ANALYSING) R.string.walk_capture_next else R.string.walk_capture_now), maxLines = 2)
    }
    val canCapture = state.canCapture && !state.captureQueued && !ui.finishing
    if (state.complete) OutlinedButton(onClick = actions.onCapture, enabled = canCapture, modifier = modifier, content = capture)
    else Button(onClick = actions.onCapture, enabled = canCapture, modifier = modifier, content = capture)
    if (state.counts == null) return
    val finish: @Composable RowScope.() -> Unit = {
        if (ui.finishing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.walk_finish), maxLines = 1)
    }
    val canFinish = !state.busy && !ui.finishing
    if (state.complete) Button(onClick = actions.onFinish, enabled = canFinish, modifier = modifier, content = finish)
    else OutlinedButton(onClick = actions.onFinish, enabled = canFinish, modifier = modifier, content = finish)
}

@Composable
private fun AlignPanel(walk: WalkState?, ui: Calibration3DUi, labelOf: (String) -> String, actions: Scan3DActions, demoControl: (@Composable () -> Unit)?) {
    demoControl?.invoke()
    ScanChoice(ui.choices.map { it to whatLabel(it, labelOf) }, ui.what, actions.onChoose)
    if (walk == null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(stringResource(R.string.calib_getting_ready), style = MaterialTheme.typography.bodyMedium)
        }
    } else {
        when (val w = ui.what) {
            is Scan3DWhat.Only -> ScanTask(stringResource(R.string.calib_fit_one, labelOf(w.deviceId)), stringResource(R.string.scan_3d_only_info))
            else -> ScanTask(stringResource(R.string.scan_3d_fit), stringResource(R.string.walk_no_map_help))
        }
        if (walk.started) {
            StatusBar(walk)
            Text(pluralStringResource(R.plurals.walk_restored, ui.restored.size, ui.restored.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    ScanFold(stringResource(R.string.scan_advanced)) { ExperimentalDetectionSettings(ui.detection, actions.onDetection) }
}

@Composable
private fun CapturePanel(state: WalkState, ui: Calibration3DUi, actions: Scan3DActions, demoControl: (@Composable () -> Unit)?) {
    demoControl?.invoke()
    HintPanel(state)
    StatusBar(state)
    ViewList(state, actions.onRemove, actions.onRetry)
    Row(
        Modifier.fillMaxWidth().toggleable(ui.auto, role = Role.Switch, onValueChange = actions.onAuto),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.walk_auto), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = ui.auto, onCheckedChange = null)
    }
    ScanFold(stringResource(R.string.scan_advanced)) { ExperimentalDetectionSettings(ui.detection, actions.onDetection) }
    state.details?.let { ScanDetails(it) }
    if (!state.busy) TextButton(onClick = actions.onStartOver) { Text(stringResource(R.string.recal_start_over)) }
}

/** The verdict on the 3D map, its figures folded away. */
@Composable
private fun ResultPanel(map: LedMap3D) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        QualityBadge(map.quality())
        Text(stringResource(R.string.calib_found, map.locatedCount, map.ledCount), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
    }
    Map3DLegend()
    val issues = issueSummaryText(map.leds.map { it.issue })
    if (issues.isNotEmpty()) Text(issues.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = Amber)
    if (map.isFlat && map.locatedCount >= 6) Text(stringResource(R.string.map3d_flat), style = MaterialTheme.typography.bodyMedium, color = Amber)
    ScanFold(stringResource(R.string.action_details)) { Map3DStats(map) }
}

/** On the picture: what is in view, how steady the phone is, the countdown and the running capture. */
@Composable
private fun PreviewOverlay(state: WalkState, onCancel: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        if (state.phase == WalkPhase.CAPTURING) CaptureOverlay(
            progress = if (state.captureTotal == 0) 0f else state.captureFrame.toFloat() / state.captureTotal,
            text = when {
                state.stripLost -> stripText(R.string.calib_strip_lost, R.string.calib_strip_lost_usb)
                state.holdStill -> stringResource(R.string.identify_hold_still)
                else -> stringResource(R.string.walk_capturing, state.captureFrame, state.captureTotal)
            },
            problem = state.holdStill || state.stripLost,
            onCancel = onCancel,
        )
        // one row, so the chips can never run into each other
        Row(Modifier.fillMaxWidth().align(Alignment.TopStart).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StabilityChip(state.stability)
                val n = state.needyInView
                ScanChip(stringResource(if (!state.started) R.string.walk_in_view else R.string.walk_todo_in_view, n), active = state.started && n > 0)
            }
            Spacer(Modifier.weight(1f))
            if (state.viewCount > 0) ScanChip(pluralStringResource(R.plurals.map3d_views, state.viewCount, state.viewCount))
        }
        val auto = state.auto
        if (state.phase == WalkPhase.WALK && (auto.phase == AutoPhase.COUNTDOWN || auto.phase == AutoPhase.FIRE)) {
            ProgressRing(auto.progress, Modifier.align(Alignment.Center).size(96.dp))
        }
        if (state.phase == WalkPhase.ANALYSING) Row(
            Modifier.align(Alignment.BottomCenter).padding(10.dp).clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(Modifier.size(16.dp), color = Amber, strokeWidth = 2.dp)
            Text(stringResource(R.string.walk_analysing), color = Color.White, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Located / one view / not seen, as a bar and numbers. */
@Composable
private fun StatusBar(state: WalkState) {
    val c = state.counts
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(Color(0xFF22252D))) {
            if (c != null && c.total > 0) {
                if (c.located > 0) Box(Modifier.weight(c.located.toFloat()).fillMaxSize().background(LocatedGreen))
                if (c.oneView > 0) Box(Modifier.weight(c.oneView.toFloat()).fillMaxSize().background(Amber))
                if (c.unseen > 0) Box(Modifier.weight(c.unseen.toFloat()).fillMaxSize().background(UnseenRed.copy(alpha = 0.35f)))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val sub = MaterialTheme.colorScheme.onSurfaceVariant
            Text(stringResource(R.string.walk_located, c?.located ?: 0), style = MaterialTheme.typography.labelMedium, color = sub)
            Text(stringResource(R.string.walk_seen_once, c?.oneView ?: 0), style = MaterialTheme.typography.labelMedium, color = sub)
            Text(stringResource(R.string.walk_not_seen, c?.unseen ?: 0), style = MaterialTheme.typography.labelMedium, color = sub)
        }
    }
}

@Composable
private fun HintPanel(state: WalkState) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.heightIn(min = 56.dp)) {
        val g = state.guidance
        if (g != null && state.hint == WalkHint.GUIDE && g.text.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                arrowGlyph(g.arrow)?.let { glyph ->
                    Text(
                        glyph,
                        style = MaterialTheme.typography.headlineMedium,
                        color = Amber,
                        modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Panel).padding(horizontal = 12.dp, vertical = 2.dp),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(guidanceText(g), style = MaterialTheme.typography.bodyLarge)
                    guidanceDetail(g)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        } else {
            Text(hintText(state), style = MaterialTheme.typography.bodyMedium)
            g?.let { guidanceDetail(it) }?.takeIf { state.started && !state.complete }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (state.heavyOverlap) {
            Text(stringResource(R.string.walk_overlap), style = MaterialTheme.typography.bodySmall, color = Amber)
        }
        val error = state.error
        if (error != null) {
            Text(state.errorNotice?.let { noticeText(it) } ?: error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        } else {
            val notices = state.notices.map { noticeText(it) }.filter { it.isNotBlank() }
            (if (notices.isNotEmpty()) notices.joinToString(" ") else state.message)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Amber) }
        }
    }
}

/** The hint line in the app's language (the walk's [WalkState.hintText] is English). */
@Composable
private fun hintText(s: WalkState): String = when (s.hint) {
    WalkHint.CAPTURING -> stringResource(R.string.walk_hint_capturing)
    WalkHint.ANALYSING -> stringResource(R.string.walk_hint_analysing)
    WalkHint.FIRST_VIEW -> stringResource(R.string.walk_hint_first) + if (s.firstViewAuto) " " + stringResource(R.string.walk_hint_first_auto) else ""
    WalkHint.ALL_LOCATED -> stringResource(R.string.walk_hint_done)
    WalkHint.GOOD_SPOT -> stringResource(R.string.walk_hint_good_spot)
    WalkHint.GUIDE -> s.guidance?.takeIf { it.kind != GuidanceKind.NONE }?.let { guidanceText(it) } ?: stringResource(R.string.walk_g_search)
}

/** A message or error of the walk ([WalkNotice]), in the app's language. */
@Composable
private fun noticeText(n: de.soerface.raumlicht.calibration3d.WalkNotice): String = when (n) {
    de.soerface.raumlicht.calibration3d.WalkNotice.CaptureCancelled -> stringResource(R.string.walk_capture_cancelled)
    de.soerface.raumlicht.calibration3d.WalkNotice.TooShaky -> stringResource(R.string.walk_too_shaky)
    de.soerface.raumlicht.calibration3d.WalkNotice.NoLeds -> stringResource(R.string.walk_no_leds)
    is de.soerface.raumlicht.calibration3d.WalkNotice.TooFewLeds -> stringResource(R.string.walk_too_few_leds, n.found)
    is de.soerface.raumlicht.calibration3d.WalkNotice.Aborted -> when (n.reason) {
        de.soerface.raumlicht.calibration.CaptureAbort.SHAKING -> stringResource(R.string.calib_abort_shaking)
        de.soerface.raumlicht.calibration.CaptureAbort.DRIFT, de.soerface.raumlicht.calibration.CaptureAbort.ROTATION -> stringResource(R.string.calib_abort_drift)
        de.soerface.raumlicht.calibration.CaptureAbort.STRIP_NOT_RESPONDING -> de.soerface.raumlicht.ui.common.stripText(R.string.calib_abort_strip, R.string.calib_abort_strip_usb)
    }
    de.soerface.raumlicht.calibration3d.WalkNotice.NoCameraFrames -> stringResource(R.string.calib_no_camera_frames)
    is de.soerface.raumlicht.calibration3d.WalkNotice.Failed ->
        stringResource(if (n.analysis) R.string.walk_analysis_failed else R.string.calib_something_failed, n.detail)
    is de.soerface.raumlicht.calibration3d.WalkNotice.Reconstruction -> when (val m = n.message) {
        is de.soerface.raumlicht.mapping3d.ReconstructionMessage.ViewLinked -> stringResource(R.string.walk_view_linked)
        // not shown (the guidance says what to do)
        is de.soerface.raumlicht.mapping3d.ReconstructionMessage.ViewPending -> ""
        is de.soerface.raumlicht.mapping3d.ReconstructionMessage.PendingViewsLinked -> pluralStringResource(R.plurals.walk_views_linked, m.viewIds.size, m.viewIds.size)
        de.soerface.raumlicht.mapping3d.ReconstructionMessage.NeedSecondAngle -> stringResource(R.string.walk_need_second_angle)
        de.soerface.raumlicht.mapping3d.ReconstructionMessage.FlatSetup -> stringResource(R.string.walk_flat)
        de.soerface.raumlicht.mapping3d.ReconstructionMessage.AllLocated -> stringResource(R.string.walk_all_located)
        // shown on its own line (heavyOverlap)
        de.soerface.raumlicht.mapping3d.ReconstructionMessage.HeavyOverlap -> ""
    }
}

/** Where to go next, in the app's language. */
@Composable
private fun guidanceText(g: GuidanceDirective): String = when (g.kind) {
    GuidanceKind.NONE -> g.text
    GuidanceKind.SECOND_VIEW -> stringResource(R.string.walk_g_second)
    GuidanceKind.WALK_ON -> stringResource(R.string.walk_g_walk_on)
    GuidanceKind.RECONNECT -> stringResource(R.string.walk_g_reconnect)
    GuidanceKind.ALL_LOCATED -> stringResource(R.string.walk_hint_done)
    GuidanceKind.SEARCH -> stringResource(R.string.walk_g_search)
    GuidanceKind.WALK -> stringResource(
        when {
            g.arrow == GuidanceArrow.WALK_RIGHT && g.little -> R.string.walk_g_right_little
            g.arrow == GuidanceArrow.WALK_RIGHT -> R.string.walk_g_right
            g.little -> R.string.walk_g_left_little
            else -> R.string.walk_g_left
        },
    ) + when (g.height) { 1 -> " " + stringResource(R.string.walk_g_and_higher); -1 -> " " + stringResource(R.string.walk_g_and_lower); else -> "." }
    GuidanceKind.HEIGHT -> stringResource(if (g.height > 0) R.string.walk_g_higher else R.string.walk_g_lower)
    GuidanceKind.STEP_BACK -> stringResource(R.string.walk_g_back)
    GuidanceKind.CLOSER -> stringResource(R.string.walk_g_closer)
    GuidanceKind.HOLD -> stringResource(R.string.walk_g_hold)
    GuidanceKind.AIM -> stringResource(
        when (g.arrow) {
            GuidanceArrow.AIM_LEFT -> if (g.red) R.string.walk_g_aim_left_red else R.string.walk_g_aim_left
            GuidanceArrow.AIM_RIGHT -> if (g.red) R.string.walk_g_aim_right_red else R.string.walk_g_aim_right
            GuidanceArrow.AIM_UP -> if (g.red) R.string.walk_g_aim_up_red else R.string.walk_g_aim_up
            else -> if (g.red) R.string.walk_g_aim_down_red else R.string.walk_g_aim_down
        },
    )
}

/** "3 LEDs still need a second angle · 2 not seen yet", null if nothing is left. */
@Composable
private fun guidanceDetail(g: GuidanceDirective): String? {
    if (g.detail == null) return null
    if (g.kind == GuidanceKind.NONE && g.oneView == 0 && g.unseen == 0) return g.detail
    val second = if (g.oneView > 0) pluralStringResource(R.plurals.walk_second_angle, g.oneView, g.oneView) else null
    val unseen = if (g.unseen > 0) pluralStringResource(R.plurals.walk_unseen, g.unseen, g.unseen) else null
    return listOfNotNull(second, unseen).joinToString(" · ").ifEmpty { null }
}

/** A big arrow for the guidance (plain text glyphs, no icon library needed). */
private fun arrowGlyph(a: GuidanceArrow): String? = when (a) {
    GuidanceArrow.WALK_LEFT -> "↶"
    GuidanceArrow.WALK_RIGHT -> "↷"
    GuidanceArrow.HIGHER -> "⇡"
    GuidanceArrow.LOWER -> "⇣"
    GuidanceArrow.CLOSER -> "⇧"
    GuidanceArrow.BACK -> "⇩"
    GuidanceArrow.AIM_LEFT -> "←"
    GuidanceArrow.AIM_RIGHT -> "→"
    GuidanceArrow.AIM_UP -> "↑"
    GuidanceArrow.AIM_DOWN -> "↓"
    GuidanceArrow.HOLD -> "●"
    GuidanceArrow.RECONNECT -> "↺"
    GuidanceArrow.NONE -> null
}

/** The views so far (linked or pending); the last one can be removed or retaken. */
@Composable
private fun ViewList(state: WalkState, onRemove: (Int) -> Unit, onRetry: () -> Unit) {
    if (state.views.isEmpty()) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            state.views.sortedBy { it.id }.forEachIndexed { k, v ->
                val label = "${k + 1}" + if (v.linked) " ✓" else " " + stringResource(R.string.walk_pending)
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (v.linked) Color(0xFF7FE0A4) else Amber,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Panel)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                )
            }
        }
        val last = state.views.maxByOrNull { it.id }
        if (last != null && !state.busy) {
            TextButton(onClick = onRetry) { Text(stringResource(R.string.walk_retake)) }
            TextButton(onClick = { onRemove(last.id) }) { Text(stringResource(R.string.action_remove)) }
        }
    }
}

/**
 * Demo mode: where the virtual phone stands. Drag around the ring (seen from above, the tree in
 * the middle) to walk, the slider sets the camera height; grey dots are the captured views.
 */
@Composable
private fun DemoWalkControl(walk: VirtualWalk, viewAngles: List<Double>) {
    var target by remember { mutableFloatStateOf(walk.targetAzimuth.toFloat()) }
    var height by remember { mutableFloatStateOf(walk.targetHeight.toFloat()) }
    // the phone's actual position follows the target at walking pace
    var current by remember { mutableFloatStateOf(walk.targetAzimuth.toFloat()) }
    LaunchedEffect(walk) {
        while (isActive) {
            current = walk.position.first.toFloat()
            delay(50)
        }
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Panel).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Canvas(
            Modifier
                .size(96.dp)
                .pointerInput(walk) {
                    fun set(p: Offset) {
                        val dx = p.x - size.width / 2f
                        val dy = p.y - size.height / 2f
                        // seen from above: angle 0 at the bottom (in front), counter-clockwise
                        val a = ((Math.toDegrees(atan2(dx.toDouble(), dy.toDouble())) + 360) % 360)
                        target = a.toFloat()
                        walk.walkTo(a, height.toDouble())
                    }
                    detectDragGestures(onDragStart = ::set) { change, _ -> set(change.position) }
                }
                .pointerInput(walk) {
                    detectTapGestures { p ->
                        val dx = p.x - size.width / 2f
                        val dy = p.y - size.height / 2f
                        val a = ((Math.toDegrees(atan2(dx.toDouble(), dy.toDouble())) + 360) % 360)
                        target = a.toFloat()
                        walk.walkTo(a, height.toDouble())
                    }
                },
        ) {
            val r = size.minDimension / 2 - 8.dp.toPx()
            val c = Offset(size.width / 2, size.height / 2)
            fun at(deg: Double) = Offset(c.x + r * sin(Math.toRadians(deg)).toFloat(), c.y + r * cos(Math.toRadians(deg)).toFloat())
            drawCircle(Color(0xFF3A3E48), radius = r, center = c, style = Stroke(1.5.dp.toPx()))
            drawCircle(Color(0xFF2E6B45), radius = r * 0.28f, center = c)
            for (a in viewAngles) drawCircle(Color(0xFF8A8F9C), radius = 4.dp.toPx(), center = at(a))
            drawLine(Amber.copy(alpha = 0.5f), at(current.toDouble()), c, strokeWidth = 1.5.dp.toPx())
            drawCircle(Amber.copy(alpha = 0.35f), radius = 7.dp.toPx(), center = at(target.toDouble()))
            drawCircle(Color.White, radius = 6.dp.toPx(), center = at(current.toDouble()))
        }
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.walk_demo, current.roundToInt()),
                style = MaterialTheme.typography.labelLarge,
            )
            Text(stringResource(R.string.walk_height, height.roundToInt()), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Slider(
                value = height,
                onValueChange = {
                    height = it
                    walk.walkTo(target.toDouble(), it.toDouble())
                },
                valueRange = VirtualWalk.MIN_HEIGHT_CM.toFloat()..VirtualWalk.MAX_HEIGHT_CM.toFloat(),
                modifier = Modifier.width(180.dp),
            )
        }
    }
}

/** The saved 3D map with its figures, read-only (from the room's page). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Map3DRoute(deviceViewModel: DeviceViewModel, onBack: () -> Unit) {
    val state by deviceViewModel.state.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)
    val map = state.ledMap3D
    if (map == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.setup_map_3d)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(RlIcons.Back, contentDescription = stringResource(R.string.action_back)) } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Map3DPanel(map, Modifier.weight(1f).fillMaxWidth())
            Column(Modifier.weight(0.6f, fill = false).verticalScroll(rememberScrollState())) { Map3DStats(map) }
        }
    }
}
