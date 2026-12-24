package de.soerface.raumlicht.ui.map

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import de.soerface.raumlicht.effects.BeatMode
import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.EffectParams
import de.soerface.raumlicht.effects.Modulations
import de.soerface.raumlicht.effects.MusicReaction
import de.soerface.raumlicht.ui.MusicUiState
import de.soerface.raumlicht.ui.theme.Amber
import kotlin.math.roundToInt

/** What the music section can do (implemented by the ViewModel). */
interface MusicActions {
    fun setOn(on: Boolean)
    fun demoBeat(on: Boolean)
    fun latency(ms: Int)
    fun flashTest(on: Boolean)
}

/** The reactions offered for [kind]: Beat only where it follows beats, Palette only with a palette. */
internal fun reactionsFor(kind: EffectKind): List<MusicReaction> = MusicReaction.entries.filter { r ->
    when (r) {
        MusicReaction.BEAT -> kind.beatMode != BeatMode.NONE
        MusicReaction.PALETTE -> !kind.usesColor || kind.colorOrPalette
        else -> true
    }
}

/**
 * "React to music": the switch (asking for the microphone first, with the reason), what it hears
 * (mic indicator, tempo, level), the selected effect's reactions with their intensity, and the
 * latency with a flash test.
 */
@Composable
fun MusicSection(
    music: MusicUiState,
    actions: MusicActions,
    kind: EffectKind,
    params: EffectParams,
    onParams: ((EffectParams) -> EffectParams) -> Unit,
) {
    val context = LocalContext.current
    var explain by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        if (granted) {
            actions.demoBeat(false)
            actions.setOn(true)
        }
    }
    fun micGranted() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    fun turnOn() {
        if (music.demoBeat || micGranted()) actions.setOn(true) else explain = true
    }
    fun useMic() {
        if (!music.on || micGranted()) actions.demoBeat(false) else explain = true
    }
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("♪ React to music", style = MaterialTheme.typography.titleSmall)
                    MusicStatus(music)
                }
                Switch(checked = music.on, onCheckedChange = { if (it) turnOn() else actions.setOn(false) })
            }
            music.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (denied && !music.on) {
                Text(
                    "Without the microphone permission the app cannot hear the music. Allow it in the system settings (Apps › Raumlicht › Permissions).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (music.demoRoom) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Listen to", style = MaterialTheme.typography.bodySmall)
                    FilterChip(selected = music.demoBeat, onClick = { actions.demoBeat(true) }, label = { Text("Demo beat 124 BPM") })
                    FilterChip(selected = !music.demoBeat, onClick = { useMic() }, label = { Text("Microphone") })
                }
            }
            if (!music.on) return@Column
            Reactions(kind, params, onParams)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Advanced: beat sync" + if (music.latencyMs > 0) " · ${music.latencyMs} ms" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { settingsOpen = !settingsOpen }) { Text(if (settingsOpen) "Hide" else "Show") }
            }
            if (settingsOpen) {
                Text(
                    "The first beats fire the moment they are heard. Once the tempo is found (BPM shown), the beats come from a steady beat clock " +
                        "that keeps going through noise, missed kicks and breaks; Latency makes them come that much earlier " +
                        "(for a slow Wi-Fi or strip). 0 is right for most setups.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LabeledSlider("Latency", music.latencyMs.toFloat(), { actions.latency((it / 5).roundToInt() * 5) }, 0f..300f, "${music.latencyMs} ms")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Beat test: the LEDs flash white on every beat.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(checked = music.flashTest, onCheckedChange = actions::flashTest)
                }
            }
        }
    }
    if (explain) {
        AlertDialog(
            onDismissRequest = { explain = false },
            title = { Text("Listen to the music?") },
            text = {
                Text(
                    "To light up on the beat, the app listens through the microphone and works out the beat, the tempo and how loud bass and highs are. " +
                        "Nothing is recorded, stored or sent. The microphone is on only while an effect plays with \"React to music\" on (a red dot shows it), " +
                        "also in the background and with the screen off while the effect keeps playing (the notification shows it).",
                )
            },
            confirmButton = { TextButton(onClick = { explain = false; launcher.launch(Manifest.permission.RECORD_AUDIO) }) { Text("Continue") } },
            dismissButton = { TextButton(onClick = { explain = false }) { Text("Not now") } },
        )
    }
}

