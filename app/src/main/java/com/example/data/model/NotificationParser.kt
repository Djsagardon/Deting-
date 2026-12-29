package com.example.data.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import java.util.Date

/**
 * Resilient, backward-compatible parser for Firestore `notifications` documents.
 *
 * Safely handles:
 * - Current and legacy field names (`message`/`body`, `read`/`isRead`, `delivered`/`isDelivered`,
 *   `createdAt`/`timestamp`)
 * - Missing or explicitly null fields without producing Kotlin nullability crashes
 * - Timestamp coercion from Firestore [Timestamp], [Date], or epoch [Number] (seconds or millis)
 * - Authoritative document ID preservation so UI keys are always stable and unique
 */
object NotificationParser {

    fun fromSnapshot(snapshot: DocumentSnapshot?): NotificationItem? {
        if (snapshot == null || !snapshot.exists()) return null
        val raw = snapshot.getData(DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) ?: return null
        return fromMap(snapshot.id, raw)
    }

    fun fromMap(docId: String, raw: Map<String, Any?>): NotificationItem {
        val resolvedId = docId.trim().ifEmpty { coerceString(raw["id"]) }
        val userId = firstNonBlankString(raw, "userId", "recipientId", "uid")
        val type = firstNonBlankString(raw, "type", "notificationType").ifBlank { "system" }
        val title = firstNonBlankString(raw, "title", "heading")
        val message = firstNonBlankString(raw, "message", "body", "text", "content")
        val targetId = firstNonBlankString(raw, "targetId", "senderId", "relatedId")
        val senderName = firstNonBlankString(raw, "senderName", "fromName")
        val senderPhotoUrl = firstNonBlankString(raw, "senderPhotoUrl", "photoUrl", "avatarUrl")
        val actionStatus = firstNonBlankString(raw, "actionStatus", "status")
        val read = coerceBooleanNullable(raw["read"])
            ?: coerceBooleanNullable(raw["isRead"])
            ?: false
        val deliveryStatus = firstNonBlankString(raw, "deliveryStatus").ifBlank {
            if (read) "read" else "saved"
        }
        val delivered = coerceBooleanNullable(raw["delivered"])
            ?: coerceBooleanNullable(raw["isDelivered"])
            ?: (deliveryStatus == "delivered" || deliveryStatus == "read" || read)
        val pushDispatched = coerceBooleanNullable(raw["pushDispatched"]) ?: false

        val neverExpires = coerceBooleanNullable(raw["neverExpires"])
            ?: (type.equals("match", ignoreCase = true) || type.equals("match_accepted", ignoreCase = true))
        val expiresAt = coerceTimestamp(raw["expiresAt"])

        val createdAt = coerceTimestamp(raw["createdAt"])
            ?: coerceTimestamp(raw["timestamp"])
        val deliveredAt = coerceTimestamp(raw["deliveredAt"])
        val readAt = coerceTimestamp(raw["readAt"])

        return NotificationItem(
            id = resolvedId,
            userId = userId,
            title = title,
            message = message,
            type = type,
            targetId = targetId,
            senderName = senderName,
            senderPhotoUrl = senderPhotoUrl,
            actionStatus = actionStatus,
            read = read,
            delivered = delivered,
            pushDispatched = pushDispatched,
            deliveryStatus = deliveryStatus,
            neverExpires = neverExpires,
            expiresAt = expiresAt,
            createdAt = createdAt,
            deliveredAt = deliveredAt,
            readAt = readAt
        )
    }

    internal fun firstNonBlankString(raw: Map<String, Any?>, vararg keys: String): String {
        for (key in keys) {
            val value = coerceString(raw[key])
            if (value.isNotBlank()) return value
        }
        return ""
    }

    internal fun coerceString(value: Any?): String {
        return when (value) {
            null -> ""
            is String -> value.trim()
            is Number, is Boolean -> value.toString().trim()
            else -> ""
        }
    }

    internal fun coerceBooleanNullable(value: Any?): Boolean? {
        return when (value) {
            is Boolean -> value
            is String -> when (value.trim().lowercase()) {
                "true", "1", "yes" -> true
                "false", "0", "no" -> false
                else -> null
            }
            is Number -> value.toInt() != 0
            else -> null
        }
    }

    internal fun coerceInt(value: Any?, default: Int = 0): Int {
        return when (value) {
            is Number -> value.toInt()
            is String -> value.trim().toIntOrNull() ?: default
            else -> default
        }
    }

    internal fun coerceTimestamp(value: Any?): Timestamp? {
        return when (value) {
            is Timestamp -> value
            is Date -> Timestamp(value)
            is Number -> {
                val epoch = value.toLong()
                when {
                    epoch <= 0L -> null
                    epoch > 10_000_000_000L -> Timestamp(Date(epoch))
                    else -> Timestamp(epoch, 0)
                }
            }
            is Map<*, *> -> {
                val seconds = (value["seconds"] as? Number)?.toLong()
                    ?: (value["_seconds"] as? Number)?.toLong()
                    ?: return null
                val nanos = (value["nanoseconds"] as? Number)?.toInt()
                    ?: (value["_nanoseconds"] as? Number)?.toInt()
                    ?: 0
                if (seconds > 0L) Timestamp(seconds, nanos.coerceIn(0, 999_999_999)) else null
            }
            else -> null
        }
    }
}

/**
 * Resilient, backward-compatible parser for Firestore `match_requests` documents.
 */
object MatchRequestParser {

    fun fromSnapshot(snapshot: DocumentSnapshot?): MatchRequest? {
        if (snapshot == null || !snapshot.exists()) return null
        val raw = snapshot.data ?: return null
        return fromMap(snapshot.id, raw)
    }

    fun fromMap(docId: String, raw: Map<String, Any?>): MatchRequest {
        val resolvedId = docId.trim().ifEmpty { NotificationParser.coerceString(raw["id"]) }
        return MatchRequest(
            id = resolvedId,
            senderId = NotificationParser.firstNonBlankString(raw, "senderId", "fromUserId"),
            receiverId = NotificationParser.firstNonBlankString(raw, "receiverId", "toUserId"),
            senderName = NotificationParser.firstNonBlankString(raw, "senderName", "fromName"),
            senderPhotoUrl = NotificationParser.firstNonBlankString(raw, "senderPhotoUrl", "photoUrl"),
            senderAge = NotificationParser.coerceInt(raw["senderAge"], 0).coerceAtLeast(0),
            senderCity = NotificationParser.firstNonBlankString(raw, "senderCity", "city"),
            senderBio = NotificationParser.firstNonBlankString(raw, "senderBio", "bio"),
            status = NotificationParser.firstNonBlankString(raw, "status").ifBlank { "pending" },
            createdAt = NotificationParser.coerceTimestamp(raw["createdAt"])
                ?: NotificationParser.coerceTimestamp(raw["timestamp"]),
            updatedAt = NotificationParser.coerceTimestamp(raw["updatedAt"])
        )
    }
}
