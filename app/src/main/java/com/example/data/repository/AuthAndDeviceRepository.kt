package com.example.data.repository

import android.os.Build
import com.example.BuildConfig
import com.example.core.config.ServerConfigDataStore
import com.example.core.security.AuthSessionCredentials
import com.example.core.security.E2eeCryptoEngine
import com.example.core.security.SecureTokenStore
import com.example.data.local.CallHistoryDao
import com.example.data.local.ContactDao
import com.example.data.local.ConversationDao
import com.example.data.local.DeviceDao
import com.example.data.local.DeviceEntity
import com.example.data.local.MessageDao
import com.example.data.local.PendingOperationDao
import com.example.data.local.TransferDao
import com.example.data.local.UserDao
import com.example.data.local.UserEntity
import com.example.data.remote.AppError
import com.example.data.remote.AuthResponse
import com.example.data.remote.ChangePasswordRequest
import com.example.data.remote.CipherLinkApiService
import com.example.data.remote.DeviceDto
import com.example.data.remote.DeviceInfoDto
import com.example.data.remote.LoginRequest
import com.example.data.remote.NetworkResult
import com.example.data.remote.RegisterDeviceRequest
import com.example.data.remote.RegisterRequest
import com.example.data.remote.SafeApiCaller
import com.example.data.remote.SessionDto
import com.example.data.remote.TokenRefreshCoordinator
import com.example.data.remote.UpdateProfileRequest
import com.example.data.remote.UserDto
import com.example.data.websocket.WebSocketManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AuthAndDeviceRepository @Inject constructor(
    private val apiService: CipherLinkApiService,
    private val safeApiCaller: SafeApiCaller,
    private val tokenStore: SecureTokenStore,
    private val tokenRefreshCoordinator: TokenRefreshCoordinator,
    private val serverConfigDataStore: ServerConfigDataStore,
    private val cryptoEngine: E2eeCryptoEngine,
    private val webSocketManager: WebSocketManager,
    private val userDao: UserDao,
    private val deviceDao: DeviceDao,
    private val conversationDao: ConversationDao,
    private val messageDao: MessageDao,
    private val contactDao: ContactDao,
    private val transferDao: TransferDao,
    private val callHistoryDao: CallHistoryDao,
    private val pendingOperationDao: PendingOperationDao
) {
    val sessionFlow: Flow<AuthSessionCredentials?> = tokenStore.sessionFlow
    val sessionEvents = tokenRefreshCoordinator.sessionEvents

    suspend fun currentCredentials(): AuthSessionCredentials? = tokenStore.getCredentials()

    fun observeDevices(serverId: String, accountId: String): Flow<List<DeviceEntity>> =
        deviceDao.observeDevices(serverId, accountId)

    fun observeUser(serverId: String, accountId: String, userId: String): Flow<UserEntity?> =
        userDao.observeUser(serverId, accountId, userId)

    suspend fun login(username: String, password: String): NetworkResult<AuthSessionCredentials> {
        val server = serverConfigDataStore.getActiveServerSnapshot()
            ?: return NetworkResult.Failure(AppError.BadRequest("NO_SERVER", "Configure a server first."))

        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val req = LoginRequest(
            username = username.trim(),
            password = password,
            device = DeviceInfoDto(
                deviceName = deviceName,
                platform = "android",
                appVersion = BuildConfig.VERSION_NAME
            )
        )
        return when (val result = safeApiCaller.call { apiService.login(req) }) {
            is NetworkResult.Success -> handleAuthSuccess(server.id, result.data)
            is NetworkResult.Failure -> result
        }
    }

    suspend fun register(
        username: String,
        password: String,
        displayName: String
    ): NetworkResult<AuthSessionCredentials> {
        val server = serverConfigDataStore.getActiveServerSnapshot()
            ?: return NetworkResult.Failure(AppError.BadRequest("NO_SERVER", "Configure a server first."))
        if (!server.features.registration) {
            return NetworkResult.Failure(
                AppError.Forbidden("REGISTRATION_DISABLED", "Registration is disabled on this server.")
            )
        }

        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val req = RegisterRequest(
            username = username.trim(),
            password = password,
            displayName = displayName.trim().ifBlank { username.trim() },
            device = DeviceInfoDto(
                deviceName = deviceName,
                platform = "android",
                appVersion = BuildConfig.VERSION_NAME
            )
        )
        return when (val result = safeApiCaller.call { apiService.register(req) }) {
            is NetworkResult.Success -> handleAuthSuccess(server.id, result.data)
            is NetworkResult.Failure -> result
        }
    }

    private suspend fun handleAuthSuccess(
        serverId: String,
        auth: AuthResponse
    ): NetworkResult<AuthSessionCredentials> {
        val stableDeviceUuid = tokenStore.getOrCreateStableDeviceUuid { UUID.randomUUID().toString() }
        val resolvedDeviceId = auth.deviceId?.takeIf { it.isNotBlank() } ?: stableDeviceUuid
        val creds = AuthSessionCredentials(
            serverId = serverId,
            userId = auth.user.id,
            username = auth.user.username,
            displayName = auth.user.displayName,
            deviceId = resolvedDeviceId,
            accessToken = auth.accessToken,
            refreshToken = auth.refreshToken,
            expiresAtEpochMs = System.currentTimeMillis() + (auth.expiresIn * 1000L)
        )
        tokenStore.saveCredentials(creds)

        // Generate local E2EE identity keys (private keys stay encrypted in Keystore)
        val keys = cryptoEngine.getOrCreateLocalIdentity(serverId, auth.user.id)

        userDao.upsertUser(
            UserEntity(
                serverId = serverId,
                accountId = auth.user.id,
                userId = auth.user.id,
                username = auth.user.username,
                displayName = auth.user.displayName,
                status = auth.user.status,
                publicIdentityKey = keys.combinedPublicBundleB64(),
                isVerified = true
            )
        )

        // Idempotent device registration with public key only
        val regResult = registerCurrentDevice(creds, keys.combinedPublicBundleB64(), keys)
        val finalCreds = if (regResult is NetworkResult.Success) {
            creds.copy(deviceId = regResult.data.id).also { tokenStore.saveCredentials(it) }
        } else {
            creds
        }

        webSocketManager.connect(forceReconnect = true)
        return NetworkResult.Success(finalCreds)
    }

    suspend fun registerCurrentDevice(
        creds: AuthSessionCredentials,
        publicKeyBundle: String,
        keys: com.example.core.security.DeviceIdentityKeys
    ): NetworkResult<DeviceDto> {
        val req = RegisterDeviceRequest(
            deviceId = creds.deviceId,
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            platform = "android",
            appVersion = BuildConfig.VERSION_NAME,
            publicIdentityKey = publicKeyBundle,
            signedPreKey = keys.signedPreKeyPublicB64,
            signedPreKeySignature = keys.signedPreKeySignatureB64,
            oneTimePreKeys = keys.oneTimePreKeysPublicB64
        )
        val result = safeApiCaller.call { apiService.registerDevice(req) }
        if (result is NetworkResult.Success) {
            val dto = result.data
            deviceDao.upsertDevices(
                listOf(
                    DeviceEntity(
                        serverId = creds.serverId,
                        accountId = creds.userId,
                        deviceId = dto.id,
                        deviceName = dto.deviceName,
                        platform = dto.platform,
                        appVersion = dto.appVersion,
                        publicIdentityKey = dto.publicIdentityKey ?: publicKeyBundle,
                        lastActiveAt = dto.lastActiveAt,
                        isCurrentDevice = true
                    )
                )
            )
        }
        return result
    }

    suspend fun refreshDevices(): NetworkResult<List<DeviceDto>> {
        val creds = tokenStore.getCredentials()
            ?: return NetworkResult.Failure(AppError.Unauthorized("AUTH_REQUIRED", "Sign in required."))
        return when (val res = safeApiCaller.call { apiService.getDevices() }) {
            is NetworkResult.Success -> {
                val list = res.data.devices
                deviceDao.upsertDevices(
                    list.map { dto ->
                        DeviceEntity(
                            serverId = creds.serverId,
                            accountId = creds.userId,
                            deviceId = dto.id,
                            deviceName = dto.deviceName,
                            platform = dto.platform,
                            appVersion = dto.appVersion,
                            publicIdentityKey = dto.publicIdentityKey,
                            lastActiveAt = dto.lastActiveAt,
                            isCurrentDevice = dto.current || dto.id == creds.deviceId
                        )
                    }
                )
                NetworkResult.Success(list)
            }
            is NetworkResult.Failure -> res
        }
    }

    suspend fun revokeDevice(deviceId: String): NetworkResult<Unit> {
        val creds = tokenStore.getCredentials()
            ?: return NetworkResult.Failure(AppError.Unauthorized("AUTH_REQUIRED", "Sign in required."))
        return when (val res = safeApiCaller.call { apiService.revokeDevice(deviceId) }) {
            is NetworkResult.Success -> {
                deviceDao.deleteDevice(creds.serverId, creds.userId, deviceId)
                cryptoEngine.invalidatePeerSession(creds.serverId, creds.userId, creds.userId, deviceId)
                if (deviceId == creds.deviceId) {
                    logoutLocally()
                }
                NetworkResult.Success(Unit)
            }
            is NetworkResult.Failure -> res
        }
    }

    suspend fun getSessions(): NetworkResult<List<SessionDto>> {
        return when (val res = safeApiCaller.call { apiService.getSessions() }) {
            is NetworkResult.Success -> NetworkResult.Success(res.data.sessions)
            is NetworkResult.Failure -> res
        }
    }

    suspend fun revokeSession(sessionId: String): NetworkResult<Unit> {
        return when (val res = safeApiCaller.call { apiService.revokeSession(sessionId) }) {
            is NetworkResult.Success -> NetworkResult.Success(Unit)
            is NetworkResult.Failure -> res
        }
    }

    suspend fun fetchMe(): NetworkResult<UserDto> {
        val creds = tokenStore.getCredentials()
            ?: return NetworkResult.Failure(AppError.Unauthorized("AUTH_REQUIRED", "Sign in required."))
        return when (val res = safeApiCaller.call { apiService.getMe() }) {
            is NetworkResult.Success -> {
                val u = res.data
                userDao.upsertUser(
                    UserEntity(
                        serverId = creds.serverId,
                        accountId = creds.userId,
                        userId = u.id,
                        username = u.username,
                        displayName = u.displayName,
                        status = u.status,
                        publicIdentityKey = u.publicIdentityKey,
                        isVerified = true
                    )
                )
                NetworkResult.Success(u)
            }
            is NetworkResult.Failure -> res
        }
    }

    suspend fun updateProfile(displayName: String, status: String? = null): NetworkResult<UserDto> {
        val creds = tokenStore.getCredentials()
            ?: return NetworkResult.Failure(AppError.Unauthorized("AUTH_REQUIRED", "Sign in required."))
        val res = safeApiCaller.call {
            apiService.updateMe(UpdateProfileRequest(displayName = displayName.trim(), status = status))
        }
        if (res is NetworkResult.Success) {
            val u = res.data
            tokenStore.saveCredentials(creds.copy(displayName = u.displayName))
            userDao.upsertUser(
                UserEntity(
                    serverId = creds.serverId,
                    accountId = creds.userId,
                    userId = u.id,
                    username = u.username,
                    displayName = u.displayName,
                    status = u.status,
                    publicIdentityKey = u.publicIdentityKey,
                    isVerified = true
                )
            )
        }
        return res
    }

    suspend fun searchUsers(query: String, page: Int = 1, limit: Int = 20): NetworkResult<List<UserDto>> {
        return when (val res = safeApiCaller.call { apiService.searchUsers(query.trim(), page, limit) }) {
            is NetworkResult.Success -> NetworkResult.Success(res.data.users)
            is NetworkResult.Failure -> res
        }
    }

    suspend fun getUser(userId: String): NetworkResult<UserDto> {
        val creds = tokenStore.getCredentials()
        val res = safeApiCaller.call { apiService.getUser(userId) }
        if (res is NetworkResult.Success && creds != null) {
            val u = res.data
            val existing = userDao.getUser(creds.serverId, creds.userId, u.id)
            userDao.upsertUser(
                UserEntity(
                    serverId = creds.serverId,
                    accountId = creds.userId,
                    userId = u.id,
                    username = u.username,
                    displayName = u.displayName,
                    status = u.status,
                    publicIdentityKey = u.publicIdentityKey ?: existing?.publicIdentityKey,
                    isVerified = existing?.isVerified ?: false
                )
            )
        }
        return res
    }

    suspend fun changePassword(currentPassword: String, newPassword: String): NetworkResult<Unit> {
        return when (val res = safeApiCaller.call {
            apiService.changePassword(ChangePasswordRequest(currentPassword, newPassword))
        }) {
            is NetworkResult.Success -> NetworkResult.Success(Unit)
            is NetworkResult.Failure -> res
        }
    }

    suspend fun rotateLocalIdentityKeys(): NetworkResult<String> {
        val creds = tokenStore.getCredentials()
            ?: return NetworkResult.Failure(AppError.Unauthorized("AUTH_REQUIRED", "Sign in required."))
        val rotated = cryptoEngine.rotateKeys(creds.serverId, creds.userId)
        val bundle = rotated.combinedPublicBundleB64()
        registerCurrentDevice(creds, bundle, rotated)
        return NetworkResult.Success(bundle)
    }

    suspend fun logout(logoutAll: Boolean = false): NetworkResult<Unit> {
        val res = if (logoutAll) {
            safeApiCaller.call { apiService.logoutAll() }
        } else {
            safeApiCaller.call { apiService.logout() }
        }
        logoutLocally()
        return when (res) {
            is NetworkResult.Success -> NetworkResult.Success(Unit)
            is NetworkResult.Failure -> res
        }
    }

    suspend fun logoutLocally() {
        webSocketManager.disconnect(clearQueue = true, reason = "User logged out")
        tokenStore.clear()
    }

    suspend fun purgeAccountLocalData(serverId: String, accountId: String) {
        conversationDao.clearAccount(serverId, accountId)
        messageDao.clearAccount(serverId, accountId)
        contactDao.clearAccount(serverId, accountId)
        deviceDao.clearAccount(serverId, accountId)
        transferDao.clearAccount(serverId, accountId)
        callHistoryDao.clearAccount(serverId, accountId)
        pendingOperationDao.clearAccount(serverId, accountId)
        userDao.clearAccount(serverId, accountId)
    }
}
