package com.dakotaridge.evs.protocol

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

/**
 * The controller's live list of TVs. While the hub is unreachable every TV is shown
 * offline: the last list received says nothing about what is on screen now.
 */
fun HubConnection.fleetView(scope: CoroutineScope): StateFlow<List<TvStatus>> =
    combine(
        connected,
        incoming.filterIsInstance<Message.Fleet>().map { it.tvs }.onStart { emit(emptyList()) },
    ) { up, tvs -> if (up) tvs else tvs.map { it.copy(online = false) } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())
