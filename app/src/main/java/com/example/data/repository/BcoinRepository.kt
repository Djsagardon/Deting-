package com.example.data.repository

import android.util.Log
import com.example.data.model.BcoinParser
import com.example.data.model.BcoinTransaction
import com.example.data.model.BcoinTransactionType
import com.example.data.model.BcoinTransactionsState
import com.example.data.model.BcoinWallet
import com.example.data.model.BcoinWalletState
import com.example.util.BcoinPolicy
import com.example.util.InsufficientBcoinException
import com.example.util.NetworkConnectivityManager
import com.example.util.NoInternetException
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

/**
 * Firestore-backed Bcoin wallet and immutable ledger repository.
 *
 * Security note (Firebase Spark Free plan):
 * Without Blaze Cloud Functions, wallet transactions execute from the authenticated client inside
 * atomic Firestore transactions protected by hardened `firestore.rules` (owner-only reads,
 * safe 0-balance initialization, welcome-bonus once-only deterministic transaction lock, monotonic
 * non-negative deduction checks, and append-only immutable ledger entries).
 */
class BcoinRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val authProvider: () -> FirebaseAuth? = {
        try {
            FirebaseAuth.getInstance()
        } catch (_: Exception) {
            null
        }
    }
) {
    companion object {
        private const val TAG = "BcoinRepo"
        const val COLLECTION_WALLETS = "bcoin_wallets"
        const val SUBCOLLECTION_TRANSACTIONS = "transactions"

        private val inFlightWalletInits: MutableSet<String> = ConcurrentHashMap.newKeySet()

        internal fun checkOwnerMatch(requestedUid: String, authenticatedUid: String?): String? {
            val cleanReq = requestedUid.trim()
            val cleanAuth = authenticatedUid?.trim().orEmpty()
            return when {
                cleanReq.isEmpty() -> "EMPTY_UID"
                cleanAuth.isEmpty() -> "UNAUTHENTICATED"
                cleanAuth != cleanReq -> "UID_MISMATCH"
                else -> null
            }
        }

        internal fun mapFirestoreErrorMessage(
            codeName: String?,
            isTransactions: Boolean = false
        ): String {
            val subject = if (isTransactions) "Bcoin activity" else "Bcoin wallet"
            return when (codeName?.uppercase()) {
                "PERMISSION_DENIED" ->
                    "Your $subject could not be accessed because permission was denied. Please try again after signing in or updating to the latest app rules."
                "UNAUTHENTICATED" ->
                    "Your sign-in session has expired. Please sign out and sign in again to load your $subject."
                "UNAVAILABLE", "DEADLINE_EXCEEDED" ->
                    "Unable to reach your $subject right now. Check your internet connection and try again."
                "FAILED_PRECONDITION" ->
                    "Your $subject is temporarily unavailable while data settings finish updating. Please try again shortly."
                else ->
                    "Unable to load your $subject right now. Please try again."
            }
        }
    }

    private fun walletDoc(userId: String) =
        firestore.collection(COLLECTION_WALLETS).document(userId)

    private fun txDoc(userId: String, txId: String) =
        walletDoc(userId).collection(SUBCOLLECTION_TRANSACTIONS).document(txId)

    private fun currentAuthUidOrNull(): String? = try {
        authProvider()?.currentUser?.uid?.trim()?.takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        null
    }

    private fun mapWalletError(error: Throwable, isTransactions: Boolean = false): Pair<String, String?> {
        val codeName = (error as? FirebaseFirestoreException)?.code?.name
        return mapFirestoreErrorMessage(codeName, isTransactions) to codeName
    }

    private fun requireMatchingAuthUid(cleanUid: String): Boolean {
        val issue = checkOwnerMatch(cleanUid, currentAuthUidOrNull())
        if (issue != null) {
            Log.w(TAG, "Blocked wallet access for '$cleanUid' (reason=$issue)")
            return false
        }
        return true
    }

    /**
     * Observes live Bcoin wallet balance and totals directly from Firestore.
     * Waits for matching Firebase Auth state before attaching the Firestore listener so transient
     * signed-out states do not emit misleading PERMISSION_DENIED errors.
     */
    fun observeWallet(userId: String): Flow<BcoinWalletState> = callbackFlow {
        val cleanUid = userId.trim()
        if (cleanUid.isEmpty()) {
            trySend(BcoinWalletState.NotInitialized)
            close()
            return@callbackFlow
        }

        val auth = authProvider()
        var firestoreReg: ListenerRegistration? = null
        var attachedUid: String? = null

        fun attachForUid() {
            if (attachedUid == cleanUid && firestoreReg != null) return
            firestoreReg?.remove()
            attachedUid = cleanUid
            trySend(BcoinWalletState.Loading)
            firestoreReg = walletDoc(cleanUid).addSnapshotListener { snapshot, error ->
                if (error != null) {
                    val (message, codeName) = mapWalletError(error, isTransactions = false)
                    Log.w(
                        TAG,
                        "observeWallet error (code=${codeName ?: "UNKNOWN"}, authPresent=${currentAuthUidOrNull() != null}): ${error.message}"
                    )
                    trySend(BcoinWalletState.Error(message = message, errorCode = codeName))
                    return@addSnapshotListener
                }
                if (snapshot == null || !snapshot.exists()) {
                    trySend(BcoinWalletState.NotInitialized)
                    return@addSnapshotListener
                }
                val wallet = BcoinParser.walletFromSnapshot(snapshot)
                if (wallet != null) {
                    trySend(BcoinWalletState.Ready(wallet))
                } else {
                    trySend(BcoinWalletState.NotInitialized)
                }
            }
        }

        fun evaluateAuth(uid: String?) {
            when (checkOwnerMatch(cleanUid, uid)) {
                null -> attachForUid()
                else -> {
                    firestoreReg?.remove()
                    firestoreReg = null
                    attachedUid = null
                    trySend(
                        BcoinWalletState.Error(
                            message = mapFirestoreErrorMessage("UNAUTHENTICATED"),
                            errorCode = "UNAUTHENTICATED"
                        )
                    )
                }
            }
        }

        evaluateAuth(currentAuthUidOrNull())
        val authListener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            evaluateAuth(firebaseAuth.currentUser?.uid)
        }
        try {
            auth?.addAuthStateListener(authListener)
        } catch (_: Exception) {
            // Best-effort listener registration
        }

        awaitClose {
            firestoreReg?.remove()
            try {
                auth?.removeAuthStateListener(authListener)
            } catch (_: Exception) {
                // Ignore detach issues
            }
        }
    }

    /**
     * Observes real-time Bcoin transaction ledger entries with explicit Loading / Ready / Error states.
     * Waits for matching Firebase Auth state before querying Firestore.
     */
    fun observeTransactionsState(
        userId: String,
        limitCount: Long = 100L
    ): Flow<BcoinTransactionsState> = callbackFlow {
        val cleanUid = userId.trim()
        if (cleanUid.isEmpty()) {
            trySend(BcoinTransactionsState.Ready(emptyList()))
            close()
            return@callbackFlow
        }

        val auth = authProvider()
        var firestoreReg: ListenerRegistration? = null
        var attachedUid: String? = null

        fun attachForUid() {
            if (attachedUid == cleanUid && firestoreReg != null) return
            firestoreReg?.remove()
            attachedUid = cleanUid
            trySend(BcoinTransactionsState.Loading)
            firestoreReg = walletDoc(cleanUid)
                .collection(SUBCOLLECTION_TRANSACTIONS)
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(limitCount.coerceIn(1L, 200L))
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        val (message, codeName) = mapWalletError(error, isTransactions = true)
                        Log.w(
                            TAG,
                            "observeTransactionsState error (code=${codeName ?: "UNKNOWN"}): ${error.message}"
                        )
                        trySend(BcoinTransactionsState.Error(message = message, errorCode = codeName))
                        return@addSnapshotListener
                    }
                    val list = snapshot?.documents
                        ?.mapNotNull { BcoinParser.transactionFromSnapshot(it) }
                        .orEmpty()
                    trySend(BcoinTransactionsState.Ready(list))
                }
        }

        fun evaluateAuth(uid: String?) {
            when (checkOwnerMatch(cleanUid, uid)) {
                null -> attachForUid()
                else -> {
                    firestoreReg?.remove()
                    firestoreReg = null
                    attachedUid = null
                    trySend(
                        BcoinTransactionsState.Error(
                            message = mapFirestoreErrorMessage("UNAUTHENTICATED", isTransactions = true),
                            errorCode = "UNAUTHENTICATED"
                        )
                    )
                }
            }
        }

        evaluateAuth(currentAuthUidOrNull())
        val authListener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            evaluateAuth(firebaseAuth.currentUser?.uid)
        }
        try {
            auth?.addAuthStateListener(authListener)
        } catch (_: Exception) {
            // Best-effort listener registration
        }

        awaitClose {
            firestoreReg?.remove()
            try {
                auth?.removeAuthStateListener(authListener)
            } catch (_: Exception) {
                // Ignore detach issues
            }
        }
    }

    /**
     * Observes real-time Bcoin transaction ledger entries ordered newest-first.
     */
    fun observeTransactions(userId: String, limitCount: Long = 100L): Flow<List<BcoinTransaction>> = callbackFlow {
        val cleanUid = userId.trim()
        if (cleanUid.isEmpty() || !requireMatchingAuthUid(cleanUid)) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }

        val reg = walletDoc(cleanUid)
            .collection(SUBCOLLECTION_TRANSACTIONS)
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(limitCount.coerceIn(1L, 200L))
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    val codeName = (error as? FirebaseFirestoreException)?.code?.name ?: "UNKNOWN"
                    Log.w(TAG, "observeTransactions error (code=$codeName): ${error.message}")
                    trySend(emptyList())
                    return@addSnapshotListener
                }
                val list = snapshot?.documents
                    ?.mapNotNull { BcoinParser.transactionFromSnapshot(it) }
                    .orEmpty()
                trySend(list)
            }

        awaitClose { reg.remove() }
    }

    suspend fun getWalletOnce(userId: String): BcoinWallet? {
        val cleanUid = userId.trim()
        if (cleanUid.isEmpty() || !requireMatchingAuthUid(cleanUid)) return null
        return try {
            val source = if (NetworkConnectivityManager.isConnected()) Source.SERVER else Source.DEFAULT
            BcoinParser.walletFromSnapshot(walletDoc(cleanUid).get(source).await())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val codeName = (e as? FirebaseFirestoreException)?.code?.name ?: "UNKNOWN"
            Log.w(TAG, "getWalletOnce note (code=$codeName): ${e.message}")
            null
        }
    }

    /**
     * Safely and idempotently initializes a 0-balance wallet for an authenticated user
     * ONLY if `/bcoin_wallets/{userId}` does not already exist.
     *
     * Never overwrites, resets, or awards retroactive credits to existing wallets.
     * Safe to retry; concurrent calls for the same UID are deduplicated.
     */
    suspend fun ensureWalletInitialized(userId: String): Result<Boolean> {
        val cleanUid = userId.trim()
        if (cleanUid.isEmpty()) return Result.success(false)
        if (!requireMatchingAuthUid(cleanUid)) {
            return Result.failure(
                FirebaseFirestoreException(
                    mapFirestoreErrorMessage("UNAUTHENTICATED"),
                    FirebaseFirestoreException.Code.UNAUTHENTICATED
                )
            )
        }
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException())
        }
        if (!inFlightWalletInits.add(cleanUid)) {
            return Result.success(false)
        }

        val wRef = walletDoc(cleanUid)
        return try {
            val created = firestore.runTransaction { tx ->
                val existingWallet = tx.get(wRef)
                if (existingWallet.exists()) {
                    return@runTransaction false
                }
                val nowTs = Timestamp.now()
                tx.set(
                    wRef,
                    mapOf(
                        "userId" to cleanUid,
                        "balance" to 0L,
                        "totalEarned" to 0L,
                        "totalSpent" to 0L,
                        "welcomeBonusClaimed" to false,
                        "lastTxId" to "",
                        "createdAt" to nowTs,
                        "updatedAt" to nowTs
                    )
                )
                true
            }.await()
            Result.success(created)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "ensureWalletInitialized($cleanUid) failed: ${e.message}")
            Result.failure(e)
        } finally {
            inFlightWalletInits.remove(cleanUid)
        }
    }

    /**
     * Awards exactly 10 Bcoin ONCE to a genuinely new account that just finished account creation
     * and mandatory profile setup. Existing accounts and repeat logins/reinstalls are strictly ignored.
     *
     * Returns Result.success(true) if awarded, Result.success(false) if already claimed or ineligible.
     */
    suspend fun awardWelcomeBonusIfNewUser(
        userId: String,
        isBrandNewCompletedAccount: Boolean
    ): Result<Boolean> {
        if (!isBrandNewCompletedAccount || !BcoinPolicy.activeConfig.welcomeBonusEnabled) {
            return Result.success(false)
        }
        val cleanUid = userId.trim()
        if (cleanUid.isEmpty()) return Result.success(false)
        if (!requireMatchingAuthUid(cleanUid)) {
            return Result.failure(
                FirebaseFirestoreException(
                    mapFirestoreErrorMessage("UNAUTHENTICATED"),
                    FirebaseFirestoreException.Code.UNAUTHENTICATED
                )
            )
        }
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException())
        }
        if (!inFlightWalletInits.add(cleanUid)) {
            return Result.success(false)
        }

        val bonusAmount = BcoinPolicy.activeConfig.welcomeBonusAmount
        val wRef = walletDoc(cleanUid)
        val tId = BcoinPolicy.welcomeBonusTxId(cleanUid)
        val tRef = txDoc(cleanUid, tId)

        return try {
            val awarded = firestore.runTransaction { tx ->
                val existingWallet = tx.get(wRef)
                val existingTx = tx.get(tRef)
                if (existingWallet.exists() || existingTx.exists()) {
                    return@runTransaction false
                }
                val nowTs = Timestamp.now()
                tx.set(
                    wRef,
                    mapOf(
                        "userId" to cleanUid,
                        "balance" to bonusAmount,
                        "totalEarned" to bonusAmount,
                        "totalSpent" to 0L,
                        "welcomeBonusClaimed" to true,
                        "lastTxId" to tId,
                        "createdAt" to nowTs,
                        "updatedAt" to nowTs
                    )
                )
                tx.set(
                    tRef,
                    mapOf(
                        "id" to tId,
                        "userId" to cleanUid,
                        "type" to BcoinTransactionType.WELCOME_BONUS.key,
                        "amount" to bonusAmount,
                        "direction" to "credit",
                        "reason" to "Welcome bonus for completing your Mini Match profile",
                        "balanceAfter" to bonusAmount,
                        "referenceId" to cleanUid,
                        "createdAt" to nowTs
                    )
                )
                true
            }.await()
            Result.success(awarded)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "awardWelcomeBonusIfNewUser($cleanUid) note: ${e.message}")
            Result.failure(e)
        } finally {
            inFlightWalletInits.remove(cleanUid)
        }
    }

    /**
     * Atomically and idempotently credits exactly `BcoinPolicy.REWARDED_AD_AMOUNT` (1 Bcoin)
     * after the official Google AdMob `OnUserEarnedRewardListener` callback fires.
     *
     * Uses `FieldValue.serverTimestamp()` for `updatedAt` so Firestore Security Rules enforce
     * cooldown strictly against server `request.time` (zero clock skew or timestamp spoofing).
     * Creates the wallet safely at the reward amount if it does not yet exist; never resets
     * existing balances or `welcomeBonusClaimed`.
     *
     * Spark plan note: True AdMob SSV webhooks require a backend HTTP server (Blaze Cloud
     * Functions). Without Blaze, Firestore Rules strictly cap credits to +1 Bcoin per unique
     * `ad_<token>` ledger record with a 10-second cooldown and append-only audit trail.
     */
    suspend fun creditForRewardedAd(
        userId: String,
        sessionToken: String,
        isTestMode: Boolean
    ): Result<Long> {
        val cleanUid = userId.trim()
        val cleanToken = sessionToken.trim()
        if (cleanUid.isEmpty() || cleanToken.length < 8) {
            return Result.failure(IllegalArgumentException("Invalid rewarded ad session."))
        }
        if (!requireMatchingAuthUid(cleanUid)) {
            return Result.failure(
                FirebaseFirestoreException(
                    mapFirestoreErrorMessage("UNAUTHENTICATED"),
                    FirebaseFirestoreException.Code.UNAUTHENTICATED
                )
            )
        }
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException())
        }

        val rewardAmount = BcoinPolicy.activeConfig.rewardedAdAmount.coerceIn(1L, 1L)
        val txId = BcoinPolicy.rewardedAdTxId(cleanToken)
        val wRef = walletDoc(cleanUid)
        val tRef = txDoc(cleanUid, txId)
        val reason = if (isTestMode) {
            "Rewarded video ad completed (Test Ad)"
        } else {
            "Rewarded video ad completed"
        }

        return try {
            val updatedBalance = firestore.runTransaction { tx ->
                val existingTx = tx.get(tRef)
                if (existingTx.exists()) {
                    // Idempotent retry: already credited once for this ad presentation
                    return@runTransaction existingTx.getLong("balanceAfter") ?: 0L
                }
                val walletSnap = tx.get(wRef)
                val newBalance: Long
                val newEarned: Long
                if (!walletSnap.exists()) {
                    newBalance = rewardAmount
                    newEarned = rewardAmount
                    tx.set(
                        wRef,
                        mapOf(
                            "userId" to cleanUid,
                            "balance" to newBalance,
                            "totalEarned" to newEarned,
                            "totalSpent" to 0L,
                            "welcomeBonusClaimed" to false,
                            "lastTxId" to txId,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                } else {
                    val currentBalance = (walletSnap.getLong("balance") ?: 0L).coerceAtLeast(0L)
                    val currentEarned = (walletSnap.getLong("totalEarned") ?: 0L).coerceAtLeast(0L)
                    newBalance = currentBalance + rewardAmount
                    newEarned = currentEarned + rewardAmount
                    tx.update(
                        wRef,
                        mapOf(
                            "balance" to newBalance,
                            "totalEarned" to newEarned,
                            "lastTxId" to txId,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
                tx.set(
                    tRef,
                    mapOf(
                        "id" to txId,
                        "userId" to cleanUid,
                        "type" to BcoinTransactionType.REWARDED_AD.key,
                        "amount" to rewardAmount,
                        "direction" to "credit",
                        "reason" to reason,
                        "balanceAfter" to newBalance,
                        "referenceId" to cleanToken.take(128),
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                )
                newBalance
            }.await()
            Result.success(updatedBalance)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "creditForRewardedAd($cleanUid, $txId) failed: ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * Atomically and idempotently deducts Bcoin for a single successful match request.
     */
    suspend fun deductForMatchRequest(
        userId: String,
        requestId: String,
        targetName: String = ""
    ): Result<Long> {
        val config = BcoinPolicy.activeConfig
        if (!config.matchRequestDeductionsEnabled) {
            return Result.success(-1L)
        }
        val cleanName = targetName.trim()
        val reason = if (cleanName.isNotEmpty()) {
            "Match request sent to $cleanName"
        } else {
            "Match request sent"
        }
        return deductAtomic(
            userId = userId,
            txId = BcoinPolicy.matchRequestTxId(requestId),
            type = BcoinTransactionType.MATCH_REQUEST,
            cost = config.matchRequestCost,
            reason = reason,
            referenceId = requestId
        )
    }

    /**
     * Atomically and idempotently deducts Bcoin for a single sent message.
     * Receiving messages is always free.
     */
    suspend fun deductForMessage(
        userId: String,
        messageId: String
    ): Result<Long> {
        val config = BcoinPolicy.activeConfig
        if (!config.messageDeductionsEnabled) {
            return Result.success(-1L)
        }
        return deductAtomic(
            userId = userId,
            txId = BcoinPolicy.messageTxId(messageId),
            type = BcoinTransactionType.MESSAGE_SENT,
            cost = config.messageCost,
            reason = "Message sent",
            referenceId = messageId
        )
    }

    /**
     * Atomically and idempotently charges one 5-minute block for a connected voice/video call.
     * Never charges before a call connects, on unanswered calls, or below zero balance.
     */
    suspend fun chargeCallBlock(
        userId: String,
        callId: String,
        isVideo: Boolean,
        isCaller: Boolean,
        blockIndex: Int
    ): Result<Long> {
        val config = BcoinPolicy.activeConfig
        if (!config.callDeductionsEnabled || blockIndex < 1) {
            return Result.success(-1L)
        }
        if (!isCaller && !config.chargeCallReceiver) {
            return Result.success(-1L)
        }
        val type = if (isVideo) BcoinTransactionType.VIDEO_CALL else BcoinTransactionType.AUDIO_CALL
        val cost = if (isVideo) config.videoCallCostPerBlock else config.audioCallCostPerBlock
        val callLabel = if (isVideo) "Video call" else "Audio call"
        return deductAtomic(
            userId = userId,
            txId = BcoinPolicy.callBlockTxId(callId, blockIndex),
            type = type,
            cost = cost,
            reason = "$callLabel (5-min block #$blockIndex)",
            referenceId = callId
        )
    }

    /**
     * Verifies directly from the authoritative Firestore `/users/{uid}` document (`Source.SERVER`)
     * whether the caller has an active account with `role == "admin"`.
     * Never uses email matching, local preferences, hardcoded UIDs, or cached UI flags.
     */
    suspend fun isVerifiedAdminRoleForBcoinExemption(userId: String): Boolean {
        val cleanUid = userId.trim()
        if (cleanUid.isEmpty() || !requireMatchingAuthUid(cleanUid)) return false
        if (!NetworkConnectivityManager.isConnected()) return false
        return try {
            val snap = firestore.collection("users").document(cleanUid).get(Source.SERVER).await()
            if (!snap.exists()) return false
            BcoinPolicy.isAdminBcoinExempt(
                role = snap.getString("role"),
                accountStatus = snap.getString("accountStatus")
            )
        } catch (e: Exception) {
            Log.w(TAG, "isVerifiedAdminRoleForBcoinExemption($cleanUid) note: ${e.message}")
            false
        }
    }

    /**
     * Checks whether the caller has enough Bcoins for the first 5-minute block of a call.
     * Verified active admins (`users/{uid}.role == "admin"`) are always exempt.
     * Returns null when eligible, or an InsufficientBcoinException when blocked.
     */
    suspend fun checkSufficientBalanceForCall(
        userId: String,
        isVideo: Boolean
    ): InsufficientBcoinException? {
        val config = BcoinPolicy.activeConfig
        if (!config.callDeductionsEnabled) return null
        val cleanUid = userId.trim()
        if (isVerifiedAdminRoleForBcoinExemption(cleanUid)) return null
        val cost = if (isVideo) config.videoCallCostPerBlock else config.audioCallCostPerBlock
        val actionLabel = if (isVideo) "start a video call" else "start an audio call"
        val wallet = getWalletOnce(cleanUid)
        val available = wallet?.balance ?: 0L
        return if (!BcoinPolicy.canAfford(available, cost)) {
            InsufficientBcoinException(
                required = cost,
                available = available,
                actionLabel = actionLabel
            )
        } else {
            null
        }
    }

    /**
     * Prepared debit state read during the read phase of a Firestore transaction.
     * Call [readDebitPlanInTransaction] BEFORE any transaction writes, then call
     * [applyDebitPlanInTransaction] during the write phase.
     */
    data class PendingDebitPlan(
        val userId: String,
        val txId: String,
        val type: BcoinTransactionType,
        val cost: Long,
        val reason: String,
        val referenceId: String,
        val alreadyCharged: Boolean,
        val newBalance: Long,
        val newSpent: Long,
        val isAdminExempt: Boolean = false
    )

    fun readDebitPlanInTransaction(
        tx: com.google.firebase.firestore.Transaction,
        userId: String,
        txId: String,
        type: BcoinTransactionType,
        cost: Long,
        reason: String,
        referenceId: String
    ): PendingDebitPlan {
        val cleanUid = userId.trim()
        // Authoritative role check directly inside the Firestore transaction so clients cannot
        // spoof exemption and verified admins never spend Bcoins even under concurrent changes.
        val userSnap = tx.get(firestore.collection("users").document(cleanUid))
        if (userSnap.exists() && BcoinPolicy.isAdminBcoinExempt(
                role = userSnap.getString("role"),
                accountStatus = userSnap.getString("accountStatus")
            )
        ) {
            return PendingDebitPlan(
                userId = cleanUid,
                txId = txId,
                type = type,
                cost = 0L,
                reason = reason,
                referenceId = referenceId,
                alreadyCharged = true,
                newBalance = 0L,
                newSpent = 0L,
                isAdminExempt = true
            )
        }
        val wRef = walletDoc(cleanUid)
        val tRef = txDoc(cleanUid, txId)
        val existingTx = tx.get(tRef)
        if (existingTx.exists()) {
            return PendingDebitPlan(
                userId = cleanUid,
                txId = txId,
                type = type,
                cost = cost,
                reason = reason,
                referenceId = referenceId,
                alreadyCharged = true,
                newBalance = existingTx.getLong("balanceAfter") ?: 0L,
                newSpent = 0L
            )
        }
        val walletSnap = tx.get(wRef)
        if (!walletSnap.exists()) {
            throw InsufficientBcoinException(
                required = cost,
                available = 0L,
                actionLabel = type.label
            )
        }
        val currentBalance = walletSnap.getLong("balance") ?: 0L
        val currentSpent = walletSnap.getLong("totalSpent") ?: 0L
        if (!BcoinPolicy.canAfford(currentBalance, cost)) {
            throw InsufficientBcoinException(
                required = cost,
                available = currentBalance,
                actionLabel = type.label
            )
        }
        return PendingDebitPlan(
            userId = cleanUid,
            txId = txId,
            type = type,
            cost = cost,
            reason = reason,
            referenceId = referenceId,
            alreadyCharged = false,
            newBalance = currentBalance - cost,
            newSpent = currentSpent + cost
        )
    }

    fun applyDebitPlanInTransaction(
        tx: com.google.firebase.firestore.Transaction,
        plan: PendingDebitPlan
    ) {
        if (plan.isAdminExempt || plan.alreadyCharged || plan.cost <= 0L) return
        val wRef = walletDoc(plan.userId)
        val tRef = txDoc(plan.userId, plan.txId)
        val nowTs = Timestamp.now()
        tx.update(
            wRef,
            mapOf(
                "balance" to plan.newBalance,
                "totalSpent" to plan.newSpent,
                "lastTxId" to plan.txId,
                "updatedAt" to nowTs
            )
        )
        tx.set(
            tRef,
            mapOf(
                "id" to plan.txId,
                "userId" to plan.userId,
                "type" to plan.type.key,
                "amount" to plan.cost,
                "direction" to "debit",
                "reason" to plan.reason.take(180),
                "balanceAfter" to plan.newBalance,
                "referenceId" to plan.referenceId.take(128),
                "createdAt" to nowTs
            )
        )
    }

    private suspend fun deductAtomic(
        userId: String,
        txId: String,
        type: BcoinTransactionType,
        cost: Long,
        reason: String,
        referenceId: String
    ): Result<Long> {
        val cleanUid = userId.trim()
        if (cleanUid.isEmpty() || cost <= 0L) {
            return Result.success(-1L)
        }
        if (!requireMatchingAuthUid(cleanUid)) {
            return Result.failure(
                FirebaseFirestoreException(
                    mapFirestoreErrorMessage("UNAUTHENTICATED"),
                    FirebaseFirestoreException.Code.UNAUTHENTICATED
                )
            )
        }
        if (!NetworkConnectivityManager.isConnected()) {
            return Result.failure(NoInternetException())
        }

        val wRef = walletDoc(cleanUid)
        val tRef = txDoc(cleanUid, txId)

        return try {
            val updatedBalance = firestore.runTransaction { tx ->
                // Enforce verified admin exemption strictly from authoritative /users/{uid}
                val userSnap = tx.get(firestore.collection("users").document(cleanUid))
                if (userSnap.exists() && BcoinPolicy.isAdminBcoinExempt(
                        role = userSnap.getString("role"),
                        accountStatus = userSnap.getString("accountStatus")
                    )
                ) {
                    return@runTransaction -1L
                }
                val existingTx = tx.get(tRef)
                if (existingTx.exists()) {
                    // Idempotent retry: already deducted once for this action
                    return@runTransaction existingTx.getLong("balanceAfter") ?: 0L
                }
                val walletSnap = tx.get(wRef)
                if (!walletSnap.exists()) {
                    throw InsufficientBcoinException(
                        required = cost,
                        available = 0L,
                        actionLabel = type.label
                    )
                }
                val currentBalance = walletSnap.getLong("balance") ?: 0L
                val currentSpent = walletSnap.getLong("totalSpent") ?: 0L
                if (!BcoinPolicy.canAfford(currentBalance, cost)) {
                    throw InsufficientBcoinException(
                        required = cost,
                        available = currentBalance,
                        actionLabel = type.label
                    )
                }
                val newBalance = currentBalance - cost
                val newSpent = currentSpent + cost
                val nowTs = Timestamp.now()

                tx.update(
                    wRef,
                    mapOf(
                        "balance" to newBalance,
                        "totalSpent" to newSpent,
                        "lastTxId" to txId,
                        "updatedAt" to nowTs
                    )
                )
                tx.set(
                    tRef,
                    mapOf(
                        "id" to txId,
                        "userId" to cleanUid,
                        "type" to type.key,
                        "amount" to cost,
                        "direction" to "debit",
                        "reason" to reason.take(180),
                        "balanceAfter" to newBalance,
                        "referenceId" to referenceId.take(128),
                        "createdAt" to nowTs
                    )
                )
                newBalance
            }.await()
            Result.success(updatedBalance)
        } catch (e: CancellationException) {
            throw e
        } catch (e: InsufficientBcoinException) {
            Result.failure(e)
        } catch (e: Exception) {
            Log.w(TAG, "deductAtomic($cleanUid, $txId) failed: ${e.message}")
            Result.failure(e)
        }
    }
}
