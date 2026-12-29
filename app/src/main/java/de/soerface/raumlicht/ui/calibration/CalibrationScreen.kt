package de.soerface.raumlicht.ui.calibration

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.soerface.raumlicht.R
import de.soerface.raumlicht.calibration.CalibrationResult
import de.soerface.raumlicht.calibration.CaptureAbort
import de.soerface.raumlicht.calibration.ExperimentalDetection
import de.soerface.raumlicht.calibration.GrayImage
import de.soerface.raumlicht.calibration.MapMerge
import de.soerface.raumlicht.calibration.MotionMonitor
import de.soerface.raumlicht.calibration.sim.DemoCamera
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.ui.common.stripText
import de.soerface.raumlicht.ui.map.QualityBadge
import de.soerface.raumlicht.ui.map.quality
import de.soerface.raumlicht.ui.scan.CaptureOverlay
import de.soerface.raumlicht.ui.scan.CornerGuides
import de.soerface.raumlicht.ui.scan.DiscardScanDialog
import de.soerface.raumlicht.ui.scan.ScanChoice
import de.soerface.raumlicht.ui.scan.ScanDetails
import de.soerface.raumlicht.ui.scan.ScanFold
import de.soerface.raumlicht.ui.scan.ScanFrame
import de.soerface.raumlicht.ui.scan.ScanStep
import de.soerface.raumlicht.ui.scan.ScanTask
import de.soerface.raumlicht.ui.scan.ScanTopBar
import de.soerface.raumlicht.ui.scan.StabilityChip
import de.soerface.raumlicht.ui.theme.Amber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun CalibrationRoute(deviceViewModel: DeviceViewModel, onDone: (saved: Boolean) -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(de.soerface.raumlicht.ui.common.LocalUsbStrips provides deviceViewModel.usesUsb()) {
        CalibrationRouteContent(deviceViewModel, onDone)
    }
}

