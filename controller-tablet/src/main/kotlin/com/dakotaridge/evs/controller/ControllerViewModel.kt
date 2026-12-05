package com.dakotaridge.evs.controller

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dakotaridge.evs.protocol.HubConnection
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvStatus
import com.dakotaridge.evs.protocol.Zone
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ControllerViewModel(app: Application) : AndroidViewModel(app) {
    val hubLocator = HubLocator(app).also { it.startDiscovery() }
    private val client = HttpClient(OkHttp) { install(WebSockets) }
    private val hub = HubConnection(
        client = client,
        url = hubLocator::url,
        hello = { Message.ControllerConnect("${Build.MANUFACTURER} ${Build.MODEL}") },
        scope = viewModelScope,
    ).also { it.start() }

    val connected: StateFlow<Boolean> = hub.connected

    val fleet: StateFlow<List<TvStatus>> = hub.incoming
        .filterIsInstance<Message.Fleet>()
        .map { it.tvs }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val errors: SharedFlow<String> = _errors

    init {
        viewModelScope.launch {
            hub.incoming.filterIsInstance<Message.Error>().collect { _errors.emit(it.message) }
        }
    }

    fun send(target: Target, source: MediaSource, loop: Boolean) =
        hub.send(Message.SendContent(target, source, synced = true, loop = loop))

    fun move(fromTvId: String, to: Target, stopSource: Boolean) =
        hub.send(Message.MoveContent(fromTvId, to, stopSource))

    fun stop(target: Target) = hub.send(Message.Stop(target))

    fun assign(tvId: String, name: String, zone: Zone?) = hub.send(Message.AssignTv(tvId, name, zone))

    override fun onCleared() {
        hub.stop()
        client.close()
    }
}
