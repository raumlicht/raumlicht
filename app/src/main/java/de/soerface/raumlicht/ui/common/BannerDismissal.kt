package de.soerface.raumlicht.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/**
 * A banner swiped away stays away while the state it shows stays the same; once that state ends
 * or changes (the strip answers again, another strip goes offline), the dismissal is forgotten
 * and the next time it shows again. The key is what the banner is about (e.g. the offline devices),
 * null while there is nothing to show. Kept in memory only: an app restart shows it again.
 */
object BannerDismissal {
    /** Whether the banner for [current] shows, after [dismissed] was swiped away. */
    fun visible(dismissed: Any?, current: Any?): Boolean = current != null && current != dismissed

    /** The dismissal to keep once the banner's key is [current]: only while it is still the one dismissed. */
    fun reconcile(dismissed: Any?, current: Any?): Any? = if (current != null && current == dismissed) dismissed else null
}

/** A banner's dismissal for its [key] (null: nothing to show): whether it shows, and how to swipe it away. */
class BannerState internal constructor(val visible: Boolean, val dismiss: () -> Unit)

@Composable
fun rememberBannerState(key: Any?): BannerState {
    var dismissed by remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(key) { dismissed = BannerDismissal.reconcile(dismissed, key) }
    return BannerState(BannerDismissal.visible(dismissed, key)) { dismissed = key }
}
