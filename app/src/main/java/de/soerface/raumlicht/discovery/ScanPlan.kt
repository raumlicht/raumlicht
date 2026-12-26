package de.soerface.raumlicht.discovery

/** What kind of network a sweep runs on (for its label). */
enum class NetKind { WIFI, ETHERNET, VPN, HOTSPOT, TETHERING, CUSTOM }

/** IPv4 helpers on unsigned values held in a Long (0..2^32-1). */
object Ipv4 {
    fun parse(ip: String): Long? {
        val p = ip.trim().split('.')
        if (p.size != 4) return null
        var v = 0L
        for (s in p) {
            if (s.isEmpty() || s.length > 3 || !s.all(Char::isDigit)) return null
            val n = s.toInt()
            if (n > 255) return null
            v = (v shl 8) or n.toLong()
        }
        return v
    }

    fun format(v: Long): String = "${(v ushr 24) and 255}.${(v ushr 16) and 255}.${(v ushr 8) and 255}.${v and 255}"
}

/** An IPv4 network `network/prefix`. */
data class Cidr(val network: Long, val prefix: Int) {
    val size: Long get() = 1L shl (32 - prefix)
    val last: Long get() = network + size - 1

    /** First and last address a host can have: without network and broadcast address (except /31, /32). */
    val hostFirst: Long get() = if (prefix <= 30) network + 1 else network
    val hostLast: Long get() = if (prefix <= 30) last - 1 else last
    val hostCount: Long get() = hostLast - hostFirst + 1

    operator fun contains(ip: Long): Boolean = ip in network..last

    override fun toString(): String = "${Ipv4.format(network)}/$prefix"

    companion object {
        /** The network [ip] is in with [prefix] (0..32), or null if [ip] is no IPv4 address. */
        fun of(ip: String, prefix: Int): Cidr? = Ipv4.parse(ip)?.let { of(it, prefix) }

        fun of(ip: Long, prefix: Int): Cidr {
            val p = prefix.coerceIn(0, 32)
            val mask = if (p == 0) 0L else (0xFFFFFFFFL shl (32 - p)) and 0xFFFFFFFFL
            return Cidr(ip and mask, p)
        }
    }
}

/** A connected network as the Android part saw it (ConnectivityManager). */
data class SeenNetwork(
    val kind: NetKind,
    /** Mobile data: never swept. */
    val cellular: Boolean,
    /** Interface names (with stacked ones such as clat's `v4-rmnet0`). */
    val interfaces: List<String>,
    /** Own IPv4 addresses with their prefix length. */
    val addresses: List<Pair<String, Int>>,
    /** IPv4 routes (destination network, prefix length); used for VPNs. */
    val routes: List<Pair<String, Int>> = emptyList(),
    /** Handle of the Android `Network`, to route the sweep through it. */
    val handle: Long? = null,
)

/** A network interface from `java.net.NetworkInterface` (finds the own hotspot and tethering). */
data class SeenInterface(val name: String, val addresses: List<Pair<String, Int>>)

/**
 * One network to sweep. [own] is the phone's address in it (the sweep starts next to it), null
 * for a VPN route. [handle] is the Android network to bind to, null for the default routing.
 */
data class ScanTarget(
    val kind: NetKind,
    val cidr: Cidr,
    val own: Long?,
    val iface: String?,
    val handle: Long?,
) {
    val id: String get() = "$kind $cidr"

    /** All addresses to probe, nearest to [own] first (lazy: a /8 has 16 million). */
    fun order(): Sequence<Long> = ScanPlan.nearest(cidr.hostFirst, cidr.hostLast, own)

    /** The addresses of the automatic sweep. */
    fun autoHosts(): List<Long> = order().take(ScanPlan.AUTO_LIMIT).toList()

    /** The addresses "search further" adds after [autoHosts]. */
    fun moreHosts(): List<Long> = order().drop(ScanPlan.AUTO_LIMIT).take(ScanPlan.MORE_LIMIT - ScanPlan.AUTO_LIMIT).toList()

    /** Whether there is anything beyond [autoHosts]. */
    val partial: Boolean get() = hostCount() > ScanPlan.AUTO_LIMIT

    /** Addresses the network has to probe (without the own one). */
    fun hostCount(): Long = cidr.hostCount - (if (own != null && own in cidr.hostFirst..cidr.hostLast) 1 else 0)
}

/** Which networks the finder sweeps, and in which order. Pure, unit-tested. */
object ScanPlan {
    /** Addresses swept automatically per network: the hosts of a /22. */
    const val AUTO_LIMIT = 1022

    /** At most this many per network with "search further": the hosts of a /20. */
    const val MORE_LIMIT = 4094

    /** A typed-in range may have at most this many addresses (a /20). */
    const val CUSTOM_LIMIT = 4096

