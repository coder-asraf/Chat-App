package com.example.transfer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.core.config.ServerConfigDataStore
import com.example.core.security.SecureTokenStore
import com.example.data.local.TransferDao
import com.example.data.local.TransferDirection
import com.example.data.local.TransferEntity
import com.example.data.local.TransferStatus
import com.example.data.local.UserDao
import com.example.data.remote.CipherLinkApiService
import com.example.data.remote.CompleteTransferRequest
import com.example.data.remote.CreateTransferRequest
import com.example.data.remote.NetworkResult
import com.example.data.remote.SafeApiCaller
import com.example.data.websocket.IncomingEventHandler
import com.example.data.websocket.WebSocketEventRouter
import com.example.data.websocket.WebSocketManager
import com.example.data.websocket.WsFileActionPayload
import com.example.data.websocket.WsFileOfferPayload
import com.example.data.websocket.WsFileProgressPayload
import com.example.data.websocket.WsIncomingEvent
import com.example.service.NotificationHelper
import com.example.service.TransferForegroundService
import com.example.webrtc.RtcSessionCallbacks
import com.example.webrtc.WebRtcEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import org.webrtc.VideoTrack
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FileTransferCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val apiService: CipherLinkApiService,
    private val safeApiCaller: SafeApiCaller,
    private val tokenStore: SecureTokenStore,
    private val serverConfigDataStore: ServerConfigDataStore,
    private val transferDao: TransferDao,
    private val userDao: UserDao,
    private val webSocketManager: WebSocketManager,
    private val eventRouter: WebSocketEventRouter,
    private val webRtcEngine: WebRtcEngine,
    private val notificationHelper: NotificationHelper
) : IncomingEventHandler {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _pendingIncomingTransfer = MutableStateFlow<TransferEntity?>(null)
    val pendingIncomingTransfer: StateFlow<TransferEntity?> = _pendingIncomingTransfer.asStateFlow()

    // Bounded streaming state for active incoming DataChannel reception
    private var activeReceiveTransferId: String? = null
    private var activeReceiveFile: File? = null
    private var activeReceiveOutStream: FileOutputStream? = null
    private var activeReceiveDigest: MessageDigest? = null
    private var activeReceiveBytes: Long = 0L

    private val activeOutgoingUris = mutableMapOf<String, Uri>()

    init {
        eventRouter.registerHandler(this)
    }

    fun observeTransfers(serverId: String, accountId: String): Flow<List<TransferEntity>> =
        transferDao.observeTransfers(serverId, accountId)

    suspend fun syncTransfersFromServer(): NetworkResult<Unit> {
        val creds = tokenStore.getCredentials()
            ?: return NetworkResult.Failure(com.example.data.remote.AppError.Unauthorized("AUTH", "Sign in required"))
        return when (val res = safeApiCaller.call { apiService.getTransfers() }) {
            is NetworkResult.Success -> {
                val entities = res.data.transfers.map { dto ->
                    val isOutgoing = dto.senderId == creds.userId
                    val peerId = if (isOutgoing) (dto.recipientId ?: "") else (dto.senderId ?: "")
                    TransferEntity(
                        serverId = creds.serverId,
                        accountId = creds.userId,
                        transferId = dto.id,
                        peerUserId = peerId,
                        peerDisplayName = userDao.getUser(creds.serverId, creds.userId, peerId)?.displayName ?: peerId,
                        fileName = dto.fileName,
                        mimeType = dto.mimeType,
                        fileSize = dto.fileSize,
                        checksumSha256 = dto.checksum,
                        direction = if (isOutgoing) TransferDirection.OUTGOING.name else TransferDirection.INCOMING.name,
                        status = dto.status.uppercase(),
                        expiresAtIso = dto.expiresAt
                    )
                }
                transferDao.upsertTransfers(entities)
                NetworkResult.Success(Unit)
            }
            is NetworkResult.Failure -> res
        }
    }

    suspend fun initiateFileOffer(recipientId: String, fileUri: Uri): NetworkResult<TransferEntity> {
        val creds = tokenStore.getCredentials()
            ?: return NetworkResult.Failure(com.example.data.remote.AppError.Unauthorized("AUTH", "Sign in required"))
        val server = serverConfigDataStore.getActiveServerSnapshot()
        if (server != null && !server.features.fileTransfer) {
            return NetworkResult.Failure(
                com.example.data.remote.AppError.Forbidden("DISABLED", "File transfer is disabled on this server.")
            )
        }

        val (fileName, mimeType, fileSize) = inspectUriMetadata(fileUri)
        val checksum = computeSha256Streaming(fileUri)
            ?: return NetworkResult.Failure(com.example.data.remote.AppError.BadRequest("FILE_READ", "Unable to read selected file."))

        val res = safeApiCaller.call {
            apiService.createTransfer(
                CreateTransferRequest(
                    recipientId = recipientId,
                    fileName = fileName,
                    mimeType = mimeType,
                    fileSize = fileSize,
                    checksum = checksum
                )
            )
        }

        return when (res) {
            is NetworkResult.Success -> {
                val dto = res.data
                val peerName = userDao.getUser(creds.serverId, creds.userId, recipientId)?.displayName ?: recipientId
                val entity = TransferEntity(
                    serverId = creds.serverId,
                    accountId = creds.userId,
                    transferId = dto.id,
                    peerUserId = recipientId,
                    peerDisplayName = peerName,
                    fileName = dto.fileName,
                    mimeType = dto.mimeType,
                    fileSize = dto.fileSize,
                    checksumSha256 = dto.checksum,
                    localUri = fileUri.toString(),
                    direction = TransferDirection.OUTGOING.name,
                    status = TransferStatus.OFFERED.name,
                    expiresAtIso = dto.expiresAt
                )
                activeOutgoingUris[dto.id] = fileUri
                transferDao.upsertTransfer(entity)

                webSocketManager.sendEvent(
                    "file.offer",
                    WsFileOfferPayload(
                        transferId = dto.id,
                        recipientId = recipientId,
                        fileName = dto.fileName,
                        mimeType = dto.mimeType,
                        fileSize = dto.fileSize,
                        checksum = dto.checksum
                    ),
                    WsFileOfferPayload::class.java
                )
                NetworkResult.Success(entity)
            }
            is NetworkResult.Failure -> res
        }
    }

    /**
     * Exact 8-step incoming transfer acceptance workflow from Part 10.
     */
    suspend fun acceptIncomingTransfer(transferId: String): NetworkResult<Unit> {
        val creds = tokenStore.getCredentials()
            ?: return NetworkResult.Failure(com.example.data.remote.AppError.Unauthorized("AUTH", "Sign in required"))
        val server = serverConfigDataStore.getActiveServerSnapshot()
            ?: return NetworkResult.Failure(com.example.data.remote.AppError.BadRequest("NO_SERVER", "No server active"))
        val entity = transferDao.getTransfer(creds.serverId, creds.userId, transferId)
            ?: return NetworkResult.Failure(com.example.data.remote.AppError.NotFound("NOT_FOUND", "Transfer not found"))

        // Step 1: Update transfer session through REST API
        val restAccept = safeApiCaller.call { apiService.acceptTransfer(transferId) }
        if (restAccept is NetworkResult.Failure) return restAccept

        transferDao.updateProgress(creds.serverId, creds.userId, transferId, TransferStatus.ACCEPTED.name, 0L)
        _pendingIncomingTransfer.value = null

        // Prepare streaming local target file
        val dir = File(context.filesDir, "received_transfers/${creds.serverId}/${creds.accountSafeId()}").apply {
            mkdirs()
        }
        val safeName = entity.fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val destFile = File(dir, "${transferId}_$safeName")
        activeReceiveTransferId = transferId
        activeReceiveFile = destFile
        activeReceiveOutStream = FileOutputStream(destFile)
        activeReceiveDigest = MessageDigest.getInstance("SHA-256")
        activeReceiveBytes = 0L

        TransferForegroundService.update(context, entity.fileName, 0)

        // Step 2: Send WebSocket acceptance event
        webSocketManager.sendEvent(
            "file.accept",
            WsFileActionPayload(transferId = transferId),
            WsFileActionPayload::class.java
        )

        // Step 3 & 4: Negotiate WebRTC & establish DataChannel
        webRtcEngine.startPeerSession(
            iceServers = server.iceServers,
            enableAudio = false,
            enableVideo = false,
            createDataChannel = false,
            callbacks = createTransferRtcCallbacks(transferId)
        )
        return NetworkResult.Success(Unit)
    }

    suspend fun rejectIncomingTransfer(transferId: String, reason: String = "user_rejected"): NetworkResult<Unit> {
        val creds = tokenStore.getCredentials()
            ?: return NetworkResult.Failure(com.example.data.remote.AppError.Unauthorized("AUTH", "Sign in required"))
        val res = safeApiCaller.call { apiService.rejectTransfer(transferId) }
        transferDao.updateProgress(creds.serverId, creds.userId, transferId, TransferStatus.REJECTED.name, 0L)
        _pendingIncomingTransfer.value = null
        webSocketManager.sendEvent(
            "file.reject",
            WsFileActionPayload(transferId = transferId, reason = reason),
            WsFileActionPayload::class.java
        )
        return when (res) {
            is NetworkResult.Success -> NetworkResult.Success(Unit)
            is NetworkResult.Failure -> res
        }
    }

    suspend fun cancelTransfer(transferId: String) {
        val creds = tokenStore.getCredentials() ?: return
        cleanupReceiveStream()
        activeOutgoingUris.remove(transferId)
        TransferForegroundService.stop(context)
        transferDao.updateProgress(
            creds.serverId,
            creds.userId,
            transferId,
            TransferStatus.CANCELLED.name,
            0L,
            errorMessage = "Cancelled by user"
        )
        webSocketManager.sendEvent(
            "file.reject",
            WsFileActionPayload(transferId = transferId, reason = "cancelled"),
            WsFileActionPayload::class.java
        )
    }

    override suspend fun handle(event: WsIncomingEvent) {
        val creds = tokenStore.getCredentials() ?: return
        when (event) {
            is WsIncomingEvent.FileIncoming -> {
                val p = event.payload
                val senderName = userDao.getUser(creds.serverId, creds.userId, p.senderId)?.displayName ?: p.senderId
                val entity = TransferEntity(
                    serverId = creds.serverId,
                    accountId = creds.userId,
                    transferId = p.transferId,
                    peerUserId = p.senderId,
                    peerDisplayName = senderName,
                    fileName = p.fileName,
                    mimeType = p.mimeType,
                    fileSize = p.fileSize,
                    checksumSha256 = p.checksum,
                    direction = TransferDirection.INCOMING.name,
                    status = TransferStatus.OFFERED.name
                )
                transferDao.upsertTransfer(entity)
                _pendingIncomingTransfer.value = entity
                notificationHelper.showIncomingTransferNotification(p.transferId, p.fileName, senderName)
            }

            is WsIncomingEvent.FileAccept -> {
                val transferId = event.payload.transferId
                transferDao.updateProgress(creds.serverId, creds.userId, transferId, TransferStatus.IN_PROGRESS.name, 0L)
                streamOutgoingFileOverDataChannel(transferId)
            }

            is WsIncomingEvent.FileReject -> {
                transferDao.updateProgress(
                    creds.serverId,
                    creds.userId,
                    event.payload.transferId,
                    TransferStatus.REJECTED.name,
                    0L,
                    errorMessage = event.payload.reason
                )
                TransferForegroundService.stop(context)
            }

            is WsIncomingEvent.FileProgress -> {
                val p = event.payload
                transferDao.updateProgress(
                    creds.serverId,
                    creds.userId,
                    p.transferId,
                    TransferStatus.IN_PROGRESS.name,
                    p.bytesTransferred
                )
            }

            is WsIncomingEvent.FileComplete -> {
                val t = transferDao.getTransfer(creds.serverId, creds.userId, event.payload.transferId)
                transferDao.updateProgress(
                    creds.serverId,
                    creds.userId,
                    event.payload.transferId,
                    TransferStatus.COMPLETED.name,
                    t?.fileSize ?: 0L
                )
                TransferForegroundService.stop(context)
            }

            is WsIncomingEvent.FileStatus -> {
                transferDao.updateProgress(
                    creds.serverId,
                    creds.userId,
                    event.payload.transferId,
                    event.payload.status.uppercase(),
                    transferDao.getTransfer(creds.serverId, creds.userId, event.payload.transferId)?.bytesTransferred ?: 0L,
                    errorMessage = event.payload.message
                )
            }

            is WsIncomingEvent.FileError -> {
                val tid = event.payload.transferId ?: return
                cleanupReceiveStream()
                TransferForegroundService.stop(context)
                transferDao.updateProgress(
                    creds.serverId,
                    creds.userId,
                    tid,
                    TransferStatus.FAILED.name,
                    0L,
                    errorMessage = event.payload.message
                )
            }

            else -> Unit
        }
    }

    private fun streamOutgoingFileOverDataChannel(transferId: String) {
        scope.launch {
            val creds = tokenStore.getCredentials() ?: return@launch
            val server = serverConfigDataStore.getActiveServerSnapshot() ?: return@launch
            val entity = transferDao.getTransfer(creds.serverId, creds.userId, transferId) ?: return@launch
            val uri = activeOutgoingUris[transferId] ?: entity.localUri?.let { Uri.parse(it) } ?: return@launch

            TransferForegroundService.update(context, entity.fileName, 0)
            webRtcEngine.startPeerSession(
                iceServers = server.iceServers,
                enableAudio = false,
                enableVideo = false,
                createDataChannel = true,
                callbacks = createTransferRtcCallbacks(transferId)
            )

            // Wait briefly for DataChannel open; stream bounded 32KB chunks with backpressure check
            var attempts = 0
            while (attempts < 20) {
                if (webRtcEngine.sendDataChannelBytes("HEADER:$transferId:${entity.fileSize}".toByteArray(), binary = false)) {
                    break
                }
                delay(250L)
                attempts++
            }

            val buffer = ByteArray(32 * 1024)
            var totalSent = 0L
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        // Bounded buffer backpressure guard
                        while (webRtcEngine.bufferedDataChannelAmount() > 1024 * 1024) {
                            delay(50L)
                        }
                        val chunk = if (read == buffer.size) buffer else buffer.copyOf(read)
                        webRtcEngine.sendDataChannelBytes(chunk, binary = true)
                        totalSent += read
                        transferDao.updateProgress(
                            creds.serverId,
                            creds.userId,
                            transferId,
                            TransferStatus.IN_PROGRESS.name,
                            totalSent
                        )
                        val pct = if (entity.fileSize > 0) ((totalSent * 100) / entity.fileSize).toInt() else 100
                        TransferForegroundService.update(context, entity.fileName, pct)
                        webSocketManager.sendEvent(
                            "file.progress",
                            WsFileProgressPayload(transferId, totalSent, entity.fileSize),
                            WsFileProgressPayload::class.java
                        )
                    }
                }
            }.onSuccess {
                safeApiCaller.call {
                    apiService.completeTransfer(
                        transferId,
                        CompleteTransferRequest(entity.checksumSha256, totalSent)
                    )
                }
                webSocketManager.sendEvent(
                    "file.complete",
                    WsFileActionPayload(transferId = transferId),
                    WsFileActionPayload::class.java
                )
                transferDao.updateProgress(
                    creds.serverId,
                    creds.userId,
                    transferId,
                    TransferStatus.COMPLETED.name,
                    totalSent
                )
                TransferForegroundService.stop(context)
            }.onFailure {
                transferDao.updateProgress(
                    creds.serverId,
                    creds.userId,
                    transferId,
                    TransferStatus.FAILED.name,
                    totalSent,
                    errorMessage = "Transfer stream interrupted"
                )
                TransferForegroundService.stop(context)
            }
        }
    }

    private fun createTransferRtcCallbacks(transferId: String) = object : RtcSessionCallbacks {
        override fun onLocalIceCandidate(candidate: IceCandidate) {}
        override fun onRemoteVideoTrack(track: VideoTrack) {}
        override fun onIceConnectionStateChanged(state: PeerConnection.IceConnectionState) {}
        override fun onDataChannelOpened(channel: DataChannel) {}

        override fun onDataChannelMessage(bytes: ByteArray, isBinary: Boolean) {
            if (!isBinary) return
            val tid = activeReceiveTransferId ?: return
            if (tid != transferId) return
            scope.launch {
                val creds = tokenStore.getCredentials() ?: return@launch
                val entity = transferDao.getTransfer(creds.serverId, creds.userId, tid) ?: return@launch
                activeReceiveOutStream?.write(bytes)
                activeReceiveDigest?.update(bytes)
                activeReceiveBytes += bytes.size

                transferDao.updateProgress(
                    creds.serverId,
                    creds.userId,
                    tid,
                    TransferStatus.IN_PROGRESS.name,
                    activeReceiveBytes
                )

                if (activeReceiveBytes >= entity.fileSize && entity.fileSize > 0L) {
                    finalizeIncomingFile(creds.serverId, creds.userId, entity)
                }
            }
        }
    }

    private suspend fun finalizeIncomingFile(serverId: String, accountId: String, entity: TransferEntity) {
        val computedHex = activeReceiveDigest?.digest()?.joinToString("") { "%02x".format(it) } ?: ""
        val savedUri = activeReceiveFile?.let { Uri.fromFile(it).toString() }
        cleanupReceiveStream()
        TransferForegroundService.stop(context)

        if (entity.checksumSha256.isNotBlank() && !computedHex.equals(entity.checksumSha256, ignoreCase = true)) {
            transferDao.updateProgress(
                serverId,
                accountId,
                entity.transferId,
                TransferStatus.FAILED.name,
                activeReceiveBytes,
                errorMessage = "SHA-256 checksum mismatch"
            )
            return
        }

        safeApiCaller.call {
            apiService.completeTransfer(
                entity.transferId,
                CompleteTransferRequest(computedHex, activeReceiveBytes)
            )
        }
        webSocketManager.sendEvent(
            "file.complete",
            WsFileActionPayload(transferId = entity.transferId),
            WsFileActionPayload::class.java
        )
        transferDao.updateProgress(
            serverId,
            accountId,
            entity.transferId,
            TransferStatus.COMPLETED.name,
            entity.fileSize,
            localUri = savedUri
        )
    }

    private fun cleanupReceiveStream() {
        runCatching { activeReceiveOutStream?.flush() }
        runCatching { activeReceiveOutStream?.close() }
        activeReceiveOutStream = null
        activeReceiveDigest = null
        activeReceiveTransferId = null
    }

    private fun inspectUriMetadata(uri: Uri): Triple<String, String, Long> {
        var name = "attachment_${System.currentTimeMillis()}"
        var size = 0L
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
            }
        }
        return Triple(name, mime, size)
    }

    private fun computeSha256Streaming(uri: Uri): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        context.contentResolver.openInputStream(uri)?.use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        } ?: return null
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    suspend fun clearDownloadedCache(): Long {
        val creds = tokenStore.getCredentials() ?: return 0L
        val dir = File(context.filesDir, "received_transfers/${creds.serverId}/${creds.accountSafeId()}")
        if (!dir.exists()) return 0L
        var freed = 0L
        dir.walkTopDown().filter { it.isFile }.forEach { file ->
            freed += file.length()
            file.delete()
        }
        return freed
    }

    fun calculateLocalStorageBytes(serverId: String, accountId: String): Long {
        val dir = File(context.filesDir, "received_transfers/$serverId/${accountId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}")
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun com.example.core.security.AuthSessionCredentials.accountSafeId(): String =
        userId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
}
