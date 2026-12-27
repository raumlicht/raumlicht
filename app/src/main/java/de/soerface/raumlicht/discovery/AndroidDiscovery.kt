package de.soerface.raumlicht.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import de.soerface.raumlicht.wled.WledClient
import de.soerface.raumlicht.wled.WledInfo
import de.soerface.raumlicht.wled.routedThrough
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * [WledProbe] over HTTP with short timeouts (most addresses of a sweep do not answer at all).
 * Addresses on a WLED access point (4.3.2.x, [WledAp.isApHost]) go through [apHttp] (bound to
 * the AP, see [ApRoute]) if given: never through the default routing, where 4.3.2.1 is an
 * internet address. A probe bound to one network ([LocalNetworkInfo.probeFor]) needs none.
 */
class HttpWledProbe(
    val http: OkHttpClient = WledClient.defaultHttpClient.newBuilder()
        .connectTimeout(700, TimeUnit.MILLISECONDS)
        .readTimeout(1_200, TimeUnit.MILLISECONDS)
        .callTimeout(1_500, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build(),
    private val apHttp: OkHttpClient? = null,
) : WledProbe {
    /** This probe, with 4.3.2.x reached through [route] (a WLED access point). */
    fun withAp(route: de.soerface.raumlicht.wled.NetworkRoute): HttpWledProbe = HttpWledProbe(http, http.routedThrough(route))

    private fun clientFor(host: String): OkHttpClient = if (apHttp != null && WledAp.isApHost(host)) apHttp else http

    override suspend fun info(host: String): WledInfo? = try {
        WledClient(host, clientFor(host)).info()
    } catch (e: Exception) {
        null
    }

    override suspend fun nodes(host: String): List<String> = try {
        WledClient(host, clientFor(host)).nodes().map { it.ip }.filter { it.isNotBlank() }
    } catch (e: Exception) {
        emptyList()
    }
}

/** What [LocalNetworkInfo.snapshot] saw: the input of [ScanPlan.targets]. */
data class NetworkSnapshot(
    val networks: List<SeenNetwork>,
    val interfaces: List<SeenInterface>,
    /** Handle of the default network, null if there is none. */
    val default: Long? = null,
)

object LocalNetworkInfo {
    /** The phone's networks (ConnectivityManager) and IPv4 interfaces (NetworkInterface: hotspot, tethering). */
    @Suppress("DEPRECATION") // allNetworks: there is no other way to list every network without a callback
    fun snapshot(context: Context): NetworkSnapshot {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val networks = cm?.let { c ->
            (listOfNotNull(c.activeNetwork) + runCatching { c.allNetworks.toList() }.getOrDefault(emptyList())).distinct().mapNotNull { n ->
                val caps = c.getNetworkCapabilities(n) ?: return@mapNotNull null
                val lp = c.getLinkProperties(n) ?: return@mapNotNull null
                // the own hotspot / tethering, listed as a network since Android 15
                val localOnly = Build.VERSION.SDK_INT >= 35 && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_LOCAL_NETWORK)
                // TRANSPORT_VPN is set on every VPN network (the same as NET_CAPABILITY_NOT_VPN missing);
                // a VPN also reports its underlying transport (Wi-Fi), so it is checked first
                val kind = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> NetKind.VPN
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetKind.WIFI
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) || caps.hasTransport(NetworkCapabilities.TRANSPORT_USB) -> NetKind.ETHERNET
                    // Bluetooth tethering of the phone itself (local-only): ScanPlan.kindOf makes it TETHERING
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) && localOnly -> NetKind.ETHERNET
                    else -> null
                }
                // mobile data, and anything we do not know (satellite, …): never swept
                val cellular = kind == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                // stacked links (clat's v4-rmnet0) are hidden API; ScanPlan knows them by name
                val ifaces = listOfNotNull(lp.interfaceName)
                SeenNetwork(
                    kind = kind ?: NetKind.CUSTOM,
                    cellular = cellular,
                    interfaces = ifaces,
                    addresses = lp.linkAddresses.filter { it.address is Inet4Address }.mapNotNull { a -> a.address.hostAddress?.let { it to a.prefixLength } },
                    routes = lp.routes.filter { !it.isDefaultRoute && it.destination.address is Inet4Address }
                        .mapNotNull { r -> r.destination.address.hostAddress?.let { it to r.destination.prefixLength } },
                    handle = n.networkHandle,
                    localOnly = localOnly,
                    hasDefaultRoute = lp.routes.any { it.isDefaultRoute },
                    hasIpv6 = lp.linkAddresses.any { a -> a.address.let { it is Inet6Address && !it.isLinkLocalAddress } },
                    hasNat64 = Build.VERSION.SDK_INT >= 30 && lp.nat64Prefix != null,
                    gateways = lp.routes.filter { it.isDefaultRoute }.mapNotNull { r -> r.gateway?.takeIf { it is Inet4Address }?.hostAddress },
                )
            }
        }.orEmpty()
        val interfaces = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }.map { i ->
                SeenInterface(i.name, i.interfaceAddresses.filter { it.address is Inet4Address }.mapNotNull { a -> a.address.hostAddress?.let { it to a.networkPrefixLength.toInt() } })
            }
        } catch (e: Exception) {
            emptyList()
        }
        return NetworkSnapshot(networks, interfaces, cm?.activeNetwork?.networkHandle)
    }

    /**
     * The Android network [handle] if the app may bind its sockets to it, else null: the network
     * is gone, or a VPN that does not allow bypassing applies to the app (Android refuses with
     * EPERM; the own hotspot has no network to bind to before Android 15 anyway).
     */
    fun bindable(context: Context, handle: Long?): Network? {
        handle ?: return null
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        @Suppress("DEPRECATION")
        val network = runCatching { cm.allNetworks.firstOrNull { it.networkHandle == handle } }.getOrNull() ?: return null
        return try {
            Socket().use { network.bindSocket(it) }
            network
        } catch (e: Exception) {
            null
        }
    }

    /** A probe bound to [network] (see [bindable]), or [fallback] (default routing) without one. */
    fun probeFor(network: Network?, fallback: HttpWledProbe): HttpWledProbe =
        network?.let { HttpWledProbe(fallback.http.newBuilder().socketFactory(it.socketFactory).build()) } ?: fallback

    /**
     * The phone's address the default routing would send to [ip] from (a UDP socket connected
     * to it: nothing is sent), or null.
     */
    fun sourceAddressFor(ip: String): String? = try {
        DatagramSocket().use { s ->
            s.connect(InetAddress.getByName(ip.substringBefore(':')), 80)
            s.localAddress?.takeIf { !it.isAnyLocalAddress }?.hostAddress
        }
    } catch (e: Exception) {
        null
    }

    /** The Android networks to browse mDNS on separately (Android 14+), by handle. */
    @Suppress("DEPRECATION")
    fun networks(context: Context, handles: Collection<Long>): List<Network> {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return emptyList()
        return runCatching { cm.allNetworks.filter { it.networkHandle in handles } }.getOrDefault(emptyList())
    }
}