@Composable
private fun CalibrationRouteContent(deviceViewModel: DeviceViewModel, onDone: (saved: Boolean) -> Unit) {
    val deviceState by deviceViewModel.state.collectAsStateWithLifecycle()
    val session = deviceState.session
    if (session == null) {
        LaunchedEffect(Unit) { onDone(false) }
        return
    }
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val vm: CalibrationViewModel = viewModel()
    vm.stripBreaks = session.addressing.breaks.sorted()
    val state by vm.state.collectAsStateWithLifecycle()
    val output = remember { deviceViewModel.beginCalibration() }
    DisposableEffect(Unit) {
        onDispose {
            vm.cancel()
            deviceViewModel.endCalibration()
        }
    }
    LaunchedEffect(output) { output?.let { vm.showFramingPattern(it) } }
    LaunchedEffect(session.id) {
        val base = deviceViewModel.recalibrationBase()
        val a = session.addressing
        vm.setRecalibration(
            base,
            (0 until a.size).map { d ->
                val id = a.segments[d].deviceId
                RecalibrationTarget(
                    d, session.devices.firstOrNull { it.deviceId == id }?.label ?: resources.getString(R.string.strip_n, d + 1), a.range(d),
                    base?.second?.let { c -> a.range(d).all { c[it] } } ?: false,
                )
            },
        )
    }
    val save: (de.soerface.raumlicht.calibration.LedMap) -> Unit = { map ->
        val merged = state.merge?.map
        if (merged != null && map === merged) deviceViewModel.saveMap(map, keepPhoto = true)
        else deviceViewModel.saveMap(map, state.result?.reference)
        onDone(true)
    }
    var discarding by remember { mutableStateOf(false) }
    val leave = {
        vm.cancel()
        onDone(false)
    }
    // a finished scan is only thrown away after asking
    val back: () -> Unit = { if (state.step == CalibrationStep.CHECK && state.result?.map != null) discarding = true else leave() }
    BackHandler(onBack = back)
    if (discarding) DiscardScanDialog(onDismiss = { discarding = false }, onDiscard = leave)

    val sim = deviceViewModel.simulatedScene
    if (session.demo && sim != null) {
        val scope = rememberCoroutineScope()
        // colour patterns: the virtual camera renders colour (slower), else luma only
        val demo = remember(sim, state.colorPatterns) {
            DemoCamera(
                sim, scope,
                de.soerface.raumlicht.calibration.sim.VirtualCameraConfig(
                    jitterPx = 0.3f, noise = 3f, fastNoise = true,
                    color = if (state.colorPatterns) de.soerface.raumlicht.calibration.sim.ColorCameraConfig() else null,
                ),
            )
        }
        DisposableEffect(demo) { onDispose { demo.close() } }
        var preview by remember { mutableStateOf<ImageBitmap?>(null) }
        val cameraOn = state.step != CalibrationStep.CHECK && !state.captured
        LaunchedEffect(demo, cameraOn) {
            if (!cameraOn) return@LaunchedEffect
            while (isActive) {
                preview = withContext(Dispatchers.Default) { demo.previewFrame().image.toBitmap() }
                vm.onLiveMotion(demo.monitor.speed(), fromSensor = true)
                delay(70)
            }
        }
        CalibrationScreen(
            state = state,
            demo = true,
            subtitle = session.label,
            onClose = back,
            onCancelCapture = vm::cancelCapture,
            onStart = {
                output?.let {
                    demo.resetDiagnostics()
                    vm.start(
                        it, demo.source, demo.monitor, diagnostics = demo::diagnostics,
                        link = deviceViewModel.linkMonitor(), streamInfo = deviceViewModel::streamInfo,
                    )
                }
            },
            onRetry = vm::retry,
            onSave = save,
            onLookAgain = { vm.lookAgain() }.takeIf { vm.canLookAgain },
            targets = vm.targets,
            onOnly = vm::setOnly,
            onShake = demo::shake,
            onDetection = vm::setDetection,
            camera = {
                preview?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            },
        )
    } else {
        CameraPermissionGate(stringResource(R.string.scan_2d), onClose = back) {
            val context = LocalContext.current
            val resources = androidx.compose.ui.platform.LocalResources.current
            val lifecycleOwner = LocalLifecycleOwner.current
            val capture = remember { CameraCapture(context.applicationContext, vm.config.maxSide) }
            // a real sensor: no samples for 0.5 s (or only zeros) means no data, not "steady"
            val monitor = remember { MotionMonitor(staleAfterNanos = 500_000_000L) }
            val sensor = remember { MotionSensor(context.applicationContext, monitor) }
            DisposableEffect(sensor) {
                sensor.start()
                onDispose { sensor.stop() }
            }
            val previewView = remember {
                PreviewView(context).apply {
                    scaleType = PreviewView.ScaleType.FIT_CENTER
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                }
            }
            var cameraError by remember { mutableStateOf<String?>(null) }
            var sensorSilent by remember { mutableStateOf(false) }
            // the camera runs while framing and capturing; it is stopped as soon as the last
            // frame is taken, so it is clear the phone no longer needs to point at the strip
            val cameraOn = state.step != CalibrationStep.CHECK && !state.captured
            LaunchedEffect(capture, cameraOn) {
                if (!cameraOn) {
                    capture.unbind()
                    return@LaunchedEffect
                }
                try {
                    capture.bind(lifecycleOwner, previewView.surfaceProvider)
                    monitor.pxPerRad = MotionMonitor.pxPerRadian(
                        capture.fieldOfViewDegrees ?: MotionMonitor.DEFAULT_FOV_DEGREES,
                        vm.config.maxSide,
                    )
                } catch (e: Exception) {
                    cameraError = resources.getString(R.string.camera_unavailable, e.message ?: e.toString())
                }
            }
            DisposableEffect(capture) { onDispose { capture.close() } }
            LaunchedEffect(capture, cameraOn) {
                val since = System.nanoTime()
                while (isActive && cameraOn) {
                    val gyro = monitor.available
                    // there is a motion sensor but it sends nothing usable (e.g. GrapheneOS with
                    // the Sensors permission denied): the image alone judges the motion
                    sensorSilent = sensor.kind != MotionSensor.Kind.NONE && !gyro && System.nanoTime() - since > 1_500_000_000L
                    vm.onLiveMotion(if (gyro) monitor.speed() else capture.imageSpeed.value, fromSensor = gyro)
                    delay(50)
                }
            }
            CalibrationScreen(
                state = (if (cameraError != null) state.copy(error = cameraError) else state).copy(
                    motionNote = if (sensorSilent) stringResource(R.string.calib_no_sensor) else null,
                ),
                demo = false,
                subtitle = session.label,
                onClose = back,
                onCancelCapture = vm::cancelCapture,
                onStart = {
                    output?.let {
                        vm.start(
                            it, capture.source, monitor,
                            prepare = {
                                capture.colorFrames = state.colorPatterns
                                capture.lock()
                                capture.resetDiagnostics()
                            },
                            onCaptured = { capture.unbind() },
                            finish = {
                                capture.unlock()
                                capture.colorFrames = false
                            },
                            diagnostics = {
                                "${capture.diagnostics()}\nMotion: ${sensor.describe()}, ${monitor.describeEvents()}, %.1f px per degree".format(
                                    monitor.pxPerRad * (Math.PI / 180).toFloat(),
                                )
                            },
                            link = deviceViewModel.linkMonitor(),
                            streamInfo = deviceViewModel::streamInfo,
                        )
                    }
                },
                onRetry = vm::retry,
                onSave = save,
                onLookAgain = {
                    vm.lookAgain(
                        prepare = {
                            // the camera starts again (the step is Capture): wait for it and its
                            // exposure, then lock it as for the capture
                            capture.colorFrames = state.colorPatterns
                            withTimeoutOrNull(5_000) { while (capture.boundCamera == null) delay(50) }
                            delay(LOOK_AGAIN_SETTLE_MILLIS)
                            capture.lock()
                        },
                        onCaptured = { capture.unbind() },
                        finish = {
                            capture.unlock()
                            capture.colorFrames = false
                        },
                    )
                }.takeIf { vm.canLookAgain },
                targets = vm.targets,
                onOnly = vm::setOnly,
                onDetection = vm::setDetection,
                camera = { AndroidView({ previewView }, Modifier.fillMaxSize()) },
            )
        }
    }
}

