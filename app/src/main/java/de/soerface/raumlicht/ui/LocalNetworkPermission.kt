package de.soerface.raumlicht.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * Android 17 (API 37) blocks TCP and UDP to local network addresses for apps targeting 37
 * unless the runtime permission ACCESS_LOCAL_NETWORK (group NEARBY_DEVICES) is granted.
 * https://developer.android.com/privacy-and-security/local-network-permission
 */
object LocalNetworkPermission {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
    private const val API_LOCAL_NETWORK_PROTECTION = 37

    /** Whether this Android version requires the permission at all. */
    val required: Boolean get() = Build.VERSION.SDK_INT >= API_LOCAL_NETWORK_PROTECTION

    fun isGranted(context: Context): Boolean =
        !required || ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun openAppSettings(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    const val RATIONALE =
        "To talk to your WLED strip, the app needs access to devices on your local network. " +
            "Android will ask you for this permission."
    const val DENIED =
        "Local network access is not allowed, so the app cannot reach your WLED strip. " +
            "Allow \"Nearby devices\" / local network access in the app settings."
}
