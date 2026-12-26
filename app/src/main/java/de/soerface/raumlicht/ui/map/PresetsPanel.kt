package de.soerface.raumlicht.ui.map

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import de.soerface.raumlicht.R
import de.soerface.raumlicht.ui.common.labelRes
import de.soerface.raumlicht.ui.theme.RlIcons
import androidx.core.content.ContextCompat
import de.soerface.raumlicht.rooms.Playlist
import de.soerface.raumlicht.rooms.PlaylistEntry
import de.soerface.raumlicht.ui.PresetsUiState
import de.soerface.raumlicht.ui.theme.Amber
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** What the presets and the playlist can do (implemented by the ViewModel). */
interface PresetActions {
    fun save(name: String?)
    fun apply(id: String)
    fun update(id: String)
    fun rename(id: String, name: String)
    fun delete(id: String)
    fun addToPlaylist(id: String)
    fun removeFromPlaylist(index: Int)
    fun move(index: Int, delta: Int)
    fun seconds(index: Int, seconds: Float)
    fun shuffle(on: Boolean)
    /** Seconds of crossfade between presets; 0 = hard cut. */
    fun crossfade(seconds: Float)
    /** Toggles "Hold" (stay on the preset playing). */
    fun hold()
    /** With music: switch every this many bars (0: by the durations). */
    fun bars(bars: Int)
    fun play(from: Int)
    fun next()
    fun stop()
}

/** Starts the playlist, asking for the notification permission first (Android 13+): its notification has Next and Stop. */
@Composable
internal fun rememberPlayWithPermission(actions: PresetActions): (Int) -> Unit {
    val context = LocalContext.current
    var pending by remember { mutableStateOf(-1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        // plays either way; without the permission the notification is only in the task manager
        if (pending >= 0) actions.play(pending)
        pending = -1
    }
    return { from ->
        val needs = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needs) {
            pending = from
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else actions.play(from)
    }
}

@Composable
internal fun PlayingRow(state: PresetsUiState, actions: PresetActions) {
    val entry = state.saved.playlist.entries.getOrNull(state.playingEntry)
    val name = entry?.let { e -> state.saved.preset(e.presetId)?.name } ?: "…"
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(state.entryEndsAt) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(500)
        }
    }
    val left = ((state.entryEndsAt - now) / 1000).coerceAtLeast(0)
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.playlist_playing, name), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    (if (state.held) stringResource(R.string.playlist_holding) + if (state.barsLeft < 0) " · " + stringResource(R.string.playlist_left, formatSeconds(left.toFloat())) else ""
                    else if (state.barsLeft >= 0) pluralStringResource(R.plurals.playlist_next_bars, state.barsLeft, state.barsLeft)
                    else stringResource(R.string.playlist_next_in, formatSeconds(left.toFloat()))) +
                        if (state.saved.playlist.shuffle) " · " + stringResource(R.string.playlist_shuffle_short) else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.held) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                    // ticks every half second: one line, so the scrolling column around it keeps its height
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FilterChip(selected = state.held, onClick = actions::hold, label = { Text(stringResource(if (state.held) R.string.playlist_holding_chip else R.string.playlist_hold)) })
            IconButton(onClick = actions::next) { Icon(RlIcons.SkipNext, stringResource(R.string.playlist_next)) }
            IconButton(onClick = actions::stop) { Icon(RlIcons.Stop, stringResource(R.string.action_stop)) }
        }
    }
}

/**
 * The room's Scenes tab: the saved scenes (presets) with a preview, play and a menu each, and the
 * playlist (order, durations, shuffle, beat, crossfade) under them.
 */
