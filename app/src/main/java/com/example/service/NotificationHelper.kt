package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NotificationHelper @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        const val CHANNEL_MESSAGES = "cipherlink_messages"
        const val CHANNEL_CALLS = "cipherlink_calls"
        const val CHANNEL_TRANSFERS = "cipherlink_transfers"
        const val CHANNEL_CONNECTION = "cipherlink_connection"

        const val NOTIF_ID_CALL_FG = 2001
        const val NOTIF_ID_INCOMING_CALL = 2002
        const val NOTIF_ID_TRANSFER_FG = 3001
    }

    fun ensureChannels() {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channels = listOf(
            NotificationChannel(
                CHANNEL_MESSAGES,
                context.getString(R.string.channel_messages_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.channel_messages_desc)
            },
            NotificationChannel(
                CHANNEL_CALLS,
                context.getString(R.string.channel_calls_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.channel_calls_desc)
            },
            NotificationChannel(
                CHANNEL_TRANSFERS,
                context.getString(R.string.channel_transfers_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.channel_transfers_desc)
            },
            NotificationChannel(
                CHANNEL_CONNECTION,
                context.getString(R.string.channel_connection_name),
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = context.getString(R.string.channel_connection_desc)
            }
        )
        manager.createNotificationChannels(channels)
    }

    fun showIncomingMessageNotification(peerUserId: String, senderName: String, preview: String) {
        if (!canPostNotifications()) return
        ensureChannels()
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("extra_peer_id", peerUserId)
        }
        val pi = PendingIntent.getActivity(
            context,
            peerUserId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(senderName)
            .setContentText(preview)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        NotificationManagerCompat.from(context).notify(peerUserId.hashCode(), notif)
    }

    fun showIncomingCallNotification(callId: String, callerName: String, callType: String) {
        if (!canPostNotifications()) return
        ensureChannels()
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("extra_call_id", callId)
        }
        val pi = PendingIntent.getActivity(
            context,
            callId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_CALLS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Incoming ${callType.replaceFirstChar { it.uppercase() }} Call")
            .setContentText("$callerName is calling via CipherLink E2EE")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        NotificationManagerCompat.from(context).notify(NOTIF_ID_INCOMING_CALL, notif)
    }

    fun cancelIncomingCallNotification() {
        NotificationManagerCompat.from(context).cancel(NOTIF_ID_INCOMING_CALL)
    }

    fun showIncomingTransferNotification(transferId: String, fileName: String, senderName: String) {
        if (!canPostNotifications()) return
        ensureChannels()
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("extra_transfer_id", transferId)
        }
        val pi = PendingIntent.getActivity(
            context,
            transferId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_TRANSFERS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Incoming File: $fileName")
            .setContentText("From $senderName — tap to review and accept")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        NotificationManagerCompat.from(context).notify(transferId.hashCode(), notif)
    }

    fun buildCallForegroundNotification(peerName: String, callType: String): Notification {
        ensureChannels()
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            NOTIF_ID_CALL_FG,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, CHANNEL_CALLS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Encrypted $callType call active")
            .setContentText("Connected with $peerName")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(pi)
            .build()
    }

    fun buildTransferForegroundNotification(fileName: String, progressPercent: Int): Notification {
        ensureChannels()
        return NotificationCompat.Builder(context, CHANNEL_TRANSFERS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Transferring $fileName")
            .setContentText("$progressPercent% complete via WebRTC DataChannel")
            .setProgress(100, progressPercent.coerceIn(0, 100), false)
            .setOngoing(true)
            .build()
    }

    private fun canPostNotifications(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }
}
