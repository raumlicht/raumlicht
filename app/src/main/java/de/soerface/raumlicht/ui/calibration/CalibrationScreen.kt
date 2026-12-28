package de.soerface.raumlicht.ui.calibration

import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import de.soerface.raumlicht.ui.theme.RlIcons
import de.soerface.raumlicht.R
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.Button
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.ui.map.quality
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.soerface.raumlicht.calibration.CalibrationResult
import de.soerface.raumlicht.calibration.ExperimentalDetection
import de.soerface.raumlicht.calibration.GrayImage
import de.soerface.raumlicht.calibration.Stability
import de.soerface.raumlicht.calibration.MotionMonitor
import de.soerface.raumlicht.calibration.sim.DemoCamera
import de.soerface.raumlicht.ui.DeviceViewModel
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
    val back = {
        vm.cancel()
        onDone(false)
    }
    BackHandler(onBack = back)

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
            onBack = back,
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
        CameraPermissionGate(onBack = back) {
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
                onBack = back,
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

/** Asks for the camera permission, with a rationale, before showing [content]. */
@Composable
internal fun CameraPermissionGate(onBack: () -> Unit, content: @Composable () -> Unit) {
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
    CalibrationScaffold(onBack = onBack) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CalibrationScaffold(onBack: () -> Unit, content: @Composable () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.calib_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(RlIcons.Back, contentDescription = stringResource(R.string.action_back)) } },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) { content() }
    }
}

@Composable
fun CalibrationScreen(
    state: CalibrationUiState,
    demo: Boolean,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onRetry: () -> Unit,
    onSave: (de.soerface.raumlicht.calibration.LedMap) -> Unit,
    /** Check step: look again for the missed LEDs by hand (experimental detection), null: not offered. */
    onLookAgain: (() -> Unit)? = null,
    onShake: (() -> Unit)? = null,
    onDetection: ((ExperimentalDetection) -> Unit)? = null,
    /** Strips that can be recalibrated alone (a room with a saved map), else empty. */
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
    CalibrationScaffold(onBack = onBack) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StepIndicator(state.step)
            val result = state.result
            val refAspect = result?.reference?.let { it.width.toFloat() / it.height } ?: 3f / 4f
            FixedPreviewLayout(
                aspect = refAspect,
                preview = {
                    val reference = state.reference
                    if (state.step == CalibrationStep.CHECK && result != null) {
                        CheckView(result)
                    } else if (state.captured && reference != null) {
                        AnalysingView(reference)
                    } else {
                        camera()
                        CornerGuides(active = state.step == CalibrationStep.CAPTURE)
                    }
                },
            ) {
                when (state.step) {
                    CalibrationStep.FRAME -> FramePanel(state, demo, onStart, onShake, onDetection, targets, onOnly)
                    CalibrationStep.CAPTURE -> CapturePanel(state, onRetry, onShake)
                    CalibrationStep.CHECK -> CheckPanel(state, onRetry, onSave, onLookAgain)
                }
            }
        }
    }
}

/**
 * The camera preview (or the photo, or the result) at one size through the whole flow (issue #7:
 * it used to take whatever height the text and buttons below left, so it changed size with every
 * step and status line): [PREVIEW_HEIGHT_FRACTION] of the height (less if the width does not
 * allow it), [aspect] width / height; [content] below it scrolls if it does not fit.
 */
@Composable
fun ColumnScope.FixedPreviewLayout(
    aspect: Float,
    preview: @Composable BoxScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        val height = minOf(maxHeight * PREVIEW_HEIGHT_FRACTION, maxWidth / aspect)
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier
                    .height(height)
                    .width(height * aspect)
                    .align(Alignment.CenterHorizontally)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black),
                content = preview,
            )
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
        }
    }
}

/** The preview's share of the height below the title (the rest: status, help, buttons; they scroll). */
const val PREVIEW_HEIGHT_FRACTION = 0.5f

@Composable
private fun StepIndicator(step: CalibrationStep) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(stringResource(R.string.calib_step_frame), stringResource(R.string.calib_step_capture), stringResource(R.string.calib_step_check)).forEachIndexed { i, label ->
            val active = i == step.ordinal
            val done = i < step.ordinal
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (active || done) Amber else MaterialTheme.colorScheme.outline),
            )
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = if (active) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FramePanel(
    state: CalibrationUiState,
    demo: Boolean,
    onStart: () -> Unit,
    onShake: (() -> Unit)?,
    onDetection: ((ExperimentalDetection) -> Unit)?,
    targets: List<RecalibrationTarget>,
    onOnly: (Int?) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val only = targets.firstOrNull { it.device == state.only }
        if (targets.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = only == null, onClick = { onOnly(null) }, label = { Text(stringResource(R.string.calib_whole_room)) })
                for (t in targets) {
                    FilterChip(
                        selected = only == t,
                        onClick = { onOnly(t.device) },
                        label = { Text(stringResource(if (t.inMap) R.string.room_only_strip else R.string.calib_add_strip, t.label)) },
                    )
                }
            }
        }
        Text(
            if (only == null) stringResource(R.string.calib_fit_all)
            else stringResource(R.string.calib_fit_one, only.label),
            style = MaterialTheme.typography.titleMedium,
        )
        if (only != null) {
            Text(
                stringResource(if (only.inMap) R.string.calib_only_changes else R.string.calib_not_in_map, only.label) + " " +
                    stringResource(R.string.calib_others_place),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            stringResource(if (demo) R.string.calib_demo_help else R.string.calib_frame_help),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        state.error?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
            state.details?.let { d -> DetailsToggle(d) }
        }
        state.motionNote?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = Amber)
        }
        onDetection?.let { ExperimentalDetectionSettings(state.detection, it) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            StabilityChip(state.stability, onShake)
            Spacer(Modifier.weight(1f))
            Button(onClick = onStart) { Text(stringResource(R.string.calib_start_capture)) }
        }
    }
}

