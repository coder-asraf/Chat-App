package com.example.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.core.security.SecureTokenStore
import com.example.data.local.PendingOperationDao
import com.example.data.repository.ContactRepository
import com.example.data.repository.MessagingRepository
import com.example.data.repository.ServerRepository
import com.example.data.websocket.WebSocketManager
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

@HiltWorker
class OutboxSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val serverRepository: ServerRepository,
    private val tokenStore: SecureTokenStore,
    private val contactRepository: ContactRepository,
    private val messagingRepository: MessagingRepository,
    private val pendingOperationDao: PendingOperationDao,
    private val webSocketManager: WebSocketManager
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        serverRepository.syncBaseUrlFromStore()
        val creds = tokenStore.getCredentials() ?: return Result.success()

        contactRepository.syncContacts()
        contactRepository.syncContactRequests()

        val dueOps = pendingOperationDao.getDueOperations(
            creds.serverId,
            creds.userId,
            System.currentTimeMillis()
        )
        if (dueOps.isNotEmpty()) {
            webSocketManager.connect()
            messagingRepository.reconcilePendingOutbox()
        }
        return Result.success()
    }

    companion object {
        private const val UNIQUE_PERIODIC_NAME = "cipherlink_periodic_sync"
        private const val UNIQUE_ONETIME_NAME = "cipherlink_immediate_outbox_sync"

        fun schedulePeriodicSync(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<OutboxSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun enqueueImmediateSync(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<OutboxSyncWorker>()
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_ONETIME_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
