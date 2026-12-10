package com.example.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.config.ServerConfig
import com.example.core.security.AuthSessionCredentials
import com.example.core.security.E2eeCryptoEngine
import com.example.data.local.ContactEntity
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import com.example.data.local.UserDao
import com.example.data.local.UserEntity
import com.example.data.remote.NetworkResult
import com.example.data.remote.UserDto
import com.example.data.repository.AuthAndDeviceRepository
import com.example.data.repository.ContactRepository
import com.example.data.repository.MessagingRepository
import com.example.data.repository.ServerRepository
import com.example.data.websocket.ConnectionState
import com.example.data.websocket.WebSocketManager
import com.example.transfer.FileTransferCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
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
class MessagingAndContactsViewModel @Inject constructor(
    private val authRepository: AuthAndDeviceRepository,
    private val contactRepository: ContactRepository,
    private val messagingRepository: MessagingRepository,
    private val transferCoordinator: FileTransferCoordinator,
    private val serverRepository: ServerRepository,
    private val webSocketManager: WebSocketManager,
    private val cryptoEngine: E2eeCryptoEngine,
    private val userDao: UserDao
) : ViewModel() {

    val session: StateFlow<AuthSessionCredentials?> = authRepository.sessionFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val activeServer: StateFlow<ServerConfig?> = serverRepository.activeServer
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val connectionState: StateFlow<ConnectionState> = webSocketManager.connectionState
    val wsLastError: StateFlow<String?> = webSocketManager.lastError

    val conversations: StateFlow<List<ConversationEntity>> = session.flatMapLatest { creds ->
        if (creds == null) flowOf(emptyList())
        else messagingRepository.observeConversations(creds.serverId, creds.userId)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val contacts: StateFlow<List<ContactEntity>> = session.flatMapLatest { creds ->
        if (creds == null) flowOf(emptyList())
        else contactRepository.observeContacts(creds.serverId, creds.userId)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val contactRequests: StateFlow<List<ContactEntity>> = session.flatMapLatest { creds ->
        if (creds == null) flowOf(emptyList())
        else contactRepository.observeContactRequests(creds.serverId, creds.userId)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val blockedContacts: StateFlow<List<ContactEntity>> = session.flatMapLatest { creds ->
        if (creds == null) flowOf(emptyList())
        else contactRepository.observeBlockedContacts(creds.serverId, creds.userId)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _searchResults = MutableStateFlow<List<UserDto>>(emptyList())
    val searchResults: StateFlow<List<UserDto>> = _searchResults.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _safetyNumber = MutableStateFlow<String?>(null)
    val safetyNumber: StateFlow<String?> = _safetyNumber.asStateFlow()

    private var typingActive = false

    fun refreshContactsAndRequests() {
        viewModelScope.launch {
            contactRepository.syncContacts()
            contactRepository.syncContactRequests()
            messagingRepository.resubscribePresence()
        }
    }

    fun reconnectWebSocket() {
        webSocketManager.connect(forceReconnect = true)
    }

    fun observeConversation(peerUserId: String): Flow<ConversationEntity?> {
        return session.flatMapLatest { creds ->
            if (creds == null) flowOf(null)
            else messagingRepository.observeConversation(creds.serverId, creds.userId, peerUserId)
        }
    }

    fun observeMessages(peerUserId: String): Flow<List<MessageEntity>> {
        return session.flatMapLatest { creds ->
            if (creds == null) flowOf(emptyList())
            else messagingRepository.observeMessages(creds.serverId, creds.userId, peerUserId)
        }
    }

    fun observeProfileUser(peerUserId: String?): Flow<UserEntity?> {
        return session.flatMapLatest { creds ->
            if (creds == null) flowOf(null)
            else userDao.observeUser(creds.serverId, creds.userId, peerUserId ?: creds.userId)
        }
    }

    fun onEnterConversation(peerUserId: String) {
        messagingRepository.activeConversationPeerId = peerUserId
        viewModelScope.launch {
            messagingRepository.markConversationRead(peerUserId)
        }
    }

    fun onLeaveConversation(peerUserId: String) {
        if (messagingRepository.activeConversationPeerId == peerUserId) {
            messagingRepository.activeConversationPeerId = null
        }
        if (typingActive) {
            typingActive = false
            messagingRepository.sendTypingIndicator(peerUserId, false)
        }
    }

    fun openOrStartConversation(peerUserId: String, username: String, displayName: String, onReady: () -> Unit) {
        viewModelScope.launch {
            messagingRepository.ensureConversationExists(peerUserId, username, displayName)
            onReady()
        }
    }

    fun sendMessage(peerUserId: String, text: String) {
        viewModelScope.launch {
            typingActive = false
            messagingRepository.sendTypingIndicator(peerUserId, false)
            val result = messagingRepository.sendTextMessage(peerUserId, text)
            if (result.isFailure) {
                _statusBanner.value = result.exceptionOrNull()?.message
            }
        }
    }

    fun retryMessage(messageId: String) {
        viewModelScope.launch {
            messagingRepository.retryMessage(messageId)
        }
    }

    fun onComposerTextChanged(peerUserId: String, text: String) {
        val shouldBeTyping = text.isNotBlank()
        if (shouldBeTyping != typingActive) {
            typingActive = shouldBeTyping
            messagingRepository.sendTypingIndicator(peerUserId, shouldBeTyping)
        }
    }

    fun sendFileAttachment(peerUserId: String, uri: Uri) {
        viewModelScope.launch {
            when (val res = transferCoordinator.initiateFileOffer(peerUserId, uri)) {
                is NetworkResult.Success -> {
                    _statusBanner.value = "File transfer offered: ${res.data.fileName}"
                }
                is NetworkResult.Failure -> {
                    _statusBanner.value = res.error.userMessage
                }
            }
        }
    }

    fun searchUsers(query: String) {
        if (query.trim().length < 2) {
            _searchResults.value = emptyList()
            return
        }
        viewModelScope.launch {
            when (val res = authRepository.searchUsers(query)) {
                is NetworkResult.Success -> _searchResults.value = res.data
                is NetworkResult.Failure -> _statusBanner.value = res.error.userMessage
            }
        }
    }

    fun sendContactRequest(usernameOrId: String, isUserId: Boolean = false) {
        viewModelScope.launch {
            when (val res = contactRepository.sendContactRequest(usernameOrId, isUserId)) {
                is NetworkResult.Success -> _statusBanner.value = "Contact request sent."
                is NetworkResult.Failure -> _statusBanner.value = res.error.userMessage
            }
        }
    }

    fun acceptRequest(requestId: String) {
        viewModelScope.launch {
            when (val res = contactRepository.acceptRequest(requestId)) {
                is NetworkResult.Success -> _statusBanner.value = "Contact request accepted."
                is NetworkResult.Failure -> _statusBanner.value = res.error.userMessage
            }
        }
    }

    fun rejectRequest(requestId: String, peerUserId: String) {
        viewModelScope.launch {
            when (val res = contactRepository.rejectRequest(requestId, peerUserId)) {
                is NetworkResult.Success -> _statusBanner.value = "Contact request declined."
                is NetworkResult.Failure -> _statusBanner.value = res.error.userMessage
            }
        }
    }

    fun removeContact(userId: String) {
        viewModelScope.launch {
            when (val res = contactRepository.removeContact(userId)) {
                is NetworkResult.Success -> _statusBanner.value = "Contact removed."
                is NetworkResult.Failure -> _statusBanner.value = res.error.userMessage
            }
        }
    }

    fun blockUser(userId: String) {
        viewModelScope.launch {
            when (val res = contactRepository.blockUser(userId)) {
                is NetworkResult.Success -> _statusBanner.value = "User blocked."
                is NetworkResult.Failure -> _statusBanner.value = res.error.userMessage
            }
        }
    }

    fun unblockUser(userId: String) {
        viewModelScope.launch {
            when (val res = contactRepository.unblockUser(userId)) {
                is NetworkResult.Success -> _statusBanner.value = "User unblocked."
                is NetworkResult.Failure -> _statusBanner.value = res.error.userMessage
            }
        }
    }

    fun loadProfileAndSafetyNumber(peerUserId: String?) {
        viewModelScope.launch {
            val creds = authRepository.currentCredentials() ?: return@launch
            if (peerUserId == null) {
                authRepository.fetchMe()
                val localKeys = cryptoEngine.getOrCreateLocalIdentity(creds.serverId, creds.userId)
                _safetyNumber.value = localKeys.combinedPublicBundleB64()
            } else {
                authRepository.getUser(peerUserId)
                val localKeys = cryptoEngine.getOrCreateLocalIdentity(creds.serverId, creds.userId)
                val peer = userDao.getUser(creds.serverId, creds.userId, peerUserId)
                val peerKey = peer?.publicIdentityKey
                _safetyNumber.value = if (!peerKey.isNullOrBlank()) {
                    cryptoEngine.computeSafetyNumber(localKeys.combinedPublicBundleB64(), peerKey)
                } else {
                    "Pending peer identity key exchange"
                }
            }
        }
    }

    fun togglePeerVerified(peerUserId: String, verified: Boolean) {
        viewModelScope.launch {
            val creds = authRepository.currentCredentials() ?: return@launch
            userDao.setVerified(creds.serverId, creds.userId, peerUserId, verified)
        }
    }

    fun updateDisplayName(newName: String) {
        if (newName.isBlank()) return
        viewModelScope.launch {
            when (val res = authRepository.updateProfile(newName)) {
                is NetworkResult.Success -> _statusBanner.value = "Profile updated."
                is NetworkResult.Failure -> _statusBanner.value = res.error.userMessage
            }
        }
    }

    fun rotateKeys() {
        viewModelScope.launch {
            when (val res = authRepository.rotateLocalIdentityKeys()) {
                is NetworkResult.Success -> {
                    _safetyNumber.value = res.data
                    _statusBanner.value = "E2EE identity & signed prekeys rotated."
                }
                is NetworkResult.Failure -> _statusBanner.value = res.error.userMessage
            }
        }
    }

    fun clearBanner() {
        _statusBanner.value = null
    }
}
