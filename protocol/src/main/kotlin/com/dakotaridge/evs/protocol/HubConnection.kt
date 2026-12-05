package com.dakotaridge.evs.protocol

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * A long-lived connection to the hub, shared by the TV player and the tablet.
 * Reconnects with backoff, re-sends [hello] on every connect, and keeps [clock]
 * in sync with the hub. The caller's [HttpClient] must have the WebSockets plugin.
 */
class HubConnection(
    private val client: HttpClient,
    private val url: () -> String,
    private val hello: () -> Message,
    private val scope: CoroutineScope,
    /** Local clock for sync. On Android pass SystemClock::elapsedRealtime (never jumps). */
    val now: () -> Long = System::currentTimeMillis,
) {
    val clock = ClockSync()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    private val _lastError = MutableStateFlow<String?>(null)
    /** Why the last connection attempt failed, for installers ("Connection refused", ...). */
    val lastError: StateFlow<String?> = _lastError

    private val _incoming = MutableSharedFlow<Message>(extraBufferCapacity = 64)
    val incoming: SharedFlow<Message> = _incoming

    private val outbox = Channel<Message>(Channel.BUFFERED)
    private var job: Job? = null

    fun start() {
        if (job != null) return
        job = scope.launch {
            var backoffMs = 1_000L
            while (isActive) {
                try {
                    client.webSocket(url()) {
                        _connected.value = true
                        _lastError.value = null
                        backoffMs = 1_000L
                        send(Frame.Text(hello().encode()))
                        val sender = launch { for (m in outbox) send(Frame.Text(m.encode())) }
                        val pinger = launch {
                            while (isActive) {
                                send(Frame.Text(Message.ClockPing(now()).encode()))
                                delay(ClockSync.pingIntervalMs(clock.sampleCount))
                            }
                        }
                        try {
                            for (frame in incoming) {
                                if (frame !is Frame.Text) continue
                                val msg = runCatching { decodeMessage(frame.readText()) }.getOrNull() ?: continue
                                if (msg is Message.ClockPong) {
                                    clock.addSample(msg.clientSentMs, msg.hubMs, now())
                                } else {
                                    _incoming.emit(msg)
                                }
                            }
                        } finally {
                            _connected.value = false
                            sender.cancel(); pinger.cancel()
                            while (outbox.tryReceive().isSuccess) Unit // discard anything stale
                        }
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    _lastError.value = (e.message ?: e::class.simpleName ?: "error").take(120)
                }
                _connected.value = false
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(15_000)
            }
        }
    }

    /**
     * Send if connected. Returns false (and drops the message) when offline, so a command
     * tapped during an outage never fires minutes later when the link returns.
     */
    fun send(message: Message): Boolean = _connected.value && outbox.trySend(message).isSuccess

    fun stop() {
        job?.cancel(); job = null
        _connected.value = false
    }

    /** Drop the link and connect again at once, e.g. so the hub sees a changed [hello]. */
    fun reconnect() { stop(); start() }
}
