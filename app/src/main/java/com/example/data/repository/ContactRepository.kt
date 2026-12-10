package com.example.data.repository

import com.example.core.security.SecureTokenStore
import com.example.data.local.ContactDao
import com.example.data.local.ContactEntity
import com.example.data.local.ContactRelationshipState
import com.example.data.local.UserDao
import com.example.data.local.UserEntity
import com.example.data.remote.AppError
import com.example.data.remote.CipherLinkApiService
import com.example.data.remote.NetworkResult
import com.example.data.remote.SafeApiCaller
import com.example.data.remote.SendContactRequest
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ContactRepository @Inject constructor(
    private val apiService: CipherLinkApiService,
    private val safeApiCaller: SafeApiCaller,
    private val tokenStore: SecureTokenStore,
    private val contactDao: ContactDao,
    private val userDao: UserDao
) {
    fun observeContacts(serverId: String, accountId: String): Flow<List<ContactEntity>> =
        contactDao.observeContacts(serverId, accountId)

    fun observeContactRequests(serverId: String, accountId: String): Flow<List<ContactEntity>> =
        contactDao.observeContactRequests(serverId, accountId)

    fun observeBlockedContacts(serverId: String, accountId: String): Flow<List<ContactEntity>> =
        contactDao.observeBlockedContacts(serverId, accountId)

    suspend fun isUserBlocked(serverId: String, accountId: String, userId: String): Boolean {
        return contactDao.getContact(serverId, accountId, userId)?.isBlocked == true
    }

    suspend fun syncContacts(): NetworkResult<Unit> {
        val creds = tokenStore.getCredentials()
            ?: return NetworkResult.Failure(AppError.Unauthorized("AUTH_REQUIRED", "Sign in required."))

        return when (val res = safeApiCaller.call { apiService.getContacts() }) {
            is NetworkResult.Success -> {
                val entities = res.data.contacts.map { dto ->
                    ContactEntity(
                        serverId = creds.serverId,
                        accountId = creds.userId,
                        userId = dto.userId,
                        username = dto.username,
                        displayName = dto.displayName,
                        status = dto.status,
                        relationshipState = if (dto.blocked) {
                            ContactRelationshipState.BLOCKED.name
                        } else {
                            ContactRelationshipState.CONTACT.name
                        },
                        publicIdentityKey = dto.publicIdentityKey,
                        isBlocked = dto.blocked
                    )
                }
                contactDao.upsertContacts(entities)
                userDao.upsertUsers(
                    res.data.contacts.map { dto ->
                        UserEntity(
                            serverId = creds.serverId,
                            accountId = creds.userId,
                            userId = dto.userId,
                            username = dto.username,
                            displayName = dto.displayName,
                            status = dto.status,
                            publicIdentityKey = dto.publicIdentityKey
                        )
                    }
                )
                NetworkResult.Success(Unit)
            }
            is NetworkResult.Failure -> res
        }
    }

    suspend fun syncContactRequests(): NetworkResult<Unit> {
        val creds = tokenStore.getCredentials()
            ?: return NetworkResult.Failure(AppError.Unauthorized("AUTH_REQUIRED", "Sign in required."))

        return when (val res = safeApiCaller.call { apiService.getContactRequests() }) {
            is NetworkResult.Success -> {
                contactDao.clearByState(
                    creds.serverId,
                    creds.userId,
                    ContactRelationshipState.PENDING_INCOMING.name
                )
                contactDao.clearByState(
                    creds.serverId,
                    creds.userId,
                    ContactRelationshipState.PENDING_OUTGOING.name
                )
                val entities = res.data.requests.map { req ->
                    val peerId = if (req.direction == "incoming") req.senderId else req.recipientId
                    ContactEntity(
                        serverId = creds.serverId,
                        accountId = creds.userId,
                        userId = peerId,
                        username = req.username,
                        displayName = req.displayName,
                        relationshipState = if (req.direction == "incoming") {
                            ContactRelationshipState.PENDING_INCOMING.name
                        } else {
                            ContactRelationshipState.PENDING_OUTGOING.name
                        },
                        requestId = req.id
                    )
                }
                contactDao.upsertContacts(entities)
                NetworkResult.Success(Unit)
            }
            is NetworkResult.Failure -> res
        }
    }

    suspend fun sendContactRequest(usernameOrId: String, isUserId: Boolean = false): NetworkResult<Unit> {
        val creds = tokenStore.getCredentials()
            ?: return NetworkResult.Failure(AppError.Unauthorized("AUTH_REQUIRED", "Sign in required."))
        val body = if (isUserId) {
            SendContactRequest(recipientId = usernameOrId)
        } else {
            SendContactRequest(username = usernameOrId.trim())
        }
        return when (val res = safeApiCaller.call { apiService.sendContactRequest(body) }) {
            is NetworkResult.Success -> {
                val req = res.data
                contactDao.upsertContact(
                    ContactEntity(
                        serverId = creds.serverId,
                        accountId = creds.userId,
                        userId = req.recipientId,
                        username = req.username,
                        displayName = req.displayName,
                        relationshipState = ContactRelationshipState.PENDING_OUTGOING.name,
                        requestId = req.id
                    )
                )
                NetworkResult.Success(Unit)
            }
            is NetworkResult.Failure -> res
        }
    }

    suspend fun acceptRequest(requestId: String): NetworkResult<Unit> {
        return when (val res = safeApiCaller.call { apiService.acceptContactRequest(requestId) }) {
            is NetworkResult.Success -> {
                syncContacts()
                syncContactRequests()
                NetworkResult.Success(Unit)
            }
            is NetworkResult.Failure -> res
        }
    }

    suspend fun rejectRequest(requestId: String, peerUserId: String): NetworkResult<Unit> {
        val creds = tokenStore.getCredentials()
            ?: return NetworkResult.Failure(AppError.Unauthorized("AUTH_REQUIRED", "Sign in required."))
        return when (val res = safeApiCaller.call { apiService.rejectContactRequest(requestId) }) {
            is NetworkResult.Success -> {
                contactDao.deleteContact(creds.serverId, creds.userId, peerUserId)
                NetworkResult.Success(Unit)
            }
            is NetworkResult.Failure -> res
        }
    }

    suspend fun removeContact(userId: String): NetworkResult<Unit> {
        val creds = tokenStore.getCredentials()
            ?: return NetworkResult.Failure(AppError.Unauthorized("AUTH_REQUIRED", "Sign in required."))
        return when (val res = safeApiCaller.call { apiService.removeContact(userId) }) {
            is NetworkResult.Success -> {
                contactDao.deleteContact(creds.serverId, creds.userId, userId)
                NetworkResult.Success(Unit)
            }
            is NetworkResult.Failure -> res
        }
    }

    suspend fun blockUser(userId: String): NetworkResult<Unit> {
        val creds = tokenStore.getCredentials()
            ?: return NetworkResult.Failure(AppError.Unauthorized("AUTH_REQUIRED", "Sign in required."))
        return when (val res = safeApiCaller.call { apiService.blockUser(userId) }) {
            is NetworkResult.Success -> {
                val existing = contactDao.getContact(creds.serverId, creds.userId, userId)
                if (existing != null) {
                    contactDao.upsertContact(
                        existing.copy(
                            isBlocked = true,
                            relationshipState = ContactRelationshipState.BLOCKED.name
                        )
                    )
                }
                NetworkResult.Success(Unit)
            }
            is NetworkResult.Failure -> res
        }
    }

    suspend fun unblockUser(userId: String): NetworkResult<Unit> {
        return when (val res = safeApiCaller.call { apiService.unblockUser(userId) }) {
            is NetworkResult.Success -> {
                syncContacts()
                NetworkResult.Success(Unit)
            }
            is NetworkResult.Failure -> res
        }
    }
}
