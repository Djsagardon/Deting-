package com.example.service

import android.util.Log
import com.example.data.repository.BondlyRepository
import com.example.util.NetworkConnectivityManager
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class BondlyFirebaseMessagingService : FirebaseMessagingService() {

    private val repository by lazy { BondlyRepository() }
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Unhandled error in BondlyFirebaseMessagingService: ${throwable.message}", throwable)
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    companion object {
        private const val TAG = "BondlyFCMService"
        const val CHANNEL_CALLS = BondlyNotificationManager.CHANNEL_CALLS
        const val CHANNEL_MATCHES = BondlyNotificationManager.CHANNEL_MATCHES
        const val CHANNEL_MESSAGES = BondlyNotificationManager.CHANNEL_MESSAGES
        const val CHANNEL_ANNOUNCEMENTS = BondlyNotificationManager.CHANNEL_ANNOUNCEMENTS
        const val CHANNEL_GENERAL = BondlyNotificationManager.CHANNEL_GENERAL
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        if (token.isBlank()) return
        NetworkConnectivityManager.initialize(applicationContext)
        serviceScope.launch {
            repository.registerFcmToken(token)
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)

        val data = remoteMessage.data
        val notification = remoteMessage.notification

        val title = data["title"]?.takeIf { it.isNotBlank() }
            ?: notification?.title?.takeIf { it.isNotBlank() }
            ?: "Bondly"
        val body = data["body"]?.takeIf { it.isNotBlank() }
            ?: data["message"]?.takeIf { it.isNotBlank() }
            ?: notification?.body?.takeIf { it.isNotBlank() }
            ?: "You have a new notification."
        val type = data["type"]?.takeIf { it.isNotBlank() } ?: "system"
        val targetId = data["targetId"].orEmpty()
        val senderName = data["senderName"].orEmpty()
        val notificationIdKey = data["notificationId"]?.takeIf { it.isNotBlank() }
            ?: remoteMessage.messageId.orEmpty()

        BondlyNotificationManager.showSystemNotification(
            context = applicationContext,
            title = title,
            message = body,
            type = type,
            targetId = targetId,
            senderName = senderName,
            notificationIdKey = notificationIdKey
        )
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
