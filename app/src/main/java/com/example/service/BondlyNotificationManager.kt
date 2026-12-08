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
        notificationIdKey: String = ""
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
            val isCall = safeType in setOf("call", "voice_call", "video_call")

            val intent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("notification_type", safeType)
                putExtra("target_id", safeTargetId)
                putExtra("sender_name", safeSenderName)
            }

            val idSeed = notificationIdKey.trim().ifBlank {
                "${safeType}_${safeTargetId}_${safeTitle}_${System.currentTimeMillis()}"
            }
            val notificationId = ((idSeed.hashCode() and 0x7FFFFFFF) % 900_000) + 1_000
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
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .setPriority(
                    if (isCall || safeType in setOf("match_request", "admin_announcement")) {
                        NotificationCompat.PRIORITY_HIGH
                    } else {
                        NotificationCompat.PRIORITY_DEFAULT
                    }
                )

            if (soundUri != null) {
                builder.setSound(soundUri)
            }

            if (isCall) {
                builder.setCategory(NotificationCompat.CATEGORY_CALL)
                builder.setOngoing(true)
            } else if (safeType == "admin_announcement") {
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