/** Asks for the camera permission, with a rationale, before showing [content]. [title]: null inside a screen with its own bar. */
@Composable
internal fun CameraPermissionGate(title: String?, onClose: () -> Unit, content: @Composable () -> Unit) {
    val context = LocalContext.current
    fun granted() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var hasPermission by remember { mutableStateOf(granted()) }
    var denied by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        hasPermission = ok
        denied = !ok
    }
    if (hasPermission) {
        content()
        return
    }
    Scaffold(topBar = { title?.let { ScanTopBar(it, null, onClose) } }) { padding ->
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.calib_camera_title), style = MaterialTheme.typography.headlineSmall)
            Text(
                stringResource(R.string.calib_camera_text),
            )
            if (denied) {
                Text(
                    stringResource(R.string.calib_camera_denied),
                    color = MaterialTheme.colorScheme.error,
                )
                OutlinedButton(onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                    )
                }) { Text(stringResource(R.string.action_app_settings)) }
            }
            Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text(stringResource(R.string.calib_allow_camera)) }
        }
    }
}

/** The 2D scan's screen, in the frame it shares with the 3D scan ([ScanFrame]). */
@Composable
fun CalibrationScreen(
    state: CalibrationUiState,
    subtitle: String?,
    demo: Boolean,
    onClose: () -> Unit,
    onStart: () -> Unit,
    onCancelCapture: () -> Unit,
    onRetry: () -> Unit,
    onSave: (de.soerface.raumlicht.calibration.LedMap) -> Unit,
    /** Check step: look again for the missed LEDs by hand (experimental detection), null: not offered. */
    onLookAgain: (() -> Unit)? = null,
    onShake: (() -> Unit)? = null,
    onDetection: (ExperimentalDetection) -> Unit,
    /** Strips that can be scanned alone (a room with a saved map), else empty. */
    targets: List<RecalibrationTarget> = emptyList(),
    onOnly: (Int?) -> Unit = {},
    camera: @Composable () -> Unit,
) {
    val view = LocalView.current
    LaunchedEffect(state.captured) {
        if (state.captured) {
            view.performHapticFeedback(
                if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY,
            )
        }
    }
    val result = state.result
    val only = targets.firstOrNull { it.device == state.only }
    val running = state.step == CalibrationStep.CAPTURE && !state.captured && state.aborted == null
    ScanFrame(
        title = stringResource(R.string.scan_2d),
        subtitle = listOfNotNull(subtitle, only?.takeIf { state.step != CalibrationStep.FRAME }?.let { stringResource(R.string.room_only_strip, it.label) }).joinToString(" · ").ifEmpty { null },
        step = when (state.step) {
            CalibrationStep.FRAME -> ScanStep.ALIGN
            CalibrationStep.CAPTURE -> ScanStep.CAPTURE
            CalibrationStep.CHECK -> ScanStep.CHECK
        },
        onClose = onClose,
        preview = {
            val reference = state.reference
            if (state.step == CalibrationStep.CHECK && result != null) {
                CheckView(result)
            } else if (state.captured && reference != null) {
                AnalysingView(reference)
            } else {
                camera()
                if (running) CaptureOverlay(
                    progress = if (state.refining) part(state.refineFrame, state.refineTotal) else part(state.frame, state.totalFrames),
                    text = when {
                        state.refining && state.refineTotal == 0 -> stringResource(R.string.calib_refine_checking)
                        state.refining -> "${state.refineFrame}/${state.refineTotal}"
                        state.stripLost -> stripText(R.string.calib_strip_lost, R.string.calib_strip_lost_usb)
                        state.holdStill -> stringResource(R.string.identify_hold_still)
                        state.frame == 0 && state.retakes == 0 -> stringResource(R.string.calib_getting_ready)
                        else -> stringResource(R.string.walk_capturing, state.frame, state.totalFrames)
                    },
                    problem = !state.refining && (state.stripLost || state.holdStill),
                    onCancel = onCancelCapture,
                ) else CornerGuides()
                Box(Modifier.align(Alignment.TopStart).padding(8.dp)) { StabilityChip(state.stability, onShake) }
            }
        },
        buttons = {
            val full = Modifier.weight(1f).heightIn(min = 48.dp)
            when {
                state.step == CalibrationStep.FRAME -> Button(onClick = onStart, modifier = full) { Text(stringResource(R.string.calib_step_capture)) }
                running -> OutlinedButton(onClick = onCancelCapture, modifier = full) { Text(stringResource(R.string.action_cancel)) }
                state.aborted != null -> Button(onClick = onRetry, modifier = full) { Text(stringResource(R.string.action_try_again)) }
                state.step == CalibrationStep.CHECK && result != null -> {
                    // what the scan made: one strip placed in the saved map, or the whole map
                    val map = if (state.merge != null) state.merge.map else result.map
                    if (map == null) Button(onClick = onRetry, modifier = full) { Text(stringResource(R.string.action_try_again)) }
                    else {
                        OutlinedButton(onClick = onRetry, modifier = full) { Text(stringResource(R.string.action_try_again), maxLines = 1) }
                        Button(onClick = { onSave(map) }, modifier = full) { Text(stringResource(R.string.calib_save_map), maxLines = 1) }
                    }
                }
            }
        },
    ) {
        when (state.step) {
            CalibrationStep.FRAME -> FramePanel(state, demo, only, targets, onOnly, onDetection)
            CalibrationStep.CAPTURE -> CapturePanel(state)
            CalibrationStep.CHECK -> CheckPanel(state, onSave, onLookAgain)
        }
    }
}

