package de.soerface.raumlicht.ui.rooms

import de.soerface.raumlicht.discovery.Cidr
import de.soerface.raumlicht.discovery.FoundDevice
import de.soerface.raumlicht.discovery.Ipv4
import de.soerface.raumlicht.discovery.NetKind
import de.soerface.raumlicht.discovery.RangeInput
import de.soerface.raumlicht.discovery.VpnHint

/** One block of the finder: a network (or the USB cable) and, directly under it, what was found there. */
sealed interface FinderBlock {
    /**
     * A network: its sweeps ([rows]: the first sweep and "search further" of the rest of it, or one
     * typed-in range), or a VPN that is not swept ([hint], no rows), and the devices found on it.
     */
    data class Network(
        val kind: NetKind,
        val rows: List<NetworkProgress>,
        val devices: List<FoundDevice>,
        val hint: VpnHint? = null,
    ) : FinderBlock

    /** The ESPs on a USB cable (they come from the USB hub, not from the search). */
    data object Usb : FinderBlock

    /** Devices that belong to none of the networks (e.g. an mDNS name outside every range). */
    data class Other(val devices: List<FoundDevice>) : FinderBlock
}

/** The finder's blocks: networks, USB, typed-in ranges, each with its devices. */
object FinderBlocks {
    /** Wi-Fi, Ethernet, hotspot, tethering, VPN, USB, typed-in ranges, then everything else. */
    private fun rank(kind: NetKind): Int = when (kind) {
        NetKind.WIFI -> 0
        NetKind.WLED_AP -> 0
        NetKind.ETHERNET -> 1
        NetKind.HOTSPOT -> 2
        NetKind.TETHERING -> 3
        NetKind.VPN -> 4
        NetKind.CUSTOM -> 6
    }
    private const val USB_RANK = 5
    private const val OTHER_RANK = 7

    /**
     * Groups [state]'s sweeps into blocks, in a fixed order (by kind, and within a kind in the
     * order of the search), and puts each found device under the network it was reached on: its
     * [FoundDevice.network], else (mDNS, node lists through the default routing, a range outside
     * the networks) the first network whose range holds its address, else the typed-in range that
     * holds it, else [FinderBlock.Other]. Devices in a block are sorted by [name] (case ignored,
     * no name last), then address, so they do not jump around while the sweep runs.
     */
    fun of(state: FinderState, name: (FoundDevice) -> String = { it.info.name }): List<FinderBlock> {
        // sweeps of one network (first sweep, "search further") form one block; each typed-in range its own
        val groups = LinkedHashMap<String, MutableList<NetworkProgress>>()
        for (n in state.networks) {
            val key = if (n.kind != NetKind.CUSTOM && n.network != null) "net:${n.network}" else "row:${n.id}"
            groups.getOrPut(key) { mutableListOf() } += n
        }
        data class Draft(val rank: Int, val rows: List<NetworkProgress>, val hint: VpnHint? = null) {
            val kind get() = rows.firstOrNull()?.kind ?: NetKind.VPN
            val custom get() = kind == NetKind.CUSTOM
            val network get() = rows.first().network
            fun holds(ip: Long) = rows.any { r -> range(r.range)?.let { ip in it } == true }
        }
        val drafts = (groups.values.map { Draft(rank(it.first().kind), it) } +
            state.vpnHints.map { Draft(rank(NetKind.VPN), emptyList(), it) })
            .sortedBy { it.rank } // stable: within a kind, in the order of the search

        val byDraft = java.util.IdentityHashMap<Draft, MutableList<FoundDevice>>()
        val other = mutableListOf<FoundDevice>()
        for (d in state.found) {
            val ip = Ipv4.parse(d.host)
            val swept = drafts.filter { it.rows.isNotEmpty() }
            val target =
                d.network?.let { n -> swept.firstOrNull { !it.custom && it.network == n } }
                    ?: ip?.let { a -> swept.firstOrNull { !it.custom && (d.network == null || it.network == d.network) && it.holds(a) } }
                    ?: ip?.let { a ->
                        swept.filter { it.custom && it.holds(a) }.let { c -> c.firstOrNull { it.network == d.network } ?: c.firstOrNull() }
                    }
                    ?: ip?.let { a -> swept.firstOrNull { !it.custom && it.holds(a) } }
            if (target == null) other += d else byDraft.getOrPut(target) { mutableListOf() } += d
        }

        val blocks = mutableListOf<Pair<Int, FinderBlock>>()
        drafts.forEach { dr ->
            blocks += dr.rank to FinderBlock.Network(dr.kind, dr.rows, sorted(byDraft[dr].orEmpty(), name), dr.hint)
        }
        blocks += USB_RANK to FinderBlock.Usb
        if (other.isNotEmpty()) blocks += OTHER_RANK to FinderBlock.Other(sorted(other, name))
        return blocks.sortedBy { it.first }.map { it.second }
    }

    /** By name (case ignored, no name last), then by address (numerically), then host and key. */
    fun sorted(devices: List<FoundDevice>, name: (FoundDevice) -> String = { it.info.name }): List<FoundDevice> =
        devices.sortedWith(
            compareBy<FoundDevice>({ name(it).isBlank() }, { name(it).trim().lowercase() })
                .thenBy { Ipv4.parse(it.host) == null }
                .thenBy { Ipv4.parse(it.host) ?: 0L }
                .thenBy { it.host.lowercase() }
                .thenBy { it.key },
        )

    /** The addresses of a row's range: "192.168.1.0/24" or a typed-in "10.0.0.20 – 10.0.0.80". */
    private fun range(text: String): LongRange? {
        val t = text.trim()
        if ('/' in t) {
            val (ip, p) = t.split('/', limit = 2)
            val prefix = p.toIntOrNull()?.takeIf { it in 0..32 } ?: return null
            val c = Cidr.of(ip, prefix) ?: return null
            return c.network..c.last
        }
        return (RangeInput.parse(t) as? RangeInput.Ok)?.let { it.first..it.last }
    }
}
