package de.soerface.raumlicht.data

import android.content.Context
import de.soerface.raumlicht.rooms.RoomsData
import de.soerface.raumlicht.rooms.RoomsMigration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Rooms and their devices, in `rooms.json`. On the first start after the upgrade from the
 * single-device app, the saved host becomes the first room ([RoomsMigration]); the old host
 * setting stays untouched.
 */
class RoomRepository(context: Context, private val settings: SettingsRepository = SettingsRepository(context)) {
    private val file = File(context.filesDir, "rooms.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()

    suspend fun load(): RoomsData = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (file.exists()) {
                try {
                    return@withContext json.decodeFromString(RoomsData.serializer(), file.readText())
                } catch (e: Exception) {
                    // unreadable: keep a copy, start from the migration
                    file.copyTo(File(file.path + ".bad"), overwrite = true)
                }
            }
            val migrated = RoomsMigration.fromLegacyHost(settings.host.first())
            write(migrated)
            migrated
        }
    }

    suspend fun save(data: RoomsData) = mutex.withLock { withContext(Dispatchers.IO) { write(data) } }

    private fun write(data: RoomsData) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.encodeToString(RoomsData.serializer(), data.copy(rooms = data.rooms.filterNot { it.demo })))
        tmp.renameTo(file)
    }
}
