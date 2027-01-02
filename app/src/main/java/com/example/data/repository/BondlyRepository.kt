package com.example.data.repository

import com.example.data.model.*
import com.example.util.AsiaKolkataTime
import com.example.util.AuthExpiredException
import com.example.util.BcoinPolicy
import com.example.util.BondlyCallableFallbackPolicy
import com.example.util.BondlyErrorClassifier
import com.example.util.BondlyMatchKeyHelper
import com.example.util.ChatModerationBlockedException
import com.example.util.ChatSafetyModerationEngine
import com.example.util.ContactProtectionBlockedException
import com.example.util.ContactProtectionDetector
import com.example.util.DatabasePermissionException
import com.example.util.DiscoverCreditPolicy
import com.example.util.GenderDiscoveryPolicy
import com.example.util.InsufficientBcoinException
import com.example.util.MemberIdAllocationException
import com.example.util.NoInternetException
import com.example.util.NetworkConnectivityManager
import com.example.data.webrtc.CallSignalingPolicy
import com.example.util.NotificationExpirationPolicy
import com.example.util.PresencePolicy
import com.example.util.RecipientOfflineException
import com.example.util.ServerTimeoutException
import com.example.util.ServerUnavailableException
import com.example.util.UserLevelManager
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.AggregateSource
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MemoryCacheSettings
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import com.google.firebase.messaging.FirebaseMessaging
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

