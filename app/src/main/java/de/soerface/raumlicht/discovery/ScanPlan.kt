package de.soerface.raumlicht.discovery

/** What kind of network a sweep runs on (for its label). */
enum class NetKind { WIFI, ETHERNET, VPN, HOTSPOT, TETHERING, CUSTOM, WLED_AP }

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
    /**
     * A local-only network (NET_CAPABILITY_LOCAL_NETWORK, Android 15+): the phone's own
     * hotspot or tethering, which newer Android lists with TRANSPORT_WIFI / USB.
     */
    val localOnly: Boolean = false,
    /** Has a default route (a Wi-Fi the phone is a client of has one; its own hotspot not). */
    val hasDefaultRoute: Boolean = true,
    /** Has an IPv6 address that is not link-local: an IPv6-only network that works. */
    val hasIpv6: Boolean = false,
    /** Android found NAT64 on it (API 30+). Only logged. */
    val hasNat64: Boolean = false,
    /** Gateways of its default routes (IPv4): 4.3.2.1 on a WLED access point. */
    val gateways: List<String> = emptyList(),
)

/**
 * A connected VPN that is not swept: it has only a single address (/32, /31) or only a
 * default route (full tunnel, typical for WireGuard, Tailscale), or it would run over mobile
 * data ([overMobileData]). Shown with [address] and the hint to enter a range; [suggestion]
 * (the /24 of its address) prefills the range field.
 */
