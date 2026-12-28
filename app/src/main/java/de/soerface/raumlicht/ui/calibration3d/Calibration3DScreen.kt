package de.soerface.raumlicht.ui.calibration3d

import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import de.soerface.raumlicht.ui.theme.RlIcons
import de.soerface.raumlicht.R
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import de.soerface.raumlicht.ui.calibration.FixedPreviewLayout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.calibration3d.GuidanceDirective
import de.soerface.raumlicht.calibration3d.GuidanceKind
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.soerface.raumlicht.calibration.Stability
import de.soerface.raumlicht.calibration.sim.VirtualWalk
import de.soerface.raumlicht.calibration3d.AutoPhase
import de.soerface.raumlicht.calibration3d.GuidanceArrow
import de.soerface.raumlicht.calibration3d.WalkHint
import de.soerface.raumlicht.calibration3d.WalkPhase
import de.soerface.raumlicht.calibration3d.WalkState
import de.soerface.raumlicht.mapping3d.LedMap3D
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.ui.calibration.CameraCapture
import de.soerface.raumlicht.ui.calibration.CameraPermissionGate
import de.soerface.raumlicht.ui.calibration.toBitmap
import de.soerface.raumlicht.ui.theme.Amber
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val LocatedGreen = Color(0xFF3FB56E)
private val UnseenRed = Color(0xFFE5484D)
private val Panel = Color(0xFF1A1B1F)

/** The 3D calibration: walk around and capture views, then check and save the 3D map. */
@Composable
fun Calibration3DRoute(deviceViewModel: DeviceViewModel, onDone: (saved: Boolean) -> Unit, redoDevice: String? = null, fresh: Boolean = false) {
    androidx.compose.runtime.CompositionLocalProvider(de.soerface.raumlicht.ui.common.LocalUsbStrips provides deviceViewModel.usesUsb()) {
        Calibration3DRouteContent(deviceViewModel, onDone, redoDevice, fresh)
    }
}

@Composable
private fun Calibration3DRouteContent(deviceViewModel: DeviceViewModel, onDone: (saved: Boolean) -> Unit, redoDevice: String?, fresh: Boolean) {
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
        vm.setup(out, sim, if (fresh) null else deviceViewModel.loadSaved3D(redoDevice), deviceViewModel::linkMonitor, deviceViewModel::streamInfo, session.addressing.breaks.sorted())
    }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val walk by vm.walkState.collectAsStateWithLifecycle()
    BackHandler {
        if (ui.screen == Screen3D.RESULT) vm.addView() else onDone(false)
    }
    val save = {
        vm.toSave()?.let { deviceViewModel.save3D(it) }
        onDone(true)
    }
    // keep the screen on while walking around
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    val result = ui.result
    if (ui.screen == Screen3D.RESULT && result != null) {
        Result3DScreen(result, onBack = vm::addView, onAddView = vm::addView, onSave = save)
        return
    }
    val w = walk ?: WalkState()
    val demoWalk = vm.walk
    if (sim != null) {
        val frame by vm.previewFrame.collectAsStateWithLifecycle()
        Walk3DScreen(
            state = w,
            ui = ui,
            onBack = { onDone(false) },
            onCapture = { vm.session?.captureNow() },
            onCancelCapture = { vm.session?.cancelCapture() },
            onAuto = { vm.session?.setAutoEnabled(it) },
            onRemove = { id -> vm.session?.removeView(id) },
            onRetry = { vm.session?.retryLastView() },
            onFinish = vm::finish,
            onStartOver = vm::startOver,
            camera = {
                val bitmap = remember(frame) { frame?.image?.toBitmap() }
                bitmap?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            },
            demoControl = demoWalk?.let { dw -> { DemoWalkControl(dw, ui.demoViewAngles) } },
            onDetection = { vm.setDetection(it) },
        )
    } else {
        CameraPermissionGate(onBack = { onDone(false) }) {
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
            // unlike the 2D calibration, the camera keeps running between captures: the user walks on
            val cameraOn = ui.screen == Screen3D.WALK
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
            Walk3DScreen(
                state = if (cameraError != null) w.copy(error = cameraError) else w,
                ui = ui,
                onBack = { onDone(false) },
                onCapture = { vm.session?.captureNow() },
            onCancelCapture = { vm.session?.cancelCapture() },
                onAuto = { vm.session?.setAutoEnabled(it) },
                onRemove = { id -> vm.session?.removeView(id) },
                onRetry = { vm.session?.retryLastView() },
                onFinish = vm::finish,
                onStartOver = vm::startOver,
                camera = { AndroidView({ previewView }, Modifier.fillMaxSize()) },
                demoControl = null,
                onDetection = { vm.setDetection(it) },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Scaffold3D(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}, content: @Composable (Modifier) -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(RlIcons.Back, contentDescription = stringResource(R.string.action_back)) } },
                actions = { actions() },
            )
        },
    ) { padding -> content(Modifier.padding(padding)) }
}

