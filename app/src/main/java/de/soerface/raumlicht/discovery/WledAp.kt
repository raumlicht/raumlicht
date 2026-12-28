package de.soerface.raumlicht.discovery

import de.soerface.raumlicht.rooms.ApLink
import de.soerface.raumlicht.wled.WledClient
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

    /**
     * [host] (as typed or saved: optionally with a scheme, a port, a path) is on a WLED AP: never
     * sent through the default routing. Read as the clients read it ([WledClient.parseHost]), so
     * `HTTP://4.3.2.1` or `https://4.3.2.1:80/` count too.
     */
    fun isApHost(host: String): Boolean {
        val h = runCatching { WledClient.parseHost(host).host }.getOrNull()
            ?: host.trim().substringAfter("://").substringBefore('/').substringBefore(':')
        return Ipv4.parse(h)?.let { it in SUBNET } == true
    }

    /**
     * The password and "open" of the AP the phone is on through the app's own request
     * ([WledApConnector.connectedRequest]; null: none is connected, e.g. joined in the settings):
     * what got the phone in. Null if not known, so what a device already knew is kept
     * ([linkFor]) and a password typed for another AP (or mistyped) is never saved for this one.
     */
    fun credentials(connected: Request?): Pair<String?, Boolean>? = connected?.let { it.password to (it.password == null) }

    /**
     * Whether the WLED's web page at [host], found on the network [foundOn] (the finder's
     * [FoundDevice.network], `id@handle`; null: by the default routing), opens in the browser on
     * that WLED: always for an address not on an AP; for 4.3.2.x only while the phone's default
     * network is a WLED access point ([defaultApHandle], see [WledApConnector.defaultApHandle])
     * and, if known, the one it was found on. Else the browser would send 4.3.2.1 out on mobile
     * data or another Wi-Fi (it cannot use the app's own request).
     */
    fun webUiReachable(host: String, foundOn: String?, defaultApHandle: Long?): Boolean {
        if (!isApHost(host)) return true
        val d = defaultApHandle ?: return false
        val handle = foundOn?.substringAfterLast('@', "")?.toLongOrNull() ?: return true
        return handle == d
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
        val name = config?.ssid ?: ssid ?: old?.ssid
        return ApLink(
            ssid = name,
            password = if (isOpen) null else password ?: old?.password,
            open = isOpen,
            // the AP where the device was confirmed, as long as its name stays the same
            bssid = old?.bssid?.takeIf { name == old.ssid },
        )
    }

    /** Android's placeholder for a BSSID it does not show (no location permission). */
    const val REDACTED_BSSID = "02:00:00:00:00:00"

    private val BSSID_FORMAT = Regex("[0-9a-f]{2}(:[0-9a-f]{2}){5}")

    /**
     * A BSSID as Android reports it ([android.net.wifi.WifiInfo.getBSSID]) in lowercase, or null
     * if it is not known: missing, redacted ([REDACTED_BSSID]), all zeros or broadcast, malformed.
     */
    fun normalizeBssid(raw: String?): String? {
        val b = raw?.trim()?.lowercase() ?: return null
        if (!BSSID_FORMAT.matches(b)) return null
        if (b == REDACTED_BSSID || b == "00:00:00:00:00:00" || b == "ff:ff:ff:ff:ff:ff") return null
        return b
    }

    /**
     * The device's MAC was confirmed on an AP with [bssid] (as Android reported it): its [link]
     * with that BSSID, or null if there is nothing to store (BSSID unknown or redacted, or
     * already stored).
     */
    fun withBssid(link: ApLink?, bssid: String?): ApLink? {
        val b = normalizeBssid(bssid) ?: return null
        if (link?.bssid == b) return null
        return (link ?: ApLink()).copy(bssid = b)
    }

    /** What to ask Android for: the name ([match]), the password (null: open) and, if known, the AP ([bssid]). */
    data class Request(val match: SsidMatch, val password: String?, val bssid: String? = null)

    /**
     * The request for the AP of [link]. [withBssid] false: by its name only (after another WLED
     * answered on the AP with the saved BSSID, that one is not to be trusted).
     */
    fun requestFor(link: ApLink?, withBssid: Boolean = true): Request =
        Request(ssidMatch(link), passwordFor(link), normalizeBssid(link?.bssid).takeIf { withBssid })

    /**
     * [request] by name only, if it asked for a BSSID (the WLED may now open its AP with another
     * one, or Android does not take the BSSID); null if it did not. Used when Android refuses the
     * BSSID and when the user retries by name after [WledApConnector.State.Unavailable].
     */
    fun fallback(request: Request): Request? = if (request.bssid != null) request.copy(bssid = null) else null

    /**
     * The request for the AP of [link] after another WLED answered on the AP the phone is on
     * ([currentBssid], if known), counted by [retries] ([WrongApRetries.next] called): its saved
     * BSSID on the first one, unless the wrong device answered on exactly that AP; else by name.
     */
    fun requestAgain(link: ApLink?, currentBssid: String?, retries: WrongApRetries): Request {
        val saved = normalizeBssid(link?.bssid)
        return requestFor(link, withBssid = retries.count <= 1 && (saved == null || saved != normalizeBssid(currentBssid)))
    }

    /** How many times in a row the room asks for its AP again while another WLED answers there. */
    const val MAX_WRONG_AP_TRIES = 3

    /**
     * Whether to ask Android for the AP again after the devices on it answered: only if one of
     * them reported another MAC ([other]) and none answered as itself ([right]: the phone is on
     * the AP of one of the room's devices; switching would only lose that one), and [retries]
     * allows it.
     */
    fun shouldAskAgain(other: Boolean, right: Boolean, retries: WrongApRetries): Boolean = other && !right && !retries.exhausted

    /**
     * Counts the requests for an AP on which another WLED answered, so the room does not ask
     * Android again and again: after [max] in a row it stops ([exhausted]) until the user tries
     * again ([reset]) or the right device answers ([rightDevice]).
     */
    class WrongApRetries(val max: Int = MAX_WRONG_AP_TRIES) {
        var count: Int = 0
            private set

        /** No more requests: the room shows that another device answers and waits for the user. */
        val exhausted: Boolean get() = count >= max

        /** Another WLED answered: counts the next request, false if there may be none. */
        fun next(): Boolean {
            if (exhausted) return false
            count++
            return true
        }

        fun rightDevice() {
            count = 0
        }

        fun reset() {
            count = 0
        }
    }
}