data class VpnHint(val iface: String?, val address: String?, val suggestion: String?, val overMobileData: Boolean)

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
    /** The phone's own addresses on this network (to tell which network the routing picks). */
    val localAddresses: List<String> = emptyList(),
) {
    val id: String get() = "$kind $cidr"

    /** Unique per network: two networks may have the same [cidr] (Wi-Fi and a VPN's LAN). */
    val key: String get() = "$id@${handle ?: iface}"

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
    /** VPN interfaces (only used when ConnectivityManager does not list the VPN). */
    private val VPN_NAMES = listOf("tun", "wg", "ppp", "ipsec", "tailscale", "nordlynx", "utun", "zt")
    private val TETHER_NAMES = listOf("rndis", "usb", "ncm", "bt-pan", "bnep")

    /**
     * The networks to sweep: every non-cellular network of [networks] (Wi-Fi, Ethernet first,
     * then VPN), then interfaces of [interfaces] that no network lists (hotspot, tethering).
     * Mobile data is never swept; a VPN only if a Wi-Fi or Ethernet network is connected (else
     * it runs over mobile data). Link-local (169.254/16), loopback and /31-/32 addresses are
     * skipped; a network that another one already covers is not swept twice.
     */
    fun targets(seen: List<SeenNetwork>, interfaces: List<SeenInterface>): List<ScanTarget> {
        val networks = live(seen, interfaces)
        val out = ArrayList<ScanTarget>()
        val cellularIfaces = networks.filter { it.cellular }.flatMap { it.interfaces }.toSet()
        val knownIfaces = networks.flatMap { it.interfaces }.toSet()
        val local = hasLocal(networks)
        fun add(kind: NetKind, ip: String, prefix: Int, own: Boolean, iface: String?, handle: Long?, local: List<String>) {
            val v = Ipv4.parse(ip) ?: return
            // the own network may be large (swept around the own address); a route only up to a /16
            if (prefix !in (if (own) 8 else MIN_ROUTE_PREFIX)..30) return
            if (!usable(v)) return
            val cidr = Cidr.of(v, prefix)
            // once per network; the same range on another network is another network (the Wi-Fi
            // at home and a VPN to a FRITZ!Box both 192.168.178.0/24): swept on each, bound to it
            // (a network is its interface: getAllNetworks may also list a lingering agent of the same wlan0)
            if (out.any { it.cidr == cidr && (if (iface != null) it.iface == iface else it.handle == handle) }) return
            out += ScanTarget(kind, cidr, if (own) v else null, iface, handle, local)
        }
        val ordered = networks.filterNot { it.cellular }.sortedBy { if (it.kind == NetKind.VPN) 1 else 0 }
        for (n in ordered) {
            if (n.kind == NetKind.VPN && !local) continue
            if (n.interfaces.any { it in cellularIfaces || cellularName(it) }) continue
            val iface = n.interfaces.firstOrNull()
            val kind = kindOf(n, networks)
            val local = n.addresses.map { it.first }
            for ((ip, p) in n.addresses) add(kind, ip, p, own = true, iface, n.handle, local)
            if (n.kind == NetKind.VPN) {
                for (ip in singleAddressLans(n)) add(kind, ip, 24, own = true, iface, n.handle, local)
                for ((ip, p) in n.routes) add(kind, ip, p, own = false, iface, n.handle, local)
            }
        }
        for (i in interfaces) {
            if (i.name in knownIfaces || i.name in cellularIfaces) continue
            val kind = interfaceKind(i.name) ?: continue
            if (kind == NetKind.VPN && !local) continue
            for ((ip, p) in i.addresses) add(kind, ip, p, own = true, i.name, null, i.addresses.map { it.first })
        }
        return out
    }

    /**
     * Single private addresses (/31, /32) of VPN [n] whose /24 the VPN routes (a route that
     * contains it, or its default route). A FRITZ!Box IPsec VPN, for one, gives the phone a /32
     * from its own LAN, and that LAN is where the strips are.
     */
    fun singleAddressLans(n: SeenNetwork): List<String> = n.addresses.filter { (ip, p) ->
        val v = Ipv4.parse(ip) ?: return@filter false
        if (p < 31 || !private(v)) return@filter false
        val lan = Cidr.of(v, 24)
        n.hasDefaultRoute || n.routes.any { (r, rp) -> rp <= 24 && Cidr.of(r, rp)?.let { lan.network in it } == true }
    }.map { it.first }

    /** 10/8, 172.16/12, 192.168/16. */
    private fun private(ip: Long): Boolean {
        val a = ip ushr 24
        val b = (ip ushr 16) and 255
        return a == 10L || (a == 172L && b in 16..31) || (a == 192L && b == 168L)
    }

    /**
     * [networks] without stale ones: getAllNetworks may still list an agent of an interface
     * that is down or has other addresses now (seen on Android 13: a "CONNECTING" Wi-Fi agent
     * with the old address after the Wi-Fi client was switched off for the hotspot). A
     * network counts if one of its IPv4 addresses is on one of its interfaces; if the
     * interfaces could not be listed at all, every network counts.
     */
    fun live(networks: List<SeenNetwork>, interfaces: List<SeenInterface>): List<SeenNetwork> {
        if (interfaces.isEmpty()) return networks
        val onIface = interfaces.associate { i -> i.name to i.addresses.map { it.first }.toSet() }
        return networks.filter { n ->
            n.cellular || n.addresses.isEmpty() || n.addresses.any { (ip, _) -> n.interfaces.any { ip in onIface[it].orEmpty() } }
        }
    }

    /**
     * The kind a network is shown as. Newer Android lists the phone's own hotspot as a network
     * with TRANSPORT_WIFI: it is a hotspot if it is local-only, or if it has no default route
     * while another Wi-Fi (the one the phone is a client of) has one. USB/Ethernet that is
     * local-only is tethering.
     */
    fun kindOf(n: SeenNetwork, networks: List<SeenNetwork>): NetKind = when {
        // a WLED's own access point (no internet; the app's own request or joined in the settings)
        n.kind == NetKind.WIFI && !n.cellular && WledAp.isApLink(n.addresses, n.gateways) -> NetKind.WLED_AP
        n.kind == NetKind.WIFI && n.localOnly -> NetKind.HOTSPOT
        n.kind == NetKind.WIFI && !n.hasDefaultRoute &&
            networks.any { it !== n && it.kind == NetKind.WIFI && !it.cellular && !it.localOnly && it.hasDefaultRoute } -> NetKind.HOTSPOT
        n.kind == NetKind.ETHERNET && n.localOnly -> NetKind.TETHERING
        else -> n.kind
    }

    /** A Wi-Fi or Ethernet the phone is a client of is connected (not just its own hotspot). */
    private fun hasLocal(networks: List<SeenNetwork>): Boolean =
        networks.any { !it.cellular && kindOf(it, networks).let { k -> k == NetKind.WIFI || k == NetKind.ETHERNET } }

    /**
     * Whether a WLED access point is connected (asked for by the app, or joined in the system
     * settings): devices there (4.3.2.1) are reached bound to it.
     */
    fun wledAps(seen: List<SeenNetwork>, interfaces: List<SeenInterface>): List<SeenNetwork> {
        val networks = live(seen, interfaces)
        return networks.filter { kindOf(it, networks) == NetKind.WLED_AP }
    }

    /**
     * A Wi-Fi or Ethernet network works over IPv6 but there is nothing to sweep ([targets] is
     * empty): IPv6-only or "IPv6-mostly", where Android turns IPv4 off. A network without IPv4
     * alone is not enough: one that is still connecting, whose DHCP failed or that lingers
     * after a disconnect has none either. It needs an IPv6 address beyond link-local and, if
     * the interfaces could be listed, its interface up.
     */
    fun localWithoutIpv4(seen: List<SeenNetwork>, interfaces: List<SeenInterface>, targets: List<ScanTarget>): Boolean {
        if (targets.isNotEmpty()) return false
        val up = interfaces.map { it.name }.toSet()
        val networks = live(seen, interfaces)
        return networks.any { n ->
            !n.cellular && n.hasIpv6 && (interfaces.isEmpty() || n.interfaces.any { it in up }) &&
                kindOf(n, networks).let { it == NetKind.WIFI || it == NetKind.ETHERNET }
        }
    }

    /** What the phone saw, without addresses: logged when there is nothing to sweep. */
    fun describe(seen: List<SeenNetwork>, interfaces: List<SeenInterface>): String {
        val networks = seen.joinToString { n ->
            "${if (n.cellular) "cellular" else n.kind.toString()} ${n.interfaces} ipv4=${n.addresses.size} " +
                "ipv6=${n.hasIpv6} nat64=${n.hasNat64} localOnly=${n.localOnly}"
        }
        return "networks: ${networks.ifEmpty { "none" }}; up: ${interfaces.map { it.name }}"
    }

    /**
     * Connected VPNs that [targets] does not sweep (so they are not left out silently): from
     * ConnectivityManager, and VPN-like interfaces it does not list.
     */
    fun vpnHints(seen: List<SeenNetwork>, interfaces: List<SeenInterface>, targets: List<ScanTarget>): List<VpnHint> {
        val networks = live(seen, interfaces)
        val local = hasLocal(networks)
        val knownIfaces = networks.flatMap { it.interfaces }.toSet()
        fun hint(iface: String?, addresses: List<Pair<String, Int>>): VpnHint {
            val a = addresses.firstOrNull { Ipv4.parse(it.first)?.let(::usable) == true }
            return VpnHint(
                iface,
                a?.let { "${it.first}/${it.second}" },
                a?.let { Cidr.of(it.first, 24).toString() },
                overMobileData = !local,
            )
        }
        val out = ArrayList<VpnHint>()
        for (n in networks) {
            if (n.kind != NetKind.VPN || n.cellular) continue
            val swept = targets.any { t -> t.kind == NetKind.VPN && t.handle != null && t.handle == n.handle }
            if (!swept) out += hint(n.interfaces.firstOrNull(), n.addresses)
        }
        for (i in interfaces) {
            if (i.name in knownIfaces || interfaceKind(i.name) != NetKind.VPN || i.addresses.isEmpty()) continue
            if (targets.none { it.iface == i.name }) out += hint(i.name, i.addresses)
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
        val k = kindOf(d, networks)
        return k == NetKind.WIFI || k == NetKind.ETHERNET || k == NetKind.WLED_AP || (k == NetKind.VPN && hasLocal(networks))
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

    /** VPN, hotspot, tethering or Ethernet by name; null for interfaces never swept (cellular, loopback, …). */
    fun interfaceKind(name: String): NetKind? {
        val n = name.lowercase()
        if (cellularName(n) || NEVER_NAMES.any { n.startsWith(it) }) return null
        return when {
            VPN_NAMES.any { n.startsWith(it) } -> NetKind.VPN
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

    /** How a sweep reaches its network. */
    sealed interface Reach {
        /** Sockets bound to the network. */
        data object Bound : Reach

        /** The default routing goes there directly (the source is one of the network's own addresses). */
        data object Direct : Reach

        /** Could not be checked: swept anyway. */
        data object Unknown : Reach

        /**
         * The default routing sends it elsewhere, e.g. a VPN without "local network" bypass
         * captures the own hotspot's subnet: [via] is the network it goes into (null: unknown).
         * Not swept; nothing could be found there. [via] is that network's kind, [range] its
         * subnet or address (both null: unknown).
         */
        data class Elsewhere(val via: NetKind?, val range: String?) : Reach
    }

    /**
     * How a sweep of a network with the phone's addresses [local] reaches it: [bound] if the app
     * may bind to the network, else by the default routing, whose source address for an
     * address there is [source] (from a connected UDP socket; null if unknown). Without own
     * addresses (a typed-in range elsewhere) any route counts as direct.
     */
    fun reach(
        local: List<String>,
        bound: Boolean,
        source: String?,
        targets: List<ScanTarget>,
        /** Networks that are not swept (a VPN with a single address), to name where it goes. */
        others: List<SeenNetwork> = emptyList(),
    ): Reach = when {
        bound -> Reach.Bound
        source == null -> Reach.Unknown
        local.isEmpty() || source in local -> Reach.Direct
        else -> targets.firstOrNull { source in it.localAddresses }?.let { Reach.Elsewhere(it.kind, it.cidr.toString()) }
            ?: others.firstOrNull { n -> n.addresses.any { it.first == source } }?.let { n ->
                Reach.Elsewhere(kindOf(n, others), n.addresses.first { it.first == source }.let { "${it.first}/${it.second}" })
            }
            ?: Reach.Elsewhere(null, null)
    }

    /** Every network that is up, with VPNs ConnectivityManager does not list (for [reach]). */
    fun others(networks: List<SeenNetwork>, interfaces: List<SeenInterface>): List<SeenNetwork> {
        val live = live(networks, interfaces)
        val known = live.flatMap { it.interfaces }.toSet()
        return live + interfaces.filter { it.name !in known && interfaceKind(it.name) == NetKind.VPN }
            .map { SeenNetwork(NetKind.VPN, false, listOf(it.name), it.addresses) }
    }

    /**
     * Whether the default routing reaches a device of [target] through another network: the
     * phone's address it would send from ([source], from a connected UDP socket) is not one of
     * [target]'s. Then blinking and streaming (which use the default routing) may reach a
     * different device with the same address.
     */
    fun routedElsewhere(source: String?, target: ScanTarget): Boolean =
        // devices on a WLED access point are always reached bound to it, never by the default routing
        target.kind != NetKind.WLED_AP && target.handle != null && source != null && target.localAddresses.isNotEmpty() && source !in target.localAddresses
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
