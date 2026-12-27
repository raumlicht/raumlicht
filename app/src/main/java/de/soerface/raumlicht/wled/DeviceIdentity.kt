package de.soerface.raumlicht.wled

import de.soerface.raumlicht.rooms.Mac
import java.io.IOException

/** A [PacketSender] asks before each datagram whether it may go out; throws [IOException] if not. */
fun interface SendGuard {
    @Throws(IOException::class)
    fun check()
}

/** The WLED that answered is not the saved device: another one, [name] / [mac], is at its address. */
class OtherDeviceException(val name: String?, val mac: String?) :
    IOException("${DeviceIdentity.OTHER_DEVICE} (${name ?: mac?.let { Mac.pretty(it) } ?: "?"})")

/**
 * Makes sure a saved device reached at an address other WLEDs may have too (4.3.2.1: every WLED
 * on its own access point) is that device: its MAC ([Mac.match]) is checked on every `/json/info`
 * ([verify]), and frames go out ([check]) only while the last answer on the current network of
 * [route] came from it. A device saved without a MAC takes the first one it reports (unless it
 * belongs to another saved device, [taken]).
 */
class DeviceIdentity(savedMac: String?, private val taken: Set<String> = emptySet(), private val route: NetworkRoute? = null) : SendGuard {
    /** The MAC the device must report (null: not known yet). */
    @Volatile var mac: String? = Mac.normalize(savedMac)
        private set

    /** The network ([NetworkRoute.generation]) the device was last verified on; [UNVERIFIED] if not. */
    @Volatile private var verifiedOn: Any? = UNVERIFIED

    /** The last answer was from another device. */
    @Volatile var other: OtherDeviceException? = null
        private set

    /**
     * Checks the answer [info], which came over the network [generation] (taken before the
     * request; see [NetworkRoute.generation]). Throws [OtherDeviceException] if another WLED
     * answered.
     */
    fun verify(info: WledInfo, generation: Any? = route?.generation()) {
        when (Mac.match(mac, info.mac, taken)) {
            Mac.Match.SAME -> Unit
            Mac.Match.UNKNOWN -> if (mac == null) mac = Mac.normalize(info.mac)
            Mac.Match.OTHER -> {
                val e = OtherDeviceException(info.name.ifBlank { null }, Mac.normalize(info.mac))
                other = e
                verifiedOn = UNVERIFIED
                throw e
            }
        }
        other = null
        verifiedOn = generation ?: NO_NETWORK
    }

    /** The device answered on the network it is reached on now (a new network must be verified again). */
    val verified: Boolean
        get() = verifiedOn !== UNVERIFIED && verifiedOn == (route?.generation() ?: NO_NETWORK)

    /**
     * The access point ([RouteGeneration.bssid]) the device is verified on now, null if that is
     * not known (Android hides it without the location permission) or it is not verified.
     */
    val verifiedBssid: String?
        get() = (verifiedOn as? RouteGeneration)?.bssid?.takeIf { verified }

    override fun check() {
        if (!verified) throw other ?: IOException(NOT_VERIFIED)
    }

    companion object {
        /** Start of the error when another WLED answers at the device's address (FriendlyError knows it). */
        const val OTHER_DEVICE = "another device answers on the WLED access point"
        const val NOT_VERIFIED = "device not verified yet"

        private val UNVERIFIED = Any()
        private val NO_NETWORK = Any()

        /** The other device's name (or MAC) in an error message of [OtherDeviceException], null if [error] is none. */
        fun otherName(error: String?): String? {
            val e = error ?: return null
            val i = e.indexOf(OTHER_DEVICE).takeIf { it >= 0 } ?: return null
            return e.substring(i + OTHER_DEVICE.length).trim().removePrefix("(").removeSuffix(")").trim().ifEmpty { null }
        }
    }
}
