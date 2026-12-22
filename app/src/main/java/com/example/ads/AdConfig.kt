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
    data class Failed(val message: String, val errorCode: Int? = null) : AdLoadState()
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

    private val appIdRegex = Regex("""^ca-app-pub-\d+~\d+$""")
    private val adUnitIdRegex = Regex("""^ca-app-pub-\d+/\d+$""")

    fun sanitizeId(raw: String?): String {
        if (raw == null) return ""
        var v = raw.trim()
        while (v.length >= 2 && ((v.startsWith("\"") && v.endsWith("\"")) || (v.startsWith("'") && v.endsWith("'")))) {
            v = v.substring(1, v.length - 1).trim()
        }
        return v
    }

    fun isValidAppId(id: String): Boolean = appIdRegex.matches(sanitizeId(id))

    fun isValidAdUnitId(id: String): Boolean = adUnitIdRegex.matches(sanitizeId(id))

    val appId: String
        get() = sanitizeId(BuildConfig.ADMOB_APP_ID).takeIf { isValidAppId(it) } ?: OFFICIAL_TEST_APP_ID

    val interstitialAdUnitId: String
        get() = sanitizeId(BuildConfig.ADMOB_INTERSTITIAL_AD_UNIT_ID)
            .takeIf { isValidAdUnitId(it) } ?: OFFICIAL_TEST_INTERSTITIAL_AD_UNIT_ID

    val rewardedAdUnitId: String
        get() = sanitizeId(BuildConfig.ADMOB_REWARDED_AD_UNIT_ID)
            .takeIf { isValidAdUnitId(it) } ?: OFFICIAL_TEST_REWARDED_AD_UNIT_ID

    val isUsingOfficialTestAppId: Boolean
        get() = appId == OFFICIAL_TEST_APP_ID

    val isUsingOfficialTestAdUnits: Boolean
        get() = interstitialAdUnitId == OFFICIAL_TEST_INTERSTITIAL_AD_UNIT_ID &&
            rewardedAdUnitId == OFFICIAL_TEST_REWARDED_AD_UNIT_ID

    val isTestMode: Boolean
        get() = BuildConfig.ADMOB_TEST_MODE ||
            appId == OFFICIAL_TEST_APP_ID ||
            interstitialAdUnitId == OFFICIAL_TEST_INTERSTITIAL_AD_UNIT_ID ||
            rewardedAdUnitId == OFFICIAL_TEST_REWARDED_AD_UNIT_ID

    /**
     * Policy guard: Google's public sample App ID (`ca-app-pub-3940256099942544~3347511713`)
     * has no publisher UMP/GDPR form configured in AdMob Console, so UMP may return an error
     * and leave `canRequestAds == false` forever.
     *
     * We allow a non-personalized (`npa=1`) fallback ONLY when:
     * - UMP reported an error and cannot grant ads, AND
     * - BOTH the App ID and Ad Unit IDs are strictly Google's official test IDs.
     *
     * Production App IDs / Ad Unit IDs NEVER bypass UMP consent requirements.
     */
    fun shouldAllowNonPersonalizedTestFallback(
        umpCanRequestAds: Boolean,
        isOfficialTestAppId: Boolean,
        isOfficialTestAdUnits: Boolean,
        umpHadError: Boolean
    ): Boolean = !umpCanRequestAds && umpHadError && isOfficialTestAppId && isOfficialTestAdUnits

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
