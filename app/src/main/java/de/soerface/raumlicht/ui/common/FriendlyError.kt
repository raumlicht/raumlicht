package de.soerface.raumlicht.ui.common

import androidx.annotation.StringRes
import de.soerface.raumlicht.R

/**
 * A raw error message (exception text) turned into a title and a hint someone without a network
 * background understands; the raw text stays available as [details].
 */
data class FriendlyError(@param:StringRes val title: Int, @param:StringRes val text: Int?, val details: String)

private val UNREACHABLE = listOf(
    "cannot reach", "failed to connect", "timeout", "timed out", "unable to resolve", "no route",
    "econnrefused", "ehostunreach", "nicht erreichbar", "enetunreach", "connection refused", "network is unreachable",
    "connection reset", "unexpected end of stream",
)

fun friendlyError(raw: String): FriendlyError {
    val low = raw.lowercase()
    return when {
        // the USB cable (usb/SerialWledLink): before the network cases ("timeout" is in both)
        low.startsWith("usb:") -> FriendlyError(R.string.err_usb, R.string.err_usb_hint, raw)
        // another WLED answers at a strip's address on a WLED access point (wled/DeviceIdentity);
        // these constants contain "WLED": compared with the raw text, not the lowercase one
        de.soerface.raumlicht.wled.DeviceIdentity.OTHER_DEVICE in raw -> FriendlyError(R.string.err_wled_ap_other, R.string.err_wled_ap_other_hint, raw)
        // a strip on its own access point while the phone is not on it (discovery/ApRoute)
        de.soerface.raumlicht.discovery.WledAp.NOT_CONNECTED in raw -> FriendlyError(R.string.err_wled_ap, R.string.err_wled_ap_hint, raw)
        UNREACHABLE.any { it in low } -> FriendlyError(R.string.err_unreachable, R.string.err_unreachable_hint, raw)
        "permission" in low || "eperm" in low -> FriendlyError(R.string.err_permission, R.string.err_permission_hint, raw)
        "not a wled" in low || "kein wled" in low || "json" in low || "serial" in low -> FriendlyError(R.string.err_not_wled, R.string.err_not_wled_hint, raw)
        else -> FriendlyError(R.string.err_generic, null, raw)
    }
}
