package com.example.data.websocket

import com.example.core.config.ServerUrlValidator
import com.example.data.remote.AppError
import com.example.data.remote.CipherLinkApiService
import com.example.data.remote.NetworkResult
import com.example.data.remote.SafeApiCaller
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton

sealed class TicketResult {
    data class Success(val ticket: String, val expiresInSeconds: Long) : TicketResult()
    data class Failure(val error: AppError) : TicketResult()
}

@Singleton
class WebSocketAuthenticator @Inject constructor(
    private val apiService: CipherLinkApiService,
    private val safeApiCaller: SafeApiCaller,
    private val serializer: WebSocketEventSerializer
) {
    @Volatile
    private var activeTicket: String? = null

    suspend fun requestSingleUseTicket(): TicketResult {
        return when (val result = safeApiCaller.call { apiService.requestWsTicket() }) {
            is NetworkResult.Success -> {
                val ticket = result.data.ticket
                if (ticket.isBlank()) {
                    TicketResult.Failure(AppError.MalformedPayload("Empty WebSocket ticket returned"))
                } else {
                    activeTicket = ticket
                    TicketResult.Success(ticket, result.data.expiresIn)
                }
            }
            is NetworkResult.Failure -> TicketResult.Failure(result.error)
        }
    }

    /**
     * Attaches the single-use ticket as ?ticket=... on the Go backend's GET /ws endpoint,
     * stripping any accidental /wss/v1 or /api/v1/ws path and applying strict RFC 3986 URL encoding.
     */
    fun buildAuthenticatedWsUrl(wsBaseUrl: String, ticket: String): String {
        val sanitized = ServerUrlValidator.sanitizeWebSocketUrlString(wsBaseUrl)
        val encodedTicket = URLEncoder.encode(ticket, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
            .replace("*", "%2A")
            .replace("%7E", "~")
        val baseWithoutOldTicket = sanitized
            .replace(Regex("([?&])ticket=[^&]*&?"), "$1")
            .trimEnd('&', '?')
        val separator = if (baseWithoutOldTicket.contains("?")) "&" else "?"
        return "$baseWithoutOldTicket${separator}ticket=$encodedTicket"
    }

    fun buildAuthFrame(ticket: String): String {
        return serializer.serialize(
            eventName = "auth",
            payload = WsAuthPayload(ticket = ticket),
            payloadClass = WsAuthPayload::class.java
        )
    }

    fun consumeAndDiscardTicket() {
        activeTicket = null
    }
}
