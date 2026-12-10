package com.example.data.websocket

import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

interface IncomingEventHandler {
    suspend fun handle(event: WsIncomingEvent)
}

@Singleton
class WebSocketEventRouter @Inject constructor() {

    private val handlers = CopyOnWriteArrayList<IncomingEventHandler>()
    private val _events = MutableSharedFlow<WsIncomingEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<WsIncomingEvent> = _events.asSharedFlow()

    fun registerHandler(handler: IncomingEventHandler) {
        if (!handlers.contains(handler)) {
            handlers.add(handler)
        }
    }

    fun unregisterHandler(handler: IncomingEventHandler) {
        handlers.remove(handler)
    }

    suspend fun route(event: WsIncomingEvent) {
        if (event is WsIncomingEvent.Unknown) {
            Log.w("WsEventRouter", "Ignored unsupported WebSocket event: ${event.eventName}")
            return
        }
        _events.tryEmit(event)
        for (handler in handlers) {
            runCatching { handler.handle(event) }
                .onFailure { Log.w("WsEventRouter", "Handler failed for ${event.eventName}") }
        }
    }
}
