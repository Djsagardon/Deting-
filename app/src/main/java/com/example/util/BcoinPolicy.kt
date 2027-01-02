package com.example.util

/**
 * Exception raised when a user attempts an action that requires more Bcoin than currently available.
 */
class InsufficientBcoinException(
    val required: Long,
    val available: Long,
    val actionLabel: String
) : Exception(
    "Insufficient Bcoin balance for $actionLabel. Required: $required Bcoin, Available: $available Bcoin."
)

/**
 * Policy options controlling how Bcoin credits and deductions behave.
 *
 * - Existing pre-Bcoin accounts MUST NOT receive the Welcome Bonus retroactively.
 * - All deductions run through atomic, idempotent Firestore transactions with
 *   negative-balance guards and immutable transaction ledger entries.
 * - Existing prices are preserved: Welcome Bonus 10, Rewarded Ad 1, Match Request 1,
 *   Message Sent 1, Audio Call 3 per 5-minute block, Video Call 5 per 5-minute block.
 */
data class BcoinConfig(
    val welcomeBonusAmount: Long = BcoinPolicy.WELCOME_BONUS_AMOUNT,
    val rewardedAdAmount: Long = BcoinPolicy.REWARDED_AD_AMOUNT,
    val matchRequestCost: Long = BcoinPolicy.MATCH_REQUEST_COST,
    val messageCost: Long = BcoinPolicy.MESSAGE_COST,
    val videoCallCostPerBlock: Long = BcoinPolicy.VIDEO_CALL_COST_PER_BLOCK,
    val audioCallCostPerBlock: Long = BcoinPolicy.AUDIO_CALL_COST_PER_BLOCK,
    val callBlockDurationSeconds: Int = BcoinPolicy.CALL_BLOCK_SECONDS,
    val welcomeBonusEnabled: Boolean = true,
    val matchRequestDeductionsEnabled: Boolean = true,
    val messageDeductionsEnabled: Boolean = true,
    val callDeductionsEnabled: Boolean = true,
    val chargePartialCallBlocks: Boolean = false,
    val chargeCallReceiver: Boolean = false
)

object BcoinPolicy {
    const val WELCOME_BONUS_AMOUNT = 10L
    const val REWARDED_AD_AMOUNT = 1L
    const val REWARDED_AD_COOLDOWN_MS = 10_000L
    const val MATCH_REQUEST_COST = 1L
    const val MESSAGE_COST = 1L
    const val VIDEO_CALL_COST_PER_BLOCK = 5L
    const val AUDIO_CALL_COST_PER_BLOCK = 3L
    const val CALL_BLOCK_SECONDS = 300

    /**
     * Single source of truth for active Bcoin configuration.
     * Review partial-block, participant, and existing-user transition behavior before enabling deductions.
     */
    @Volatile
    var activeConfig: BcoinConfig = BcoinConfig()

    fun welcomeBonusTxId(userId: String): String = "welcome_${sanitizeId(userId)}"

    fun matchRequestTxId(requestId: String): String = "match_req_${sanitizeId(requestId)}"

    fun messageTxId(messageId: String): String = "msg_${sanitizeId(messageId)}"

    fun callBlockTxId(callId: String, blockIndex: Int): String =
        "call_${sanitizeId(callId)}_b${blockIndex.coerceAtLeast(1)}"

    fun rewardedAdTxId(sessionToken: String): String =
        "ad_${sanitizeId(sessionToken)}"

    /**
     * Computes billable 5-minute call blocks from connected call duration.
     * Returns 0 for unanswered, unsuccessful, or zero-duration calls.
     */
    fun calculateCallBlocks(
        connectedDurationSeconds: Int,
        blockDurationSeconds: Int = CALL_BLOCK_SECONDS,
        chargePartialBlocks: Boolean = false
    ): Int {
        if (connectedDurationSeconds <= 0 || blockDurationSeconds <= 0) return 0
        val fullBlocks = connectedDurationSeconds / blockDurationSeconds
        val remainder = connectedDurationSeconds % blockDurationSeconds
        return if (chargePartialBlocks && remainder > 0) fullBlocks + 1 else fullBlocks
    }

    /**
     * Computes total Bcoin cost for a connected call based on type, duration, and participant role.
     */
    fun calculateCallCharge(
        connectedDurationSeconds: Int,
        isVideo: Boolean,
        isCaller: Boolean,
        config: BcoinConfig = activeConfig
    ): Long {
        if (!isCaller && !config.chargeCallReceiver) return 0L
        val blocks = calculateCallBlocks(
            connectedDurationSeconds = connectedDurationSeconds,
            blockDurationSeconds = config.callBlockDurationSeconds,
            chargePartialBlocks = config.chargePartialCallBlocks
        )
        if (blocks <= 0) return 0L
        val rate = if (isVideo) config.videoCallCostPerBlock else config.audioCallCostPerBlock
        return blocks * rate
    }

    /**
     * Validates that a balance deduction is valid and never produces a negative balance.
     */
    fun canAfford(balance: Long, cost: Long): Boolean {
        return cost >= 0L && balance >= cost
    }

    /**
     * Authoritative rule determining whether a user is exempt from spending Bcoins.
     * ONLY an active account whose trusted Firestore user document has `role == "admin"`
     * qualifies. Never use email addresses, local preferences, hardcoded UIDs, or UI flags.
     */
    fun isAdminBcoinExempt(role: String?, accountStatus: String?): Boolean {
        val normalizedStatus = accountStatus?.trim()?.lowercase().orEmpty()
        val isActive = normalizedStatus.isEmpty() || normalizedStatus == "active"
        return isActive && role?.trim() == "admin"
    }

    fun formatAmount(amount: Long): String = "$amount Bcoin"

    fun formatSignedAmount(amount: Long, isCredit: Boolean): String {
        val absAmount = if (amount < 0L) -amount else amount
        return if (isCredit) "+$absAmount Bcoin" else "-$absAmount Bcoin"
    }

    fun sanitizeId(raw: String): String {
        return raw.trim()
            .replace(Regex("[^A-Za-z0-9_-]"), "_")
            .take(80)
            .ifEmpty { "unknown" }
    }
}
