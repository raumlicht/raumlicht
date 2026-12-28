package de.soerface.raumlicht.ui.map

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.R
import de.soerface.raumlicht.calibration.LedMap
import de.soerface.raumlicht.ui.DeviceStatus
import de.soerface.raumlicht.ui.DeviceUiState
import de.soerface.raumlicht.ui.common.labelRes
import de.soerface.raumlicht.ui.test.TestPattern
import de.soerface.raumlicht.ui.theme.Amber
import de.soerface.raumlicht.ui.theme.RlIcons

/** How good a 2D map is, in one word (shown as a badge). */
enum class MapQuality { EXCELLENT, GOOD, ROUGH }

fun LedMap.quality(): MapQuality = qualityOf(foundCount, ledCount)

/** The same scale for a 3D map: the LEDs located from two sides. */
fun de.soerface.raumlicht.mapping3d.LedMap3D.quality(): MapQuality = qualityOf(locatedCount, ledCount)

internal fun qualityOf(found: Int, all: Int): MapQuality {
    val seen = if (all == 0) 0f else found.toFloat() / all
    return when {
        seen >= 0.98f -> MapQuality.EXCELLENT
        seen >= 0.85f -> MapQuality.GOOD
        else -> MapQuality.ROUGH
    }
}

@Composable
fun QualityBadge(q: MapQuality) {
    val (bg, fg, label) = when (q) {
        MapQuality.EXCELLENT -> Triple(Color(0xFF1F3324), Color(0xFFA9E5B3), R.string.quality_excellent)
        MapQuality.GOOD -> Triple(Color(0xFF3A2E14), Color(0xFFFFE2B0), R.string.quality_good)
        MapQuality.ROUGH -> Triple(Color(0xFF3B1F1F), Color(0xFFFFB4AB), R.string.quality_rough)
    }
    Surface(shape = RoundedCornerShape(10.dp), color = bg, contentColor = fg) {
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
    }
}

@Composable
internal fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelMedium, color = Amber, modifier = modifier.padding(top = 16.dp, bottom = 4.dp))
}

/**
 * The room's Setup tab: its strips (status, blink, edit), its map (quality, redo, 3D) and tools
 * (test patterns, photo, colour correction): what used to be spread over the menu and the test screen.
 */
@Composable
fun RoomSetupPage(
    state: DeviceUiState,
    map: LedMap?,
    canCalibrate: Boolean,
    showPhoto: Boolean,
    colorCorrection: Boolean,
    onBlink: (String) -> Unit,
    onRoom: () -> Unit,
    onTests: () -> Unit,
    onCalibrate: () -> Unit,
    onMap3D: () -> Unit,
    onCalibrate3D: () -> Unit,
    onPattern: (TestPattern?) -> Unit,
    onShowPhoto: (Boolean) -> Unit,
    onColorCorrection: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val session = state.session ?: return
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        SectionHeader(stringResource(R.string.setup_strips), Modifier.padding(top = 0.dp))
        session.devices.forEach { d -> StripRow(d, blinking = state.blinking == d.deviceId, onBlink = { onBlink(d.deviceId) }) }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = onRoom) { Text(stringResource(R.string.setup_edit_strips)) }
            TextButton(onClick = onTests) { Text(stringResource(R.string.setup_device_details)) }
        }

        SectionHeader(stringResource(R.string.setup_map))
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (map != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(RlIcons.Camera, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(stringResource(R.string.setup_map_2d), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        QualityBadge(map.quality())
                    }
                    Text(
                        stringResource(R.string.setup_map_found, map.foundCount, map.ledCount) +
                            if (map.estimatedCount > 0) " · " + stringResource(R.string.setup_map_guessed, map.estimatedCount) else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (state.ledMap3D != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(RlIcons.Cube, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(stringResource(R.string.setup_map_3d), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = onMap3D) { Text(stringResource(R.string.action_show)) }
                    }
                }
                if (!canCalibrate) {
                    Text(stringResource(R.string.setup_map_solo_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    if (canCalibrate) OutlinedButton(onClick = onCalibrate, modifier = Modifier.weight(1f)) {
                        Icon(RlIcons.Camera, null, Modifier.size(18.dp)); Text(stringResource(R.string.setup_redo_map), Modifier.padding(start = 6.dp), maxLines = 1)
                    }
                    if (canCalibrate || state.ledMap3D != null) OutlinedButton(onClick = onCalibrate3D, modifier = Modifier.weight(1f)) {
                        Icon(RlIcons.Cube, null, Modifier.size(18.dp))
                        Text(stringResource(if (state.ledMap3D != null) R.string.setup_add_3d_views else R.string.setup_add_3d), Modifier.padding(start = 6.dp), maxLines = 1)
                    }
                }
            }
        }

        SectionHeader(stringResource(R.string.setup_tools))
        Text(stringResource(R.string.setup_test_patterns), style = MaterialTheme.typography.bodyLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            listOf(TestPattern.RAINBOW, TestPattern.CHASE, TestPattern.WHITE, TestPattern.OFF).forEach { p ->
                FilterChip(selected = state.pattern == p, onClick = { onPattern(p) }, label = { Text(stringResource(p.labelRes())) })
            }
        }
        TextButton(onClick = { onPattern(null) }) { Text(stringResource(R.string.menu_back_to_wled)) }
        if (state.mapPhoto != null) {
            SwitchRow(RlIcons.Image, stringResource(R.string.setup_show_photo), null, showPhoto, onShowPhoto)
        }
        SwitchRow(RlIcons.Brightness, stringResource(R.string.setting_color_correction), stringResource(R.string.setting_color_correction_help), colorCorrection, onColorCorrection)
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun StripRow(d: DeviceStatus, blinking: Boolean, onBlink: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Icon(RlIcons.Strip, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(d.label, style = MaterialTheme.typography.bodyLarge, color = if (blinking) Amber else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(stripSubtitle(d), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        OnlineBadge(d.online)
        IconButton(onClick = onBlink, enabled = d.ledCount > 0 && d.online != false) {
            Icon(RlIcons.Blink, contentDescription = stringResource(R.string.action_blink_strip, d.label), tint = if (d.online != false) Amber else MaterialTheme.colorScheme.outline)
        }
    }
}

@Composable
fun stripSubtitle(d: DeviceStatus): String = listOfNotNull(
    if (d.ledCount > 0) stringResource(R.string.leds_count, d.ledCount) else stringResource(R.string.leds_unknown),
    if (d.rgbw) "RGBW" else "RGB",
    if (d.simulated) stringResource(R.string.simulated) else d.host,
).joinToString(" · ")

/** Online / offline / checking, as text (not only a colour). */
@Composable
fun OnlineBadge(online: Boolean?) {
    val (bg, fg, label) = when (online) {
        true -> Triple(Color(0xFF1F3324), Color(0xFFA9E5B3), R.string.status_online)
        false -> Triple(Color(0xFF3B1F1F), Color(0xFFFFB4AB), R.string.status_offline)
        null -> Triple(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurfaceVariant, R.string.status_checking)
    }
    Surface(shape = RoundedCornerShape(10.dp), color = bg, contentColor = fg) {
        Text(stringResource(label), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
    }
}

@Composable
internal fun SwitchRow(icon: ImageVector?, title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        icon?.let { Icon(it, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        Column(Modifier.weight(1f).padding(start = if (icon != null) 14.dp else 0.dp, end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
