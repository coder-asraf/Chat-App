package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.TransferEntity
import com.example.data.local.TransferStatus
import com.example.ui.components.AdaptiveMainNavigationScaffold
import com.example.ui.components.Formatters
import com.example.ui.components.MainNavTab
import com.example.ui.components.UserAvatarBadge
import com.example.ui.theme.CipherMonoFamily
import com.example.ui.theme.LocalSemanticColors
import com.example.ui.viewmodel.CallAndTransferViewModel
import com.example.webrtc.CallPhase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

// Screen 11: Incoming Call Screen
@Composable
fun IncomingCallScreen(
    viewModel: CallAndTransferViewModel,
    onCallAccepted: (isVideo: Boolean) -> Unit,
    onCallDismissed: () -> Unit
) {
    val context = LocalContext.current
    val callState by viewModel.callState.collectAsStateWithLifecycle()

    LaunchedEffect(callState.phase) {
        if (callState.phase == CallPhase.ENDED ||
            callState.phase == CallPhase.FAILED ||
            callState.phase == CallPhase.IDLE
        ) {
            viewModel.resetCallState()
            onCallDismissed()
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val audioOk = perms[Manifest.permission.RECORD_AUDIO] == true
        val videoOk = callState.callType != "video" || perms[Manifest.permission.CAMERA] == true
        if (audioOk && videoOk) {
            viewModel.acceptIncomingCall {
                onCallAccepted(callState.callType == "video")
            }
        }
    }

    Scaffold(contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.small
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Filled.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Incoming ${callState.callType.uppercase()} Call • WebRTC DTLS-SRTP",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
                Spacer(modifier = Modifier.height(40.dp))
                UserAvatarBadge(displayName = callState.peerDisplayName, size = 104.dp)
                Spacer(modifier = Modifier.height(20.dp))
                Text(
                    text = callState.peerDisplayName,
                    style = MaterialTheme.typography.headlineMedium
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = callState.statusDetail.ifBlank { "Ringing..." },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(
                        onClick = {
                            viewModel.rejectIncomingCall()
                            onCallDismissed()
                        },
                        modifier = Modifier
                            .size(68.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.error)
                            .testTag("reject_call_button")
                    ) {
                        Icon(
                            Icons.Filled.CallEnd,
                            contentDescription = "Decline Call",
                            tint = MaterialTheme.colorScheme.onError,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Decline", style = MaterialTheme.typography.labelMedium)
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(
                        onClick = {
                            val needed = buildList {
                                if (ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.RECORD_AUDIO
                                    ) != PackageManager.PERMISSION_GRANTED
                                ) add(Manifest.permission.RECORD_AUDIO)
                                if (callState.callType == "video" && ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.CAMERA
                                    ) != PackageManager.PERMISSION_GRANTED
                                ) add(Manifest.permission.CAMERA)
                            }
                            if (needed.isEmpty()) {
                                viewModel.acceptIncomingCall {
                                    onCallAccepted(callState.callType == "video")
                                }
                            } else {
                                permLauncher.launch(needed.toTypedArray())
                            }
                        },
                        modifier = Modifier
                            .size(68.dp)
                            .clip(CircleShape)
                            .background(LocalSemanticColors.current.online)
                            .testTag("accept_call_button")
                    ) {
                        Icon(
                            Icons.Filled.Call,
                            contentDescription = "Accept Call",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Accept", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

// Screen 12: Active Audio Call Screen
@Composable
fun ActiveAudioCallScreen(
    viewModel: CallAndTransferViewModel,
    onCallFinished: () -> Unit
) {
    val callState by viewModel.callState.collectAsStateWithLifecycle()

    LaunchedEffect(callState.phase) {
        if (callState.phase == CallPhase.ENDED || callState.phase == CallPhase.FAILED) {
            viewModel.resetCallState()
            onCallFinished()
        }
    }

    Scaffold(contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.small
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Filled.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = callState.statusDetail.ifBlank { "Encrypted Audio" },
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
                Spacer(modifier = Modifier.height(48.dp))
                UserAvatarBadge(displayName = callState.peerDisplayName, size = 108.dp)
                Spacer(modifier = Modifier.height(20.dp))
                Text(callState.peerDisplayName, style = MaterialTheme.typography.headlineMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = if (callState.phase == CallPhase.ACTIVE) {
                        Formatters.formatDuration(callState.durationSeconds)
                    } else {
                        callState.phase.name.lowercase().replace('_', ' ')
                    },
                    style = MaterialTheme.typography.titleLarge.copy(fontFamily = CipherMonoFamily),
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { viewModel.toggleMic() },
                    modifier = Modifier
                        .size(60.dp)
                        .clip(CircleShape)
                        .background(
                            if (callState.isMicMuted) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceContainerHigh
                        )
                        .testTag("audio_call_mute_button")
                ) {
                    Icon(
                        if (callState.isMicMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                        contentDescription = "Toggle Microphone",
                        tint = if (callState.isMicMuted) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurface
                    )
                }

                IconButton(
                    onClick = { viewModel.endActiveCall() },
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.error)
                        .testTag("audio_call_hangup_button")
                ) {
                    Icon(
                        Icons.Filled.CallEnd,
                        contentDescription = "End Call",
                        tint = MaterialTheme.colorScheme.onError,
                        modifier = Modifier.size(32.dp)
                    )
                }

                IconButton(
                    onClick = { viewModel.toggleSpeaker() },
                    modifier = Modifier
                        .size(60.dp)
                        .clip(CircleShape)
                        .background(
                            if (callState.isSpeakerEnabled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceContainerHigh
                        )
                        .testTag("audio_call_speaker_button")
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = "Toggle Speaker",
                        tint = if (callState.isSpeakerEnabled) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

// Screen 13: Active Video Call Screen
@Composable
fun ActiveVideoCallScreen(
    viewModel: CallAndTransferViewModel,
    onCallFinished: () -> Unit
) {
    val callState by viewModel.callState.collectAsStateWithLifecycle()
    val localTrack by viewModel.localVideoTrack.collectAsStateWithLifecycle()
    val remoteTrack by viewModel.remoteVideoTrack.collectAsStateWithLifecycle()
    val qualityStats by viewModel.qualityStats.collectAsStateWithLifecycle()

    LaunchedEffect(callState.phase) {
        if (callState.phase == CallPhase.ENDED || callState.phase == CallPhase.FAILED) {
            viewModel.resetCallState()
            onCallFinished()
        }
    }

    Scaffold(contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            if (remoteTrack != null) {
                WebRtcVideoRenderer(
                    videoTrack = remoteTrack,
                    eglContext = viewModel.getEglContext(),
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        UserAvatarBadge(displayName = callState.peerDisplayName, size = 96.dp)
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(callState.peerDisplayName, style = MaterialTheme.typography.headlineSmall)
                        Text(
                            callState.statusDetail.ifBlank { "Waiting for remote video..." },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Top HUD: encryption, duration & adaptive bitrate quality
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Filled.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "${Formatters.formatDuration(callState.durationSeconds)} • ${qualityStats.tier.name} (${qualityStats.bitrateKbps} kbps)",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = CipherMonoFamily)
                    )
                }
            }

            // Local Picture-in-Picture preview
            if (localTrack != null && callState.isVideoEnabled) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    tonalElevation = 6.dp,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 72.dp, end = 16.dp)
                        .size(width = 112.dp, height = 160.dp)
                ) {
                    WebRtcVideoRenderer(
                        videoTrack = localTrack,
                        eglContext = viewModel.getEglContext(),
                        mirror = true,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            // Bottom Control Bar
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(20.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { viewModel.toggleMic() },
                        modifier = Modifier.testTag("video_call_mute_button")
                    ) {
                        Icon(
                            if (callState.isMicMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                            contentDescription = "Mute"
                        )
                    }
                    IconButton(
                        onClick = { viewModel.toggleVideo() },
                        modifier = Modifier.testTag("video_call_toggle_camera_button")
                    ) {
                        Icon(
                            if (callState.isVideoEnabled) Icons.Filled.Videocam else Icons.Filled.VideocamOff,
                            contentDescription = "Toggle Camera"
                        )
                    }
                    IconButton(
                        onClick = { viewModel.switchCamera() },
                        modifier = Modifier.testTag("video_call_switch_camera_button")
                    ) {
                        Icon(Icons.Filled.Cameraswitch, contentDescription = "Switch Camera")
                    }
                    IconButton(
                        onClick = { viewModel.endActiveCall() },
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.error)
                            .testTag("video_call_hangup_button")
                    ) {
                        Icon(
                            Icons.Filled.CallEnd,
                            contentDescription = "Hang Up",
                            tint = MaterialTheme.colorScheme.onError
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WebRtcVideoRenderer(
    videoTrack: VideoTrack?,
    eglContext: org.webrtc.EglBase.Context?,
    mirror: Boolean = false,
    modifier: Modifier = Modifier
) {
    if (videoTrack == null || eglContext == null) return
    val context = LocalContext.current
    val renderer = remember { SurfaceViewRenderer(context) }

    DisposableEffect(videoTrack, eglContext) {
        runCatching {
            renderer.init(eglContext, null)
            renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
            renderer.setMirror(mirror)
            videoTrack.addSink(renderer)
        }
        onDispose {
            runCatching {
                videoTrack.removeSink(renderer)
                renderer.release()
            }
        }
    }

    AndroidView(factory = { renderer }, modifier = modifier)
}

// Screen 14: Transfer Manager Screen
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransferManagerScreen(
    viewModel: CallAndTransferViewModel,
    onSelectTab: (MainNavTab) -> Unit,
    onReviewIncomingTransfer: (String) -> Unit
) {
    val transfers by viewModel.transfers.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.syncTransfers()
    }

    AdaptiveMainNavigationScaffold(
        selectedTab = MainNavTab.TRANSFERS,
        onSelectTab = onSelectTab
    ) { containerModifier ->
        Scaffold(
            modifier = containerModifier,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                TopAppBar(
                    title = { Text("File Transfers") },
                    actions = {
                        IconButton(onClick = { viewModel.syncTransfers() }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh Transfers")
                        }
                    }
                )
            }
        ) { padding ->
            if (transfers.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Filled.Description,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text("No File Transfers", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Send files directly from any conversation via WebRTC DataChannel.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 12.dp)
                ) {
                    items(transfers, key = { it.transferId }) { transfer ->
                        TransferCard(
                            transfer = transfer,
                            onReviewIncoming = { onReviewIncomingTransfer(transfer.transferId) },
                            onCancel = { viewModel.cancelTransfer(transfer.transferId) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TransferCard(
    transfer: TransferEntity,
    onReviewIncoming: () -> Unit,
    onCancel: () -> Unit
) {
    val progress = if (transfer.fileSize > 0L) {
        (transfer.bytesTransferred.toFloat() / transfer.fileSize.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Description, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(transfer.fileName, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${transfer.direction} • ${Formatters.formatBytes(transfer.fileSize)} • ${transfer.status}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (transfer.status == TransferStatus.IN_PROGRESS.name || transfer.status == TransferStatus.OFFERED.name) {
                    IconButton(onClick = onCancel) {
                        Icon(Icons.Filled.Cancel, contentDescription = "Cancel Transfer")
                    }
                }
            }
            if (transfer.status == TransferStatus.IN_PROGRESS.name) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
            if (transfer.direction == "INCOMING" && transfer.status == TransferStatus.OFFERED.name) {
                Button(onClick = onReviewIncoming, modifier = Modifier.fillMaxWidth()) {
                    Text("Review Incoming File Request")
                }
            }
            transfer.errorMessage?.let { err ->
                Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

// Screen 15: Incoming File Request Screen
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IncomingFileRequestScreen(
    transferId: String,
    viewModel: CallAndTransferViewModel,
    onBack: () -> Unit
) {
    val transfers by viewModel.transfers.collectAsStateWithLifecycle()
    val pending by viewModel.pendingIncomingTransfer.collectAsStateWithLifecycle()
    val transfer = transfers.firstOrNull { it.transferId == transferId } ?: pending

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Incoming File Request") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("incoming_file_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (transfer == null) {
                Text("Transfer request is no longer active.", style = MaterialTheme.typography.bodyLarge)
            } else {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(transfer.fileName, style = MaterialTheme.typography.headlineSmall)
                        Text("From: ${transfer.peerDisplayName}", style = MaterialTheme.typography.bodyMedium)
                        Text("Type: ${transfer.mimeType}", style = MaterialTheme.typography.bodyMedium)
                        Text("Size: ${Formatters.formatBytes(transfer.fileSize)}", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "SHA-256: ${transfer.checksumSha256}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = CipherMonoFamily),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = { viewModel.rejectTransfer(transfer.transferId, onBack) },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.weight(1f).height(52.dp).testTag("reject_file_transfer_button")
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Decline")
                    }
                    Button(
                        onClick = { viewModel.acceptTransfer(transfer.transferId, onBack) },
                        modifier = Modifier.weight(1f).height(52.dp).testTag("accept_file_transfer_button")
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Accept P2P")
                    }
                }
            }
        }
    }
}
