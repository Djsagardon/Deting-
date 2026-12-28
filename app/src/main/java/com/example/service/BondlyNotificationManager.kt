package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import com.example.MainActivity
import com.example.R

object BondlyNotificationManager {

    private const val TAG = "BondlyNotifManager"
    private const val LEGACY_CHANNEL_CALLS = "bondly_calls_channel"

    const val CHANNEL_CALLS = "bondly_calls_v2_channel"
    const val CHANNEL_MISSED_CALLS = "bondly_missed_calls_channel"
    const val CHANNEL_MATCHES = "bondly_matches_channel"
    const val CHANNEL_MESSAGES = "bondly_messages_channel"
    const val CHANNEL_ANNOUNCEMENTS = "bondly_announcements_channel"
    // Matches Cloud Functions resolveChannelId() default channel for background FCM pushes
    const val CHANNEL_GENERAL = "bondly_general_channel"

    /**
     * Initializes all Android O+ notification channels idempotently.
     * Uses a ringtone-configured v2 call channel with USAGE_NOTIFICATION_RINGTONE
     * so incoming call notifications loop a real ringtone rather than a short chime.
     */
    fun createNotificationChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    ?: return

            try {
                notificationManager.deleteNotificationChannel(LEGACY_CHANNEL_CALLS)
            } catch (_: Exception) {}

            val ringtoneUri = try {
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            } catch (_: Exception) {
                null
            }
            val ringtoneAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()

            val callChannel = NotificationChannel(
                CHANNEL_CALLS,
                "Incoming Calls",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Urgent incoming voice and video calls on Mini Match"
                enableVibration(true)
                vibrationPattern = longArrayOf(0L, 800L, 600L, 800L, 600L)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                if (ringtoneUri != null) {
                    setSound(ringtoneUri, ringtoneAttrs)
                }
            }

            val missedCallChannel = NotificationChannel(
                CHANNEL_MISSED_CALLS,
                "Missed Calls",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Missed voice and video calls on Mini Match"
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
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
                description = "Official Mini Match announcements and account notifications"
                enableVibration(true)
            }

            notificationManager.createNotificationChannels(
                listOf(
                    callChannel,
                    missedCallChannel,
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
            "call", "voice_call", "video_call", "call_cancel" -> CHANNEL_CALLS
            "missed_call" -> CHANNEL_MISSED_CALLS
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
        IncomingCallRingtoneController.stop(cleanId)
        try {
            val appContext = context.applicationContext ?: context
            NotificationManagerCompat.from(appContext).cancel(callNotificationId(cleanId))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to cancel call notification for callId=$cleanId: ${e.message}")
        }
    }

    fun cancelAllNotifications(context: Context) {
        IncomingCallRingtoneController.stop()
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
        notificationDocId: String = "",
        recipientUid: String = ""
    ): Boolean {
        try {
            val appContext = context.applicationContext ?: context
            createNotificationChannels(appContext)

            val managerCompat = NotificationManagerCompat.from(appContext)
            if (!managerCompat.areNotificationsEnabled()) {
                Log.w(TAG, "Notification permission is not granted by user.")
                return false
            }

            val safeType = type.trim().ifBlank { "system" }
            val safeTitle = title.trim().ifBlank { "Mini Match" }
            val safeMessage = message.trim().ifBlank { "You have a new notification." }
            val safeTargetId = targetId.trim()
            val safeSenderName = senderName.trim()
            val channelId = resolveChannelId(safeType)
            val isCall = safeType.lowercase() in setOf("call", "voice_call", "video_call")
            val resolvedCallType = callType.trim().ifBlank {
                if (safeType.equals("video_call", ignoreCase = true)) "video" else "voice"
            }

            val notificationId = if (isCall && safeTargetId.isNotBlank()) {
                callNotificationId(safeTargetId)
            } else {
                val idSeed = notificationIdKey.trim().ifBlank {
                    "${safeType}_${safeTargetId}_${safeTitle}_${System.currentTimeMillis()}"
                }
                ((idSeed.hashCode() and 0x7FFFFFFF) % 900_000) + 1_000
            }

            val intent = Intent(appContext, MainActivity::class.java).apply {
                action = "com.example.bondly.OPEN_NOTIFICATION_$notificationId"
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("notification_type", safeType)
                putExtra("target_id", safeTargetId)
                putExtra("sender_name", safeSenderName)
                putExtra("call_type", resolvedCallType)
                putExtra("caller_uid", callerUid.trim())
                putExtra("notification_doc_id", notificationDocId.trim())
                putExtra("recipient_uid", recipientUid.trim())
            }

            val pendingIntent = PendingIntent.getActivity(
                appContext,
                notificationId,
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
                .setAutoCancel(!isCall)
                .setContentIntent(pendingIntent)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setPriority(
                    when {
                        isCall -> NotificationCompat.PRIORITY_MAX
                        safeType.lowercase() in setOf(
                            "match_request",
                            "match_accepted",
                            "match_rejected",
                            "missed_call",
                            "admin_announcement",
                            "chat",
                            "message",
                            "safety"
                        ) -> NotificationCompat.PRIORITY_HIGH
                        else -> NotificationCompat.PRIORITY_DEFAULT
                    }
                )

            if (soundUri != null) {
                builder.setSound(soundUri)
            }

            if (isCall) {
                builder.setCategory(NotificationCompat.CATEGORY_CALL)
                builder.setOngoing(true)
                builder.setTimeoutAfter(45_000L)

                if (safeTargetId.isNotBlank()) {
                    val answerIntent = Intent(appContext, MainActivity::class.java).apply {
                        action = "com.example.bondly.ANSWER_CALL_$safeTargetId"
                        flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                        putExtra("notification_type", safeType)
                        putExtra("target_id", safeTargetId)
                        putExtra("sender_name", safeSenderName)
                        putExtra("call_action", "accept")
                        putExtra("call_type", resolvedCallType)
                        putExtra("caller_uid", callerUid.trim())
                        putExtra("notification_doc_id", notificationDocId.trim())
                        putExtra("recipient_uid", recipientUid.trim())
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

                    val callerPerson = Person.Builder()
                        .setName(safeSenderName.ifBlank { safeTitle })
                        .setImportant(true)
                        .build()

                    builder.setStyle(
                        NotificationCompat.CallStyle.forIncomingCall(
                            callerPerson,
                            declinePendingIntent,
                            answerPendingIntent
                        )
                    )
                } else {
                    builder.setStyle(NotificationCompat.BigTextStyle().bigText(safeMessage))
                }
            } else {
                builder.setStyle(NotificationCompat.BigTextStyle().bigText(safeMessage))
                when (safeType.lowercase()) {
                    "missed_call" -> builder.setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
                    "admin_announcement", "chat", "message" -> builder.setCategory(NotificationCompat.CATEGORY_MESSAGE)
                }
            }

            val notification = builder.build()
            if (isCall) {
                notification.flags = notification.flags or Notification.FLAG_INSISTENT
            }

            managerCompat.notify(notificationId, notification)
            Log.d(TAG, "System notification posted: '$safeTitle' [ID: $notificationId, Channel: $channelId]")
            return true
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException posting notification: ${e.message}")
            return false
        } catch (e: RuntimeException) {
            Log.e(TAG, "RuntimeException posting notification: ${e.message}", e)
            return false
        }
    }
}
