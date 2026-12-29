package de.soerface.raumlicht.ui.map

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.R
import de.soerface.raumlicht.calibration.LedMap
import de.soerface.raumlicht.ui.theme.Amber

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
