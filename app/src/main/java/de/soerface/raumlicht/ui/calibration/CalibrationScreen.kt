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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
fun CalibrationRoute(deviceViewModel: DeviceViewModel, onDone: () -> Unit) {
    val deviceState by deviceViewModel.state.collectAsStateWithLifecycle()
    val session = deviceState.session
    if (session == null) {
        LaunchedEffect(Unit) { onDone() }
        return
    }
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
                    d, session.devices.firstOrNull { it.deviceId == id }?.label ?: "Strip ${d + 1}", a.range(d),
                    base?.second?.let { c -> a.range(d).all { c[it] } } ?: false,
                )
            },
        )
    }
    val save: (de.soerface.raumlicht.calibration.LedMap) -> Unit = { map ->
        val merged = state.merge?.map
        if (merged != null && map === merged) deviceViewModel.saveMap(map, keepPhoto = true)
        else deviceViewModel.saveMap(map, state.result?.reference)
        onDone()
    }
    val back = {
        vm.cancel()
        onDone()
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
            onLookAgain = { vm.lookAgain() }.takeIf { state.detection.enabled && vm.canLookAgain },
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
                    cameraError = "Camera unavailable: ${e.message}"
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
                    motionNote = if (sensorSilent) "The motion sensor sends no data (on GrapheneOS: allow the Sensors permission). Using the camera image only." else null,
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
                }.takeIf { state.detection.enabled && vm.canLookAgain },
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
            Text("Camera access", style = MaterialTheme.typography.headlineSmall)
            Text(
                "To learn where each LED is, the app watches the strip with the camera while it " +
                    "lights up different LEDs. The images are only analysed on this phone and are " +
                    "not stored or sent anywhere.",
            )
            if (denied) {
                Text(
                    "Camera access was denied. If Android no longer asks, enable it in the app settings.",
                    color = MaterialTheme.colorScheme.error,
                )
                OutlinedButton(onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                    )
                }) { Text("Open app settings") }
            }
            Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CalibrationScaffold(onBack: () -> Unit, content: @Composable () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Calibrate") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Back") } },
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
            Box(
                Modifier
                    .weight(1f, fill = false)
                    .aspectRatio(refAspect, matchHeightConstraintsFirst = true)
                    .align(Alignment.CenterHorizontally)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black),
            ) {
                val reference = state.reference
                if (state.step == CalibrationStep.CHECK && result != null) {
                    CheckView(result)
                } else if (state.captured && reference != null) {
                    AnalysingView(reference)
                } else {
                    camera()
                    CornerGuides(active = state.step == CalibrationStep.CAPTURE)
                }
            }
            when (state.step) {
                CalibrationStep.FRAME -> FramePanel(state, demo, onStart, onShake, onDetection, targets, onOnly)
                CalibrationStep.CAPTURE -> CapturePanel(state, onRetry, onShake)
                CalibrationStep.CHECK -> CheckPanel(state, onRetry, onSave, onLookAgain)
            }
        }
    }
}

@Composable
private fun StepIndicator(step: CalibrationStep) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf("Frame", "Capture", "Check").forEachIndexed { i, label ->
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
                FilterChip(selected = only == null, onClick = { onOnly(null) }, label = { Text("Whole room") })
                for (t in targets) {
                    FilterChip(
                        selected = only == t,
                        onClick = { onOnly(t.device) },
                        label = { Text(if (t.inMap) "Only ${t.label}" else "Add ${t.label}") },
                    )
                }
            }
        }
        Text(
            if (only == null) "Fit the whole strip inside the corners."
            else "Fit ${only.label} and part of another strip inside the corners.",
            style = MaterialTheme.typography.titleMedium,
        )
        if (only != null) {
            Text(
                (if (only.inMap) "Only ${only.label}'s place in the map changes. " else "${only.label} is not in the room's map yet. ") +
                    "The other strips' LEDs in the picture place it in the map; the more of them, the better.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            if (demo) "Demo mode: a virtual camera looks at the simulated strip. Long-press the stability indicator to shake it."
            else "Prop the phone up or hold it still. A dim room works best.",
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
            Button(onClick = onStart) { Text("Start") }
        }
    }
}

