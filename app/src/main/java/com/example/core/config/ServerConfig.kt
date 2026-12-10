package com.example.core.config

import java.net.URI

data class ServerFeatures(
    val registration: Boolean = true,
    val messaging: Boolean = true,
    val voiceCalls: Boolean = true,
    val videoCalls: Boolean = true,
    val fileTransfer: Boolean = true,
    val webrtcDataChannel: Boolean = true,
    val relayFallback: Boolean = false,
    val pushNotifications: Boolean = false,
    val e2ee: Boolean = true,
    val maxTransferSizeBytes: Long = 104_857_600L,
    val websocketGateway: Boolean = true
)

data class IceServerConfig(
    val urls: List<String>,
    val username: String? = null,
    val credential: String? = null
)

data class ServerConfig(
    val id: String,
    val name: String,
    val restBaseUrl: String,
    val webSocketUrl: String,
    val description: String = "",
    val allowInsecure: Boolean = false,
    val serverVersion: String? = null,
    val apiVersion: String? = null,
    val maintenanceMode: Boolean = false,
    val setupRequired: Boolean = false,
    val rtcNote: String? = null,
    val lastTestedAtMs: Long? = null,
    val isHealthy: Boolean = false,
    val features: ServerFeatures = ServerFeatures(),
    val iceServers: List<IceServerConfig> = emptyList()
)

sealed class UrlValidationResult {
    data class Valid(
        val normalizedRestBaseUrl: String,
        val normalizedWebSocketUrl: String,
        val isInsecure: Boolean,
        val warningMessage: String? = null
    ) : UrlValidationResult()

    data class Invalid(val reason: String) : UrlValidationResult()
}

object ServerUrlValidator {

    fun validateAndNormalize(
        restUrlInput: String,
        wsUrlInput: String,
        allowInsecure: Boolean
    ): UrlValidationResult {
        val rawRest = restUrlInput.trim()
        val rawWs = wsUrlInput.trim()

        if (rawRest.isEmpty()) {
            return UrlValidationResult.Invalid("REST API base URL is required.")
        }
        if (rawWs.isEmpty()) {
            return UrlValidationResult.Invalid("WebSocket URL is required.")
        }

        val restUri = parseUri(rawRest)
            ?: return UrlValidationResult.Invalid("REST API URL format is invalid.")
        val wsUri = parseUri(rawWs)
            ?: return UrlValidationResult.Invalid("WebSocket URL format is invalid.")

        val restScheme = restUri.scheme?.lowercase()
        val wsScheme = wsUri.scheme?.lowercase()

        if (restScheme !in setOf("https", "http")) {
            return UrlValidationResult.Invalid("REST API URL must use https:// or http://.")
        }
        if (wsScheme !in setOf("wss", "ws")) {
            return UrlValidationResult.Invalid("WebSocket URL must use wss:// or ws://.")
        }
        if (restUri.host.isNullOrBlank()) {
            return UrlValidationResult.Invalid("REST API URL must include a valid host.")
        }
        if (wsUri.host.isNullOrBlank()) {
            return UrlValidationResult.Invalid("WebSocket URL must include a valid host.")
        }

        val isInsecure = restScheme == "http" || wsScheme == "ws"
        if (isInsecure && !allowInsecure) {
            return UrlValidationResult.Invalid(
                "Plaintext HTTP/WS is blocked by default. Enable 'Trusted LAN / Dev Mode' to allow insecure connections."
            )
        }

        val normalizedRest = normalizeRestBaseUrl(restUri)
        val normalizedWs = normalizeWebSocketUrl(wsUri)

        val warning = if (isInsecure) {
            "Warning: Connection uses unencrypted HTTP/WS transport. Enable TLS (HTTPS/WSS) for production servers."
        } else {
            null
        }

        return UrlValidationResult.Valid(
            normalizedRestBaseUrl = normalizedRest,
            normalizedWebSocketUrl = normalizedWs,
            isInsecure = isInsecure,
            warningMessage = warning
        )
    }

    /**
     * Ensures the Retrofit base URL ends with "/api/v1/" as required by the Go backend REST contract.
     */
    fun normalizeRestBaseUrl(uri: URI): String {
        val rawPath = (uri.rawPath ?: "").trimEnd('/')
        val apiPath = when {
            rawPath.endsWith("/api/v1") -> "$rawPath/"
            rawPath.isEmpty() -> "/api/v1/"
            else -> "$rawPath/api/v1/"
        }
        return URI(
            uri.scheme.lowercase(),
            uri.userInfo,
            uri.host,
            uri.port,
            apiPath,
            null,
            null
        ).toString()
    }

    /**
     * Ensures the Go WebSocket endpoint uses "/ws" (never "/wss/v1" or "/api/v1/ws")
     * while preserving explicit custom paths such as "/custom/ws".
     */
    fun normalizeWebSocketUrl(uri: URI): String {
        val rawPath = uri.rawPath?.trimEnd('/') ?: ""
        val path = when {
            rawPath.isBlank() || rawPath == "/" -> "/ws"
            rawPath == "/wss/v1" || rawPath.endsWith("/wss/v1") ->
                rawPath.removeSuffix("/wss/v1").ifEmpty { "" } + "/ws"
            rawPath == "/api/v1/ws" || rawPath.endsWith("/api/v1/ws") ->
                rawPath.removeSuffix("/api/v1/ws").ifEmpty { "" } + "/ws"
            else -> uri.rawPath!!
        }
        return URI(
            uri.scheme.lowercase(),
            uri.userInfo,
            uri.host,
            uri.port,
            path,
            uri.rawQuery,
            null
        ).toString()
    }

    fun sanitizeWebSocketUrlString(rawWsUrl: String): String {
        val uri = parseUri(rawWsUrl.trim()) ?: return rawWsUrl.trim()
        return normalizeWebSocketUrl(uri)
    }

    fun isLocalOrLanHost(host: String): Boolean {
        val h = host.lowercase()
        return h == "localhost" ||
            h == "127.0.0.1" ||
            h == "10.0.2.2" ||
            h.startsWith("10.") ||
            h.startsWith("192.168.") ||
            h.matches(Regex("^172\\.(1[6-9]|2\\d|3[01])\\..*")) ||
            h.endsWith(".local")
    }

    private fun parseUri(raw: String): URI? = try {
        val uri = URI(raw)
        if (uri.scheme == null || uri.host == null) null else uri
    } catch (_: Exception) {
        null
    }
}
