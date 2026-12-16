package com.example.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.MainActivity
import com.example.R

object BondlyNotificationManager {

    private const val TAG = "BondlyNotifManager"

    const val CHANNEL_CALLS = "bondly_calls_channel"
    const val CHANNEL_MATCHES = "bondly_matches_channel"
    const val CHANNEL_MESSAGES = "bondly_messages_channel"
    const val CHANNEL_ANNOUNCEMENTS = "bondly_announcements_channel"
    // Matches Cloud Functions resolveChannelId() default channel for background FCM pushes
    const val CHANNEL_GENERAL = "bondly_general_channel"

    /**
     * Initializes all Android O+ notification channels idempotently.
     */
    fun createNotificationChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    ?: return

            val callChannel = NotificationChannel(
                CHANNEL_CALLS,
                "Calls & Urgent Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Incoming voice and video call alerts"
                enableVibration(true)
            }

            val matchChannel = NotificationChannel(
                CHANNEL_MATCHES,
                "Matches & Requests",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "New matches and match requests"
                enableVibration(true)
            }

            val messageChannel = NotificationChannel(
                CHANNEL_MESSAGES,
                "Chat Messages",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Incoming chat messages from matches"
                enableVibration(true)
            }

            val announcementChannel = NotificationChannel(
                CHANNEL_ANNOUNCEMENTS,
                "Announcements & Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Official announcements, admin messages and community alerts"
                enableVibration(true)
            }

            val generalChannel = NotificationChannel(
                CHANNEL_GENERAL,
                "General & Community Updates",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Official Bondly announcements and account notifications"
                enableVibration(true)
            }

