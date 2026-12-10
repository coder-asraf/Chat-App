package com.example.data.repository

import com.example.core.security.E2eeCryptoEngine
import com.example.core.security.SecureTokenStore
import com.example.data.local.ContactDao
import com.example.data.local.ConversationDao
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageDao
import com.example.data.local.MessageDeliveryStatus
import com.example.data.local.MessageEntity
import com.example.data.local.PendingOperationDao
import com.example.data.local.PendingOperationEntity
import com.example.data.local.UserDao
import com.example.data.websocket.IncomingEventHandler
import com.example.data.websocket.WebSocketEventRouter
import com.example.data.websocket.WebSocketManager
import com.example.data.websocket.WsIncomingEvent
import com.example.data.websocket.WsMessageAckPayload
import com.example.data.websocket.WsMessageReadPayload
import com.example.data.websocket.WsMessageSendPayload
import com.example.data.websocket.WsPresenceSubscribePayload
import com.example.data.websocket.WsTypingPayload
import com.example.service.NotificationHelper
import com.squareup.moshi.Moshi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MessagingRepository @Inject constructor(
    private val tokenStore: SecureTokenStore,
    private val cryptoEngine: E2eeCryptoEngine,
    private val webSocketManager: WebSocketManager,
    private val eventRouter: WebSocketEventRouter,
    private val conversationDao: ConversationDao,
    private val messageDao: MessageDao,
    private val contactDao: ContactDao,
    private val userDao: UserDao,
    private val pendingOperationDao: PendingOperationDao,
    private val notificationHelper: NotificationHelper,
    private val moshi: Moshi
) : IncomingEventHandler {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var activeConversationPeerId: String? = null

    init {
        eventRouter.registerHandler(this)
        scope.launch {
            webSocketManager.authenticatedEvents.collect {
                resubscribePresence()
                reconcilePendingOutbox()
            }
        }
    }

    fun observeConversations(serverId: String, accountId: String): Flow<List<ConversationEntity>> =
        conversationDao.observeConversations(serverId, accountId)

    fun observeConversation(serverId: String, accountId: String, peerId: String): Flow<ConversationEntity?> =
        conversationDao.observeConversation(serverId, accountId, peerId)

    fun observeMessages(serverId: String, accountId: String, peerId: String): Flow<List<MessageEntity>> =
        messageDao.observeMessages(serverId, accountId, peerId)

    fun observeTotalMessageCount(serverId: String, accountId: String): Flow<Int> =
        messageDao.observeTotalMessageCount(serverId, accountId)

    suspend fun ensureConversationExists(peerUserId: String, username: String, displayName: String) {
        val creds = tokenStore.getCredentials() ?: return
        val existing = conversationDao.getConversation(creds.serverId, creds.userId, peerUserId)
        if (existing == null) {
            conversationDao.upsertConversation(
                ConversationEntity(
                    serverId = creds.serverId,
                    accountId = creds.userId,
                    conversationId = peerUserId,
                    peerUserId = peerUserId,
                    peerUsername = username,
                    peerDisplayName = displayName
                )
            )
        }
    }

    suspend fun sendTextMessage(recipientId: String, plaintext: String): Result<MessageEntity> {
        val trimmed = plaintext.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("Message cannot be empty"))

        val creds = tokenStore.getCredentials()
            ?: return Result.failure(IllegalStateException("Not authenticated"))

        val contact = contactDao.getContact(creds.serverId, creds.userId, recipientId)
        if (contact?.isBlocked == true) {
            return Result.failure(IllegalStateException("Cannot message a blocked user."))
        }

        val peerUser = userDao.getUser(creds.serverId, creds.userId, recipientId)
        val messageId = UUID.randomUUID().toString()
        val nowMs = System.currentTimeMillis()
        val nowIso = Instant.ofEpochMilli(nowMs).toString()

        val encrypted = cryptoEngine.encryptForPeer(
            serverId = creds.serverId,
            accountId = creds.userId,
            senderId = creds.userId,
            senderDeviceId = creds.deviceId,
            recipientId = recipientId,
            recipientDeviceId = "primary",
            recipientIdentityPublicBundle = peerUser?.publicIdentityKey ?: contact?.publicIdentityKey,
            messageId = messageId,
            plaintext = trimmed
        )

        val entity = MessageEntity(
            serverId = creds.serverId,
            accountId = creds.userId,
            messageId = messageId,
            conversationId = recipientId,
            senderId = creds.userId,
            senderDeviceId = creds.deviceId,
            recipientId = recipientId,
            encryptedPayload = encrypted.ciphertextB64,
            decryptedText = trimmed,
            contentType = "text",
            timestamp = nowMs,
            sentAtIso = nowIso,
            deliveryStatus = MessageDeliveryStatus.PENDING.name,
            isOutgoing = true,
            encryptionVersion = encrypted.encryptionVersion,
            isRead = true
        )

        messageDao.upsertMessage(entity)

        val existingConv = conversationDao.getConversation(creds.serverId, creds.userId, recipientId)
        conversationDao.upsertConversation(
            ConversationEntity(
                serverId = creds.serverId,
                accountId = creds.userId,
                conversationId = recipientId,
                peerUserId = recipientId,
                peerUsername = existingConv?.peerUsername ?: peerUser?.username ?: contact?.username ?: recipientId,
                peerDisplayName = existingConv?.peerDisplayName ?: peerUser?.displayName ?: contact?.displayName ?: recipientId,
                lastMessagePreview = trimmed,
                lastMessageAt = nowMs,
                unreadCount = 0,
                presenceStatus = existingConv?.presenceStatus ?: "offline",
                lastSeenIso = existingConv?.lastSeenIso
            )
        )

        val sendPayload = WsMessageSendPayload(
            messageId = messageId,
            recipientId = recipientId,
            senderDeviceId = creds.deviceId,
            contentType = "text",
            ciphertext = encrypted.ciphertextB64,
            encryptionVersion = encrypted.encryptionVersion
        )

        val transmitted = webSocketManager.sendEvent(
            eventName = "message.send",
            payload = sendPayload,
            payloadClass = WsMessageSendPayload::class.java
        )

        if (transmitted) {
            messageDao.updateStatusInTransaction(
                serverId = creds.serverId,
                accountId = creds.userId,
                messageId = messageId,
                newStatus = MessageDeliveryStatus.SENT.name
            )
        } else {
            val payloadJson = moshi.adapter(WsMessageSendPayload::class.java).toJson(sendPayload)
            pendingOperationDao.upsert(
                PendingOperationEntity(
                    serverId = creds.serverId,
                    accountId = creds.userId,
                    operationId = messageId,
                    operationType = "message.send",
                    targetId = recipientId,
                    payloadJson = payloadJson,
                    nextRetryAt = nowMs + 5_000L
                )
            )
        }

        return Result.success(entity)
    }

    suspend fun retryMessage(messageId: String) {
        val creds = tokenStore.getCredentials() ?: return
        val msg = messageDao.getMessage(creds.serverId, creds.userId, messageId) ?: return
        val payload = WsMessageSendPayload(
            messageId = msg.messageId,
            recipientId = msg.recipientId,
            senderDeviceId = msg.senderDeviceId,
            contentType = msg.contentType,
            ciphertext = msg.encryptedPayload,
            encryptionVersion = msg.encryptionVersion
        )
        messageDao.updateDeliveryStatus(
            creds.serverId,
            creds.userId,
            messageId,
            MessageDeliveryStatus.PENDING.name
        )
        val sent = webSocketManager.sendEvent(
            eventName = "message.send",
            payload = payload,
            payloadClass = WsMessageSendPayload::class.java
        )
        if (sent) {
            messageDao.updateDeliveryStatus(
                creds.serverId,
                creds.userId,
                messageId,
                MessageDeliveryStatus.SENT.name
            )
        }
    }

    fun sendTypingIndicator(recipientId: String, isTyping: Boolean) {
        webSocketManager.sendEvent(
            eventName = if (isTyping) "typing.start" else "typing.stop",
            payload = WsTypingPayload(recipientId = recipientId),
            payloadClass = WsTypingPayload::class.java
        )
    }

    suspend fun markConversationRead(peerUserId: String) {
        val creds = tokenStore.getCredentials() ?: return
        conversationDao.markConversationRead(creds.serverId, creds.userId, peerUserId)
        val messages = messageDao.observeMessages(creds.serverId, creds.userId, peerUserId).first()
        messages.filter { !it.isOutgoing && !it.isRead }.forEach { unread ->
            messageDao.markMessageRead(creds.serverId, creds.userId, unread.messageId)
            webSocketManager.sendEvent(
                eventName = "message.read",
                payload = WsMessageReadPayload(messageId = unread.messageId),
                payloadClass = WsMessageReadPayload::class.java
            )
        }
    }

    suspend fun resubscribePresence() {
        val creds = tokenStore.getCredentials() ?: return
        val contacts = contactDao.observeContacts(creds.serverId, creds.userId).first()
        val ids = contacts.map { it.userId }.distinct()
        if (ids.isNotEmpty()) {
            webSocketManager.sendEvent(
                eventName = "presence.subscribe",
                payload = WsPresenceSubscribePayload(userIds = ids),
                payloadClass = WsPresenceSubscribePayload::class.java
            )
        }
    }

    suspend fun reconcilePendingOutbox() {
        val creds = tokenStore.getCredentials() ?: return
        val pendingMsgs = messageDao.getPendingOutgoing(creds.serverId, creds.userId)
        for (msg in pendingMsgs) {
            val payload = WsMessageSendPayload(
                messageId = msg.messageId,
                recipientId = msg.recipientId,
                senderDeviceId = msg.senderDeviceId,
                contentType = msg.contentType,
                ciphertext = msg.encryptedPayload,
                encryptionVersion = msg.encryptionVersion
            )
            if (webSocketManager.sendEvent("message.send", payload, WsMessageSendPayload::class.java)) {
                messageDao.updateStatusInTransaction(
                    creds.serverId,
                    creds.userId,
                    msg.messageId,
                    MessageDeliveryStatus.SENT.name
                )
                pendingOperationDao.delete(creds.serverId, creds.userId, msg.messageId)
            }
        }
    }

    suspend fun purgeOldMessages(olderThanDays: Int): Int {
        val creds = tokenStore.getCredentials() ?: return 0
        val cutoff = System.currentTimeMillis() - olderThanDays * 86_400_000L
        return messageDao.deleteMessagesOlderThan(creds.serverId, creds.userId, cutoff)
    }

    override suspend fun handle(event: WsIncomingEvent) {
        val creds = tokenStore.getCredentials() ?: return
        when (event) {
            is WsIncomingEvent.MessageReceive -> handleIncomingMessage(creds.serverId, creds.userId, event)
            is WsIncomingEvent.MessageDelivered -> {
                messageDao.updateStatusInTransaction(
                    serverId = creds.serverId,
                    accountId = creds.userId,
                    messageId = event.payload.messageId,
                    newStatus = MessageDeliveryStatus.DELIVERED.name,
                    deviceId = event.payload.recipientDeviceId
                )
            }
            is WsIncomingEvent.MessageRead -> {
                messageDao.markMessageRead(creds.serverId, creds.userId, event.payload.messageId)
            }
            is WsIncomingEvent.MessageError -> {
                val msgId = event.payload.messageId ?: return
                val status = if (event.payload.code.contains("OFFLINE", ignoreCase = true)) {
                    MessageDeliveryStatus.UNCONFIRMED_OFFLINE.name
                } else {
                    MessageDeliveryStatus.FAILED.name
                }
                messageDao.updateStatusInTransaction(creds.serverId, creds.userId, msgId, status)
            }
            is WsIncomingEvent.PresenceUpdate -> {
                conversationDao.updatePresence(
                    serverId = creds.serverId,
                    accountId = creds.userId,
                    peerUserId = event.payload.userId,
                    status = event.payload.status,
                    lastSeenIso = event.payload.lastSeen
                )
            }
            is WsIncomingEvent.TypingUpdate -> {
                val peerId = event.payload.userId ?: return
                conversationDao.updateTyping(
                    serverId = creds.serverId,
                    accountId = creds.userId,
                    peerUserId = peerId,
                    isTyping = event.payload.isTyping ?: true
                )
            }
            else -> Unit
        }
    }

    private suspend fun handleIncomingMessage(
        serverId: String,
        accountId: String,
        event: WsIncomingEvent.MessageReceive
    ) {
        val p = event.payload
        // 1. Verify recipient and sender device information
        if (p.recipientId != accountId || p.senderId.isBlank() || p.senderDeviceId.isBlank()) {
            return
        }
        // Ignore messages from blocked users
        if (contactDao.getContact(serverId, accountId, p.senderId)?.isBlocked == true) {
            return
        }
        // 2. Deduplicate by message ID
        if (messageDao.exists(serverId, accountId, p.messageId) > 0) {
            // Still acknowledge idempotently if already persisted locally
            webSocketManager.sendEvent(
                "message.ack",
                WsMessageAckPayload(messageId = p.messageId, status = "received"),
                WsMessageAckPayload::class.java
            )
            return
        }

        val peerUser = userDao.getUser(serverId, accountId, p.senderId)
        val contact = contactDao.getContact(serverId, accountId, p.senderId)
        val decrypted = cryptoEngine.decryptFromPeer(
            serverId = serverId,
            accountId = accountId,
            senderId = p.senderId,
            senderDeviceId = p.senderDeviceId,
            recipientId = p.recipientId,
            senderIdentityPublicBundle = peerUser?.publicIdentityKey ?: contact?.publicIdentityKey,
            messageId = p.messageId,
            ciphertextB64 = p.ciphertext,
            encryptionVersion = p.encryptionVersion
        ).getOrElse { "[Encrypted message — verify session keys]" }

        val parsedTs = runCatching { Instant.parse(p.sentAt).toEpochMilli() }
            .getOrElse { System.currentTimeMillis() }

        val isViewing = activeConversationPeerId == p.senderId
        val entity = MessageEntity(
            serverId = serverId,
            accountId = accountId,
            messageId = p.messageId,
            conversationId = p.senderId,
            senderId = p.senderId,
            senderDeviceId = p.senderDeviceId,
            recipientId = p.recipientId,
            encryptedPayload = p.ciphertext,
            decryptedText = decrypted,
            contentType = p.contentType,
            timestamp = parsedTs,
            sentAtIso = p.sentAt,
            deliveryStatus = MessageDeliveryStatus.DELIVERED.name,
            isOutgoing = false,
            encryptionVersion = p.encryptionVersion,
            isRead = isViewing
        )

        // 3. Persist locally FIRST
        val insertedId = messageDao.insertIfAbsent(entity)
        if (insertedId == -1L) return

        val existingConv = conversationDao.getConversation(serverId, accountId, p.senderId)
        val senderName = existingConv?.peerDisplayName
            ?: peerUser?.displayName
            ?: contact?.displayName
            ?: p.senderId
        conversationDao.upsertConversation(
            ConversationEntity(
                serverId = serverId,
                accountId = accountId,
                conversationId = p.senderId,
                peerUserId = p.senderId,
                peerUsername = existingConv?.peerUsername ?: peerUser?.username ?: contact?.username ?: p.senderId,
                peerDisplayName = senderName,
                lastMessagePreview = decrypted,
                lastMessageAt = parsedTs,
                unreadCount = if (isViewing) 0 else (existingConv?.unreadCount ?: 0) + 1,
                presenceStatus = existingConv?.presenceStatus ?: "online",
                lastSeenIso = existingConv?.lastSeenIso,
                isPeerTyping = false
            )
        )

        // 4. Send acknowledgement ONLY AFTER local persistence succeeds
        webSocketManager.sendEvent(
            "message.ack",
            WsMessageAckPayload(messageId = p.messageId, status = "received"),
            WsMessageAckPayload::class.java
        )

        if (!isViewing) {
            notificationHelper.showIncomingMessageNotification(
                peerUserId = p.senderId,
                senderName = senderName,
                preview = decrypted
            )
        }
    }
}
