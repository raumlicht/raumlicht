package de.soerface.raumlicht

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import de.soerface.raumlicht.ui.DeviceViewModel

/**
 * Process-scoped owner of the [DeviceViewModel]: the open room, its output and what plays on it
 * live as long as the process, not as long as the activity. So an effect, a playlist or a painting
 * keeps streaming when the activity is finished ("back" out of the app) while the foreground
 * service ([de.soerface.raumlicht.playlist.PlaybackService]) keeps the process alive; a new activity
 * finds the room as it was. Without anything streaming, the room is closed when the activity
 * finishes ([DeviceViewModel.uiClosed]).
 */
object AppScope : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()

    fun deviceViewModel(app: Application): DeviceViewModel =
        ViewModelProvider(this, ViewModelProvider.AndroidViewModelFactory.getInstance(app))[DeviceViewModel::class.java]
}
