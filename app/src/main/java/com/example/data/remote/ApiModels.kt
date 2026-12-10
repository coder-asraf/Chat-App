package com.example.data.remote

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

// --- Error Handling ---

@JsonClass(generateAdapter = true)
data class ApiErrorEnvelope(
    val error: ApiErrorDetail? = null
)

@JsonClass(generateAdapter = true)
data class ApiErrorDetail(
    val code: String = "UNKNOWN_ERROR",
    val message: String = "An unexpected error occurred."
)

sealed class AppError(
    val code: String,
    val userMessage: String,
    val httpStatus: Int? = null,
    val isAuthTerminal: Boolean = false
) {
    class BadRequest(code: String, message: String) : AppError(code, message, 400)
    class Unauthorized(code: String, message: String, terminal: Boolean = false) :
        AppError(code, message, 401, terminal)
    class Forbidden(code: String, message: String, terminal: Boolean = false) :
        AppError(code, message, 403, terminal)
    class NotFound(code: String, message: String) : AppError(code, message, 404)
    class Conflict(code: String, message: String) : AppError(code, message, 409)
    class Validation(code: String, message: String) : AppError(code, message, 422)
    class RateLimited(code: String, message: String) : AppError(code, message, 429)
    class ServerFailure(code: String, message: String, status: Int) : AppError(code, message, status)
    class NetworkTimeout(message: String = "Connection timed out. Please try again.") :
        AppError("NETWORK_TIMEOUT", message)
    class DnsFailure(message: String = "Could not resolve server hostname. Check your URL.") :
        AppError("DNS_FAILURE", message)
    class ConnectionRefused(message: String = "Server refused connection or is offline.") :
        AppError("CONNECTION_REFUSED", message)
    class MalformedPayload(message: String = "Server returned an unexpected response format.") :
        AppError("MALFORMED_JSON", message)
    class InsecureUrlBlocked(message: String) : AppError("INSECURE_URL_BLOCKED", message)
    class Unknown(message: String = "Request failed. Please try again.") : AppError("UNKNOWN", message)
}

sealed class NetworkResult<out T> {
    data class Success<T>(val data: T) : NetworkResult<T>()
    data class Failure(val error: AppError) : NetworkResult<Nothing>()
}

// --- Server Discovery & Config ---

@JsonClass(generateAdapter = true)
data class HealthDatabaseDto(
    val connected: Boolean = false,
    val migrations: Int = 0
)

@JsonClass(generateAdapter = true)
data class HealthWebSocketDto(
    @Json(name = "active_connections") val activeConnections: Int = 0,
    val status: String = "unknown"
)

@JsonClass(generateAdapter = true)
data class HealthResponse(
    val status: String,
    val timestamp: String? = null,
    val database: HealthDatabaseDto? = null,
    val websocket: HealthWebSocketDto? = null,
    val version: String? = null,
    @Json(name = "uptime_seconds") val uptimeSeconds: Long? = null
)

@JsonClass(generateAdapter = true)
data class ServerInfoResponse(
    @Json(name = "server_name") val serverName: String,
    @Json(name = "registration_enabled") val registrationEnabled: Boolean,
    @Json(name = "maintenance_mode") val maintenanceMode: Boolean,
    @Json(name = "setup_required") val setupRequired: Boolean,
    @Json(name = "api_version") val apiVersion: String
)

@JsonClass(generateAdapter = true)
data class ServerFeaturesResponse(
    @Json(name = "max_transfer_size") val maxTransferSize: Long,
    @Json(name = "registration_enabled") val registrationEnabled: Boolean,
    @Json(name = "webrtc_file_transfer") val webrtcFileTransfer: Boolean,
    @Json(name = "websocket_gateway") val websocketGateway: Boolean
)

@JsonClass(generateAdapter = true)
data class RtcConfigResponse(
    @Json(name = "ice_servers") val iceServers: List<IceServerDto> = emptyList(),
    val note: String? = null
)

@JsonClass(generateAdapter = true)
data class IceServerDto(
    val urls: List<String> = emptyList(),
    val username: String? = null,
    val credential: String? = null
)

// --- Authentication ---

@JsonClass(generateAdapter = true)
data class DeviceInfoDto(
    @Json(name = "device_name") val deviceName: String,
    val platform: String = "android",
    @Json(name = "app_version") val appVersion: String
)

@JsonClass(generateAdapter = true)
data class RegisterRequest(
    val username: String,
    val password: String,
    @Json(name = "display_name") val displayName: String,
    val device: DeviceInfoDto
)

@JsonClass(generateAdapter = true)
data class LoginRequest(
    val username: String,
    val password: String,
    val device: DeviceInfoDto
)

@JsonClass(generateAdapter = true)
data class RefreshTokenRequest(
    @Json(name = "refresh_token") val refreshToken: String
)

@JsonClass(generateAdapter = true)
data class ChangePasswordRequest(
    @Json(name = "current_password") val currentPassword: String,
    @Json(name = "new_password") val newPassword: String
)

