package org.ushastoe.atvremote

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import org.ushastoe.atvremote.adb.AdbRemote
import org.ushastoe.atvremote.net.Discovery
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class RemoteViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val discovery = Discovery(application)
    private val remote = AdbRemote(application)

    val connection: StateFlow<AdbRemote.State> = remote.state

    val devices: StateFlow<List<Discovery.Device>> = discovery.devices()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _host = MutableStateFlow(prefs.getString(KEY_HOST, null))
    val host: StateFlow<String?> = _host.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private var sessionJob: Job? = null

    init {
        _host.value?.let { connect(it) }
    }

    fun connect(host: String) {
        val target = host.trim()
        if (target.isEmpty()) return

        prefs.edit().putString(KEY_HOST, target).apply()
        _host.value = target

        sessionJob?.cancel()
        sessionJob = viewModelScope.launch {
            when (remote.run(this, target)) {
                // Both outcomes need the user to do something before a retry is worth it.
                AdbRemote.Outcome.AuthRequired,
                AdbRemote.Outcome.GaveUp -> Unit
            }
        }
    }

    fun retry() {
        _host.value?.let { connect(it) }
    }

    fun disconnect() {
        sessionJob?.cancel()
        sessionJob = null
        _host.value = null
        prefs.edit().remove(KEY_HOST).apply()
    }

    fun sendAction(action: RemoteAction) {
        remote.sendAction(viewModelScope, action)
    }

    /**
     * One editing step from the live keyboard: drop [deleteCount] characters, then type
     * [insert]. Called on every keystroke, so it must not block.
     */
    fun typeEdit(deleteCount: Int, insert: String) {
        remote.type(viewModelScope, deleteCount, insert)
    }

    fun dismissMessage() {
        _message.value = null
    }

    private companion object {
        const val PREFS = "atvremote"
        const val KEY_HOST = "host"
    }
}