class BondlyRepository(
    private val auth: FirebaseAuth = FirebaseAuth.getInstance(),
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val functions: FirebaseFunctions = FirebaseFunctions.getInstance()
) {
    val bcoinRepository: BcoinRepository = BcoinRepository(firestore)

    companion object {
        private val ALLOWED_ADMIN_ALLOWLIST_ROLES = setOf(
            "super_admin", "admin", "moderator", "finance_admin", "analyst"
        )
        private const val DAILY_MESSAGE_LIMIT = 20
        private const val DAILY_DISCOVER_LIMIT = 10
        private const val DAILY_CALL_LIMIT = 1
        private const val REJECTION_COOLDOWN_MS = 48L * 60L * 60L * 1000L
        const val MATCH_REJECTED_NOTIFICATION_MESSAGE = "Your match request was declined by the user."
        val MEMBER_ID_REGEX = Regex("^BD[0-9]{6,8}$")

        /**
         * Returns true only when accountStatus represents an active account.
         * Missing/blank status defaults to active for legacy compatibility.
         */
        internal fun isAccountActive(accountStatus: String?): Boolean {
            val normalized = accountStatus?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return normalized.isEmpty() || normalized == "active"
        }

        /**
         * Evaluates the trusted Firestore `/users/{uid}` admin role rule.
         * Requires exact `role == "admin"` and an active account status.
         */
        internal fun isTrustedAdminUserRole(role: String?, accountStatus: String?): Boolean {
            return isAccountActive(accountStatus) && role?.trim() == "admin"
        }

        /**
         * Evaluates the preserved server-managed `/admins/{uid}` allowlist rule.
         */
        internal fun isTrustedAdminAllowlistEntry(active: Boolean?, role: String?): Boolean {
            if (active == false) return false
            val normalizedRole = role?.trim().orEmpty()
            return normalizedRole.isEmpty() || normalizedRole in ALLOWED_ADMIN_ALLOWLIST_ROLES
        }

        /**
         * Evaluates whether an admin direct-contact bypass (message/audio/video without mutual match)
         * is permitted while strictly preserving self, active-account, and block safeguards.
         */
        internal fun canAdminInitiateDirectContact(
            isVerifiedAdmin: Boolean,
            senderActive: Boolean,
            targetActive: Boolean,
            isBlocked: Boolean,
            isSelf: Boolean
        ): Boolean {
            return isVerifiedAdmin && senderActive && targetActive && !isBlocked && !isSelf
        }

        /**
         * Computes the updated fcmTokens list on token rotation:
         * removes the previous token for THIS device (when different from the new token),
         * preserves all tokens belonging to other devices, deduplicates, and caps at [maxTokens].
         */
        internal fun computeRotatedTokens(
            existingTokens: List<String>,
            newToken: String,
            previousDeviceToken: String?,
            maxTokens: Int = 20
        ): List<String> {
            val cleanNew = newToken.trim()
            val cleanPrev = previousDeviceToken?.trim().orEmpty()
            val preserved = existingTokens
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != cleanNew && (cleanPrev.isEmpty() || it != cleanPrev) }
                .distinct()
            return if (cleanNew.isEmpty()) {
                preserved.takeLast(maxTokens)
            } else {
                (preserved + cleanNew).takeLast(maxTokens)
            }
        }

        private val fcmTokenSyncMutex = Mutex()

        /**
         * Builds the Firestore merge payload for profile updates without `fcmTokens`, ensuring
         * ordinary profile edits never resurrect pruned UNREGISTERED tokens or overwrite tokens
         * rotated on another device.
         */
        internal fun buildProfileSavePayloadWithoutTokens(profile: UserProfile): Map<String, Any?> {
            return mapOf(
                "userId" to profile.userId,
                "memberId" to profile.memberId,
                "publicUserId" to profile.publicUserId,
                "displayName" to profile.displayName,
                "dob" to profile.dob,
                "age" to profile.age,
                "bio" to profile.bio,
                "gender" to profile.gender,
                "interests" to profile.interests,
                "city" to profile.city,
                "state" to profile.state,
                "maskedMobileNumber" to profile.maskedMobileNumber,
                "isMobileVerified" to profile.isMobileVerified,
                "mobileConfirmationStatus" to profile.mobileConfirmationStatus,
                "profilePhotoUrls" to profile.profilePhotoUrls,
                "primaryPhotoUrl" to profile.primaryPhotoUrl,
                "primaryPhotoIndex" to profile.primaryPhotoIndex,
                "totalPhotoCount" to profile.totalPhotoCount,
                "datingPreference" to profile.datingPreference,
                "rulesAccepted" to profile.rulesAccepted,
                "profileCompleted" to profile.profileCompleted,
                "verificationStatus" to profile.verificationStatus,
                "faceVerificationStatus" to profile.faceVerificationStatus,
                "faceVerificationMethod" to profile.faceVerificationMethod,
                "faceVerificationReason" to profile.faceVerificationReason,
                "faceVerificationAttempts" to profile.faceVerificationAttempts,
                "faceVerificationConsentAt" to profile.faceVerificationConsentAt,
                "faceVerificationUpdatedAt" to profile.faceVerificationUpdatedAt,
                "accountStatus" to profile.accountStatus,
                "chatRestrictedUntil" to profile.chatRestrictedUntil,
                "chatRestrictionReason" to profile.chatRestrictionReason,
                "allowCallsFrom" to profile.allowCallsFrom,
                "showOnlineStatus" to profile.showOnlineStatus,
                "isOnline" to profile.isOnline,
                "isPremium" to profile.isPremium,
                "userLevel" to profile.userLevel,
                "activeDaysCount" to profile.activeDaysCount,
                "lastActiveDate" to profile.lastActiveDate,
                "role" to profile.role,
                "welcomeNotificationSent" to profile.welcomeNotificationSent,
                "createdAt" to (profile.createdAt ?: Timestamp.now()),
                "updatedAt" to (profile.updatedAt ?: Timestamp.now()),
                "lastActiveAt" to (profile.lastActiveAt ?: FieldValue.serverTimestamp())
            )
        }

        private val secureRandom = SecureRandom()

        /**
         * Generates a cryptographically strong candidate Member ID:
         * - attempts 0..5: 6 digits (BD100000..BD999999)
         * - attempts 6..8: 7 digits (BD1000000..BD9999999)
         * - attempt 9+:    8 digits (BD10000000..BD99999999)
         */
        fun generateMemberIdCandidate(attempt: Int, random: java.util.Random = secureRandom): String {
            val number = when {
                attempt < 6 -> 100_000 + random.nextInt(900_000)
                attempt < 9 -> 1_000_000 + random.nextInt(9_000_000)
                else -> 10_000_000 + random.nextInt(90_000_000)
            }
            return "BD$number"
        }

        internal fun mergeAndDeduplicateMatches(
            myUid: String,
            sources: List<Collection<Match>>,
            blockedUids: Set<String>
        ): List<Match> {
            val byPairKey = LinkedHashMap<String, Match>()
            for (source in sources) {
                for (match in source) {
                    val partnerId = match.partnerId(myUid)
                    if (partnerId.isBlank() || partnerId == myUid || partnerId in blockedUids) continue
                    val pairKey = BondlyMatchKeyHelper.canonicalMatchId(myUid, partnerId)
                    val existing = byPairKey[pairKey]
                    if (existing == null) {
                        byPairKey[pairKey] = match
                    } else {
                        val existingIsCanonical = existing.id == pairKey
                        val candidateIsCanonical = match.id == pairKey
                        val preferCandidate = when {
                            candidateIsCanonical && !existingIsCanonical -> true
                            !candidateIsCanonical && existingIsCanonical -> false
                            else -> match.sortTimestampMillis() >= existing.sortTimestampMillis()
                        }
                        if (preferCandidate) {
                            byPairKey[pairKey] = match
                        }
                    }
                }
            }
            return byPairKey.values.sortedByDescending { it.sortTimestampMillis() }
        }

        fun normalizeMemberId(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return ""
            return if (Regex("^bd[0-9]{4,10}$", RegexOption.IGNORE_CASE).matches(trimmed)) {
                trimmed.uppercase(Locale.ROOT)
            } else {
                trimmed
            }
        }

        internal fun isLikelyMemberId(value: String?): Boolean {
            val trimmed = value?.trim().orEmpty()
            return trimmed.isNotEmpty() && Regex("^BD[0-9]{4,10}$", RegexOption.IGNORE_CASE).matches(trimmed)
        }

        /**
         * Ensures a profile retrieved from a known Firestore document ID / resolved Firebase UID
         * always carries that canonical UID instead of a blank or legacy mismatched `id`/`uid`/`userId`
         * field (e.g., a Member ID like BD418671).
         */
        internal fun canonicalizeProfileUserId(profile: UserProfile, canonicalUid: String): UserProfile {
            val trimmedUid = canonicalUid.trim()
            if (trimmedUid.isEmpty() || profile.userId == trimmedUid) return profile
            return profile.copy(userId = trimmedUid)
        }

        /**
         * Determines whether PublicProfileScreen should observe `/public_profiles/{targetUid}`
         * directly instead of `/users/{targetUid}`. Viewing any other member only requires public
         * fields and must never depend on private `/users/{uid}` read permissions.
         */
        internal fun shouldUsePublicProfileStream(targetUid: String, currentUid: String): Boolean {
            val trimmedTarget = targetUid.trim()
            return trimmedTarget.isNotEmpty() && trimmedTarget != currentUid.trim()
        }
    }

    private val memberIdMutex = Mutex()

    @Volatile
    private var cachedAdminUid: String? = null

    @Volatile
    private var cachedAdminStatus: Boolean = false

    init {
        try {
            // Strictly disable persistent SQLite disk cache. Use memory cache only for the active session.
            val settings = FirebaseFirestoreSettings.Builder()
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                .build()
            firestore.firestoreSettings = settings
            Log.d("BondlyRepo", "Firestore configured for strict online operation (memory-only cache).")
        } catch (e: Exception) {
            Log.w("BondlyRepo", "Firestore settings adjustment note: ${e.message}")
        }
    }

    val currentUser: FirebaseUser?
        get() = auth.currentUser

    val currentUid: String
        get() = currentUser?.uid ?: ""

    private fun isCurrentUserAdminCached(): Boolean {
        val uid = currentUid
        if (uid.isEmpty()) return false
        return cachedAdminUid == uid && cachedAdminStatus
    }

    private suspend fun isBlockedPairServer(uidA: String, uidB: String): Boolean {
        if (uidA.isBlank() || uidB.isBlank()) return false
        val b1 = try {
            firestore.collection("blocks").document("${uidA}_$uidB").get(Source.SERVER).await().exists()
        } catch (_: Exception) { false }
        if (b1) return true
        return try {
            firestore.collection("blocks").document("${uidB}_$uidA").get(Source.SERVER).await().exists()
        } catch (_: Exception) { false }
    }

    fun observeAuthState(): Flow<FirebaseUser?> = callbackFlow {
        val listener = FirebaseAuth.AuthStateListener {
            if (it.currentUser?.uid != cachedAdminUid) {
                cachedAdminUid = null
                cachedAdminStatus = false
            }
            trySend(it.currentUser)
        }
        auth.addAuthStateListener(listener)
        awaitClose { auth.removeAuthStateListener(listener) }
    }

    private suspend fun resolveUidByMemberIdFromPublicCollections(rawId: String): String? {
        val candidates = buildMemberIdCandidates(rawId)
        for (cand in candidates) {
            val mSnap = try {
                firestore.collection("member_ids").document(cand).get(Source.SERVER).await()
            } catch (_: Exception) { null }
            if (mSnap != null && mSnap.exists()) {
                val uid = mSnap.getString("userId")?.trim()
                if (!uid.isNullOrBlank()) return uid
            }

            val idxSnap = try {
                firestore.collection("public_user_index").document(cand).get(Source.SERVER).await()
            } catch (_: Exception) { null }
            if (idxSnap != null && idxSnap.exists()) {
                val uid = idxSnap.getString("userId")?.trim()
                if (!uid.isNullOrBlank()) return uid
            }

            val pubDoc = try {
                firestore.collection("public_profiles")
                    .whereEqualTo("memberId", cand)
                    .limit(1)
                    .get(Source.SERVER).await()
                    .documents.firstOrNull()
            } catch (e: Exception) {
                Log.w("BondlyRepo", "public_profiles memberId lookup ($cand) note: ${e.message}")
                null
            } ?: try {
                firestore.collection("public_profiles")
                    .whereEqualTo("publicUserId", cand)
                    .limit(1)
                    .get(Source.SERVER).await()
                    .documents.firstOrNull()
            } catch (e: Exception) {
                Log.w("BondlyRepo", "public_profiles publicUserId lookup ($cand) note: ${e.message}")
                null
            }
            if (pubDoc != null) {
                return pubDoc.id
            }
        }
        return null
    }

    /**
     * Fetches a sanitized public profile (zero private phone/DOB/FCM fields) for another user.
     * Reads /public_profiles/{targetUid} first and self-heals legacy users via getPublicProfile Cloud Function.
     */
    suspend fun getPublicProfile(targetUid: String): UserProfile? {
        return getPublicProfileInternal(targetUid.trim(), allowMemberIdResolution = true)
    }

    /**
     * Explicit loading state for public profile observation so deleted or unavailable profiles
     * can display an immediate "Profile unavailable" state instead of waiting on a timeout.
     */
    sealed class PublicProfileState {
        data object Loading : PublicProfileState()
        data class Found(val profile: UserProfile) : PublicProfileState()
        data object NotFound : PublicProfileState()
    }

    /**
     * Verifies directly against the Firestore server that a target profile still exists in the
     * authoritative `/users/{uid}` collection and is active and completed.
     *
     * - For regular users, Firestore `allow get` on `/public_profiles/{uid}` enforces that
     *   `/users/{uid}` exists and has an active `accountStatus`, returning PERMISSION_DENIED
     *   if deleted or disabled (handled here as `false`).
     * - For verified admins (who bypass the rule gate for moderation), this also checks
     *   `/users/{uid}` directly on the server so deleted/disabled profiles never appear in Discover.
     */
    suspend fun verifyPublicProfileActive(targetUid: String): Boolean {
        val cleanUid = targetUid.trim()
        if (cleanUid.isEmpty()) return false
        if (!NetworkConnectivityManager.isConnected()) return false
        return try {
            val snap = firestore.collection("public_profiles").document(cleanUid)
                .get(Source.SERVER).await()
            if (!snap.exists()) return false
            val parsed = UserProfileParser.fromSnapshot(snap) ?: return false
            if (!DiscoverCreditPolicy.isProfileEligibleStatus(parsed.accountStatus, parsed.profileCompleted)) {
                return false
            }
            if (isCurrentUserAdminCached() && cleanUid != currentUid) {
                val authSnap = firestore.collection("users").document(cleanUid)
                    .get(Source.SERVER).await()
                if (!authSnap.exists()) return false
                val authStatus = authSnap.getString("accountStatus")
                val authCompleted = authSnap.getBoolean("profileCompleted") ?: parsed.profileCompleted
                return DiscoverCreditPolicy.isProfileEligibleStatus(authStatus, authCompleted)
            }
            true
        } catch (e: FirebaseFirestoreException) {
            if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                // Authoritative rule denied read because /users/{uid} was deleted or disabled.
                return false
            }
            Log.w("BondlyRepo", "verifyPublicProfileActive($cleanUid) error: ${e.code} ${e.message}")
            false
        } catch (e: Exception) {
            Log.w("BondlyRepo", "verifyPublicProfileActive($cleanUid) error: ${e.message}")
            false
        }
    }

    private suspend fun filterAuthoritativeActiveProfiles(candidates: List<UserProfile>): List<UserProfile> {
        if (candidates.isEmpty()) return emptyList()
        return coroutineScope {
            candidates.map { candidate ->
                async {
                    if (verifyPublicProfileActive(candidate.userId)) candidate else null
                }
            }.awaitAll().filterNotNull()
        }
    }

    private suspend fun getPublicProfileInternal(
        targetUid: String,
        allowMemberIdResolution: Boolean
    ): UserProfile? {
        if (targetUid.isEmpty()) return null
        if (!NetworkConnectivityManager.isConnected()) return null
        try {
            val pubSnap = firestore.collection("public_profiles").document(targetUid).get(Source.SERVER).await()
            if (!pubSnap.exists()) {
                // Explicitly missing on server: check member ID fallback only if requested
                if (allowMemberIdResolution && isLikelyMemberId(targetUid)) {
                    val resolvedUid = resolveUidByMemberIdFromPublicCollections(targetUid)
                    if (!resolvedUid.isNullOrBlank() && resolvedUid != targetUid) {
                        return getPublicProfileInternal(resolvedUid, allowMemberIdResolution = false)
                    }
                }
                return null
            }
            UserProfileParser.fromSnapshot(pubSnap)?.let { parsed ->
                if (!isAccountActive(parsed.accountStatus)) return null
                return canonicalizeProfileUserId(parsed, pubSnap.id)
            }
        } catch (e: Exception) {
            Log.w("BondlyRepo", "public_profiles read fallback for $targetUid: ${e.message}")
        }

        // Legacy self-healing fallback via Cloud Function
        val callableProfile = try {
            val result = functions
                .getHttpsCallable("getPublicProfile")
                .call(mapOf("targetUid" to targetUid))
                .await()
            val data = result.getData() as? Map<*, *>
            @Suppress("UNCHECKED_CAST")
            val profileMap = data?.get("profile") as? Map<String, Any?>
            if (profileMap != null) {
                canonicalizeProfileUserId(parseCallableProfile(targetUid, profileMap), targetUid)
            } else null
        } catch (e: Exception) {
            Log.w("BondlyRepo", "getPublicProfile callable fallback failed for $targetUid: ${e.message}")
            null
        }
        if (callableProfile != null) return callableProfile

        // Defense-in-depth: if a legacy route or notification passed a Member ID (e.g. BD418671)
        // instead of a Firebase UID, resolve the canonical UID from public lookup collections once.
        if (allowMemberIdResolution && isLikelyMemberId(targetUid)) {
            val resolvedUid = resolveUidByMemberIdFromPublicCollections(targetUid)
            if (!resolvedUid.isNullOrBlank() && resolvedUid != targetUid) {
                return getPublicProfileInternal(resolvedUid, allowMemberIdResolution = false)
            }
        }
        return null
    }

    /**
     * Observes a sanitized public profile in real time (used for partner online status,
     * Matches screen, Chat header, and PublicProfileScreen without touching private user docs).
     */
    fun observePublicProfile(targetUid: String): Flow<UserProfile?> = callbackFlow {
        val cleanTargetUid = targetUid.trim()
        if (cleanTargetUid.isEmpty()) {
            trySend(null)
            close()
            return@callbackFlow
        }
        var fallbackTriggered = false
        var hadSeenDocument = false
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        var activeReg: ListenerRegistration? = null

        fun attachCanonicalListener(resolvedUid: String) {
            if (closed.get() || resolvedUid.isBlank() || resolvedUid == cleanTargetUid) return
            activeReg?.remove()
            activeReg = firestore.collection("public_profiles").document(resolvedUid)
                .addSnapshotListener(MetadataChanges.EXCLUDE) { resolvedSnap, resolvedErr ->
                    if (closed.get()) return@addSnapshotListener
                    if (resolvedErr != null) {
                        Log.w("BondlyRepo", "observePublicProfile($resolvedUid) error: ${resolvedErr.code} ${resolvedErr.message}")
                        if (resolvedErr.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                            trySend(null)
                        }
                        return@addSnapshotListener
                    }
                    if (resolvedSnap != null && resolvedSnap.exists()) {
                        if (resolvedSnap.metadata.isFromCache && !NetworkConnectivityManager.isConnected()) {
                            return@addSnapshotListener
                        }
                        val parsed = UserProfileParser.fromSnapshot(resolvedSnap)
                        if (parsed == null || !isAccountActive(parsed.accountStatus)) {
                            trySend(null)
                        } else {
                            hadSeenDocument = true
                            trySend(canonicalizeProfileUserId(parsed, resolvedSnap.id))
                        }
                    } else if (resolvedSnap != null) {
                        trySend(null)
                    }
                }
        }

        fun triggerOneShotFallback() {
            if (closed.get() || fallbackTriggered) return
            fallbackTriggered = true
            launch {
                val resolved = getPublicProfile(cleanTargetUid)
                if (closed.get()) return@launch
                trySend(resolved)
                if (resolved != null && resolved.userId.isNotBlank() && resolved.userId != cleanTargetUid) {
                    attachCanonicalListener(resolved.userId)
                }
            }
        }

        activeReg = firestore.collection("public_profiles").document(cleanTargetUid)
            .addSnapshotListener(MetadataChanges.EXCLUDE) { snapshot, error ->
                if (closed.get()) return@addSnapshotListener
                if (error != null) {
                    Log.w("BondlyRepo", "observePublicProfile($cleanTargetUid) listener error: ${error.code} ${error.message}")
                    if (error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                        // Authoritative /users/{uid} doc deleted or disabled: immediately clear UI.
                        trySend(null)
                    } else {
                        triggerOneShotFallback()
                    }
                    return@addSnapshotListener
                }
                if (snapshot != null && snapshot.exists()) {
                    if (snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected()) {
                        return@addSnapshotListener
                    }
                    val parsed = UserProfileParser.fromSnapshot(snapshot)
                    if (parsed == null || !isAccountActive(parsed.accountStatus)) {
                        trySend(null)
                    } else {
                        hadSeenDocument = true
                        trySend(canonicalizeProfileUserId(parsed, snapshot.id))
                    }
                } else if (snapshot != null) {
                    if (hadSeenDocument || fallbackTriggered) {
                        // Document was deleted or confirmed missing: emit null immediately so stale UI clears.
                        trySend(null)
                    } else {
                        triggerOneShotFallback()
                    }
                }
            }
        awaitClose {
            closed.set(true)
            activeReg?.remove()
            activeReg = null
        }
    }

    /**
     * Observes a public profile with explicit Loading / Found / NotFound states so screens
     * react immediately when a Firestore profile document does not exist or is deleted.
     */
    fun observePublicProfileState(targetUid: String): Flow<PublicProfileState> = callbackFlow {
        val cleanTargetUid = targetUid.trim()
        if (cleanTargetUid.isEmpty()) {
            trySend(PublicProfileState.NotFound)
            close()
            return@callbackFlow
        }
        trySend(PublicProfileState.Loading)
        val collectorJob = launch {
            observePublicProfile(cleanTargetUid).collect { profile ->
                if (profile != null) {
                    trySend(PublicProfileState.Found(profile))
                } else {
                    trySend(PublicProfileState.NotFound)
                }
            }
        }
        awaitClose { collectorJob.cancel() }
    }

    suspend fun getProfile(uid: String = currentUid): UserProfile? {
        if (uid.isEmpty()) return null
        if (!NetworkConnectivityManager.isConnected()) return null
        val canReadPrivateDoc = uid == currentUid || isCurrentUserAdminCached()
        if (!canReadPrivateDoc) {
            return getPublicProfile(uid)
        }
        return try {
            val snap = firestore.collection("users").document(uid).get(Source.SERVER).await()
            UserProfileParser.fromSnapshot(snap)
        } catch (_: Exception) {
            if (uid != currentUid) getPublicProfile(uid) else null
        }
    }

    /**
     * Authoritative live server fetch for login/startup resolution.
     * Distinguishes strictly between Completed, Incomplete, NotCreated, and real Errors
     * so network or permission errors NEVER falsely trigger new-user onboarding.
     */
    suspend fun fetchUserProfileResolution(uid: String): Result<ProfileResolutionResult> {
        if (uid.isBlank()) {
            return Result.failure(IllegalArgumentException("Authenticated UID is empty"))
        }
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            val docRef = firestore.collection("users").document(uid)
            val snap = docRef.get(Source.SERVER).await()
            if (!snap.exists()) {
                Result.success(ProfileResolutionResult.NotCreated)
            } else {
                val raw = snap.data ?: emptyMap()
                val profile = UserProfileParser.fromSnapshot(snap)
                if (profile == null) {
                    Result.success(ProfileResolutionResult.NotCreated)
                } else {
                    var resolvedProfile = profile
                    val backfill = UserProfileParser.needsNonDestructiveBackfill(raw, resolvedProfile)
                    if (backfill != null) {
                        try {
                            docRef.set(backfill, SetOptions.merge()).await()
                        } catch (e: Exception) {
                            Log.w("BondlyRepo", "Non-destructive schema backfill skipped: ${e.message}")
                        }
                    }
                    val hasMeaningfulProfile = resolvedProfile.profileCompleted ||
                        resolvedProfile.displayName.isNotBlank() ||
                        resolvedProfile.profilePhotoUrls.isNotEmpty()
                    // Ensure existing users missing a Member ID receive one permanently without touching other fields.
                    // Skip hollow stub docs (e.g. created only by FCM token sync during onboarding) until profile save.
                    if (hasMeaningfulProfile && resolvedProfile.effectiveMemberId.isBlank()) {
                        try {
                            val assignedId = allocateUniqueMemberId(uid)
                            if (assignedId.isNotBlank()) {
                                resolvedProfile = resolvedProfile.copy(
                                    memberId = assignedId,
                                    publicUserId = assignedId
                                )
                            }
                        } catch (e: Exception) {
                            Log.w("BondlyRepo", "Member ID backfill skipped: ${e.message}")
                        }
                    }
                    // Non-destructively ensure public projection exists for Discover & Search
                    if (hasMeaningfulProfile) {
                        try {
                            syncPublicProjection(resolvedProfile)
                        } catch (e: Exception) {
                            Log.w("BondlyRepo", "Public projection sync skipped: ${e.message}")
                        }
                    }
                    Result.success(UserProfileParser.evaluateProfile(resolvedProfile))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Attaches a real-time listener on users/{uid} parsed safely with UserProfileParser.
     */
    fun listenToProfileResolution(
        uid: String,
        onResolution: (ProfileResolutionResult) -> Unit,
        onError: (Exception) -> Unit
    ): com.google.firebase.firestore.ListenerRegistration {
        return firestore.collection("users").document(uid)
            .addSnapshotListener(MetadataChanges.EXCLUDE) { snapshot, error ->
                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }
                if (snapshot == null || !snapshot.exists()) {
                    if (snapshot != null && snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected()) {
                        return@addSnapshotListener
                    }
                    onResolution(ProfileResolutionResult.NotCreated)
                    return@addSnapshotListener
                }
                if (snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected()) {
                    return@addSnapshotListener
                }
                val profile = UserProfileParser.fromSnapshot(snapshot)
                onResolution(UserProfileParser.evaluateProfile(profile))
            }
    }

    fun observeProfile(uid: String = currentUid): Flow<UserProfile?> {
        if (uid.isNotEmpty() && uid != currentUid && !isCurrentUserAdminCached()) {
            return observePublicProfile(uid)
        }
        return callbackFlow {
            if (uid.isEmpty()) {
                trySend(null)
                close()
                return@callbackFlow
            }
            var activeReg: ListenerRegistration? = null
            var publicFallbackJob: Job? = null

            fun startPublicFallback(reason: String) {
                if (publicFallbackJob != null || uid == currentUid) return
                Log.w("BondlyRepo", "observeProfile($uid) falling back to observePublicProfile ($reason)")
                activeReg?.remove()
                activeReg = null
                publicFallbackJob = launch {
                    observePublicProfile(uid).collect { fallbackProfile ->
                        trySend(fallbackProfile)
                    }
                }
            }

            activeReg = firestore.collection("users").document(uid)
                .addSnapshotListener(MetadataChanges.EXCLUDE) { snapshot, error ->
                    if (error != null) {
                        if (uid != currentUid) {
                            startPublicFallback("error=${error.code}")
                        } else {
                            trySend(null)
                        }
                        return@addSnapshotListener
                    }
                    if (snapshot != null) {
                        if (snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected()) {
                            // Do not present stale cached data when offline
                            return@addSnapshotListener
                        }
                        if (!snapshot.exists() && uid != currentUid) {
                            startPublicFallback("missing_private_doc")
                            return@addSnapshotListener
                        }
                        val parsed = UserProfileParser.fromSnapshot(snapshot)
                        trySend(parsed?.let { canonicalizeProfileUserId(it, snapshot.id) })
                    }
                }
            awaitClose {
                activeReg?.remove()
                publicFallbackJob?.cancel()
            }
        }
    }

    /**
     * Observes live user profile lifecycle states: Loading, NotFound, Incomplete, Loaded, Error.
     * Prevents uninitialized users from bypassing mandatory profile onboarding.
     */
    fun observeProfileState(uid: String = currentUid): Flow<UserProfileState> = callbackFlow {
        if (uid.isEmpty()) {
            trySend(UserProfileState.NotFound)
            close()
            return@callbackFlow
        }
        trySend(UserProfileState.Loading)
        val reg = firestore.collection("users").document(uid)
            .addSnapshotListener(MetadataChanges.EXCLUDE) { snapshot, error ->
                if (error != null) {
                    trySend(UserProfileState.Error(error.localizedMessage ?: "Failed to load user profile"))
                    return@addSnapshotListener
                }
                if (snapshot == null || !snapshot.exists()) {
                    trySend(UserProfileState.NotFound)
                    return@addSnapshotListener
                }
                if (snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected()) {
                    return@addSnapshotListener
                }
                when (val resolution = UserProfileParser.evaluateProfile(UserProfileParser.fromSnapshot(snapshot))) {
                    is ProfileResolutionResult.NotCreated -> trySend(UserProfileState.NotFound)
                    is ProfileResolutionResult.Incomplete -> trySend(UserProfileState.Incomplete(resolution.profile))
                    is ProfileResolutionResult.Completed -> trySend(UserProfileState.Loaded(resolution.profile))
                }
            }
        awaitClose { reg.remove() }
    }

    /**
     * Updates user presence status and foreground/background context in Firestore
     * (/users & /public_profiles) without disturbing profile fields or exposing internal app state publicly.
     */
    suspend fun updatePresenceState(
        isOnline: Boolean,
        appState: String,
        activeChatMatchId: String = ""
    ): Result<Unit> {
        val uid = currentUid
        if (uid.isEmpty()) return Result.success(Unit)
        return try {
            val normalizedState = if (appState == "foreground") "foreground" else "background"
            val cleanChatId = if (normalizedState == "foreground") activeChatMatchId.trim().take(128) else ""
            val serverNow = FieldValue.serverTimestamp()
            val updates = mapOf(
                "userId" to uid,
                "isOnline" to isOnline,
                "appState" to normalizedState,
                "activeChatMatchId" to cleanChatId,
                "lastActiveAt" to serverNow
            )
            firestore.collection("users").document(uid).set(updates, SetOptions.merge()).await()
            try {
                // Only update existing public_profiles docs so presence never creates hollow skeleton profiles
                firestore.collection("public_profiles").document(uid).update(
                    mapOf(
                        "isOnline" to isOnline,
                        "lastActiveAt" to serverNow
                    )
                ).await()
            } catch (_: Exception) {}
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Backward-compatible wrapper updating online presence in Firestore.
     */
    suspend fun setUserOnline(isOnline: Boolean): Result<Unit> {
        return updatePresenceState(
            isOnline = isOnline,
            appState = if (isOnline) "foreground" else "background",
            activeChatMatchId = ""
        )
    }

    /**
     * Completes onboarding or updates a profile idempotently, guaranteeing ONE permanent unique
     * Member ID, preserving existing user fields, syncing private & public projections, and
     * returning the confirmed persisted UserProfile only after Firestore acknowledges the write.
     */
    suspend fun completeOnboardingProfile(profile: UserProfile): Result<UserProfile> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException())
        }
        return try {
            val activeAuthUid = auth.currentUser?.uid
            val uid = profile.userId.ifEmpty { currentUid }
            if (uid.isEmpty() || activeAuthUid.isNullOrEmpty() || uid != activeAuthUid) {
                return Result.failure(AuthExpiredException("Authentication session is not ready. Please sign in again."))
            }

            // 1. Read authoritative server state (never swallow permission/auth errors)
            val existing = try {
                val snap = firestore.collection("users").document(uid).get(Source.SERVER).await()
                if (snap.exists()) UserProfileParser.fromSnapshot(snap) else null
            } catch (e: FirebaseFirestoreException) {
                when (e.code) {
                    FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                        throw DatabasePermissionException("Unable to load your profile right now. Please sign in again and try again.")
                    FirebaseFirestoreException.Code.UNAUTHENTICATED -> throw AuthExpiredException()
                    FirebaseFirestoreException.Code.UNAVAILABLE -> throw ServerUnavailableException()
                    FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> throw ServerTimeoutException()
                    else -> throw e
                }
            }

            // 2. Preserve existing valid Member ID or atomically allocate ONE permanent ID
            val existingServerId = normalizeMemberId(existing?.effectiveMemberId)
            val assignedMemberId = if (existingServerId.isNotBlank()) {
                existingServerId
            } else {
                allocateUniqueMemberId(uid)
            }
            if (assignedMemberId.isBlank()) {
                throw MemberIdAllocationException("Member ID allocation returned an empty value. Please try again.")
            }

            val calculatedLevel = UserLevelManager.calculateLevel(profile)
            val preservedLevel = maxOf(existing?.userLevel ?: 1, maxOf(profile.userLevel, calculatedLevel))

            val mergedPhotos = profile.profilePhotoUrls.filter { it.isNotBlank() }.ifEmpty {
                existing?.profilePhotoUrls?.filter { it.isNotBlank() } ?: emptyList()
            }
            val mergedInterests = profile.interests.filter { it.isNotBlank() }.ifEmpty {
                existing?.interests ?: emptyList()
            }

            val updated = profile.copy(
                userId = uid,
                memberId = assignedMemberId,
                publicUserId = assignedMemberId,
                displayName = profile.displayName.ifBlank { existing?.displayName ?: "" },
                dob = profile.dob.ifBlank { existing?.dob ?: "" },
                age = if (profile.age > 0) profile.age else (existing?.age ?: 0),
                bio = profile.bio.ifBlank { existing?.bio ?: "" },
                gender = profile.gender.ifBlank { existing?.gender ?: "" },
                interests = mergedInterests,
                city = profile.city.ifBlank { existing?.city ?: "" },
                state = profile.state.ifBlank { existing?.state ?: "" },
                maskedMobileNumber = profile.maskedMobileNumber.ifBlank { existing?.maskedMobileNumber ?: "" },
                isMobileVerified = profile.isMobileVerified || (existing?.isMobileVerified == true),
                mobileConfirmationStatus = if (profile.mobileConfirmationStatus != "unconfirmed") {
                    profile.mobileConfirmationStatus
                } else {
                    existing?.mobileConfirmationStatus ?: "unconfirmed"
                },
                profilePhotoUrls = mergedPhotos,
                totalPhotoCount = mergedPhotos.size,
                rulesAccepted = profile.rulesAccepted || (existing?.rulesAccepted == true),
                profileCompleted = profile.profileCompleted || (existing?.profileCompleted == true && mergedPhotos.size >= 5),
                userLevel = preservedLevel,
                role = existing?.role?.takeIf { it.isNotBlank() } ?: profile.role,
                welcomeNotificationSent = (existing?.welcomeNotificationSent == true) || profile.welcomeNotificationSent,
                accountStatus = existing?.accountStatus?.takeIf { it.isNotBlank() } ?: profile.accountStatus,
                chatRestrictedUntil = existing?.chatRestrictedUntil,
                chatRestrictionReason = existing?.chatRestrictionReason.orEmpty(),
                activeDaysCount = maxOf(existing?.activeDaysCount ?: 1, profile.activeDaysCount),
                fcmTokens = existing?.fcmTokens.orEmpty().distinct().takeLast(20),
                createdAt = existing?.createdAt ?: profile.createdAt ?: Timestamp.now(),
                updatedAt = Timestamp.now()
            )

            val isBrandNewCompletedAccount = (existing == null || !existing.profileCompleted) &&
                existing?.welcomeNotificationSent != true &&
                updated.profileCompleted

            // 3. Persist authoritative user profile at /users/{uid} WITHOUT touching fcmTokens so
            // profile saves never resurrect pruned UNREGISTERED tokens or clobber other devices.
            try {
                firestore.collection("users").document(uid)
                    .set(buildProfileSavePayloadWithoutTokens(updated), SetOptions.merge())
                    .await()
            } catch (e: FirebaseFirestoreException) {
                Log.e("BondlyRepo", "Profile save failed on /users/$uid (${e.code}): ${e.message}")
                throw mapFirestoreWriteException("saving your user profile", e)
            }

            // 4. Persist private fields in isolated owner/admin subcollection (/users/{uid}/private/account)
            // without overwriting fcmTokens (owned exclusively by registerFcmToken / unregisterCurrentFcmToken).
            try {
                firestore.collection("users").document(uid)
                    .collection("private").document("account")
                    .set(
                        mapOf(
                            "userId" to uid,
                            "maskedMobileNumber" to updated.maskedMobileNumber,
                            "isMobileVerified" to updated.isMobileVerified,
                            "mobileConfirmationStatus" to updated.mobileConfirmationStatus,
                            "dob" to updated.dob,
                            "updatedAt" to Timestamp.now()
                        ),
                        SetOptions.merge()
                    ).await()
            } catch (e: Exception) {
                Log.w("BondlyRepo", "Private account subcollection sync note: ${e.message}")
            }

            // 5. Sync sanitized /public_profiles/{uid} & /public_user_index/{memberId}
            syncPublicProjectionStrict(updated)

            // 6. Authoritative post-write verification read from live server before confirming success
            val verifiedSnap = try {
                firestore.collection("users").document(uid).get(Source.SERVER).await()
            } catch (e: FirebaseFirestoreException) {
                throw mapFirestoreWriteException("verifying your saved profile on the server", e)
            }
            val verifiedProfile = if (verifiedSnap.exists()) UserProfileParser.fromSnapshot(verifiedSnap) else null
            if (verifiedProfile == null ||
                verifiedProfile.userId != uid ||
                verifiedProfile.effectiveMemberId != assignedMemberId
            ) {
                throw ServerUnavailableException(
                    "Your profile could not be verified on the server yet. Your account is safe—please tap Retry."
                )
            }
            if (updated.profileCompleted && verifiedProfile.profilePhotoUrls.size < 5) {
                throw ServerUnavailableException(
                    "Your profile photos did not finish saving on the server. Please tap Retry."
                )
            }

            // 7. Automatically create ONE welcome notification and award ONE 10 Bcoin welcome bonus
            // strictly for genuinely new accounts completing initial profile setup (never for existing users).
            val finalProfile = if (isBrandNewCompletedAccount && !verifiedProfile.welcomeNotificationSent) {
                val delivered = ensureWelcomeNotificationOnce(uid)
                try {
                    bcoinRepository.awardWelcomeBonusIfNewUser(
                        userId = uid,
                        isBrandNewCompletedAccount = true
                    )
                } catch (bonusErr: Exception) {
                    Log.w("BondlyRepo", "Non-fatal Bcoin welcome bonus note: ${bonusErr.message}")
                }
                if (delivered) verifiedProfile.copy(welcomeNotificationSent = true) else verifiedProfile
            } else {
                verifiedProfile
            }

            Result.success(finalProfile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Atomically creates the one-time automatic Welcome notification for a brand-new account
     * using deterministic ID `welcome_{uid}` and persists `welcomeNotificationSent = true` on
     * `/users/{uid}` so it can never be duplicated on retries, logins, or after 48h expiration.
     */
    suspend fun ensureWelcomeNotificationOnce(uid: String = currentUid): Boolean {
        val cleanUid = uid.trim()
        if (cleanUid.isEmpty() || !NetworkConnectivityManager.isConnected()) return false

        return try {
            val userRef = firestore.collection("users").document(cleanUid)
            val welcomeId = NotificationExpirationPolicy.welcomeNotificationId(cleanUid)
            val welcomeRef = userRef.collection("notifications").document(welcomeId)

            val userSnap = try {
                userRef.get(Source.SERVER).await()
            } catch (_: Exception) {
                null
            }
            if (userSnap?.getBoolean("welcomeNotificationSent") == true) {
                return false
            }

            val existingWelcomeSnap = try {
                welcomeRef.get(Source.SERVER).await()
            } catch (_: Exception) {
                null
            }
            if (existingWelcomeSnap?.exists() == true) {
                // Ensure durable flag is also persisted so expiration after 48h never re-triggers welcome.
                try {
                    userRef.set(
                        mapOf("welcomeNotificationSent" to true, "updatedAt" to FieldValue.serverTimestamp()),
                        SetOptions.merge()
                    ).await()
                } catch (_: Exception) {}
                return false
            }

            val expiresAt = NotificationExpirationPolicy.computeExpiresAt(
                type = NotificationExpirationPolicy.WELCOME_TYPE
            )
            val welcomePayload = mutableMapOf<String, Any>(
                "id" to welcomeId,
                "userId" to cleanUid,
                "title" to NotificationExpirationPolicy.WELCOME_TITLE,
                "message" to NotificationExpirationPolicy.WELCOME_MESSAGE,
                "type" to NotificationExpirationPolicy.WELCOME_TYPE,
                "targetId" to cleanUid,
                "senderName" to "Mini Match",
                "senderPhotoUrl" to "",
                "read" to false,
                "delivered" to false,
                "deliveryStatus" to "saved",
                "neverExpires" to false,
                "createdAt" to FieldValue.serverTimestamp()
            )
            if (expiresAt != null) {
                welcomePayload["expiresAt"] = expiresAt
            }

            val batch = firestore.batch()
            batch.set(welcomeRef, welcomePayload)
            batch.set(
                userRef,
                mapOf(
                    "welcomeNotificationSent" to true,
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            )
            batch.commit().await()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("BondlyRepo", "ensureWelcomeNotificationOnce($cleanUid) skipped/failed: ${e.message}")
            false
        }
    }

    private fun mapFirestoreWriteException(operation: String, e: FirebaseFirestoreException): Exception {
        return when (e.code) {
            FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                DatabasePermissionException("Unable to complete $operation right now. Please try again.")
            FirebaseFirestoreException.Code.UNAUTHENTICATED ->
                AuthExpiredException()
            FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
                ServerTimeoutException("Timed out while $operation. Please check your connection and try again.")
            FirebaseFirestoreException.Code.UNAVAILABLE,
            FirebaseFirestoreException.Code.ABORTED ->
                ServerUnavailableException("Server temporarily unavailable while $operation. Please try again.")
            else -> e
        }
    }

    suspend fun saveProfile(profile: UserProfile): Result<Unit> {
        return completeOnboardingProfile(profile).map { Unit }
    }

    /**
     * Persists an uploaded photo URL directly into the user's Firestore document on the live server.
     * Guarantees server acknowledgement before reporting slot success.
     * Never resets an already-completed user's profileCompleted flag back to false.
     */
    suspend fun updatePhotoSlotUrl(uid: String, slotIndex: Int, url: String): Result<Unit> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException())
        }
        return try {
            val docRef = firestore.collection("users").document(uid)
            val snap = try {
                docRef.get(Source.SERVER).await()
            } catch (_: Exception) {
                null
            }
            val profile = UserProfileParser.fromSnapshot(snap) ?: UserProfile(userId = uid)
            val currentUrls = profile.profilePhotoUrls.toMutableList()
            while (currentUrls.size <= slotIndex) {
                currentUrls.add("")
            }
            currentUrls[slotIndex] = url
            val cleanUrls = currentUrls.filter { it.isNotBlank() }

            val allFiveCompleted = cleanUrls.size == 5
            val isNowCompleted = profile.profileCompleted || (
                allFiveCompleted &&
                    profile.displayName.isNotBlank() &&
                    profile.gender.isNotBlank() &&
                    profile.age >= 18 &&
                    profile.rulesAccepted
                )

            val updatePayload = mutableMapOf<String, Any>(
                "userId" to uid,
                "profilePhotoUrls" to cleanUrls,
                "primaryPhotoUrl" to (cleanUrls.firstOrNull() ?: ""),
                "primaryPhotoIndex" to 0,
                "totalPhotoCount" to cleanUrls.size,
                "updatedAt" to Timestamp.now()
            )
            if (isNowCompleted) {
                updatePayload["profileCompleted"] = true
            }
            docRef.set(updatePayload, SetOptions.merge()).await()

            // Sync public projection & search index
            try {
                val publicUpdate = mapOf(
                    "userId" to uid,
                    "profilePhotoUrls" to cleanUrls,
                    "primaryPhotoUrl" to (cleanUrls.firstOrNull() ?: ""),
                    "primaryPhotoIndex" to 0,
                    "photoUrl" to (cleanUrls.firstOrNull() ?: ""),
                    "totalPhotoCount" to cleanUrls.size,
                    "updatedAt" to Timestamp.now()
                )
                firestore.collection("public_profiles").document(uid).set(publicUpdate, SetOptions.merge()).await()
            } catch (_: Exception) {}

            val memberIdKey = profile.effectiveMemberId.trim().uppercase(Locale.ROOT)
            if (slotIndex == 0 && memberIdKey.isNotEmpty()) {
                try {
                    firestore.collection("public_user_index").document(memberIdKey).set(
                        mapOf("userId" to uid, "photoUrl" to (cleanUrls.firstOrNull() ?: "")),
                        SetOptions.merge()
                    ).await()
                } catch (_: Exception) {}
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Promotes one of the user's existing uploaded photos (index 0..4) to be their Primary Profile Photo
     * WITHOUT deleting or re-uploading any photos. Keeps the selected photo at index 0 for full
     * backward compatibility across Discover, Matches, Chat headers, Search, and Calls.
     */
    suspend fun setPrimaryPhoto(uid: String, selectedIndex: Int): Result<List<String>> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            val docRef = firestore.collection("users").document(uid)
            val snap = docRef.get(Source.SERVER).await()
            val profile = UserProfileParser.fromSnapshot(snap)
                ?: return Result.failure(Exception("Profile not found."))
            val currentUrls = profile.profilePhotoUrls.filter { it.isNotBlank() }.toMutableList()
            if (selectedIndex !in currentUrls.indices) {
                return Result.failure(IllegalArgumentException("Invalid photo selection."))
            }
            val selectedUrl = currentUrls.removeAt(selectedIndex)
            val reordered = listOf(selectedUrl) + currentUrls
            val nowTs = Timestamp.now()

            docRef.set(
                mapOf(
                    "userId" to uid,
                    "profilePhotoUrls" to reordered,
                    "primaryPhotoUrl" to selectedUrl,
                    "primaryPhotoIndex" to 0,
                    "totalPhotoCount" to reordered.size,
                    "updatedAt" to nowTs
                ),
                SetOptions.merge()
            ).await()

            try {
                firestore.collection("public_profiles").document(uid).set(
                    mapOf(
                        "userId" to uid,
                        "profilePhotoUrls" to reordered,
                        "primaryPhotoUrl" to selectedUrl,
                        "primaryPhotoIndex" to 0,
                        "photoUrl" to selectedUrl,
                        "totalPhotoCount" to reordered.size,
                        "updatedAt" to nowTs
                    ),
                    SetOptions.merge()
                ).await()
            } catch (_: Exception) {}

            val memberIdKey = profile.effectiveMemberId.trim().uppercase(Locale.ROOT)
            if (memberIdKey.isNotEmpty()) {
                try {
                    firestore.collection("public_user_index").document(memberIdKey).set(
                        mapOf("userId" to uid, "photoUrl" to selectedUrl),
                        SetOptions.merge()
                    ).await()
                } catch (_: Exception) {}
            }

            // Best-effort sync of user's avatar snapshot inside existing matches
            try {
                val matchSnap = firestore.collection("matches")
                    .whereArrayContains("users", uid)
                    .limit(50)
                    .get(Source.SERVER)
                    .await()
                for (doc in matchSnap.documents) {
                    val u1 = doc.getString("user1Id").orEmpty()
                    val field = if (u1 == uid) "user1Photo" else "user2Photo"
                    doc.reference.update(field, selectedUrl)
                }
            } catch (_: Exception) {}

            Result.success(reordered)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Removes a photo slot from the user's Firestore document on the live server.
     */
    suspend fun removePhotoSlot(uid: String, slotIndex: Int): Result<Unit> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            val docRef = firestore.collection("users").document(uid)
            val snap = try {
                docRef.get(Source.SERVER).await()
            } catch (_: Exception) {
                null
            }
            val profile = UserProfileParser.fromSnapshot(snap) ?: UserProfile(userId = uid)
            val currentUrls = profile.profilePhotoUrls.toMutableList()
            if (slotIndex in currentUrls.indices) {
                currentUrls.removeAt(slotIndex)
            }
            val cleanUrls = currentUrls.filter { it.isNotBlank() }

            val allFiveCompleted = cleanUrls.size == 5
            val isNowCompleted = if (profile.profileCompleted) {
                allFiveCompleted
            } else {
                allFiveCompleted &&
                    profile.displayName.isNotBlank() &&
                    profile.gender.isNotBlank() &&
                    profile.age >= 18 &&
                    profile.rulesAccepted
            }

            val updatePayload = mapOf(
                "userId" to uid,
                "profilePhotoUrls" to cleanUrls,
                "totalPhotoCount" to cleanUrls.size,
                "profileCompleted" to isNowCompleted,
                "updatedAt" to Timestamp.now()
            )
            docRef.set(updatePayload, SetOptions.merge()).await()
            try {
                firestore.collection("public_profiles").document(uid).set(updatePayload, SetOptions.merge()).await()
            } catch (_: Exception) {}

            val memberIdKey = profile.effectiveMemberId.trim().uppercase(Locale.ROOT)
            if (slotIndex == 0 && memberIdKey.isNotEmpty()) {
                try {
                    val newPrimary = cleanUrls.firstOrNull() ?: ""
                    firestore.collection("public_user_index").document(memberIdKey).set(
                        mapOf("userId" to uid, "photoUrl" to newPrimary),
                        SetOptions.merge()
                    ).await()
                } catch (_: Exception) {}
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Generates and allocates ONE permanent unique Member ID in uppercase format: "BD" + digits (e.g. BD979241).
     * Guarantees:
     * - Single-flight mutex prevents concurrent transaction races for the same user.
     * - Existing valid Member IDs are preserved forever without regeneration.
     * - Auth, network, permission, timeout, and genuine collision errors are cleanly distinguished
     *   (never silently swallowed as "User ID unavailable").
     * - Primary path: atomic Cloud Function (`allocateMemberId`).
     * - Fallback path: atomic Firestore transaction reserving `/member_ids/{candidate}` +
     *   `/public_user_index/{candidate}` + `/users/{uid}` in one commit using SecureRandom with
     *   bounded retries and backoff.
     */
    suspend fun allocateUniqueMemberId(uid: String): String = memberIdMutex.withLock {
        if (uid.isBlank() || auth.currentUser == null) {
            throw AuthExpiredException("Authentication session is not ready. Please sign in again.")
        }
        if (!NetworkConnectivityManager.isConnected()) {
            throw NoInternetException()
        }

        // 1. Authoritative server read: preserve any existing valid Member ID immediately
        try {
            val userSnap = firestore.collection("users").document(uid).get(Source.SERVER).await()
            if (userSnap.exists()) {
                val parsed = UserProfileParser.fromSnapshot(userSnap)
                val existingId = normalizeMemberId(parsed?.effectiveMemberId)
                if (existingId.isNotBlank()) {
                    return@withLock existingId
                }
            }
        } catch (e: FirebaseFirestoreException) {
            when (e.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                    throw DatabasePermissionException(
                        "Unable to verify your account right now. Please sign in again and try again."
                    )
                FirebaseFirestoreException.Code.UNAUTHENTICATED -> throw AuthExpiredException()
                FirebaseFirestoreException.Code.UNAVAILABLE -> throw ServerUnavailableException()
                FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> throw ServerTimeoutException()
                else -> throw e
            }
        } catch (e: CancellationException) {
            throw e
        }

        // 2. Primary path: atomic server-side CSPRNG allocation via Cloud Function
        if (uid == currentUid) {
            try {
                val res = functions.getHttpsCallable("allocateMemberId").call().await()
                val data = res.getData() as? Map<*, *>
                val allocated = normalizeMemberId(data?.get("memberId") as? String)
                if (allocated.isNotBlank()) {
                    Log.d("BondlyRepo", "Member ID allocated via Cloud Function: $allocated")
                    return@withLock allocated
                }
            } catch (e: FirebaseFunctionsException) {
                when (e.code) {
                    FirebaseFunctionsException.Code.UNAUTHENTICATED -> throw AuthExpiredException()
                    else -> {
                        Log.w(
                            "BondlyRepo",
                            "allocateMemberId callable (${e.code}) unavailable; falling back to atomic Firestore transaction: ${e.message}"
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("BondlyRepo", "allocateMemberId callable fallback to Firestore transaction: ${e.message}")
            }
        }

        // 3. Fallback path: atomic Firestore transaction claiming /member_ids/{candidate} + /users/{uid}
        val maxCandidateAttempts = 10
        val maxTransientRetries = 3
        val transientBackoffsMs = longArrayOf(300L, 700L, 1400L)
        var transientErrorCount = 0
        var candidateAttempt = 0

        while (candidateAttempt < maxCandidateAttempts) {
            if (!NetworkConnectivityManager.isConnected()) {
                throw NoInternetException()
            }
            val candidate = generateMemberIdCandidate(candidateAttempt)
            try {
                val claimed = firestore.runTransaction { tx ->
                    val userRef = firestore.collection("users").document(uid)
                    val userDoc = tx.get(userRef)
                    val existingId = normalizeMemberId(
                        userDoc.getString("memberId") ?: userDoc.getString("publicUserId")
                    )
                    if (existingId.isNotBlank()) {
                        return@runTransaction existingId
                    }

                    val memberRef = firestore.collection("member_ids").document(candidate)
                    val indexRef = firestore.collection("public_user_index").document(candidate)
                    if (tx.get(memberRef).exists() || tx.get(indexRef).exists()) {
                        return@runTransaction null
                    }

                    val nowTs = Timestamp.now()
                    tx.set(
                        memberRef,
                        mapOf(
                            "memberId" to candidate,
                            "userId" to uid,
                            "createdAt" to nowTs
                        )
                    )
                    tx.set(
                        indexRef,
                        mapOf(
                            "memberId" to candidate,
                            "publicUserId" to candidate,
                            "userId" to uid
                        ),
                        SetOptions.merge()
                    )
                    val userPayload = mutableMapOf<String, Any>(
                        "userId" to uid,
                        "memberId" to candidate,
                        "publicUserId" to candidate,
                        "updatedAt" to nowTs
                    )
                    if (!userDoc.exists() || userDoc.getString("role").isNullOrBlank()) {
                        userPayload["role"] = "user"
                    }
                    if (!userDoc.exists() || userDoc.getString("accountStatus").isNullOrBlank()) {
                        userPayload["accountStatus"] = "active"
                    }
                    if (!userDoc.exists() || !userDoc.contains("profileCompleted")) {
                        userPayload["profileCompleted"] = false
                    }
                    if (!userDoc.exists() || !userDoc.contains("createdAt")) {
                        userPayload["createdAt"] = nowTs
                    }
                    tx.set(userRef, userPayload, SetOptions.merge())
                    candidate
                }.await()

                if (!claimed.isNullOrBlank()) {
                    Log.d("BondlyRepo", "Member ID atomically reserved via Firestore transaction: $claimed")
                    return@withLock claimed
                }

                // Genuine collision on this candidate — try a fresh random candidate
                candidateAttempt++
            } catch (e: CancellationException) {
                throw e
            } catch (e: FirebaseFirestoreException) {
                Log.e("BondlyRepo", "Member ID transaction error (${e.code}) on attempt $candidateAttempt: ${e.message}")
                when (e.code) {
                    FirebaseFirestoreException.Code.PERMISSION_DENIED -> {
                        throw DatabasePermissionException(
                            "Unable to register your Member ID right now. Please try again."
                        )
                    }
                    FirebaseFirestoreException.Code.UNAUTHENTICATED -> {
                        throw AuthExpiredException()
                    }
                    FirebaseFirestoreException.Code.ABORTED,
                    FirebaseFirestoreException.Code.UNAVAILABLE,
                    FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> {
                        if (transientErrorCount < maxTransientRetries) {
                            val backoff = transientBackoffsMs[transientErrorCount]
                            transientErrorCount++
                            delay(backoff)
                            continue
                        }
                        if (e.code == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED) {
                            throw ServerTimeoutException("Member ID registration timed out. Please check your connection and try again.")
                        } else {
                            throw ServerUnavailableException("Unable to reach Mini Match servers for Member ID registration. Please try again.")
                        }
                    }
                    else -> {
                        throw MemberIdAllocationException("Could not save Member ID (${e.code.name}). Please try again.")
                    }
                }
            }
        }

        throw MemberIdAllocationException("Unable to allocate a unique Member ID after multiple attempts. Please try again.")
    }

    suspend fun allocateUniquePublicId(uid: String): String {
        return allocateUniqueMemberId(uid)
    }

    /**
     * Searches for a real Bondly member by Member ID using server-side sanitization.
     * Blocks self-search, excludes banned/blocked profiles, returns ONLY approved public profile info,
     * and includes live relationship status (matched / request sent / request received).
     */
    suspend fun searchMemberByIdSecure(query: String): Result<MemberSearchResult> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return Result.success(MemberSearchResult(found = false, message = "Enter a valid Member ID (e.g. BD979241)."))
        }

        // Primary path: Cloud Function (sanitized + legacy self-healing)
        try {
            val res = functions
                .getHttpsCallable("searchMemberById")
                .call(mapOf("memberId" to trimmed))
                .await()
            val data = res.getData() as? Map<*, *>
            if (data != null) {
                val isSelf = data["isSelf"] as? Boolean ?: false
                val found = data["found"] as? Boolean ?: false
                if (isSelf) {
                    return Result.success(
                        MemberSearchResult(
                            found = false,
                            isSelf = true,
                            message = (data["message"] as? String)
                                ?: "You cannot search for your own Member ID."
                        )
                    )
                }
                if (!found) {
                    return Result.success(
                        MemberSearchResult(found = false, message = "No Member Found")
                    )
                }
                @Suppress("UNCHECKED_CAST")
                val profileMap = data["profile"] as? Map<String, Any?>
                val parsedProfile = if (profileMap != null) {
                    val uid = (data["userId"] as? String)?.trim().orEmpty()
                        .ifBlank { (profileMap["userId"] as? String)?.trim().orEmpty() }
                    val parsed = parseCallableProfile(uid, profileMap)
                    if (uid.isNotBlank()) canonicalizeProfileUserId(parsed, uid) else parsed
                } else null
                val rel = data["relationship"] as? Map<*, *>
                return Result.success(
                    MemberSearchResult(
                        found = parsedProfile != null,
                        isSelf = false,
                        profile = parsedProfile,
                        isMatched = rel?.get("isMatched") as? Boolean ?: false,
                        matchId = (rel?.get("matchId") as? String).orEmpty(),
                        sentRequestStatus = (rel?.get("sentRequestStatus") as? String).orEmpty(),
                        receivedRequestStatus = (rel?.get("receivedRequestStatus") as? String).orEmpty(),
                        message = if (parsedProfile == null) "No Member Found" else ""
                    )
                )
            }
        } catch (e: Exception) {
            Log.w("BondlyRepo", "searchMemberById callable fallback: ${e.message}")
        }

        // Fallback path using public collections only (/member_ids, /public_user_index, /public_profiles)
        return try {
            val myUid = currentUid
            val isAdminRequester = checkIsAdmin(myUid)
            val foundUid = resolveUidByMemberIdFromPublicCollections(trimmed)

            if (foundUid.isNullOrBlank()) {
                return Result.success(MemberSearchResult(found = false, message = "No Member Found"))
            }
            if (foundUid == myUid) {
                return Result.success(
                    MemberSearchResult(
                        found = false,
                        isSelf = true,
                        message = "You cannot search for your own Member ID."
                    )
                )
            }

            val profile = getPublicProfile(foundUid)
                ?: return Result.success(MemberSearchResult(found = false, message = "No Member Found"))

            if (!isAdminRequester) {
                if (!isAccountActive(profile.accountStatus) || !profile.profileCompleted) {
                    return Result.success(MemberSearchResult(found = false, message = "No Member Found"))
                }
                val b1 = try {
                    firestore.collection("blocks").document("${myUid}_$foundUid").get(Source.SERVER).await().exists()
                } catch (_: Exception) { false }
                val b2 = try {
                    firestore.collection("blocks").document("${foundUid}_$myUid").get(Source.SERVER).await().exists()
                } catch (_: Exception) { false }
                if (b1 || b2) {
                    return Result.success(MemberSearchResult(found = false, message = "No Member Found"))
                }
            }

            val matchId = if (myUid < foundUid) "${myUid}_$foundUid" else "${foundUid}_$myUid"
            val isMatched = try {
                firestore.collection("matches").document(matchId).get(Source.SERVER).await().exists()
            } catch (_: Exception) { false }
            val sentStatus = try {
                firestore.collection("match_requests").document("${myUid}_$foundUid").get(Source.SERVER).await()
                    .getString("status").orEmpty()
            } catch (_: Exception) { "" }
            val recvStatus = try {
                firestore.collection("match_requests").document("${foundUid}_$myUid").get(Source.SERVER).await()
                    .getString("status").orEmpty()
            } catch (_: Exception) { "" }

            Result.success(
                MemberSearchResult(
                    found = true,
                    isSelf = false,
                    profile = canonicalizeProfileUserId(profile, foundUid)
                        .copy(maskedMobileNumber = "", dob = "", fcmTokens = emptyList()),
                    isMatched = isMatched,
                    matchId = if (isMatched) matchId else "",
                    sentRequestStatus = sentStatus,
                    receivedRequestStatus = recvStatus
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun buildMemberIdCandidates(raw: String): List<String> {
        val trimmed = raw.trim()
        val clean = trimmed.uppercase(Locale.ROOT)
        val compact = clean
            .replace(Regex("[\\s#]+"), "")
            .removePrefix("@")
        val noDash = compact.replace("-", "")
        val set = linkedSetOf<String>()
        if (clean.isNotEmpty()) set.add(clean)
        if (compact.isNotEmpty()) set.add(compact)
        if (noDash.isNotEmpty()) set.add(noDash)
        if (trimmed.isNotEmpty()) set.add(trimmed)

        fun expandToken(token: String) {
            if (token.isEmpty()) return
            set.add(token)
            when {
                token.startsWith("BD-") -> {
                    val tail = token.removePrefix("BD-").trim()
                    if (tail.isNotEmpty()) {
                        set.add("BD$tail")
                        set.add("BD-$tail")
                        set.add("BND-$tail")
                        set.add(tail)
                    }
                }
                token.startsWith("BD") -> {
                    val tail = token.removePrefix("BD").trimStart('-').trim()
                    if (tail.isNotEmpty()) {
                        set.add("BD$tail")
                        set.add("BD-$tail")
                        set.add("BND-$tail")
                        set.add(tail)
                    }
                }
                token.startsWith("BND-") -> {
                    val tail = token.removePrefix("BND-").trim()
                    if (tail.isNotEmpty()) {
                        set.add("BND-$tail")
                        set.add("BD$tail")
                        set.add("BD-$tail")
                        set.add(tail)
                    }
                }
                token.all { it.isDigit() } -> {
                    set.add("BD$token")
                    set.add("BD-$token")
                    set.add("BND-$token")
                }
            }
        }

        expandToken(compact)
        expandToken(noDash)
        val stripped = compact.removePrefix("BONDLY-").removePrefix("BONDLY").removePrefix("BND-").removePrefix("BND").trimStart('-').trim()
        if (stripped.isNotEmpty()) {
            expandToken(stripped)
        }
        return set.toList()
    }

    suspend fun searchUserByPublicId(publicId: String): PublicUserIndex? {
        val profile = findUserByPublicId(publicId) ?: return null
        return PublicUserIndex(
            memberId = profile.effectiveMemberId,
            publicUserId = profile.effectiveMemberId,
            userId = profile.userId,
            displayName = profile.displayName,
            city = profile.city,
            state = profile.state,
            bio = profile.bio,
            interests = profile.interests,
            gender = profile.gender,
            age = profile.age,
            photoUrl = profile.profilePhotoUrls.firstOrNull() ?: "",
            isOnline = profile.isVisibleOnlineTo(false),
            lastActiveAt = profile.lastActiveAt
        )
    }

    /**
     * Resolves a user profile using their unique Bondly Member ID.
     * Regular users receive sanitized public profile data; admins may also look up by UID or name.
     */
    suspend fun findUserByPublicId(publicId: String, requesterUid: String = currentUid): UserProfile? {
        if (!NetworkConnectivityManager.isConnected()) {
            throw NoInternetException("No internet connection. Please connect to the internet and try again.")
        }
        val raw = publicId.trim()
        if (raw.isEmpty()) return null

        val isAdminRequester = checkIsAdmin(requesterUid)
        if (!isAdminRequester) {
            val res = searchMemberByIdSecure(raw).getOrNull()
            return if (res?.found == true) res.profile else null
        }

        // Admin lookup supports Member ID, UID, and displayName directly on /users
        val candidateKeys = buildMemberIdCandidates(raw)
        for (candidate in candidateKeys) {
            try {
                val qSnap = firestore.collection("users")
                    .whereEqualTo("memberId", candidate)
                    .limit(1).get(Source.SERVER).await()
                val doc = qSnap.documents.firstOrNull()
                if (doc != null) return UserProfileParser.fromSnapshot(doc)
            } catch (_: Exception) {}
            try {
                val qSnap2 = firestore.collection("users")
                    .whereEqualTo("publicUserId", candidate)
                    .limit(1).get(Source.SERVER).await()
                val doc2 = qSnap2.documents.firstOrNull()
                if (doc2 != null) return UserProfileParser.fromSnapshot(doc2)
            } catch (_: Exception) {}
        }
        try {
            val userSnap = firestore.collection("users").document(raw).get(Source.SERVER).await()
            if (userSnap.exists()) return UserProfileParser.fromSnapshot(userSnap)
        } catch (_: Exception) {}
        try {
            val nameSnap = firestore.collection("users")
                .whereEqualTo("displayName", raw)
                .limit(1).get(Source.SERVER).await()
            val doc = nameSnap.documents.firstOrNull()
            if (doc != null) return UserProfileParser.fromSnapshot(doc)
        } catch (_: Exception) {}
        return null
    }

    /**
     * Strict public projection synchronization used during registration/profile completion so
     * /public_profiles/{uid} and /public_user_index/{memberId} failures are surfaced cleanly
     * instead of silently leaving a newly registered user unsearchable.
     */
    private suspend fun syncPublicProjectionStrict(profile: UserProfile) {
        if (profile.userId.isBlank()) return
        val effectiveId = profile.effectiveMemberId.trim().uppercase(Locale.ROOT)
        val publicPayload = buildPublicProfilePayload(profile, effectiveId)
        try {
            firestore.collection("public_profiles")
                .document(profile.userId)
                .set(publicPayload, SetOptions.merge()).await()
        } catch (e: FirebaseFirestoreException) {
            Log.e("BondlyRepo", "Public profile sync failed (${e.code}): ${e.message}")
            throw mapFirestoreWriteException("publishing your public profile", e)
        }

        if (effectiveId.isNotBlank()) {
            val indexDoc = PublicUserIndex(
                memberId = effectiveId,
                publicUserId = effectiveId,
                userId = profile.userId,
                displayName = profile.displayName,
                city = profile.city,
                state = profile.state,
                bio = profile.bio,
                interests = profile.interests,
                gender = profile.gender,
                age = profile.age,
                photoUrl = profile.profilePhotoUrls.firstOrNull() ?: "",
                isOnline = profile.isOnline,
                lastActiveAt = profile.lastActiveAt
            )
            try {
                firestore.collection("public_user_index")
                    .document(effectiveId)
                    .set(indexDoc, SetOptions.merge()).await()
            } catch (e: FirebaseFirestoreException) {
                Log.e("BondlyRepo", "Member ID search index sync failed (${e.code}): ${e.message}")
                throw mapFirestoreWriteException("updating the Member ID search directory", e)
            }
        }
    }

    private fun buildPublicProfilePayload(profile: UserProfile, effectiveId: String): Map<String, Any> {
        val cleanPhotos = profile.profilePhotoUrls.filter { it.isNotBlank() }
        val nowTs = Timestamp.now()
        val publicPayload = mutableMapOf<String, Any>(
            "userId" to profile.userId,
            "memberId" to effectiveId,
            "publicUserId" to effectiveId,
            "displayName" to profile.displayName,
            "age" to profile.age,
            "bio" to profile.bio,
            "gender" to profile.gender,
            "interests" to profile.interests,
            "city" to profile.city,
            "state" to profile.state,
            "profilePhotoUrls" to cleanPhotos,
            "primaryPhotoUrl" to (cleanPhotos.firstOrNull() ?: ""),
            "primaryPhotoIndex" to 0,
            "photoUrl" to (cleanPhotos.firstOrNull() ?: ""),
            "totalPhotoCount" to cleanPhotos.size,
            "datingPreference" to profile.datingPreference.ifBlank { "Everyone" },
            "profileCompleted" to profile.profileCompleted,
            "verificationStatus" to profile.verificationStatus.ifBlank { "unverified" },
            "accountStatus" to profile.accountStatus.ifBlank { "active" },
            "allowCallsFrom" to profile.allowCallsFrom.ifBlank { "matches" },
            "showOnlineStatus" to profile.showOnlineStatus,
            "isOnline" to profile.isOnline,
            "userLevel" to profile.userLevel.coerceAtLeast(1),
            "createdAt" to (profile.createdAt ?: nowTs),
            "updatedAt" to nowTs
        )
        profile.lastActiveAt?.let { publicPayload["lastActiveAt"] = it }
        return publicPayload
    }

    /**
     * Synchronizes strictly sanitized public profile fields (NEVER phone numbers, DOB, or FCM tokens)
     * into /public_profiles/{uid} and /public_user_index/{memberId}.
     */
    suspend fun syncPublicProjection(profile: UserProfile) {
        if (profile.userId.isBlank()) return
        val effectiveId = profile.effectiveMemberId.trim().uppercase(Locale.ROOT)
        try {
            val publicPayload = buildPublicProfilePayload(profile, effectiveId)
            firestore.collection("public_profiles")
                .document(profile.userId)
                .set(publicPayload, SetOptions.merge()).await()
        } catch (e: Exception) {
            Log.w("BondlyRepo", "syncPublicProjection(public_profiles) note: ${e.message}")
        }
        healPublicUserIndex(profile)
    }

    suspend fun healPublicUserIndex(profile: UserProfile) {
        val effectiveId = profile.effectiveMemberId.trim().uppercase(Locale.ROOT)
        if (effectiveId.isNotBlank() && profile.userId.isNotBlank()) {
            try {
                val indexDoc = PublicUserIndex(
                    memberId = effectiveId,
                    publicUserId = effectiveId,
                    userId = profile.userId,
                    displayName = profile.displayName,
                    city = profile.city,
                    state = profile.state,
                    bio = profile.bio,
                    interests = profile.interests,
                    gender = profile.gender,
                    age = profile.age,
                    photoUrl = profile.profilePhotoUrls.firstOrNull() ?: "",
                    isOnline = profile.isOnline,
                    lastActiveAt = profile.lastActiveAt
                )
                firestore.collection("public_user_index")
                    .document(effectiveId)
                    .set(indexDoc, SetOptions.merge()).await()
            } catch (_: Exception) {}
        }
    }

    private fun parseCallableProfile(fallbackUid: String, raw: Map<String, Any?>): UserProfile {
        val normalized = raw.toMutableMap()
        // Convert epoch millis returned by Cloud Functions to Firestore Timestamps
        (raw["lastActiveAtMillis"] as? Number)?.toLong()?.takeIf { it > 0L }?.let {
            normalized["lastActiveAt"] = Timestamp(Date(it))
        }
        (raw["createdAtMillis"] as? Number)?.toLong()?.takeIf { it > 0L }?.let {
            normalized["createdAt"] = Timestamp(Date(it))
        }
        // Strip any private keys defensively
        normalized.remove("maskedMobileNumber")
        normalized.remove("mobileNumber")
        normalized.remove("phoneNumber")
        normalized.remove("phone")
        normalized.remove("dob")
        normalized.remove("fcmTokens")
        return UserProfileParser.fromMap(fallbackUid, normalized)
    }

    /**
     * Gets or creates an administrative direct communication channel with any user.
     * Allows authorized admins to initiate communication without requiring mutual match.
     */
    suspend fun getOrCreateAdminMatch(targetUid: String): Result<Match> {
        val myUid = currentUid
        val cleanTarget = targetUid.trim()
        if (myUid.isEmpty()) return Result.failure(Exception("Not logged in"))
        if (cleanTarget.isEmpty() || myUid == cleanTarget) {
            return Result.failure(Exception("Invalid recipient."))
        }
        if (!checkIsAdmin(myUid)) {
            return Result.failure(Exception("Unauthorized: Admin communication access required"))
        }

        return try {
            val myProfile = getProfile(myUid)
            if (myProfile != null && !isAccountActive(myProfile.accountStatus)) {
                return Result.failure(Exception("Your account is currently suspended or inactive."))
            }
            val targetProfile = getProfile(cleanTarget)
                ?: return Result.failure(Exception("Recipient profile is unavailable or no longer active."))
            if (!isAccountActive(targetProfile.accountStatus)) {
                return Result.failure(Exception("Cannot contact a suspended or inactive account."))
            }
            if (isBlockedPairServer(myUid, cleanTarget)) {
                return Result.failure(Exception("Communication is unavailable because this user is blocked."))
            }

            val canonicalId = BondlyMatchKeyHelper.canonicalMatchId(myUid, cleanTarget)
            val canonicalSnap = firestore.collection("matches").document(canonicalId).get(Source.SERVER).await()
            parseMatchSnapshotSafely(canonicalSnap)?.let { return Result.success(it) }

            val adminMatchId = "admin_${myUid}_$cleanTarget"
            val adminSnap = firestore.collection("matches").document(adminMatchId).get(Source.SERVER).await()
            parseMatchSnapshotSafely(adminSnap)?.let { return Result.success(it) }

            val reverseAdminSnap = firestore.collection("matches").document("admin_${cleanTarget}_$myUid").get(Source.SERVER).await()
            parseMatchSnapshotSafely(reverseAdminSnap)?.let { return Result.success(it) }

            val q1 = firestore.collection("matches")
                .whereEqualTo("user1Id", myUid)
                .whereEqualTo("user2Id", cleanTarget)
                .limit(1).get(Source.SERVER).await()
            parseMatchSnapshotSafely(q1.documents.firstOrNull())?.let { return Result.success(it) }

            val q2 = firestore.collection("matches")
                .whereEqualTo("user1Id", cleanTarget)
                .whereEqualTo("user2Id", myUid)
                .limit(1).get(Source.SERVER).await()
            parseMatchSnapshotSafely(q2.documents.firstOrNull())?.let { return Result.success(it) }

            val adminMatch = Match(
                id = adminMatchId,
                user1Id = myUid,
                user2Id = cleanTarget,
                user1Name = (myProfile?.displayName ?: "Admin").take(80),
                user2Name = targetProfile.displayName.ifBlank { "User" }.take(80),
                user1Photo = (myProfile?.profilePhotoUrls?.firstOrNull() ?: "").take(1000),
                user2Photo = (targetProfile.profilePhotoUrls.firstOrNull() ?: "").take(1000),
                users = listOf(myUid, cleanTarget),
                lastMessage = "Official Admin Communication",
                lastMessageSenderId = myUid,
                lastMessageTimestamp = Timestamp.now(),
                unreadCounts = mapOf(myUid to 0, cleanTarget to 0),
                createdAt = Timestamp.now()
            )
            firestore.collection("matches").document(adminMatchId).set(adminMatch).await()
            Result.success(adminMatch)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // =========================================================================
    // 2. DISCOVERY & 48-HOUR HIDE RULE
    // =========================================================================

    suspend fun getExcludedUserIds(myUid: String): Set<String> {
        if (!NetworkConnectivityManager.isConnected()) return emptySet()
        val excluded = mutableSetOf<String>()
        val now = Timestamp.now()

        // 1. Rejections (48 hour hide)
        try {
            val rejSnap = firestore.collection("rejections")
                .whereEqualTo("rejectorUid", myUid)
                .get(Source.SERVER).await()
            for (doc in rejSnap.documents) {
                val rej = doc.toObject(Rejection::class.java)
                if (rej != null && rej.expiresAt != null && rej.expiresAt.seconds > now.seconds) {
                    excluded.add(rej.rejectedUid)
                }
            }
        } catch (_: Exception) {}

        // 2. Blocks (both directions)
        try {
            val blockSnap = firestore.collection("blocks")
                .whereEqualTo("blockerUid", myUid)
                .get(Source.SERVER).await()
            for (doc in blockSnap.documents) {
                doc.getString("blockedUid")?.let { excluded.add(it) }
            }
            val blockedBySnap = firestore.collection("blocks")
                .whereEqualTo("blockedUid", myUid)
                .get(Source.SERVER).await()
            for (doc in blockedBySnap.documents) {
                doc.getString("blockerUid")?.let { excluded.add(it) }
            }
        } catch (_: Exception) {}

        // 3. Confirmed Matches
        try {
            val matchSnap = firestore.collection("matches")
                .whereArrayContains("users", myUid)
                .get(Source.SERVER).await()
            for (doc in matchSnap.documents) {
                val m = doc.toObject(Match::class.java)
                if (m != null) {
                    if (m.user1Id == myUid) excluded.add(m.user2Id) else excluded.add(m.user1Id)
                }
            }
        } catch (_: Exception) {}

        // 4. Match Requests sent by me (pending, accepted, rejected)
        try {
            val sentReqSnap = firestore.collection("match_requests")
                .whereEqualTo("senderId", myUid)
                .get(Source.SERVER).await()
            for (doc in sentReqSnap.documents) {
                doc.getString("receiverId")?.let { excluded.add(it) }
            }
        } catch (_: Exception) {}

        // 5. Match Requests received by me (pending or accepted)
        try {
            val recReqSnap = firestore.collection("match_requests")
                .whereEqualTo("receiverId", myUid)
                .get(Source.SERVER).await()
            for (doc in recReqSnap.documents) {
                val status = doc.getString("status")
                if (status == "pending" || status == "accepted") {
                    doc.getString("senderId")?.let { excluded.add(it) }
                }
            }
        } catch (_: Exception) {}

        // 6. Likes sent by me
        try {
            val likeSnap = firestore.collection("likes")
                .whereEqualTo("fromUserId", myUid)
                .get(Source.SERVER).await()
            for (doc in likeSnap.documents) {
                doc.getString("toUserId")?.let { excluded.add(it) }
            }
        } catch (_: Exception) {}

        return excluded
    }

    /**
     * Smart Discover Profile Rotation (Server-enforced).
     * Calls getDiscoverRecommendations Cloud Function which enforces:
     * - Strict male <-> female gender policy from the caller's server profile
     * - Max 10 new profile impressions per day (Asia/Kolkata) for regular users (admins exempt)
     * - 7-day new-user boost (~40% cap) mixed fairly with unseen & rotated profiles
     * - Excludes self, incomplete (<5 photos), disabled/banned, blocks (both directions),
     *   already matched, active 48h rejections, and pending requests
     * - Indexed paginated queries (never downloads entire collection)
     */
    suspend fun fetchDiscoverRecommendations(
        excludeIds: List<String> = emptyList(),
        batchSize: Int = DAILY_DISCOVER_LIMIT
    ): Result<DiscoverBatchResult> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        val myUid = currentUid
        if (myUid.isEmpty()) return Result.failure(Exception("Not logged in"))

        // Primary path: Cloud Function
        try {
            val res = functions
                .getHttpsCallable("getDiscoverRecommendations")
                .call(
                    mapOf(
                        "excludeIds" to excludeIds.distinct().take(100),
                        "batchSize" to batchSize.coerceIn(1, DAILY_DISCOVER_LIMIT)
                    )
                )
                .await()
            val data = res.getData() as? Map<*, *>
            if (data != null) {
                val rawProfiles = data["profiles"] as? List<*> ?: emptyList<Any>()
                val parsedProfiles = rawProfiles.mapNotNull { entry ->
                    @Suppress("UNCHECKED_CAST")
                    val map = entry as? Map<String, Any?> ?: return@mapNotNull null
                    val uid = (map["userId"] as? String).orEmpty()
                    if (uid.isBlank() || uid == myUid) null else parseCallableProfile(uid, map)
                }.distinctBy { it.userId }
                val verifiedProfiles = filterAuthoritativeActiveProfiles(parsedProfiles)

                return Result.success(
                    DiscoverBatchResult(
                        profiles = verifiedProfiles,
                        remainingDailyImpressions = (data["remainingDailyImpressions"] as? Number)?.toInt() ?: 0,
                        dailyLimit = (data["dailyLimit"] as? Number)?.toInt() ?: DAILY_DISCOVER_LIMIT,
                        usedToday = (data["usedToday"] as? Number)?.toInt() ?: 0,
                        limitReached = data["limitReached"] as? Boolean ?: false,
                        dateKey = (data["dateKey"] as? String) ?: AsiaKolkataTime.todayDateKey(),
                        isUnlimited = data["isUnlimited"] as? Boolean ?: false,
                        message = (data["message"] as? String).orEmpty()
                    )
                )
            }
        } catch (e: Exception) {
            Log.w("BondlyRepo", "getDiscoverRecommendations callable fallback: ${e.message}")
        }

        // Gender-enforced paginated fallback on /public_profiles (never downloads entire collection)
        return try {
            val myProfile = getProfile(myUid)
                ?: return Result.failure(Exception("Profile not found. Please complete your profile."))
            val targetGenders = GenderDiscoveryPolicy.allowedTargetGendersFor(myProfile.gender, myProfile.datingPreference)
            if (targetGenders.isEmpty()) {
                return Result.success(
                    DiscoverBatchResult(
                        profiles = emptyList(),
                        remainingDailyImpressions = 0,
                        dailyLimit = DAILY_DISCOVER_LIMIT,
                        usedToday = 0,
                        limitReached = false,
                        dateKey = AsiaKolkataTime.todayDateKey(),
                        message = "Please set a valid gender (Male, Female, or Non-binary) in your profile to discover matches."
                    )
                )
            }

            val isAdmin = checkIsAdmin(myUid)
            val dateKey = AsiaKolkataTime.todayDateKey()
            val usageSnap = try {
                firestore.collection("users").document(myUid)
                    .collection("daily_usage").document(dateKey)
                    .get(Source.SERVER).await()
            } catch (_: Exception) { null }
            val usedToday = if (usageSnap != null && usageSnap.exists()) {
                (usageSnap.getLong("discoverImpressionsCount") ?: 0L).toInt()
            } else 0

            val remaining = if (isAdmin) DAILY_DISCOVER_LIMIT else (DAILY_DISCOVER_LIMIT - usedToday).coerceAtLeast(0)
            if (!isAdmin && remaining <= 0) {
                return Result.success(
                    DiscoverBatchResult(
                        profiles = emptyList(),
                        remainingDailyImpressions = 0,
                        dailyLimit = DAILY_DISCOVER_LIMIT,
                        usedToday = usedToday,
                        limitReached = true,
                        dateKey = dateKey,
                        isUnlimited = false,
                        message = "You've viewed all 10 profiles for today. New recommendations unlock at 12:00 AM IST."
                    )
                )
            }

            val hardExcluded = getExcludedUserIds(myUid).toMutableSet().apply { add(myUid) }
            val sessionExcluded = excludeIds.toSet()
            val maxToTake = minOf(batchSize.coerceIn(1, DAILY_DISCOVER_LIMIT), remaining)

            val candidatePool = mutableListOf<UserProfile>()
            val seenIds = mutableSetOf<String>()

            fun collectEligible(docs: List<com.google.firebase.firestore.DocumentSnapshot>) {
                for (doc in docs) {
                    if (doc.id == myUid || doc.id in hardExcluded || doc.id in seenIds) continue
                    val parsedCandidate = UserProfileParser.fromSnapshot(doc) ?: continue
                    val candidate = canonicalizeProfileUserId(parsedCandidate, doc.id)
                    val statusOk = DiscoverCreditPolicy.isProfileEligibleStatus(
                        candidate.accountStatus,
                        candidate.profileCompleted
                    )
                    if (
                        candidate.userId != myUid &&
                        candidate.userId !in hardExcluded &&
                        statusOk &&
                        candidate.displayName.isNotBlank() &&
                        candidate.age >= 18 &&
                        candidate.profilePhotoUrls.isNotEmpty() &&
                        GenderDiscoveryPolicy.isEligibleDiscoverGender(
                            myProfile.gender,
                            candidate.gender,
                            myProfile.datingPreference
                        )
                    ) {
                        seenIds.add(candidate.userId)
                        candidatePool.add(candidate)
                    }
                }
            }

            // 1) Try composite-indexed query first (paginated, max 60 docs)
            var indexedWorked = false
            try {
                val indexedSnap = firestore.collection("public_profiles")
                    .whereEqualTo("accountStatus", "active")
                    .whereEqualTo("profileCompleted", true)
                    .whereIn("gender", targetGenders.take(30))
                    .orderBy("createdAt", Query.Direction.DESCENDING)
                    .limit(60)
                    .get(Source.SERVER).await()
                indexedWorked = true
                collectEligible(indexedSnap.documents)
            } catch (e: Exception) {
                Log.w("BondlyRepo", "Discover primary indexed query fallback: ${e.message}")
            }

            // 2) Index-resilient paginated fallback using auto-indexed single-field query (max 3 pages x 60 docs)
            if (!indexedWorked || candidatePool.size < maxToTake) {
                var cursor: com.google.firebase.firestore.DocumentSnapshot? = null
                for (page in 0 until 3) {
                    if (candidatePool.size >= maxToTake * 3) break
                    var q = firestore.collection("public_profiles")
                        .whereEqualTo("profileCompleted", true)
                        .limit(60)
                    if (cursor != null) {
                        q = q.startAfter(cursor)
                    }
                    val snap = q.get(Source.SERVER).await()
                    if (snap.isEmpty) break
                    collectEligible(snap.documents)
                    cursor = snap.documents.lastOrNull()
                    if (snap.documents.size < 60) break
                }
            }

            // Prefer profiles not excluded by current refresh session; verify every candidate
            // against the authoritative Firestore server so deleted or disabled accounts never appear.
            val freshFirst = candidatePool.filter { it.userId !in sessionExcluded }
            val orderedCandidates = (if (freshFirst.isNotEmpty()) freshFirst else candidatePool)
                .distinctBy { it.userId }
                .sortedByDescending { it.createdAt?.seconds ?: 0L }
                .take(maxToTake * 2)
            val chosen = filterAuthoritativeActiveProfiles(orderedCandidates).take(maxToTake)

            // Never deduct Discover credits when opening, loading, refreshing, or retrying Discover.
            // Credits are deducted atomically strictly on intentional profile actions via
            // consumeDiscoverCreditForAction().
            val finalRemaining = if (isAdmin) DAILY_DISCOVER_LIMIT else (DAILY_DISCOVER_LIMIT - usedToday).coerceAtLeast(0)
            Result.success(
                DiscoverBatchResult(
                    profiles = chosen,
                    remainingDailyImpressions = finalRemaining,
                    dailyLimit = DAILY_DISCOVER_LIMIT,
                    usedToday = usedToday,
                    limitReached = !isAdmin && finalRemaining <= 0,
                    dateKey = dateKey,
                    isUnlimited = isAdmin,
                    message = if (chosen.isEmpty()) {
                        "No new compatible profiles are available right now. Check back later or refresh."
                    } else ""
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private val discoverCreditMutex = Mutex()
    private val chargedDiscoverProfilesByDate = mutableMapOf<String, MutableSet<String>>()

    data class DiscoverCreditUpdate(
        val usedToday: Int,
        val remainingToday: Int,
        val dailyLimit: Int,
        val limitReached: Boolean,
        val wasCharged: Boolean,
        val isUnlimited: Boolean
    )

    /**
     * Atomically deducts exactly 1 Discover credit for an intentional profile action
     * (pass, swipe up to pass, match request, super like).
     *
     * Idempotent per (uid, dateKey, targetUid) so duplicate taps, retries, or recompositions
     * can never double-charge. Verified admins are exempt. Deleted targets never deduct.
     */
    suspend fun consumeDiscoverCreditForAction(
        targetUid: String,
        isTargetDeleted: Boolean = false
    ): Result<DiscoverCreditUpdate> {
        val cleanTarget = targetUid.trim()
        val myUid = currentUid
        if (myUid.isEmpty()) {
            return Result.failure(Exception("Not logged in"))
        }
        val isAdmin = checkIsAdmin(myUid)
        if (isAdmin) {
            return Result.success(
                DiscoverCreditUpdate(
                    usedToday = 0,
                    remainingToday = DAILY_DISCOVER_LIMIT,
                    dailyLimit = DAILY_DISCOVER_LIMIT,
                    limitReached = false,
                    wasCharged = false,
                    isUnlimited = true
                )
            )
        }
        if (isTargetDeleted || cleanTarget.isEmpty()) {
            val dateKey = AsiaKolkataTime.todayDateKey()
            val usageSnap = try {
                firestore.collection("users").document(myUid)
                    .collection("daily_usage").document(dateKey)
                    .get(Source.SERVER).await()
            } catch (_: Exception) { null }
            val currentUsed = (usageSnap?.getLong("discoverImpressionsCount") ?: 0L).toInt()
            val rem = (DAILY_DISCOVER_LIMIT - currentUsed).coerceAtLeast(0)
            return Result.success(
                DiscoverCreditUpdate(
                    usedToday = currentUsed,
                    remainingToday = rem,
                    dailyLimit = DAILY_DISCOVER_LIMIT,
                    limitReached = rem <= 0,
                    wasCharged = false,
                    isUnlimited = false
                )
            )
        }
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect and try again."))
        }

        return discoverCreditMutex.withLock {
            try {
                val dateKey = AsiaKolkataTime.todayDateKey()
                val cacheKey = "${myUid}_$dateKey"
                val chargedSet = chargedDiscoverProfilesByDate.getOrPut(cacheKey) { mutableSetOf() }
                val usageRef = firestore.collection("users").document(myUid)
                    .collection("daily_usage").document(dateKey)

                if (cleanTarget in chargedSet) {
                    val snap = usageRef.get(Source.SERVER).await()
                    val currentUsed = (snap.getLong("discoverImpressionsCount") ?: 0L).toInt()
                    val rem = (DAILY_DISCOVER_LIMIT - currentUsed).coerceAtLeast(0)
                    return@withLock Result.success(
                        DiscoverCreditUpdate(
                            usedToday = currentUsed,
                            remainingToday = rem,
                            dailyLimit = DAILY_DISCOVER_LIMIT,
                            limitReached = rem <= 0,
                            wasCharged = false,
                            isUnlimited = false
                        )
                    )
                }

                var wasCharged = false
                var limitHit = false
                val updatedUsed = firestore.runTransaction { tx ->
                    val snap = tx.get(usageRef)
                    val existingCount = if (snap.exists()) {
                        (snap.getLong("discoverImpressionsCount") ?: 0L).toInt()
                    } else 0
                    val decision = DiscoverCreditPolicy.evaluateActionCredit(
                        targetUid = cleanTarget,
                        usedToday = existingCount,
                        isAdmin = false,
                        isTargetDeleted = false,
                        alreadyChargedProfileIds = chargedSet,
                        dailyLimit = DAILY_DISCOVER_LIMIT
                    )
                    when (decision) {
                        is DiscoverCreditPolicy.Decision.LimitReached -> {
                            limitHit = true
                            existingCount
                        }
                        is DiscoverCreditPolicy.Decision.NoCharge -> existingCount
                        is DiscoverCreditPolicy.Decision.ChargeOne -> {
                            val nowTs = Timestamp.now()
                            if (!snap.exists()) {
                                tx.set(
                                    usageRef,
                                    mapOf(
                                        "dateKey" to dateKey,
                                        "messagesSent" to 0,
                                        "connectedCallsCount" to 0,
                                        "discoverImpressionsCount" to decision.nextUsedCount,
                                        "updatedAt" to nowTs
                                    )
                                )
                            } else {
                                tx.update(
                                    usageRef,
                                    mapOf(
                                        "dateKey" to dateKey,
                                        "discoverImpressionsCount" to decision.nextUsedCount,
                                        "updatedAt" to nowTs
                                    )
                                )
                            }
                            wasCharged = true
                            decision.nextUsedCount
                        }
                    }
                }.await()

                if (wasCharged) {
                    chargedSet.add(cleanTarget)
                }
                val remaining = (DAILY_DISCOVER_LIMIT - updatedUsed).coerceAtLeast(0)
                if (limitHit) {
                    Result.failure(Exception("You've reached your daily Discover limit ($DAILY_DISCOVER_LIMIT/$DAILY_DISCOVER_LIMIT). New profiles unlock at 12:00 AM IST."))
                } else {
                    Result.success(
                        DiscoverCreditUpdate(
                            usedToday = updatedUsed,
                            remainingToday = remaining,
                            dailyLimit = DAILY_DISCOVER_LIMIT,
                            limitReached = remaining <= 0,
                            wasCharged = wasCharged,
                            isUnlimited = false
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    fun observeDiscoveryUsers(myGender: String, myPreference: String): Flow<List<UserProfile>> = callbackFlow {
        val myUid = currentUid
        val targetGenders = GenderDiscoveryPolicy.allowedTargetGendersFor(myGender, myPreference)
        if (myUid.isEmpty() || targetGenders.isEmpty()) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }

        var exclusionJob: Job? = null
        val reg = firestore.collection("public_profiles")
            .whereEqualTo("profileCompleted", true)
            .limit(60)
            .addSnapshotListener(MetadataChanges.EXCLUDE) { snapshot, error ->
                if (error != null) {
                    Log.e("BondlyRepo", "observeDiscoveryUsers snapshot error: ${error.message}")
                    trySend(emptyList())
                    return@addSnapshotListener
                }

                if (snapshot != null && snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected()) {
                    trySend(emptyList())
                    return@addSnapshotListener
                }

                val genderFiltered = snapshot?.documents?.mapNotNull { doc ->
                    UserProfileParser.fromSnapshot(doc)?.let { canonicalizeProfileUserId(it, doc.id) }
                }?.filter { candidate ->
                    candidate.userId != myUid &&
                        DiscoverCreditPolicy.isProfileEligibleStatus(
                            candidate.accountStatus,
                            candidate.profileCompleted
                        ) &&
                        candidate.displayName.isNotBlank() &&
                        candidate.age >= 18 &&
                        candidate.profilePhotoUrls.isNotEmpty() &&
                        GenderDiscoveryPolicy.isEligibleDiscoverGender(myGender, candidate.gender, myPreference)
                } ?: emptyList()

                // Cancel any previous in-flight exclusion job so stale snapshots containing
                // deleted profiles can never overwrite newer snapshots.
                exclusionJob?.cancel()
                exclusionJob = launch {
                    val excluded = getExcludedUserIds(myUid)
                    val prelim = genderFiltered.filter { it.userId !in excluded }.distinctBy { it.userId }
                    val eligible = filterAuthoritativeActiveProfiles(prelim)
                    trySend(eligible)
                }
            }
        awaitClose {
            exclusionJob?.cancel()
            reg.remove()
        }
    }

    /**
     * Rejects a match request from senderUid (e.g. from Notifications or PublicProfile).
     * Creates a 48-hour Discover cooldown, marks match_requests/{senderUid}_{myUid} as rejected,
     * updates the notification actionStatus, and notifies the sender with:
     * "Your match request was declined by the user."
     */
    suspend fun rejectMatchRequest(
        senderUid: String,
        notificationId: String = "",
        requestId: String = ""
    ): Result<Unit> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        val myUid = currentUid
        if (myUid.isEmpty()) return Result.failure(Exception("Not logged in"))
        if (senderUid.isBlank() || senderUid == myUid) return Result.failure(Exception("Invalid sender"))

        // Primary path: transactional Cloud Function
        try {
            val payload = mutableMapOf<String, Any>(
                "senderUid" to senderUid,
                "action" to "reject",
                "notificationId" to notificationId
            )
            if (requestId.isNotBlank()) {
                payload["requestId"] = requestId
            }
            functions.getHttpsCallable("respondToMatchRequest")
                .call(payload)
                .await()
            return Result.success(Unit)
        } catch (e: FirebaseFunctionsException) {
            if (BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(e.code, e.message)) {
                return Result.failure(Exception(e.message ?: "Unable to decline match request."))
            }
            Log.w("BondlyRepo", "respondToMatchRequest(reject) callable fallback (${e.code}): ${e.message}")
        } catch (e: Exception) {
            Log.w("BondlyRepo", "respondToMatchRequest(reject) callable fallback: ${e.message}")
        }

        // Verified Firestore fallback path
        return try {
            val nowTs = Timestamp.now()
            val reqSnap = resolveIncomingMatchRequest(
                senderUid = senderUid,
                receiverUid = myUid,
                preferredRequestId = requestId
            )
            if (reqSnap == null || !reqSnap.exists()) {
                reconcileMatchRequestNotifications(myUid, senderUid, notificationId, "resolved", nowTs)
                return Result.failure(Exception("This match request is no longer available."))
            }

            val parsedReq = MatchRequestParser.fromSnapshot(reqSnap)
                ?: return Result.failure(Exception("This match request is no longer available."))
            if (parsedReq.receiverId != myUid) {
                return Result.failure(Exception("You are not authorized to reject this match request."))
            }
            val currentStatus = parsedReq.status
            if (currentStatus != "pending") {
                reconcileMatchRequestNotifications(myUid, senderUid, notificationId, currentStatus, nowTs)
                return if (currentStatus == "rejected") {
                    Result.success(Unit)
                } else {
                    Result.failure(Exception("This match request was already $currentStatus."))
                }
            }

            // 1) Atomically mark request as rejected (never creates a match) & record 48h cooldown
            val rejectionDocId = "${myUid}_$senderUid"
            val expiryTs = Timestamp(Date(System.currentTimeMillis() + REJECTION_COOLDOWN_MS))
            val rejection = Rejection(
                id = rejectionDocId,
                rejectorUid = myUid,
                rejectedUid = senderUid,
                rejectedAt = nowTs,
                expiresAt = expiryTs
            )
            val batch = firestore.batch()
            batch.update(reqSnap.reference, mapOf("status" to "rejected", "updatedAt" to nowTs))
            batch.set(firestore.collection("rejections").document(rejectionDocId), rejection)
            batch.commit().await()

            // 2) Reconcile ALL pending match_request notifications from senderUid
            reconcileMatchRequestNotifications(myUid, senderUid, notificationId, "rejected", nowTs)

            // 3) Notify sender that request was declined (non-fatal if notification fails)
            val myProfile = getProfile(myUid)
            createNotification(
                targetUid = senderUid,
                title = "Match Request Declined",
                message = MATCH_REJECTED_NOTIFICATION_MESSAGE,
                type = "match_rejected",
                targetId = reqSnap.id,
                senderName = myProfile?.displayName ?: "",
                senderPhotoUrl = myProfile?.profilePhotoUrls?.firstOrNull() ?: ""
            )

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(Exception(BondlyErrorClassifier.getUserFriendlyMessage(e)))
        }
    }

    private suspend fun reconcileMatchRequestNotifications(
        ownerUid: String,
        senderUid: String,
        specificNotificationId: String,
        newActionStatus: String,
        nowTs: Timestamp
    ) {
        val updates = mapOf(
            "read" to true,
            "delivered" to true,
            "deliveryStatus" to "read",
            "actionStatus" to newActionStatus,
            "readAt" to nowTs
        )
        if (specificNotificationId.isNotBlank()) {
            try {
                firestore.collection("users").document(ownerUid)
                    .collection("notifications").document(specificNotificationId)
                    .update(updates).await()
            } catch (_: Exception) {}
        }
        try {
            val pendingSnap = firestore.collection("users").document(ownerUid)
                .collection("notifications")
                .whereEqualTo("type", "match_request")
                .whereEqualTo("targetId", senderUid)
                .get(Source.SERVER).await()
            for (doc in pendingSnap.documents) {
                if (doc.id == specificNotificationId) continue
                val existingStatus = doc.getString("actionStatus")
                if (existingStatus != newActionStatus || doc.getBoolean("read") != true) {
                    try {
                        doc.reference.update(updates).await()
                    } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
    }

    /**
     * Saves a 48-hour rejection record for the target profile from Discover Pass.
     * The profile is hidden from Discover for exactly 48 hours, then automatically eligible again.
     * If a pending incoming match request existed from targetUid, it is rejected and the sender is notified.
     */
    suspend fun rejectUser(targetUid: String): Result<Unit> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            val myUid = currentUid
            if (myUid.isEmpty()) return Result.failure(Exception("Not logged in"))

            // Check if targetUid had a pending match request to us -> handle via rejectMatchRequest so sender is notified
            val pendingReqId = "${targetUid}_$myUid"
            val pendingSnap = try {
                firestore.collection("match_requests").document(pendingReqId).get(Source.SERVER).await()
            } catch (_: Exception) { null }

            if (pendingSnap != null && pendingSnap.exists() && pendingSnap.getString("status") == "pending") {
                return rejectMatchRequest(targetUid)
            }

            val docId = "${myUid}_$targetUid"
            val nowMillis = System.currentTimeMillis()
            val expiryMillis = nowMillis + REJECTION_COOLDOWN_MS // Exactly 48 hours

            val rejection = Rejection(
                id = docId,
                rejectorUid = myUid,
                rejectedUid = targetUid,
                rejectedAt = Timestamp.now(),
                expiresAt = Timestamp(Date(expiryMillis))
            )
            firestore.collection("rejections").document(docId).set(rejection).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // =========================================================================
    // 3. MATCH REQUEST & MUTUAL MATCH WORKFLOW
    // =========================================================================

    /**
     * Initiates a Match/Interest request via transactional Cloud Function (with Firestore fallback).
     * If targetUid has already sent a pending request to myUid, this creates ONE unique MUTUAL MATCH.
     */
    suspend fun sendLike(targetUid: String, type: String = "like"): Result<Boolean> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        val myUid = currentUid
        if (myUid.isEmpty()) return Result.failure(Exception("Not logged in"))
        if (targetUid == myUid) return Result.failure(Exception("Cannot match with yourself"))

        // Primary path: transactional Cloud Function
        try {
            val res = functions.getHttpsCallable("sendMatchRequest")
                .call(mapOf("targetUid" to targetUid, "type" to type))
                .await()
            val data = res.getData() as? Map<*, *>
            val isMutual = data?.get("isMutual") as? Boolean ?: false
            return Result.success(isMutual)
        } catch (e: FirebaseFunctionsException) {
            // Only surface genuine business errors from a deployed Cloud Function; fall back to Firestore on Spark / undeployed functions.
            if (BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(e.code, e.message)) {
                return Result.failure(Exception(e.message ?: "Unable to send match request."))
            }
            Log.w("BondlyRepo", "sendMatchRequest callable fallback (${e.code}): ${e.message}")
        } catch (e: Exception) {
            Log.w("BondlyRepo", "sendMatchRequest callable fallback: ${e.message}")
        }

        // Fallback path using Firestore
        return try {
            val myProfile = getProfile(myUid) ?: return Result.failure(Exception("My profile not found"))
            val targetProfile = getPublicProfile(targetUid) ?: return Result.failure(Exception("Target profile not found"))

            // Enforce block checks in both directions
            val blockedByMe = try {
                firestore.collection("blocks").document("${myUid}_$targetUid").get(Source.SERVER).await().exists()
            } catch (_: Exception) { false }
            val blockedMe = try {
                firestore.collection("blocks").document("${targetUid}_$myUid").get(Source.SERVER).await().exists()
            } catch (_: Exception) { false }
            if (blockedByMe || blockedMe) {
                return Result.failure(Exception("Cannot send a match request because this user is blocked."))
            }

            val matchId = BondlyMatchKeyHelper.canonicalMatchId(myUid, targetUid)
            val existingMatchSnap = firestore.collection("matches").document(matchId).get(Source.SERVER).await()
            if (existingMatchSnap.exists()) {
                return Result.failure(Exception("You are already matched with ${targetProfile.displayName}"))
            }

            val reqId = "${myUid}_$targetUid"
            val existingReqSnap = firestore.collection("match_requests").document(reqId).get(Source.SERVER).await()
            if (existingReqSnap.exists() && existingReqSnap.getString("status") == "pending") {
                return Result.failure(Exception("Match request is already pending for ${targetProfile.displayName}"))
            }

            val isAdmin = checkIsAdmin(myUid)
            val chargeMatchRequest = !isAdmin && BcoinPolicy.activeConfig.matchRequestDeductionsEnabled
            val matchRequestCost = BcoinPolicy.activeConfig.matchRequestCost

            // Verify target profile still exists and is active right before charging/writing
            if (!verifyPublicProfileActive(targetUid)) {
                return Result.failure(Exception("This profile is no longer available."))
            }

            val reverseReqId = "${targetUid}_$myUid"
            val reverseReqRef = firestore.collection("match_requests").document(reverseReqId)
            val reverseLikeRef = firestore.collection("likes").document(reverseReqId)
            val matchRef = firestore.collection("matches").document(matchId)
            val reqRef = firestore.collection("match_requests").document(reqId)
            val likeRef = firestore.collection("likes").document(reqId)

            val reverseReqSnap = reverseReqRef.get(Source.SERVER).await()
            val reverseLikeSnap = reverseLikeRef.get(Source.SERVER).await()

            val isMutual = (reverseReqSnap.exists() && reverseReqSnap.getString("status") == "pending") ||
                reverseLikeSnap.exists()

            val nowTs = Timestamp.now()
            val reasonText = if (targetProfile.displayName.isNotBlank()) {
                "Match request sent to ${targetProfile.displayName}"
            } else {
                "Match request sent"
            }

            if (isMutual) {
                val u1 = if (myUid < targetUid) myUid else targetUid
                val u2 = if (myUid < targetUid) targetUid else myUid
                val p1 = if (u1 == myUid) myProfile else targetProfile
                val p2 = if (u2 == myUid) myProfile else targetProfile

                val match = Match(
                    id = matchId,
                    user1Id = u1,
                    user2Id = u2,
                    user1Name = p1.displayName,
                    user2Name = p2.displayName,
                    user1Photo = p1.profilePhotoUrls.firstOrNull() ?: "",
                    user2Photo = p2.profilePhotoUrls.firstOrNull() ?: "",
                    user1MemberId = p1.effectiveMemberId,
                    user2MemberId = p2.effectiveMemberId,
                    users = listOf(u1, u2),
                    lastMessage = "",
                    lastMessageSenderId = "",
                    lastMessageTimestamp = nowTs,
                    unreadCounts = mapOf(u1 to 0, u2 to 0),
                    createdAt = nowTs
                )
                val matchRequest = MatchRequest(
                    id = reqId,
                    senderId = myUid,
                    receiverId = targetUid,
                    senderName = myProfile.displayName,
                    senderPhotoUrl = myProfile.profilePhotoUrls.firstOrNull() ?: "",
                    senderAge = myProfile.age,
                    senderCity = myProfile.city,
                    senderBio = myProfile.bio,
                    status = "accepted",
                    createdAt = nowTs,
                    updatedAt = nowTs
                )

                try {
                    firestore.runTransaction { tx ->
                        // READ PHASE
                        val existingMatch = tx.get(matchRef)
                        if (existingMatch.exists()) return@runTransaction
                        val freshReverseReq = tx.get(reverseReqRef)
                        val debitPlan = if (chargeMatchRequest) {
                            bcoinRepository.readDebitPlanInTransaction(
                                tx = tx,
                                userId = myUid,
                                txId = BcoinPolicy.matchRequestTxId(reqId),
                                type = BcoinTransactionType.MATCH_REQUEST,
                                cost = matchRequestCost,
                                reason = reasonText,
                                referenceId = reqId
                            )
                        } else null

                        // WRITE PHASE
                        tx.set(matchRef, match)
                        if (freshReverseReq.exists() && freshReverseReq.getString("status") == "pending") {
                            tx.update(reverseReqRef, mapOf("status" to "accepted", "updatedAt" to nowTs))
                        }
                        tx.set(reqRef, matchRequest)
                        if (debitPlan != null) {
                            bcoinRepository.applyDebitPlanInTransaction(tx, debitPlan)
                        }
                    }.await()
                } catch (txErr: InsufficientBcoinException) {
                    throw txErr
                } catch (batchErr: Exception) {
                    // Handle concurrent mutual-match race idempotently without creating duplicates
                    val concurrentSnap = try {
                        matchRef.get(Source.SERVER).await()
                    } catch (_: Exception) { null }
                    if (concurrentSnap == null || !concurrentSnap.exists()) {
                        throw batchErr
                    }
                }

                reconcileMatchRequestNotifications(myUid, targetUid, "", "accepted", nowTs)

                createNotification(
                    targetUid = targetUid,
                    title = "New Match!",
                    message = "${myProfile.displayName} matched with you! Start a conversation now.",
                    type = "match_accepted",
                    targetId = matchId,
                    senderName = myProfile.displayName,
                    senderPhotoUrl = myProfile.profilePhotoUrls.firstOrNull() ?: "",
                    senderId = myUid
                )
                createNotification(
                    targetUid = myUid,
                    title = "New Match!",
                    message = "You matched with ${targetProfile.displayName}! Start chatting now.",
                    type = "match_accepted",
                    targetId = matchId,
                    senderName = targetProfile.displayName,
                    senderPhotoUrl = targetProfile.profilePhotoUrls.firstOrNull() ?: "",
                    senderId = targetUid
                )
                Result.success(true)
            } else {
                val matchRequest = MatchRequest(
                    id = reqId,
                    senderId = myUid,
                    receiverId = targetUid,
                    senderName = myProfile.displayName,
                    senderPhotoUrl = myProfile.profilePhotoUrls.firstOrNull() ?: "",
                    senderAge = myProfile.age,
                    senderCity = myProfile.city,
                    senderBio = myProfile.bio,
                    status = "pending",
                    createdAt = nowTs,
                    updatedAt = nowTs
                )
                val like = Like(
                    id = reqId,
                    fromUserId = myUid,
                    toUserId = targetUid,
                    type = type,
                    createdAt = nowTs
                )

                // Atomically persist match_request, like, and exact 1 Bcoin debit in ONE transaction
                firestore.runTransaction { tx ->
                    // READ PHASE
                    val existingReq = tx.get(reqRef)
                    if (existingReq.exists() && existingReq.getString("status") == "pending") {
                        return@runTransaction
                    }
                    val debitPlan = if (chargeMatchRequest) {
                        bcoinRepository.readDebitPlanInTransaction(
                            tx = tx,
                            userId = myUid,
                            txId = BcoinPolicy.matchRequestTxId(reqId),
                            type = BcoinTransactionType.MATCH_REQUEST,
                            cost = matchRequestCost,
                            reason = reasonText,
                            referenceId = reqId
                        )
                    } else null

                    // WRITE PHASE
                    tx.set(reqRef, matchRequest)
                    tx.set(likeRef, like)
                    if (debitPlan != null) {
                        bcoinRepository.applyDebitPlanInTransaction(tx, debitPlan)
                    }
                }.await()

                val senderDisplayName = myProfile.displayName.ifBlank { "Someone" }
                try {
                    createNotification(
                        targetUid = targetUid,
                        title = "New Match Request",
                        message = "$senderDisplayName sent you a match request.",
                        type = "match_request",
                        targetId = myUid,
                        senderName = senderDisplayName,
                        senderPhotoUrl = myProfile.profilePhotoUrls.firstOrNull() ?: "",
                        actionStatus = "pending",
                        throwOnFailure = false
                    )
                } catch (notifErr: Exception) {
                    Log.w("BondlyRepo", "Non-fatal match request notification error: ${notifErr.message}")
                }
                Result.success(false)
            }
        } catch (e: InsufficientBcoinException) {
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Resolves an incoming match request document on Firestore server by checking:
     * 1) Explicit preferredRequestId (if passed from Alerts/Pending list)
     * 2) Canonical deterministic document ID `{senderUid}_{receiverUid}`
     * 3) Scoped query (`receiverId == receiverUid && senderId == senderUid`) for legacy non-deterministic IDs.
     */
    private suspend fun resolveIncomingMatchRequest(
        senderUid: String,
        receiverUid: String,
        preferredRequestId: String = ""
    ): DocumentSnapshot? {
        val canonicalId = BondlyMatchKeyHelper.canonicalRequestId(senderUid, receiverUid)

        if (preferredRequestId.isNotBlank() && preferredRequestId != canonicalId) {
            try {
                val snap = firestore.collection("match_requests")
                    .document(preferredRequestId)
                    .get(Source.SERVER)
                    .await()
                if (snap.exists() &&
                    snap.getString("senderId") == senderUid &&
                    snap.getString("receiverId") == receiverUid
                ) {
                    return snap
                }
            } catch (e: Exception) {
                Log.w("BondlyRepo", "resolveIncomingMatchRequest preferredId lookup failed: ${e.message}")
            }
        }

        try {
            val canonicalSnap = firestore.collection("match_requests")
                .document(canonicalId)
                .get(Source.SERVER)
                .await()
            if (canonicalSnap.exists()) {
                return canonicalSnap
            }
        } catch (e: Exception) {
            Log.w("BondlyRepo", "resolveIncomingMatchRequest canonical lookup failed: ${e.message}")
        }

        // Legacy fallback: query by receiverId + senderId (permitted by firestore.rules for receiver)
        return try {
            val querySnap = firestore.collection("match_requests")
                .whereEqualTo("receiverId", receiverUid)
                .whereEqualTo("senderId", senderUid)
                .limit(5)
                .get(Source.SERVER)
                .await()
            querySnap.documents.firstOrNull { it.getString("status") == "pending" }
                ?: querySnap.documents.firstOrNull()
        } catch (e: Exception) {
            Log.w("BondlyRepo", "resolveIncomingMatchRequest query lookup failed: ${e.message}")
            null
        }
    }

    private fun parseMatchSnapshotSafely(snapshot: DocumentSnapshot?): Match? {
        if (snapshot == null || !snapshot.exists()) return null
        val estimate = DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
        return try {
            val u1 = snapshot.getString("user1Id")?.trim().orEmpty()
            val u2 = snapshot.getString("user2Id")?.trim().orEmpty()
            val rawUsers = (snapshot.get("users") as? List<*>)
                ?.mapNotNull { (it as? String)?.trim()?.takeIf { s -> s.isNotEmpty() } }
                ?.distinct()
                .orEmpty()

            val resolvedU1 = u1.ifBlank { rawUsers.getOrNull(0).orEmpty() }
            val resolvedU2 = u2.ifBlank { rawUsers.firstOrNull { it != resolvedU1 }.orEmpty() }
            if (resolvedU1.isBlank() || resolvedU2.isBlank() || resolvedU1 == resolvedU2) return null

            val normalizedUsers = if (rawUsers.contains(resolvedU1) && rawUsers.contains(resolvedU2)) {
                rawUsers
            } else {
                listOf(resolvedU1, resolvedU2)
            }

            val unreadMap = (snapshot.get("unreadCounts") as? Map<*, *>)
                ?.mapNotNull { (k, v) ->
                    val key = k as? String ?: return@mapNotNull null
                    val count = (v as? Number)?.toInt()?.coerceAtLeast(0) ?: 0
                    key to count
                }?.toMap() ?: emptyMap()

            val createdTs = snapshot.getTimestamp("createdAt", estimate)
            val lastMsgTs = snapshot.getTimestamp("lastMessageTimestamp", estimate)

            Match(
                id = snapshot.getString("id")?.trim().orEmpty().ifBlank { snapshot.id },
                user1Id = resolvedU1,
                user2Id = resolvedU2,
                user1Name = snapshot.getString("user1Name")?.trim().orEmpty(),
                user2Name = snapshot.getString("user2Name")?.trim().orEmpty(),
                user1Photo = snapshot.getString("user1Photo")?.trim().orEmpty(),
                user2Photo = snapshot.getString("user2Photo")?.trim().orEmpty(),
                user1MemberId = snapshot.getString("user1MemberId")?.trim().orEmpty(),
                user2MemberId = snapshot.getString("user2MemberId")?.trim().orEmpty(),
                users = normalizedUsers,
                lastMessage = snapshot.getString("lastMessage")?.trim().orEmpty(),
                lastMessageSenderId = snapshot.getString("lastMessageSenderId")?.trim().orEmpty(),
                lastMessageTimestamp = lastMsgTs,
                unreadCounts = unreadMap,
                createdAt = createdTs
            )
        } catch (e: Exception) {
            Log.w("BondlyRepo", "parseMatchSnapshotSafely failed for ${snapshot.id}: ${e.message}")
            null
        }
    }

    suspend fun acceptMatchRequest(
        senderUid: String,
        notificationId: String = "",
        requestId: String = ""
    ): Result<Match> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        val myUid = currentUid
        if (myUid.isEmpty()) return Result.failure(Exception("Not logged in"))
        if (senderUid.isBlank() || senderUid == myUid) return Result.failure(Exception("Invalid sender"))

        val canonicalMatchId = BondlyMatchKeyHelper.canonicalMatchId(myUid, senderUid)

        // Primary path: transactional Cloud Function (when deployed)
        try {
            val payload = mutableMapOf<String, Any>(
                "senderUid" to senderUid,
                "action" to "accept",
                "notificationId" to notificationId
            )
            if (requestId.isNotBlank()) {
                payload["requestId"] = requestId
            }
            val res = functions.getHttpsCallable("respondToMatchRequest")
                .call(payload)
                .await()
            val data = res.getData() as? Map<*, *>
            val matchId = (data?.get("matchId") as? String)?.takeIf { it.isNotBlank() } ?: canonicalMatchId
            val matchSnap = firestore.collection("matches").document(matchId).get(Source.SERVER).await()
            val createdMatch = parseMatchSnapshotSafely(matchSnap)
            if (createdMatch != null) {
                return Result.success(createdMatch)
            }
        } catch (e: FirebaseFunctionsException) {
            // Only surface genuine business errors from a deployed function.
            // Undeployed Cloud Functions return Code.NOT_FOUND ("NOT_FOUND") and MUST fall back to Firestore.
            if (BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(e.code, e.message)) {
                return Result.failure(Exception(e.message ?: "Unable to accept match request."))
            }
            Log.w("BondlyRepo", "respondToMatchRequest(accept) callable fallback (${e.code}): ${e.message}")
        } catch (e: Exception) {
            Log.w("BondlyRepo", "respondToMatchRequest(accept) callable fallback: ${e.message}")
        }

        // Verified Firestore transactional/atomic batch fallback path
        return try {
            val nowTs = Timestamp.now()
            val blockedByMe = try {
                firestore.collection("blocks").document("${myUid}_$senderUid").get(Source.SERVER).await().exists()
            } catch (_: Exception) { false }
            val blockedMe = try {
                firestore.collection("blocks").document("${senderUid}_$myUid").get(Source.SERVER).await().exists()
            } catch (_: Exception) { false }
            if (blockedByMe || blockedMe) {
                return Result.failure(Exception("Cannot accept a match request from a blocked user."))
            }

            val u1 = if (myUid < senderUid) myUid else senderUid
            val u2 = if (myUid < senderUid) senderUid else myUid
            val matchRef = firestore.collection("matches").document(canonicalMatchId)
            val existingMatchSnap = matchRef.get(Source.SERVER).await()
            val existingMatch = parseMatchSnapshotSafely(existingMatchSnap)

            val reqSnap = resolveIncomingMatchRequest(
                senderUid = senderUid,
                receiverUid = myUid,
                preferredRequestId = requestId
            )

            // Handle missing/stale request gracefully without ever fabricating an unauthorized match
            if (reqSnap == null || !reqSnap.exists()) {
                if (existingMatch != null) {
                    reconcileMatchRequestNotifications(myUid, senderUid, notificationId, "accepted", nowTs)
                    return Result.success(existingMatch)
                }
                reconcileMatchRequestNotifications(myUid, senderUid, notificationId, "resolved", nowTs)
                return Result.failure(Exception("This match request is no longer available."))
            }

            val parsedReq = MatchRequestParser.fromSnapshot(reqSnap)
                ?: return Result.failure(Exception("This match request is no longer available."))

            if (parsedReq.receiverId != myUid) {
                return Result.failure(Exception("You are not authorized to accept this match request."))
            }

            val currentStatus = parsedReq.status
            if (currentStatus != "pending") {
                reconcileMatchRequestNotifications(myUid, senderUid, notificationId, currentStatus, nowTs)
                if (currentStatus == "accepted" && existingMatch != null) {
                    return Result.success(existingMatch)
                }
                val friendlyState = if (currentStatus == "rejected") "declined" else currentStatus
                return Result.failure(Exception("This match request was already $friendlyState."))
            }

            val myProfile = getProfile(myUid)
            val senderProfile = getPublicProfile(senderUid)

            val myDisplayName = BondlyMatchKeyHelper.resolveParticipantDisplayName(
                profileName = myProfile?.displayName,
                fallbackName = currentUser?.displayName
            )
            val myPhotoUrl = BondlyMatchKeyHelper.resolveParticipantPhotoUrl(
                profilePhotos = myProfile?.profilePhotoUrls,
                fallbackPhoto = ""
            )
            val senderDisplayName = BondlyMatchKeyHelper.resolveParticipantDisplayName(
                profileName = senderProfile?.displayName,
                fallbackName = parsedReq.senderName
            )
            val senderPhotoUrl = BondlyMatchKeyHelper.resolveParticipantPhotoUrl(
                profilePhotos = senderProfile?.profilePhotoUrls,
                fallbackPhoto = parsedReq.senderPhotoUrl
            )

            val myMemberId = myProfile?.effectiveMemberId.orEmpty()
            val senderMemberId = senderProfile?.effectiveMemberId.orEmpty()

            val match = existingMatch ?: Match(
                id = canonicalMatchId,
                user1Id = u1,
                user2Id = u2,
                user1Name = if (u1 == myUid) myDisplayName else senderDisplayName,
                user2Name = if (u2 == myUid) myDisplayName else senderDisplayName,
                user1Photo = if (u1 == myUid) myPhotoUrl else senderPhotoUrl,
                user2Photo = if (u2 == myUid) myPhotoUrl else senderPhotoUrl,
                user1MemberId = if (u1 == myUid) myMemberId else senderMemberId,
                user2MemberId = if (u2 == myUid) myMemberId else senderMemberId,
                users = listOf(u1, u2),
                lastMessage = "",
                lastMessageSenderId = "",
                lastMessageTimestamp = nowTs,
                unreadCounts = mapOf(u1 to 0, u2 to 0),
                createdAt = nowTs
            )

            val reverseReqId = BondlyMatchKeyHelper.canonicalRequestId(myUid, senderUid)
            val revSnap = try {
                firestore.collection("match_requests").document(reverseReqId).get(Source.SERVER).await()
            } catch (_: Exception) { null }

            // Atomically create the single canonical mutual match + transition request(s) to "accepted"
            try {
                val batch = firestore.batch()
                if (existingMatch == null) {
                    batch.set(matchRef, match)
                }
                batch.update(reqSnap.reference, mapOf("status" to "accepted", "updatedAt" to nowTs))
                if (revSnap != null && revSnap.exists() && revSnap.getString("status") == "pending") {
                    batch.update(revSnap.reference, mapOf("status" to "accepted", "updatedAt" to nowTs))
                }
                batch.commit().await()
            } catch (batchErr: Exception) {
                // Concurrent accept race: if the canonical match now exists on server, reconcile idempotently
                val concurrentSnap = try {
                    matchRef.get(Source.SERVER).await()
                } catch (_: Exception) { null }
                val concurrentMatch = parseMatchSnapshotSafely(concurrentSnap)
                if (concurrentMatch != null) {
                    try {
                        reqSnap.reference.update(mapOf("status" to "accepted", "updatedAt" to nowTs)).await()
                    } catch (_: Exception) {}
                    reconcileMatchRequestNotifications(myUid, senderUid, notificationId, "accepted", nowTs)
                    return Result.success(concurrentMatch)
                }
                throw batchErr
            }

            reconcileMatchRequestNotifications(myUid, senderUid, notificationId, "accepted", nowTs)

            // Notify BOTH users (non-fatal if notification write fails after match is already created)
            createNotification(
                targetUid = senderUid,
                title = "Match Accepted!",
                message = "$myDisplayName accepted your match request! Start a conversation now.",
                type = "match_accepted",
                targetId = canonicalMatchId,
                senderName = myDisplayName,
                senderPhotoUrl = myPhotoUrl,
                senderId = myUid
            )
            createNotification(
                targetUid = myUid,
                title = "New Match!",
                message = "You matched with $senderDisplayName! Start a conversation now.",
                type = "match_accepted",
                targetId = canonicalMatchId,
                senderName = senderDisplayName,
                senderPhotoUrl = senderPhotoUrl,
                senderId = senderUid
            )

            Result.success(match)
        } catch (e: Exception) {
            Log.e("BondlyRepo", "acceptMatchRequest(senderUid=$senderUid) failed: ${e.message}", e)
            Result.failure(Exception(BondlyErrorClassifier.getUserFriendlyMessage(e)))
        }
    }

    /**
     * Real-time stream of pending incoming match requests for the current user.
     * Keeps Notifications screen synchronized even if a notification doc was delayed or acted on elsewhere.
     */
    fun observePendingIncomingMatchRequests(uid: String = currentUid): Flow<List<MatchRequest>> = callbackFlow {
        if (uid.isEmpty()) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }
        val reg = firestore.collection("match_requests")
            .whereEqualTo("receiverId", uid)
            .whereEqualTo("status", "pending")
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) {
                    Log.w("BondlyRepo", "observePendingIncomingMatchRequests error: ${error.message}")
                    return@addSnapshotListener
                }
                if (snapshot != null) {
                    if (snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected()) {
                        return@addSnapshotListener
                    }
                    val list = snapshot.documents.mapNotNull { doc ->
                        try {
                            MatchRequestParser.fromSnapshot(doc)
                        } catch (e: Exception) {
                            Log.w("BondlyRepo", "Skipping malformed match_request doc=${doc.id}: ${e.message}")
                            null
                        }
                    }.sortedByDescending { it.createdAt?.seconds ?: 0L }
                    trySend(list)
                }
            }
        awaitClose { reg.remove() }
    }

    fun observeMatchRequest(senderUid: String, receiverUid: String): Flow<MatchRequest?> = callbackFlow {
        val reqId = "${senderUid}_$receiverUid"
        val reg = firestore.collection("match_requests").document(reqId)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) {
                    Log.w("BondlyRepo", "observeMatchRequest($reqId) error: ${error.message}")
                    return@addSnapshotListener
                }
                if (snapshot != null) {
                    if (snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected()) {
                        return@addSnapshotListener
                    }
                    val parsed = try {
                        MatchRequestParser.fromSnapshot(snapshot)
                    } catch (e: Exception) {
                        Log.w("BondlyRepo", "Malformed match_request doc=$reqId: ${e.message}")
                        null
                    }
                    trySend(parsed)
                }
            }
        awaitClose { reg.remove() }
    }

    fun observeMatchBetween(user1Id: String, user2Id: String): Flow<Match?> = callbackFlow {
        val matchId = BondlyMatchKeyHelper.canonicalMatchId(user1Id, user2Id)
        val reg = firestore.collection("matches").document(matchId)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) {
                    Log.w("BondlyRepo", "observeMatchBetween($matchId) error: ${error.message}")
                    return@addSnapshotListener
                }
                if (snapshot != null) {
                    if (snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected()) {
                        return@addSnapshotListener
                    }
                    trySend(parseMatchSnapshotSafely(snapshot))
                }
            }
        awaitClose { reg.remove() }
    }

    // =========================================================================
    // 4. OBSERVING MATCHES & CONVERSATIONS
    // =========================================================================

    /**
     * Real-time mutual matches stream with full backward compatibility and zero silent wipes:
     * - Observes modern `users array-contains myUid` AND legacy `user1Id == myUid` / `user2Id == myUid`
     *   in parallel so BOTH users always see every mutual match immediately without restart/relogin.
     * - Observes bidirectional blocks in real time (no per-snapshot overlapping `Source.SERVER` races).
     * - Deduplicates by canonical user-pair ID so duplicate records can never appear.
     * - Emits genuine Loading / Loaded / Error states so permission or connectivity issues surface with Retry.
     */
    fun observeMatchesState(): Flow<MatchesUiState> = callbackFlow {
        val myUid = currentUid
        if (myUid.isEmpty()) {
            trySend(MatchesUiState.Loaded(emptyList()))
            close()
            return@callbackFlow
        }

        trySend(MatchesUiState.Loading)

        val stateLock = Any()
        var byUsersArray: Map<String, Match> = emptyMap()
        var byUser1: Map<String, Match> = emptyMap()
        var byUser2: Map<String, Match> = emptyMap()
        var blockedByMe: Set<String> = emptySet()
        var blockedMe: Set<String> = emptySet()

        var usersArraySucceeded = false
        var user1Succeeded = false
        var user2Succeeded = false
        var usersArrayError: FirebaseFirestoreException? = null
        var user1Error: FirebaseFirestoreException? = null
        var user2Error: FirebaseFirestoreException? = null

        fun emitMergedLocked() {
            val anySuccess = usersArraySucceeded || user1Succeeded || user2Succeeded
            if (!anySuccess) {
                val primaryErr = usersArrayError ?: user1Error ?: user2Error
                if (primaryErr != null && usersArrayError != null && user1Error != null && user2Error != null) {
                    val friendly = if (primaryErr.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                        "Unable to load your matches right now. Please try again."
                    } else {
                        BondlyErrorClassifier.getUserFriendlyMessage(primaryErr)
                    }
                    trySend(MatchesUiState.Error(friendly))
                }
                return
            }

            val allBlocked = blockedByMe + blockedMe
            val merged = mergeAndDeduplicateMatches(
                myUid = myUid,
                sources = listOf(byUsersArray.values, byUser1.values, byUser2.values),
                blockedUids = allBlocked
            )
            trySend(MatchesUiState.Loaded(merged))
        }

        val usersReg = firestore.collection("matches")
            .whereArrayContains("users", myUid)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                synchronized(stateLock) {
                    if (error != null) {
                        Log.w("BondlyRepo", "observeMatches(users) error: ${error.code} ${error.message}")
                        usersArrayError = error
                        emitMergedLocked()
                        return@addSnapshotListener
                    }
                    if (snapshot != null) {
                        if (snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected() && snapshot.isEmpty) {
                            return@addSnapshotListener
                        }
                        usersArrayError = null
                        usersArraySucceeded = true
                        byUsersArray = snapshot.documents
                            .mapNotNull { parseMatchSnapshotSafely(it) }
                            .associateBy { it.id }
                        emitMergedLocked()
                    }
                }
            }

        val user1Reg = firestore.collection("matches")
            .whereEqualTo("user1Id", myUid)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                synchronized(stateLock) {
                    if (error != null) {
                        Log.w("BondlyRepo", "observeMatches(user1Id) error: ${error.code} ${error.message}")
                        user1Error = error
                        emitMergedLocked()
                        return@addSnapshotListener
                    }
                    if (snapshot != null) {
                        if (snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected() && snapshot.isEmpty) {
                            return@addSnapshotListener
                        }
                        user1Error = null
                        user1Succeeded = true
                        byUser1 = snapshot.documents
                            .mapNotNull { parseMatchSnapshotSafely(it) }
                            .associateBy { it.id }
                        emitMergedLocked()
                    }
                }
            }

        val user2Reg = firestore.collection("matches")
            .whereEqualTo("user2Id", myUid)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                synchronized(stateLock) {
                    if (error != null) {
                        Log.w("BondlyRepo", "observeMatches(user2Id) error: ${error.code} ${error.message}")
                        user2Error = error
                        emitMergedLocked()
                        return@addSnapshotListener
                    }
                    if (snapshot != null) {
                        if (snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected() && snapshot.isEmpty) {
                            return@addSnapshotListener
                        }
                        user2Error = null
                        user2Succeeded = true
                        byUser2 = snapshot.documents
                            .mapNotNull { parseMatchSnapshotSafely(it) }
                            .associateBy { it.id }
                        emitMergedLocked()
                    }
                }
            }

        val blocksOutReg = firestore.collection("blocks")
            .whereEqualTo("blockerUid", myUid)
            .addSnapshotListener(MetadataChanges.EXCLUDE) { snapshot, _ ->
                if (snapshot != null) {
                    synchronized(stateLock) {
                        blockedByMe = snapshot.documents
                            .mapNotNull { it.getString("blockedUid")?.trim()?.takeIf { s -> s.isNotEmpty() } }
                            .toSet()
                        emitMergedLocked()
                    }
                }
            }

        val blocksInReg = firestore.collection("blocks")
            .whereEqualTo("blockedUid", myUid)
            .addSnapshotListener(MetadataChanges.EXCLUDE) { snapshot, _ ->
                if (snapshot != null) {
                    synchronized(stateLock) {
                        blockedMe = snapshot.documents
                            .mapNotNull { it.getString("blockerUid")?.trim()?.takeIf { s -> s.isNotEmpty() } }
                            .toSet()
                        emitMergedLocked()
                    }
                }
            }

        awaitClose {
            usersReg.remove()
            user1Reg.remove()
            user2Reg.remove()
            blocksOutReg.remove()
            blocksInReg.remove()
        }
    }

    fun observeMatches(): Flow<List<Match>> = observeMatchesState().mapNotNull { state ->
        when (state) {
            is MatchesUiState.Loaded -> state.matches
            is MatchesUiState.Error -> emptyList()
            is MatchesUiState.Loading -> null
        }
    }

    // =========================================================================
    // 5. CHAT MESSAGING WITH SERVER-ENFORCED 20/DAY QUOTA, DELIVERY & SEEN STATUS
    // =========================================================================

    fun observeDailyUsage(uid: String = currentUid): Flow<DailyUsageQuota> = callbackFlow {
        if (uid.isEmpty()) {
            trySend(DailyUsageQuota(dateKey = AsiaKolkataTime.todayDateKey()))
            close()
            return@callbackFlow
        }
        val dateKey = AsiaKolkataTime.todayDateKey()
        var unlimited = isCurrentUserAdminCached()
        launch {
            unlimited = checkIsAdmin(uid)
            if (unlimited) {
                trySend(DailyUsageQuota(dateKey = dateKey, isUnlimited = true))
            }
        }
        val reg = firestore.collection("users").document(uid)
            .collection("daily_usage").document(dateKey)
            .addSnapshotListener(MetadataChanges.EXCLUDE) { snapshot, _ ->
                val messagesSent = (snapshot?.getLong("messagesSent") ?: 0L).toInt()
                val connectedCalls = (snapshot?.getLong("connectedCallsCount") ?: 0L).toInt()
                val discoverImpressions = (snapshot?.getLong("discoverImpressionsCount") ?: 0L).toInt()
                val countedIds = (snapshot?.get("countedCallIds") as? List<*>)
                    ?.filterIsInstance<String>() ?: emptyList()
                trySend(
                    DailyUsageQuota(
                        dateKey = dateKey,
                        messagesSent = messagesSent,
                        dailyMessageLimit = DAILY_MESSAGE_LIMIT,
                        connectedCallsCount = connectedCalls,
                        dailyCallLimit = DAILY_CALL_LIMIT,
                        discoverImpressionsCount = discoverImpressions,
                        dailyDiscoverLimit = DAILY_DISCOVER_LIMIT,
                        countedCallIds = countedIds,
                        isUnlimited = unlimited
                    )
                )
            }
        awaitClose { reg.remove() }
    }

    /**
     * Real-time conversation messages stream backed directly by Firestore `matches/{matchId}/messages`.
     *
     * Key guarantees:
     * - Does NOT use `.orderBy("localTimestamp")` in the query, which previously excluded any
     *   legacy or server-written message missing `localTimestamp`.
     * - Parses every document defensively via `ChatMessageParser.fromSnapshot` so a single
     *   malformed document never drops the entire conversation.
     * - Deduplicates by message ID and sorts chronologically by `effectiveTimestampMillis`.
     * - Emits genuine Loading / Loaded / Error states so permission or network issues surface cleanly.
     */
    fun observeMessagesState(matchId: String): Flow<ChatMessagesState> = callbackFlow {
        val cleanMatchId = matchId.trim()
        if (cleanMatchId.isEmpty()) {
            trySend(ChatMessagesState.Error("Invalid conversation ID."))
            close()
            return@callbackFlow
        }
        trySend(ChatMessagesState.Loading)

        val reg = firestore.collection("matches").document(cleanMatchId)
            .collection("messages")
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) {
                    Log.e("BondlyRepo", "observeMessagesState($cleanMatchId) error: ${error.code} ${error.message}", error)
                    val friendly = if (error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                        "You do not have permission to view messages in this conversation."
                    } else {
                        BondlyErrorClassifier.getUserFriendlyMessage(error)
                    }
                    trySend(ChatMessagesState.Error(friendly))
                    return@addSnapshotListener
                }
                if (snapshot != null) {
                    val viewerUid = currentUid
                    val parsed = snapshot.documents.mapNotNull { doc ->
                        try {
                            ChatMessageParser.fromSnapshot(doc)
                        } catch (e: Exception) {
                            Log.w("BondlyRepo", "Skipping malformed message ${doc.id} in $cleanMatchId: ${e.message}")
                            null
                        }
                    }
                    val ordered = ChatMessageParser.sortAndDeduplicate(parsed, viewerUid)
                    trySend(ChatMessagesState.Loaded(ordered))
                }
            }
        awaitClose { reg.remove() }
    }

    fun observeMessages(matchId: String): Flow<List<ChatMessage>> = callbackFlow {
        val job = launch {
            observeMessagesState(matchId).collect { state ->
                if (state is ChatMessagesState.Loaded) {
                    trySend(state.messages)
                }
            }
        }
        awaitClose { job.cancel() }
    }

    /**
     * Sends a chat message via the server-enforced sendChatMessage Cloud Function when deployed,
     * falling back to an atomic Firestore transaction strictly protected by firestore.rules
     * (only verified non-blocked match participants or admins, no sender impersonation, monotonic
     * 20 messages/day Asia/Kolkata quota). Failed sends never consume quota or fake delivery.
     */
    suspend fun sendMessage(
        matchId: String,
        text: String,
        imageUrl: String = "",
        clientMessageId: String = ""
    ): Result<Unit> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        val myUid = currentUid
        if (myUid.isEmpty()) return Result.failure(Exception("Not logged in"))
        val cleanMatchId = matchId.trim()
        if (cleanMatchId.isEmpty()) return Result.failure(Exception("Invalid conversation."))
        val cleanText = text.trim()
        val cleanImage = imageUrl.trim()
        if (cleanText.isEmpty() && cleanImage.isEmpty()) {
            return Result.failure(Exception("Cannot send an empty message."))
        }
        if (cleanText.length > 4000) {
            return Result.failure(Exception("Message is too long (maximum 4,000 characters)."))
        }
        if (cleanImage.length > 1500) {
            return Result.failure(Exception("Image URL exceeds maximum allowed length."))
        }

        // Defense-in-depth chat safety, contact protection, social contact & temp restriction check
        val isAdminPreCheck = try { checkIsAdmin(myUid) } catch (_: Exception) { false }
        if (!isAdminPreCheck) {
            val activeRestriction = getActiveChatRestrictionMessage(myUid)
            if (activeRestriction != null) {
                return Result.failure(Exception(activeRestriction))
            }
            if (cleanText.isNotEmpty()) {
                val decision = ChatSafetyModerationEngine.evaluateMessage(cleanText, isAdmin = false)
                if (decision.isBlocked) {
                    val outcome = reportChatSafetyViolation(
                        matchId = cleanMatchId,
                        recipientUidHint = "",
                        decision = decision
                    )
                    return Result.failure(
                        ChatModerationBlockedException(
                            decision = decision,
                            violationCount = outcome.first,
                            reportId = outcome.second
                        )
                    )
                }
            }
        }

        // Primary path: transactional Cloud Function (when deployed on Blaze)
        try {
            val payload = mutableMapOf<String, Any>(
                "matchId" to cleanMatchId,
                "text" to cleanText,
                "imageUrl" to cleanImage
            )
            if (clientMessageId.isNotBlank()) {
                payload["clientMessageId"] = clientMessageId.trim()
            }
            functions.getHttpsCallable("sendChatMessage")
                .call(payload)
                .await()
            return Result.success(Unit)
        } catch (e: FirebaseFunctionsException) {
            if (BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(e.code, e.message)) {
                return Result.failure(Exception(e.message ?: "Unable to send message."))
            }
            Log.w("BondlyRepo", "sendChatMessage callable fallback (${e.code}): ${e.message}")
        } catch (e: Exception) {
            Log.w("BondlyRepo", "sendChatMessage callable fallback: ${e.message}")
        }

        // Secure Firestore transactional fallback (enforced by firestore.rules on Spark & Blaze)
        return try {
            val isAdmin = checkIsAdmin(myUid)
            val dateKey = AsiaKolkataTime.todayDateKey()
            val matchRef = firestore.collection("matches").document(cleanMatchId)
            val usageRef = firestore.collection("users").document(myUid)
                .collection("daily_usage").document(dateKey)

            val preMatchSnap = matchRef.get(Source.SERVER).await()
            if (!preMatchSnap.exists()) {
                return Result.failure(Exception("Conversation not found."))
            }
            val u1 = preMatchSnap.getString("user1Id").orEmpty()
            val u2 = preMatchSnap.getString("user2Id").orEmpty()
            val usersList = (preMatchSnap.get("users") as? List<*>)?.filterIsInstance<String>()
                ?.takeIf { it.isNotEmpty() } ?: listOf(u1, u2).filter { it.isNotBlank() }

            val myProfile = getProfile(myUid)
            if (myProfile != null && !isAccountActive(myProfile.accountStatus)) {
                return Result.failure(Exception("Your account is currently suspended or inactive."))
            }

            if (myUid !in usersList) {
                return Result.failure(Exception("You are not a participant in this conversation."))
            }

            val isBcoinExemptAdmin = bcoinRepository.isVerifiedAdminRoleForBcoinExemption(myUid)
            val chargeMessage = !isBcoinExemptAdmin && BcoinPolicy.activeConfig.messageDeductionsEnabled
            val messageCost = BcoinPolicy.activeConfig.messageCost
            val recipientUid = usersList.firstOrNull { it != myUid }.orEmpty()
            if (recipientUid.isNotBlank()) {
                if (isBlockedPairServer(myUid, recipientUid)) {
                    return Result.failure(Exception("Messaging is unavailable because this user is blocked."))
                }
                if (isAdmin) {
                    val recipientProfile = getProfile(recipientUid)
                    if (recipientProfile == null || !isAccountActive(recipientProfile.accountStatus)) {
                        return Result.failure(Exception("Cannot send messages to a suspended or inactive account."))
                    }
                }
            }

            val sanitizedClientId = clientMessageId.trim()
                .takeIf { it.length in 1..128 && !it.contains('/') && !it.contains('\\') && it != "." && it != ".." }
            val msgRef = if (sanitizedClientId != null) {
                matchRef.collection("messages").document(sanitizedClientId)
            } else {
                matchRef.collection("messages").document()
            }
            val previewText = ChatMessageParser.previewTextForMatch(cleanText, cleanImage)
            var wasDuplicate = false

            firestore.runTransaction { tx ->
                val freshMatch = tx.get(matchRef)
                if (!freshMatch.exists()) {
                    throw Exception("Conversation no longer exists.")
                }
                if (sanitizedClientId != null && tx.get(msgRef).exists()) {
                    // Idempotent retry: message already persisted on server
                    wasDuplicate = true
                    return@runTransaction
                }

                val usageSnap = if (!isAdmin) tx.get(usageRef) else null
                val currentSent = if (usageSnap != null && usageSnap.exists()) {
                    (usageSnap.getLong("messagesSent") ?: 0L).toInt()
                } else 0

                if (!isAdmin && currentSent >= DAILY_MESSAGE_LIMIT) {
                    throw Exception("Daily message limit reached ($DAILY_MESSAGE_LIMIT/$DAILY_MESSAGE_LIMIT). Resets at 12:00 AM IST.")
                }

                // READ PHASE: Read Bcoin wallet and ledger tx BEFORE any writes in this transaction
                val debitPlan = if (chargeMessage) {
                    bcoinRepository.readDebitPlanInTransaction(
                        tx = tx,
                        userId = myUid,
                        txId = BcoinPolicy.messageTxId(msgRef.id),
                        type = BcoinTransactionType.MESSAGE_SENT,
                        cost = messageCost,
                        reason = "Message sent",
                        referenceId = msgRef.id
                    )
                } else null

                val nowTs = Timestamp.now()
                val nowMs = System.currentTimeMillis()
                val msgPayload = mapOf(
                    "id" to msgRef.id,
                    "matchId" to cleanMatchId,
                    "senderId" to myUid,
                    "text" to cleanText,
                    "imageUrl" to cleanImage,
                    "status" to "sent",
                    "deletedForEveryone" to false,
                    "deletedFor" to emptyList<String>(),
                    "localTimestamp" to nowMs,
                    "createdAt" to nowTs
                )
                tx.set(msgRef, msgPayload)

                val matchUpdates = mutableMapOf<String, Any>(
                    "lastMessage" to previewText,
                    "lastMessageSenderId" to myUid,
                    "lastMessageTimestamp" to nowTs
                )
                if (recipientUid.isNotBlank()) {
                    matchUpdates["unreadCounts.$recipientUid"] = FieldValue.increment(1)
                }
                tx.update(matchRef, matchUpdates)

                if (!isAdmin) {
                    val newCount = currentSent + 1
                    if (usageSnap == null || !usageSnap.exists()) {
                        tx.set(
                            usageRef,
                            mapOf(
                                "dateKey" to dateKey,
                                "messagesSent" to newCount,
                                "connectedCallsCount" to 0,
                                "discoverImpressionsCount" to 0,
                                "updatedAt" to nowTs
                            )
                        )
                    } else {
                        tx.update(
                            usageRef,
                            mapOf(
                                "dateKey" to dateKey,
                                "messagesSent" to newCount,
                                "updatedAt" to nowTs
                            )
                        )
                    }
                }

                // WRITE PHASE: Atomically deduct Bcoin + record immutable ledger entry
                if (debitPlan != null) {
                    bcoinRepository.applyDebitPlanInTransaction(tx, debitPlan)
                }
            }.await()

            // Deliver real-time in-app/tray chat notification to recipient (non-fatal after verified send)
            if (!wasDuplicate && recipientUid.isNotBlank()) {
                try {
                    val senderName = (
                        if (u1 == myUid) preMatchSnap.getString("user1Name") else preMatchSnap.getString("user2Name")
                    )?.takeIf { it.isNotBlank() }
                        ?: getProfile(myUid)?.displayName?.takeIf { it.isNotBlank() }
                        ?: "New Message"
                    val senderPhoto = (
                        if (u1 == myUid) preMatchSnap.getString("user1Photo") else preMatchSnap.getString("user2Photo")
                    ).orEmpty()
                    createNotification(
                        targetUid = recipientUid,
                        title = senderName.take(120),
                        message = previewText.ifBlank { "Sent you a message" }.take(240),
                        type = "chat",
                        targetId = cleanMatchId,
                        senderName = senderName.take(100),
                        senderPhotoUrl = senderPhoto.take(1000),
                        customId = "chat_${msgRef.id}"
                    )
                } catch (notifErr: Exception) {
                    Log.w("BondlyRepo", "Non-fatal chat notification error: ${notifErr.message}")
                }
            }

            Result.success(Unit)
        } catch (e: InsufficientBcoinException) {
            Result.failure(e)
        } catch (e: Exception) {
            Log.e("BondlyRepo", "sendMessage($cleanMatchId) failed: ${e.message}", e)
            val msg = e.message ?: "Failed to send message."
            if (msg.contains("PERMISSION_DENIED", ignoreCase = true)) {
                Result.failure(Exception("You do not have permission to send messages in this conversation."))
            } else {
                Result.failure(Exception(BondlyErrorClassifier.getUserFriendlyMessage(e)))
            }
        }
    }

    /**
     * Checks whether the signed-in user currently has an active moderator-applied
     * temporary chat restriction. Returns a readable message if restricted, else null.
     */
    private suspend fun getActiveChatRestrictionMessage(uid: String): String? {
        return try {
            val userSnap = firestore.collection("users").document(uid).get(Source.SERVER).await()
            val restrictedUntil = userSnap.getTimestamp("chatRestrictedUntil") ?: return null
            val nowMs = System.currentTimeMillis()
            val untilMs = restrictedUntil.toDate().time
            if (untilMs > nowMs) {
                val formatted = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(Date(untilMs))
                val reason = userSnap.getString("chatRestrictionReason").orEmpty()
                    .ifBlank { "Temporary chat restriction following safety review." }
                "Your chat access is temporarily restricted until $formatted. $reason"
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Records a high-confidence blocked phone-number attempt:
     * 1. Updates the sender's private monotonic violation counter (never suspends automatically).
     * 2. Saves a redacted moderation report in /contact_protection_reports (moderator-only read).
     * 3. Adds a persistent 'safety' warning notification to the sender's own inbox.
     *
     * Returns Pair(violationCount, reportId). Non-fatal on transient network failure so the
     * user is still blocked and warned immediately.
     */
    suspend fun reportBlockedContactAttempt(
        matchId: String,
        recipientUidHint: String = "",
        detection: ContactProtectionDetector.DetectionResult
    ): Pair<Int, String> {
        if (!detection.isBlocked) return 1 to ""
        val decision = ChatSafetyModerationEngine.ModerationDecision(
            isBlocked = true,
            shouldReport = true,
            category = ChatSafetyModerationEngine.ViolationCategory.PHONE_NUMBER,
            severity = ChatSafetyModerationEngine.SeverityLevel.MEDIUM,
            confidenceScore = detection.confidenceScore,
            reasonCode = detection.reasonCode,
            humanReason = detection.humanReason,
            redactedPreview = detection.redactedPreview,
            warningTitle = ContactProtectionDetector.WARNING_TITLE,
            warningBody = ContactProtectionDetector.WARNING_BODY,
            priority = "normal"
        )
        return reportChatSafetyViolation(matchId, recipientUidHint, decision)
    }

    /**
     * Records a blocked chat safety, abuse, phone-number, social-contact, or hashtag attempt:
     * 1. Updates the sender's private monotonic violation counter (never suspends automatically).
     * 2. Saves a redacted moderation report in /contact_protection_reports (moderator-only read)
     *    with category, severity, priority, reason, and redacted preview.
     * 3. Adds a persistent 'safety' warning notification to the sender's own inbox.
     */
    suspend fun reportChatSafetyViolation(
        matchId: String,
        recipientUidHint: String = "",
        decision: ChatSafetyModerationEngine.ModerationDecision
    ): Pair<Int, String> {
        val myUid = currentUid
        if (myUid.isEmpty() || !decision.shouldReport) return 1 to ""

        val cleanMatchId = matchId.trim()
        val nowTs = Timestamp.now()
        var violationCount = 1

        // 1. Track repeat violations in sender's private safety document (Spark-compatible)
        try {
            val safetyRef = firestore.collection("users").document(myUid)
                .collection("private").document("contact_safety")
            firestore.runTransaction { tx ->
                val snap = tx.get(safetyRef)
                val prev = if (snap.exists()) (snap.getLong("violationCount") ?: 0L).toInt() else 0
                val next = prev + 1
                violationCount = next
                tx.set(
                    safetyRef,
                    mapOf(
                        "userId" to myUid,
                        "violationCount" to next,
                        "lastViolationAt" to nowTs,
                        "lastCategory" to decision.category.wireValue,
                        "lastSeverity" to decision.severity.wireValue,
                        "lastReasonCode" to decision.reasonCode.take(60),
                        "updatedAt" to nowTs
                    ),
                    SetOptions.merge()
                )
            }.await()
        } catch (e: Exception) {
            Log.w("BondlyRepo", "Non-fatal safety counter update failed: ${e.message}")
        }

        // 2. Resolve recipient UID from match document if not provided
        var recipientUid = recipientUidHint.trim()
        if (recipientUid.isEmpty() && cleanMatchId.isNotEmpty()) {
            try {
                val matchSnap = firestore.collection("matches").document(cleanMatchId).get(Source.SERVER).await()
                val u1 = matchSnap.getString("user1Id").orEmpty()
                val u2 = matchSnap.getString("user2Id").orEmpty()
                val usersList = (matchSnap.get("users") as? List<*>)?.filterIsInstance<String>()
                    ?.takeIf { it.isNotEmpty() } ?: listOf(u1, u2).filter { it.isNotBlank() }
                recipientUid = usersList.firstOrNull { it != myUid }.orEmpty()
            } catch (e: Exception) {
                Log.w("BondlyRepo", "Could not resolve recipient for safety report: ${e.message}")
            }
        }

        // 3. Submit redacted report to /contact_protection_reports (strictly moderator-only read)
        val reportRef = firestore.collection("contact_protection_reports").document()
        val reportId = reportRef.id
        val isEscalated = decision.severity == ChatSafetyModerationEngine.SeverityLevel.HIGH || violationCount >= 2
        if (cleanMatchId.isNotEmpty() && recipientUid.isNotEmpty() && recipientUid != myUid) {
            try {
                val reportPayload = mapOf(
                    "id" to reportId,
                    "senderUid" to myUid,
                    "recipientUid" to recipientUid,
                    "matchId" to cleanMatchId,
                    "category" to decision.category.wireValue,
                    "severity" to decision.severity.wireValue,
                    "detectionReason" to decision.humanReason.take(300),
                    "matchedPatternType" to decision.reasonCode.take(60),
                    "confidence" to if (decision.confidenceScore >= 80) "HIGH" else "MEDIUM",
                    "confidenceScore" to decision.confidenceScore.coerceIn(0, 100),
                    "redactedPreview" to decision.redactedPreview.take(500),
                    "violationCount" to violationCount.coerceAtLeast(1),
                    "priority" to if (isEscalated) "escalated" else "normal",
                    "status" to "pending",
                    "actionTaken" to "none",
                    "createdAt" to nowTs,
                    "updatedAt" to nowTs
                )
                reportRef.set(reportPayload).await()
            } catch (e: Exception) {
                Log.w("BondlyRepo", "Non-fatal contact_protection_reports create failed: ${e.message}")
            }
        }

        // 4. Add persistent 'safety' warning notification to the sender's own inbox
        try {
            val warningMessage = ChatSafetyModerationEngine.warningTextForDecision(decision, violationCount)
            createNotification(
                targetUid = myUid,
                title = decision.warningTitle.ifBlank { ChatSafetyModerationEngine.COMMUNITY_SAFETY_TITLE },
                message = warningMessage.take(500),
                type = "safety",
                targetId = cleanMatchId,
                senderName = "Mini Match Safety",
                customId = "safety_warn_$reportId",
                senderId = "system"
            )
        } catch (e: Exception) {
            Log.w("BondlyRepo", "Non-fatal safety warning notification failed: ${e.message}")
        }

        return violationCount to reportId
    }

    suspend fun markMessageAsDelivered(matchId: String, messageId: String) {
        try {
            firestore.collection("matches").document(matchId)
                .collection("messages").document(messageId)
                .update(
                    mapOf(
                        "status" to "delivered",
                        "deliveredAt" to Timestamp.now()
                    )
                ).await()
        } catch (_: Exception) {}
    }

    /**
     * Marks incoming partner messages as 'delivered' when the recipient is online
     * and sees the conversation in their Matches list (before opening the thread).
     */
    suspend fun markConversationMessagesAsDelivered(matchId: String) {
        try {
            val myUid = currentUid
            if (myUid.isEmpty() || matchId.isBlank()) return
            val snap = firestore.collection("matches").document(matchId)
                .collection("messages")
                .whereEqualTo("status", "sent")
                .limit(50)
                .get(Source.SERVER)
                .await()

            val toDeliver = snap.documents.filter { doc ->
                val sender = doc.getString("senderId").orEmpty()
                sender.isNotBlank() && sender != myUid
            }
            if (toDeliver.isEmpty()) return

            val nowTs = Timestamp.now()
            val batch = firestore.batch()
            for (doc in toDeliver) {
                batch.update(doc.reference, mapOf("status" to "delivered", "deliveredAt" to nowTs))
            }
            batch.commit().await()
        } catch (e: Exception) {
            Log.w("BondlyRepo", "markConversationMessagesAsDelivered($matchId): ${e.message}")
        }
    }

    suspend fun markMessageAsSeen(matchId: String, messageId: String) {
        try {
            firestore.collection("matches").document(matchId)
                .collection("messages").document(messageId)
                .update(
                    mapOf(
                        "status" to "seen",
                        "seenAt" to Timestamp.now()
                    )
                ).await()
        } catch (_: Exception) {}
    }

    /**
     * Marks a specific list of observed partner messages as 'seen' in atomic batches
     * and clears the current user's unread badge on the match document.
     */
    suspend fun markMessagesAsSeen(matchId: String, unseenMessageIds: List<String>) {
        try {
            val myUid = currentUid
            if (myUid.isEmpty() || matchId.isBlank()) return

            val nowTs = Timestamp.now()
            val cleanIds = unseenMessageIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
            cleanIds.chunked(200).forEach { chunk ->
                val batch = firestore.batch()
                for (msgId in chunk) {
                    val ref = firestore.collection("matches").document(matchId)
                        .collection("messages").document(msgId)
                    batch.update(ref, mapOf("status" to "seen", "seenAt" to nowTs))
                }
                batch.commit().await()
            }

            try {
                firestore.collection("matches").document(matchId)
                    .update("unreadCounts.$myUid", 0)
                    .await()
            } catch (_: Exception) {}
        } catch (e: Exception) {
            Log.w("BondlyRepo", "markMessagesAsSeen($matchId): ${e.message}")
        }
    }

    suspend fun markAllMessagesAsSeen(matchId: String) {
        try {
            val myUid = currentUid
            if (myUid.isEmpty() || matchId.isBlank()) return
            val snap = firestore.collection("matches").document(matchId)
                .collection("messages")
                .whereIn("status", listOf("sent", "delivered"))
                .limit(100)
                .get(Source.SERVER)
                .await()

            val unseenIds = snap.documents
                .filter { it.getString("senderId").orEmpty().let { s -> s.isNotBlank() && s != myUid } }
                .map { it.id }

            markMessagesAsSeen(matchId, unseenIds)
        } catch (e: Exception) {
            Log.w("BondlyRepo", "markAllMessagesAsSeen($matchId): ${e.message}")
        }
    }

    suspend fun deleteMessageForEveryone(matchId: String, messageId: String): Result<Unit> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            firestore.collection("matches").document(matchId)
                .collection("messages").document(messageId)
                .update(
                    mapOf(
                        "deletedForEveryone" to true,
                        "text" to "This message was deleted",
                        "deletedAt" to Timestamp.now()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun deleteMessageForMe(matchId: String, messageId: String): Result<Unit> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            firestore.collection("matches").document(matchId)
                .collection("messages").document(messageId)
                .update("deletedFor", FieldValue.arrayUnion(currentUid))
                .await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // =========================================================================
    // 6. ROBUST NOTIFICATIONS (ZERO CRASH & ALL TYPES)
    // =========================================================================

    fun observeNotifications(): Flow<List<NotificationItem>> = callbackFlow {
        val myUid = currentUid
        if (myUid.isEmpty()) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }

        val cleanedUpNotificationIds = mutableSetOf<String>()

        fun processNotifications(rawList: List<NotificationItem>) {
            val nowMillis = System.currentTimeMillis()
            val activeList = NotificationExpirationPolicy.filterActive(rawList, nowMillis)
            trySend(activeList)

            // Lazily delete ONLY the current user's expired ordinary notifications (never matches or pending requests)
            val expiredToDelete = rawList.filter { item ->
                NotificationExpirationPolicy.shouldAutoCleanup(item, nowMillis) &&
                    cleanedUpNotificationIds.add(item.id)
            }
            if (expiredToDelete.isNotEmpty() && NetworkConnectivityManager.isConnected()) {
                launch {
                    val userNotifCol = firestore.collection("users").document(myUid).collection("notifications")
                    for (expired in expiredToDelete) {
                        if (NotificationExpirationPolicy.isProtectedFromExpiration(
                                expired.type,
                                expired.actionStatus,
                                expired.neverExpires
                            )
                        ) {
                            continue
                        }
                        try {
                            userNotifCol.document(expired.id).delete().await()
                        } catch (e: Exception) {
                            Log.w("BondlyRepo", "Expired notification cleanup skipped for ${expired.id}: ${e.message}")
                        }
                    }
                }
            }
        }

        val reg = firestore.collection("users").document(myUid)
            .collection("notifications")
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(100)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) {
                    Log.w("BondlyRepo", "observeNotifications ordered listener fallback: ${error.message}")
                    // Fallback to fetch without order to handle legacy docs missing createdAt
                    firestore.collection("users").document(myUid)
                        .collection("notifications")
                        .limit(100)
                        .get(Source.SERVER)
                        .addOnSuccessListener { fallbackSnap ->
                            val safeList = fallbackSnap.documents.mapNotNull { doc ->
                                try {
                                    NotificationParser.fromSnapshot(doc)
                                } catch (e: Exception) {
                                    Log.w("BondlyRepo", "Skipping malformed notification doc=${doc.id}: ${e.message}")
                                    null
                                }
                            }.sortedByDescending { it.timestamp?.seconds ?: 0L }
                            processNotifications(safeList)
                        }
                        .addOnFailureListener { fallbackErr ->
                            Log.e("BondlyRepo", "observeNotifications fallback fetch failed: ${fallbackErr.message}")
                        }
                    return@addSnapshotListener
                }

                if (snapshot != null) {
                    if (snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected()) {
                        trySend(emptyList())
                        return@addSnapshotListener
                    }
                    val list = snapshot.documents.mapNotNull { doc ->
                        try {
                            NotificationParser.fromSnapshot(doc)
                        } catch (e: Exception) {
                            Log.w("BondlyRepo", "Skipping malformed notification doc=${doc.id}: ${e.message}")
                            null
                        }
                    }
                    processNotifications(list)
                }
            }
        awaitClose { reg.remove() }
    }

    suspend fun createNotification(
        targetUid: String,
        title: String,
        message: String,
        type: String,
        targetId: String,
        senderName: String = "",
        senderPhotoUrl: String = "",
        actionStatus: String? = null,
        throwOnFailure: Boolean = false,
        customId: String = "",
        senderId: String = currentUid
    ): String {
        if (!NetworkConnectivityManager.isConnected()) {
            if (throwOnFailure) throw NoInternetException("No internet connection.")
            return ""
        }
        return try {
            val notificationsRef = firestore.collection("users").document(targetUid).collection("notifications")
            val sanitizedCustomId = customId.trim()
                .takeIf { it.length in 1..128 && !it.contains('/') && !it.contains('\\') && it != "." && it != ".." }
            val docRef = if (sanitizedCustomId != null) {
                notificationsRef.document(sanitizedCustomId)
            } else {
                notificationsRef.document()
            }
            val resolvedActionStatus = actionStatus?.takeIf { it.isNotBlank() }
                ?: if (type == "match_request") "pending" else null

            val isPermanentMatch = NotificationExpirationPolicy.isPermanentMatchNotification(type)
            val expiresAt = NotificationExpirationPolicy.computeExpiresAt(
                type = type,
                actionStatus = resolvedActionStatus.orEmpty(),
                neverExpires = isPermanentMatch
            )

            val payload = mutableMapOf<String, Any>(
                "id" to docRef.id,
                "userId" to targetUid,
                "title" to title,
                "message" to message,
                "type" to type,
                "targetId" to targetId,
                "senderName" to senderName,
                "senderPhotoUrl" to senderPhotoUrl,
                "read" to false,
                "delivered" to false,
                "deliveryStatus" to "saved",
                "neverExpires" to isPermanentMatch,
                "createdAt" to FieldValue.serverTimestamp()
            )
            val resolvedSenderId = senderId.trim()
            if (resolvedSenderId.isNotEmpty()) {
                payload["senderId"] = resolvedSenderId
            }
            if (resolvedActionStatus != null) {
                payload["actionStatus"] = resolvedActionStatus
            }
            if (expiresAt != null) {
                payload["expiresAt"] = expiresAt
            }
            docRef.set(payload).await()
            docRef.id
        } catch (e: Exception) {
            Log.e("BondlyRepo", "createNotification(type=$type, targetUid=$targetUid) failed: ${e.message}", e)
            if (throwOnFailure) throw e
            ""
        }
    }

    suspend fun markNotificationAsDelivered(notificationId: String, targetUid: String = currentUid) {
        if (!NetworkConnectivityManager.isConnected()) return
        try {
            if (targetUid.isNotEmpty() && notificationId.isNotEmpty()) {
                firestore.collection("users").document(targetUid)
                    .collection("notifications").document(notificationId)
                    .update(
                        mapOf(
                            "delivered" to true,
                            "deliveryStatus" to "delivered",
                            "deliveredAt" to Timestamp.now()
                        )
                    ).await()
            }
        } catch (_: Exception) {}
    }

    suspend fun markNotificationAsRead(notificationId: String) {
        if (!NetworkConnectivityManager.isConnected()) return
        try {
            val myUid = currentUid
            if (myUid.isNotEmpty() && notificationId.isNotEmpty()) {
                firestore.collection("users").document(myUid)
                    .collection("notifications").document(notificationId)
                    .update(
                        mapOf(
                            "read" to true,
                            "delivered" to true,
                            "deliveryStatus" to "read",
                            "readAt" to Timestamp.now()
                        )
                    ).await()
            }
        } catch (_: Exception) {}
    }

    /**
     * Fetches unread, undelivered, non-expired notifications directly from the server
     * when connectivity resumes or app returns to foreground so offline notifications recover cleanly.
     */
    suspend fun syncUndeliveredNotificationsOnReconnect(myUid: String = currentUid): List<NotificationItem> {
        if (myUid.isEmpty() || !NetworkConnectivityManager.isConnected()) return emptyList()
        return try {
            val snap = firestore.collection("users").document(myUid)
                .collection("notifications")
                .whereEqualTo("read", false)
                .limit(50)
                .get(Source.SERVER)
                .await()
            snap.documents.mapNotNull { doc ->
                try {
                    NotificationParser.fromSnapshot(doc)
                } catch (_: Exception) {
                    null
                }
            }.filter { item ->
                !NotificationExpirationPolicy.isExpired(item) &&
                    !com.example.util.ForegroundNotificationPolicy.shouldSuppressTrayNotification(
                        alreadyDisplayedOrDelivered = item.isDelivered || item.read,
                        pushDispatched = item.pushDispatched,
                        deliveryStatus = item.deliveryStatus
                    )
            }.sortedBy { it.createdAt?.toDate()?.time ?: 0L }
        } catch (e: Exception) {
            Log.w("BondlyRepo", "syncUndeliveredNotificationsOnReconnect note: ${e.message}")
            emptyList()
        }
    }

    /**
     * Real-time stream of newly arrived incoming notifications for the current active user.
     * Emits newly arrived notifications so the app can post an immediate system tray notification.
     */
    fun observeLiveIncomingNotifications(myUid: String = currentUid): Flow<NotificationItem> = callbackFlow {
        if (myUid.isEmpty()) {
            close()
            return@callbackFlow
        }

        val dispatchedNotificationIds = mutableSetOf<String>()

        val listener = firestore.collection("users").document(myUid)
            .collection("notifications")
            .whereEqualTo("read", false)
            .limit(50)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) {
                    Log.w("BondlyRepo", "observeLiveIncomingNotifications error: ${error.message}")
                    return@addSnapshotListener
                }
                if (snapshot == null) return@addSnapshotListener
                if (snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected()) {
                    return@addSnapshotListener
                }
                for (change in snapshot.documentChanges) {
                    if (change.type == DocumentChange.Type.ADDED) {
                        val safeNotif = try {
                            NotificationParser.fromSnapshot(change.document)
                        } catch (e: Exception) {
                            Log.w(
                                "BondlyRepo",
                                "Skipping malformed incoming notification doc=${change.document.id}: ${e.message}"
                            )
                            null
                        } ?: continue

                        val notifId = safeNotif.id.ifBlank { change.document.id }
                        if (!NotificationExpirationPolicy.isExpired(safeNotif) &&
                            !com.example.util.ForegroundNotificationPolicy.shouldSuppressTrayNotification(
                                alreadyDisplayedOrDelivered = safeNotif.isDelivered || safeNotif.read,
                                pushDispatched = safeNotif.pushDispatched,
                                deliveryStatus = safeNotif.deliveryStatus
                            ) &&
                            dispatchedNotificationIds.add(notifId)
                        ) {
                            trySend(safeNotif.copy(id = notifId))
                        }
                    }
                }
            }

        awaitClose { listener.remove() }
    }

    // =========================================================================
    // 7. WEBRTC CALL SESSIONS & SIGNALING
    // =========================================================================

    suspend fun isMutuallyMatched(targetUid: String): Boolean {
        val myUid = currentUid
        if (myUid.isEmpty() || targetUid.isEmpty()) return false
        if (checkIsAdmin(myUid)) return true // Trusted admins bypass match restriction

        return try {
            val matchId = if (myUid < targetUid) "${myUid}_$targetUid" else "${targetUid}_$myUid"
            val direct = firestore.collection("matches").document(matchId).get(Source.SERVER).await()
            if (direct.exists()) return true

            val q1 = firestore.collection("matches")
                .whereEqualTo("user1Id", myUid)
                .whereEqualTo("user2Id", targetUid)
                .limit(1)
                .get(Source.SERVER)
                .await()
            if (!q1.isEmpty) return true

            val q2 = firestore.collection("matches")
                .whereEqualTo("user1Id", targetUid)
                .whereEqualTo("user2Id", myUid)
                .limit(1)
                .get(Source.SERVER)
                .await()
            !q2.isEmpty
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Daily Call Quota Foundation (Part 1):
     * Checks server-side whether the caller is eligible to start a voice/video call today
     * (combined 1 genuinely CONNECTED voice or video call per Asia/Kolkata day; admins exempt).
     */
    suspend fun checkDailyCallEligibility(): Result<DailyCallEligibility> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        val myUid = currentUid
        if (myUid.isEmpty()) return Result.failure(Exception("Not logged in"))

        try {
            val res = functions.getHttpsCallable("checkDailyCallEligibility").call().await()
            val data = res.getData() as? Map<*, *>
            if (data != null) {
                return Result.success(
                    DailyCallEligibility(
                        allowed = data["allowed"] as? Boolean ?: false,
                        connectedCallsToday = (data["connectedCallsToday"] as? Number)?.toInt() ?: 0,
                        dailyLimit = (data["dailyLimit"] as? Number)?.toInt() ?: DAILY_CALL_LIMIT,
                        remainingCalls = (data["remainingCalls"] as? Number)?.toInt() ?: 0,
                        isUnlimited = data["isUnlimited"] as? Boolean ?: false,
                        dateKey = (data["dateKey"] as? String) ?: AsiaKolkataTime.todayDateKey(),
                        reason = (data["reason"] as? String).orEmpty()
                    )
                )
            }
        } catch (e: Exception) {
            Log.w("BondlyRepo", "checkDailyCallEligibility callable fallback: ${e.message}")
        }

        // Read-only fallback from server-managed daily_usage doc
        return try {
            val isAdmin = checkIsAdmin(myUid)
            val dateKey = AsiaKolkataTime.todayDateKey()
            if (isAdmin) {
                return Result.success(
                    DailyCallEligibility(
                        allowed = true,
                        connectedCallsToday = 0,
                        dailyLimit = DAILY_CALL_LIMIT,
                        remainingCalls = DAILY_CALL_LIMIT,
                        isUnlimited = true,
                        dateKey = dateKey
                    )
                )
            }
            val snap = firestore.collection("users").document(myUid)
                .collection("daily_usage").document(dateKey)
                .get(Source.SERVER).await()
            val used = (snap.getLong("connectedCallsCount") ?: 0L).toInt()
            val allowed = used < DAILY_CALL_LIMIT
            Result.success(
                DailyCallEligibility(
                    allowed = allowed,
                    connectedCallsToday = used,
                    dailyLimit = DAILY_CALL_LIMIT,
                    remainingCalls = (DAILY_CALL_LIMIT - used).coerceAtLeast(0),
                    isUnlimited = false,
                    dateKey = dateKey,
                    reason = if (allowed) "" else "Daily call limit reached (1 connected voice or video call per day). Resets at 12:00 AM IST."
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Daily Call Quota Foundation (Part 1):
     * Records call quota consumption ONLY when a call is genuinely CONNECTED.
     * Primary path: Cloud Function (Blaze); Fallback path: transactional Firestore update (Spark).
     * Idempotent per callId; ringing/unanswered/rejected/cancelled/missed/busy/timeout/failed calls are rejected.
     */
    suspend fun recordConnectedCallQuota(callId: String): Result<DailyCallEligibility> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        val myUid = currentUid
        if (myUid.isEmpty()) return Result.failure(Exception("Not logged in"))
        val cleanCallId = callId.trim()
        if (cleanCallId.isEmpty()) return Result.failure(IllegalArgumentException("callId is required"))

        try {
            val res = functions.getHttpsCallable("recordConnectedCallQuota")
                .call(mapOf("callId" to cleanCallId))
                .await()
            val data = res.getData() as? Map<*, *>
            if (data != null) {
                val used = (data["connectedCallsToday"] as? Number)?.toInt() ?: 0
                val limit = (data["dailyLimit"] as? Number)?.toInt() ?: DAILY_CALL_LIMIT
                val remaining = (data["remainingCalls"] as? Number)?.toInt() ?: 0
                val isUnlimited = data["isUnlimited"] as? Boolean ?: false
                val dateKey = (data["dateKey"] as? String) ?: AsiaKolkataTime.todayDateKey()
                return Result.success(
                    DailyCallEligibility(
                        allowed = isUnlimited || remaining > 0,
                        connectedCallsToday = used,
                        dailyLimit = limit,
                        remainingCalls = remaining,
                        isUnlimited = isUnlimited,
                        dateKey = dateKey
                    )
                )
            }
        } catch (e: FirebaseFunctionsException) {
            if (BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(e.code, e.message)) {
                return Result.failure(Exception(e.message ?: "Unable to record connected call quota."))
            }
            Log.w("BondlyRepo", "recordConnectedCallQuota callable fallback (${e.code}): ${e.message}")
        } catch (e: Exception) {
            Log.w("BondlyRepo", "recordConnectedCallQuota callable fallback: ${e.message}")
        }

        // Secure Firestore transactional fallback (enforced by firestore.rules on Spark & Blaze)
        return try {
            val isAdmin = checkIsAdmin(myUid)
            val dateKey = AsiaKolkataTime.todayDateKey()
            val callRef = firestore.collection("calls").document(cleanCallId)
            val usageRef = firestore.collection("users").document(myUid)
                .collection("daily_usage").document(dateKey)

            var finalUsed = 0
            firestore.runTransaction { tx ->
                val callSnap = tx.get(callRef)
                if (!callSnap.exists()) {
                    throw Exception("Call session not found.")
                }
                val callerUid = callSnap.getString("callerUid").orEmpty()
                val receiverUid = callSnap.getString("receiverUid").orEmpty()
                val status = callSnap.getString("status").orEmpty()
                val alreadyConsumed = callSnap.getBoolean("quotaConsumed") == true
                if (myUid != callerUid && myUid != receiverUid) {
                    throw Exception("Unauthorized call quota update.")
                }

                val usageSnap = if (!isAdmin) tx.get(usageRef) else null
                val currentUsed = if (usageSnap != null && usageSnap.exists()) {
                    (usageSnap.getLong("connectedCallsCount") ?: 0L).toInt()
                } else 0
                val existingIds = (usageSnap?.get("countedCallIds") as? List<*>)
                    ?.filterIsInstance<String>()
                    .orEmpty()

                if (isAdmin) {
                    if (myUid == callerUid && status in listOf("active", "accepted") && !alreadyConsumed) {
                        tx.update(
                            callRef,
                            mapOf(
                                "callConnected" to true,
                                "quotaConsumed" to true,
                                "quotaConsumedDateKey" to dateKey,
                                "connectedAt" to Timestamp.now()
                            )
                        )
                    }
                    finalUsed = 0
                    return@runTransaction
                }

                if (alreadyConsumed || cleanCallId in existingIds || myUid != callerUid) {
                    finalUsed = currentUsed
                    return@runTransaction
                }
                if (status !in listOf("active", "accepted")) {
                    throw Exception("Call has not been accepted yet (status=$status).")
                }
                if (currentUsed >= DAILY_CALL_LIMIT) {
                    finalUsed = currentUsed
                    return@runTransaction
                }

                val nowTs = Timestamp.now()
                val newUsed = currentUsed + 1
                val updatedIds = (existingIds + cleanCallId).distinct().take(5)

                tx.update(
                    callRef,
                    mapOf(
                        "callConnected" to true,
                        "quotaConsumed" to true,
                        "quotaConsumedDateKey" to dateKey,
                        "connectedAt" to nowTs
                    )
                )

                if (usageSnap == null || !usageSnap.exists()) {
                    tx.set(
                        usageRef,
                        mapOf(
                            "dateKey" to dateKey,
                            "messagesSent" to 0,
                            "connectedCallsCount" to newUsed,
                            "discoverImpressionsCount" to 0,
                            "countedCallIds" to updatedIds,
                            "updatedAt" to nowTs
                        )
                    )
                } else {
                    tx.update(
                        usageRef,
                        mapOf(
                            "dateKey" to dateKey,
                            "connectedCallsCount" to newUsed,
                            "countedCallIds" to updatedIds,
                            "updatedAt" to nowTs
                        )
                    )
                }
                finalUsed = newUsed
            }.await()

            val remaining = if (isAdmin) DAILY_CALL_LIMIT else (DAILY_CALL_LIMIT - finalUsed).coerceAtLeast(0)
            Result.success(
                DailyCallEligibility(
                    allowed = isAdmin || remaining > 0,
                    connectedCallsToday = finalUsed,
                    dailyLimit = DAILY_CALL_LIMIT,
                    remainingCalls = remaining,
                    isUnlimited = isAdmin,
                    dateKey = dateKey
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun isUserBusy(uid: String): Boolean {
        val cleanUid = uid.trim()
        if (cleanUid.isEmpty()) return false
        val nowMs = System.currentTimeMillis()
        return try {
            val ringingAsReceiver = firestore.collection("calls")
                .whereEqualTo("receiverUid", cleanUid)
                .whereEqualTo("status", "ringing")
                .limit(5).get(Source.SERVER).await()
            for (doc in ringingAsReceiver.documents) {
                val createdMs = doc.getTimestamp("createdAt")?.toDate()?.time
                if (PresencePolicy.isRingingCallExpired(createdMs, nowMs)) {
                    try {
                        doc.reference.update(
                            mapOf("status" to "missed", "endedAt" to Timestamp.now())
                        ).await()
                    } catch (e: Exception) {
                        Log.w("BondlyRepo", "Stale ringing cleanup failed for ${doc.id}: ${e.message}")
                    }
                } else {
                    return true
                }
            }

            val activeAsCaller = firestore.collection("calls")
                .whereEqualTo("callerUid", cleanUid)
                .whereIn("status", listOf("active", "accepted"))
                .limit(5).get(Source.SERVER).await()
            for (doc in activeAsCaller.documents) {
                val refMs = (doc.getTimestamp("acceptedAt") ?: doc.getTimestamp("createdAt"))?.toDate()?.time
                if (PresencePolicy.isActiveCallOrphaned(refMs, nowMs)) {
                    try {
                        doc.reference.update(
                            mapOf("status" to "ended", "endedAt" to Timestamp.now())
                        ).await()
                    } catch (e: Exception) {
                        Log.w("BondlyRepo", "Orphaned active call cleanup failed for ${doc.id}: ${e.message}")
                    }
                } else {
                    return true
                }
            }

            val activeAsReceiver = firestore.collection("calls")
                .whereEqualTo("receiverUid", cleanUid)
                .whereIn("status", listOf("active", "accepted"))
                .limit(5).get(Source.SERVER).await()
            for (doc in activeAsReceiver.documents) {
                val refMs = (doc.getTimestamp("acceptedAt") ?: doc.getTimestamp("createdAt"))?.toDate()?.time
                if (PresencePolicy.isActiveCallOrphaned(refMs, nowMs)) {
                    try {
                        doc.reference.update(
                            mapOf("status" to "ended", "endedAt" to Timestamp.now())
                        ).await()
                    } catch (e: Exception) {
                        Log.w("BondlyRepo", "Orphaned active call cleanup failed for ${doc.id}: ${e.message}")
                    }
                } else {
                    return true
                }
            }
            false
        } catch (e: Exception) {
            Log.w("BondlyRepo", "isUserBusy($cleanUid) check warning: ${e.message}")
            false
        }
    }

    /**
     * Checks recipient's fresh server-side presence before prompting for camera/mic permissions.
     * Returns [RecipientOfflineException] if the recipient is offline (and records a deduplicated
     * missed_call notification under /users/{targetUid}/notifications), or null if online / check skipped.
     */
    suspend fun checkRecipientOnlineForCall(
        targetUid: String,
        fallbackName: String,
        isVideo: Boolean
    ): RecipientOfflineException? {
        val myUid = currentUid
        val cleanTargetUid = targetUid.trim()
        if (myUid.isEmpty() || cleanTargetUid.isEmpty() || myUid == cleanTargetUid) return null
        if (!NetworkConnectivityManager.isConnected()) return null
        return try {
            val snap = firestore.collection("public_profiles")
                .document(cleanTargetUid)
                .get(Source.SERVER)
                .await()
            if (!snap.exists()) return null
            val isOnlineFlag = snap.getBoolean("isOnline") ?: false
            val lastActiveMs = snap.getTimestamp("lastActiveAt")?.toDate()?.time
            if (PresencePolicy.isActuallyOnline(isOnlineFlag, lastActiveMs)) return null
            val recipientName = snap.getString("displayName")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: fallbackName.trim().ifBlank { "This user" }
            val myProfile = try { getProfile(myUid) } catch (_: Exception) { null }
            val callerName = myProfile?.displayName?.ifBlank { "Someone" } ?: "Someone"
            try {
                createNotification(
                    targetUid = cleanTargetUid,
                    title = if (isVideo) "Missed Video Call" else "Missed Voice Call",
                    message = "$callerName tried to ${if (isVideo) "video" else "voice"} call you while you were offline.",
                    type = "missed_call",
                    targetId = cleanTargetUid,
                    senderName = callerName,
                    senderPhotoUrl = myProfile?.effectivePrimaryPhotoUrl.orEmpty(),
                    customId = PresencePolicy.offlineCallNotificationId(myUid, cleanTargetUid),
                    senderId = myUid
                )
            } catch (notifErr: Exception) {
                Log.w("BondlyRepo", "Offline missed_call notification note: ${notifErr.message}")
            }
            RecipientOfflineException(recipientName)
        } catch (e: Exception) {
            Log.w("BondlyRepo", "checkRecipientOnlineForCall($cleanTargetUid) note: ${e.message}")
            null
        }
    }

    suspend fun initiateCall(targetUid: String, isVideo: Boolean): Result<CallSession> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            val myUid = currentUid
            val cleanTargetUid = targetUid.trim()
            if (myUid.isEmpty()) return Result.failure(Exception("Not logged in"))
            if (cleanTargetUid.isEmpty() || myUid == cleanTargetUid) {
                return Result.failure(Exception("Cannot call yourself"))
            }

            val myProfile = getProfile(myUid)
            if (myProfile != null && !isAccountActive(myProfile.accountStatus)) {
                return Result.failure(Exception("Your account is currently suspended or inactive."))
            }

            val targetProfile = getProfile(cleanTargetUid)
                ?: return Result.failure(Exception("User profile is unavailable or no longer active."))
            if (!isAccountActive(targetProfile.accountStatus)) {
                return Result.failure(Exception("Cannot call a suspended or inactive account."))
            }

            // Preserve block protections for all callers (including verified admins)
            if (isBlockedPairServer(myUid, cleanTargetUid)) {
                return Result.failure(Exception("Calling is unavailable because this user is blocked."))
            }

            // Verify mutual match unless caller is a verified active Firestore admin
            if (!isMutuallyMatched(cleanTargetUid)) {
                return Result.failure(Exception("Calling is only available for mutually confirmed matches"))
            }

            // Check caller's Bcoin balance before initiating a call (verified users/{uid} role == "admin" exempt)
            val isCallerBcoinExemptAdmin = bcoinRepository.isVerifiedAdminRoleForBcoinExemption(myUid)
            if (!isCallerBcoinExemptAdmin) {
                val insufficient = bcoinRepository.checkSufficientBalanceForCall(myUid, isVideo)
                if (insufficient != null) {
                    return Result.failure(insufficient)
                }
            }

            // Verify recipient's real-time server presence before creating any call session.
            // Never treat an FCM token, old lastSeen, or missing lastActiveAt as proof of being online.
            val recipientPublicSnap = firestore.collection("public_profiles")
                .document(cleanTargetUid)
                .get(Source.SERVER)
                .await()
            val recipientIsOnlineFlag = recipientPublicSnap.getBoolean("isOnline") ?: false
            val recipientLastActiveMs = recipientPublicSnap.getTimestamp("lastActiveAt")?.toDate()?.time
            val recipientDisplayName = recipientPublicSnap.getString("displayName")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: targetProfile.displayName.trim().ifBlank { "This user" }

            if (!PresencePolicy.isActuallyOnline(recipientIsOnlineFlag, recipientLastActiveMs)) {
                val callerName = myProfile?.displayName?.ifBlank { "Someone" } ?: "Someone"
                try {
                    createNotification(
                        targetUid = cleanTargetUid,
                        title = if (isVideo) "Missed Video Call" else "Missed Voice Call",
                        message = "$callerName tried to ${if (isVideo) "video" else "voice"} call you while you were offline.",
                        type = "missed_call",
                        targetId = cleanTargetUid,
                        senderName = callerName,
                        senderPhotoUrl = myProfile?.effectivePrimaryPhotoUrl.orEmpty(),
                        customId = PresencePolicy.offlineCallNotificationId(myUid, cleanTargetUid),
                        senderId = myUid
                    )
                } catch (notifErr: Exception) {
                    Log.w("BondlyRepo", "Offline missed_call notification note: ${notifErr.message}")
                }
                return Result.failure(RecipientOfflineException(recipientDisplayName))
            }

            // Check if caller or receiver is currently on another call (prevents duplicate calls)
            if (isUserBusy(myUid)) {
                return Result.failure(Exception("You are already on another call"))
            }
            if (isUserBusy(cleanTargetUid)) {
                return Result.failure(Exception("User is currently on another call or unavailable"))
            }

            val docRef = firestore.collection("calls").document()
            val session = CallSession(
                callId = docRef.id,
                callerUid = myUid,
                receiverUid = cleanTargetUid,
                callerName = myProfile?.displayName ?: "Caller",
                callerPhotoUrl = myProfile?.effectivePrimaryPhotoUrl ?: "",
                receiverName = targetProfile.displayName.ifBlank { "Receiver" },
                receiverPhotoUrl = targetProfile.effectivePrimaryPhotoUrl,
                channelName = "bondly_${docRef.id}",
                callType = if (isVideo) "video" else "voice",
                status = "ringing",
                callerMicEnabled = true,
                callerCameraEnabled = isVideo,
                receiverMicEnabled = true,
                receiverCameraEnabled = isVideo,
                createdAt = Timestamp.now()
            )
            docRef.set(session).await()

            // Create notification for receiver (idempotent per callId)
            createNotification(
                targetUid = cleanTargetUid,
                title = if (isVideo) "Incoming Video Call" else "Incoming Voice Call",
                message = "${myProfile?.displayName ?: "Someone"} is calling you...",
                type = if (isVideo) "video_call" else "voice_call",
                targetId = docRef.id,
                senderName = myProfile?.displayName ?: "Caller",
                senderPhotoUrl = myProfile?.profilePhotoUrls?.firstOrNull() ?: "",
                customId = "call_${docRef.id}"
            )

            Result.success(session)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getCallSession(callId: String): CallSession? {
        val cleanId = callId.trim()
        if (cleanId.isEmpty()) return null
        return try {
            val snap = if (NetworkConnectivityManager.isConnected()) {
                firestore.collection("calls").document(cleanId).get(Source.SERVER).await()
            } else {
                firestore.collection("calls").document(cleanId).get(Source.DEFAULT).await()
            }
            if (!snap.exists()) null else snap.toObject(CallSession::class.java)
        } catch (e: Exception) {
            Log.w("BondlyRepo", "getCallSession($cleanId) note: ${e.message}")
            null
        }
    }

    fun observeIncomingCalls(): Flow<CallSession?> = callbackFlow {
        val myUid = currentUid
        if (myUid.isEmpty()) {
            trySend(null)
            close()
            return@callbackFlow
        }
        val reg = firestore.collection("calls")
            .whereEqualTo("receiverUid", myUid)
            .whereEqualTo("status", "ringing")
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) {
                    Log.w("BondlyRepo", "observeIncomingCalls error: ${error.message}")
                    return@addSnapshotListener
                }
                if (snapshot != null) {
                    if (snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected()) {
                        return@addSnapshotListener
                    }
                    val nowMs = System.currentTimeMillis()
                    val validCalls = mutableListOf<CallSession>()
                    for (doc in snapshot.documents) {
                        val parsed = try {
                            doc.toObject(CallSession::class.java)
                        } catch (e: Exception) {
                            Log.w("BondlyRepo", "Skipping malformed call doc=${doc.id}: ${e.message}")
                            null
                        } ?: continue
                        val createdMs = parsed.createdAt?.toDate()?.time
                        if (PresencePolicy.isRingingCallExpired(createdMs, nowMs)) {
                            // Expire stale uncollected ringing call cleanly and record missed notification
                            doc.reference.update(
                                mapOf("status" to "missed", "endedAt" to Timestamp.now())
                            ).addOnSuccessListener {
                                if (parsed.receiverUid.isNotBlank() && parsed.callerUid.isNotBlank()) {
                                    val isVideo = parsed.callType == "video"
                                    val callerName = parsed.callerName.ifBlank { "Someone" }
                                    val notifDocId = "missed_call_${doc.id}"
                                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                                        try {
                                            createNotification(
                                                targetUid = parsed.receiverUid,
                                                title = if (isVideo) "Missed Video Call" else "Missed Voice Call",
                                                message = "You missed a ${if (isVideo) "video" else "voice"} call from $callerName.",
                                                type = "missed_call",
                                                targetId = doc.id,
                                                senderName = callerName,
                                                senderPhotoUrl = parsed.callerPhotoUrl,
                                                customId = notifDocId,
                                                senderId = parsed.callerUid
                                            )
                                        } catch (notifErr: Exception) {
                                            Log.w("BondlyRepo", "Stale missed_call notification skipped: ${notifErr.message}")
                                        }
                                    }
                                }
                            }.addOnFailureListener { err ->
                                Log.w("BondlyRepo", "Stale call expire failed for callId=${doc.id}: ${err.message}")
                            }
                        } else {
                            validCalls.add(parsed)
                        }
                    }
                    val newestCall = validCalls.maxByOrNull { it.createdAt?.toDate()?.time ?: 0L }
                    trySend(newestCall)
                }
            }
        awaitClose { reg.remove() }
    }

    suspend fun updateCallStatus(
        callId: String,
        status: String,
        durationSeconds: Int = 0,
        bypassConnectivityCheck: Boolean = false
    ): Result<Unit> {
        if (!bypassConnectivityCheck && !NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            val updates = mutableMapOf<String, Any>(
                "status" to status
            )
            if (status in listOf("active", "accepted")) {
                updates["acceptedAt"] = Timestamp.now()
            }
            if (status in listOf("ended", "rejected", "missed", "busy", "timeout", "failed")) {
                updates["endedAt"] = Timestamp.now()
                if (durationSeconds > 0) {
                    updates["durationSeconds"] = durationSeconds
                }
            }
            firestore.collection("calls").document(callId).update(updates).await()
            if (status == "missed" || status == "timeout") {
                try {
                    val callSnap = firestore.collection("calls").document(callId).get(Source.SERVER).await()
                    val session = callSnap.toObject(CallSession::class.java)
                    if (session != null && session.receiverUid.isNotBlank() && session.callerUid.isNotBlank()) {
                        val isVideo = session.callType == "video"
                        val callerName = session.callerName.ifBlank { "Someone" }
                        createNotification(
                            targetUid = session.receiverUid,
                            title = if (isVideo) "Missed Video Call" else "Missed Voice Call",
                            message = "You missed a ${if (isVideo) "video" else "voice"} call from $callerName.",
                            type = "missed_call",
                            targetId = callId,
                            senderName = callerName,
                            senderPhotoUrl = session.callerPhotoUrl,
                            customId = "missed_call_$callId",
                            senderId = session.callerUid
                        )
                    }
                } catch (notifErr: Exception) {
                    Log.w("BondlyRepo", "missed_call notification skipped for callId=$callId: ${notifErr.message}")
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun updateCallMediaState(
        callId: String,
        isCaller: Boolean,
        micEnabled: Boolean,
        cameraEnabled: Boolean
    ): Result<Unit> {
        if (callId.isBlank() || !NetworkConnectivityManager.isConnected()) {
            return Result.success(Unit)
        }
        return try {
            val updates = if (isCaller) {
                mapOf(
                    "callerMicEnabled" to micEnabled,
                    "callerCameraEnabled" to cameraEnabled
                )
            } else {
                mapOf(
                    "receiverMicEnabled" to micEnabled,
                    "receiverCameraEnabled" to cameraEnabled
                )
            }
            firestore.collection("calls").document(callId).update(updates).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Log.w("BondlyRepo", "updateCallMediaState($callId) note: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun setCallOffer(callId: String, sdp: String): Result<Unit> {
        val cleanId = callId.trim()
        if (cleanId.isEmpty() || sdp.isBlank()) {
            return Result.failure(IllegalArgumentException("Invalid offer signaling payload"))
        }
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            val offerMap = mapOf(
                "type" to "offer",
                "sdp" to sdp
            )
            firestore.collection("calls").document(cleanId).update("offer", offerMap).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun setCallAnswer(callId: String, sdp: String): Result<Unit> {
        val cleanId = callId.trim()
        if (cleanId.isEmpty() || sdp.isBlank()) {
            return Result.failure(IllegalArgumentException("Invalid answer signaling payload"))
        }
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            val answerMap = mapOf(
                "type" to "answer",
                "sdp" to sdp
            )
            val callRef = firestore.collection("calls").document(cleanId)
            firestore.runTransaction { tx ->
                val snap = tx.get(callRef)
                val currentStatus = snap.getString("status").orEmpty()
                if (CallSignalingPolicy.isTerminalStatus(currentStatus)) {
                    throw IllegalStateException("Call is no longer active ($currentStatus)")
                }
                val updates = mutableMapOf<String, Any>("answer" to answerMap)
                if (currentStatus == "ringing" || currentStatus.isBlank()) {
                    updates["status"] = "accepted"
                    updates["acceptedAt"] = Timestamp.now()
                }
                tx.update(callRef, updates)
            }.await()
            Result.success(Unit)
        } catch (e: Exception) {
            Log.w("BondlyRepo", "setCallAnswer($cleanId) error: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun addCallerCandidate(callId: String, sdpMid: String, sdpMLineIndex: Int, sdp: String, serverUrl: String = ""): Result<Unit> {
        val cleanId = callId.trim()
        if (cleanId.isEmpty() || !CallSignalingPolicy.isValidIceCandidate(sdp)) {
            return Result.success(Unit)
        }
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            val docRef = firestore.collection("calls").document(cleanId).collection("callerCandidates").document()
            val candidate = IceCandidateModel(
                id = docRef.id,
                sdpMid = sdpMid,
                sdpMLineIndex = sdpMLineIndex,
                sdp = sdp,
                serverUrl = serverUrl,
                createdAt = Timestamp.now()
            )
            docRef.set(candidate).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun addReceiverCandidate(callId: String, sdpMid: String, sdpMLineIndex: Int, sdp: String, serverUrl: String = ""): Result<Unit> {
        val cleanId = callId.trim()
        if (cleanId.isEmpty() || !CallSignalingPolicy.isValidIceCandidate(sdp)) {
            return Result.success(Unit)
        }
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            val docRef = firestore.collection("calls").document(cleanId).collection("receiverCandidates").document()
            val candidate = IceCandidateModel(
                id = docRef.id,
                sdpMid = sdpMid,
                sdpMLineIndex = sdpMLineIndex,
                sdp = sdp,
                serverUrl = serverUrl,
                createdAt = Timestamp.now()
            )
            docRef.set(candidate).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun observeCallerCandidates(callId: String): Flow<List<IceCandidateModel>> = callbackFlow {
        if (callId.isEmpty()) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }
        val reg = firestore.collection("calls").document(callId)
            .collection("callerCandidates")
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w("BondlyRepo", "observeCallerCandidates($callId) error: ${error.message}")
                    return@addSnapshotListener
                }
                val list = snapshot?.documents?.mapNotNull { it.toObject(IceCandidateModel::class.java) } ?: emptyList()
                trySend(list)
            }
        awaitClose { reg.remove() }
    }

    fun observeReceiverCandidates(callId: String): Flow<List<IceCandidateModel>> = callbackFlow {
        if (callId.isEmpty()) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }
        val reg = firestore.collection("calls").document(callId)
            .collection("receiverCandidates")
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w("BondlyRepo", "observeReceiverCandidates($callId) error: ${error.message}")
                    return@addSnapshotListener
                }
                val list = snapshot?.documents?.mapNotNull { it.toObject(IceCandidateModel::class.java) } ?: emptyList()
                trySend(list)
            }
        awaitClose { reg.remove() }
    }

    fun observeCallSession(callId: String): Flow<CallSession?> = callbackFlow {
        if (callId.isEmpty()) {
            trySend(null)
            close()
            return@callbackFlow
        }
        val reg = firestore.collection("calls").document(callId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w("BondlyRepo", "observeCallSession($callId) error: ${error.message}")
                    return@addSnapshotListener
                }
                trySend(snapshot?.toObject(CallSession::class.java))
            }
        awaitClose { reg.remove() }
    }

    fun observeCallHistory(): Flow<List<CallSession>> = callbackFlow {
        val myUid = currentUid
        if (myUid.isEmpty()) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }
        val reg = firestore.collection("calls")
            .whereEqualTo("callerUid", myUid)
            .limit(30)
            .addSnapshotListener { snap1, _ ->
                val list1 = snap1?.documents?.mapNotNull { it.toObject(CallSession::class.java) } ?: emptyList()
                firestore.collection("calls")
                    .whereEqualTo("receiverUid", myUid)
                    .limit(30)
                    .get()
                    .addOnSuccessListener { snap2 ->
                        val list2 = snap2.documents.mapNotNull { it.toObject(CallSession::class.java) }
                        val combined = (list1 + list2).distinctBy { it.callId }
                        trySend(combined.sortedByDescending { it.createdAt?.seconds ?: 0L })
                    }
                    .addOnFailureListener {
                        trySend(list1.sortedByDescending { it.createdAt?.seconds ?: 0L })
                    }
            }
        awaitClose { reg.remove() }
    }


    /**
     * Observes count of currently ongoing/active or ringing calls across the platform for Admin overview.
     */
    fun observeActiveCallsCount(): Flow<Int> = callbackFlow {
        val reg = firestore.collection("calls")
            .whereIn("status", listOf("ringing", "active"))
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    trySend(0)
                    return@addSnapshotListener
                }
                trySend(snapshot?.size() ?: 0)
            }
        awaitClose { reg.remove() }
    }


    // =========================================================================
    // 8. BLOCKS, REPORTS & ACCOUNT DELETION
    // =========================================================================

    // 8. BLOCKS, REPORTS & ACCOUNT DELETION
    // =========================================================================

    suspend fun blockUser(targetUid: String): Result<Unit> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            val id = "${currentUid}_$targetUid"
            val block = Block(id = id, blockerUid = currentUid, blockedUid = targetUid, createdAt = Timestamp.now())
            firestore.collection("blocks").document(id).set(block).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun observeBlockedUserIds(): Flow<List<String>> = callbackFlow {
        val myUid = currentUid
        if (myUid.isEmpty()) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }
        val reg = firestore.collection("blocks")
            .whereEqualTo("blockerUid", myUid)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, _ ->
                if (snapshot != null) {
                    if (snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected()) {
                        return@addSnapshotListener
                    }
                    val list = snapshot.documents.mapNotNull { it.getString("blockedUid") }
                    trySend(list)
                }
            }
        awaitClose { reg.remove() }
    }

    suspend fun unblockUser(targetUid: String): Result<Unit> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            val id = "${currentUid}_$targetUid"
            firestore.collection("blocks").document(id).delete().await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun reportUser(
        targetUid: String,
        reason: String,
        details: String,
        reasons: List<String> = emptyList(),
        reportedName: String = "",
        reportedPhotoUrl: String = "",
        reportedPublicId: String = ""
    ): Result<Unit> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            val docRef = firestore.collection("reports").document()
            val allReasons = reasons.ifEmpty { listOf(reason) }
            val report = Report(
                id = docRef.id,
                reporterUid = currentUid,
                reportedUid = targetUid,
                reportedName = reportedName,
                reportedPhotoUrl = reportedPhotoUrl,
                reportedPublicId = reportedPublicId,
                reason = allReasons.joinToString(", "),
                reasons = allReasons,
                details = details,
                status = "pending",
                createdAt = Timestamp.now(),
                updatedAt = Timestamp.now()
            )
            docRef.set(report).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun submitReport(
        reportedUid: String,
        reportedName: String,
        reasons: List<String>,
        details: String,
        reportedPhotoUrl: String = "",
        reportedPublicId: String = ""
    ): Result<Unit> = reportUser(
        targetUid = reportedUid,
        reason = reasons.joinToString(", "),
        details = details,
        reasons = reasons,
        reportedName = reportedName,
        reportedPhotoUrl = reportedPhotoUrl,
        reportedPublicId = reportedPublicId
    )

    suspend fun submitReport(reportedUid: String, reportedName: String, reason: String, details: String): Result<Unit> =
        reportUser(reportedUid, reason, details, listOf(reason), reportedName)

    suspend fun updateReportStatus(reportId: String, newStatus: String, notes: String = ""): Result<Unit> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            if (!checkIsAdmin()) return Result.failure(Exception("Admin access required"))
            firestore.collection("reports").document(reportId).update(
                mapOf(
                    "status" to newStatus,
                    "adminNotes" to notes,
                    "updatedAt" to Timestamp.now()
                )
            ).await()
            recordAdminAudit(
                action = "REPORT_${newStatus.uppercase()}",
                targetUserId = reportId,
                details = "Report status set to $newStatus. Notes: $notes"
            )
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun deleteAccount(): Result<Unit> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            val uid = currentUid
            if (uid.isNotEmpty()) {
                val profile = getProfile(uid)
                val memberId = profile?.effectiveMemberId.orEmpty()
                if (memberId.isNotEmpty()) {
                    try {
                        firestore.collection("public_user_index").document(memberId).delete().await()
                    } catch (e: Exception) {
                        Log.w("BondlyRepo", "deleteAccount public_user_index/$memberId cleanup note: ${e.message}")
                    }
                }
                if (profile?.publicUserId?.isNotEmpty() == true && profile.publicUserId != memberId) {
                    try {
                        firestore.collection("public_user_index").document(profile.publicUserId).delete().await()
                    } catch (e: Exception) {
                        Log.w("BondlyRepo", "deleteAccount public_user_index/${profile.publicUserId} cleanup note: ${e.message}")
                    }
                }
                try {
                    firestore.collection("public_profiles").document(uid).delete().await()
                } catch (e: Exception) {
                    Log.w("BondlyRepo", "deleteAccount public_profiles/$uid cleanup note: ${e.message}")
                }
                try {
                    firestore.collection("users").document(uid)
                        .collection("private").document("account")
                        .delete().await()
                } catch (e: Exception) {
                    Log.w("BondlyRepo", "deleteAccount private/account cleanup note: ${e.message}")
                }
                firestore.collection("users").document(uid).delete().await()
            }
            auth.currentUser?.delete()?.await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun deleteCurrentUserAccount(): Result<Unit> = deleteAccount()

    // =========================================================================
    // 9. FCM TOKEN MANAGEMENT
    // =========================================================================

    suspend fun registerFcmToken(token: String, previousDeviceToken: String? = null): Boolean {
        val cleanToken = token.trim()
        val cleanPrev = previousDeviceToken?.trim().orEmpty()
        val uid = currentUid
        if (uid.isEmpty() || cleanToken.isEmpty()) return false
        if (!NetworkConnectivityManager.isConnected()) return false
        return fcmTokenSyncMutex.withLock {
            try {
                val nowTs = Timestamp.now()
                val userRef = firestore.collection("users").document(uid)
                val privateRef = userRef.collection("private").document("account")

                // Keep fcmTokens bounded to 20 entries so Firestore rules (max 20) never reject writes.
                // Read live server state inside a transaction (never Source.DEFAULT cache) and fall back
                // strictly to atomic arrayUnion/arrayRemove so stale cached tokens are never resurrected.
                val userSaved = try {
                    syncTokenDocAtomically(
                        docRef = userRef,
                        uid = uid,
                        cleanToken = cleanToken,
                        cleanPrev = cleanPrev,
                        isPrimaryUserDoc = true,
                        nowTs = nowTs
                    )
                } catch (userErr: Exception) {
                    Log.w("BondlyRepo", "registerFcmToken primary doc failed: ${userErr.message}")
                    false
                }

                val privateSaved = try {
                    syncTokenDocAtomically(
                        docRef = privateRef,
                        uid = uid,
                        cleanToken = cleanToken,
                        cleanPrev = cleanPrev,
                        isPrimaryUserDoc = false,
                        nowTs = nowTs
                    )
                } catch (privErr: Exception) {
                    Log.w("BondlyRepo", "registerFcmToken private doc failed: ${privErr.message}")
                    false
                }

                if (userSaved || privateSaved) {
                    Log.i(
                        "BondlyRepo",
                        "registerFcmToken synced (primary=$userSaved, private=$privateSaved, rotated=${cleanPrev.isNotEmpty() && cleanPrev != cleanToken}, length=${cleanToken.length})"
                    )
                }
                // Return true only when BOTH succeeded so callers retry cleanly on partial writes.
                userSaved && privateSaved
            } catch (e: Exception) {
                Log.w("BondlyRepo", "registerFcmToken failed: ${e.message}")
                false
            }
        }
    }

    private suspend fun syncTokenDocAtomically(
        docRef: com.google.firebase.firestore.DocumentReference,
        uid: String,
        cleanToken: String,
        cleanPrev: String,
        isPrimaryUserDoc: Boolean,
        nowTs: Timestamp
    ): Boolean {
        val metaFields = if (isPrimaryUserDoc) {
            mapOf(
                "userId" to uid,
                "fcmTokenUpdatedAt" to nowTs,
                "lastActiveAt" to nowTs
            )
        } else {
            mapOf(
                "userId" to uid,
                "updatedAt" to nowTs
            )
        }

        return try {
            val committed = firestore.runTransaction { tx ->
                val snap = tx.get(docRef)
                if (isPrimaryUserDoc && !snap.exists()) {
                    return@runTransaction false
                }
                val existing = (snap.get("fcmTokens") as? List<*>)
                    ?.mapNotNull { it as? String }
                    .orEmpty()
                val rotated = computeRotatedTokens(
                    existingTokens = existing,
                    newToken = cleanToken,
                    previousDeviceToken = cleanPrev,
                    maxTokens = 20
                )
                tx.set(docRef, metaFields + ("fcmTokens" to rotated), SetOptions.merge())
                true
            }.await()
            committed
        } catch (txErr: Exception) {
            // Never fall back to a full-array overwrite from local cache; use atomic array ops only.
            Log.w("BondlyRepo", "FCM token transaction fallback to arrayUnion/arrayRemove: ${txErr.message}")
            if (isPrimaryUserDoc) {
                val existsOnServer = try {
                    docRef.get(Source.SERVER).await().exists()
                } catch (_: Exception) {
                    false
                }
                if (!existsOnServer) return false
            }
            docRef.set(metaFields + ("fcmTokens" to FieldValue.arrayUnion(cleanToken)), SetOptions.merge()).await()
            if (cleanPrev.isNotEmpty() && cleanPrev != cleanToken) {
                runCatching {
                    docRef.update("fcmTokens", FieldValue.arrayRemove(cleanPrev)).await()
                }
            }
            true
        }
    }

    suspend fun unregisterCurrentFcmToken(tokenOverride: String = "", fallbackToken: String = "") {
        val uid = currentUid
        if (uid.isEmpty() || !NetworkConnectivityManager.isConnected()) return
        try {
            val liveToken = tokenOverride.trim().ifBlank {
                withTimeoutOrNull(1_500L) {
                    FirebaseMessaging.getInstance().token.await()
                }?.trim().orEmpty()
            }
            val tokensToRemove = listOf(liveToken, fallbackToken.trim())
                .filter { it.isNotEmpty() }
                .distinct()
            if (tokensToRemove.isEmpty()) return
            val nowTs = Timestamp.now()
            val removeArg = tokensToRemove.toTypedArray()
            try {
                firestore.collection("users").document(uid).update(
                    mapOf(
                        "fcmTokens" to FieldValue.arrayRemove(*removeArg),
                        "isOnline" to false,
                        "appState" to "background",
                        "activeChatMatchId" to "",
                        "lastActiveAt" to nowTs
                    )
                ).await()
            } catch (_: Exception) {}
            try {
                firestore.collection("users").document(uid)
                    .collection("private").document("account")
                    .update(
                        mapOf(
                            "fcmTokens" to FieldValue.arrayRemove(*removeArg),
                            "updatedAt" to nowTs
                        )
                    ).await()
            } catch (_: Exception) {}
            try {
                firestore.collection("public_profiles").document(uid).update(
                    mapOf(
                        "isOnline" to false,
                        "lastActiveAt" to nowTs
                    )
                ).await()
            } catch (_: Exception) {}
        } catch (e: Exception) {
            Log.w("BondlyRepo", "unregisterCurrentFcmToken note: ${e.message}")
        }
    }

    // =========================================================================
    // 10. ADMIN DASHBOARD & MANAGEMENT (TRUSTED VERIFICATION ONLY)
    // =========================================================================

    /**
     * Verifies trusted administrator privileges strictly from live Firestore data (`Source.SERVER`):
     * 1. `/users/{uid}` where `role == "admin"` AND `accountStatus` is active.
     * 2. Preserved server-managed `/admins/{uid}` allowlist (`active != false` and valid role)
     *    while the user's account remains active.
     * NEVER grants admin based on email addresses, hardcoded IDs, local preferences,
     * cached UI state, or client-side claims.
     */
    suspend fun checkIsAdmin(uid: String = currentUid): Boolean {
        if (uid.isEmpty()) return false
        val activeUser = currentUser ?: return false
        if (uid != activeUser.uid) return false
        if (!NetworkConnectivityManager.isConnected()) {
            return false
        }

        try {
            val userSnap = firestore.collection("users").document(uid).get(Source.SERVER).await()
            if (userSnap.exists()) {
                val accountStatus = userSnap.getString("accountStatus")
                if (!isAccountActive(accountStatus)) {
                    cachedAdminUid = uid
                    cachedAdminStatus = false
                    return false
                }
                val role = userSnap.getString("role")
                if (isTrustedAdminUserRole(role, accountStatus)) {
                    cachedAdminUid = uid
                    cachedAdminStatus = true
                    return true
                }
            }
        } catch (e: Exception) {
            Log.w("BondlyRepo", "checkIsAdmin(users/$uid) note: ${e.message}")
        }

        // Preserved server/console-managed /admins/{uid} allowlist check
        try {
            val adminSnap = firestore.collection("admins").document(uid).get(Source.SERVER).await()
            if (adminSnap.exists()) {
                val active = adminSnap.getBoolean("active")
                val role = adminSnap.getString("role")
                if (isTrustedAdminAllowlistEntry(active, role)) {
                    cachedAdminUid = uid
                    cachedAdminStatus = true
                    return true
                }
            }
        } catch (e: Exception) {
            Log.w("BondlyRepo", "checkIsAdmin(admins/$uid) note: ${e.message}")
        }

        cachedAdminUid = uid
        cachedAdminStatus = false
        return false
    }

    /**
     * Fetches accurate platform-wide user and moderation counts using Firestore server-side
     * count() aggregations (never limited to a 100-document snapshot size).
     */
    suspend fun fetchAdminDashboardStats(): Result<AdminDashboardStats> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        if (!checkIsAdmin()) {
            return Result.failure(Exception("Unauthorized. Admin access required."))
        }

        // Primary path: Cloud Function
        try {
            val res = functions.getHttpsCallable("getAdminDashboardStats").call().await()
            val data = res.getData() as? Map<*, *>
            if (data != null) {
                return Result.success(
                    AdminDashboardStats(
                        totalUsers = (data["totalUsers"] as? Number)?.toLong() ?: 0L,
                        activeUsers = (data["activeUsers"] as? Number)?.toLong() ?: 0L,
                        completedProfiles = (data["completedProfiles"] as? Number)?.toLong() ?: 0L,
                        incompleteProfiles = (data["incompleteProfiles"] as? Number)?.toLong() ?: 0L,
                        maleCount = (data["maleCount"] as? Number)?.toLong() ?: 0L,
                        femaleCount = (data["femaleCount"] as? Number)?.toLong() ?: 0L,
                        matchesCount = (data["matchesCount"] as? Number)?.toLong() ?: 0L,
                        pendingReportsCount = (data["pendingReportsCount"] as? Number)?.toLong() ?: 0L,
                        activeCallsCount = (data["activeCallsCount"] as? Number)?.toLong() ?: 0L
                    )
                )
            }
        } catch (e: Exception) {
            Log.w("BondlyRepo", "getAdminDashboardStats callable fallback to Firestore count(): ${e.message}")
        }

        // Fallback: Direct Firestore server count() aggregations
        return try {
            val totalUsers = firestore.collection("users").count().get(AggregateSource.SERVER).await().count
            val activeUsers = firestore.collection("users").whereEqualTo("accountStatus", "active")
                .count().get(AggregateSource.SERVER).await().count
            val completedProfiles = firestore.collection("users").whereEqualTo("profileCompleted", true)
                .count().get(AggregateSource.SERVER).await().count
            val maleCount = firestore.collection("users").whereIn("gender", listOf("Man", "Male", "Men"))
                .count().get(AggregateSource.SERVER).await().count
            val femaleCount = firestore.collection("users").whereIn("gender", listOf("Woman", "Female", "Women"))
                .count().get(AggregateSource.SERVER).await().count
            val matchesCount = firestore.collection("matches").count().get(AggregateSource.SERVER).await().count
            val pendingReports = firestore.collection("reports").whereEqualTo("status", "pending")
                .count().get(AggregateSource.SERVER).await().count
            val activeCalls = firestore.collection("calls").whereIn("status", listOf("ringing", "active"))
                .count().get(AggregateSource.SERVER).await().count

            Result.success(
                AdminDashboardStats(
                    totalUsers = totalUsers,
                    activeUsers = activeUsers,
                    completedProfiles = completedProfiles,
                    incompleteProfiles = (totalUsers - completedProfiles).coerceAtLeast(0L),
                    maleCount = maleCount,
                    femaleCount = femaleCount,
                    matchesCount = matchesCount,
                    pendingReportsCount = pendingReports,
                    activeCallsCount = activeCalls
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Cursor-based paginated user fetching for the Admin Dashboard so large user bases
     * (thousands of accounts) scale cleanly without truncation.
     */
    suspend fun fetchAdminUsersPage(
        lastDocumentId: String? = null,
        pageSize: Int = 25
    ): Result<AdminUsersPage> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        if (!checkIsAdmin()) {
            return Result.failure(Exception("Unauthorized. Admin access required."))
        }
        return try {
            val safeLimit = pageSize.coerceIn(10, 100).toLong()
            var query: Query = firestore.collection("users")
                .orderBy(FieldPath.documentId())
                .limit(safeLimit + 1)

            if (!lastDocumentId.isNullOrBlank()) {
                query = query.startAfter(lastDocumentId)
            }

            val snap = query.get(Source.SERVER).await()
            val docs = snap.documents
            val hasMore = docs.size > safeLimit
            val pageDocs = if (hasMore) docs.take(safeLimit.toInt()) else docs
            val users = pageDocs.mapNotNull { UserProfileParser.fromSnapshot(it) }
            val nextCursor = pageDocs.lastOrNull()?.id

            Result.success(
                AdminUsersPage(
                    users = users,
                    lastDocumentId = nextCursor,
                    hasMore = hasMore
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Searches registered users in Firestore for Admin Dashboard by Member ID, UID, or Display Name prefix.
     */
    suspend fun searchAdminUsers(query: String): Result<List<UserProfile>> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        if (!checkIsAdmin()) {
            return Result.failure(Exception("Unauthorized. Admin access required."))
        }
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return Result.success(emptyList())

        return try {
            val results = linkedMapOf<String, UserProfile>()

            // 1. Exact Member ID / publicUserId / UID lookup
            val candidates = buildMemberIdCandidates(trimmed)
            for (cand in candidates) {
                try {
                    val s1 = firestore.collection("users").whereEqualTo("memberId", cand).limit(5).get(Source.SERVER).await()
                    s1.documents.mapNotNull { UserProfileParser.fromSnapshot(it) }.forEach { results[it.userId] = it }
                } catch (_: Exception) {}
                try {
                    val s2 = firestore.collection("users").whereEqualTo("publicUserId", cand).limit(5).get(Source.SERVER).await()
                    s2.documents.mapNotNull { UserProfileParser.fromSnapshot(it) }.forEach { results[it.userId] = it }
                } catch (_: Exception) {}
            }

            try {
                val directUid = firestore.collection("users").document(trimmed).get(Source.SERVER).await()
                UserProfileParser.fromSnapshot(directUid)?.let { results[it.userId] = it }
            } catch (_: Exception) {}

            // 2. Display name prefix queries (original casing and capitalized)
            val nameVariants = linkedSetOf(
                trimmed,
                trimmed.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
            )
            for (variant in nameVariants) {
                try {
                    val nameSnap = firestore.collection("users")
                        .orderBy("displayName")
                        .startAt(variant)
                        .endAt("$variant\uf8ff")
                        .limit(20)
                        .get(Source.SERVER).await()
                    nameSnap.documents.mapNotNull { UserProfileParser.fromSnapshot(it) }
                        .forEach { results[it.userId] = it }
                } catch (_: Exception) {}
            }

            Result.success(results.values.toList())
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Triggers admin-only paginated backfill so legacy users get sanitized public_profiles & public_user_index entries.
     * Supports both Cloud Functions (Blaze) and direct admin Firestore sync (Spark).
     */
    suspend fun backfillLegacyPublicProfiles(startAfterUid: String = ""): Result<Pair<Int, Boolean>> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        if (!checkIsAdmin()) {
            return Result.failure(Exception("Unauthorized. Admin access required."))
        }
        try {
            val res = functions.getHttpsCallable("backfillPublicProfiles")
                .call(mapOf("pageSize" to 100, "startAfterUid" to startAfterUid))
                .await()
            val data = res.getData() as? Map<*, *>
            if (data != null) {
                val processed = ((data["processed"] ?: data["syncedCount"]) as? Number)?.toInt() ?: 0
                val hasMore = data["hasMore"] as? Boolean ?: false
                return Result.success(processed to hasMore)
            }
        } catch (e: FirebaseFunctionsException) {
            if (BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(e.code, e.message)) {
                return Result.failure(Exception(e.message ?: "Backfill failed."))
            }
            Log.w("BondlyRepo", "backfillPublicProfiles callable fallback (${e.code}): ${e.message}")
        } catch (e: Exception) {
            Log.w("BondlyRepo", "backfillPublicProfiles callable fallback: ${e.message}")
        }

        // Direct Admin Firestore fallback (works on Spark Free plan without modifying existing /users data)
        return try {
            val pageSize = 100L
            var q = firestore.collection("users")
                .orderBy(FieldPath.documentId())
                .limit(pageSize)
            if (startAfterUid.isNotBlank()) {
                q = q.startAfter(startAfterUid.trim())
            }
            val snap = q.get(Source.SERVER).await()
            var synced = 0
            for (doc in snap.documents) {
                val parsed = UserProfileParser.fromSnapshot(doc) ?: continue
                val safeProfile = if (parsed.userId.isBlank()) parsed.copy(userId = doc.id) else parsed
                syncPublicProjectionStrict(safeProfile)
                synced++
            }
            val hasMore = snap.documents.size >= pageSize.toInt()
            Result.success(synced to hasMore)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun observeAllUsersForAdmin(): Flow<List<UserProfile>> = callbackFlow {
        val reg = firestore.collection("users")
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(100)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) {
                    firestore.collection("users").limit(100).get(Source.SERVER)
                        .addOnSuccessListener { snap ->
                            val list = snap.documents.mapNotNull { UserProfileParser.fromSnapshot(it) }
                            trySend(list)
                        }
                    return@addSnapshotListener
                }
                if (snapshot != null) {
                    if (snapshot.metadata.isFromCache && !NetworkConnectivityManager.isConnected()) {
                        return@addSnapshotListener
                    }
                    val list = snapshot.documents.mapNotNull { UserProfileParser.fromSnapshot(it) }
                    trySend(list)
                }
            }
        awaitClose { reg.remove() }
    }

    suspend fun updateAccountStatusByAdmin(targetUid: String, newStatus: String, reason: String): Result<Unit> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            if (!checkIsAdmin()) return Result.failure(Exception("Unauthorized. Admin access required."))
            val nowTs = Timestamp.now()
            firestore.collection("users").document(targetUid).update(
                mapOf(
                    "accountStatus" to newStatus,
                    "updatedAt" to nowTs
                )
            ).await()
            try {
                firestore.collection("public_profiles").document(targetUid).set(
                    mapOf("userId" to targetUid, "accountStatus" to newStatus, "updatedAt" to nowTs),
                    SetOptions.merge()
                ).await()
                if (isAccountActive(newStatus)) {
                    val refreshedSnap = firestore.collection("users").document(targetUid).get(Source.SERVER).await()
                    UserProfileParser.fromSnapshot(refreshedSnap)?.let { refreshed ->
                        syncPublicProjection(refreshed)
                    }
                }
            } catch (e: Exception) {
                Log.w("BondlyRepo", "updateAccountStatusByAdmin public_profiles sync note for $targetUid: ${e.message}")
            }

            recordAdminAudit(
                action = "UPDATE_STATUS_$newStatus",
                targetUserId = targetUid,
                details = reason
            )
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun sendAdminCustomMessage(targetUid: String, title: String, messageText: String): Result<AdminMessageDeliveryReport> {
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException("No internet connection. Please connect to the internet and try again."))
        }
        return try {
            if (!checkIsAdmin()) {
                return Result.failure(Exception("Unauthorized. Admin access required."))
            }
            if (targetUid.isBlank()) {
                return Result.failure(Exception("Recipient user ID cannot be empty."))
            }

            val finalTitle = if (title.isNotBlank()) title else "Official Mini Match Announcement"

            // 1. Save notification to user's database inbox in Firestore
            val notifId = createNotification(
                targetUid = targetUid,
                title = finalTitle,
                message = messageText,
                type = "admin_announcement",
                targetId = "admin_announcement",
                senderName = "Mini Match Official",
                senderPhotoUrl = "",
                senderId = if (targetUid == currentUid) "system" else currentUid
            )

            if (notifId.isEmpty()) {
                return Result.failure(Exception("Failed to save message to user's database inbox."))
            }

            // 2. Fetch recipient's active FCM tokens to verify device push registration
            val recipientProfile = getProfile(targetUid)
            val tokens = recipientProfile?.fcmTokens ?: emptyList()
            val tokenCount = tokens.size

            // 3. Record Admin Audit Log with token count
            recordAdminAudit(
                action = "SEND_CUSTOM_MESSAGE",
                targetUserId = targetUid,
                details = "Title: $title | Tokens: $tokenCount | Message: $messageText"
            )

            val summary = if (tokenCount > 0) {
                "Message saved to user's inbox. $tokenCount registered push device(s) found; background push delivery requires an active server-side FCM sender."
            } else {
                "Message saved to user's inbox. Recipient currently has 0 registered push devices."
            }

            Result.success(
                AdminMessageDeliveryReport(
                    isSuccess = true,
                    messageId = notifId,
                    isSavedInDatabase = true,
                    registeredDeviceCount = tokenCount,
                    deliveryStatus = if (tokenCount > 0) "queued" else "saved",
                    statusSummary = summary
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun recordAdminAudit(action: String, targetUserId: String, details: String) {
        try {
            val docRef = firestore.collection("admin_audit_logs").document()
            val log = AdminAuditLog(
                logId = docRef.id,
                adminUid = currentUid,
                adminEmail = currentUser?.email ?: "",
                action = action,
                targetUserId = targetUserId,
                details = details,
                createdAt = Timestamp.now()
            )
            docRef.set(log).await()
        } catch (_: Exception) {}
    }

    fun observeAdminAuditLogs(): Flow<List<AdminAuditLog>> = callbackFlow {
        val reg = firestore.collection("admin_audit_logs")
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(50)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    trySend(emptyList())
                    return@addSnapshotListener
                }
                val list = snapshot?.documents?.mapNotNull { it.toObject(AdminAuditLog::class.java) } ?: emptyList()
                trySend(list)
            }
        awaitClose { reg.remove() }
    }

    fun observeModerationReports(): Flow<List<Report>> = callbackFlow {
        val reg = firestore.collection("reports")
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(50)
            .addSnapshotListener { snapshot, _ ->
                val list = snapshot?.documents?.mapNotNull { it.toObject(Report::class.java) } ?: emptyList()
                trySend(list)
            }
        awaitClose { reg.remove() }
    }

    suspend fun dismissReport(reportId: String): Result<Unit> {
        return try {
            firestore.collection("reports").document(reportId).delete().await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun banUser(targetUid: String, reportId: String): Result<Unit> {
        return try {
            if (!checkIsAdmin()) return Result.failure(Exception("Unauthorized. Admin access required."))
            val nowTs = Timestamp.now()
            firestore.collection("users").document(targetUid).update(
                mapOf("accountStatus" to "banned", "updatedAt" to nowTs)
            ).await()
            try {
                firestore.collection("public_profiles").document(targetUid).set(
                    mapOf("userId" to targetUid, "accountStatus" to "banned", "updatedAt" to nowTs),
                    SetOptions.merge()
                ).await()
            } catch (e: Exception) {
                Log.w("BondlyRepo", "banUser public_profiles sync note for $targetUid: ${e.message}")
            }
            dismissReport(reportId)
            recordAdminAudit("BAN_USER", targetUid, "Banned via report: $reportId")
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // =========================================================================
    // 11. USER SESSION ANALYTICS
    // =========================================================================

    suspend fun logUserSession(durationSeconds: Long) {
        val uid = currentUid
        if (uid.isEmpty() || durationSeconds < 1) return
        try {
            val userProfile = getProfile(uid)
            val docRef = firestore.collection("user_sessions").document()
            val now = Timestamp.now()
            val dateStr = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
            val session = UserSession(
                sessionId = docRef.id,
                userId = uid,
                userGender = userProfile?.gender ?: "Unknown",
                startedAt = Timestamp(Date(System.currentTimeMillis() - durationSeconds * 1000L)),
                endedAt = now,
                durationSeconds = durationSeconds,
                dateString = dateStr
            )
            docRef.set(session).await()
        } catch (_: Exception) {}
    }

    fun observeUserSessions(): Flow<List<UserSession>> = callbackFlow {
        val reg = firestore.collection("user_sessions")
            .orderBy("endedAt", Query.Direction.DESCENDING)
            .limit(100)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    trySend(emptyList())
                    return@addSnapshotListener
                }
                val list = snapshot?.documents?.mapNotNull { it.toObject(UserSession::class.java) } ?: emptyList()
                trySend(list)
            }
        awaitClose { reg.remove() }
    }

    fun signOut() {
        auth.signOut()
    }
}
