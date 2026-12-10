package com.example.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class CallForegroundService : Service() {

    @Inject lateinit var notificationHelper: NotificationHelper

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val peerName = intent?.getStringExtra(EXTRA_PEER_NAME) ?: "Peer"
        val callType = intent?.getStringExtra(EXTRA_CALL_TYPE) ?: "audio"
        val notification = notificationHelper.buildCallForegroundNotification(peerName, callType)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val type = if (callType == "video") {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(NotificationHelper.NOTIF_ID_CALL_FG, notification, type)
        } else {
            startForeground(NotificationHelper.NOTIF_ID_CALL_FG, notification)
        }
        return START_NOT_STICKY
    }

    companion object {
        const val ACTION_START = "com.example.action.CALL_FG_START"
        const val ACTION_STOP = "com.example.action.CALL_FG_STOP"
        const val EXTRA_PEER_NAME = "peer_name"
        const val EXTRA_CALL_TYPE = "call_type"

        fun start(context: Context, peerName: String, callType: String) {
            val intent = Intent(context, CallForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PEER_NAME, peerName)
                putExtra(EXTRA_CALL_TYPE, callType)
            }
            runCatching { context.startForegroundService(intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, CallForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}

@AndroidEntryPoint
class TransferForegroundService : Service() {

    @Inject lateinit var notificationHelper: NotificationHelper

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val fileName = intent?.getStringExtra(EXTRA_FILE_NAME) ?: "Encrypted File"
        val progress = intent?.getIntExtra(EXTRA_PROGRESS, 0) ?: 0
        val notification = notificationHelper.buildTransferForegroundNotification(fileName, progress)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NotificationHelper.NOTIF_ID_TRANSFER_FG,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NotificationHelper.NOTIF_ID_TRANSFER_FG, notification)
        }
        return START_NOT_STICKY
    }

    companion object {
        const val ACTION_UPDATE = "com.example.action.TRANSFER_FG_UPDATE"
        const val ACTION_STOP = "com.example.action.TRANSFER_FG_STOP"
        const val EXTRA_FILE_NAME = "file_name"
        const val EXTRA_PROGRESS = "progress"

        fun update(context: Context, fileName: String, progress: Int) {
            val intent = Intent(context, TransferForegroundService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_FILE_NAME, fileName)
                putExtra(EXTRA_PROGRESS, progress)
            }
            runCatching { context.startForegroundService(intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, TransferForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
