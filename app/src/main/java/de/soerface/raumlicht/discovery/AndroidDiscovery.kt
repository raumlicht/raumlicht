package de.soerface.raumlicht.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import de.soerface.raumlicht.wled.WledClient
import de.soerface.raumlicht.wled.WledInfo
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
import java.net.Inet4Address
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** [WledProbe] over HTTP with short timeouts (most addresses of a sweep do not answer at all). */
class HttpWledProbe(
    private val http: OkHttpClient = WledClient.defaultHttpClient.newBuilder()
        .connectTimeout(700, TimeUnit.MILLISECONDS)
        .readTimeout(1_200, TimeUnit.MILLISECONDS)
        .callTimeout(1_500, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build(),
) : WledProbe {
    override suspend fun info(host: String): WledInfo? = try {
        WledClient(host, http).info()
    } catch (e: Exception) {
        null
    }

    override suspend fun nodes(host: String): List<String> = try {
        WledClient(host, http).nodes().map { it.ip }.filter { it.isNotBlank() }
    } catch (e: Exception) {
        emptyList()
    }
}

/** The phone's own IPv4 address on Wi-Fi (or Ethernet) and its prefix length, or null. */
data class OwnAddress(val ip: String, val prefixLength: Int)

object LocalNetworkInfo {
    fun ownAddress(context: Context): OwnAddress? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val networks = listOfNotNull(cm.activeNetwork) + cm.allNetworks.toList()
        for (n in networks.distinct()) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue
            val lp = cm.getLinkProperties(n) ?: continue
            val a = lp.linkAddresses.firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress } ?: continue
            return OwnAddress(a.address.hostAddress ?: continue, a.prefixLength)
        }
        return null
    }
}

/**
 * mDNS browsing for `_wled._tcp` with [NsdManager]: emits the address of every WLED service that
 * resolves, until the flow is cancelled. Resolving is done one at a time (older Android rejects
 * concurrent resolves).
 */
class MdnsBrowser(context: Context) {
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val resolveMutex = Mutex()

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
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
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
                    val addr = if (Build.VERSION.SDK_INT >= 34) {
                        serviceInfo.hostAddresses.firstOrNull { it is Inet4Address } ?: serviceInfo.hostAddresses.firstOrNull()
                    } else serviceInfo.host
                    val port = serviceInfo.port
                    val host = addr?.hostAddress?.let { if (port != 80 && port > 0) "$it:$port" else it }
                    if (cont.isActive) cont.resume(host)
                }
            })
        } catch (e: Exception) {
            if (cont.isActive) cont.resume(null)
        }
    }

    companion object {
        const val SERVICE_TYPE = "_wled._tcp."
    }
}
