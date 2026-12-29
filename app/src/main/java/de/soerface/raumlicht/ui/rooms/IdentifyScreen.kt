package de.soerface.raumlicht.ui.rooms

import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import de.soerface.raumlicht.ui.theme.RlIcons
import de.soerface.raumlicht.R
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.soerface.raumlicht.calibration.IdentifiedDevice
import de.soerface.raumlicht.calibration.IdentifyResult
import de.soerface.raumlicht.ui.calibration.CameraCapture
import de.soerface.raumlicht.ui.calibration.CameraPermissionGate
import de.soerface.raumlicht.ui.calibration.hueColor
import de.soerface.raumlicht.ui.calibration.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * "Which one is that?": point the camera at the strips, all [candidates] blink a code of their
 * own at once, and the picture shows which is where. [actions] are offered per visible device
 * (add it, rename it, open it alone, …).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IdentifyRoute(
    candidates: List<IdentifyCandidate>,
    onBack: () -> Unit,
    actions: @Composable RowScope.(IdentifyCandidate) -> Unit,
) {
    val vm: IdentifyViewModel = viewModel()
    vm.setup(candidates, LocalContext.current)
    val state by vm.state.collectAsStateWithLifecycle()
    val back = {
        vm.release()
        onBack()
    }
    BackHandler(onBack = back)
    DisposableEffect(Unit) { onDispose { vm.release() } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.identify_title))
                        Text(
                            pluralStringResource(R.plurals.strips_count, vm.candidates.size, vm.candidates.size) + if (vm.demo) " · " + stringResource(R.string.demo) else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = { IconButton(onClick = back) { Icon(RlIcons.Back, contentDescription = stringResource(R.string.action_back)) } },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            if (vm.candidates.isEmpty()) {
                Text(state.error ?: stringResource(if (state.noLedCount) R.string.identify_no_led_count else R.string.identify_nothing), Modifier.padding(24.dp))
                return@Box
            }
            if (state.phase == IdentifyPhase.RESULT) {
                ResultView(vm.candidates, state, onRetry = vm::retry, actions = actions)
                return@Box
            }
            val demo = vm.demoCamera
            if (demo != null) {
                var preview by remember { mutableStateOf<ImageBitmap?>(null) }
                LaunchedEffect(demo) {
                    while (isActive) {
                        preview = withContext(Dispatchers.Default) { demo.previewFrame().image.toBitmap() }
                        delay(70)
                    }
                }
                CaptureView(state, onStart = { vm.start(demo.source) }) {
                    preview?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                }
            } else {
                CameraPermissionGate(onBack = back) {
                    val context = LocalContext.current
                    val resources = androidx.compose.ui.platform.LocalResources.current
                    val owner = LocalLifecycleOwner.current
                    val capture = remember { CameraCapture(context.applicationContext) }
                    val previewView = remember {
                        PreviewView(context).apply {
                            scaleType = PreviewView.ScaleType.FIT_CENTER
                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        }
                    }
                    var cameraError by remember { mutableStateOf<String?>(null) }
                    LaunchedEffect(capture) {
                        try {
                            capture.bind(owner, previewView.surfaceProvider)
                        } catch (e: Exception) {
                            cameraError = resources.getString(R.string.camera_unavailable, e.message ?: e.toString())
                        }
                    }
                    DisposableEffect(capture) { onDispose { capture.close() } }
                    CaptureView(
                        if (cameraError != null) state.copy(error = cameraError) else state,
                        onStart = {
                            vm.start(
                                capture.source,
                                prepare = { capture.lock() },
                                finish = { capture.unlock() },
                            )
                        },
                    ) { AndroidView({ previewView }, Modifier.fillMaxSize()) }
                }
            }
        }
    }
}

@Composable
private fun CaptureView(state: IdentifyUiState, onStart: () -> Unit, camera: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black)) { camera() }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.phase == IdentifyPhase.CAPTURING) {
                val p = state.progress
                LinearProgressIndicator(
                    progress = { if (p != null && state.totalFrames > 0) p.frame.toFloat() / state.totalFrames else 0f },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    if (p?.holdStill == true) stringResource(R.string.identify_hold_still) else stringResource(R.string.identify_blinking),
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Text(
                    stringResource(R.string.identify_intro),
                    style = MaterialTheme.typography.bodyMedium,
                )
                state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(onClick = onStart, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.identify_start)) }
            }
        }
    }
}

