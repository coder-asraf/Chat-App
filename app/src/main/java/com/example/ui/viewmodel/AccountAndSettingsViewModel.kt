package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.config.ServerConfig
import com.example.core.config.ThemeMode
import com.example.core.security.AuthSessionCredentials
import com.example.data.local.DeviceEntity
import com.example.data.remote.NetworkResult
import com.example.data.remote.SessionDto
import com.example.data.repository.AuthAndDeviceRepository
import com.example.data.repository.MessagingRepository
import com.example.data.repository.ServerRepository
import com.example.transfer.FileTransferCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AccountAndSettingsViewModel @Inject constructor(
    private val authRepository: AuthAndDeviceRepository,
    private val serverRepository: ServerRepository,
    private val messagingRepository: MessagingRepository,
    private val transferCoordinator: FileTransferCoordinator
) : ViewModel() {

    val session: StateFlow<AuthSessionCredentials?> = authRepository.sessionFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val activeServer: StateFlow<ServerConfig?> = serverRepository.activeServer
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val themeMode: StateFlow<ThemeMode> = serverRepository.themeMode
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThemeMode.SYSTEM)

    val heartbeatSeconds: StateFlow<Long> = serverRepository.heartbeatIntervalSeconds
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 25L)

    val notificationsEnabled: StateFlow<Boolean> = serverRepository.notificationsEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val devices: StateFlow<List<DeviceEntity>> = session.flatMapLatest { creds ->
        if (creds == null) flowOf(emptyList())
        else authRepository.observeDevices(creds.serverId, creds.userId)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val totalMessagesCount: StateFlow<Int> = session.flatMapLatest { creds ->
        if (creds == null) flowOf(0)
        else messagingRepository.observeTotalMessageCount(creds.serverId, creds.userId)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val _sessionsList = MutableStateFlow<List<SessionDto>>(emptyList())
    val sessionsList: StateFlow<List<SessionDto>> = _sessionsList.asStateFlow()

    private val _storageBytes = MutableStateFlow(0L)
    val storageBytes: StateFlow<Long> = _storageBytes.asStateFlow()

    private val _feedbackMessage = MutableStateFlow<String?>(null)
    val feedbackMessage: StateFlow<String?> = _feedbackMessage.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    fun loadDevices() {
        viewModelScope.launch {
            _isLoading.value = true
            val res = authRepository.refreshDevices()
            if (res is NetworkResult.Failure) {
                _feedbackMessage.value = res.error.userMessage
            }
            _isLoading.value = false
        }
    }

    fun revokeDevice(deviceId: String) {
        viewModelScope.launch {
            when (val res = authRepository.revokeDevice(deviceId)) {
                is NetworkResult.Success -> _feedbackMessage.value = "Device revoked."
                is NetworkResult.Failure -> _feedbackMessage.value = res.error.userMessage
            }
        }
    }

    fun loadSessions() {
        viewModelScope.launch {
            _isLoading.value = true
            when (val res = authRepository.getSessions()) {
                is NetworkResult.Success -> _sessionsList.value = res.data
                is NetworkResult.Failure -> _feedbackMessage.value = res.error.userMessage
            }
            _isLoading.value = false
        }
    }

    fun revokeSession(sessionId: String) {
        viewModelScope.launch {
            when (val res = authRepository.revokeSession(sessionId)) {
                is NetworkResult.Success -> {
                    _sessionsList.value = _sessionsList.value.filterNot { it.id == sessionId }
                    _feedbackMessage.value = "Session terminated."
                }
                is NetworkResult.Failure -> _feedbackMessage.value = res.error.userMessage
            }
        }
    }

    fun changePassword(currentPassword: String, newPassword: String) {
        if (newPassword.length < 6) {
            _feedbackMessage.value = "New password must be at least 6 characters."
            return
        }
        viewModelScope.launch {
            when (val res = authRepository.changePassword(currentPassword, newPassword)) {
                is NetworkResult.Success -> _feedbackMessage.value = "Password updated."
                is NetworkResult.Failure -> _feedbackMessage.value = res.error.userMessage
            }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { serverRepository.setThemeMode(mode) }
    }

    fun setHeartbeatInterval(seconds: Long) {
        viewModelScope.launch { serverRepository.setHeartbeatInterval(seconds) }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch { serverRepository.setNotificationsEnabled(enabled) }
    }

    fun refreshStorageMetrics() {
        viewModelScope.launch {
            val creds = authRepository.currentCredentials() ?: return@launch
            _storageBytes.value = transferCoordinator.calculateLocalStorageBytes(creds.serverId, creds.userId)
        }
    }

    fun clearTransferCache() {
        viewModelScope.launch {
            val freed = transferCoordinator.clearDownloadedCache()
            _storageBytes.value = 0L
            _feedbackMessage.value = "Cleared ${freed / 1024} KB of downloaded files."
        }
    }

    fun purgeOldMessages(days: Int = 30) {
        viewModelScope.launch {
            val count = messagingRepository.purgeOldMessages(days)
            _feedbackMessage.value = "Removed $count messages older than $days days."
        }
    }

    fun purgeAllLocalAccountData() {
        viewModelScope.launch {
            val creds = authRepository.currentCredentials() ?: return@launch
            authRepository.purgeAccountLocalData(creds.serverId, creds.userId)
            _feedbackMessage.value = "Local database cache cleared for current account."
        }
    }

    fun logout(logoutAll: Boolean = false, onLoggedOut: () -> Unit) {
        viewModelScope.launch {
            authRepository.logout(logoutAll)
            onLoggedOut()
        }
    }

    fun clearFeedback() {
        _feedbackMessage.value = null
    }
}
