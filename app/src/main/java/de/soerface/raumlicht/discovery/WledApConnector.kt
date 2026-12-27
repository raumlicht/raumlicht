package de.soerface.raumlicht.discovery

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PatternMatcher
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import de.soerface.raumlicht.diag.AppLog
import de.soerface.raumlicht.rooms.ApLink
import de.soerface.raumlicht.wled.NetworkRoute
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import javax.net.SocketFactory

/**
 * Connects the phone to a WLED's own access point (Android 10+: [WifiNetworkSpecifier]; Android
 * shows its own dialog with the matching APs) and keeps that network while someone holds it
 * ([connect] / [release] with a holder name: the finder, the open room). The last holder's
 * release lets it go after [LINGER_MILLIS], so going from the finder to the room does not drop
 * it. One per process.
 *
 * A WLED AP joined in the system settings works too: [network] finds it by its gateway / subnet
 * ([WledAp.isApLink]). The app never binds the whole process: only the sockets to devices on
 * the AP are bound to it ([ApRoute]); everything else keeps the normal routing.
 */
class WledApConnector private constructor(context: Context) {
    private val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val handler = Handler(Looper.getMainLooper())

    /** What the app's own request is doing. */
    sealed interface State {
        data object Idle : State

        /** Android searches / shows its dialog. */
        data class Connecting(val match: WledAp.SsidMatch) : State

        /** Connected; [ssid] if Android tells (or the request was for an exact name). */
        data class Connected(val handle: Long, val ssid: String?, val match: WledAp.SsidMatch) : State

        /** The AP went away (out of range, WLED restarted or joined its Wi-Fi). Android connects again if it comes back. */
        data class Lost(val ssid: String?, val match: WledAp.SsidMatch) : State

        /** No matching AP, or the dialog was cancelled. The request is over. */
        data class Unavailable(val match: WledAp.SsidMatch) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Android can be asked for a Wi-Fi (Android 10+); before that, the user joins it in the settings. */
    @get:ChecksSdkIntAtLeast(api = 29)
    val supported: Boolean get() = Build.VERSION.SDK_INT >= 29

    private val holders = HashSet<String>()
    @Volatile private var callback: ConnectivityManager.NetworkCallback? = null
    private var requested: Pair<WledAp.SsidMatch, String?>? = null
    @Volatile private var network: Network? = null
    @Volatile private var ssid: String? = null
    private val linger = Runnable { synchronized(this) { if (holders.isEmpty()) stop("no longer used") } }

    /**
     * [holder] wants the AP [match] (with [password]; null: an open AP). Asks Android for it
     * unless the same request is already running (then only the holder is added), or [again]:
     * the one connected is the wrong one (another WLED answers there), so Android is asked anew
     * (it shows its dialog again for a name prefix).
     */
    @Synchronized
    fun connect(holder: String, match: WledAp.SsidMatch, password: String?, again: Boolean = false) {
        holders += holder
        handler.removeCallbacks(linger)
        if (!supported) return
        val st = _state.value
        val running = st is State.Connecting || st is State.Connected || st is State.Lost
        if (running && requested == match to password && !again) return
        stop("new request")
        request(match, password)
    }

    /** [holder] uses the AP that is there now (the request running, or one joined in the settings) without asking again. */
    @Synchronized
    fun hold(holder: String) {
        holders += holder
        handler.removeCallbacks(linger)
    }

    /** [holder] no longer needs the AP; the last one lets it go after [LINGER_MILLIS]. */
    @Synchronized
    fun release(holder: String) {
        if (!holders.remove(holder)) return
        if (holders.isEmpty()) {
            handler.removeCallbacks(linger)
            handler.postDelayed(linger, LINGER_MILLIS)
        }
    }

    /** Lets the AP go now (the user's "disconnect"). */
    @Synchronized
    fun disconnect() {
        holders.clear()
        handler.removeCallbacks(linger)
        stop("disconnected")
    }

    /** Waits until the request is connected or over; true if connected. */
    suspend fun awaitConnected(timeoutMillis: Long): Boolean =
        withTimeoutOrNull(timeoutMillis) { state.first { it is State.Connected || it is State.Unavailable || it is State.Idle } } is State.Connected

    @RequiresApi(29)
    private fun request(match: WledAp.SsidMatch, password: String?) {
        val c = cm ?: return
        val req = try {
            val spec = WifiNetworkSpecifier.Builder().apply {
                when (match) {
                    is WledAp.SsidMatch.Exact -> setSsid(match.text)
                    is WledAp.SsidMatch.Prefix -> setSsidPattern(PatternMatcher(match.text, PatternMatcher.PATTERN_PREFIX))
                }
                if (password != null) setWpa2Passphrase(password)
            }.build()
            NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(spec)
                .build()
        } catch (e: IllegalArgumentException) {
            // a saved password Android does not take (WPA2: 8-63 ASCII characters)
            AppLog.w("wled-ap", "cannot ask for ${match.text}: ${e.message}")
            _state.value = State.Unavailable(match)
            return
        }
        val exact = (match as? WledAp.SsidMatch.Exact)?.text
        // each callback runs under the lock and only while it is the current one: a request
        // stopped meanwhile (released, replaced) must not set its network or state afterwards
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network): Unit = synchronized(this@WledApConnector) {
                if (callback !== this) return
                network = n
                ssid = exact ?: ssid
                AppLog.i("wled-ap", "connected to ${ssid ?: match.text}")
                _state.value = State.Connected(n.networkHandle, ssid, match)
            }