/** Mic indicator (red dot), tempo or what it is waiting for, and a level bar. */
@Composable
private fun MusicStatus(music: MusicUiState) {
    if (!music.on) {
        Text(
            if (music.demoBeat) "Effects follow a synthetic demo beat." else "Effects follow the beat, the bass and the highs, heard through the microphone.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (music.micActive) Box(Modifier.size(8.dp).background(Color(0xFFE53935), CircleShape))
        val what = when {
            !music.listening -> "starts with the effect"
            music.silent -> "quiet: plays as set"
            music.locked -> "${music.bpm.roundToInt()} BPM"
            else -> "listening…"
        }
        Text(
            (if (music.micActive) "Mic · " else if (music.listening) "Demo beat · " else "") + what,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (music.locked) FontWeight.SemiBold else FontWeight.Normal,
            color = if (music.locked) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (music.listening && music.locked && !music.silent) {
            // how sure the beat clock is: a row of five dots
            val dots = (music.confidence * 5f + 0.5f).toInt().coerceIn(1, 5)
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                repeat(5) { k -> Box(Modifier.size(5.dp).background(if (k < dots) Amber else MaterialTheme.colorScheme.surfaceVariant, CircleShape)) }
            }
            Text(
                when { music.confidence >= 0.7f -> "sure"; music.confidence >= 0.4f -> "fairly sure"; else -> "unsure" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (music.listening) {
            Box(Modifier.width(48.dp).height(6.dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(music.level.coerceIn(0f, 1f)).background(Amber))
            }
        }
    }
}

/** The selected effect's reactions: chips to pick (several), a slider per picked one. */
@Composable
private fun Reactions(kind: EffectKind, params: EffectParams, onParams: ((EffectParams) -> EffectParams) -> Unit) {
    val mods = Modulations.effective(params, kind)
    val offered = reactionsFor(kind)
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
    ) {
        offered.forEach { r ->
            val on = mods.any { r.matches(it) }
            FilterChip(
                selected = on,
                onClick = {
                    onParams { p ->
                        val cur = Modulations.effective(p, kind)
                        val next = if (on) cur.filterNot { r.matches(it) } else cur + r.of(defaultAmount(kind, r))
                        p.copy(modulations = next, reactionsSet = true)
                    }
                },
                label = { Text(r.label, style = MaterialTheme.typography.labelMedium, maxLines = 1) },
            )
        }
    }
    mods.forEach { m ->
        val r = MusicReaction.of(m) ?: return@forEach
        if (r !in offered) return@forEach
        StackedSlider(r.label, m.amount, { v ->
            onParams { p ->
                val cur = Modulations.effective(p, kind)
                p.copy(modulations = cur.map { if (r.matches(it)) it.copy(amount = v) else it }, reactionsSet = true)
            }
        }, 0f..1f, r.describe(m.amount))
    }
    if (kind == EffectKind.SPECTRUM) {
        Text(
            "Spectrum shows the music itself; reactions add to it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (params.reactionsSet) {
        TextButton(onClick = { onParams { it.copy(modulations = emptyList(), reactionsSet = false) } }) { Text("Default reactions for ${kind.label}") }
    }
}

/** A new reaction's amount: the kind's default if it has this one, else a middle value (every beat for Beat). */
private fun defaultAmount(kind: EffectKind, r: MusicReaction): Float =
    kind.musicDefaults.firstOrNull { r.matches(it) }?.amount ?: when (r) {
        MusicReaction.BEAT -> 1f
        MusicReaction.TEMPO -> 0.5f
        MusicReaction.PALETTE -> 0.2f
        else -> 0.5f
    }
