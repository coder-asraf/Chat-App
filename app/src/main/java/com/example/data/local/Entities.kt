package com.example.data.local

import androidx.room.Entity
import androidx.room.Index

enum class MessageDeliveryStatus {
    PENDING,
    SENT,
    DELIVERED,
    READ,
    FAILED,
    UNCONFIRMED_OFFLINE
}

enum class ContactRelationshipState {
    CONTACT,
    PENDING_INCOMING,
    PENDING_OUTGOING,
    BLOCKED
}

enum class TransferDirection {
    OUTGOING,
    INCOMING
}

enum class TransferStatus {
    OFFERED,
    ACCEPTED,
    IN_PROGRESS,
    COMPLETED,
    REJECTED,
    CANCELLED,
    FAILED,
    EXPIRED
}

enum class CallDirection {
    OUTGOING,
    INCOMING
}

enum class CallHistoryStatus {
    COMPLETED,
    MISSED,
    REJECTED,
    FAILED
}

@Entity(
    tableName = "users",
    primaryKeys = ["serverId", "accountId", "userId"]
)
data class UserEntity(
    val serverId: String,
    val accountId: String,
    val userId: String,
    val username: String,
    val displayName: String,
    val status: String,
    val publicIdentityKey: String? = null,
    val isVerified: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "conversations",
    primaryKeys = ["serverId", "accountId", "conversationId"],
    indices = [Index(value = ["serverId", "accountId", "lastMessageAt"])]
)
data class ConversationEntity(
    val serverId: String,
    val accountId: String,
    val conversationId: String,
    val peerUserId: String,
    val peerUsername: String,
    val peerDisplayName: String,
    val lastMessagePreview: String = "",
    val lastMessageAt: Long = 0L,
    val unreadCount: Int = 0,
    val isPinned: Boolean = false,
    val isMuted: Boolean = false,
    val presenceStatus: String = "offline",
    val lastSeenIso: String? = null,
    val isPeerTyping: Boolean = false
)

@Entity(
    tableName = "messages",
    primaryKeys = ["serverId", "accountId", "messageId"],
    indices = [
        Index(value = ["serverId", "accountId", "conversationId", "timestamp"]),
        Index(value = ["serverId", "accountId", "deliveryStatus"])
    ]
)
data class MessageEntity(
    val serverId: String,
    val accountId: String,
    val messageId: String,
    val conversationId: String,
    val senderId: String,
    val senderDeviceId: String,
    val recipientId: String,
    val encryptedPayload: String,
    val decryptedText: String? = null,
    val contentType: String = "text",
    val timestamp: Long,
    val sentAtIso: String,
    val deliveryStatus: String = MessageDeliveryStatus.PENDING.name,
    val isOutgoing: Boolean,
    val encryptionVersion: Int = 1,
    val isRead: Boolean = false,
    val deliveredDeviceIds: String = ""
)

@Entity(
    tableName = "contacts",
    primaryKeys = ["serverId", "accountId", "userId"],
    indices = [Index(value = ["serverId", "accountId", "relationshipState"])]
)
data class ContactEntity(
    val serverId: String,
    val accountId: String,
    val userId: String,
    val username: String,
    val displayName: String,
    val status: String = "active",
    val relationshipState: String = ContactRelationshipState.CONTACT.name,
    val requestId: String? = null,
    val publicIdentityKey: String? = null,
    val isBlocked: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "devices",
    primaryKeys = ["serverId", "accountId", "deviceId"]
)
data class DeviceEntity(
    val serverId: String,
    val accountId: String,
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val appVersion: String,
    val publicIdentityKey: String? = null,
    val lastActiveAt: String? = null,
    val isCurrentDevice: Boolean = false,
    val isRevoked: Boolean = false
)

@Entity(
    tableName = "transfers",
    primaryKeys = ["serverId", "accountId", "transferId"],
    indices = [Index(value = ["serverId", "accountId", "createdAt"])]
)
data class TransferEntity(
    val serverId: String,
    val accountId: String,
    val transferId: String,
    val peerUserId: String,
    val peerDisplayName: String,
    val fileName: String,
    val mimeType: String,
    val fileSize: Long,
    val checksumSha256: String,
    val localUri: String? = null,
    val bytesTransferred: Long = 0L,
    val direction: String,
    val status: String,
    val expiresAtIso: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val errorMessage: String? = null
)

@Entity(
    tableName = "call_history",
    primaryKeys = ["serverId", "accountId", "callId"],
    indices = [Index(value = ["serverId", "accountId", "startedAt"])]
)
data class CallHistoryEntity(
    val serverId: String,
    val accountId: String,
    val callId: String,
    val peerUserId: String,
    val peerDisplayName: String,
    val callType: String,
    val direction: String,
    val status: String,
    val startedAt: Long,
    val endedAt: Long? = null,
    val durationSeconds: Long = 0L
)

@Entity(
    tableName = "pending_operations",
    primaryKeys = ["serverId", "accountId", "operationId"],
    indices = [Index(value = ["serverId", "accountId", "nextRetryAt"])]
)
data class PendingOperationEntity(
    val serverId: String,
    val accountId: String,
    val operationId: String,
    val operationType: String,
    val targetId: String,
    val payloadJson: String,
    val attemptCount: Int = 0,
    val nextRetryAt: Long = System.currentTimeMillis(),
    val createdAt: Long = System.currentTimeMillis(),
    val lastError: String? = null
)