@Composable
fun Walk3DScreen(
    state: WalkState,
    ui: Calibration3DUi,
    onBack: () -> Unit,
    onCapture: () -> Unit,
    onAuto: (Boolean) -> Unit,
    /** The X on the capture progress. */
    onCancelCapture: () -> Unit = {},
    onRemove: (Int) -> Unit,
    onRetry: () -> Unit,
    onFinish: () -> Unit,
    onStartOver: () -> Unit,
    camera: @Composable () -> Unit,
    demoControl: (@Composable () -> Unit)?,
    onDetection: ((de.soerface.raumlicht.calibration.ExperimentalDetection) -> Unit)? = null,
) {
    val view = LocalView.current
    LaunchedEffect(state.auto.ticks) {
        if (state.auto.ticks > 0) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }
    LaunchedEffect(state.phase == WalkPhase.CAPTURING) {
        if (state.phase == WalkPhase.CAPTURING) {
            view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
        }
    }
    Scaffold3D(
        title = stringResource(R.string.calib_3d),
        onBack = onBack,
        actions = {
            if (state.started && !state.busy) TextButton(onClick = onStartOver) { Text(stringResource(R.string.recal_start_over)) }
        },
    ) { modifier ->
        Column(
            modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // one size through the whole walk (issue #7), the rest scrolls below it
            FixedPreviewLayout(
                aspect = 3f / 4f,
                preview = {
                    camera()
                    PreviewOverlay(state, onCancelCapture)
                },
            ) {
            demoControl?.invoke()
            StatusBar(state)
            HintPanel(state, ui)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = state.autoEnabled, onCheckedChange = onAuto)
                Text(stringResource(R.string.walk_auto), style = MaterialTheme.typography.labelLarge, modifier = Modifier.clickable { onAuto(!state.autoEnabled) })
                Spacer(Modifier.weight(1f))
                Button(onClick = onCapture, enabled = state.canCapture && !state.captureQueued) {
                    Text(
                        when {
                            !state.started -> stringResource(R.string.walk_capture_first)
                            state.captureQueued -> stringResource(R.string.walk_queued)
                            state.phase == WalkPhase.ANALYSING -> stringResource(R.string.walk_capture_next)
                            else -> stringResource(R.string.walk_capture_now)
                        },
                    )
                }
            }
            onDetection?.let { de.soerface.raumlicht.ui.calibration.ExperimentalDetectionSettings(ui.detection, it) }
            ViewList(state, onRemove, onRetry)
            FinishRow(state, ui, onFinish)
            }
        }
    }
}

/** Chips with the counters, the countdown ring and the capture progress over the preview. */
@Composable
private fun PreviewOverlay(state: WalkState, onCancel: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        // one row, so the two chips can never run into each other
        Row(Modifier.fillMaxWidth().align(Alignment.TopStart).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val n = state.needyInView
                Chip(
                    stringResource(if (!state.started) R.string.walk_in_view else R.string.walk_todo_in_view, n),
                    active = state.started && n > 0,
                )
                StabilityDot(state.stability)
            }
            Spacer(Modifier.weight(1f))
            Chip(
                if (state.viewCount == 0) stringResource(R.string.walk_no_views) else pluralStringResource(R.plurals.map3d_views, state.viewCount, state.viewCount),
                active = false,
            )
        }
        val auto = state.auto
        if (state.phase == WalkPhase.WALK && (auto.phase == AutoPhase.COUNTDOWN || auto.phase == AutoPhase.FIRE)) {
            CountdownRing(auto.progress, Modifier.align(Alignment.Center).size(96.dp))
        }
        when (state.phase) {
            WalkPhase.CAPTURING -> Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // the X in the ring cancels the capture
                    Box(
                        Modifier.size(72.dp).clip(androidx.compose.foundation.shape.CircleShape).clickable(onClickLabel = stringResource(R.string.walk_cancel_capture), onClick = onCancel),
                        contentAlignment = Alignment.Center,
                    ) {
                        CountdownRing(if (state.captureTotal == 0) 0f else state.captureFrame.toFloat() / state.captureTotal, Modifier.fillMaxSize(), color = Color.White)
                        Text("✕", color = Color.White, style = MaterialTheme.typography.headlineSmall)
                    }
                    Text(
                        when {
                            state.stripLost -> de.soerface.raumlicht.ui.common.stripText(R.string.calib_strip_lost, R.string.calib_strip_lost_usb)
                            state.holdStill -> stringResource(R.string.identify_hold_still)
                            else -> stringResource(R.string.walk_capturing, state.captureFrame, state.captureTotal)
                        },
                        color = if (state.holdStill || state.stripLost) UnseenRed else Color.White,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
            WalkPhase.ANALYSING -> Row(
                Modifier.align(Alignment.BottomCenter).padding(10.dp).clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), color = Amber, strokeWidth = 2.dp)
                Text(stringResource(R.string.walk_analysing), color = Color.White, style = MaterialTheme.typography.labelLarge)
            }
            WalkPhase.WALK -> Unit
        }
    }
}

