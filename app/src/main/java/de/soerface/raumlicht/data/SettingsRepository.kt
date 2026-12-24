package de.soerface.raumlicht.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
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

    /** The settings for a backup. */
    suspend fun snapshot(): BackupSettings {
        val p = context.dataStore.data.first()
        return BackupSettings(host = p[HOST], musicLatencyMs = p[MUSIC_LATENCY], colorCorrection = p[COLOR_CORRECTION])
    }

    /** Applies a backup's settings (missing ones are reset to their defaults). */
    suspend fun restore(s: BackupSettings) {
        context.dataStore.edit { p ->
            if (s.host != null) p[HOST] = s.host else p.remove(HOST)
            if (s.musicLatencyMs != null) p[MUSIC_LATENCY] = s.musicLatencyMs else p.remove(MUSIC_LATENCY)
            if (s.colorCorrection != null) p[COLOR_CORRECTION] = s.colorCorrection else p.remove(COLOR_CORRECTION)
        }
    }

    private companion object {
        val HOST = stringPreferencesKey("wled_host")
        val MUSIC_LATENCY = intPreferencesKey("music_latency_ms")
        val COLOR_CORRECTION = booleanPreferencesKey("color_correction")
    }
}
