package com.example.core.config

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private val Context.serverPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "cipherlink_server_prefs"
)

enum class ThemeMode {
    SYSTEM, LIGHT, DARK
}

@JsonClass(generateAdapter = true)
data class PersistedServerConfig(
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
    val registrationEnabled: Boolean = true,
    val messagingEnabled: Boolean = true,
    val voiceCallsEnabled: Boolean = true,
    val videoCallsEnabled: Boolean = true,
    val fileTransferEnabled: Boolean = true,
    val webrtcDataChannelEnabled: Boolean = true,
    val relayFallbackEnabled: Boolean = false,
    val pushNotificationsEnabled: Boolean = false,
    val e2eeEnabled: Boolean = true,
    val maxTransferSizeBytes: Long = 104_857_600L,
    val websocketGatewayEnabled: Boolean = true,
    val iceServersJson: String = "[]"
)

@Singleton
class ServerConfigDataStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val moshi: Moshi
) {
    private val activeServerIdKey = stringPreferencesKey("active_server_id")
    private val serversJsonKey = stringPreferencesKey("saved_servers_json")
    private val themeModeKey = stringPreferencesKey("theme_mode")
    private val heartbeatIntervalSecKey = longPreferencesKey("heartbeat_interval_sec")
    private val notificationsEnabledKey = booleanPreferencesKey("notifications_enabled")

    private val listType = Types.newParameterizedType(List::class.java, PersistedServerConfig::class.java)
    private val iceListType = Types.newParameterizedType(List::class.java, IceServerConfigDto::class.java)

    val savedServers: Flow<List<ServerConfig>> = context.serverPrefsDataStore.data.map { prefs ->
        decodeServers(prefs[serversJsonKey])
    }

    val activeServer: Flow<ServerConfig?> = context.serverPrefsDataStore.data.map { prefs ->
        val servers = decodeServers(prefs[serversJsonKey])
        val activeId = prefs[activeServerIdKey]
        servers.firstOrNull { it.id == activeId } ?: servers.firstOrNull()
    }

    val themeMode: Flow<ThemeMode> = context.serverPrefsDataStore.data.map { prefs ->
        prefs[themeModeKey]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.SYSTEM
    }

    val heartbeatIntervalSeconds: Flow<Long> = context.serverPrefsDataStore.data.map { prefs ->
        (prefs[heartbeatIntervalSecKey] ?: 25L).coerceIn(10L, 120L)
    }

    val notificationsEnabled: Flow<Boolean> = context.serverPrefsDataStore.data.map { prefs ->
        prefs[notificationsEnabledKey] ?: true
    }

    suspend fun getActiveServerSnapshot(): ServerConfig? = activeServer.first()

    suspend fun saveServer(config: ServerConfig, makeActive: Boolean = true): ServerConfig {
        val sanitizedWs = ServerUrlValidator.sanitizeWebSocketUrlString(config.webSocketUrl)
        val normalizedConfig = config.copy(webSocketUrl = sanitizedWs)
        val finalConfig = if (normalizedConfig.id.isBlank()) {
            normalizedConfig.copy(id = UUID.randomUUID().toString())
        } else {
            normalizedConfig
        }
        context.serverPrefsDataStore.edit { prefs ->
            val current = decodeServers(prefs[serversJsonKey]).toMutableList()
            val idx = current.indexOfFirst { it.id == finalConfig.id }
            if (idx >= 0) {
                current[idx] = finalConfig
            } else {
                current.add(0, finalConfig)
            }
            prefs[serversJsonKey] = encodeServers(current)
            if (makeActive) {
                prefs[activeServerIdKey] = finalConfig.id
            }
        }
        return finalConfig
    }

    suspend fun setActiveServer(serverId: String) {
        context.serverPrefsDataStore.edit { prefs ->
            prefs[activeServerIdKey] = serverId
        }
    }

    suspend fun deleteServer(serverId: String) {
        context.serverPrefsDataStore.edit { prefs ->
            val remaining = decodeServers(prefs[serversJsonKey]).filterNot { it.id == serverId }
            prefs[serversJsonKey] = encodeServers(remaining)
            if (prefs[activeServerIdKey] == serverId) {
                if (remaining.isNotEmpty()) {
                    prefs[activeServerIdKey] = remaining.first().id
                } else {
                    prefs.remove(activeServerIdKey)
                }
            }
        }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.serverPrefsDataStore.edit { prefs ->
            prefs[themeModeKey] = mode.name
        }
    }

    suspend fun setHeartbeatIntervalSeconds(seconds: Long) {
        context.serverPrefsDataStore.edit { prefs ->
            prefs[heartbeatIntervalSecKey] = seconds.coerceIn(10L, 120L)
        }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        context.serverPrefsDataStore.edit { prefs ->
            prefs[notificationsEnabledKey] = enabled
        }
    }

    private fun decodeServers(json: String?): List<ServerConfig> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val adapter = moshi.adapter<List<PersistedServerConfig>>(listType)
            adapter.fromJson(json).orEmpty().map { it.toDomain() }
        }.getOrDefault(emptyList())
    }

    private fun encodeServers(list: List<ServerConfig>): String {
        val adapter = moshi.adapter<List<PersistedServerConfig>>(listType)
        return adapter.toJson(list.map { it.toPersisted() })
    }

    private fun PersistedServerConfig.toDomain(): ServerConfig {
        val iceAdapter = moshi.adapter<List<IceServerConfigDto>>(iceListType)
        val iceList = runCatching { iceAdapter.fromJson(iceServersJson).orEmpty() }
            .getOrDefault(emptyList())
            .map { IceServerConfig(it.urls, it.username, it.credential) }

        return ServerConfig(
            id = id,
            name = name,
            restBaseUrl = restBaseUrl,
            webSocketUrl = ServerUrlValidator.sanitizeWebSocketUrlString(webSocketUrl),
            description = description,
            allowInsecure = allowInsecure,
            serverVersion = serverVersion,
            apiVersion = apiVersion,
            maintenanceMode = maintenanceMode,
            setupRequired = setupRequired,
            rtcNote = rtcNote,
            lastTestedAtMs = lastTestedAtMs,
            isHealthy = isHealthy,
            features = ServerFeatures(
                registration = registrationEnabled,
                messaging = messagingEnabled,
                voiceCalls = voiceCallsEnabled,
                videoCalls = videoCallsEnabled,
                fileTransfer = fileTransferEnabled,
                webrtcDataChannel = webrtcDataChannelEnabled,
                relayFallback = relayFallbackEnabled,
                pushNotifications = pushNotificationsEnabled,
                e2ee = e2eeEnabled,
                maxTransferSizeBytes = maxTransferSizeBytes,
                websocketGateway = websocketGatewayEnabled
            ),
            iceServers = iceList
        )
    }

    private fun ServerConfig.toPersisted(): PersistedServerConfig {
        val iceAdapter = moshi.adapter<List<IceServerConfigDto>>(iceListType)
        val iceJson = iceAdapter.toJson(
            iceServers.map { IceServerConfigDto(it.urls, it.username, it.credential) }
        )
        return PersistedServerConfig(
            id = id,
            name = name,
            restBaseUrl = restBaseUrl,
            webSocketUrl = ServerUrlValidator.sanitizeWebSocketUrlString(webSocketUrl),
            description = description,
            allowInsecure = allowInsecure,
            serverVersion = serverVersion,
            apiVersion = apiVersion,
            maintenanceMode = maintenanceMode,
            setupRequired = setupRequired,
            rtcNote = rtcNote,
            lastTestedAtMs = lastTestedAtMs,
            isHealthy = isHealthy,
            registrationEnabled = features.registration,
            messagingEnabled = features.messaging,
            voiceCallsEnabled = features.voiceCalls,
            videoCallsEnabled = features.videoCalls,
            fileTransferEnabled = features.fileTransfer,
            webrtcDataChannelEnabled = features.webrtcDataChannel,
            relayFallbackEnabled = features.relayFallback,
            pushNotificationsEnabled = features.pushNotifications,
            e2eeEnabled = features.e2ee,
            maxTransferSizeBytes = features.maxTransferSizeBytes,
            websocketGatewayEnabled = features.websocketGateway,
            iceServersJson = iceJson
        )
    }

    @JsonClass(generateAdapter = true)
    data class IceServerConfigDto(
        val urls: List<String>,
        val username: String? = null,
        val credential: String? = null
    )
}