            override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities): Unit = synchronized(this@WledApConnector) {
                if (callback !== this) return
                val s = WledAp.normalizeSsid((caps.transportInfo as? WifiInfo)?.ssid) ?: return
                if (s == ssid) return
                ssid = s
                if (network == n) _state.value = State.Connected(n.networkHandle, s, match)
            }

            override fun onLost(n: Network): Unit = synchronized(this@WledApConnector) {
                if (callback !== this) return
                if (network == n) network = null
                AppLog.w("wled-ap", "lost ${ssid ?: match.text}")
                _state.value = State.Lost(ssid, match)
            }

            override fun onUnavailable(): Unit = synchronized(this@WledApConnector) {
                if (callback !== this) return
                AppLog.w("wled-ap", "unavailable: ${match.text} (not found or cancelled)")
                // Android ended the request itself (nothing to unregister)
                callback = null
                requested = null
                network = null
                _state.value = State.Unavailable(match)
            }
        }
        try {
            callback = cb
            requested = match to password
            ssid = exact
            _state.value = State.Connecting(match)
            AppLog.i("wled-ap", "asking Android for ${if (exact != null) "\"$exact\"" else "an AP starting with \"${match.text}\""}${if (password == null) " (open)" else ""}")
            c.requestNetwork(req, cb)
        } catch (e: Exception) {
            // e.g. SecurityException, or too many requests
            AppLog.w("wled-ap", "request failed: ${e.message ?: e}")
            callback = null
            requested = null
            _state.value = State.Unavailable(match)
        }
    }

    private fun stop(why: String) {
        val cb = callback ?: run {
            if (_state.value !is State.Idle && _state.value !is State.Unavailable) _state.value = State.Idle
            return
        }
        callback = null
        requested = null
        network = null
        ssid = null
        runCatching { cm?.unregisterNetworkCallback(cb) }
        AppLog.i("wled-ap", "released ($why)")
        _state.value = State.Idle
    }

    /** The name of the AP the app's request is connected to, if known. */
    val connectedSsid: String? get() = ssid.takeIf { network != null }

    /**
     * The network to reach a device on the AP [link] through: the app's own request if it is
     * connected (and its name fits, as far as known), else a WLED AP joined in the system settings
     * (its name is not known without the location permission, so any counts), else null.
     */
    fun network(link: ApLink?): Network? {
        val own = network
        if (own != null && (link?.ssid == null || WledAp.matches(WledAp.SsidMatch.Exact(link.ssid), ssid))) return own
        // the own request is another AP: not that one
        return systemApNetwork(except = own)
    }

    /** A Wi-Fi that is a WLED access point (gateway 4.3.2.1 / an address in 4.3.2.0/24), joined any way. */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION") // allNetworks: the only way to list them without a callback
    fun systemApNetwork(except: Network? = null): Network? {
        val c = cm ?: return null
        return runCatching { c.allNetworks.toList() }.getOrDefault(emptyList()).firstOrNull { n ->
            if (n == except) return@firstOrNull false
            val caps = c.getNetworkCapabilities(n) ?: return@firstOrNull false
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@firstOrNull false
            val lp = c.getLinkProperties(n) ?: return@firstOrNull false
            isApLink(lp)
        }
    }

    private fun isApLink(lp: LinkProperties): Boolean = WledAp.isApLink(
        lp.linkAddresses.filter { it.address is Inet4Address }.mapNotNull { a -> a.address.hostAddress?.let { it to a.prefixLength } },
        lp.routes.filter { it.isDefaultRoute }.mapNotNull { r -> r.gateway?.takeIf { it is Inet4Address }?.hostAddress },
    )

    companion object {
        /** Holders. */
        const val FINDER = "finder"
        const val ROOM = "room"
        const val BLINK = "blink"

        /** How long the AP is kept after the last holder let go. */
        const val LINGER_MILLIS = 20_000L

        @Volatile private var instance: WledApConnector? = null

        /**
         * The route for [host] where no context is at hand (the camera identify): bound to a
         * WLED access point if [host] is on one, else null (the default routing).
         */
        fun routeFor(host: String): NetworkRoute? = if (WledAp.isApHost(host)) ApRoute(instance, null) else null

        fun get(context: Context): WledApConnector =
            instance ?: synchronized(this) { instance ?: WledApConnector(context).also { instance = it } }
    }
}

/**
 * The sockets of a device on a WLED access point ([link]; null: any): bound to the AP's network
 * ([WledApConnector.network], looked up at most once a second), failing with "not connected to
 * the WLED access point" while there is none. Never the default routing: 4.3.2.1 would go out to
 * the internet.
 */
class ApRoute(private val connector: WledApConnector?, private val link: ApLink?) : NetworkRoute {
    private var cached: Network? = null
    private var cachedAt = Long.MIN_VALUE / 2

    @Synchronized
    private fun current(): Network? {
        val now = System.nanoTime() / 1_000_000
        if (now - cachedAt > LOOKUP_MILLIS) {
            cached = connector?.network(link)
            cachedAt = now
        }
        return cached
    }

    private fun notConnected() = IOException(WledAp.notConnected(link?.ssid))

    override fun socketFactory(): SocketFactory = current()?.socketFactory ?: throw notConnected()

    override fun bind(socket: DatagramSocket) {
        val n = current() ?: throw notConnected()
        n.bindSocket(socket)
    }

    override fun generation(): Any? = current()?.networkHandle

    private companion object {
        const val LOOKUP_MILLIS = 1_000L
    }
}
