package de.soerface.raumlicht.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.R
import de.soerface.raumlicht.ui.theme.Amber
import de.soerface.raumlicht.ui.theme.RlIcons

/** The app's top level, at the bottom of every main screen. */
enum class MainTab(val icon: ImageVector, val label: Int) {
    ROOMS(RlIcons.Room, R.string.nav_rooms),
    FLAT(RlIcons.Image, R.string.nav_2d),
    SPACE(RlIcons.Cube, R.string.nav_3d),
    SETTINGS(RlIcons.Settings, R.string.settings),
    ;

    companion object {
        /** The area of a room used in 3D or 2D. */
        fun area(in3D: Boolean) = if (in3D) SPACE else FLAT

        /** The tab a screen belongs to, null for the full-screen flows (find strips, scan), which have no bar. */
        fun of(route: String?): MainTab? = when (route) {
            Routes.ROOMS, Routes.ROOM, Routes.MAP_3D -> ROOMS
            Routes.FLAT -> FLAT
            Routes.SPACE -> SPACE
            Routes.SETTINGS -> SETTINGS
            else -> null
        }
    }
}

@Composable
fun MainBar(selected: MainTab, onSelect: (MainTab) -> Unit) {
    NavigationBar {
        MainTab.entries.forEach { t ->
            NavigationBarItem(
                selected = selected == t,
                onClick = { onSelect(t) },
                icon = { Icon(t.icon, contentDescription = null) },
                label = { Text(stringResource(t.label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

/** What plays, above the bar on the screens that do not show it themselves: a tap opens its area, Stop hands the strips back. */
@Composable
fun MiniPlayer(title: String, room: String, in3D: Boolean, onOpen: () -> Unit, onStop: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.clickable(onClickLabel = stringResource(R.string.action_open), onClick = onOpen).padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        ) {
            Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(40.dp)) {
                Box(contentAlignment = Alignment.Center) { Icon(RlIcons.Effects, null, tint = Amber) }
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "$room · " + stringResource(MainTab.area(in3D).label),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onStop) { Icon(RlIcons.Stop, contentDescription = stringResource(R.string.action_stop)) }
        }
    }
}
