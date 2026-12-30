package com.example.service

import android.content.Context
import android.util.Log
import com.example.data.repository.BondlyRepository
import com.example.util.AppLifecycleStateTracker
import com.example.util.ForegroundNotificationPolicy
import com.example.util.NetworkConnectivityManager
import com.example.util.NotificationDeduplicator
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.auth
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

class BondlyFirebaseMessagingService : FirebaseMessagingService() {

    private val repository by lazy { BondlyRepository() }

    private fun ensureFirebaseReady(): Boolean {
        return try {
            if (FirebaseApp.getApps(applicationContext).isEmpty()) {
                FirebaseApp.initializeApp(applicationContext) != null
            } else {
                true
            }
        } catch (e: Exception) {
            Log.w(TAG, "Firebase initialization check failed: ${e.message}")
            false
        }
    }

    companion object {
        private const val TAG = "BondlyFCMService"
        private const val PREFS_NAME = "bondly_fcm_prefs"
        private const val KEY_PENDING_TOKEN = "pending_fcm_token"
        private const val KEY_LAST_SYNCED_TOKEN_PREFIX = "last_synced_fcm_token_"
        private const val KEY_LAST_SYNCED_TS_PREFIX = "last_synced_fcm_token_ts_"
        private const val WORKER_TIMEOUT_MS = 8_000L

        const val CHANNEL_CALLS = BondlyNotificationManager.CHANNEL_CALLS
        const val CHANNEL_MATCHES = BondlyNotificationManager.CHANNEL_MATCHES
        const val CHANNEL_MESSAGES = BondlyNotificationManager.CHANNEL_MESSAGES
        const val CHANNEL_ANNOUNCEMENTS = BondlyNotificationManager.CHANNEL_ANNOUNCEMENTS
        const val CHANNEL_GENERAL = BondlyNotificationManager.CHANNEL_GENERAL

        fun savePendingToken(context: Context, token: String) {
            val clean = token.trim()
            if (clean.isEmpty()) return
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_PENDING_TOKEN, clean)
                .apply()
        }