            notificationManager.createNotificationChannels(
                listOf(
                    callChannel,
                    matchChannel,
                    messageChannel,
                    announcementChannel,
                    generalChannel
                )
            )
        }
    }

    /**
     * Resolves the Android notification channel for a Bondly notification type.
     */
    fun resolveChannelId(type: String): String {
        return when (type.trim().lowercase()) {
            "call", "voice_call", "video_call" -> CHANNEL_CALLS
            "match_request", "match", "match_accepted", "match_rejected" -> CHANNEL_MATCHES
            "chat", "message" -> CHANNEL_MESSAGES
            "admin_announcement" -> CHANNEL_ANNOUNCEMENTS
            else -> CHANNEL_GENERAL
        }
    }

    fun callNotificationId(callId: String): Int {
        val seed = "call_${callId.trim()}"
        return ((seed.hashCode() and 0x7FFFFFFF) % 900_000) + 1_000
    }

    fun cancelCallNotification(context: Context, callId: String) {
        val cleanId = callId.trim()
        if (cleanId.isEmpty()) return
        try {
            val appContext = context.applicationContext ?: context
            NotificationManagerCompat.from(appContext).cancel(callNotificationId(cleanId))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to cancel call notification for callId=$cleanId: ${e.message}")
        }
    }

    fun cancelAllNotifications(context: Context) {
        try {
            val appContext = context.applicationContext ?: context
            NotificationManagerCompat.from(appContext).cancelAll()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to cancel all notifications: ${e.message}")
        }
    }

    /**
     * Displays a system tray notification on the Android device.
     */
    fun showSystemNotification(
        context: Context,
        title: String,
        message: String,
        type: String,
        targetId: String = "",
        senderName: String = "",
        notificationIdKey: String = "",
        callType: String = "",
        callerUid: String = "",
        notificationDocId: String = ""
    ) {
        try {
            val appContext = context.applicationContext ?: context
            createNotificationChannels(appContext)

            val managerCompat = NotificationManagerCompat.from(appContext)
            if (!managerCompat.areNotificationsEnabled()) {
                Log.w(TAG, "Notification permission is not granted by user.")
                return
            }

            val safeType = type.trim().ifBlank { "system" }
            val safeTitle = title.trim().ifBlank { "Bondly" }
            val safeMessage = message.trim().ifBlank { "You have a new notification." }
            val safeTargetId = targetId.trim()
            val safeSenderName = senderName.trim()
            val channelId = resolveChannelId(safeType)
            val isCall = safeType.lowercase() in setOf("call", "voice_call", "video_call")
            val resolvedCallType = callType.trim().ifBlank {
                if (safeType.equals("video_call", ignoreCase = true)) "video" else "voice"
            }

            val intent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("notification_type", safeType)
                putExtra("target_id", safeTargetId)
                putExtra("sender_name", safeSenderName)
                putExtra("call_type", resolvedCallType)
                putExtra("caller_uid", callerUid.trim())
                putExtra("notification_doc_id", notificationDocId.trim())
            }

            val notificationId = if (isCall && safeTargetId.isNotBlank()) {
                callNotificationId(safeTargetId)
            } else {
                val idSeed = notificationIdKey.trim().ifBlank {
                    "${safeType}_${safeTargetId}_${safeTitle}_${System.currentTimeMillis()}"
                }
                ((idSeed.hashCode() and 0x7FFFFFFF) % 900_000) + 1_000
            }
            val requestCode = notificationId

            val pendingIntent = PendingIntent.getActivity(
                appContext,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val soundUri = try {
                RingtoneManager.getDefaultUri(
                    if (isCall) RingtoneManager.TYPE_RINGTONE
                    else RingtoneManager.TYPE_NOTIFICATION
                )
            } catch (_: Exception) {
                null
            }

            val builder = NotificationCompat.Builder(appContext, channelId)
                .setSmallIcon(R.drawable.ic_bondly_notification)
                .setContentTitle(safeTitle)
                .setContentText(safeMessage)
                .setStyle(NotificationCompat.BigTextStyle().bigText(safeMessage))
                .setAutoCancel(!isCall)
                .setContentIntent(pendingIntent)
                .setPriority(
                    when {
                        isCall -> NotificationCompat.PRIORITY_MAX
                        safeType in setOf("match_request", "admin_announcement", "chat", "message") ->
                            NotificationCompat.PRIORITY_HIGH
                        else -> NotificationCompat.PRIORITY_DEFAULT
                    }
                )

            if (soundUri != null) {
                builder.setSound(soundUri)
            }

            if (isCall) {
                builder.setCategory(NotificationCompat.CATEGORY_CALL)
                builder.setOngoing(true)
                builder.setTimeoutAfter(50_000L)

                if (safeTargetId.isNotBlank()) {
                    val answerIntent = Intent(appContext, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                        putExtra("notification_type", safeType)
                        putExtra("target_id", safeTargetId)
                        putExtra("sender_name", safeSenderName)
                        putExtra("call_action", "accept")
                        putExtra("call_type", resolvedCallType)
                        putExtra("caller_uid", callerUid.trim())
                        putExtra("notification_doc_id", notificationDocId.trim())
                    }
                    val answerPendingIntent = PendingIntent.getActivity(
                        appContext,
                        notificationId + 1,
                        answerIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )

                    val declineIntent = Intent(appContext, CallActionReceiver::class.java).apply {
                        action = CallActionReceiver.ACTION_DECLINE_CALL
                        putExtra(CallActionReceiver.EXTRA_CALL_ID, safeTargetId)
                        putExtra(CallActionReceiver.EXTRA_NOTIFICATION_DOC_ID, notificationDocId.trim())
                    }
                    val declinePendingIntent = PendingIntent.getBroadcast(
                        appContext,
                        notificationId + 2,
                        declineIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )

                    builder.addAction(
                        android.R.drawable.ic_menu_call,
                        "Answer",
                        answerPendingIntent
                    )
                    builder.addAction(
                        android.R.drawable.ic_menu_close_clear_cancel,
                        "Decline",
                        declinePendingIntent
                    )
                }
            } else if (safeType == "admin_announcement" || safeType == "chat" || safeType == "message") {
                builder.setCategory(NotificationCompat.CATEGORY_MESSAGE)
            }

            managerCompat.notify(notificationId, builder.build())
            Log.d(TAG, "System notification posted: '$safeTitle' [ID: $notificationId, Channel: $channelId]")
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException posting notification: ${e.message}")
        } catch (e: RuntimeException) {
            Log.e(TAG, "RuntimeException posting notification: ${e.message}", e)
        }
    }
}
