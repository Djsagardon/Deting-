package com.example.util

import com.example.data.model.NotificationItem
import com.google.firebase.Timestamp
import java.util.Date

/**
 * Centralized lifecycle policy for Bondly notifications:
 *
 * 1. Ordinary notifications (welcome, system, admin announcements, safety, chat, call,
 *    rejected match alerts, resolved request logs) expire 48 hours after creation.
 * 2. Successful match notifications (`match`, `match_accepted`) NEVER expire (`neverExpires = true`).
 * 3. Pending match requests (`match_request` with `actionStatus == "pending"` or blank) NEVER
 *    auto-expire and remain governed strictly by their Accept / Reject lifecycle.
 * 4. Welcome notification for brand-new accounts uses deterministic ID `welcome_{uid}` and exact
 *    brand copy so it is delivered at most once per account.
 */
object NotificationExpirationPolicy {

    const val EXPIRATION_HOURS: Long = 48L
    const val EXPIRATION_DURATION_MS: Long = EXPIRATION_HOURS * 60L * 60L * 1000L

    const val WELCOME_TYPE: String = "welcome"
    const val WELCOME_TITLE: String = "Welcome to Mini Match!"
    const val WELCOME_MESSAGE: String =
        "Welcome to Mini Match! Your journey starts here. Complete your profile and discover new connections."

    private val PERMANENT_MATCH_TYPES: Set<String> = setOf("match", "match_accepted")

    fun welcomeNotificationId(uid: String): String = "welcome_${uid.trim()}"

    /**
     * Returns true when a notification must NEVER expire automatically:
     * - Successful match notifications (`match`, `match_accepted`)
     * - Explicitly flagged `neverExpires == true`
     * - Pending match requests awaiting Accept/Reject action
     */
    fun isProtectedFromExpiration(
        type: String,
        actionStatus: String = "",
        neverExpires: Boolean = false
    ): Boolean {
        if (neverExpires) return true
        val normalizedType = type.trim().lowercase()
        if (normalizedType in PERMANENT_MATCH_TYPES) return true
        if (normalizedType == "match_request") {
            val normalizedAction = actionStatus.trim().lowercase()
            if (normalizedAction.isEmpty() || normalizedAction == "pending") {
                return true
            }
        }
        return false
    }

    /**
     * Returns true specifically for permanent match notifications that must never expire.
     */
    fun isPermanentMatchNotification(type: String): Boolean {
        return type.trim().lowercase() in PERMANENT_MATCH_TYPES
    }

    /**
     * Computes the `expiresAt` Timestamp for a newly created notification.
     * Returns `null` for protected notifications so neither client cleanup nor an optional
     * Firestore TTL policy on `expiresAt` will ever delete them.
     */
    fun computeExpiresAt(
        type: String,
        actionStatus: String = "",
        createdAtMillis: Long = System.currentTimeMillis(),
        neverExpires: Boolean = false
    ): Timestamp? {
        if (isProtectedFromExpiration(type, actionStatus, neverExpires)) {
            return null
        }
        return Timestamp(Date(createdAtMillis + EXPIRATION_DURATION_MS))
    }

    /**
     * Evaluates whether a notification has expired at [nowMillis].
     * Handles both modern documents (with `expiresAt`) and legacy documents (fallback to `createdAt + 48h`).
     */
    fun isExpired(
        item: NotificationItem,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        if (isProtectedFromExpiration(item.type, item.actionStatus, item.neverExpires)) {
            return false
        }
        val explicitExpiry = item.expiresAt?.toDate()?.time
        if (explicitExpiry != null) {
            return nowMillis >= explicitExpiry
        }
        val createdMillis = item.createdAt?.toDate()?.time ?: return false
        return nowMillis >= (createdMillis + EXPIRATION_DURATION_MS)
    }

    /**
     * Returns true only when it is safe for the notification owner's client to delete the
     * expired notification document from `/users/{uid}/notifications/{id}`.
     */
    fun shouldAutoCleanup(
        item: NotificationItem,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        if (item.id.isBlank()) return false
        if (isProtectedFromExpiration(item.type, item.actionStatus, item.neverExpires)) return false
        return isExpired(item, nowMillis)
    }

    /**
     * Filters a notification list to active (non-expired) notifications while preserving order.
     */
    fun filterActive(
        items: List<NotificationItem>,
        nowMillis: Long = System.currentTimeMillis()
    ): List<NotificationItem> {
        return items.filterNot { isExpired(it, nowMillis) }
    }
}