private fun part(n: Int, of: Int): Float = if (of == 0) 0f else n.toFloat() / of

@Composable
private fun FramePanel(
    state: CalibrationUiState,
    demo: Boolean,
    only: RecalibrationTarget?,
    targets: List<RecalibrationTarget>,
    onOnly: (Int?) -> Unit,
    onDetection: (ExperimentalDetection) -> Unit,
) {
    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (targets.isNotEmpty()) ScanChoice(
        options = listOf<Pair<Int?, String>>(null to stringResource(R.string.scan_all)) +
            targets.map { it.device to stringResource(if (it.inMap) R.string.room_only_strip else R.string.calib_add_strip, it.label) },
        selected = only?.device,
        onSelect = onOnly,
    )
    val help = stringResource(if (demo) R.string.calib_demo_help else R.string.calib_frame_help)
    if (only == null) ScanTask(stringResource(R.string.calib_fit_all), help)
    else ScanTask(
        stringResource(R.string.calib_fit_one, only.label),
        listOf(
            stringResource(if (only.inMap) R.string.calib_only_changes else R.string.calib_not_in_map, only.label),
            stringResource(R.string.calib_others_place), help,
        ).joinToString(" "),
    )
    state.motionNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Amber) }
    ScanFold(stringResource(R.string.scan_advanced)) { ExperimentalDetectionSettings(state.detection, onDetection) }
    if (state.error != null) state.details?.let { ScanDetails(it) }
}

