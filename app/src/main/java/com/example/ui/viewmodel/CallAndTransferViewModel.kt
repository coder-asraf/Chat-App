package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.security.AuthSessionCredentials
import com.example.data.local.CallHistoryDao
import com.example.data.local.CallHistoryEntity
import com.example.data.local.TransferEntity
import com.example.data.remote.NetworkResult
import com.example.data.repository.AuthAndDeviceRepository
import com.example.transfer.FileTransferCoordinator
import com.example.webrtc.ActiveCallUiState
import com.example.webrtc.CallCoordinator
import com.example.webrtc.RtcQualityStats
import com.example.webrtc.WebRtcEngine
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
import org.webrtc.EglBase
import org.webrtc.VideoTrack
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CallAndTransferViewModel @Inject constructor(
    private val callCoordinator: CallCoordinator,
    private val webRtcEngine: WebRtcEngine,
    private val transferCoordinator: FileTransferCoordinator,
    private val authRepository: AuthAndDeviceRepository,
    private val callHistoryDao: CallHistoryDao
) : ViewModel() {

    val session: StateFlow<AuthSessionCredentials?> = authRepository.sessionFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val callState: StateFlow<ActiveCallUiState> = callCoordinator.callState
    val localVideoTrack: StateFlow<VideoTrack?> = webRtcEngine.localVideoTrackFlow
    val remoteVideoTrack: StateFlow<VideoTrack?> = webRtcEngine.remoteVideoTrackFlow
    val qualityStats: StateFlow<RtcQualityStats> = webRtcEngine.qualityStats

    val pendingIncomingTransfer: StateFlow<TransferEntity?> = transferCoordinator.pendingIncomingTransfer

    val transfers: StateFlow<List<TransferEntity>> = session.flatMapLatest { creds ->
        if (creds == null) flowOf(emptyList())
        else transferCoordinator.observeTransfers(creds.serverId, creds.userId)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val callHistory: StateFlow<List<CallHistoryEntity>> = session.flatMapLatest { creds ->
        if (creds == null) flowOf(emptyList())
        else callHistoryDao.observeCallHistory(creds.serverId, creds.userId)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    fun getEglContext(): EglBase.Context? = webRtcEngine.getEglContext()

    fun startCall(peerUserId: String, callType: String, onStarted: () -> Unit) {
        viewModelScope.launch {
            val res = callCoordinator.startOutgoingCall(peerUserId, callType)
            if (res.isSuccess) {
                onStarted()
            } else {
                _errorMessage.value = res.exceptionOrNull()?.message
            }
        }
    }

    fun acceptIncomingCall(onAccepted: () -> Unit) {
        viewModelScope.launch {
            callCoordinator.acceptIncomingCall()
            onAccepted()
        }
    }

    fun rejectIncomingCall() {
        viewModelScope.launch {
            callCoordinator.rejectIncomingCall()
        }
    }

    fun endActiveCall() {
        viewModelScope.launch {
            callCoordinator.endActiveCall()
        }
    }

    fun toggleMic() = callCoordinator.toggleMic()
    fun toggleVideo() = callCoordinator.toggleVideo()
    fun toggleSpeaker() = callCoordinator.toggleSpeaker()
    fun switchCamera() = callCoordinator.switchCamera()
    fun resetCallState() = callCoordinator.resetToIdle()

    fun syncTransfers() {
        viewModelScope.launch {
            val res = transferCoordinator.syncTransfersFromServer()
            if (res is NetworkResult.Failure) {
                _errorMessage.value = res.error.userMessage
            }
        }
    }

    fun acceptTransfer(transferId: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            when (val res = transferCoordinator.acceptIncomingTransfer(transferId)) {
                is NetworkResult.Success -> onDone()
                is NetworkResult.Failure -> _errorMessage.value = res.error.userMessage
            }
        }
    }

    fun rejectTransfer(transferId: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            when (val res = transferCoordinator.rejectIncomingTransfer(transferId)) {
                is NetworkResult.Success -> onDone()
                is NetworkResult.Failure -> _errorMessage.value = res.error.userMessage
            }
        }
    }

    fun cancelTransfer(transferId: String) {
        viewModelScope.launch {
            transferCoordinator.cancelTransfer(transferId)
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }
}
