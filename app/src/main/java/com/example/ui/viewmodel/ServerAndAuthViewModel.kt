package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.config.ServerConfig
import com.example.core.config.ServerUrlValidator
import com.example.core.config.UrlValidationResult
import com.example.data.remote.NetworkResult
import com.example.data.repository.AuthAndDeviceRepository
import com.example.data.repository.ServerConnectionTestReport
import com.example.data.repository.ServerRepository
import com.example.data.websocket.ConnectionState
import com.example.data.websocket.WebSocketManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed class SplashDestination {
    data object Loading : SplashDestination()
    data object NeedsServer : SplashDestination()
    data object NeedsLogin : SplashDestination()
    data object Ready : SplashDestination()
}

data class AuthUiState(
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val isSuccess: Boolean = false
)

@HiltViewModel
class ServerAndAuthViewModel @Inject constructor(
    private val serverRepository: ServerRepository,
    private val authRepository: AuthAndDeviceRepository,
    private val webSocketManager: WebSocketManager
) : ViewModel() {

    val savedServers: StateFlow<List<ServerConfig>> = serverRepository.savedServers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val activeServer: StateFlow<ServerConfig?> = serverRepository.activeServer
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val connectionState: StateFlow<ConnectionState> = webSocketManager.connectionState

    private val _splashDestination = MutableStateFlow<SplashDestination>(SplashDestination.Loading)
    val splashDestination: StateFlow<SplashDestination> = _splashDestination.asStateFlow()

    private val _testReport = MutableStateFlow<ServerConnectionTestReport?>(null)
    val testReport: StateFlow<ServerConnectionTestReport?> = _testReport.asStateFlow()

    private val _isTestingServer = MutableStateFlow(false)
    val isTestingServer: StateFlow<Boolean> = _isTestingServer.asStateFlow()

    private val _authUiState = MutableStateFlow(AuthUiState())
    val authUiState: StateFlow<AuthUiState> = _authUiState.asStateFlow()

    fun evaluateStartupDestination() {
        viewModelScope.launch {
            serverRepository.syncBaseUrlFromStore()
            val server = serverRepository.activeServer.first()
            if (server == null) {
                _splashDestination.value = SplashDestination.NeedsServer
                return@launch
            }
            val creds = authRepository.currentCredentials()
            if (creds == null || creds.serverId != server.id) {
                _splashDestination.value = SplashDestination.NeedsLogin
                return@launch
            }
            webSocketManager.connect()
            _splashDestination.value = SplashDestination.Ready
        }
    }

    fun validateUrlPreview(restUrl: String, wsUrl: String, allowInsecure: Boolean): UrlValidationResult {
        return ServerUrlValidator.validateAndNormalize(restUrl, wsUrl, allowInsecure)
    }

    fun runServerConnectionTest(
        existingId: String?,
        name: String,
        restUrl: String,
        wsUrl: String,
        description: String,
        allowInsecure: Boolean
    ) {
        viewModelScope.launch {
            _isTestingServer.value = true
            _testReport.value = null
            val report = serverRepository.testConnection(
                existingId = existingId,
                name = name,
                restUrlInput = restUrl,
                wsUrlInput = wsUrl,
                description = description,
                allowInsecure = allowInsecure
            )
            _testReport.value = report
            _isTestingServer.value = false
        }
    }

    fun saveTestedServer(config: ServerConfig, onSaved: () -> Unit) {
        viewModelScope.launch {
            serverRepository.saveAndActivateServer(config)
            onSaved()
        }
    }

    fun activateExistingServer(serverId: String, onActivated: () -> Unit) {
        viewModelScope.launch {
            authRepository.logoutLocally()
            serverRepository.activateServer(serverId)
            onActivated()
        }
    }

    fun deleteServer(serverId: String) {
        viewModelScope.launch {
            serverRepository.deleteServer(serverId)
        }
    }

    fun login(username: String, password: String) {
        if (username.isBlank() || password.isBlank()) {
            _authUiState.value = AuthUiState(errorMessage = "Enter both username and password.")
            return
        }
        viewModelScope.launch {
            _authUiState.value = AuthUiState(isLoading = true)
            when (val res = authRepository.login(username, password)) {
                is NetworkResult.Success -> _authUiState.value = AuthUiState(isSuccess = true)
                is NetworkResult.Failure -> _authUiState.value = AuthUiState(errorMessage = res.error.userMessage)
            }
        }
    }

    fun register(username: String, displayName: String, password: String, confirmPassword: String) {
        if (username.isBlank() || password.length < 6) {
            _authUiState.value = AuthUiState(errorMessage = "Username and password (6+ chars) are required.")
            return
        }
        if (password != confirmPassword) {
            _authUiState.value = AuthUiState(errorMessage = "Passwords do not match.")
            return
        }
        viewModelScope.launch {
            _authUiState.value = AuthUiState(isLoading = true)
            when (val res = authRepository.register(username, password, displayName)) {
                is NetworkResult.Success -> _authUiState.value = AuthUiState(isSuccess = true)
                is NetworkResult.Failure -> _authUiState.value = AuthUiState(errorMessage = res.error.userMessage)
            }
        }
    }

    fun resetAuthUiState() {
        _authUiState.value = AuthUiState()
    }
}