    /** Smallest prefix of a VPN route that is swept (its first addresses; larger routes are skipped). */
    private const val MIN_ROUTE_PREFIX = 16

    private val CELLULAR_NAMES = listOf("rmnet", "ccmni", "pdp", "rev_rmnet", "v4-", "clat", "seth", "wwan", "usb_rmnet", "radio")
    private val NEVER_NAMES = listOf("lo", "dummy", "ifb", "sit", "ip6", "gre", "erspan", "tunl", "ip_vti", "p2p", "aware", "nan")

    /** Interfaces ConnectivityManager does not list: the own hotspot and tethering. */
    private val HOTSPOT_NAMES = listOf("ap", "swlan", "softap", "wlan", "wigig")
    private val TETHER_NAMES = listOf("rndis", "usb", "ncm", "bt-pan", "bnep")

    /**
     * The networks to sweep: every non-cellular network of [networks] (Wi-Fi, Ethernet first,
     * then VPN), then interfaces of [interfaces] that no network lists (hotspot, tethering).
     * Mobile data is never swept; a VPN only if a Wi-Fi or Ethernet network is connected (else
     * it runs over mobile data). Link-local (169.254/16), loopback and /31-/32 addresses are
     * skipped; a network that another one already covers is not swept twice.
     */
    fun targets(networks: List<SeenNetwork>, interfaces: List<SeenInterface>): List<ScanTarget> {
        val out = ArrayList<ScanTarget>()
        val cellularIfaces = networks.filter { it.cellular }.flatMap { it.interfaces }.toSet()
        val knownIfaces = networks.flatMap { it.interfaces }.toSet()
        val local = networks.any { !it.cellular && (it.kind == NetKind.WIFI || it.kind == NetKind.ETHERNET) }
        fun add(kind: NetKind, ip: String, prefix: Int, own: Boolean, iface: String?, handle: Long?) {
            val v = Ipv4.parse(ip) ?: return
            // the own network may be large (swept around the own address); a route only up to a /16
            if (prefix !in (if (own) 8 else MIN_ROUTE_PREFIX)..30) return
            if (!usable(v)) return
            val cidr = Cidr.of(v, prefix)
            if (out.any { it.cidr == cidr }) return
            out += ScanTarget(kind, cidr, if (own) v else null, iface, handle)
        }
        val ordered = networks.filterNot { it.cellular }.sortedBy { if (it.kind == NetKind.VPN) 1 else 0 }
        for (n in ordered) {
            if (n.kind == NetKind.VPN && !local) continue
            if (n.interfaces.any { it in cellularIfaces || cellularName(it) }) continue
            val iface = n.interfaces.firstOrNull()
            for ((ip, p) in n.addresses) add(n.kind, ip, p, own = true, iface, n.handle)
            if (n.kind == NetKind.VPN) {
                for ((ip, p) in n.routes) add(n.kind, ip, p, own = false, iface, n.handle)
            }
        }
        for (i in interfaces) {
            if (i.name in knownIfaces || i.name in cellularIfaces) continue
            val kind = interfaceKind(i.name) ?: continue
            for ((ip, p) in i.addresses) add(kind, ip, p, own = true, i.name, null)
        }
        return out
    }

    /**
     * Whether the default network (handle [default]) is a local one: Wi-Fi or Ethernet, or a
     * VPN while a Wi-Fi or Ethernet network is connected. If not (mobile data, or nothing),
     * unbound sockets would go out over mobile data.
     */
    fun defaultIsLocal(networks: List<SeenNetwork>, default: Long?): Boolean {
        val d = networks.firstOrNull { it.handle != null && it.handle == default } ?: return false
        if (d.cellular) return false
        val local = networks.any { !it.cellular && (it.kind == NetKind.WIFI || it.kind == NetKind.ETHERNET) }
        return d.kind == NetKind.WIFI || d.kind == NetKind.ETHERNET || (d.kind == NetKind.VPN && local)
    }

    /** How to reach a typed-in range: through one of the networks, the default routing, or not at all. */
    sealed interface Route {
        data object Default : Route
        data class Bound(val handle: Long) : Route
        data object None : Route
    }

    /**
     * The route for a range starting at [first]: through the network of [targets] it is in;
     * else the default routing if that is local ([defaultLocal]); else through the first Wi-Fi
     * or Ethernet network; else none (only mobile data: never).
     */
    fun routeFor(first: Long, targets: List<ScanTarget>, defaultLocal: Boolean): Route {
        targets.firstOrNull { first in it.cidr }?.let { t -> return t.handle?.let { Route.Bound(it) } ?: Route.Default }
        if (defaultLocal) return Route.Default
        return targets.firstOrNull { (it.kind == NetKind.WIFI || it.kind == NetKind.ETHERNET) && it.handle != null }
            ?.let { Route.Bound(it.handle!!) } ?: Route.None
    }

