package com.example.util

/**
 * Pure, testable presence policy used across UI models, heartbeat loops, and call initiation.
 *
 * Strictly enforces:
 * - An old FCM token or null/missing/zero `lastActiveAt` timestamp is NEVER proof of online status.
 * - Online status expires automatically after [ONLINE_EXPIRY_MS] without a fresh server-timestamped heartbeat.
 * - Extreme future clock skew (> [MAX_FUTURE_SKEW_MS]) is rejected to prevent stuck online state.
 */
object PresencePolicy {
    /** Client sends a foreground heartbeat every 30 seconds while actively open. */
    const val HEARTBEAT_INTERVAL_MS = 30_000L

    /** Recipient is considered offline if last server heartbeat is older than 75 seconds (2.5x interval). */
    const val ONLINE_EXPIRY_MS = 75_000L

    /** Reject implausible future timestamps caused by clock skew beyond 5 minutes. */
    const val MAX_FUTURE_SKEW_MS = 300_000L

    /** Deduplication bucket for offline call-attempt notifications (1 minute). */
    const val OFFLINE_CALL_DEDUP_WINDOW_MS = 60_000L

    /** Maximum age of an unanswered ringing call session before automatic missed cleanup. */
    const val RINGING_CALL_EXPIRY_MS = 75_000L

    /** Maximum age of an active/accepted call session before considered orphaned in busy checks. */
    const val ORPHANED_ACTIVE_CALL_EXPIRY_MS = 2L * 60L * 60L * 1000L

    /**
     * Evaluates whether a user is genuinely online based on their explicit `isOnline` flag
     * and the age of their last heartbeat timestamp.
     */
    fun isActuallyOnline(
        isOnline: Boolean,
        lastActiveAtMs: Long?,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!isOnline) return false
        if (lastActiveAtMs == null || lastActiveAtMs <= 0L) return false
        val ageMs = nowMs - lastActiveAtMs
        if (ageMs < -MAX_FUTURE_SKEW_MS) return false
        return ageMs < ONLINE_EXPIRY_MS
    }

    /**
     * Returns whether a ringing call doc is stale and should be cleaned up as missed.
     */
    fun isRingingCallExpired(createdAtMs: Long?, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (createdAtMs == null || createdAtMs <= 0L) return false
        return (nowMs - createdAtMs) > RINGING_CALL_EXPIRY_MS
    }

    /**
     * Returns whether an active/accepted call doc is orphaned (abrupt crash/disconnect)
     * and should not permanently block future calls as "busy".
     */
    fun isActiveCallOrphaned(
        referenceAtMs: Long?,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (referenceAtMs == null || referenceAtMs <= 0L) return false
        return (nowMs - referenceAtMs) > ORPHANED_ACTIVE_CALL_EXPIRY_MS
    }

    /**
     * Deterministic notification ID for offline call attempts within a 60-second window,
     * preventing duplicate missed-call spam if the caller taps repeatedly.
     */
    fun offlineCallNotificationId(
        callerUid: String,
        receiverUid: String,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val bucket = (nowMs / OFFLINE_CALL_DEDUP_WINDOW_MS).coerceAtLeast(0L)
        return "offline_call_${callerUid.trim()}_${receiverUid.trim()}_$bucket"
    }

    /**
     * Exact user-facing Bengali message shown when attempting to call an offline recipient.
     */
    fun offlineCallBengaliMessage(recipientName: String): String {
        val cleanName = recipientName.trim().ifBlank { "এই ইউজার" }
        return "$cleanName এখন অনলাইনে নেই। তাই এই মুহূর্তে কল করা যাচ্ছে না।"
    }
}

/**
 * Thrown by call initiation when the target user is currently offline (or their heartbeat expired).
 */
class RecipientOfflineException(
    val recipientName: String,
    message: String = PresencePolicy.offlineCallBengaliMessage(recipientName)
) : Exception(message)