@Composable
private fun Chip(text: String, active: Boolean, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = if (active) Color(0xFF7FE0A4) else Color(0xFFC9CCD4),
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) Color(0xE016301F) else Color(0xC022252D))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

@Composable
private fun StabilityDot(stability: Stability) {
    val (label, color) = when (stability) {
        Stability.STEADY -> stringResource(R.string.stab_steady) to Color(0xFF6FCF7F)
        Stability.SLIGHT -> stringResource(R.string.stab_slight) to Amber
        Stability.MOVING -> stringResource(R.string.stab_moving) to Color(0xFFFF6B5E)
    }
    Row(
        Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xC022252D)).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Canvas(Modifier.size(8.dp)) { drawCircle(color) }
        Text(label, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

@Composable
private fun CountdownRing(progress: Float, modifier: Modifier, color: Color = Amber) {
    Canvas(modifier) {
        val stroke = 6.dp.toPx()
        drawCircle(Color.Black.copy(alpha = 0.35f), radius = size.minDimension / 2)
        drawCircle(color.copy(alpha = 0.25f), radius = size.minDimension / 2 - stroke, style = Stroke(stroke))
        drawArc(
            color, startAngle = -90f, sweepAngle = 360f * progress.coerceIn(0f, 1f), useCenter = false,
            topLeft = Offset(stroke, stroke), size = androidx.compose.ui.geometry.Size(size.width - 2 * stroke, size.height - 2 * stroke),
            style = Stroke(stroke, cap = StrokeCap.Round),
        )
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
private fun HintPanel(state: WalkState, ui: Calibration3DUi) {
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
        if (ui.restored > 0 && state.viewCount == ui.restored && state.phase == WalkPhase.WALK && state.message == null) {
            Text(
                pluralStringResource(R.plurals.walk_restored, ui.restored, ui.restored),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.details?.let { DetailsToggle(it) }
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

@Composable
private fun FinishRow(state: WalkState, ui: Calibration3DUi, onFinish: () -> Unit) {
    val c = state.counts ?: return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        if (ui.finishing) CircularProgressIndicator(Modifier.size(18.dp).padding(end = 8.dp), strokeWidth = 2.dp)
        val enabled = !state.busy && !ui.finishing
        if (state.complete) {
            Button(onClick = onFinish, enabled = enabled) { Text(stringResource(R.string.walk_finish)) }
        } else {
            OutlinedButton(onClick = onFinish, enabled = enabled) { Text(stringResource(R.string.walk_finish_anyway, c.needy)) }
        }
    }
}

/** A collapsed "Details" line with the capture diagnostics. */
@Composable
private fun DetailsToggle(details: String) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(
            stringResource(if (open) R.string.action_hide_details else R.string.action_details),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clickable { open = !open }.padding(vertical = 2.dp),
        )
        if (open) {
            SelectionContainer {
                Text(
                    details,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState()),
                )
            }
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

/** The result: the 3D model, the numbers, Add view and Save. */
@Composable
fun Result3DScreen(map: LedMap3D, onBack: () -> Unit, onAddView: () -> Unit, onSave: () -> Unit) {
    Scaffold3D(title = stringResource(R.string.setup_map_3d), onBack = onBack) { modifier ->
        Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Map3DPanel(map, Modifier.weight(1f).fillMaxWidth())
            Map3DStats(map)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onAddView, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.walk_add_view)) }
                Button(onClick = onSave, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.action_save)) }
            }
        }
    }
}

/** The saved 3D map, read-only (from the map screen). */
@Composable
fun Map3DRoute(deviceViewModel: DeviceViewModel, onBack: () -> Unit, onAddViews: () -> Unit, onRedo: (String) -> Unit = {}) {
    val state by deviceViewModel.state.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)
    val map = state.ledMap3D
    Scaffold3D(title = stringResource(R.string.setup_map_3d), onBack = onBack) { modifier ->
        Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (map == null) {
                Text(stringResource(R.string.walk_no_map), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.walk_no_map_help),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = onAddViews) { Text(stringResource(R.string.walk_start)) }
                return@Column
            }
            Map3DPanel(map, Modifier.weight(1f).fillMaxWidth())
            Map3DStats(map)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { deviceViewModel.delete3D(); onBack() }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.action_delete)) }
                Button(onClick = onAddViews, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.recal_3d_add)) }
            }
            val session = state.session
            if (session != null && session.soloDeviceId == null && session.addressing.size > 1) {
                // a strip that moved: forget where it was seen and walk again; the others' LEDs link the new views
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.walk_moved), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    for (seg in session.addressing.segments) {
                        val label = session.devices.firstOrNull { it.deviceId == seg.deviceId }?.label ?: seg.deviceId
                        OutlinedButton(onClick = { onRedo(seg.deviceId) }) { Text(stringResource(R.string.walk_redo, label)) }
                    }
                }
            }
        }
    }
}
