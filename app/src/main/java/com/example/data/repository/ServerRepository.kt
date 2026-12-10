package com.example.data.repository

import com.example.core.config.IceServerConfig
import com.example.core.config.ServerConfig
import com.example.core.config.ServerConfigDataStore
import com.example.core.config.ServerFeatures
import com.example.core.config.ServerUrlValidator
import com.example.core.config.ThemeMode
import com.example.core.config.UrlValidationResult
import com.example.data.remote.CipherLinkApiService
import com.example.data.remote.DynamicBaseUrlProvider
import com.example.data.remote.NetworkResult
import com.example.data.remote.SafeApiCaller
import com.example.data.websocket.WebSocketManager
import com.example.data.websocket.WebSocketProbeResult
import com.squareup.moshi.Moshi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class CheckStepStatus(
    val label: String,
    val passed: Boolean,
    val detail: String
)

data class ServerConnectionTestReport(
    val overallSuccess: Boolean,
    val candidateConfig: ServerConfig?,
    val warningMessage: String? = null,
    val errorMessage: String? = null,
    val steps: List<CheckStepStatus> = emptyList()
)

@Singleton
class ServerRepository @Inject constructor(
    private val dataStore: ServerConfigDataStore,
    private val baseUrlProvider: DynamicBaseUrlProvider,
    private val safeApiCaller: SafeApiCaller,
    private val webSocketManager: WebSocketManager,
    private val moshi: Moshi
) {
    val savedServers: Flow<List<ServerConfig>> = dataStore.savedServers
    val activeServer: Flow<ServerConfig?> = dataStore.activeServer
    val themeMode: Flow<ThemeMode> = dataStore.themeMode
    val heartbeatIntervalSeconds: Flow<Long> = dataStore.heartbeatIntervalSeconds
    val notificationsEnabled: Flow<Boolean> = dataStore.notificationsEnabled

    suspend fun syncBaseUrlFromStore() {
        val active = dataStore.activeServer.first()
        if (active != null) {
            baseUrlProvider.setBaseUrl(active.restBaseUrl)
        }
    }

    suspend fun testConnection(
        existingId: String?,
        name: String,
        restUrlInput: String,
        wsUrlInput: String,
        description: String,
        allowInsecure: Boolean
    ): ServerConnectionTestReport {
        val steps = mutableListOf<CheckStepStatus>()
        val cleanName = name.trim().ifBlank { "Private Go Server" }

        // 1. Validate URL format
        val urlValidation = ServerUrlValidator.validateAndNormalize(
            restUrlInput = restUrlInput,
            wsUrlInput = wsUrlInput,
            allowInsecure = allowInsecure
        )
        if (urlValidation is UrlValidationResult.Invalid) {
            steps += CheckStepStatus("URL Validation", false, urlValidation.reason)
            return ServerConnectionTestReport(
                overallSuccess = false,
                candidateConfig = null,
                errorMessage = urlValidation.reason,
                steps = steps
            )
        }
        val validUrls = urlValidation as UrlValidationResult.Valid
        steps += CheckStepStatus(
            "URL Validation",
            true,
            if (validUrls.isInsecure) {
                "HTTP/WS allowed (Trusted Dev/LAN) -> ${validUrls.normalizedWebSocketUrl}"
            } else {
                "TLS HTTPS/WSS verified -> ${validUrls.normalizedWebSocketUrl}"
            }
        )

        // Build ephemeral Retrofit against candidate base URL so active session isn't disturbed until saved
        val probeClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
        val probeApi = Retrofit.Builder()
            .baseUrl(validUrls.normalizedRestBaseUrl)
            .client(probeClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(CipherLinkApiService::class.java)

        // 2. Health endpoint
        val healthRes = safeApiCaller.call { probeApi.getHealth() }
        if (healthRes is NetworkResult.Failure) {
            steps += CheckStepStatus("Health Check (/health)", false, healthRes.error.userMessage)
            return ServerConnectionTestReport(
                overallSuccess = false,
                candidateConfig = null,
                warningMessage = validUrls.warningMessage,
                errorMessage = healthRes.error.userMessage,
                steps = steps
            )
        }
        val health = (healthRes as NetworkResult.Success).data
        val healthSummary = buildList {
            add("Status: ${health.status}")
            health.database?.let { add("DB: ${if (it.connected) "connected" else "offline"}") }
            health.websocket?.let { add("WS: ${it.status}") }
        }.joinToString(" • ")
        steps += CheckStepStatus("Health Check (/health)", true, healthSummary)

        // 3. Server Info (matches Go backend ServerInfo JSON)
        var apiVersion = health.version ?: "v1"
        var resolvedName = cleanName
        var regFlagFromInfo: Boolean? = null
        var maintenanceMode = false
        var setupRequired = false
        var infoOk = false
        when (val infoRes = safeApiCaller.call { probeApi.getServerInfo() }) {
            is NetworkResult.Success -> {
                val info = infoRes.data
                infoOk = true
                apiVersion = info.apiVersion
                if (name.isBlank() && info.serverName.isNotBlank()) {
                    resolvedName = info.serverName
                }
                regFlagFromInfo = info.registrationEnabled
                maintenanceMode = info.maintenanceMode
                setupRequired = info.setupRequired
                val flags = buildList {
                    add("${info.serverName} (API ${info.apiVersion})")
                    if (info.maintenanceMode) add("Maintenance Mode")
                    if (info.setupRequired) add("Setup Required")
                }.joinToString(" • ")
                steps += CheckStepStatus(
                    "Server Info (/server/info)",
                    !info.maintenanceMode,
                    flags
                )
            }
            is NetworkResult.Failure -> {
                steps += CheckStepStatus("Server Info (/server/info)", false, infoRes.error.userMessage)
            }
        }

        // 4. Supported Features (matches Go backend ServerFeatures JSON)
        var features = ServerFeatures(registration = regFlagFromInfo ?: true)
        var featuresOk = false
        when (val featRes = safeApiCaller.call { probeApi.getServerFeatures() }) {
            is NetworkResult.Success -> {
                val f = featRes.data
                featuresOk = true
                features = ServerFeatures(
                    registration = f.registrationEnabled,
                    messaging = f.websocketGateway,
                    voiceCalls = f.websocketGateway,
                    videoCalls = f.websocketGateway,
                    fileTransfer = f.webrtcFileTransfer,
                    webrtcDataChannel = f.webrtcFileTransfer,
                    relayFallback = false,
                    pushNotifications = false,
                    e2ee = true,
                    maxTransferSizeBytes = f.maxTransferSize,
                    websocketGateway = f.websocketGateway
                )
                val maxMb = f.maxTransferSize / (1024L * 1024L)
                val summary = "WS Gateway=${f.websocketGateway}, WebRTC Files=${f.webrtcFileTransfer}, Reg=${f.registrationEnabled}, Max=${maxMb}MB"
                steps += CheckStepStatus("Server Features (/server/features)", true, summary)
            }
            is NetworkResult.Failure -> {
                steps += CheckStepStatus("Server Features (/server/features)", false, featRes.error.userMessage)
            }
        }

        // 5. Verify WebSocket endpoint honestly:
        //    - 101 Switching Protocols => real handshake succeeded
        //    - 200 OK => MUST FAIL (HTML/HTTP response is never a WebSocket handshake)
        //    - 401/403 => ticket auth required pre-login (allowed only if gateway enabled & path != /api/v1/...)
        val wsProbe = webSocketManager.testWebSocketAvailability(validUrls.normalizedWebSocketUrl)
        val wsOk: Boolean
        val wsHandshakeConfirmed: Boolean
        val wsErrorMsg: String?
        when (wsProbe) {
            is WebSocketProbeResult.HandshakeSucceeded -> {
                wsOk = true
                wsHandshakeConfirmed = true
                wsErrorMsg = null
                steps += CheckStepStatus(
                    "WebSocket Endpoint",
                    true,
                    "101 Switching Protocols handshake OK (${wsProbe.latencyMs}ms)"
                )
            }
            is WebSocketProbeResult.AuthRequired -> {
                val gatewayReady = features.websocketGateway &&
                    (health.websocket?.status?.equals("ready", ignoreCase = true) != false)
                wsOk = gatewayReady
                wsHandshakeConfirmed = false
                wsErrorMsg = if (gatewayReady) null else "WebSocket gateway is not ready on server."
                steps += CheckStepStatus(
                    "WebSocket Endpoint",
                    gatewayReady,
                    if (gatewayReady) {
                        "HTTP ${wsProbe.httpCode} (ticket required) — gateway ready; 101 handshake completes after login"
                    } else {
                        wsProbe.detail
                    }
                )
            }
            is WebSocketProbeResult.Failed -> {
                wsOk = false
                wsHandshakeConfirmed = false
                wsErrorMsg = wsProbe.reason
                steps += CheckStepStatus(
                    "WebSocket Endpoint",
                    false,
                    wsProbe.reason
                )
            }
        }

        // 6. Retrieve RTC Config
        var iceServers = emptyList<IceServerConfig>()
        var rtcNote: String? = null
        if (features.voiceCalls || features.videoCalls || features.webrtcDataChannel) {
            when (val rtcRes = safeApiCaller.call { probeApi.getRtcConfig() }) {
                is NetworkResult.Success -> {
                    rtcNote = rtcRes.data.note
                    iceServers = rtcRes.data.iceServers.map {
                        IceServerConfig(it.urls, it.username, it.credential)
                    }
                    steps += CheckStepStatus(
                        "RTC Config (/server/rtc-config)",
                        true,
                        "${iceServers.size} ICE server(s)"
                    )
                }
                is NetworkResult.Failure -> {
                    steps += CheckStepStatus(
                        "RTC Config (/server/rtc-config)",
                        false,
                        rtcRes.error.userMessage
                    )
                }
            }
        } else {
            steps += CheckStepStatus("RTC Config", true, "Skipped (RTC disabled by server)")
        }

        val overallOk = infoOk && featuresOk && wsOk && !maintenanceMode
        val combinedError = when {
            maintenanceMode -> "Server is currently in maintenance mode."
            wsErrorMsg != null -> wsErrorMsg
            !infoOk -> "Could not decode /server/info response."
            !featuresOk -> "Could not decode /server/features response."
            else -> null
        }

        val candidate = ServerConfig(
            id = existingId ?: UUID.randomUUID().toString(),
            name = resolvedName,
            restBaseUrl = validUrls.normalizedRestBaseUrl,
            webSocketUrl = validUrls.normalizedWebSocketUrl,
            description = description.trim(),
            allowInsecure = allowInsecure,
            serverVersion = apiVersion,
            apiVersion = apiVersion,
            maintenanceMode = maintenanceMode,
            setupRequired = setupRequired,
            rtcNote = rtcNote,
            lastTestedAtMs = System.currentTimeMillis(),
            isHealthy = wsHandshakeConfirmed || wsOk,
            features = features,
            iceServers = iceServers
        )

        return ServerConnectionTestReport(
            overallSuccess = overallOk,
            candidateConfig = candidate,
            warningMessage = validUrls.warningMessage,
            errorMessage = combinedError,
            steps = steps
        )
    }

    suspend fun saveAndActivateServer(config: ServerConfig): ServerConfig {
        val saved = dataStore.saveServer(config, makeActive = true)
        baseUrlProvider.setBaseUrl(saved.restBaseUrl)
        return saved
    }

    suspend fun activateServer(serverId: String) {
        dataStore.setActiveServer(serverId)
        syncBaseUrlFromStore()
    }

    suspend fun deleteServer(serverId: String) {
        dataStore.deleteServer(serverId)
        syncBaseUrlFromStore()
    }

    suspend fun setThemeMode(mode: ThemeMode) = dataStore.setThemeMode(mode)
    suspend fun setHeartbeatInterval(seconds: Long) = dataStore.setHeartbeatIntervalSeconds(seconds)
    suspend fun setNotificationsEnabled(enabled: Boolean) = dataStore.setNotificationsEnabled(enabled)
}
