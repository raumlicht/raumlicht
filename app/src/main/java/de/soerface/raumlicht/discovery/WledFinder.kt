package de.soerface.raumlicht.discovery

import de.soerface.raumlicht.rooms.Mac
import de.soerface.raumlicht.wled.WledInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** How a device was found. */
enum class FoundVia { MDNS, SWEEP, NODES, MANUAL }

/** A WLED device the finder saw. */
data class FoundDevice(
    val host: String,
    val info: WledInfo,
    val via: Set<FoundVia>,
) {
    /** 12 hex digits, or null if the device reports none. */
    val mac: String? get() = Mac.normalize(info.mac)

    /** Identity for de-duplication: the MAC, else the host. */
    val key: String get() = mac ?: "host:$host"
}

/** The calls the finder makes to a host; [de.soerface.raumlicht.wled.WledClient] on the phone, fakes in tests. */
interface WledProbe {
    /** `/json/info` of [host], or null if it does not answer (in time) or is no WLED. */
    suspend fun info(host: String): WledInfo?

    /** Hosts from `/json/nodes` of [host] (other WLEDs it knows), empty on any error. */
    suspend fun nodes(host: String): List<String>
}

/**
 * Finds WLED devices on the current network. Candidates come from mDNS ([offer] with
 * [FoundVia.MDNS]), a sweep over the own subnet ([sweep]) and the node lists of found devices;
 * every candidate is checked with `/json/info` (brand "WLED"). Results are de-duplicated by MAC:
 * the same device seen under two addresses (mDNS name and IP, or an IP that changed) is one entry.
 *
 * @param concurrency at most this many probes at the same time
 * @param probeTimeoutMillis a probe that takes longer counts as no answer
 */
class WledFinder(
    private val probe: WledProbe,
    private val concurrency: Int = 48,
    private val probeTimeoutMillis: Long = 1_500,
    private val askNodes: Boolean = true,
) {
    private val _found = MutableStateFlow<List<FoundDevice>>(emptyList())
    /** Devices found so far, in the order they were found. */
    val found: StateFlow<List<FoundDevice>> = _found.asStateFlow()

    private val _probed = MutableStateFlow(0)
    /** Probes finished (for progress). */
    val probed: StateFlow<Int> = _probed.asStateFlow()

    private val semaphore = Semaphore(concurrency)
    private val asked = HashSet<String>()
    private val nodesAsked = HashSet<String>()

    @Volatile var maxInFlight = 0
        private set
    private var inFlight = 0

    /** Forgets everything (a new scan). */
    fun reset() {
        synchronized(asked) {
            asked.clear()
            nodesAsked.clear()
        }
        _found.value = emptyList()
        _probed.value = 0
    }

    /** Probes all [hosts] (bounded concurrency) and returns when done. */
    suspend fun sweep(hosts: List<String>) = coroutineScope {
        for (h in hosts) launch { check(h, FoundVia.SWEEP) }
    }

    /** Probes one candidate (from mDNS, a node list or typed in). Returns the device if it is a WLED. */
    suspend fun offer(host: String, via: FoundVia): FoundDevice? = check(host, via)

    private suspend fun check(host: String, via: FoundVia): FoundDevice? {
        val h = host.trim().trimEnd('.')
        if (h.isEmpty()) return null
        val first = synchronized(asked) { asked.add(h.lowercase()) }
        if (!first) {
            // already probed (or being probed): just note the extra source
            val existing = _found.value.firstOrNull { it.host.equals(h, ignoreCase = true) } ?: return null
            add(existing.copy(via = existing.via + via))
            return existing
        }
        val info = semaphore.withPermit {
            synchronized(this) { inFlight++; if (inFlight > maxInFlight) maxInFlight = inFlight }
            try {
                withTimeoutOrNull(probeTimeoutMillis) {
                    try {
                        probe.info(h)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
            } finally {
                synchronized(this) { inFlight-- }
                _probed.update { it + 1 }
            }
        }
        if (info == null || !isWled(info)) return null
        val device = add(FoundDevice(h, info, setOf(via)))
        if (askNodes && synchronized(asked) { nodesAsked.add(device.key) }) {
            val nodes = withTimeoutOrNull(probeTimeoutMillis) {
                try {
                    probe.nodes(h)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
            }.orEmpty()
            coroutineScope { for (n in nodes) launch { check(n, FoundVia.NODES) } }
        }
        return device
    }

    /** Adds or merges [d] by its key; returns the merged entry. */
    private fun add(d: FoundDevice): FoundDevice {
        var result = d
        _found.update { list ->
            val i = list.indexOfFirst { it.key == d.key }
            if (i < 0) list + d
            else {
                val old = list[i]
                // prefer a numeric address over a name (mDNS), and the fresher info
                val host = if (isIpv4(old.host) && !isIpv4(d.host)) old.host else d.host
                result = FoundDevice(host, d.info, old.via + d.via)
                list.toMutableList().also { it[i] = result }
            }
        }
        return result
    }

    companion object {
        /** WLED says so in `brand`; very old firmware has no brand but a build id and an LED count. */
        fun isWled(info: WledInfo): Boolean =
            info.brand.equals("WLED", ignoreCase = true) || (info.brand.isEmpty() && info.vid > 0 && info.leds.count > 0)

        fun isIpv4(host: String): Boolean {
            val p = host.split('.')
            return p.size == 4 && p.all { s -> s.toIntOrNull()?.let { it in 0..255 } == true && s.isNotEmpty() }
        }
    }
}

/** The addresses to sweep: the own /24 (or the own subnet if it is smaller), without the own address. */
object Subnet {
    fun toInt(ip: String): Int? {
        if (!WledFinder.isIpv4(ip)) return null
        return ip.split('.').fold(0) { acc, s -> (acc shl 8) or s.toInt() }
    }

    fun toIp(v: Int): String = "${(v ushr 24) and 255}.${(v ushr 16) and 255}.${(v ushr 8) and 255}.${v and 255}"

    /**
     * Hosts of the subnet of [ownIp] with [prefixLength], limited to its /24: network and
     * broadcast address and [ownIp] itself excluded. Ordered by distance from [ownIp] (small
     * networks hand out addresses near each other).
     */
    fun hosts(ownIp: String, prefixLength: Int): List<String> {
        val own = toInt(ownIp) ?: return emptyList()
        val prefix = prefixLength.coerceIn(24, 30)
        val mask = (-1 shl (32 - prefix))
        val network = own and mask
        val size = 1 shl (32 - prefix)
        val hosts = (1 until size - 1).map { network + it }.filter { it != own }
        return hosts.sortedBy { kotlin.math.abs(it - own) }.map(::toIp)
    }
}
