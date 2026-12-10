package com.example.data.websocket

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/**
 * Part 8: Required WebSocket ConnectionState model.
 */
enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    AUTHENTICATING,
    AUTHENTICATED,
    RECONNECTING,
    FAILED
}

/**
 * Part 5: Standard WebSocket event envelope.
 */
@JsonClass(generateAdapter = true)
data class WsEnvelopeRaw(
    val event: String,
    @Json(name = "event_id") val eventId: String,
    val timestamp: String? = null,
    val payload: Map<String, Any?> = emptyMap()
)

// --- Typed Payloads ---

@JsonClass(generateAdapter = true)
data class WsAuthPayload(
    val ticket: String
)

@JsonClass(generateAdapter = true)
data class WsAuthSuccessPayload(
    @Json(name = "user_id") val userId: String = "",
    @Json(name = "device_id") val deviceId: String = "",
    @Json(name = "connection_id") val connectionId: String = ""
)

@JsonClass(generateAdapter = true)
data class WsErrorPayload(
    val code: String = "WS_ERROR",
    val message: String? = null,
    val error: String? = null
) {
    val resolvedMessage: String
        get() = message?.takeIf { it.isNotBlank() }
            ?: error?.takeIf { it.isNotBlank() }
            ?: "WebSocket error"
}

@JsonClass(generateAdapter = true)
data class WsPresenceSubscribePayload(
    @Json(name = "user_ids") val userIds: List<String>
)

@JsonClass(generateAdapter = true)
data class WsPresenceUpdatePayload(
    @Json(name = "user_id") val userId: String,
    @Json(name = "device_id") val deviceId: String? = null,
    val status: String, // "online", "offline"
    @Json(name = "last_seen") val lastSeen: String? = null
)

@JsonClass(generateAdapter = true)
data class WsMessageSendPayload(
    @Json(name = "message_id") val messageId: String,
    @Json(name = "recipient_id") val recipientId: String,
    @Json(name = "sender_device_id") val senderDeviceId: String,
    @Json(name = "recipient_device_id") val recipientDeviceId: String? = null,
    @Json(name = "content_type") val contentType: String = "text",
    val ciphertext: String,
    @Json(name = "encryption_version") val encryptionVersion: Int = 1
)

@JsonClass(generateAdapter = true)
data class WsMessageReceivePayload(
    @Json(name = "message_id") val messageId: String,
    @Json(name = "sender_id") val senderId: String,
    @Json(name = "sender_device_id") val senderDeviceId: String,
    @Json(name = "recipient_id") val recipientId: String,
    @Json(name = "content_type") val contentType: String = "text",
    val ciphertext: String,
    @Json(name = "encryption_version") val encryptionVersion: Int = 1,
    @Json(name = "sent_at") val sentAt: String
)

@JsonClass(generateAdapter = true)
data class WsMessageAckPayload(
    @Json(name = "message_id") val messageId: String,
    val status: String = "received"
)

@JsonClass(generateAdapter = true)
data class WsMessageDeliveredPayload(
    @Json(name = "message_id") val messageId: String,
    @Json(name = "recipient_device_id") val recipientDeviceId: String? = null,
    val status: String = "delivered"
)

@JsonClass(generateAdapter = true)
data class WsMessageReadPayload(
    @Json(name = "message_id") val messageId: String,
    @Json(name = "reader_id") val readerId: String? = null
)

@JsonClass(generateAdapter = true)
data class WsMessageErrorPayload(
    @Json(name = "message_id") val messageId: String? = null,
    val code: String = "DELIVERY_FAILED",
    val message: String = "Message delivery failed"
)

@JsonClass(generateAdapter = true)
data class WsTypingPayload(
    @Json(name = "recipient_id") val recipientId: String? = null,
    @Json(name = "user_id") val userId: String? = null,
    @Json(name = "is_typing") val isTyping: Boolean? = null
)

@JsonClass(generateAdapter = true)
data class WsCallOfferPayload(
    @Json(name = "call_id") val callId: String,
    @Json(name = "recipient_id") val recipientId: String,
    @Json(name = "call_type") val callType: String,
    val sdp: String
)

@JsonClass(generateAdapter = true)
data class WsCallIncomingPayload(
    @Json(name = "call_id") val callId: String,
    @Json(name = "caller_id") val callerId: String,
    @Json(name = "call_type") val callType: String,
    val sdp: String
)

@JsonClass(generateAdapter = true)
data class WsCallAnswerPayload(
    @Json(name = "call_id") val callId: String,
    val sdp: String
)

@JsonClass(generateAdapter = true)
data class WsCallIceCandidatePayload(
    @Json(name = "call_id") val callId: String,
    val candidate: String,
    @Json(name = "sdp_mid") val sdpMid: String,
    @Json(name = "sdp_mline_index") val sdpMlineIndex: Int
)

@JsonClass(generateAdapter = true)
data class WsCallEndPayload(
    @Json(name = "call_id") val callId: String,
    val reason: String? = null
)

