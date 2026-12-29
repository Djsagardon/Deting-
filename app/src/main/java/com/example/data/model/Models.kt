package com.example.data.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.Exclude
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@IgnoreExtraProperties
data class UserProfile(
    val userId: String = "",
    val memberId: String = "",
    val publicUserId: String = "",
    val displayName: String = "",
    val dob: String = "",
    val age: Int = 0,
    val bio: String = "",
    val gender: String = "",
    val interests: List<String> = emptyList(),
    val city: String = "",
    val state: String = "",
    val maskedMobileNumber: String = "",
    val isMobileVerified: Boolean = false,
    val mobileConfirmationStatus: String = "unconfirmed", // "unconfirmed", "in_app_confirmed", "verified"
    val profilePhotoUrls: List<String> = emptyList(),
    val primaryPhotoUrl: String = "",
    val primaryPhotoIndex: Int = 0,
    val totalPhotoCount: Int = 0,
    val datingPreference: String = "Everyone",
    val rulesAccepted: Boolean = false,
    val profileCompleted: Boolean = false,
    val verificationStatus: String = "unverified",
    val faceVerificationStatus: String = "not_started", // "not_started", "consent_given", "selfie_checked_client", "failed_retryable", "manual_review_requested", "verified"
    val faceVerificationMethod: String = "",
    val faceVerificationReason: String = "",
    val faceVerificationAttempts: Int = 0,
    val faceVerificationConsentAt: Timestamp? = null,
    val faceVerificationUpdatedAt: Timestamp? = null,
    val accountStatus: String = "active", // "active", "suspended", "banned"
    val chatRestrictedUntil: Timestamp? = null,
    val chatRestrictionReason: String = "",
    val allowCallsFrom: String = "matches",
    val showOnlineStatus: Boolean = true,
    val isOnline: Boolean = false,
    val isPremium: Boolean = false,
    val userLevel: Int = 1,
    val activeDaysCount: Int = 1,
    val lastActiveDate: String = "",
    val role: String = "user", // "user" or "admin"
    val welcomeNotificationSent: Boolean = false,
    val fcmTokens: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
    @ServerTimestamp val lastActiveAt: Timestamp? = null
) {
    @get:Exclude val isAdmin: Boolean get() = role == "admin"
    @get:Exclude val isExclusiveAccount: Boolean get() = role == "admin"
    @get:Exclude val effectiveMemberId: String get() = when {
        memberId.isNotBlank() -> memberId
        publicUserId.isNotBlank() -> publicUserId
        else -> ""
    }
    @get:Exclude val isCurrentlyOnline: Boolean get() = isOnline && (lastActiveAt == null || (System.currentTimeMillis() - lastActiveAt.toDate().time) < 90_000L)
    fun isVisibleOnlineTo(viewerIsAdmin: Boolean = false): Boolean {
        if (!viewerIsAdmin && !showOnlineStatus) return false
        return isCurrentlyOnline
    }
    @get:Exclude val effectivePrimaryPhotoUrl: String get() = when {
        primaryPhotoUrl.isNotBlank() && (profilePhotoUrls.isEmpty() || profilePhotoUrls.contains(primaryPhotoUrl)) -> primaryPhotoUrl
        profilePhotoUrls.isNotEmpty() -> profilePhotoUrls.first()
        else -> ""
    }
    @get:Exclude val mobileNumber: String get() = maskedMobileNumber
}

sealed class UserProfileState {
    data object Loading : UserProfileState()
    data object NotFound : UserProfileState()
    data class Incomplete(val profile: UserProfile) : UserProfileState()
    data class Loaded(val profile: UserProfile) : UserProfileState()
    data class Error(val message: String) : UserProfileState()
}

