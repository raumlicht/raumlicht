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
    /**
     * The network it was found on ([SweepPart.network]), null for the default routing (mDNS,
     * typed in). Two networks may use the same addresses (the Wi-Fi and a VPN's LAN both
     * 192.168.178.0/24): the same address there can be two devices.
     */
    val network: String? = null,
) {
    /** 12 hex digits, or null if the device reports none. */
    val mac: String? get() = Mac.normalize(info.mac)

    /** Identity for de-duplication: the MAC, else the host on its network. */
    val key: String get() = mac ?: "host:${network.orEmpty()}|$host"
}

/**
 * Hosts of one network to sweep, counted under [id], probed through [probe] (null: the
 * finder's). Addresses are asked once per [network] (null: the default routing).
 */
class SweepPart(val id: String, val hosts: List<String>, val probe: WledProbe? = null, val network: String? = null)

/** The calls the finder makes to a host; [de.soerface.raumlicht.wled.WledClient] on the phone, fakes in tests. */
interface WledProbe {
    /** `/json/info` of [host], or null if it does not answer (in time) or is no WLED. */
    suspend fun info(host: String): WledInfo?

    /** Hosts from `/json/nodes` of [host] (other WLEDs it knows), empty on any error. */
    suspend fun nodes(host: String): List<String>
}

/**
 * Finds WLED devices on the phone's networks. Candidates come from mDNS ([offer] with
 * [FoundVia.MDNS]), sweeps over address ranges ([sweepParts], planned by [ScanPlan]) and the
 * node lists of found devices;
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
    /** Hosts from node lists that may be probed (e.g. not out over mobile data); set per search. */
    @Volatile var nodeFilter: (String) -> Boolean = { true }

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
        _progress.value = emptyMap()
    }

    private val _progress = MutableStateFlow<Map<String, Int>>(emptyMap())
    /** Addresses done per [SweepPart.id] (probed, or skipped because another source asked first). */
    val progress: StateFlow<Map<String, Int>> = _progress.asStateFlow()

    /** Probes all [hosts] (bounded concurrency) and returns when done. */
    suspend fun sweep(hosts: List<String>) = sweepParts(listOf(SweepPart("", hosts)))

    /**
     * Probes the hosts of all [parts] at once, taking one of each part in turn (the concurrency
     * is shared, so no network waits for another to finish). Each part probes (and asks node
     * lists) through its own [SweepPart.probe], e.g. bound to its network.
     */
    suspend fun sweepParts(parts: List<SweepPart>) = coroutineScope {
        val jobs = ScanPlan.interleave(parts.map { p -> p.hosts.map { p to it } })
        for ((p, h) in jobs) launch {
            try {
                check(h, FoundVia.SWEEP, p.probe ?: probe, p.network)
            } finally {
                _progress.update { it + (p.id to (it[p.id] ?: 0) + 1) }
            }
        }
    }

    /** Probes one candidate (from mDNS, a node list or typed in). Returns the device if it is a WLED. */
    suspend fun offer(host: String, via: FoundVia): FoundDevice? = check(host, via, probe, null)

    private suspend fun check(host: String, via: FoundVia, probe: WledProbe, network: String?): FoundDevice? {
        val h = host.trim().trimEnd('.')
        if (h.isEmpty()) return null
        val first = synchronized(asked) { asked.add("${network.orEmpty()}|${h.lowercase()}") }
        if (!first) {
            // already probed (or being probed) on this network: just note the extra source
            val existing = _found.value.firstOrNull { it.host.equals(h, ignoreCase = true) && it.network == network } ?: return null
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
        val device = add(FoundDevice(h, info, setOf(via), network))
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
            coroutineScope { for (n in nodes.filter { nodeFilter(it) }) launch { check(n, FoundVia.NODES, probe, network) } }
        }
        return device
    }

    /** Lists a WLED whose [info] was asked for already (a typed-in address). */
    fun put(host: String, info: WledInfo, via: FoundVia): FoundDevice = add(FoundDevice(host, info, setOf(via)))

    /** Adds or merges [d] by its key; returns the merged entry. */
    private fun add(d: FoundDevice): FoundDevice {
        var result = d
        _found.update { list ->
            val i = list.indexOfFirst { it.key == d.key }
            if (i < 0) list + d
            else {
                val old = list[i]
                // prefer a numeric address over a name (mDNS), and the fresher info
                val host = when {
                    old.network != null && old.network != d.network -> old.host
                    isIpv4(old.host) && !isIpv4(d.host) -> old.host
                    else -> d.host
                }
                // the same device (MAC) on two networks: it keeps the network it was first found on
                result = FoundDevice(host, d.info, old.via + d.via, old.network ?: d.network)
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