@JsonClass(generateAdapter = true)
data class AuthResponse(
    @Json(name = "access_token") val accessToken: String,
    @Json(name = "refresh_token") val refreshToken: String,
    @Json(name = "token_type") val tokenType: String = "Bearer",
    @Json(name = "expires_in") val expiresIn: Long = 900,
    val user: UserDto,
    @Json(name = "device_id") val deviceId: String? = null
)

@JsonClass(generateAdapter = true)
data class WsTicketResponse(
    val ticket: String,
    @Json(name = "expires_in") val expiresIn: Long = 30
)

@JsonClass(generateAdapter = true)
data class SessionDto(
    val id: String,
    @Json(name = "device_id") val deviceId: String? = null,
    @Json(name = "device_name") val deviceName: String? = null,
    val platform: String? = null,
    @Json(name = "ip_address") val ipAddress: String? = null,
    @Json(name = "created_at") val createdAt: String? = null,
    @Json(name = "last_active_at") val lastActiveAt: String? = null,
    val current: Boolean = false
)

@JsonClass(generateAdapter = true)
data class SessionsListResponse(
    val sessions: List<SessionDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class MessageOnlyResponse(
    val status: String? = null,
    val message: String? = null
)

// --- Users ---

@JsonClass(generateAdapter = true)
data class UserDto(
    val id: String,
    val username: String,
    @Json(name = "display_name") val displayName: String,
    val status: String = "active",
    @Json(name = "public_identity_key") val publicIdentityKey: String? = null
)

@JsonClass(generateAdapter = true)
data class UpdateProfileRequest(
    @Json(name = "display_name") val displayName: String? = null,
    val status: String? = null
)

@JsonClass(generateAdapter = true)
data class UsersPageResponse(
    val users: List<UserDto> = emptyList(),
    val page: Int = 1,
    val limit: Int = 20,
    val total: Int? = null
)

// --- Devices ---

@JsonClass(generateAdapter = true)
data class RegisterDeviceRequest(
    @Json(name = "device_id") val deviceId: String? = null,
    @Json(name = "device_name") val deviceName: String,
    val platform: String = "android",
    @Json(name = "app_version") val appVersion: String,
    @Json(name = "public_identity_key") val publicIdentityKey: String,
    @Json(name = "signed_prekey") val signedPreKey: String? = null,
    @Json(name = "signed_prekey_signature") val signedPreKeySignature: String? = null,
    @Json(name = "one_time_prekeys") val oneTimePreKeys: List<String>? = null
)

@JsonClass(generateAdapter = true)
data class DeviceDto(
    val id: String,
    @Json(name = "device_name") val deviceName: String,
    val platform: String = "android",
    @Json(name = "app_version") val appVersion: String = "1.0.0",
    @Json(name = "public_identity_key") val publicIdentityKey: String? = null,
    @Json(name = "last_active_at") val lastActiveAt: String? = null,
    val current: Boolean = false
)

@JsonClass(generateAdapter = true)
data class DevicesListResponse(
    val devices: List<DeviceDto> = emptyList()
)

// --- Contacts ---

@JsonClass(generateAdapter = true)
data class ContactDto(
    @Json(name = "user_id") val userId: String,
    val username: String,
    @Json(name = "display_name") val displayName: String,
    val status: String = "active",
    @Json(name = "public_identity_key") val publicIdentityKey: String? = null,
    val blocked: Boolean = false
)

@JsonClass(generateAdapter = true)
data class ContactsListResponse(
    val contacts: List<ContactDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class SendContactRequest(
    @Json(name = "recipient_id") val recipientId: String? = null,
    val username: String? = null
)

@JsonClass(generateAdapter = true)
data class ContactRequestDto(
    val id: String,
    @Json(name = "sender_id") val senderId: String,
    @Json(name = "recipient_id") val recipientId: String,
    val username: String,
    @Json(name = "display_name") val displayName: String,
    val direction: String, // "incoming" or "outgoing"
    val status: String = "pending",
    @Json(name = "created_at") val createdAt: String? = null
)

@JsonClass(generateAdapter = true)
data class ContactRequestsResponse(
    val requests: List<ContactRequestDto> = emptyList()
)

// --- File Transfers ---

@JsonClass(generateAdapter = true)
data class CreateTransferRequest(
    @Json(name = "recipient_id") val recipientId: String,
    @Json(name = "file_name") val fileName: String,
    @Json(name = "mime_type") val mimeType: String,
    @Json(name = "file_size") val fileSize: Long,
    val checksum: String
)

@JsonClass(generateAdapter = true)
data class CompleteTransferRequest(
    val checksum: String? = null,
    @Json(name = "bytes_transferred") val bytesTransferred: Long? = null
)

@JsonClass(generateAdapter = true)
data class TransferDto(
    val id: String,
    @Json(name = "sender_id") val senderId: String? = null,
    @Json(name = "recipient_id") val recipientId: String? = null,
    @Json(name = "file_name") val fileName: String,
    @Json(name = "mime_type") val mimeType: String,
    @Json(name = "file_size") val fileSize: Long,
    val checksum: String,
    val status: String,
    @Json(name = "expires_at") val expiresAt: String? = null,
    @Json(name = "created_at") val createdAt: String? = null
)

@JsonClass(generateAdapter = true)
data class TransfersListResponse(
    val transfers: List<TransferDto> = emptyList()
)
