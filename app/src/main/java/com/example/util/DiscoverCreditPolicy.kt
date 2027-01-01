package com.example.util

/**
 * Pure, unit-testable policy governing Discover daily credit consumption.
 *
 * Rules:
 * - Opening, refreshing, reloading, recomposing, or retrying Discover NEVER deducts credits.
 * - The first eligible profile shown to the user is free to view.
 * - Each subsequent intentional profile action (pass, swipe up to pass, match request, super like)
 *   deducts exactly 1 Discover credit, up to [DAILY_LIMIT] per day (Asia/Kolkata midnight reset).
 * - Duplicate callbacks/retries for the same profile ID are idempotent (charged at most once).
 * - Verified admins are exempt from daily Discover limits.
 * - Deleted profiles skipped automatically never deduct a Discover credit.
 */
object DiscoverCreditPolicy {
    const val DAILY_LIMIT = 10

    sealed class Decision {
        data class ChargeOne(val nextUsedCount: Int, val remainingAfter: Int) : Decision()
        data class NoCharge(val reason: String, val currentUsedCount: Int, val remaining: Int) : Decision()
        data class LimitReached(val usedCount: Int, val dailyLimit: Int) : Decision()
    }

    fun evaluateActionCredit(
        targetUid: String,
        usedToday: Int,
        isAdmin: Boolean,
        isTargetDeleted: Boolean,
        alreadyChargedProfileIds: Set<String>,
        dailyLimit: Int = DAILY_LIMIT
    ): Decision {
        val cleanTarget = targetUid.trim()
        val safeUsed = usedToday.coerceAtLeast(0)
        val safeRemaining = (dailyLimit - safeUsed).coerceAtLeast(0)

        if (cleanTarget.isEmpty()) {
            return Decision.NoCharge("empty_target", safeUsed, safeRemaining)
        }
        if (isTargetDeleted) {
            return Decision.NoCharge("target_deleted", safeUsed, safeRemaining)
        }
        if (isAdmin) {
            return Decision.NoCharge("admin_exempt", safeUsed, dailyLimit)
        }
        if (cleanTarget in alreadyChargedProfileIds) {
            return Decision.NoCharge("already_charged", safeUsed, safeRemaining)
        }
        if (safeUsed >= dailyLimit) {
            return Decision.LimitReached(usedCount = safeUsed, dailyLimit = dailyLimit)
        }
        val nextCount = (safeUsed + 1).coerceAtMost(dailyLimit)
        return Decision.ChargeOne(
            nextUsedCount = nextCount,
            remainingAfter = (dailyLimit - nextCount).coerceAtLeast(0)
        )
    }

    /**
     * Checks whether a Discover load/refresh/recomposition should deduct credits.
     * Always false: only intentional profile actions deduct credits.
     */
    fun shouldDeductOnLoadOrRefresh(): Boolean = false

    /**
     * Filters out inactive, deleted, suspended, banned, or incomplete profiles.
     */
    fun isProfileEligibleStatus(accountStatus: String?, profileCompleted: Boolean): Boolean {
        if (!profileCompleted) return false
        val normalized = accountStatus?.trim()?.lowercase().orEmpty()
        return normalized.isEmpty() || normalized == "active"
    }
}
