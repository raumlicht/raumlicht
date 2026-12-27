package de.soerface.raumlicht.wled

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class WledException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Minimal client for the WLED JSON API (https://kno.wled.ge/interfaces/json-api/).
 *
 * @param host IP address or host name, optionally with port or `http://` prefix.
 */
class WledClient(
    host: String,
    private val http: OkHttpClient = defaultHttpClient,
) {
    val baseUrl: HttpUrl = parseHost(host)

    suspend fun info(): WledInfo = parseInfo(get("json/info"))

    suspend fun state(): WledState = parseState(get("json/state"))

    /** Other WLED devices this one knows (`/json/nodes`, from WLED's UDP sync). */
    suspend fun nodes(): List<WledNode> = decode<WledNodes>(get("json/nodes")).nodes

    /** WLED's settings (`/json/cfg`, passwords left out), as text. */
    suspend fun config(): String = get("json/cfg")

    /** Turns the strip on or off. Returns the new state as reported by WLED. */
    suspend fun setOn(on: Boolean): WledState {
        val body = buildJsonObject {
            put("on", on)
            put("v", true) // ask WLED to answer with the full state
        }
        return parseState(post("json/state", body.toString()))
    }

    private suspend fun get(path: String): String =
        execute(Request.Builder().url(baseUrl.resolve(path)!!).get().build())

    private suspend fun post(path: String, jsonBody: String): String =
        execute(
            Request.Builder()
                .url(baseUrl.resolve(path)!!)
                .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
                .build(),
        )

    private suspend fun execute(request: Request): String = withContext(Dispatchers.IO) {
        try {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw WledException("HTTP ${response.code} from ${request.url}")
                }
                response.body.string()
            }
        } catch (e: WledException) {
            throw e
        } catch (e: IOException) {
            throw WledException("Cannot reach ${request.url.host}: ${e.message}", e)
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()

        val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
        }

        val defaultHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build()
        }

        fun parseInfo(body: String): WledInfo = decode(body)

        fun parseState(body: String): WledState = decode(body)

        private inline fun <reified T> decode(body: String): T = try {
            json.decodeFromString<T>(body)
        } catch (e: IllegalArgumentException) {
            throw WledException("Unexpected response from WLED: ${e.message}", e)
        }

        /**
         * [address] (IPv4, IPv6 or a name) with [port] if it is not 80: `10.0.0.2:8080`, and an
         * IPv6 address in brackets, `[fd00::5]:8080` (without them the port would read as part of it).
         */
        fun hostWithPort(address: String, port: Int): String = when {
            port == 80 || port <= 0 -> address
            ':' in address && !address.startsWith("[") -> "[$address]:$port"
            else -> "$address:$port"
        }

        /**
         * Accepts `192.168.1.50`, `wled.local:8080`, `fd00::5`, `[fd00::5]:8080`, `http://10.0.0.2/`
         * and similar. A bare IPv6 address (two or more colons, no brackets) is put in brackets.
         */
        fun parseHost(host: String): HttpUrl {
            val trimmed = host.trim().trimEnd('/')
            require(trimmed.isNotEmpty()) { "Host must not be empty" }
            val withScheme = when {
                "://" in trimmed -> trimmed
                !trimmed.startsWith("[") && trimmed.count { it == ':' } >= 2 -> "http://[$trimmed]"
                else -> "http://$trimmed"
            }
            val url = withScheme.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Invalid host: $host")
            return url.newBuilder().encodedPath("/").query(null).fragment(null).build()
        }
    }
}
