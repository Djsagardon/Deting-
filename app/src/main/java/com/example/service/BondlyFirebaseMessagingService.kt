package com.example.service

import android.util.Log
import com.example.data.repository.BondlyRepository
import com.example.util.AppLifecycleStateTracker
import com.example.util.ForegroundNotificationPolicy
import com.example.util.NetworkConnectivityManager
import com.example.util.NotificationDeduplicator
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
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
        if (Firebase.auth.currentUser != null) {
            serviceScope.launch {
                repository.registerFcmToken(token)
            }
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        NetworkConnectivityManager.initialize(applicationContext)

        val data = remoteMessage.data
        val notification = remoteMessage.notification
        val type = data["type"]?.trim()?.takeIf { it.isNotBlank() } ?: "system"
        val normalizedType = type.lowercase()

        if (normalizedType == "call_cancel") {
            val callId = data["callId"]?.takeIf { it.isNotBlank() } ?: data["targetId"].orEmpty()
            IncomingCallRingtoneController.stop(callId)
            BondlyNotificationManager.cancelCallNotification(applicationContext, callId)
            return
        }

        val signedInUid = Firebase.auth.currentUser?.uid.orEmpty()
        if (signedInUid.isEmpty()) {
            Log.d(TAG, "Ignoring FCM message because no user is currently signed in on this device.")
            return
        }

        val recipientUid = data["recipientUid"]?.trim().orEmpty()
            .ifBlank { data["userId"]?.trim().orEmpty() }
        if (recipientUid.isNotEmpty() && recipientUid != signedInUid) {
            Log.d(TAG, "Ignoring FCM message addressed to different uid ($recipientUid != $signedInUid).")
            return
        }

        val senderId = data["senderId"]?.trim().orEmpty()
            .ifBlank { data["callerUid"]?.trim().orEmpty() }
        if (senderId.isNotEmpty() && senderId == signedInUid) {
            return
        }

        val targetId = data["callId"]?.takeIf { it.isNotBlank() }
            ?: data["targetId"].orEmpty()
        val senderName = data["senderName"]?.takeIf { it.isNotBlank() }
            ?: data["callerName"].orEmpty()
        val callType = data["callType"].orEmpty()
        val callerUid = data["callerUid"].orEmpty()
        val notificationDocId = data["notificationId"]?.trim().orEmpty()
        val dedupKey = notificationDocId.ifBlank {
            remoteMessage.messageId?.takeIf { it.isNotBlank() }
                ?: "${normalizedType}_${targetId}_${data["createdAtMs"].orEmpty()}"
        }

        val title = data["title"]?.takeIf { it.isNotBlank() }
            ?: notification?.title?.takeIf { it.isNotBlank() }
            ?: "Bondly"
        val body = data["body"]?.takeIf { it.isNotBlank() }
            ?: data["message"]?.takeIf { it.isNotBlank() }
            ?: notification?.body?.takeIf { it.isNotBlank() }
            ?: "You have a new notification."

        val isForeground = AppLifecycleStateTracker.isAppInForeground.value
        val activeChatMatchId = AppLifecycleStateTracker.activeChatMatchId.value
        val isOnCallScreen = AppLifecycleStateTracker.isOnCallScreen.value
        val activeCallId = AppLifecycleStateTracker.activeCallId.value

        if (normalizedType in setOf("call", "voice_call", "video_call")) {
            val createdAtMs = data["createdAtMs"]?.toLongOrNull() ?: 0L
            if (createdAtMs > 0L && (System.currentTimeMillis() - createdAtMs) > 65_000L) {
                Log.d(TAG, "Ignoring expired incoming call FCM push for callId=$targetId")
                BondlyNotificationManager.cancelCallNotification(applicationContext, targetId)
                return
            }

            val shouldPost = ForegroundNotificationPolicy.shouldPostSystemNotification(
                isAppInForeground = isForeground,
                type = normalizedType,
                targetId = targetId,
                activeChatMatchId = activeChatMatchId,
                isOnCallScreen = isOnCallScreen,
                activeCallId = activeCallId
            )
            serviceScope.launch {
                if (targetId.isNotBlank()) {
                    val liveSession = repository.getCallSession(targetId)
                    if (liveSession != null) {
                        val ageMs = liveSession.createdAt?.toDate()?.time?.let { System.currentTimeMillis() - it } ?: 0L
                        val stillValid = liveSession.receiverUid == signedInUid &&
                            liveSession.status == "ringing" &&
                            ageMs <= 65_000L
                        if (!stillValid) {
                            BondlyNotificationManager.cancelCallNotification(applicationContext, targetId)
                            return@launch
                        }
                    }
                }
                if (shouldPost && NotificationDeduplicator.markIfNew(applicationContext, signedInUid, dedupKey)) {
                    BondlyNotificationManager.showSystemNotification(
                        context = applicationContext,
                        title = title,
                        message = body,
                        type = normalizedType,
                        targetId = targetId,
                        senderName = senderName,
                        notificationIdKey = dedupKey,
                        callType = callType,
                        callerUid = callerUid,
                        notificationDocId = notificationDocId,
                        recipientUid = signedInUid
                    )
                }
                if (notificationDocId.isNotBlank()) {
                    repository.markNotificationAsDelivered(notificationDocId, signedInUid)
                }
            }
            return
        }

        val shouldPost = ForegroundNotificationPolicy.shouldPostSystemNotification(
            isAppInForeground = isForeground,
            type = normalizedType,
            targetId = targetId,
            activeChatMatchId = activeChatMatchId,
            isOnCallScreen = isOnCallScreen,
            activeCallId = activeCallId
        )

        if (shouldPost && NotificationDeduplicator.markIfNew(applicationContext, signedInUid, dedupKey)) {
            BondlyNotificationManager.showSystemNotification(
                context = applicationContext,
                title = title,
                message = body,
                type = normalizedType,
                targetId = targetId,
                senderName = senderName,
                notificationIdKey = dedupKey,
                notificationDocId = notificationDocId,
                recipientUid = signedInUid
            )
        }

        if (notificationDocId.isNotBlank()) {
            serviceScope.launch {
                repository.markNotificationAsDelivered(notificationDocId, signedInUid)
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
