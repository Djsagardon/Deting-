package com.example.data.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot

/**
 * Sealed UI state for real-time conversation messages so UI can render
 * genuine loading, loaded, and permission/network error states without
 * ever showing fake delivery success.
 */
sealed class ChatMessagesState {
    data object Loading : ChatMessagesState()
    data class Loaded(val messages: List<ChatMessage>) : ChatMessagesState()
    data class Error(val message: String) : ChatMessagesState()
}

/**
 * Defensive parser for Firestore `matches/{matchId}/messages/{messageId}` documents.
 *
 * Prevents listener crashes or silent message drops when legacy or Cloud Function
 * messages omit `localTimestamp`, store numeric timestamps as Double/Int, or have
 * missing/null optional fields.
 */
object ChatMessageParser {

    fun fromSnapshot(snapshot: DocumentSnapshot?): ChatMessage? {
        if (snapshot == null || !snapshot.exists()) return null
        val data = snapshot.data ?: return null
        return fromMap(snapshot.id, data)
    }

    fun fromMap(docId: String, data: Map<String, Any?>): ChatMessage? {
        val senderId = (data["senderId"] as? String)?.trim().orEmpty()
        if (senderId.isBlank()) return null

        val matchId = (data["matchId"] as? String)?.trim().orEmpty()
        val id = (data["id"] as? String)?.trim()?.takeIf { it.isNotBlank() } ?: docId
        val text = (data["text"] as? String).orEmpty()
        val imageUrl = (data["imageUrl"] as? String).orEmpty()
        val deletedForEveryone = (data["deletedForEveryone"] as? Boolean) ?: false
        val deletedFor = (data["deletedFor"] as? List<*>)
            ?.mapNotNull { it as? String }
            ?.filter { it.isNotBlank() }
            ?: emptyList()

        val rawStatus = (data["status"] as? String)?.trim()?.lowercase().orEmpty()
        val status = when (rawStatus) {
            "sending", "sent", "delivered", "seen" -> rawStatus
            else -> "sent"
        }

        val createdAt = parseTimestamp(data["createdAt"])
        val deliveredAt = parseTimestamp(data["deliveredAt"])
        val seenAt = parseTimestamp(data["seenAt"])
        val deletedAt = parseTimestamp(data["deletedAt"])

        val localTs = parseMillis(data["localTimestamp"])
            ?: createdAt?.toDate()?.time
            ?: 0L

        return ChatMessage(
            id = id,
            matchId = matchId,
            senderId = senderId,
            text = text,
            imageUrl = imageUrl,
            status = status,
            deletedForEveryone = deletedForEveryone,
            deletedFor = deletedFor,
            localTimestamp = localTs,
            createdAt = createdAt,
            deliveredAt = deliveredAt,
            seenAt = seenAt,
            deletedAt = deletedAt
        )
    }

    fun effectiveTimestampMillis(msg: ChatMessage): Long {
        if (msg.localTimestamp > 0L) return msg.localTimestamp
        val serverMs = msg.createdAt?.toDate()?.time ?: 0L
        return serverMs
    }

    fun sortAndDeduplicate(messages: List<ChatMessage>, viewerUid: String): List<ChatMessage> {
        return messages
            .filter { msg -> viewerUid.isBlank() || !msg.deletedFor.contains(viewerUid) }
            .distinctBy { msg -> msg.id.ifBlank { "${msg.senderId}_${effectiveTimestampMillis(msg)}_${msg.text.hashCode()}" } }
            .sortedWith(
                compareBy<ChatMessage> { effectiveTimestampMillis(it) }
                    .thenBy { it.createdAt?.seconds ?: 0L }
                    .thenBy { it.createdAt?.nanoseconds ?: 0 }
                    .thenBy { it.id }
            )
    }

    fun previewTextForMatch(cleanText: String, cleanImage: String): String {
        val raw = if (cleanText.isNotEmpty()) cleanText else if (cleanImage.isNotEmpty()) "Photo" else ""
        return raw.replace("\n", " ").trim().take(200)
    }

    private fun parseTimestamp(raw: Any?): Timestamp? {
        return when (raw) {
            is Timestamp -> raw
            is java.util.Date -> Timestamp(raw)
            is Number -> {
                val ms = raw.toLong()
                if (ms > 0L) Timestamp(java.util.Date(ms)) else null
            }
            else -> null
        }
    }

    private fun parseMillis(raw: Any?): Long? {
        return when (raw) {
            is Number -> raw.toLong().takeIf { it > 0L }
            is Timestamp -> raw.toDate().time.takeIf { it > 0L }
            is java.util.Date -> raw.time.takeIf { it > 0L }
            is String -> raw.toLongOrNull()?.takeIf { it > 0L }
            else -> null
        }
    }
}