@Composable
private fun CapturePanel(state: CalibrationUiState) {
    val aborted = state.aborted
    if (aborted != null) {
        Text(stringResource(R.string.calib_stopped), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
        Text(
            when (state.abortReason) {
                CaptureAbort.SHAKING -> stringResource(R.string.calib_abort_shaking)
                CaptureAbort.DRIFT, CaptureAbort.ROTATION -> stringResource(R.string.calib_abort_drift)
                CaptureAbort.STRIP_NOT_RESPONDING -> stripText(R.string.calib_abort_strip, R.string.calib_abort_strip_usb)
                null -> aborted
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        ScanDetails(listOfNotNull(aborted, state.details).joinToString("\n"))
        return
    }
    when {
        state.captured -> ScanTask(stringResource(R.string.calib_all_taken), stringResource(R.string.calib_working))
        state.refining -> ScanTask(stringResource(R.string.calib_keep_still), stringResource(R.string.calib_refine_help))
        state.stripLost -> ScanTask(stripText(R.string.calib_strip_lost, R.string.calib_strip_lost_usb), stringResource(R.string.calib_strip_lost_help))
        else -> {
            ScanTask(stringResource(R.string.calib_keep_still), stringResource(R.string.calib_moved_help))
            if (state.retakes > 0) Text(
                pluralStringResource(R.plurals.calib_retakes, state.retakes, state.retakes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The captured reference photo, dimmed, with a spinner: the camera is off now. */
@Composable
private fun AnalysingView(reference: GrayImage) {
    val bitmap = remember(reference) { reference.toBitmap(dim = 0.35f) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(color = Amber)
            Text(stringResource(R.string.calib_analysing), style = MaterialTheme.typography.titleMedium, color = Color.White)
        }
    }
}

@Composable
private fun CheckPanel(state: CalibrationUiState, onSave: (de.soerface.raumlicht.calibration.LedMap) -> Unit, onLookAgain: (() -> Unit)?) {
    val result = state.result ?: return
    val map = result.map
    val merge = state.merge
    val merged = merge?.map
    if (map == null || merge != null && merged == null) {
        Text(stringResource(if (map == null) R.string.calib_failed else R.string.calib_merge_failed), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
        Text(
            if (map == null) when (result.failure?.reason) {
                de.soerface.raumlicht.calibration.FailureReason.MOTION -> stringResource(R.string.calib_fail_motion)
                de.soerface.raumlicht.calibration.FailureReason.NOT_ENOUGH_LEDS -> stringResource(R.string.calib_fail_leds, result.stats.found, result.stats.ledCount)
                null -> ""
            } else when (merge?.failureKind) {
                MapMerge.Failure.STRIP_NOT_SEEN -> stringResource(R.string.calib_merge_not_seen)
                MapMerge.Failure.TOO_FEW_ANCHORS -> stringResource(R.string.calib_merge_few_anchors, merge.anchors, MapMerge.MIN_ANCHORS_SIMILARITY)
                MapMerge.Failure.MOVED -> stringResource(R.string.calib_merge_moved)
                null -> merge?.failure ?: ""
            },
            style = MaterialTheme.typography.bodyMedium,
        )
    } else {
        // the verdict, on the map as it will be saved
        val saved = merged ?: map
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QualityBadge(saved.quality())
            Text(stringResource(R.string.calib_found, saved.foundCount, saved.ledCount), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        }
        if (merge != null) ScanTask(
            stringResource(R.string.calib_merged),
            stringResource(R.string.calib_merged_text, merge.targetFound, merge.inliers, "%.1f".format(merge.rmsPx)) +
                if (merge.model == MapMerge.Model.SIMILARITY) " " + stringResource(R.string.calib_merged_approx) else "",
        ) else ScanTask(
            stringResource(R.string.scan_check_order),
            listOfNotNull(stringResource(R.string.calib_filled), if (map.estimatedCount > 0) stringResource(R.string.calib_hollow, map.estimatedCount) else null).joinToString(" "),
        )
        val notes = listOfNotNull(
            if (result.stats.saturation > 0.4f) stringResource(R.string.calib_overexposed) else null,
            result.stats.refineTried?.takeIf { it > 0 }?.let { tried -> stringResource(R.string.calib_second_look, result.stats.recovered, tried) },
            result.stats.relocated.takeIf { it > 0 }?.let { n -> pluralStringResource(R.plurals.calib_relocated, n, n) },
            state.refine?.issueShown?.let { issue -> lookIssueText(issue) }?.let { stringResource(R.string.calib_second_look_failed, it) },
        )
        if (notes.isNotEmpty()) Text(notes.joinToString(" "), style = MaterialTheme.typography.bodyMedium, color = Amber)
    }
    onLookAgain?.let {
        OutlinedButton(onClick = it, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.calib_look_again)) }
    }
    // one strip was scanned, but the picture shows the others too
    if (merge != null && map != null && map.foundCount > 0) {
        TextButton(onClick = { onSave(map) }) { Text(stringResource(R.string.calib_save_whole)) }
    }
    state.details?.let { ScanDetails(it) }
}

/** Why "Look again for missed LEDs" added nothing, in the app's language; null if not worth saying. */
@Composable
private fun lookIssueText(issue: de.soerface.raumlicht.calibration.RefineIssue): String? = when (issue) {
    de.soerface.raumlicht.calibration.RefineIssue.NOTHING_MISSED -> null
    de.soerface.raumlicht.calibration.RefineIssue.CAPTURE_FAILED -> stringResource(R.string.calib_look_capture_failed)
    de.soerface.raumlicht.calibration.RefineIssue.NOTHING_TO_LOOK_FOR -> stringResource(R.string.calib_look_nothing_to_do)
    de.soerface.raumlicht.calibration.RefineIssue.STRIP_DID_NOT_SWITCH -> de.soerface.raumlicht.ui.common.stripText(R.string.calib_look_no_switch, R.string.calib_look_no_switch_usb)
    de.soerface.raumlicht.calibration.RefineIssue.MOVED -> stringResource(R.string.calib_look_moved)
    de.soerface.raumlicht.calibration.RefineIssue.TOO_FAR -> stringResource(R.string.calib_look_too_far)
    de.soerface.raumlicht.calibration.RefineIssue.TOO_NEAR -> stringResource(R.string.calib_look_too_near)
    de.soerface.raumlicht.calibration.RefineIssue.NONE_SEEN -> stringResource(R.string.calib_look_none_seen)
    de.soerface.raumlicht.calibration.RefineIssue.FAILED -> stringResource(R.string.calib_look_failed)
}

/** How long the camera runs again before "Look again" locks its exposure. */
private const val LOOK_AGAIN_SETTLE_MILLIS = 800L

/**
 * The experimental detection (2D and 3D): one switch, off by default (then the capture is the
 * default one); when on, its two parts can be switched separately.
 */
@Composable
fun ExperimentalDetectionSettings(detection: ExperimentalDetection, onChange: (ExperimentalDetection) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.calib_experimental),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).clickable { onChange(detection.copy(enabled = !detection.enabled)) },
            )
            androidx.compose.material3.Switch(checked = detection.enabled, onCheckedChange = { onChange(detection.copy(enabled = it)) })
        }
        if (detection.enabled) {
            @Composable
            fun Option(label: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
                Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(checked = checked, onCheckedChange = onToggle)
                    Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).clickable { onToggle(!checked) })
                }
            }
            Option(stringResource(R.string.calib_color_patterns), detection.colorPatterns) { onChange(detection.copy(colorPatterns = it)) }
            Option(stringResource(R.string.calib_look_again), detection.refineMissing) { onChange(detection.copy(refineMissing = it)) }
        }
    }
}