        fun getPendingToken(context: Context): String? {
            return context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_PENDING_TOKEN, null)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }

        fun clearPendingToken(context: Context) {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_PENDING_TOKEN)
                .apply()
        }

        /**
         * Returns true only when the stored pending token still matches the token that finished syncing,
         * so a slow in-flight sync never clears a newer token delivered by onNewToken().
         */
        internal fun shouldClearPendingToken(pendingToken: String?, syncedToken: String): Boolean {
            val cleanPending = pendingToken?.trim().orEmpty()
            val cleanSynced = syncedToken.trim()
            return cleanPending.isNotEmpty() && cleanSynced.isNotEmpty() && cleanPending == cleanSynced
        }

        /**
         * Returns true only when a locally cached pending token is genuinely unsynced (non-empty and
         * different from the last token confirmed synced for this user).
         */
        internal fun shouldUsePendingTokenFallback(pendingToken: String?, lastSyncedToken: String?): Boolean {
            val cleanPending = pendingToken?.trim().orEmpty()
            val cleanLast = lastSyncedToken?.trim().orEmpty()
            return cleanPending.isNotEmpty() && cleanPending != cleanLast
        }

        fun clearPendingTokenIfMatches(context: Context, syncedToken: String): Boolean {
            val currentPending = getPendingToken(context)
            return if (shouldClearPendingToken(currentPending, syncedToken)) {
                clearPendingToken(context)
                true
            } else {
                false
            }
        }

        fun saveLastSyncedToken(
            context: Context,
            uid: String,
            token: String,
            syncedAtMs: Long = System.currentTimeMillis()
        ) {
            val cleanUid = uid.trim()
            val cleanToken = token.trim()
            if (cleanUid.isEmpty() || cleanToken.isEmpty()) return
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString("$KEY_LAST_SYNCED_TOKEN_PREFIX$cleanUid", cleanToken)
                .putLong("$KEY_LAST_SYNCED_TS_PREFIX$cleanUid", syncedAtMs)
                .apply()
        }

        fun getLastSyncedToken(context: Context, uid: String): String? {
            val cleanUid = uid.trim()
            if (cleanUid.isEmpty()) return null
            return context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString("$KEY_LAST_SYNCED_TOKEN_PREFIX$cleanUid", null)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }

        fun getLastSyncedTokenTimestamp(context: Context, uid: String): Long {
            val cleanUid = uid.trim()
            if (cleanUid.isEmpty()) return 0L
            return context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong("$KEY_LAST_SYNCED_TS_PREFIX$cleanUid", 0L)
        }

        fun clearLastSyncedToken(context: Context, uid: String) {
            val cleanUid = uid.trim()
            if (cleanUid.isEmpty()) return
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove("$KEY_LAST_SYNCED_TOKEN_PREFIX$cleanUid")
                .remove("$KEY_LAST_SYNCED_TS_PREFIX$cleanUid")
                .apply()
        }
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        val cleanToken = token.trim()
        if (cleanToken.isEmpty()) return
        NetworkConnectivityManager.initialize(applicationContext)

        // Persist immediately so token sync retries on next launch/sign-in if offline or signed out
        savePendingToken(applicationContext, cleanToken)

        val firebaseReady = ensureFirebaseReady()
        val signedInUid = if (firebaseReady) {
            runCatching { Firebase.auth.currentUser?.uid.orEmpty() }.getOrDefault("")
        } else {
            ""
        }
        val hasSignedInUser = signedInUid.isNotEmpty()
        Log.i(TAG, "onNewToken received (length=${cleanToken.length}, signedIn=$hasSignedInUser)")
        if (hasSignedInUser) {
            val previousToken = getLastSyncedToken(applicationContext, signedInUid)
            // Execute synchronously on FCM worker thread so the OS doesn't freeze/kill before write finishes
            val synced = try {
                runBlocking {
                    withTimeoutOrNull(WORKER_TIMEOUT_MS) {
                        repository.registerFcmToken(
                            token = cleanToken,
                            previousDeviceToken = previousToken
                        )
                    } ?: false
                }
            } catch (e: Exception) {
                Log.w(TAG, "onNewToken sync deferred: ${e.message}")
                false
            }
            if (synced) {
                saveLastSyncedToken(applicationContext, signedInUid, cleanToken)
                clearPendingTokenIfMatches(applicationContext, cleanToken)
                Log.i(TAG, "onNewToken synced to Firestore successfully.")
            } else {
                Log.w(TAG, "onNewToken cached locally; will retry on next launch/reconnect.")
            }
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        NetworkConnectivityManager.initialize(applicationContext)
        BondlyNotificationManager.createNotificationChannels(applicationContext)

        val data = remoteMessage.data
        val notification = remoteMessage.notification
        val type = data["type"]?.trim()?.takeIf { it.isNotBlank() }
            ?: notification?.channelId?.let { ch ->
                when (ch) {
                    BondlyNotificationManager.CHANNEL_MESSAGES -> "chat"
                    BondlyNotificationManager.CHANNEL_MATCHES -> "match_request"
                    BondlyNotificationManager.CHANNEL_ANNOUNCEMENTS -> "admin_announcement"
                    BondlyNotificationManager.CHANNEL_MISSED_CALLS -> "missed_call"
                    else -> null
                }
            }
            ?: "system"
        val normalizedType = type.lowercase()
        Log.d(TAG, "onMessageReceived type=$normalizedType hasNotification=${notification != null} hasData=${data.isNotEmpty()}")

        if (normalizedType == "call_cancel") {
            val callId = data["callId"]?.takeIf { it.isNotBlank() } ?: data["targetId"].orEmpty()
            IncomingCallRingtoneController.stop(callId)
            BondlyNotificationManager.cancelCallNotification(applicationContext, callId)
            return
        }

        if (!ensureFirebaseReady()) {
            Log.w(TAG, "Ignoring FCM message because Firebase is not initialized.")
            return
        }

        val signedInUid = runCatching { Firebase.auth.currentUser?.uid.orEmpty() }.getOrDefault("")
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
            ?: "Mini Match"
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

            // Execute synchronously on FCM worker thread so Android does NOT kill/freeze the process
            // before the call session check finishes and the incoming call notification is posted.
            runBlocking {
                if (targetId.isNotBlank()) {
                    val liveSession = try {
                        withTimeoutOrNull(4_000L) {
                            repository.getCallSession(targetId)
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "getCallSession check skipped: ${e.message}")
                        null
                    }
                    if (liveSession != null) {
                        val ageMs = liveSession.createdAt?.toDate()?.time?.let { System.currentTimeMillis() - it } ?: 0L
                        val stillValid = liveSession.receiverUid == signedInUid &&
                            liveSession.status == "ringing" &&
                            ageMs <= 65_000L
                        if (!stillValid) {
                            BondlyNotificationManager.cancelCallNotification(applicationContext, targetId)
                            return@runBlocking
                        }
                    }
                }
                val posted = if (shouldPost && NotificationDeduplicator.markIfNew(applicationContext, signedInUid, dedupKey)) {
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
                } else {
                    false
                }
                if (notificationDocId.isNotBlank() && (posted || !shouldPost)) {
                    try {
                        withTimeoutOrNull(3_000L) {
                            repository.markNotificationAsDelivered(notificationDocId, signedInUid)
                        }
                    } catch (_: Exception) {}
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

        val posted = if (shouldPost && NotificationDeduplicator.markIfNew(applicationContext, signedInUid, dedupKey)) {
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
        } else {
            Log.d(TAG, "Skipped system tray post for type=$normalizedType shouldPost=$shouldPost isForeground=$isForeground")
            false
        }

        if (notificationDocId.isNotBlank() && (posted || !shouldPost)) {
            try {
                runBlocking {
                    withTimeoutOrNull(3_000L) {
                        repository.markNotificationAsDelivered(notificationDocId, signedInUid)
                    }
                }
            } catch (_: Exception) {}
        }
    }
}