@Composable
private fun CapturePanel(state: CalibrationUiState, onRetry: () -> Unit, onShake: (() -> Unit)?) {
    val aborted = state.aborted
    if (aborted != null) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.calib_stopped), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
            Text(
                when (state.abortReason) {
                    de.soerface.raumlicht.calibration.CaptureAbort.SHAKING -> stringResource(R.string.calib_abort_shaking)
                    de.soerface.raumlicht.calibration.CaptureAbort.DRIFT, de.soerface.raumlicht.calibration.CaptureAbort.ROTATION -> stringResource(R.string.calib_abort_drift)
                    de.soerface.raumlicht.calibration.CaptureAbort.STRIP_NOT_RESPONDING -> de.soerface.raumlicht.ui.common.stripText(R.string.calib_abort_strip, R.string.calib_abort_strip_usb)
                    null -> aborted
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            DetailsToggle(listOfNotNull(aborted, state.details).joinToString("\n"))
            Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_try_again)) }
        }
        return
    }
    if (state.captured) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.calib_all_taken), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.calib_working),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    if (state.refining) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (state.refineTotal == 0) stringResource(R.string.calib_refine_checking) else stringResource(R.string.calib_refine_progress, state.refineFrame, state.refineTotal),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                StabilityChip(state.stability, onShake)
            }
            if (state.refineTotal == 0) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Amber)
            else LinearProgressIndicator(progress = { state.refineFrame.toFloat() / state.refineTotal }, modifier = Modifier.fillMaxWidth(), color = Amber)
            Text(
                stringResource(R.string.calib_refine_help),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (state.frame == 0 && state.retakes == 0) stringResource(R.string.calib_getting_ready) else stringResource(R.string.calib_frame_of, state.frame, state.totalFrames)) +
                    if (state.retakes > 0) " · " + pluralStringResource(R.plurals.calib_retakes, state.retakes, state.retakes) else "",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            StabilityChip(state.stability, onShake)
        }
        LinearProgressIndicator(
            progress = { if (state.totalFrames == 0) 0f else state.frame.toFloat() / state.totalFrames },
            modifier = Modifier.fillMaxWidth(),
            color = Amber,
        )
        if (state.stripLost) {
            Text(de.soerface.raumlicht.ui.common.stripText(R.string.calib_strip_lost, R.string.calib_strip_lost_usb), style = MaterialTheme.typography.titleMedium, color = MovingRed)
            Text(
                stringResource(R.string.calib_strip_lost_help),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (state.holdStill) {
            Text(stringResource(R.string.identify_hold_still), style = MaterialTheme.typography.titleMedium, color = MovingRed)
            Text(
                stringResource(R.string.calib_moved_help),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                stringResource(R.string.calib_keep_still),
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
        Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(color = Amber)
            Text(stringResource(R.string.calib_analysing), style = MaterialTheme.typography.titleMedium, color = Color.White)
        }
    }
}

@Composable
private fun CheckPanel(
    state: CalibrationUiState,
    onRetry: () -> Unit,
    onSave: (de.soerface.raumlicht.calibration.LedMap) -> Unit,
    onLookAgain: (() -> Unit)?,
) {
    val result = state.result ?: return
    val map = result.map
    val merge = state.merge
    if (merge != null && map != null) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val merged = merge.map
            if (merged != null) {
                Text(stringResource(R.string.calib_merged), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.calib_merged_text, merge.targetFound, merge.inliers, "%.1f".format(merge.rmsPx)) +
                        if (merge.model == de.soerface.raumlicht.calibration.MapMerge.Model.SIMILARITY) " " + stringResource(R.string.calib_merged_approx) else "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(stringResource(R.string.calib_merge_failed), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                Text(
                    when (merge.failureKind) {
                        de.soerface.raumlicht.calibration.MapMerge.Failure.STRIP_NOT_SEEN -> stringResource(R.string.calib_merge_not_seen)
                        de.soerface.raumlicht.calibration.MapMerge.Failure.TOO_FEW_ANCHORS ->
                            stringResource(R.string.calib_merge_few_anchors, merge.anchors, de.soerface.raumlicht.calibration.MapMerge.MIN_ANCHORS_SIMILARITY)
                        de.soerface.raumlicht.calibration.MapMerge.Failure.MOVED -> stringResource(R.string.calib_merge_moved)
                        null -> merge.failure ?: ""
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            LookAgainButton(onLookAgain)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onRetry, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.action_try_again)) }
                if (merged != null) Button(onClick = { onSave(merged) }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.action_save)) }
            }
            if (map.foundCount > 0) {
                TextButton(onClick = { onSave(map) }) { Text(stringResource(R.string.calib_save_whole)) }
            }
            state.details?.let { DetailsToggle(it) }
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (map != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.calib_found, map.foundCount, map.ledCount), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false))
                de.soerface.raumlicht.ui.map.QualityBadge(map.quality())
            }
            Text(
                listOfNotNull(
                    if (map.estimatedCount > 0) stringResource(R.string.calib_hollow, map.estimatedCount) else null,
                    stringResource(R.string.calib_filled),
                    if (result.stats.saturation > 0.4f) stringResource(R.string.calib_overexposed) else null,
                    result.stats.refineTried?.takeIf { it > 0 }?.let { tried -> stringResource(R.string.calib_second_look, result.stats.recovered, tried) },
                    result.stats.relocated.takeIf { it > 0 }?.let { n -> pluralStringResource(R.plurals.calib_relocated, n, n) },
                    state.refine?.issueShown?.let { issue -> lookIssueText(issue) }?.let { stringResource(R.string.calib_second_look_failed, it) },
                ).joinToString(" "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(stringResource(R.string.calib_failed), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
            Text(
                when (result.failure?.reason) {
                    de.soerface.raumlicht.calibration.FailureReason.MOTION -> stringResource(R.string.calib_fail_motion)
                    de.soerface.raumlicht.calibration.FailureReason.NOT_ENOUGH_LEDS -> stringResource(R.string.calib_fail_leds, result.stats.found, result.stats.ledCount)
                    null -> ""
                },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        LookAgainButton(onLookAgain)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onRetry, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.action_try_again)) }
            Button(onClick = { map?.let(onSave) }, enabled = map != null, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.calib_save_map)) }
        }
        state.details?.let { DetailsToggle(it) }
    }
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
 * "Look again for missed LEDs" by hand (the single-LED look, [de.soerface.raumlicht.calibration.SingleLedLook],
 * which otherwise runs right after the capture when the experimental option is on; offered
 * whenever LEDs were missed): the camera starts again, so the phone should still point at the
 * strip from where it took the capture.
 */
