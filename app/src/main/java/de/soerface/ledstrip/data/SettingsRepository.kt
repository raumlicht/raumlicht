package de.soerface.ledstrip.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context) {
    val host: Flow<String> = context.dataStore.data.map { it[HOST] ?: "" }

    suspend fun setHost(host: String) {
        context.dataStore.edit { it[HOST] = host }
    }

    private companion object {
        val HOST = stringPreferencesKey("wled_host")
    }
}
