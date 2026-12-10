package com.example.data.websocket

import com.example.data.remote.AppError
import com.example.data.remote.CipherLinkApiService
import com.example.data.remote.NetworkResult
import com.example.data.remote.SafeApiCaller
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
