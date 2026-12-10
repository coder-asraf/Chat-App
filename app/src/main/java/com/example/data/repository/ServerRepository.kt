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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import com.squareup.moshi.Moshi
import okhttp3.OkHttpClient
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
            if (validUrls.isInsecure) "HTTP/WS allowed (Trusted Dev/LAN)" else "TLS HTTPS/WSS verified"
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
        steps += CheckStepStatus("Health Check (/health)", true, "Status: ${health.status}")

        // 3. Server Info
        var serverVersion = health.version ?: "unknown"
        var resolvedName = cleanName
        var resolvedDesc = description.trim()
        var regFlagFromInfo: Boolean? = null
        when (val infoRes = safeApiCaller.call { probeApi.getServerInfo() }) {
            is NetworkResult.Success -> {
                serverVersion = infoRes.data.version
                if (name.isBlank()) resolvedName = infoRes.data.name
                if (resolvedDesc.isBlank() && !infoRes.data.description.isNullOrBlank()) {
                    resolvedDesc = infoRes.data.description
                }
                regFlagFromInfo = infoRes.data.registrationEnabled
                steps += CheckStepStatus(
                    "Server Info (/server/info)",
                    true,
                    "${infoRes.data.name} v${infoRes.data.version}"
                )
            }
            is NetworkResult.Failure -> {
                steps += CheckStepStatus("Server Info (/server/info)", false, infoRes.error.userMessage)
            }
        }

        // 4. Supported Features
        var features = ServerFeatures(registration = regFlagFromInfo ?: true)
        when (val featRes = safeApiCaller.call { probeApi.getServerFeatures() }) {
            is NetworkResult.Success -> {
                val f = featRes.data
                features = ServerFeatures(
                    registration = f.registration,
                    messaging = f.messaging,
                    voiceCalls = f.voiceCalls,
                    videoCalls = f.videoCalls,
                    fileTransfer = f.fileTransfer,
                    webrtcDataChannel = f.webrtcDataChannel,
                    relayFallback = f.relayFallback,
                    pushNotifications = f.pushNotifications,
                    e2ee = f.e2ee
                )
                val enabledSummary = buildList {
                    if (f.messaging) add("Chat")
                    if (f.voiceCalls) add("Voice")
                    if (f.videoCalls) add("Video")
                    if (f.fileTransfer) add("Files")
                    if (f.e2ee) add("E2EE")
                }.joinToString(", ")
                steps += CheckStepStatus("Server Features (/server/features)", true, enabledSummary.ifEmpty { "Basic" })
            }
            is NetworkResult.Failure -> {
                steps += CheckStepStatus("Server Features (/server/features)", false, featRes.error.userMessage)
            }
        }

        // 5. Verify WebSocket availability
        val wsProbe = webSocketManager.testWebSocketAvailability(validUrls.normalizedWebSocketUrl)
        val wsOk = wsProbe.isSuccess
        steps += CheckStepStatus(
            "WebSocket Availability",
            wsOk,
            if (wsOk) "Handshake OK (${wsProbe.getOrNull()}ms)" else (wsProbe.exceptionOrNull()?.message ?: "Failed")
        )

        // 6. Retrieve RTC Config when supported
        var iceServers = emptyList<IceServerConfig>()
        if (features.voiceCalls || features.videoCalls || features.webrtcDataChannel) {
            when (val rtcRes = safeApiCaller.call { probeApi.getRtcConfig() }) {
                is NetworkResult.Success -> {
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

        val candidate = ServerConfig(
            id = existingId ?: UUID.randomUUID().toString(),
            name = resolvedName,
            restBaseUrl = validUrls.normalizedRestBaseUrl,
            webSocketUrl = validUrls.normalizedWebSocketUrl,
            description = resolvedDesc,
            allowInsecure = allowInsecure,
            serverVersion = serverVersion,
            lastTestedAtMs = System.currentTimeMillis(),
            isHealthy = wsOk,
            features = features,
            iceServers = iceServers
        )

        return ServerConnectionTestReport(
            overallSuccess = wsOk,
            candidateConfig = candidate,
            warningMessage = validUrls.warningMessage,
            errorMessage = if (!wsOk) "WebSocket endpoint did not respond." else null,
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