@Composable
private fun CapturePanel(state: CalibrationUiState, onRetry: () -> Unit, onShake: (() -> Unit)?) {
    val aborted = state.aborted
    if (aborted != null) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Capture stopped", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
            Text(aborted, style = MaterialTheme.typography.bodyMedium)
            state.details?.let { DetailsToggle(it) }
            Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text("Retry") }
        }
        return
    }
    if (state.captured) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("All pictures taken – you can put the phone down.", style = MaterialTheme.typography.titleMedium)
            Text(
                "Working out where each LED is. This takes a few seconds.",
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
                    if (state.refineTotal == 0) "Checking for missed LEDs…" else "Looking again for missed LEDs: ${state.refineFrame}/${state.refineTotal}",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                StabilityChip(state.stability, onShake)
            }
            if (state.refineTotal == 0) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Amber)
            else LinearProgressIndicator(progress = { state.refineFrame.toFloat() / state.refineTotal }, modifier = Modifier.fillMaxWidth(), color = Amber)
            Text(
                "Experimental: only the LEDs the camera missed blink now; a few found ones glow dim blue. Keep the camera still.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                buildString {
                    append(if (state.frame == 0 && state.retakes == 0) "Getting ready…" else "Frame ${state.frame}/${state.totalFrames}")
                    if (state.retakes > 0) append(" · ${state.retakes} re-take${if (state.retakes == 1) "" else "s"}")
                },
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
            Text("Lost connection to the strip – reconnecting…", style = MaterialTheme.typography.titleMedium, color = MovingRed)
            Text(
                "The strip stopped showing the patterns. Keep the phone where it is; the affected pictures are taken again once it responds.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (state.holdStill) {
            Text("Hold still…", style = MaterialTheme.typography.titleMedium, color = MovingRed)
            Text(
                "The camera moved while taking a picture. It is taken again once the phone is steady.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                "Keep the camera still while the strip blinks.",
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
            Text("Analysing…", style = MaterialTheme.typography.titleMedium, color = Color.White)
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
                Text("Strip placed into the room's map", style = MaterialTheme.typography.titleMedium)
                Text(
                    "${merge.targetFound} of its LEDs were found; ${merge.inliers} LEDs of the other strips placed it " +
                        "(they agree to %.1f px).".format(merge.rmsPx) +
                        if (merge.model == de.soerface.raumlicht.calibration.MapMerge.Model.SIMILARITY) " With so few of them the placement is approximate; more of the other strips in view make it exact." else "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text("Could not place the strip", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                Text(merge.failure ?: "", style = MaterialTheme.typography.bodyMedium)
            }
            LookAgainButton(onLookAgain)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onRetry, modifier = Modifier.weight(1f)) { Text("Retry") }
                if (merged != null) Button(onClick = { onSave(merged) }, modifier = Modifier.weight(1f)) { Text("Save") }
            }
            if (map.foundCount > 0) {
                TextButton(onClick = { onSave(map) }) { Text("Save this picture as the whole room's map instead") }
            }
            state.details?.let { DetailsToggle(it) }
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (map != null) {
            Text("${map.foundCount} of ${map.ledCount} LEDs found", style = MaterialTheme.typography.titleMedium)
            Text(
                buildString {
                    if (map.estimatedCount > 0) append(
                        "Hollow circles: ${map.estimatedCount} LEDs the camera did not see; their position " +
                            "is guessed from their neighbours (they are not broken). ",
                    )
                    append("Filled dots were seen. Colors run from LED 0 (red) along the strip; check they follow it.")
                    if (result.stats.saturation > 0.4f) append(" The LEDs look overexposed; a darker room may give a better map.")
                    result.stats.refineTried?.let { tried ->
                        append(" Experimental second look: ${result.stats.recovered} of the $tried missed LEDs found.")
                    }
                    state.refine?.takeIf { it.recovered == 0 && it.message != null }?.let { r ->
                        append(" Second look: ${r.message}.")
                    }
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text("Calibration failed", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
            Text(result.failure?.message ?: "", style = MaterialTheme.typography.bodyMedium)
        }
        LookAgainButton(onLookAgain)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onRetry, modifier = Modifier.weight(1f)) { Text("Retry") }
            Button(onClick = { map?.let(onSave) }, enabled = map != null, modifier = Modifier.weight(1f)) { Text("Save map") }
        }
        state.details?.let { DetailsToggle(it) }
    }
}

/** How long the camera runs again before "Look again" locks its exposure. */
private const val LOOK_AGAIN_SETTLE_MILLIS = 800L

/**
 * "Look again for missed LEDs" by hand (the experimental second look, which otherwise runs only
 * right after the capture when switched on): the camera starts again, so the phone should still
 * point at the strip from where it took the capture.
 */
@Composable
private fun LookAgainButton(onLookAgain: (() -> Unit)?) {
    if (onLookAgain == null) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = onLookAgain, modifier = Modifier.fillMaxWidth()) { Text("Look again for missed LEDs") }
        Text(
            "Experimental: point the phone at the strip again from where you captured it.",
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
                "Experimental detection",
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
            Option("Colour patterns (fewer frames)", detection.colorPatterns) { onChange(detection.copy(colorPatterns = it)) }
            Option("Look again for missed LEDs", detection.refineMissing) { onChange(detection.copy(refineMissing = it)) }
        }
    }
}

/** A collapsed "Details" line with the capture diagnostics (timings, sensors) under it. */
@Composable
private fun DetailsToggle(details: String) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(
            if (open) "Hide details" else "Details",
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
        Stability.STEADY -> "Steady" to Color(0xFF6FCF7F)
        Stability.SLIGHT -> "Slight movement" to Amber
        Stability.MOVING -> "Moving" to MovingRed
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
