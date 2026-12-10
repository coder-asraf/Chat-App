package com.example.data.websocket

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

sealed class SocketRawEvent {
    data object Opened : SocketRawEvent()
    data class TextMessage(val json: String) : SocketRawEvent()
    data class Closing(val code: Int, val reason: String) : SocketRawEvent()
    data class Closed(val code: Int, val reason: String) : SocketRawEvent()
    data class Failed(
        val errorMessage: String,
        val httpCode: Int? = null,
        val contentType: String? = null
    ) : SocketRawEvent()
}

@Singleton
class WebSocketClient @Inject constructor(
    @Named("wsOkHttp") private val baseOkHttpClient: OkHttpClient
) {
    @Volatile
    private var webSocket: WebSocket? = null
    private val lock = Any()
    private val connectionGeneration = AtomicLong(0L)

    fun connect(
        wsUrl: String,
        pingIntervalSeconds: Long,
        listener: (SocketRawEvent) -> Unit
    ) {
        synchronized(lock) {
            val generation = connectionGeneration.incrementAndGet()
            val previousSocket = webSocket
            webSocket = null
            previousSocket?.cancel()

            val client = baseOkHttpClient.newBuilder()
                .pingInterval(pingIntervalSeconds, TimeUnit.SECONDS)
                .build()

            val request = Request.Builder()
                .url(wsUrl)
                .build()

            webSocket = client.newWebSocket(
                request,
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        if (connectionGeneration.get() != generation) {
                            webSocket.cancel()
                            return
                        }
                        listener(SocketRawEvent.Opened)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (connectionGeneration.get() != generation) return
                        listener(SocketRawEvent.TextMessage(text))
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        if (connectionGeneration.get() != generation) return
                        webSocket.close(code, reason)
                        listener(SocketRawEvent.Closing(code, reason))
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        if (connectionGeneration.get() != generation) return
                        listener(SocketRawEvent.Closed(code, reason))
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        if (connectionGeneration.get() != generation) return
                        val code = response?.code
                        val contentType = response?.header("Content-Type")
                        val message = when (code) {
                            200 -> "Unexpected HTTP 200 (${contentType ?: "HTML"}) instead of WebSocket 101 handshake"
                            401 -> "WebSocket handshake unauthorized (HTTP 401)"
                            403 -> "WebSocket handshake forbidden (HTTP 403)"
                            404 -> "WebSocket endpoint not found (HTTP 404)"
                            in 500..599 -> "WebSocket gateway server error (HTTP $code)"
                            else -> t.message?.take(120) ?: "WebSocket connection failed"
                        }
                        listener(SocketRawEvent.Failed(message, code, contentType))
                    }
                }
            )
        }
    }

    fun send(text: String): Boolean {
        synchronized(lock) {
            return webSocket?.send(text) ?: false
        }
    }

    fun disconnect(code: Int = 1000, reason: String = "Client closed") {
        synchronized(lock) {
            connectionGeneration.incrementAndGet()
            val currentSocket = webSocket
            webSocket = null
            currentSocket?.close(code, reason)
        }
    }
}