    /**
     * Whether [host] (from a WLED's node list) may be probed with the default routing: always if
     * that is local, else only inside one of [targets] (not out over mobile data).
     */
    fun mayProbe(host: String, targets: List<ScanTarget>, defaultLocal: Boolean): Boolean {
        if (defaultLocal) return true
        val ip = Ipv4.parse(host.substringBefore(':')) ?: return false
        return targets.any { ip in it.cidr }
    }

    /** Hotspot, tethering or Ethernet by name; null for interfaces never swept (cellular, loopback, …). */
    fun interfaceKind(name: String): NetKind? {
        val n = name.lowercase()
        if (cellularName(n) || NEVER_NAMES.any { n.startsWith(it) } || n.startsWith("tun")) return null
        return when {
            TETHER_NAMES.any { n.startsWith(it) } -> NetKind.TETHERING
            HOTSPOT_NAMES.any { n.startsWith(it) } -> NetKind.HOTSPOT
            n.startsWith("eth") -> NetKind.ETHERNET
            else -> null
        }
    }

    fun cellularName(name: String): Boolean = name.lowercase().let { n -> CELLULAR_NAMES.any { n.startsWith(it) } }

    /** Not loopback, link-local, multicast, "this network" or broadcast. */
    private fun usable(ip: Long): Boolean {
        val a = ip ushr 24
        val b = (ip ushr 16) and 255
        return a != 0L && a != 127L && a < 224 && !(a == 169L && b == 254L)
    }

    /**
     * The addresses [first]..[last], nearest to [center] first (lower one first on a tie),
     * without [center] itself; ascending from [first] without a center (or one outside).
     */
    fun nearest(first: Long, last: Long, center: Long?): Sequence<Long> = sequence {
        if (first > last) return@sequence
        if (center == null || center !in first..last) {
            var v = first
            while (v <= last) yield(v++)
            return@sequence
        }
        var d = 1L
        while (center - d >= first || center + d <= last) {
            if (center - d >= first) yield(center - d)
            if (center + d <= last) yield(center + d)
            d++
        }
    }

    /** Round robin over [lists]: one of each in turn, so a long list does not hold up the others. */
    fun <T> interleave(lists: List<List<T>>): List<T> {
        val out = ArrayList<T>(lists.sumOf { it.size })
        val max = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until max) for (l in lists) if (i < l.size) out += l[i]
        return out
    }

    /** Drops addresses an earlier list already has (two networks covering the same addresses). */
    fun withoutDuplicates(lists: List<List<Long>>, already: Set<Long> = emptySet()): List<List<Long>> {
        val seen = HashSet(already)
        return lists.map { l -> l.filter { seen.add(it) } }
    }
}

/** A range typed in by the user: CIDR, from–to, or one address. */
object RangeInput {
    sealed interface Result
    data class Ok(val first: Long, val last: Long) : Result {
        val size: Long get() = last - first + 1
        fun hosts(): List<Long> = (first..last).toList()
        override fun toString(): String = if (first == last) Ipv4.format(first) else "${Ipv4.format(first)} – ${Ipv4.format(last)}"
    }
    data object Invalid : Result
    data class TooLarge(val size: Long) : Result
    /** The range could only be reached over mobile data (set by the caller, not by [parse]). */
    data object NoNetwork : Result

    /**
     * `10.0.0.0/22` (network and broadcast address left out), `10.0.0.20-10.0.0.80`,
     * `10.0.0.20-80` (last part only), `10.0.0.20 – 10.0.0.80`, or a single address. At most
     * [ScanPlan.CUSTOM_LIMIT] addresses.
     */
    fun parse(text: String): Result {
        val t = text.trim().replace('–', '-').replace('—', '-').replace(" ", "")
        if (t.isEmpty()) return Invalid
        val r: Ok = when {
            '/' in t -> {
                val (ip, p) = t.split('/', limit = 2)
                val prefix = p.toIntOrNull()?.takeIf { it in 0..32 } ?: return Invalid
                val c = Cidr.of(Ipv4.parse(ip) ?: return Invalid, prefix)
                Ok(c.hostFirst, c.hostLast)
            }
            '-' in t -> {
                val (a, b) = t.split('-', limit = 2)
                val from = Ipv4.parse(a) ?: return Invalid
                val to = Ipv4.parse(b) ?: b.toIntOrNull()?.takeIf { it in 0..255 && b.length <= 3 }?.let { (from and 0xFFFFFF00L) or it.toLong() } ?: return Invalid
                if (to < from) return Invalid
                Ok(from, to)
            }
            else -> Ipv4.parse(t)?.let { Ok(it, it) } ?: return Invalid
        }
        return if (r.size > ScanPlan.CUSTOM_LIMIT) TooLarge(r.size) else r
    }
}
