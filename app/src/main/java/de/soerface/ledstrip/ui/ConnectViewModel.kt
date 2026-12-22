package de.soerface.ledstrip.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.soerface.ledstrip.data.SettingsRepository
import de.soerface.ledstrip.wled.WledClient
import de.soerface.ledstrip.wled.WledInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ConnectUiState(
    val host: String = "",
    val loading: Boolean = false,
    val info: WledInfo? = null,
    val on: Boolean? = null,
    val error: String? = null,
)

class ConnectViewModel(application: Application) : AndroidViewModel(application) {
    private val settings = SettingsRepository(application)
    private val _state = MutableStateFlow(ConnectUiState())
    val state: StateFlow<ConnectUiState> = _state.asStateFlow()

    private var client: WledClient? = null

    init {
        viewModelScope.launch {
            val saved = settings.host.first()
            _state.update { it.copy(host = saved) }
        }
    }

    fun onHostChange(host: String) {
        _state.update { it.copy(host = host) }
    }

    fun connect() {
        val host = _state.value.host.trim()
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val c = WledClient(host)
                settings.setHost(host)
                val info = c.info()
                val st = c.state()
                client = c
                _state.update { it.copy(loading = false, info = info, on = st.on) }
            } catch (e: Exception) {
                client = null
                _state.update {
                    it.copy(loading = false, info = null, on = null, error = e.message ?: e.toString())
                }
            }
        }
    }

    fun setOn(on: Boolean) {
        val c = client ?: return
        viewModelScope.launch {
            _state.update { it.copy(on = on, error = null) }
            try {
                val st = c.setOn(on)
                _state.update { it.copy(on = st.on) }
            } catch (e: Exception) {
                _state.update { it.copy(on = !on, error = e.message ?: e.toString()) }
            }
        }
    }
}
