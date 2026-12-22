package com.example.ads

import com.example.BuildConfig

/**
 * Centralized AdMob configuration, official test ID fallbacks, frequency capping,
 * and duplicate-reward protection helpers.
 *
 * NOTE: AdMob App IDs and Ad Unit IDs embedded in an Android APK are NOT confidential
 * and can be inspected from the compiled APK.
 */
data class InterstitialFrequencyConfig(
    val enabled: Boolean = true,
    val cooldownMs: Long = 120_000L,      // 2 minutes between chat-open interstitials
    val maxPerSession: Int = 5,           // Max chat-open interstitials per app session
    val minGapAfterCallMs: Long = 30_000L // Never show right after a voice/video call ends
)

sealed class AdLoadState {
    data object Idle : AdLoadState()
    data object Loading : AdLoadState()
    data object Ready : AdLoadState()
    data class Failed(val message: String) : AdLoadState()
}

data class TestRewardEvent(
    val sessionId: String,
    val rewardAmount: Int,
    val rewardType: String,
    val sourceLabel: String,
    val timestampMs: Long
)

sealed class RewardUiFeedback {
    data class EarnedTestMode(val amount: Int, val rewardType: String, val isSimulated: Boolean = false) : RewardUiFeedback()
    data object DismissedIncomplete : RewardUiFeedback()
    data object DuplicateIgnored : RewardUiFeedback()
    data class Unavailable(val reason: String) : RewardUiFeedback()
}

object AdConfig {
    // Official Google AdMob Test IDs ONLY (never commit production IDs here)
    const val OFFICIAL_TEST_APP_ID = "ca-app-pub-3940256099942544~3347511713"
    const val OFFICIAL_TEST_INTERSTITIAL_AD_UNIT_ID = "ca-app-pub-3940256099942544/1033173712"
    const val OFFICIAL_TEST_REWARDED_AD_UNIT_ID = "ca-app-pub-3940256099942544/5224354917"

    val appId: String
        get() = BuildConfig.ADMOB_APP_ID.ifBlank { OFFICIAL_TEST_APP_ID }

    val interstitialAdUnitId: String
        get() = BuildConfig.ADMOB_INTERSTITIAL_AD_UNIT_ID.ifBlank { OFFICIAL_TEST_INTERSTITIAL_AD_UNIT_ID }

    val rewardedAdUnitId: String
        get() = BuildConfig.ADMOB_REWARDED_AD_UNIT_ID.ifBlank { OFFICIAL_TEST_REWARDED_AD_UNIT_ID }

    val isTestMode: Boolean
        get() = BuildConfig.ADMOB_TEST_MODE ||
            appId == OFFICIAL_TEST_APP_ID ||
            interstitialAdUnitId == OFFICIAL_TEST_INTERSTITIAL_AD_UNIT_ID ||
            rewardedAdUnitId == OFFICIAL_TEST_REWARDED_AD_UNIT_ID

    @Volatile
    var interstitialPolicy: InterstitialFrequencyConfig = InterstitialFrequencyConfig()

    // Test-mode display reward (never credited to production Firestore Bcoin balance)
    const val DEFAULT_TEST_REWARD_AMOUNT = 1
    const val DEFAULT_TEST_REWARD_TYPE = "Test Bcoin"
}

/**
 * Pure, thread-safe frequency cap and cooldown guard for Interstitial Ads.
 * Prevents excessive interruptions, simultaneous ads, and ads during/right after calls.
 */
class InterstitialFrequencyTracker(
    private val configProvider: () -> InterstitialFrequencyConfig = { AdConfig.interstitialPolicy }
) {
    private var shownCountInSession: Int = 0
    private var lastShownTimestampMs: Long = 0L
    private var lastCallEndedTimestampMs: Long = 0L

    @Synchronized
    fun canShow(
        nowMs: Long,
        isAdShowing: Boolean,
        isCallActive: Boolean,
        isImportantFlowActive: Boolean
    ): Boolean {
        val cfg = configProvider()
        if (!cfg.enabled) return false
        if (isAdShowing || isCallActive || isImportantFlowActive) return false
        if (shownCountInSession >= cfg.maxPerSession) return false
        if (lastShownTimestampMs > 0L && (nowMs - lastShownTimestampMs) < cfg.cooldownMs) return false
        if (lastCallEndedTimestampMs > 0L && (nowMs - lastCallEndedTimestampMs) < cfg.minGapAfterCallMs) return false
        return true
    }

    @Synchronized
    fun markShown(nowMs: Long) {
        shownCountInSession += 1
        lastShownTimestampMs = nowMs
    }

    @Synchronized
    fun recordCallEnded(nowMs: Long) {
        lastCallEndedTimestampMs = nowMs
    }

    @Synchronized
    fun resetSession() {
        shownCountInSession = 0
        lastShownTimestampMs = 0L
        lastCallEndedTimestampMs = 0L
    }

    @Synchronized
    fun sessionShownCount(): Int = shownCountInSession
}

/**
 * Prevents duplicate `onUserEarnedReward` callbacks from crediting the same ad presentation twice.
 */
class RewardCallbackDeduplicator(private val maxRememberedSessions: Int = 100) {
    private val claimedSessionIds = LinkedHashSet<String>()

    @Synchronized
    fun tryClaim(sessionId: String): Boolean {
        val cleanId = sessionId.trim()
        if (cleanId.isEmpty()) return false
        if (!claimedSessionIds.add(cleanId)) {
            return false
        }
        while (claimedSessionIds.size > maxRememberedSessions) {
            val iterator = claimedSessionIds.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            } else {
                break
            }
        }
        return true
    }

    @Synchronized
    fun reset() {
        claimedSessionIds.clear()
    }
}