@Composable
private fun LookAgainButton(onLookAgain: (() -> Unit)?) {
    if (onLookAgain == null) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = onLookAgain, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.calib_look_again)) }
        Text(
            stringResource(R.string.calib_look_again_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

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

/** A collapsed "Details" line with the capture diagnostics (timings, sensors) under it. */
@Composable
private fun DetailsToggle(details: String) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(
            stringResource(if (open) R.string.action_hide_details else R.string.action_details),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clickable { open = !open }.padding(vertical = 4.dp),
        )
        if (open) {
            SelectionContainer {
                Text(
                    details,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
                )
            }
        }
    }
}

private val MovingRed = Color(0xFFFF6B5E)

/** Steady / slight movement / moving. [onLongPress]: debug hook (demo mode: shake the camera). */
@Composable
private fun StabilityChip(stability: Stability, onLongPress: (() -> Unit)? = null) {
    val (label, color) = when (stability) {
        Stability.STEADY -> stringResource(R.string.stab_steady) to Color(0xFF6FCF7F)
        Stability.SLIGHT -> stringResource(R.string.stab_slight) to Amber
        Stability.MOVING -> stringResource(R.string.stab_moving) to MovingRed
    }
    val modifier = if (onLongPress == null) Modifier else Modifier.pointerInput(onLongPress) {
        detectTapGestures(onLongPress = { onLongPress() })
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Text(label, style = MaterialTheme.typography.labelLarge, color = color)
    }
}

/** Amber corner brackets over the camera image. */
@Composable
private fun CornerGuides(active: Boolean) {
    Canvas(Modifier.fillMaxSize()) {
        val inset = size.minDimension * 0.06f
        val len = size.minDimension * 0.12f
        val stroke = Stroke(width = 3.dp.toPx())
        val c = if (active) Amber else Amber.copy(alpha = 0.8f)
        fun corner(x: Float, y: Float, dx: Float, dy: Float) {
            drawLine(c, Offset(x, y), Offset(x + dx * len, y), stroke.width)
            drawLine(c, Offset(x, y), Offset(x, y + dy * len), stroke.width)
        }
        corner(inset, inset, 1f, 1f)
        corner(size.width - inset, inset, -1f, 1f)
        corner(inset, size.height - inset, 1f, -1f)
        corner(size.width - inset, size.height - inset, -1f, -1f)
    }
}

/** The reference frame, dimmed, with every LED drawn in a hue running along the strip. */
@Composable
private fun CheckView(result: CalibrationResult) {
    val bitmap = remember(result) { result.reference.toBitmap(dim = 0.45f) }
    Box(Modifier.fillMaxSize()) {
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