/**
 * mDNS browsing for `_wled._tcp` with [NsdManager]: emits the address of every WLED service that
 * resolves, until the flow is cancelled. On Android 14+ it browses on [network] (null: Android's
 * default); before that always on the default network. Resolving is done one at a time (older Android rejects
 * concurrent resolves).
 */
class MdnsBrowser(context: Context, private val network: Network? = null) {
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager

    fun hosts(): Flow<String> = callbackFlow {
        val manager = nsd ?: run {
            close()
            return@callbackFlow
        }
        val scope = this
        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                close()
            }

            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String?) {}
            override fun onDiscoveryStopped(serviceType: String?) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo?) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                scope.launch(Dispatchers.IO) {
                    val host = resolveMutex.withLock { withTimeoutOrNull(3_000) { resolve(manager, serviceInfo) } }
                    if (host != null) trySend(host)
                }
            }
        }
        try {
            if (network != null && Build.VERSION.SDK_INT >= 34) {
                manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, network, { it.run() }, listener)
            } else {
                manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            }
        } catch (e: Exception) {
            close()
            return@callbackFlow
        }
        awaitClose { runCatching { manager.stopServiceDiscovery(listener) } }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(manager: NsdManager, info: NsdServiceInfo): String? = suspendCancellableCoroutine { cont ->
        try {
            manager.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                    if (cont.isActive) cont.resume(null)
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val all = if (Build.VERSION.SDK_INT >= 34) serviceInfo.hostAddresses else listOfNotNull(serviceInfo.host)
                    val addr = MdnsAddress.pick(all)
                    if (addr == null && all.isNotEmpty()) {
                        de.soerface.raumlicht.diag.AppLog.w("finder", "mDNS ${serviceInfo.serviceName}: only link-local addresses (${all.joinToString { it.hostAddress.orEmpty() }}), skipped")
                    }
                    val host = addr?.hostAddress?.let { de.soerface.raumlicht.wled.WledClient.hostWithPort(it, serviceInfo.port) }
                    if (cont.isActive) cont.resume(host)
                }
            })
        } catch (e: Exception) {
            if (cont.isActive) cont.resume(null)
        }
    }

    companion object {
        const val SERVICE_TYPE = "_wled._tcp."

        /** One resolve at a time over all browsers (older Android rejects concurrent resolves). */
        private val resolveMutex = Mutex()
    }
}
