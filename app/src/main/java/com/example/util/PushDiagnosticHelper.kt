package com.example.util

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.service.BondlyNotificationManager
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class TokenRegistrationStatus(val label: String) {
    LOADING("Checking..."),
    MATCHES_SERVER("Registered for this device"),
    LOCAL_ONLY_SYNCED("Synced locally (not found on profile)"),
    MISMATCH("Token differs from last synced"),
    NOT_REGISTERED("Not registered yet"),
    UNAVAILABLE("Token unavailable")
}

data class ChannelDiagnostic(
    val channelId: String,
    val label: String,
    val statusLabel: String,
    val isHealthy: Boolean
)

data class BackgroundRestrictionDiagnostic(
    val isBackgroundRestricted: Boolean?,
    val isIgnoringBatteryOptimizations: Boolean?,
    val standbyBucketLabel: String
)

/**
 * Privacy-safe read-only helpers for inspecting FCM push registration and device state
 * without ever logging, returning, or displaying raw FCM tokens or Firebase UIDs.
 */
object PushDiagnosticHelper {

    const val TOKEN_FINGERPRINT_LENGTH = 12

    /**
     * Returns the first 12 lowercase hex characters of SHA-256(token.trim()) as UTF-8,
     * matching scripts/fcm-dispatcher.js `computeTokenFingerprint()`.
     */
    fun computeTokenFingerprint(token: String?): String {
        val clean = token?.trim().orEmpty()
        if (clean.isEmpty()) return ""
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(clean.toByteArray(Charsets.UTF_8))
            buildString(digest.size * 2) {
                for (byte in digest) {
                    val v = byte.toInt() and 0xFF
                    append("0123456789abcdef"[v ushr 4])
                    append("0123456789abcdef"[v and 0x0F])
                }
            }.take(TOKEN_FINGERPRINT_LENGTH)
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * Classifies the current device's token registration status using fingerprints only.
     */
    fun evaluateRegistrationStatus(
        deviceTokenFingerprint: String,
        lastSyncedTokenFingerprint: String,
        registeredFingerprints: Set<String>
    ): TokenRegistrationStatus {
        val deviceFp = deviceTokenFingerprint.trim()
        val lastFp = lastSyncedTokenFingerprint.trim()
        if (deviceFp.isEmpty()) return TokenRegistrationStatus.UNAVAILABLE
        if (registeredFingerprints.contains(deviceFp)) return TokenRegistrationStatus.MATCHES_SERVER
        if (lastFp.isNotEmpty() && lastFp != deviceFp) return TokenRegistrationStatus.MISMATCH
        if (lastFp == deviceFp) return TokenRegistrationStatus.LOCAL_ONLY_SYNCED
        return TokenRegistrationStatus.NOT_REGISTERED
    }

    fun isPostNotificationsGranted(context: Context): Boolean {
        val appContext = context.applicationContext ?: context
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(appContext).areNotificationsEnabled()
        }
    }

    fun formatPlayServicesStatus(connectionResultCode: Int): String {
        return when (connectionResultCode) {
            ConnectionResult.SUCCESS -> "Available"
            ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED -> "Update required"
            ConnectionResult.SERVICE_DISABLED -> "Disabled"
            ConnectionResult.SERVICE_MISSING -> "Missing"
            ConnectionResult.SERVICE_UPDATING -> "Updating"
            ConnectionResult.SERVICE_INVALID -> "Invalid"
            else -> "Unavailable (code $connectionResultCode)"
        }
    }

    fun getPlayServicesStatus(context: Context): Pair<Boolean, String> {
        val appContext = context.applicationContext ?: context
        return try {
            val code = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(appContext)
            (code == ConnectionResult.SUCCESS) to formatPlayServicesStatus(code)
        } catch (_: Exception) {
            false to "Check failed"
        }
    }

    fun classifyChannelImportance(
        importance: Int,
        exists: Boolean,
        appNotificationsEnabled: Boolean
    ): Pair<Boolean, String> {
        if (!appNotificationsEnabled) return false to "App notifications off"
        if (!exists) return false to "Not created"
        return when {
            importance == NotificationManager.IMPORTANCE_NONE -> false to "Blocked"
            importance <= NotificationManager.IMPORTANCE_LOW -> false to "Low / silent"
            importance == NotificationManager.IMPORTANCE_DEFAULT -> true to "Default"
            importance >= NotificationManager.IMPORTANCE_HIGH -> true to "High"
            else -> false to "Unknown"
        }
    }

    fun getChannelDiagnostics(context: Context): List<ChannelDiagnostic> {
        val appContext = context.applicationContext ?: context
        val appEnabled = try {
            NotificationManagerCompat.from(appContext).areNotificationsEnabled()
        } catch (_: Exception) {
            false
        }
        val channels = listOf(
            BondlyNotificationManager.CHANNEL_MESSAGES to "Chat Messages",
            BondlyNotificationManager.CHANNEL_CALLS to "Incoming Calls",
            BondlyNotificationManager.CHANNEL_MISSED_CALLS to "Missed Calls",
            BondlyNotificationManager.CHANNEL_MATCHES to "Matches & Requests",
            BondlyNotificationManager.CHANNEL_ANNOUNCEMENTS to "Announcements",
            BondlyNotificationManager.CHANNEL_GENERAL to "General Updates"
        )
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            val label = if (appEnabled) "Enabled" else "Blocked"
            return channels.map { (id, name) -> ChannelDiagnostic(id, name, label, appEnabled) }
        }
        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        return channels.map { (id, name) ->
            val ch = try {
                manager?.getNotificationChannel(id)
            } catch (_: Exception) {
                null
            }
            val (healthy, status) = classifyChannelImportance(
                importance = ch?.importance ?: NotificationManager.IMPORTANCE_NONE,
                exists = ch != null,
                appNotificationsEnabled = appEnabled
            )
            ChannelDiagnostic(
                channelId = id,
                label = name,
                statusLabel = status,
                isHealthy = healthy
            )
        }
    }

    fun formatStandbyBucket(bucket: Int): String {
        return when (bucket) {
            5 -> "Exempted"
            UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "Active"
            UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "Working set"
            UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "Frequent"
            UsageStatsManager.STANDBY_BUCKET_RARE -> "Rare"
            UsageStatsManager.STANDBY_BUCKET_RESTRICTED -> "Restricted"
            else -> "Unknown"
        }
    }

    fun getBackgroundRestrictionDiagnostic(context: Context): BackgroundRestrictionDiagnostic {
        val appContext = context.applicationContext ?: context
        val isRestricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                am?.isBackgroundRestricted
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        val ignoringBattery = try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(appContext.packageName)
        } catch (_: Exception) {
            null
        }
        val standbyLabel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val usm = appContext.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                usm?.let { formatStandbyBucket(it.appStandbyBucket) } ?: "Unavailable"
            } catch (_: Exception) {
                "Unavailable"
            }
        } else {
            "Not applicable"
        }
        return BackgroundRestrictionDiagnostic(
            isBackgroundRestricted = isRestricted,
            isIgnoringBatteryOptimizations = ignoringBattery,
            standbyBucketLabel = standbyLabel
        )
    }

    fun formatTimestamp(timestampMs: Long): String {
        if (timestampMs <= 0L) return "Not recorded yet"
        return try {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(timestampMs))
        } catch (_: Exception) {
            "Unavailable"
        }
    }
}
