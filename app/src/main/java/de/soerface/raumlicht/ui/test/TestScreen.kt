package de.soerface.raumlicht.ui.test

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.soerface.raumlicht.ui.DeviceUiState
import de.soerface.raumlicht.ui.DeviceViewModel
import de.soerface.raumlicht.ui.Session
import de.soerface.raumlicht.ui.map.LedMapView
import de.soerface.raumlicht.ui.rooms.DeviceRow
import de.soerface.raumlicht.ui.rooms.RoomViewBar
import de.soerface.raumlicht.ui.theme.RaumlichtTheme
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.sim.VirtualLayout

@Composable
fun TestRoute(
    viewModel: DeviceViewModel,
    onBack: () -> Unit,
    onCalibrate: () -> Unit,
    backLabel: String = "Close",
    on3D: (() -> Unit)? = null,
    /** "Recalibrate" (a map exists): the choice of 2D or 3D; default: the 2D calibration. */
    onRecalibrate: () -> Unit = onCalibrate,
    /** The 3D calibration walk; default: [on3D]. */
    onCalibrate3D: (() -> Unit)? = on3D,
    onRoom: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val preview by viewModel.preview.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)
    TestScreen(
        state = state,
        preview = preview,
        onBack = onBack,
        onToggle = viewModel::setOn,
        onPattern = viewModel::setPattern,
        onCalibrate = onCalibrate,
        backLabel = backLabel,
        on3D = on3D,
        onRecalibrate = onRecalibrate,
        onCalibrate3D = onCalibrate3D,
        onRoom = onRoom,
        onView = { solo -> state.session?.let { viewModel.openRoom(it.roomId, solo) } },
        onBlink = viewModel::blink,
        canCalibrate = viewModel.canCalibrate,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TestScreen(
    state: DeviceUiState,
    preview: LedFrame?,
    onBack: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onPattern: (TestPattern?) -> Unit,
    onCalibrate: () -> Unit,
    backLabel: String = "Close",
    on3D: (() -> Unit)? = null,
    /** "Recalibrate" (a map exists): the choice of 2D or 3D; default: the 2D calibration. */
    onRecalibrate: () -> Unit = onCalibrate,
    /** The 3D calibration walk; default: [on3D]. */
    onCalibrate3D: (() -> Unit)? = on3D,
    onRoom: (() -> Unit)? = null,
    onView: (String?) -> Unit = {},
    onBlink: (String) -> Unit = {},
    canCalibrate: Boolean = true,
) {
    val session = state.session
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        (if (session != null && (session.devices.size > 1 || session.soloDeviceId != null)) session.label else null)
                            ?: session?.info?.name?.ifEmpty { null } ?: "LED test",
                    )
                },
                actions = { TextButton(onClick = onBack) { Text(backLabel) } },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (session == null) {
                Text("Not connected")
                return@Column
            }
            if (session.roomDevices.size > 1 || session.offline.isNotEmpty()) {
                RoomViewBar(session = session, roomDevices = session.roomDevices, onSelect = onView, onRetry = { onView(session.soloDeviceId) })
            }
            DeviceCard(session = session, onToggle = onToggle, blinking = state.blinking, onBlink = onBlink, onRoom = onRoom)

            val map = state.ledMap
            if (map != null) {
                Text("Map", style = MaterialTheme.typography.titleMedium)
                LedMapView(map, preview)
                Text(
                    "${map.foundCount} of ${map.ledCount} LEDs located" +
                        (if (map.estimatedCount > 0) ", ${map.estimatedCount} estimated (rings)" else "") +
                        ". Colors are live.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (canCalibrate) OutlinedButton(onClick = onRecalibrate) { Text("Recalibrate") }
                    if (state.ledMap3D != null) on3D?.let { OutlinedButton(onClick = it) { Text("3D map") } }
                    onCalibrate3D?.let { OutlinedButton(onClick = it) { Text("3D calibration") } }
                }
            } else if (!canCalibrate) {
                Text(
                    "This strip has no position in the room's map yet. Calibrate the room with all strips (\"All strips\").",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (session.devices.size > 1) "Map the strips" else "Map the strip", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (session.devices.size > 1) "Point the camera so that it sees all strips of the room; the app blinks the LEDs of all of them to learn where each one is."
                            else "Point the camera at the strip; the app blinks the LEDs to learn where each one is.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onCalibrate) { Text("Calibrate") }
                            onCalibrate3D?.let { OutlinedButton(onClick = it) { Text("3D calibration") } }
                        }
                    }
                }
            }

            Text("Strip", style = MaterialTheme.typography.titleMedium)
            StripPreview(preview)
            Text(
                if (session.demo) "What the simulated LEDs show right now"
                else "What the app last sent",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text("Test patterns", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TestPattern.entries.forEach { p ->
                    FilterChip(
                        selected = state.pattern == p,
                        onClick = { onPattern(p) },
                        label = { Text(p.label) },
                    )
                }
            }
            OutlinedButton(onClick = { onPattern(null) }, enabled = state.pattern != null) {
                Text("Stop streaming")
            }
            Text(
                "Patterns are streamed live (DDP). After stopping, WLED returns to its own effect " +
                    "within a few seconds.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            session.layout?.let { layout ->
                Text("Simulated strip layout", style = MaterialTheme.typography.titleMedium)
                LayoutPreview(layout, preview)
                Text(
                    "${layout.shape.label}, ${layout.size} LEDs, " +
                        "%.0f × %.0f cm: the ground truth the calibration should find.".format(layout.width, layout.height),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DeviceCard(session: Session, onToggle: (Boolean) -> Unit, blinking: String?, onBlink: (String) -> Unit, onRoom: (() -> Unit)?) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (session.devices.size <= 1 && session.soloDeviceId == null) {
                Text(session.info.name.ifEmpty { "WLED" }, style = MaterialTheme.typography.titleLarge)
                Text(if (session.demo) "Simulated device, no hardware" else session.devices.firstOrNull()?.host ?: session.label)
                Text("${session.info.leds.count} LEDs${if (session.devices.firstOrNull()?.rgbw == true) " (RGBW)" else ""} · WLED ${session.info.ver}")
            } else {
                Text(session.label, style = MaterialTheme.typography.titleLarge)
                Text("${session.devices.size} strip${if (session.devices.size == 1) "" else "s"} · ${session.addressing.total} LEDs")
            }
            if (session.devices.size > 1 || session.soloDeviceId != null || session.devices.any { it.online == false }) {
                session.devices.forEach { d ->
                    DeviceRow(d, highlight = blinking == d.deviceId) {
                        TextButton(onClick = { onBlink(d.deviceId) }, enabled = blinking == null && d.ledCount > 0) { Text("Blink") }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Power", modifier = Modifier.weight(1f))
                Switch(checked = session.on == true, onCheckedChange = onToggle, enabled = session.on != null)
            }
            onRoom?.let { TextButton(onClick = it) { Text("Strips & room") } }
        }
    }
}

private fun ledColor(rgb: Int) = Color(0xFF000000.toInt() or rgb)

/** All LEDs in strip order, as one row of colored cells. */
@Composable
fun StripPreview(frame: LedFrame?, modifier: Modifier = Modifier) {
    Canvas(
        modifier
            .fillMaxWidth()
            .height(28.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(Color(0xFF111111)),
    ) {
        val f = frame ?: return@Canvas
        if (f.size == 0) return@Canvas
        val w = size.width / f.size
        for (i in 0 until f.size) {
            drawRect(ledColor(f[i]), topLeft = Offset(i * w, 0f), size = Size(w + 0.5f, size.height))
        }
    }
}

/** The simulated strip in its physical shape, with the current LED colors. */
@Composable
private fun LayoutPreview(layout: VirtualLayout, frame: LedFrame?) {
    val points = layout.normalized()
    Canvas(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF111111)),
    ) {
        val pad = 16.dp.toPx()
        val extent = size.minDimension - 2 * pad
        val radius = (extent / 80f).coerceAtLeast(2f)
        points.forEachIndexed { i, p ->
            val c = Offset(pad + p.x * extent, pad + p.y * extent)
            val rgb = frame?.takeIf { i < it.size }?.get(i) ?: 0
            drawCircle(Color(0xFF333333), radius = radius * 1.4f, center = c)
            if (rgb != 0) drawCircle(ledColor(rgb), radius = radius, center = c)
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun TestScreenPreview() {
    val layout = VirtualLayout.create()
    RaumlichtTheme {
        TestScreen(
            state = DeviceUiState(
                session = Session(1, "Demo device", de.soerface.raumlicht.wled.WledInfo(name = "Demo", leds = de.soerface.raumlicht.wled.WledInfo.Leds(150)), true, true, layout, "demo"),
                pattern = TestPattern.RAINBOW,
            ),
            preview = TestPatterns.rainbow(150),
            onBack = {},
            onToggle = {},
            onPattern = {},
            onCalibrate = {},
        )
    }
}