@IgnoreExtraProperties
data class ChatMessage(
    val id: String = "",
    val matchId: String = "",
    val senderId: String = "",
    val text: String = "",
    val imageUrl: String = "",
    val status: String = "sent", // "sending", "sent", "delivered", "seen"
    val deletedForEveryone: Boolean = false,
    val deletedFor: List<String> = emptyList(),
    val localTimestamp: Long = System.currentTimeMillis(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val deliveredAt: Timestamp? = null,
    @ServerTimestamp val seenAt: Timestamp? = null,
    @ServerTimestamp val deletedAt: Timestamp? = null
)

@IgnoreExtraProperties
data class CallSession(
    val callId: String = "",
    val callerUid: String = "",
    val receiverUid: String = "",
    val callerName: String = "",
    val callerPhotoUrl: String = "",
    val receiverName: String = "",
    val receiverPhotoUrl: String = "",
    val channelName: String = "",
    val callType: String = "voice", // "voice" or "video"
    val status: String = "ringing", // "ringing", "accepted", "rejected", "ended", "busy", "timeout", "failed"
    val offer: Map<String, String>? = null, // type: "offer", sdp: "..."
    val answer: Map<String, String>? = null, // type: "answer", sdp: "..."
    val durationSeconds: Int = 0,
    val callConnected: Boolean = false,
    val quotaConsumed: Boolean = false,
    val quotaConsumedDateKey: String = "",
    val callerMicEnabled: Boolean = true,
    val callerCameraEnabled: Boolean = true,
    val receiverMicEnabled: Boolean = true,
    val receiverCameraEnabled: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val acceptedAt: Timestamp? = null,
    @ServerTimestamp val connectedAt: Timestamp? = null,
    @ServerTimestamp val endedAt: Timestamp? = null
) {
    @get:Exclude val startedAt: Timestamp? get() = createdAt
}

@IgnoreExtraProperties
data class IceCandidateModel(
    val id: String = "",
    val sdpMid: String = "",
    val sdpMLineIndex: Int = 0,
    val sdp: String = "",
    val serverUrl: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@IgnoreExtraProperties
data class Match(
    val id: String = "",
    val user1Id: String = "",
    val user2Id: String = "",
    val user1Name: String = "",
    val user2Name: String = "",
    val user1Photo: String = "",
    val user2Photo: String = "",
    val user1MemberId: String = "",
    val user2MemberId: String = "",
    val users: List<String> = emptyList(),
    val lastMessage: String = "",
    val lastMessageSenderId: String = "",
    val lastMessageTimestamp: Timestamp? = null,
    val unreadCounts: Map<String, Int> = emptyMap(),
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    fun unreadCountFor(uid: String): Int = (unreadCounts[uid] ?: 0).coerceAtLeast(0)

    fun partnerId(myUid: String): String {
        return when {
            user1Id == myUid && user2Id.isNotBlank() -> user2Id
            user2Id == myUid && user1Id.isNotBlank() -> user1Id
            else -> users.firstOrNull { it.isNotBlank() && it != myUid }.orEmpty()
        }
    }

    fun partnerName(myUid: String): String {
        return when {
            user1Id == myUid -> user2Name
            user2Id == myUid -> user1Name
            else -> user2Name.ifBlank { user1Name }
        }
    }

    fun partnerPhoto(myUid: String): String {
        return when {
            user1Id == myUid -> user2Photo
            user2Id == myUid -> user1Photo
            else -> user2Photo.ifBlank { user1Photo }
        }
    }

    fun partnerMemberId(myUid: String): String {
        return when {
            user1Id == myUid -> user2MemberId
            user2Id == myUid -> user1MemberId
            else -> user2MemberId.ifBlank { user1MemberId }
        }
    }

    fun hasRealMessage(): Boolean {
        return lastMessage.isNotBlank() &&
            lastMessageSenderId.isNotBlank() &&
            lastMessageSenderId != "system" &&
            lastMessage != "It's a match! Say hello 🎉" &&
            lastMessage != "Start a conversation"
    }

    fun sortTimestampMillis(): Long {
        val msgMillis = lastMessageTimestamp?.toDate()?.time ?: 0L
        val createdMillis = createdAt?.toDate()?.time ?: 0L
        return maxOf(msgMillis, createdMillis)
    }
}

sealed class MatchesUiState {
    data object Loading : MatchesUiState()
    data class Loaded(val matches: List<Match>) : MatchesUiState()
    data class Error(val message: String) : MatchesUiState()
}

@IgnoreExtraProperties
data class MatchRequest(
    val id: String = "",
    val senderId: String = "",
    val receiverId: String = "",
    val senderName: String = "",
    val senderPhotoUrl: String = "",
    val senderAge: Int = 0,
    val senderCity: String = "",
    val senderBio: String = "",
    val status: String = "pending", // "pending", "accepted", "rejected"
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@IgnoreExtraProperties
data class Like(
    val id: String = "",
    val fromUserId: String = "",
    val toUserId: String = "",
    val type: String = "like",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@IgnoreExtraProperties
data class Rejection(
    val id: String = "",
    val rejectorUid: String = "",
    val rejectedUid: String = "",
    @ServerTimestamp val rejectedAt: Timestamp? = null,
    val expiresAt: Timestamp? = null
)

@IgnoreExtraProperties
data class Block(
    val id: String = "",
    val blockerUid: String = "",
    val blockedUid: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@IgnoreExtraProperties
data class Report(
    val id: String = "",
    val reporterUid: String = "",
    val reportedUid: String = "",
    val reportedName: String = "",
    val reportedPhotoUrl: String = "",
    val reportedPublicId: String = "",
    val reason: String = "",
    val reasons: List<String> = emptyList(),
    val details: String = "",
    val status: String = "pending", // "pending", "under_review", "resolved", "dismissed"
    val adminNotes: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    @get:Exclude val reportId: String get() = id
}

@IgnoreExtraProperties
data class ContactProtectionReport(
    val id: String = "",
    val senderUid: String = "",
    val recipientUid: String = "",
    val matchId: String = "",
    val category: String = "phone_number", // "phone_number", "social_media", "hashtag", "external_contact", "abusive_language", "harassment", "threat_or_coercion", "hate_speech", "sexual_harassment"
    val severity: String = "MEDIUM", // "LOW", "MEDIUM", "HIGH"
    val detectionReason: String = "",
    val matchedPatternType: String = "",
    val confidence: String = "HIGH", // "MEDIUM", "HIGH"
    val confidenceScore: Int = 0,
    val redactedPreview: String = "",
    val violationCount: Int = 1,
    val priority: String = "normal", // "normal", "escalated"
    val status: String = "pending", // "pending", "under_review", "approved", "rejected", "warned", "temp_restricted", "suspended"
    val actionTaken: String = "none", // "none", "approved", "rejected", "warning", "temporary_restriction", "suspended"
    val moderatorUid: String = "",
    val moderatorNotes: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
    val reviewedAt: Timestamp? = null
)

@IgnoreExtraProperties
data class NotificationItem(
    val id: String = "",
    val userId: String = "",
    val title: String = "",
    val message: String = "",
    val type: String = "system", // "welcome", "match", "match_request", "match_accepted", "match_rejected", "chat", "call", "admin_announcement", "safety"
    val targetId: String = "",
    val senderName: String = "",
    val senderPhotoUrl: String = "",
    val actionStatus: String = "", // "", "pending", "accepted", "rejected"
    val read: Boolean = false,
    val delivered: Boolean = false,
    val pushDispatched: Boolean = false,
    val deliveryStatus: String = "saved", // "saved", "queued", "delivered", "read"
    val neverExpires: Boolean = false,
    val expiresAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val deliveredAt: Timestamp? = null,
    @ServerTimestamp val readAt: Timestamp? = null
) {
    @get:Exclude val isRead: Boolean get() = read
    @get:Exclude val isDelivered: Boolean get() = delivered || deliveryStatus == "delivered" || read
    @get:Exclude val timestamp: Timestamp? get() = createdAt
    @get:Exclude val body: String get() = message
}

data class AdminMessageDeliveryReport(
    val isSuccess: Boolean,
    val messageId: String = "",
    val isSavedInDatabase: Boolean = false,
    val registeredDeviceCount: Int = 0,
    val deliveryStatus: String = "saved",
    val statusSummary: String = "",
    val errorMessage: String? = null
)

@IgnoreExtraProperties
data class PublicUserIndex(
    val memberId: String = "",
    val publicUserId: String = "",
    val userId: String = "",
    val displayName: String = "",
    val city: String = "",
    val state: String = "",
    val bio: String = "",
    val interests: List<String> = emptyList(),
    val gender: String = "",
    val age: Int = 0,
    val photoUrl: String = "",
    val isOnline: Boolean = false,
    val lastActiveAt: Timestamp? = null
) {
    @get:Exclude val displayMemberId: String get() = when {
        memberId.isNotBlank() -> memberId
        publicUserId.isNotBlank() -> publicUserId
        else -> ""
    }
    @get:Exclude val isCurrentlyOnline: Boolean get() = isOnline && (lastActiveAt == null || (System.currentTimeMillis() - lastActiveAt.toDate().time) < 120_000L)
}

@IgnoreExtraProperties
data class UserSession(
    val sessionId: String = "",
    val userId: String = "",
    val userGender: String = "",
    val startedAt: Timestamp? = null,
    val endedAt: Timestamp? = null,
    val durationSeconds: Long = 0,
    val dateString: String = ""
)

@IgnoreExtraProperties
data class AdminAuditLog(
    val logId: String = "",
    val adminUid: String = "",
    val adminEmail: String = "",
    val action: String = "",
    val targetUserId: String = "",
    val details: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

data class DailyUsageQuota(
    val dateKey: String = "",
    val messagesSent: Int = 0,
    val dailyMessageLimit: Int = 20,
    val connectedCallsCount: Int = 0,
    val dailyCallLimit: Int = 1,
    val discoverImpressionsCount: Int = 0,
    val dailyDiscoverLimit: Int = 10,
    val countedCallIds: List<String> = emptyList(),
    val isUnlimited: Boolean = false
) {
    val remainingMessages: Int
        get() = if (isUnlimited) Int.MAX_VALUE else (dailyMessageLimit - messagesSent).coerceAtLeast(0)
    val remainingCalls: Int
        get() = if (isUnlimited) Int.MAX_VALUE else (dailyCallLimit - connectedCallsCount).coerceAtLeast(0)
    val remainingDiscoverImpressions: Int
        get() = if (isUnlimited) Int.MAX_VALUE else (dailyDiscoverLimit - discoverImpressionsCount).coerceAtLeast(0)
}

data class DiscoverBatchResult(
    val profiles: List<UserProfile> = emptyList(),
    val remainingDailyImpressions: Int = 10,
    val dailyLimit: Int = 10,
    val usedToday: Int = 0,
    val limitReached: Boolean = false,
    val dateKey: String = "",
    val isUnlimited: Boolean = false,
    val message: String = ""
)

data class MemberSearchResult(
    val found: Boolean = false,
    val isSelf: Boolean = false,
    val profile: UserProfile? = null,
    val isMatched: Boolean = false,
    val matchId: String = "",
    val sentRequestStatus: String = "",
    val receivedRequestStatus: String = "",
    val message: String = ""
)

data class DailyCallEligibility(
    val allowed: Boolean = false,
    val connectedCallsToday: Int = 0,
    val dailyLimit: Int = 1,
    val remainingCalls: Int = 0,
    val isUnlimited: Boolean = false,
    val dateKey: String = "",
    val reason: String = ""
)

data class AdminDashboardStats(
    val totalUsers: Long = 0L,
    val activeUsers: Long = 0L,
    val completedProfiles: Long = 0L,
    val incompleteProfiles: Long = 0L,
    val maleCount: Long = 0L,
    val femaleCount: Long = 0L,
    val matchesCount: Long = 0L,
    val pendingReportsCount: Long = 0L,
    val activeCallsCount: Long = 0L
)

data class AdminUsersPage(
    val users: List<UserProfile> = emptyList(),
    val lastDocumentId: String? = null,
    val hasMore: Boolean = false
)

