package com.example.data.websocket

import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@JsonClass(generateAdapter = true)
data class OutgoingEnvelope<T>(
    val event: String,
    @com.squareup.moshi.Json(name = "event_id") val eventId: String,
    val timestamp: String,
    val payload: T
)

@Singleton
class WebSocketEventSerializer @Inject constructor(
    private val moshi: Moshi
) {
    private val mapType = Types.newParameterizedType(
        Map::class.java,
        String::class.java,
        Any::class.java
    )
    private val mapAdapter = moshi.adapter<Map<String, Any?>>(mapType)

    fun <T : Any> serialize(
        eventName: String,
        payload: T,
        payloadClass: Class<T>,
        eventId: String = UUID.randomUUID().toString(),
        timestamp: String = Instant.now().toString()
    ): String {
        val payloadAdapter = moshi.adapter(payloadClass)
        val payloadJson = payloadAdapter.toJson(payload)
        val payloadMap = mapAdapter.fromJson(payloadJson) ?: emptyMap()
        val envelope = WsEnvelopeRaw(
            event = eventName,
            eventId = eventId,
            timestamp = timestamp,
            payload = payloadMap
        )
        return moshi.adapter(WsEnvelopeRaw::class.java).toJson(envelope)
    }

    fun serializeEmpty(
        eventName: String,
        eventId: String = UUID.randomUUID().toString(),
        timestamp: String = Instant.now().toString()
    ): String {
        val envelope = WsEnvelopeRaw(
            event = eventName,
            eventId = eventId,
            timestamp = timestamp,
            payload = emptyMap()
        )
        return moshi.adapter(WsEnvelopeRaw::class.java).toJson(envelope)
    }

    fun deserialize(rawJson: String): Result<WsIncomingEvent> = runCatching {
        val envelope = moshi.adapter(WsEnvelopeRaw::class.java).fromJson(rawJson)
            ?: throw IllegalArgumentException("Empty WebSocket frame")
        require(envelope.event.isNotBlank()) { "Missing event name" }
        require(envelope.eventId.isNotBlank()) { "Missing event_id" }
        val ts = envelope.timestamp?.takeIf { it.isNotBlank() } ?: Instant.now().toString()
        val payloadJson = mapAdapter.toJson(envelope.payload)

        when (envelope.event) {
            "auth.success" -> WsIncomingEvent.AuthSuccess(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsAuthSuccessPayload::class.java)
            )
            "auth.error" -> WsIncomingEvent.AuthError(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsErrorPayload::class.java)
            )
            "pong" -> WsIncomingEvent.Pong(envelope.eventId, ts)
            "presence.update" -> WsIncomingEvent.PresenceUpdate(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsPresenceUpdatePayload::class.java)
            )
            "message.receive" -> WsIncomingEvent.MessageReceive(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsMessageReceivePayload::class.java)
            )
            "message.delivered" -> WsIncomingEvent.MessageDelivered(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsMessageDeliveredPayload::class.java)
            )
            "message.read" -> WsIncomingEvent.MessageRead(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsMessageReadPayload::class.java)
            )
            "message.error" -> WsIncomingEvent.MessageError(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsMessageErrorPayload::class.java)
            )
            "typing.update" -> WsIncomingEvent.TypingUpdate(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsTypingPayload::class.java)
            )
            "call.incoming" -> WsIncomingEvent.CallIncoming(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsCallIncomingPayload::class.java)
            )
            "call.answered" -> WsIncomingEvent.CallAnswered(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsCallAnswerPayload::class.java)
            )
            "call.ice_candidate" -> WsIncomingEvent.CallIceCandidate(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsCallIceCandidatePayload::class.java)
            )
            "call.ended" -> WsIncomingEvent.CallEnded(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsCallEndPayload::class.java)
            )
            "call.error" -> WsIncomingEvent.CallError(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsCallErrorPayload::class.java)
            )
            "file.incoming" -> WsIncomingEvent.FileIncoming(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsFileIncomingPayload::class.java)
            )
            "file.accept" -> WsIncomingEvent.FileAccept(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsFileActionPayload::class.java)
            )
            "file.reject" -> WsIncomingEvent.FileReject(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsFileActionPayload::class.java)
            )
            "file.progress" -> WsIncomingEvent.FileProgress(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsFileProgressPayload::class.java)
            )
            "file.complete" -> WsIncomingEvent.FileComplete(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsFileActionPayload::class.java)
            )
            "file.status" -> WsIncomingEvent.FileStatus(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsFileStatusPayload::class.java)
            )
            "file.error" -> WsIncomingEvent.FileError(
                envelope.eventId,
                ts,
                decodePayload(payloadJson, WsFileErrorPayload::class.java)
            )
            else -> WsIncomingEvent.Unknown(envelope.event, envelope.eventId, ts)
        }
    }

    private fun <T> decodePayload(json: String, clazz: Class<T>): T {
        return moshi.adapter(clazz).fromJson(json)
            ?: throw IllegalArgumentException("Invalid payload for ${clazz.simpleName}")
    }
}
