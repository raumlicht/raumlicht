package de.soerface.raumlicht.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import de.soerface.raumlicht.calibration.ExperimentalDetection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context) {
    val host: Flow<String> = context.dataStore.data.map { it[HOST] ?: "" }

    suspend fun setHost(host: String) {
        context.dataStore.edit { it[HOST] = host }
    }

    /** Music reaction: the latency to compensate (mic, DDP, WLED), ms; null if never set. */
    val musicLatencyMs: Flow<Int?> = context.dataStore.data.map { it[MUSIC_LATENCY] }

    suspend fun setMusicLatencyMs(ms: Int) {
        context.dataStore.edit { it[MUSIC_LATENCY] = ms }
    }

    /** Colour correction for the LEDs (see [de.soerface.raumlicht.effects.StripColor]), on by default. */
    val colorCorrection: Flow<Boolean> = context.dataStore.data.map { it[COLOR_CORRECTION] ?: true }

    suspend fun setColorCorrection(on: Boolean) {
        context.dataStore.edit { it[COLOR_CORRECTION] = on }
    }

    /**
     * The playback service stops itself after 10 min without a reachable WLED device
     * ([de.soerface.raumlicht.playlist.AutoStop]); on by default.
     */
    val autoStop: Flow<Boolean> = context.dataStore.data.map { it[AUTO_STOP] ?: true }

    suspend fun setAutoStop(on: Boolean) {
        context.dataStore.edit { it[AUTO_STOP] = on }
    }

    /** The calibration's experimental detection (see [ExperimentalDetection]); off by default. */
    val experimentalDetection: Flow<ExperimentalDetection> = context.dataStore.data.map {
        ExperimentalDetection(
            enabled = it[DETECTION_ENABLED] ?: false,
            colorPatterns = it[DETECTION_COLOR] ?: true,
            refineMissing = it[DETECTION_REFINE] ?: true,
        )
    }

    suspend fun setExperimentalDetection(d: ExperimentalDetection) {
        context.dataStore.edit {
            it[DETECTION_ENABLED] = d.enabled
            it[DETECTION_COLOR] = d.colorPatterns
            it[DETECTION_REFINE] = d.refineMissing
        }
    }

    /** The settings for a backup. */
    suspend fun snapshot(): BackupSettings {
        val p = context.dataStore.data.first()
        return BackupSettings(host = p[HOST], musicLatencyMs = p[MUSIC_LATENCY], colorCorrection = p[COLOR_CORRECTION], autoStop = p[AUTO_STOP])
    }

    /** Applies a backup's settings (missing ones are reset to their defaults). */
    suspend fun restore(s: BackupSettings) {
        context.dataStore.edit { p ->
            if (s.host != null) p[HOST] = s.host else p.remove(HOST)
            if (s.musicLatencyMs != null) p[MUSIC_LATENCY] = s.musicLatencyMs else p.remove(MUSIC_LATENCY)
            if (s.colorCorrection != null) p[COLOR_CORRECTION] = s.colorCorrection else p.remove(COLOR_CORRECTION)
            if (s.autoStop != null) p[AUTO_STOP] = s.autoStop else p.remove(AUTO_STOP)
        }
    }

    private companion object {
        val HOST = stringPreferencesKey("wled_host")
        val MUSIC_LATENCY = intPreferencesKey("music_latency_ms")
        val COLOR_CORRECTION = booleanPreferencesKey("color_correction")
        val AUTO_STOP = booleanPreferencesKey("auto_stop")
        val DETECTION_ENABLED = booleanPreferencesKey("experimental_detection")
        val DETECTION_COLOR = booleanPreferencesKey("experimental_detection_color")
        val DETECTION_REFINE = booleanPreferencesKey("experimental_detection_refine")
    }
}