@JsonClass(generateAdapter = true)
data class WsCallErrorPayload(
    @Json(name = "call_id") val callId: String? = null,
    val code: String = "CALL_ERROR",
    val message: String = "Call signaling error"
)

@JsonClass(generateAdapter = true)
data class WsFileOfferPayload(
    @Json(name = "transfer_id") val transferId: String,
    @Json(name = "recipient_id") val recipientId: String,
    @Json(name = "file_name") val fileName: String,
    @Json(name = "mime_type") val mimeType: String,
    @Json(name = "file_size") val fileSize: Long,
    val checksum: String
)

@JsonClass(generateAdapter = true)
data class WsFileIncomingPayload(
    @Json(name = "transfer_id") val transferId: String,
    @Json(name = "sender_id") val senderId: String,
    @Json(name = "file_name") val fileName: String,
    @Json(name = "mime_type") val mimeType: String,
    @Json(name = "file_size") val fileSize: Long,
    val checksum: String
)

@JsonClass(generateAdapter = true)
data class WsFileActionPayload(
    @Json(name = "transfer_id") val transferId: String,
    val reason: String? = null
)

@JsonClass(generateAdapter = true)
data class WsFileProgressPayload(
    @Json(name = "transfer_id") val transferId: String,
    @Json(name = "bytes_transferred") val bytesTransferred: Long,
    @Json(name = "total_bytes") val totalBytes: Long? = null
)

@JsonClass(generateAdapter = true)
data class WsFileStatusPayload(
    @Json(name = "transfer_id") val transferId: String,
    val status: String,
    val message: String? = null
)

@JsonClass(generateAdapter = true)
data class WsFileErrorPayload(
    @Json(name = "transfer_id") val transferId: String? = null,
    val code: String = "FILE_ERROR",
    val message: String = "File transfer signaling error"
)

/**
 * Strongly-typed sealed hierarchy of all parsed WebSocket events.
 */
sealed class WsIncomingEvent(
    val eventName: String,
    val eventId: String,
    val timestamp: String
) {
    class AuthSuccess(id: String, ts: String, val payload: WsAuthSuccessPayload) :
        WsIncomingEvent("auth.success", id, ts)
    class AuthError(id: String, ts: String, val payload: WsErrorPayload) :
        WsIncomingEvent("auth.error", id, ts)
    class Pong(id: String, ts: String) : WsIncomingEvent("pong", id, ts)
    class PresenceUpdate(id: String, ts: String, val payload: WsPresenceUpdatePayload) :
        WsIncomingEvent("presence.update", id, ts)
    class MessageReceive(id: String, ts: String, val payload: WsMessageReceivePayload) :
        WsIncomingEvent("message.receive", id, ts)
    class MessageDelivered(id: String, ts: String, val payload: WsMessageDeliveredPayload) :
        WsIncomingEvent("message.delivered", id, ts)
    class MessageRead(id: String, ts: String, val payload: WsMessageReadPayload) :
        WsIncomingEvent("message.read", id, ts)
    class MessageError(id: String, ts: String, val payload: WsMessageErrorPayload) :
        WsIncomingEvent("message.error", id, ts)
    class TypingUpdate(id: String, ts: String, val payload: WsTypingPayload) :
        WsIncomingEvent("typing.update", id, ts)
    class CallIncoming(id: String, ts: String, val payload: WsCallIncomingPayload) :
        WsIncomingEvent("call.incoming", id, ts)
    class CallAnswered(id: String, ts: String, val payload: WsCallAnswerPayload) :
        WsIncomingEvent("call.answered", id, ts)
    class CallIceCandidate(id: String, ts: String, val payload: WsCallIceCandidatePayload) :
        WsIncomingEvent("call.ice_candidate", id, ts)
    class CallEnded(id: String, ts: String, val payload: WsCallEndPayload) :
        WsIncomingEvent("call.ended", id, ts)
    class CallError(id: String, ts: String, val payload: WsCallErrorPayload) :
        WsIncomingEvent("call.error", id, ts)
    class FileIncoming(id: String, ts: String, val payload: WsFileIncomingPayload) :
        WsIncomingEvent("file.incoming", id, ts)
    class FileAccept(id: String, ts: String, val payload: WsFileActionPayload) :
        WsIncomingEvent("file.accept", id, ts)
    class FileReject(id: String, ts: String, val payload: WsFileActionPayload) :
        WsIncomingEvent("file.reject", id, ts)
    class FileProgress(id: String, ts: String, val payload: WsFileProgressPayload) :
        WsIncomingEvent("file.progress", id, ts)
    class FileComplete(id: String, ts: String, val payload: WsFileActionPayload) :
        WsIncomingEvent("file.complete", id, ts)
    class FileStatus(id: String, ts: String, val payload: WsFileStatusPayload) :
        WsIncomingEvent("file.status", id, ts)
    class FileError(id: String, ts: String, val payload: WsFileErrorPayload) :
        WsIncomingEvent("file.error", id, ts)
    class Unknown(name: String, id: String, ts: String) :
        WsIncomingEvent(name, id, ts)
}