@Composable
fun ScenesPage(
    state: PresetsUiState?,
    actions: PresetActions?,
    effectLabel: String,
    onShowEffects: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state == null || actions == null) return
    val play = rememberPlayWithPermission(actions)
    var saving by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<String?>(null) }
    val saved = state.saved
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (state.playing) PlayingRow(state, actions)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            Text(stringResource(R.string.tab_scenes), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            FilledTonalButton(onClick = { saving = true }) {
                Icon(RlIcons.Add, null, Modifier.size(18.dp))
                Text(stringResource(R.string.scene_save_current), Modifier.padding(start = 6.dp))
            }
        }
        if (saved.presets.isEmpty()) {
            Text(stringResource(R.string.scenes_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = onShowEffects) { Text(stringResource(R.string.scenes_go_effects)) }
        }
        saved.presets.forEach { p ->
            var menu by remember { mutableStateOf(false) }
            val active = state.activePreset == p.id
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable { actions.apply(p.id) }.padding(vertical = 4.dp),
            ) {
                val k = p.effectKind
                Box(
                    Modifier.size(52.dp).clip(RoundedCornerShape(12.dp))
                        .background(if (active) Amber else MaterialTheme.colorScheme.surfaceContainerHighest)
                        .padding(if (active) 2.dp else 0.dp).clip(RoundedCornerShape(10.dp)),
                ) {
                    if (k != null) Canvas(Modifier.fillMaxSize()) { drawEffectPreview(k, p.params) }
                }
                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                    Text(p.name, style = MaterialTheme.typography.bodyLarge, color = if (active) Amber else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(k?.let { stringResource(it.labelRes()) } ?: "?", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { actions.apply(p.id) }) { Icon(RlIcons.Play, stringResource(R.string.scene_play, p.name), tint = if (active) Amber else MaterialTheme.colorScheme.onSurface) }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(RlIcons.More, stringResource(R.string.action_more)) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.scene_add_to_playlist)) }, leadingIcon = { Icon(RlIcons.Scenes, null) }, onClick = { menu = false; actions.addToPlaylist(p.id) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.action_rename)) }, leadingIcon = { Icon(RlIcons.Edit, null) }, onClick = { menu = false; renaming = p.id })
                        DropdownMenuItem(text = { Text(stringResource(R.string.scene_overwrite)) }, leadingIcon = { Icon(RlIcons.Bookmark, null) }, onClick = { menu = false; actions.update(p.id) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }, leadingIcon = { Icon(RlIcons.Delete, null, tint = MaterialTheme.colorScheme.error) }, onClick = { menu = false; actions.delete(p.id) })
                    }
                }
            }
        }

        HorizontalDivider(Modifier.padding(vertical = 10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.playlist), style = MaterialTheme.typography.titleLarge)
                Text(
                    pluralStringResource(R.plurals.playlist_summary, saved.playlist.entries.size, saved.playlist.entries.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.playing) FilledTonalButton(onClick = actions::stop) { Icon(RlIcons.Stop, null, Modifier.size(18.dp)); Text(stringResource(R.string.action_stop), Modifier.padding(start = 6.dp)) }
            else if (saved.playable.isNotEmpty()) Button(onClick = { play(0) }) { Icon(RlIcons.Play, null, Modifier.size(18.dp)); Text(stringResource(R.string.action_play), Modifier.padding(start = 6.dp)) }
        }
        if (saved.playlist.entries.isEmpty()) {
            Text(stringResource(R.string.playlist_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        saved.playlist.entries.forEachIndexed { i, e ->
            PlaylistRow(i, e, saved.preset(e.presetId)?.name, playing = state.playingEntry == i, count = saved.playlist.entries.size, actions = actions, play = play)
        }
        if (saved.playlist.entries.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.playlist_shuffle), modifier = Modifier.weight(1f))
                Switch(checked = saved.playlist.shuffle, onCheckedChange = actions::shuffle)
            }
            Text(stringResource(R.string.playlist_with_music), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                Playlist.BAR_OPTIONS.forEach { b ->
                    FilterChip(
                        selected = saved.playlist.bars == b,
                        onClick = { actions.bars(b) },
                        label = { Text(if (b == 0) stringResource(R.string.playlist_by_time) else pluralStringResource(R.plurals.playlist_every_bars, b, b)) },
                    )
                }
            }
            Text(stringResource(R.string.playlist_transition), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                val fade = saved.playlist.fadeSeconds.toFloat()
                // an older stored value that is not one of the options is shown too
                val options = (Playlist.CROSSFADE_OPTIONS + fade).distinct().sorted()
                options.forEach { o ->
                    FilterChip(
                        selected = fade == o,
                        onClick = { actions.crossfade(o) },
                        label = { Text(if (o <= 0f) stringResource(R.string.playlist_hard_cut) else if (o == o.roundToInt().toFloat()) "${o.roundToInt()} s" else "%.1f s".format(o)) },
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
    if (saving) {
        PresetNameDialog(
            title = stringResource(R.string.scene_save),
            initial = "",
            placeholder = effectLabel,
            onDone = { actions.save(it); saving = false },
            onDismiss = { saving = false },
        )
    }
    renaming?.let { id ->
        PresetNameDialog(
            title = stringResource(R.string.scene_rename),
            initial = saved.preset(id)?.name ?: "",
            placeholder = "",
            onDone = { n -> if (n != null) actions.rename(id, n); renaming = null },
            onDismiss = { renaming = null },
        )
    }
}

private val DURATIONS = listOf(10f, 20f, 30f, 60f, 120f, 300f, 600f, 1800f)

@Composable
private fun PlaylistRow(i: Int, e: PlaylistEntry, name: String?, playing: Boolean, count: Int, actions: PresetActions, play: (Int) -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (playing) "▶ " else "${i + 1}. ") + (name ?: stringResource(R.string.scene_deleted)),
                color = if (playing) Amber else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).clickable { play(i) }.padding(vertical = 6.dp),
            )
            IconButton(onClick = { actions.move(i, -1) }, enabled = i > 0) { Icon(RlIcons.ArrowUp, stringResource(R.string.action_move_up)) }
            IconButton(onClick = { actions.move(i, 1) }, enabled = i < count - 1) { Icon(RlIcons.ArrowDown, stringResource(R.string.action_move_down)) }
            IconButton(onClick = { actions.removeFromPlaylist(i) }) { Icon(RlIcons.Close, stringResource(R.string.playlist_remove)) }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        ) {
            Spacer(Modifier.width(16.dp))
            DURATIONS.forEach { d ->
                FilterChip(selected = e.seconds == d, onClick = { actions.seconds(i, d) }, label = { Text(formatSeconds(d)) })
            }
        }
    }
}

/** "45 s", "1 min", "2:30". */
internal fun formatSeconds(s: Float): String {
    val t = s.roundToInt()
    return when {
        t < 60 -> "$t s"
        t % 60 == 0 -> "${t / 60} min"
        else -> "%d:%02d".format(t / 60, t % 60)
    }
}

@Composable
internal fun PresetNameDialog(title: String, initial: String, placeholder: String, onDone: (String?) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(40) },
                singleLine = true,
                placeholder = { if (placeholder.isNotEmpty()) Text(placeholder) },
            )
        },
        confirmButton = { TextButton(onClick = { onDone(name.trim().ifEmpty { null }) }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