/** The reference frame, dimmed, with every LED drawn in a hue running along the strip. */
@Composable
private fun CheckView(result: CalibrationResult) {
    val bitmap = remember(result) { result.reference.toBitmap(dim = 0.45f) }
    Box(Modifier.aspectRatio(result.reference.width.toFloat() / result.reference.height)) {
        Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        Canvas(Modifier.fillMaxSize()) { drawLeds(result) }
    }
}

private fun DrawScope.drawLeds(result: CalibrationResult) {
    val ref = result.reference
    val sx = size.width / ref.width
    val sy = size.height / ref.height
    val spacing = result.stats.medianSpacingPx.takeIf { it > 0f } ?: 6f
    val r = (spacing * sx * 0.38f).coerceIn(2.5f, 14f)
    val n = result.leds.size
    for (led in result.leds) {
        val color = hueColor(led.index, n)
        val c = Offset((led.x + 0.5f) * sx, (led.y + 0.5f) * sy)
        if (led.estimated) {
            drawCircle(color, radius = r, center = c, style = Stroke(width = 1.5.dp.toPx()))
        } else {
            drawCircle(Color.Black.copy(alpha = 0.5f), radius = r * 1.25f, center = c)
            drawCircle(color, radius = r, center = c)
        }
    }
}

/** Hue from red (index 0) around the color wheel to violet (last index). */
fun hueColor(index: Int, count: Int): Color =
    Color.hsv(300f * index / (count - 1).coerceAtLeast(1), 0.85f, 1f)

/** Grayscale image to a bitmap; [dim] scales the brightness. */
fun GrayImage.toBitmap(dim: Float = 1f): ImageBitmap {
    val px = IntArray(width * height)
    for (i in px.indices) {
        val v = (data[i] * dim).toInt().coerceIn(0, 255)
        px[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
    }
    return Bitmap.createBitmap(px, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
}
