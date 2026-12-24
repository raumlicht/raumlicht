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

/**
 * The top of the effects panel: the presets to tap, "Save", the playlist's play button (or what
 * plays, with Next and Stop), and the dialog to manage both.
 */
@Composable
fun PresetBar(state: PresetsUiState, actions: PresetActions, effectLabel: String) {
    var saving by remember { mutableStateOf(false) }
    var managing by rememberSaveable { mutableStateOf(false) }
    val play = rememberPlayWithPermission(actions)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state.playing) PlayingRow(state, actions)
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        ) {
            if (!state.playing && state.saved.playable.isNotEmpty()) {
                AssistChip(onClick = { play(0) }, label = { Text("▶ Playlist") })
            }
            AssistChip(onClick = { saving = true }, label = { Text("+ Save as preset") })
            state.saved.presets.forEach { p ->
                FilterChip(
                    selected = state.activePreset == p.id,
                    onClick = { actions.apply(p.id) },
                    label = { Text(p.name, maxLines = 1) },
                )
            }
            TextButton(onClick = { managing = true }) { Text(if (state.saved.presets.isEmpty()) "Playlist…" else "Edit…") }
        }
    }
    if (saving) {
        NameDialog(
            title = "Save as preset",
            initial = "",
            placeholder = effectLabel,
            onDone = { actions.save(it); saving = false },
            onDismiss = { saving = false },
        )
    }
    if (managing) PresetsDialog(state, actions, play, onDismiss = { managing = false })
}

/** Starts the playlist, asking for the notification permission first (Android 13+): its notification has Next and Stop. */
@Composable
private fun rememberPlayWithPermission(actions: PresetActions): (Int) -> Unit {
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
private fun PlayingRow(state: PresetsUiState, actions: PresetActions) {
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
                Text("Playlist: $name", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    (if (state.held) "holding" + if (state.barsLeft < 0) " · ${formatSeconds(left.toFloat())} left" else ""
                    else if (state.barsLeft >= 0) "next in ${state.barsLeft} bar${if (state.barsLeft == 1) "" else "s"}"
                    else "next in ${formatSeconds(left.toFloat())}") +
                        if (state.saved.playlist.shuffle) " · shuffle" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.held) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FilterChip(selected = state.held, onClick = actions::hold, label = { Text(if (state.held) "Holding" else "Hold") })
            TextButton(onClick = actions::next) { Text("Next") }
            TextButton(onClick = actions::stop) { Text("Stop") }
        }
    }
}

/** Presets (apply, rename, update, delete, add to the playlist) and the playlist (order, durations, shuffle, crossfade). */
@Composable
private fun PresetsDialog(state: PresetsUiState, actions: PresetActions, play: (Int) -> Unit, onDismiss: () -> Unit) {
    var renaming by remember { mutableStateOf<String?>(null) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    val saved = state.saved
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        title = { Text("Presets & playlist") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Presets", style = MaterialTheme.typography.titleSmall)
                if (saved.presets.isEmpty()) {
                    Text(
                        "None yet. Set up an effect and tap \"Save as preset\": it keeps the effect with all its settings, also its centre or path.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                saved.presets.forEach { p ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            p.name,
                            color = if (state.activePreset == p.id) Amber else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).clickable { actions.apply(p.id) }.padding(vertical = 8.dp),
                        )
                        Text(p.effectKind?.label ?: "?", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { actions.addToPlaylist(p.id) }) { Text("+ List") }
                        TextButton(onClick = { menuFor = if (menuFor == p.id) null else p.id }) { Text("…") }
                    }
                    if (menuFor == p.id) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton(onClick = { renaming = p.id; menuFor = null }) { Text("Rename") }
                            TextButton(onClick = { actions.update(p.id); menuFor = null }) { Text("Save current effect here") }
                            TextButton(onClick = { actions.delete(p.id); menuFor = null }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Playlist", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    if (state.playing) TextButton(onClick = actions::stop) { Text("Stop") }
                    else if (saved.playable.isNotEmpty()) TextButton(onClick = { play(0) }) { Text("▶ Play") }
                }
                if (saved.playlist.entries.isEmpty()) {
                    Text(
                        "Add presets with \"+ List\". The playlist plays them one after the other, also with the screen off.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                saved.playlist.entries.forEachIndexed { i, e ->
                    PlaylistRow(i, e, saved.preset(e.presetId)?.name, playing = state.playingEntry == i, count = saved.playlist.entries.size, actions = actions, play = play)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Shuffle", modifier = Modifier.weight(1f))
                    Switch(checked = saved.playlist.shuffle, onCheckedChange = actions::shuffle)
                }
                Text("With music (\"React to music\" on and a beat found)", style = MaterialTheme.typography.bodyMedium)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                ) {
                    Playlist.BAR_OPTIONS.forEach { b ->
                        FilterChip(
                            selected = saved.playlist.bars == b,
                            onClick = { actions.bars(b) },
                            label = { Text(if (b == 0) "By time" else "Every $b bars") },
                        )
                    }
                }
                Text("Transition", style = MaterialTheme.typography.bodyMedium)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                ) {
                    val fade = saved.playlist.fadeSeconds.toFloat()
                    // an older stored value that is not one of the options is shown too
                    val options = (Playlist.CROSSFADE_OPTIONS + fade).distinct().sorted()
                    options.forEach { o ->
                        FilterChip(
                            selected = fade == o,
                            onClick = { actions.crossfade(o) },
                            label = { Text(if (o <= 0f) "Hard cut" else if (o == o.roundToInt().toFloat()) "${o.roundToInt()} s" else "%.1f s".format(o)) },
                        )
                    }
                }
            }
        },
    )
    renaming?.let { id ->
        NameDialog(
            title = "Rename preset",
            initial = saved.preset(id)?.name ?: "",
            placeholder = "",
            onDone = { n -> if (n != null) actions.rename(id, n); renaming = null },
            onDismiss = { renaming = null },
        )
    }
}

/** Durations offered for an entry. */
private val DURATIONS = listOf(10f, 20f, 30f, 60f, 120f, 300f, 600f, 1800f)

@Composable
private fun PlaylistRow(i: Int, e: PlaylistEntry, name: String?, playing: Boolean, count: Int, actions: PresetActions, play: (Int) -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (playing) "▶ " else "${i + 1}. ") + (name ?: "(deleted)"),
                color = if (playing) Amber else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).clickable { play(i) }.padding(vertical = 6.dp),
            )
            TextButton(onClick = { actions.move(i, -1) }, enabled = i > 0) { Text("▲") }
            TextButton(onClick = { actions.move(i, 1) }, enabled = i < count - 1) { Text("▼") }
            TextButton(onClick = { actions.removeFromPlaylist(i) }) { Text("✕") }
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
private fun NameDialog(title: String, initial: String, placeholder: String, onDone: (String?) -> Unit, onDismiss: () -> Unit) {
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
        confirmButton = { TextButton(onClick = { onDone(name.trim().ifEmpty { null }) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
