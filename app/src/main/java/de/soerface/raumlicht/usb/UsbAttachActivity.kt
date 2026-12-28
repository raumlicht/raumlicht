package de.soerface.raumlicht.usb

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import de.soerface.raumlicht.MainActivity

/**
 * Started by Android when a USB serial adapter of `res/xml/device_filter.xml` is plugged in and
 * the user lets Raumlicht open it (which grants the permission). Tells the hub, then brings the
 * app to the front (its existing task, no second activity) and goes away.
 */
class UsbAttachActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UsbWled.get(this).attachedIntent(intent)
        de.soerface.raumlicht.ui.AppRequests.target.value = de.soerface.raumlicht.ui.AppRequests.Target.USB_PLUGGED
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        )
        finish()
    }
}
