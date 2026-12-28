package de.soerface.raumlicht.wled

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** An entry of WLED's file list (`/edit?func=list`). */
@Serializable
data class WledFile(val name: String = "", val size: Long = 0)

/** A WLED's files, presets and state over HTTP, for saving animations on it (see `export`). */
interface WledFiles {
    suspend fun info(): WledInfo
    suspend fun config(): String
    suspend fun effects(): List<String>
    suspend fun rawState(): JsonObject
    suspend fun post(state: JsonObject)

    /** Names (without a slash) and sizes in bytes. */
    suspend fun files(): Map<String, Long>
    suspend fun read(name: String): String
    suspend fun upload(name: String, bytes: ByteArray, progress: (Float) -> Unit)
    suspend fun delete(name: String)
}
