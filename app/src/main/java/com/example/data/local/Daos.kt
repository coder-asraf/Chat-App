package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface UserDao {
    @Query("SELECT * FROM users WHERE serverId = :serverId AND accountId = :accountId AND userId = :userId LIMIT 1")
    fun observeUser(serverId: String, accountId: String, userId: String): Flow<UserEntity?>

    @Query("SELECT * FROM users WHERE serverId = :serverId AND accountId = :accountId AND userId = :userId LIMIT 1")
    suspend fun getUser(serverId: String, accountId: String, userId: String): UserEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUser(user: UserEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUsers(users: List<UserEntity>)

    @Query("UPDATE users SET isVerified = :verified WHERE serverId = :serverId AND accountId = :accountId AND userId = :userId")
    suspend fun setVerified(serverId: String, accountId: String, userId: String, verified: Boolean)

    @Query("DELETE FROM users WHERE serverId = :serverId AND accountId = :accountId")
    suspend fun clearAccount(serverId: String, accountId: String)
}

@Dao
interface ConversationDao {
    @Query(
        """
        SELECT * FROM conversations
        WHERE serverId = :serverId AND accountId = :accountId
        ORDER BY isPinned DESC, lastMessageAt DESC
        """
    )
    fun observeConversations(serverId: String, accountId: String): Flow<List<ConversationEntity>>

    @Query(
        """
        SELECT * FROM conversations
        WHERE serverId = :serverId AND accountId = :accountId AND conversationId = :conversationId
        LIMIT 1
        """
    )
    fun observeConversation(
        serverId: String,
        accountId: String,
        conversationId: String
    ): Flow<ConversationEntity?>

    @Query(
        """
        SELECT * FROM conversations
        WHERE serverId = :serverId AND accountId = :accountId AND conversationId = :conversationId
        LIMIT 1
        """
    )
    suspend fun getConversation(
        serverId: String,
        accountId: String,
        conversationId: String
    ): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(conversation: ConversationEntity)

    @Query(
        """
        UPDATE conversations
        SET presenceStatus = :status, lastSeenIso = :lastSeenIso
        WHERE serverId = :serverId AND accountId = :accountId AND peerUserId = :peerUserId
        """
    )
    suspend fun updatePresence(
        serverId: String,
        accountId: String,
        peerUserId: String,
        status: String,
        lastSeenIso: String?
    )

    @Query(
        """
        UPDATE conversations
        SET isPeerTyping = :isTyping
        WHERE serverId = :serverId AND accountId = :accountId AND peerUserId = :peerUserId
        """
    )
    suspend fun updateTyping(serverId: String, accountId: String, peerUserId: String, isTyping: Boolean)

    @Query(
        """
        UPDATE conversations
        SET unreadCount = 0
        WHERE serverId = :serverId AND accountId = :accountId AND conversationId = :conversationId
        """
    )
    suspend fun markConversationRead(serverId: String, accountId: String, conversationId: String)

    @Query("DELETE FROM conversations WHERE serverId = :serverId AND accountId = :accountId")
    suspend fun clearAccount(serverId: String, accountId: String)
}

@Dao
interface MessageDao {
    @Query(
        """
        SELECT * FROM messages
        WHERE serverId = :serverId AND accountId = :accountId AND conversationId = :conversationId
        ORDER BY timestamp ASC
        """
    )
    fun observeMessages(
        serverId: String,
        accountId: String,
        conversationId: String
    ): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT * FROM messages
        WHERE serverId = :serverId AND accountId = :accountId AND messageId = :messageId
        LIMIT 1
        """
    )
    suspend fun getMessage(serverId: String, accountId: String, messageId: String): MessageEntity?

    @Query(
        """
        SELECT COUNT(*) FROM messages
        WHERE serverId = :serverId AND accountId = :accountId AND messageId = :messageId
        """
    )
    suspend fun exists(serverId: String, accountId: String, messageId: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(message: MessageEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(message: MessageEntity)

    @Query(
        """
        SELECT * FROM messages
        WHERE serverId = :serverId AND accountId = :accountId AND isOutgoing = 1
          AND deliveryStatus IN ('PENDING', 'FAILED', 'UNCONFIRMED_OFFLINE')
        ORDER BY timestamp ASC
        """
    )
    suspend fun getPendingOutgoing(serverId: String, accountId: String): List<MessageEntity>

    @Query(
        """
        UPDATE messages
        SET deliveryStatus = :status
        WHERE serverId = :serverId AND accountId = :accountId AND messageId = :messageId
        """
    )
    suspend fun updateDeliveryStatus(
        serverId: String,
        accountId: String,
        messageId: String,
        status: String
    )

    @Query(
        """
        UPDATE messages
        SET deliveryStatus = :status, deliveredDeviceIds = :deviceIds
        WHERE serverId = :serverId AND accountId = :accountId AND messageId = :messageId
        """
    )
    suspend fun markDeliveredForDevice(
        serverId: String,
        accountId: String,
        messageId: String,
        status: String,
        deviceIds: String
    )

    @Query(
        """
        UPDATE messages
        SET isRead = 1, deliveryStatus = CASE
            WHEN deliveryStatus = 'DELIVERED' OR deliveryStatus = 'SENT' THEN 'READ'
            ELSE deliveryStatus
        END
        WHERE serverId = :serverId AND accountId = :accountId AND messageId = :messageId
        """
    )
    suspend fun markMessageRead(serverId: String, accountId: String, messageId: String)

    @Transaction
    suspend fun updateStatusInTransaction(
        serverId: String,
        accountId: String,
        messageId: String,
        newStatus: String,
        deviceId: String? = null
    ) {
        val current = getMessage(serverId, accountId, messageId) ?: return
        if (deviceId != null) {
            val devices = current.deliveredDeviceIds
                .split(",")
                .filter { it.isNotBlank() }
                .toMutableSet()
            devices.add(deviceId)
            markDeliveredForDevice(
                serverId = serverId,
                accountId = accountId,
                messageId = messageId,
                status = newStatus,
                deviceIds = devices.joinToString(",")
            )
        } else {
            updateDeliveryStatus(serverId, accountId, messageId, newStatus)
        }
    }

    @Query("SELECT COUNT(*) FROM messages WHERE serverId = :serverId AND accountId = :accountId")
    fun observeTotalMessageCount(serverId: String, accountId: String): Flow<Int>

    @Query("DELETE FROM messages WHERE serverId = :serverId AND accountId = :accountId AND timestamp < :beforeTimestamp")
    suspend fun deleteMessagesOlderThan(serverId: String, accountId: String, beforeTimestamp: Long): Int

    @Query("DELETE FROM messages WHERE serverId = :serverId AND accountId = :accountId")
    suspend fun clearAccount(serverId: String, accountId: String)
}

@Dao
interface ContactDao {
    @Query(
        """
        SELECT * FROM contacts
        WHERE serverId = :serverId AND accountId = :accountId
          AND relationshipState = 'CONTACT' AND isBlocked = 0
        ORDER BY displayName ASC
        """
    )
    fun observeContacts(serverId: String, accountId: String): Flow<List<ContactEntity>>

    @Query(
        """
        SELECT * FROM contacts
        WHERE serverId = :serverId AND accountId = :accountId
          AND relationshipState IN ('PENDING_INCOMING', 'PENDING_OUTGOING')
        ORDER BY updatedAt DESC
        """
    )
    fun observeContactRequests(serverId: String, accountId: String): Flow<List<ContactEntity>>

    @Query(
        """
        SELECT * FROM contacts
        WHERE serverId = :serverId AND accountId = :accountId AND isBlocked = 1
        ORDER BY displayName ASC
        """
    )
    fun observeBlockedContacts(serverId: String, accountId: String): Flow<List<ContactEntity>>

    @Query(
        """
        SELECT * FROM contacts
        WHERE serverId = :serverId AND accountId = :accountId AND userId = :userId
        LIMIT 1
        """
    )
    suspend fun getContact(serverId: String, accountId: String, userId: String): ContactEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertContacts(contacts: List<ContactEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertContact(contact: ContactEntity)

    @Query("DELETE FROM contacts WHERE serverId = :serverId AND accountId = :accountId AND userId = :userId")
    suspend fun deleteContact(serverId: String, accountId: String, userId: String)

    @Query("DELETE FROM contacts WHERE serverId = :serverId AND accountId = :accountId AND relationshipState = :state")
    suspend fun clearByState(serverId: String, accountId: String, state: String)

    @Query("DELETE FROM contacts WHERE serverId = :serverId AND accountId = :accountId")
    suspend fun clearAccount(serverId: String, accountId: String)
}

@Dao
interface DeviceDao {
    @Query(
        """
        SELECT * FROM devices
        WHERE serverId = :serverId AND accountId = :accountId AND isRevoked = 0
        ORDER BY isCurrentDevice DESC, deviceName ASC
        """
    )
    fun observeDevices(serverId: String, accountId: String): Flow<List<DeviceEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDevices(devices: List<DeviceEntity>)

    @Query("DELETE FROM devices WHERE serverId = :serverId AND accountId = :accountId AND deviceId = :deviceId")
    suspend fun deleteDevice(serverId: String, accountId: String, deviceId: String)

    @Query("DELETE FROM devices WHERE serverId = :serverId AND accountId = :accountId")
    suspend fun clearAccount(serverId: String, accountId: String)
}

@Dao
interface TransferDao {
    @Query(
        """
        SELECT * FROM transfers
        WHERE serverId = :serverId AND accountId = :accountId
        ORDER BY createdAt DESC
        """
    )
    fun observeTransfers(serverId: String, accountId: String): Flow<List<TransferEntity>>

    @Query(
        """
        SELECT * FROM transfers
        WHERE serverId = :serverId AND accountId = :accountId AND transferId = :transferId
        LIMIT 1
        """
    )
    fun observeTransfer(serverId: String, accountId: String, transferId: String): Flow<TransferEntity?>

    @Query(
        """
        SELECT * FROM transfers
        WHERE serverId = :serverId AND accountId = :accountId AND transferId = :transferId
        LIMIT 1
        """
    )
    suspend fun getTransfer(serverId: String, accountId: String, transferId: String): TransferEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTransfer(transfer: TransferEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTransfers(transfers: List<TransferEntity>)

    @Query(
        """
        UPDATE transfers
        SET status = :status, bytesTransferred = :bytesTransferred, localUri = COALESCE(:localUri, localUri), errorMessage = :errorMessage
        WHERE serverId = :serverId AND accountId = :accountId AND transferId = :transferId
        """
    )
    suspend fun updateProgress(
        serverId: String,
        accountId: String,
        transferId: String,
        status: String,
        bytesTransferred: Long,
        localUri: String? = null,
        errorMessage: String? = null
    )

    @Query("DELETE FROM transfers WHERE serverId = :serverId AND accountId = :accountId")
    suspend fun clearAccount(serverId: String, accountId: String)
}

@Dao
interface CallHistoryDao {
    @Query(
        """
        SELECT * FROM call_history
        WHERE serverId = :serverId AND accountId = :accountId
        ORDER BY startedAt DESC
        """
    )
    fun observeCallHistory(serverId: String, accountId: String): Flow<List<CallHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCall(call: CallHistoryEntity)

    @Query("DELETE FROM call_history WHERE serverId = :serverId AND accountId = :accountId")
    suspend fun clearAccount(serverId: String, accountId: String)
}

@Dao
interface PendingOperationDao {
    @Query(
        """
        SELECT * FROM pending_operations
        WHERE serverId = :serverId AND accountId = :accountId AND nextRetryAt <= :nowMs
        ORDER BY createdAt ASC
        """
    )
    suspend fun getDueOperations(serverId: String, accountId: String, nowMs: Long): List<PendingOperationEntity>

    @Query(
        """
        SELECT * FROM pending_operations
        WHERE serverId = :serverId AND accountId = :accountId
        ORDER BY createdAt ASC
        """
    )
    fun observePendingOperations(serverId: String, accountId: String): Flow<List<PendingOperationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(operation: PendingOperationEntity)

    @Query(
        """
        DELETE FROM pending_operations
        WHERE serverId = :serverId AND accountId = :accountId AND operationId = :operationId
        """
    )
    suspend fun delete(serverId: String, accountId: String, operationId: String)

    @Query("DELETE FROM pending_operations WHERE serverId = :serverId AND accountId = :accountId")
    suspend fun clearAccount(serverId: String, accountId: String)
}
