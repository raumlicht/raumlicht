package de.soerface.raumlicht.discovery

import de.soerface.raumlicht.rooms.ApLink
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * WLED's own access point: a WLED without Wi-Fi (or that cannot reach it) opens "WLED-AP"
 * (renamable, password "wled1234" unless changed) and is at [ADDRESS] there. The network has no
 * internet, so Android does not route to it by default: the app binds its sockets to it. Pure,
 * unit-tested; the Android part is [WledApConnector].
 */
object WledAp {
    /** WLED's address on its own access point (WLED's default `apIP`). */
    const val ADDRESS = "4.3.2.1"

    /** WLED's default AP name, and the prefix the search for any WLED AP uses. */
    const val DEFAULT_SSID = "WLED-AP"
    const val SSID_PREFIX = "WLED"

    /** WLED's default AP password. */
    const val DEFAULT_PASSWORD = "wled1234"

    /** Start of the error of a device on an AP while the phone is not connected to it (FriendlyError knows it). */
    const val NOT_CONNECTED = "not connected to the WLED access point"

    fun notConnected(ssid: String?): String = NOT_CONNECTED + (ssid?.let { " \"$it\"" } ?: "")

    /** The AP's subnet (WLED gives its clients 4.3.2.x/24). */
    val SUBNET: Cidr = Cidr.of(ADDRESS, 24)!!

    /** Which access points to ask Android for. */
    sealed interface SsidMatch {
        /** The text the system dialog searches for. */
        val text: String

        data class Exact(override val text: String) : SsidMatch
        data class Prefix(override val text: String) : SsidMatch
    }

    /**
     * What the user typed as the AP's name: empty means any AP whose name starts with
     * [SSID_PREFIX]; a name ending in `*` is a prefix; anything else is that exact name.
     */
    fun ssidMatch(input: String?): SsidMatch {
        val t = input?.trim().orEmpty()
        if (t.isEmpty() || t == "*") return SsidMatch.Prefix(SSID_PREFIX)
        if (t.endsWith("*")) return SsidMatch.Prefix(t.trimEnd('*').trim().ifEmpty { SSID_PREFIX })
        return SsidMatch.Exact(t)
    }

    /** The match to ask for again for a saved [link]: its exact name if known, else any WLED AP. */
    fun ssidMatch(link: ApLink?): SsidMatch = link?.ssid?.let { SsidMatch.Exact(it) } ?: SsidMatch.Prefix(SSID_PREFIX)

    /** Whether an AP called [ssid] fits [match] (null: name unknown, counts as fitting). */
    fun matches(match: SsidMatch, ssid: String?): Boolean = ssid == null || when (match) {
        is SsidMatch.Exact -> ssid == match.text
        is SsidMatch.Prefix -> ssid.startsWith(match.text)
    }

    /**
     * An SSID as Android reports it (`"WLED-AP"` in quotes, `<unknown ssid>` without location
     * permission, empty) as plain text, or null if it is not known.
     */
    fun normalizeSsid(raw: String?): String? {
        var s = raw?.trim() ?: return null
        if (s.length >= 2 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length - 1)
        if (s.isEmpty() || s.equals("<unknown ssid>", ignoreCase = true) || s == "0x") return null
        return s
    }

    /** Why [password] cannot be a WPA2 passphrase (8-63 printable ASCII characters), or null if it can. */
    enum class PasswordProblem { TOO_SHORT, TOO_LONG, NOT_ASCII }

    fun passwordProblem(password: String): PasswordProblem? = when {
        password.any { it.code !in 0x20..0x7e } -> PasswordProblem.NOT_ASCII
        password.length < 8 -> PasswordProblem.TOO_SHORT
        password.length > 63 -> PasswordProblem.TOO_LONG
        else -> null
    }

    /** The password to connect to [link] with: null for an open AP, else the saved one or WLED's default. */
    fun passwordFor(link: ApLink?): String? = when {
        link?.open == true -> null
        else -> link?.password ?: DEFAULT_PASSWORD
    }

    /** [host] (optionally with a port) is on a WLED AP: never sent through the default routing. */
    fun isApHost(host: String): Boolean {
        val h = host.trim().removePrefix("http://").substringBefore('/').substringBefore(':')
        return Ipv4.parse(h)?.let { it in SUBNET } == true
    }

    /**
     * A Wi-Fi is a WLED access point: its gateway is [ADDRESS] or the phone has an address in
     * [SUBNET] (WLED's DHCP hands out 4.3.2.x).
     */
    fun isApLink(addresses: List<Pair<String, Int>>, gateways: List<String>): Boolean =
        gateways.any { it == ADDRESS } || addresses.any { (ip, _) -> Ipv4.parse(ip)?.let { it in SUBNET } == true }

    /** WLED's AP settings from `/json/cfg`: its name and whether it has a password. */
    data class ApConfig(val ssid: String?, val open: Boolean?)

    /** The `ap` part of WLED's `/json/cfg` (`{"ap":{"ssid":"WLED-AP","pskl":8,…}}`), null if there is none. */
    fun parseApConfig(body: String): ApConfig? = try {
        val ap = Json.parseToJsonElement(body).jsonObject["ap"] as? JsonObject
        ap?.let {
            ApConfig(
                ssid = it["ssid"]?.jsonPrimitive?.contentOrNull?.takeIf { s -> s.isNotBlank() },
                open = it["pskl"]?.jsonPrimitive?.intOrNull?.let { l -> l < 8 },
            )
        }
    } catch (e: Exception) {
        null
    }

    /**
     * What to remember for a device reached on an AP: the AP's name ([config], else what Android
     * said, [ssid]) and how to get in ([password] the user typed; [open] if the AP has none).
     * Keeps what [old] knew when nothing new is known.
     */
    fun linkFor(config: ApConfig?, ssid: String?, password: String?, open: Boolean?, old: ApLink? = null): ApLink {
        val isOpen = config?.open ?: open ?: old?.open ?: false
        return ApLink(
            ssid = config?.ssid ?: ssid ?: old?.ssid,
            password = if (isOpen) null else password ?: old?.password,
            open = isOpen,
        )
    }
}