@Composable
private fun ResultView(
    candidates: List<IdentifyCandidate>,
    state: IdentifyUiState,
    onRetry: () -> Unit,
    actions: @Composable RowScope.(IdentifyCandidate) -> Unit,
) {
    val result = state.result
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (result?.reference != null && result.visible.isNotEmpty()) ResultPicture(result, candidates.size)
        state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (result != null && result.success) {
            Text(
                when (result.visible.size) {
                    0 -> stringResource(R.string.identify_none)
                    candidates.size -> stringResource(R.string.identify_all)
                    else -> stringResource(R.string.identify_some, result.visible.size, candidates.size)
                },
                style = MaterialTheme.typography.titleMedium,
            )
            for ((n, v) in result.visible.sortedBy { it.x }.withIndex()) {
                val c = candidates[v.device]
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(14.dp).background(hueColor(v.device, candidates.size), CircleShape))
                    Column(Modifier.weight(1f)) {
                        Text(c.label, fontWeight = FontWeight.Medium)
                        Text(
                            "${position(v)} · ${c.host} · " + stringResource(R.string.leds_count, c.ledCount),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    actions(c)
                }
            }
            if (result.notSeen.isNotEmpty()) {
                Text(
                    stringResource(R.string.identify_not_seen, result.notSeen.joinToString { candidates[it].label }),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        OutlinedButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_try_again)) }
        if (result != null) {
            Text(
                stringResource(R.string.identify_frames, result.frames),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Rough place in the picture, for the list ("left, top"). */
@Composable
private fun position(v: IdentifiedDevice): String {
    val h = when {
        v.x < 0.33f -> stringResource(R.string.pos_left)
        v.x > 0.67f -> stringResource(R.string.pos_right)
        else -> stringResource(R.string.pos_centre)
    }
    val vert = when {
        v.y < 0.33f -> stringResource(R.string.pos_top)
        v.y > 0.67f -> stringResource(R.string.pos_bottom)
        else -> null
    }
    return if (vert == null) h else stringResource(R.string.pos_combined, vert, h)
}

@Composable
private fun ResultPicture(result: IdentifyResult, count: Int) {
    val ref = result.reference ?: return
    val bitmap = remember(result) { ref.toBitmap(dim = 0.6f) }
    Box(Modifier.fillMaxWidth().aspectRatio(ref.width.toFloat() / ref.height)) {
        Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        Canvas(Modifier.fillMaxSize()) {
            for (v in result.visible) {
                val color = hueColor(v.device, count)
                val tl = Offset(v.left * size.width, v.top * size.height)
                drawRect(color, tl, Size((v.right - v.left) * size.width, (v.bottom - v.top) * size.height), style = Stroke(2.dp.toPx()))
                val c = Offset(v.x * size.width, v.y * size.height)
                drawCircle(Color.Black.copy(alpha = 0.6f), 9.dp.toPx(), c)
                drawCircle(color, 6.dp.toPx(), c)
            }
        }
    }
}

/**
 * The identify screen with its candidates and actions: from the finder (every found device;
 * "Add" adds to [roomId] or a new room), else the room's devices ("Rename", "Open alone").
 */
@Composable
fun IdentifyDestination(
    roomId: String?,
    fromFinder: Boolean,
    roomsViewModel: RoomsViewModel,
    deviceViewModel: de.soerface.raumlicht.ui.DeviceViewModel,
    onBack: () -> Unit,
) {
    val data by roomsViewModel.rooms.collectAsStateWithLifecycle()
    val busy by roomsViewModel.busy.collectAsStateWithLifecycle()
    val message by roomsViewModel.message.collectAsStateWithLifecycle()
    // the room's own session would keep sending its frames: pause it while identifying
    DisposableEffect(Unit) {
        deviceViewModel.pauseStreaming()
        onDispose { deviceViewModel.endCalibration() }
    }
    if (fromFinder) {
        val finder by roomsViewModel.finderState.collectAsStateWithLifecycle()
        val candidates = remember {
            finder.found.map { f ->
                IdentifyCandidate(f.key, f.info.name.ifBlank { f.host }, f.host, f.info.leds.count, f.info.leds.rgbw, info = f.info)
            }
        }
        var target by remember { mutableStateOf(roomId) }
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                IdentifyRoute(candidates, onBack) { c ->
                    val f = finder.found.firstOrNull { it.key == c.key }
                    val saved = f?.let { roomsViewModel.savedAs(data, it) }
                    if (saved != null) {
                        Text(stringResource(R.string.finder_in_room, roomLabel(saved.first, data?.rooms?.indexOf(saved.first) ?: 0)), style = MaterialTheme.typography.labelSmall)
                    } else {
                        TextButton(onClick = { roomsViewModel.addDevice(target, c.host, c.info) { id -> if (target == null) target = id } }, enabled = !busy) { Text(stringResource(R.string.action_add)) }
                    }
                }
            }
            message?.let { Text(it.text, Modifier.padding(16.dp), color = if (it.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    } else {
        val room = data?.room(roomId ?: "") ?: roomsViewModel.room(roomId)
        if (room == null) {
            LaunchedEffect(Unit) { onBack() }
            return
        }
        val candidates = remember(room.id) {
            room.devices.map { d ->
                IdentifyCandidate(
                    d.id, d.label, d.address, d.ledCount, d.rgbw, simulated = d.simulated, usbMac = if (d.usb) d.mac ?: d.id else null,
                    device = d, taken = data?.macsExcept(d.id).orEmpty(),
                )
            }
        }
        var renaming by remember { mutableStateOf<String?>(null) }
        IdentifyRoute(candidates, onBack) { c ->
            if (!room.demo) TextButton(onClick = { renaming = c.key }) { Text(stringResource(R.string.action_rename)) }
            if (room.devices.size > 1) {
                TextButton(onClick = { deviceViewModel.openRoom(room.id, c.key) }) { Text(stringResource(R.string.identify_open_alone)) }
            }
        }
        renaming?.let { id ->
            val d = room.devices.firstOrNull { it.id == id }
            if (d != null) {
                NameDialog(
                    title = stringResource(R.string.roomsetup_rename_strip),
                    initial = d.name,
                    hint = d.wledName ?: d.address,
                    onDismiss = { renaming = null },
                    onConfirm = { name -> roomsViewModel.renameDevice(d.id, name); renaming = null },
                )
            }
        }
    }
}
