package de.soerface.raumlicht.wled

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.IOException
import java.util.concurrent.TimeUnit

/** @param httpCode the HTTP status, if WLED answered with an error. */
class WledException(message: String, cause: Throwable? = null, val httpCode: Int? = null) : IOException(message, cause)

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

    /** The whole `/json/state`, unparsed fields included. */
    suspend fun rawState(): JsonObject = decode(get("json/state"))

    /** Sends [state] to `/json/state`. */
    suspend fun postState(state: JsonObject) {
        post("json/state", state.toString())
    }

    /** Names of the effects, by number. */
    suspend fun effects(): List<String> = decode(get("json/effects"))

    /** The files on the WLED (names without a slash) and their sizes. Refused (401) while the settings are locked with a PIN. */
    suspend fun files(): Map<String, Long> =
        decode<List<WledFile>>(get("edit?func=list")).associate { it.name.trimStart('/') to it.size }

    suspend fun readFile(name: String): String = get(name)

    /**
     * Deletes a file. WLED 16.1 only does so for a request naming its origin (against forged ones from web pages), and only accepts
     * addresses and names it knows to be local, not e.g. `wled.home`: so the address the connection goes to.
     */
    suspend fun deleteFile(name: String) {
        val url = baseUrl.newBuilder().addPathSegment("edit").addQueryParameter("func", "delete").addQueryParameter("path", "/$name").build()
        val named = http.newBuilder().addNetworkInterceptor { chain ->
            val address = chain.connection()?.route()?.socketAddress?.address?.hostAddress?.substringBefore('%')
            val origin = HttpUrl.Builder().scheme("http").host(address ?: baseUrl.host).port(baseUrl.port).build()
            chain.proceed(chain.request().newBuilder().header("Origin", origin.toString().trimEnd('/')).build())
        }.build()
        execute(Request.Builder().url(url).get().build(), named)
    }

    /** Uploads [bytes] as [name] (WLED overwrites a file of that name), [progress] 0..1. Cancelling breaks it off. */
    suspend fun upload(name: String, bytes: ByteArray, progress: (Float) -> Unit = {}) {
        val part = object : RequestBody() {
            override fun contentType() = "image/gif".toMediaType()
            override fun contentLength() = bytes.size.toLong()
            override fun writeTo(sink: BufferedSink) {
                var at = 0
                while (at < bytes.size) {
                    val n = minOf(4096, bytes.size - at)
                    sink.write(bytes, at, n)
                    sink.flush()
                    at += n
                    progress(at.toFloat() / bytes.size)
                }
            }
        }
        val body = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("data", "/$name", part).build()
        // writing flash is slow
        val slow = http.newBuilder().writeTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
        execute(Request.Builder().url(baseUrl.resolve("upload")!!).post(body).build(), slow)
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

    private suspend fun execute(request: Request, http: OkHttpClient = this.http): String = withContext(Dispatchers.IO) {
        val call = http.newCall(request)
        // a cancelled coroutine breaks the request off, also in the middle of an upload
        val watch = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw WledException("HTTP ${response.code} from ${request.url}", httpCode = response.code)
                }
                response.body.string()
            }
        } catch (e: WledException) {
            throw e
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw WledException("Cannot reach ${request.url.host}: ${e.message}", e)
        } finally {
            watch.cancel()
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
