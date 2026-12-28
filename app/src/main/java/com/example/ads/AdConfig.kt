package com.example.ads

import com.example.BuildConfig

/**
 * Centralized AdMob configuration, official test ID fallbacks, frequency capping
 * (including meaningful user-action gating and global cooldown across full-screen formats),
 * App Open Ad freshness/cooldown rules, and duplicate-reward protection helpers.
 *
 * NOTE: AdMob App IDs and Ad Unit IDs embedded in an Android APK are NOT confidential
 * and can be inspected from the compiled APK.
 */
data class InterstitialFrequencyConfig(
    val enabled: Boolean = true,
    val cooldownMs: Long = 120_000L,      // 2 minutes between interstitials
    val minGapAfterAnyAdMs: Long = 60_000L, // Minimum gap after ANY full-screen ad dismissal
    val minActionsBetweenAds: Int = 2,    // At least 2 meaningful user actions before showing an interstitial
    val maxPerSession: Int = 5,           // Max interstitials per app session
    val minGapAfterCallMs: Long = 30_000L // Never show right after a voice/video call ends
)

data class AppOpenFrequencyConfig(
    val enabled: Boolean = true,
    val cooldownMs: Long = 15 * 60_000L,      // 15 minutes between App Open ads
    val minGapAfterAnyAdMs: Long = 60_000L,   // Minimum gap after ANY full-screen ad dismissal
    val maxPerSession: Int = 4,               // Max App Open ads per session
    val cacheMaxAgeMs: Long = 4 * 60 * 60_000L, // Google guidance: expire App Open cache after 4 hours
    val minBackgroundDurationMs: Long = 5_000L, // Skip rapid app switches under 5 seconds
    val coldStartWaitWindowMs: Long = 4_000L  // Non-blocking cold-start window to prevent late pop-ins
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
    data class Crediting(val amount: Long) : RewardUiFeedback()
    data class Credited(val amount: Long, val newBalance: Long, val isTestMode: Boolean = false) : RewardUiFeedback()
    data class EarnedTestMode(val amount: Int, val rewardType: String, val isSimulated: Boolean = false) : RewardUiFeedback()
    data class EarnedPendingVerification(val amount: Int, val rewardType: String) : RewardUiFeedback()
    data object DismissedIncomplete : RewardUiFeedback()
    data object DuplicateIgnored : RewardUiFeedback()
    data class Unavailable(val reason: String) : RewardUiFeedback()
}

object AdConfig {
    // Official Google AdMob Test IDs ONLY (never commit production IDs here)
    const val OFFICIAL_TEST_APP_ID = "ca-app-pub-3940256099942544~3347511713"
    const val OFFICIAL_TEST_APP_OPEN_AD_UNIT_ID = "ca-app-pub-3940256099942544/9257395921"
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

    val appOpenAdUnitId: String
        get() = sanitizeId(BuildConfig.ADMOB_APP_OPEN_AD_UNIT_ID)
            .takeIf { isValidAdUnitId(it) } ?: OFFICIAL_TEST_APP_OPEN_AD_UNIT_ID

    val interstitialAdUnitId: String
        get() = sanitizeId(BuildConfig.ADMOB_INTERSTITIAL_AD_UNIT_ID)
            .takeIf { isValidAdUnitId(it) } ?: OFFICIAL_TEST_INTERSTITIAL_AD_UNIT_ID

    val rewardedAdUnitId: String
        get() = sanitizeId(BuildConfig.ADMOB_REWARDED_AD_UNIT_ID)
            .takeIf { isValidAdUnitId(it) } ?: OFFICIAL_TEST_REWARDED_AD_UNIT_ID

    val isUsingOfficialTestAppId: Boolean
        get() = appId == OFFICIAL_TEST_APP_ID

    val isUsingOfficialTestAdUnits: Boolean
        get() = appOpenAdUnitId == OFFICIAL_TEST_APP_OPEN_AD_UNIT_ID &&
            interstitialAdUnitId == OFFICIAL_TEST_INTERSTITIAL_AD_UNIT_ID &&
            rewardedAdUnitId == OFFICIAL_TEST_REWARDED_AD_UNIT_ID

    val isTestMode: Boolean
        get() = BuildConfig.ADMOB_TEST_MODE ||
            appId == OFFICIAL_TEST_APP_ID ||
            appOpenAdUnitId == OFFICIAL_TEST_APP_OPEN_AD_UNIT_ID ||
            interstitialAdUnitId == OFFICIAL_TEST_INTERSTITIAL_AD_UNIT_ID ||
            rewardedAdUnitId == OFFICIAL_TEST_REWARDED_AD_UNIT_ID

    /**
     * Policy guard: Google's public sample App ID (`ca-app-pub-3940256099942544~3347511713`)
     * has no publisher UMP/GDPR form configured in AdMob Console, so UMP may return an error
     * and leave `canRequestAds == false` forever.
     *
     * We allow a non-personalized (`npa=1`) fallback ONLY when:
     * - UMP reported an error and cannot grant ads, AND
     * - ALL of the App ID and Ad Unit IDs are strictly Google's official test IDs.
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

    @Volatile
    var appOpenPolicy: AppOpenFrequencyConfig = AppOpenFrequencyConfig()

    // Test-mode display reward (never credited to production Firestore Bcoin balance)
    const val DEFAULT_TEST_REWARD_AMOUNT = 1
    const val DEFAULT_TEST_REWARD_TYPE = "Test Bcoin"
}

/**
 * Pure, thread-safe frequency cap, meaningful-action counter, and cooldown guard for Interstitial Ads.
 * Prevents excessive interruptions, immediate post-dismissal ads, simultaneous ads, and ads during/right after calls.
 */
class InterstitialFrequencyTracker(
    private val configProvider: () -> InterstitialFrequencyConfig = { AdConfig.interstitialPolicy }
) {
    private var shownCountInSession: Int = 0
    private var meaningfulActionsSinceLastAd: Int = 0
    private var lastShownTimestampMs: Long = 0L
    private var lastAnyAdDismissedTimestampMs: Long = 0L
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
        if (meaningfulActionsSinceLastAd < cfg.minActionsBetweenAds) return false
        if (lastShownTimestampMs > 0L && (nowMs - lastShownTimestampMs) < cfg.cooldownMs) return false
        if (lastAnyAdDismissedTimestampMs > 0L && (nowMs - lastAnyAdDismissedTimestampMs) < cfg.minGapAfterAnyAdMs) return false
        if (lastCallEndedTimestampMs > 0L && (nowMs - lastCallEndedTimestampMs) < cfg.minGapAfterCallMs) return false
        return true
    }

    @Synchronized
    fun recordMeaningfulAction() {
        meaningfulActionsSinceLastAd += 1
    }

    @Synchronized
    fun markShown(nowMs: Long) {
        shownCountInSession += 1
        meaningfulActionsSinceLastAd = 0
        lastShownTimestampMs = nowMs
    }

    @Synchronized
    fun recordAnyFullScreenAdDismissed(nowMs: Long) {
        lastAnyAdDismissedTimestampMs = nowMs
    }

    @Synchronized
    fun recordCallEnded(nowMs: Long) {
        lastCallEndedTimestampMs = nowMs
    }

    @Synchronized
    fun resetSession() {
        shownCountInSession = 0
        meaningfulActionsSinceLastAd = 0
        lastShownTimestampMs = 0L
        lastAnyAdDismissedTimestampMs = 0L
        lastCallEndedTimestampMs = 0L
    }

    @Synchronized
    fun sessionShownCount(): Int = shownCountInSession

    @Synchronized
    fun actionsSinceLastAd(): Int = meaningfulActionsSinceLastAd
}

/**
 * Pure, thread-safe eligibility tracker for Google App Open Ads.
 * Enforces 4-hour cache freshness, cooldown, session cap, minimum background time,
 * global post-dismissal cooldown, and call/ad overlap prevention.
 */
class AppOpenFrequencyTracker(
    private val configProvider: () -> AppOpenFrequencyConfig = { AdConfig.appOpenPolicy }
) {
    private var shownCountInSession: Int = 0
    private var lastShownTimestampMs: Long = 0L
    private var lastAnyAdDismissedTimestampMs: Long = 0L
    private var lastBackgroundedTimestampMs: Long = 0L
    private var lastCallEndedTimestampMs: Long = 0L

    @Synchronized
    fun isCacheFresh(loadTimeMs: Long, nowMs: Long): Boolean {
        if (loadTimeMs <= 0L) return false
        val ageMs = nowMs - loadTimeMs
        return ageMs in 0 until configProvider().cacheMaxAgeMs
    }

    @Synchronized
    fun canShow(
        nowMs: Long,
        loadTimeMs: Long,
        isAdShowing: Boolean,
        isCallActive: Boolean,
        isImportantFlowActive: Boolean,
        isForegroundReturn: Boolean
    ): Boolean {
        val cfg = configProvider()
        if (!cfg.enabled) return false
        if (isAdShowing || isCallActive || isImportantFlowActive) return false
        if (!isCacheFresh(loadTimeMs, nowMs)) return false
        if (shownCountInSession >= cfg.maxPerSession) return false
        if (lastShownTimestampMs > 0L && (nowMs - lastShownTimestampMs) < cfg.cooldownMs) return false
        if (lastAnyAdDismissedTimestampMs > 0L && (nowMs - lastAnyAdDismissedTimestampMs) < cfg.minGapAfterAnyAdMs) return false
        if (lastCallEndedTimestampMs > 0L && (nowMs - lastCallEndedTimestampMs) < 30_000L) return false
        if (isForegroundReturn) {
            if (lastBackgroundedTimestampMs <= 0L) return false
            if ((nowMs - lastBackgroundedTimestampMs) < cfg.minBackgroundDurationMs) return false
        }
        return true
    }

    @Synchronized
    fun recordBackgrounded(nowMs: Long) {
        lastBackgroundedTimestampMs = nowMs
    }

    @Synchronized
    fun markShown(nowMs: Long) {
        shownCountInSession += 1
        lastShownTimestampMs = nowMs
    }

    @Synchronized
    fun recordAnyFullScreenAdDismissed(nowMs: Long) {
        lastAnyAdDismissedTimestampMs = nowMs
    }

    @Synchronized
    fun recordCallEnded(nowMs: Long) {
        lastCallEndedTimestampMs = nowMs
    }

    @Synchronized
    fun resetSession() {
        shownCountInSession = 0
        lastShownTimestampMs = 0L
        lastAnyAdDismissedTimestampMs = 0L
        lastBackgroundedTimestampMs = 0L
        lastCallEndedTimestampMs = 0L
    }

    @Synchronized
    fun sessionShownCount(): Int = shownCountInSession
}

/**
 * Pure, thread-safe coordinator for the initial cold-start App Open Ad window.
 *
 * Solves the cold-start race condition cleanly without freezing the splash screen or violating
 * AdMob policy:
 * - Opens a short bounded window (default 4s) on eligible cold launches.
 * - If the App Open Ad loads (or is already cached) within the window and the app is in an
 *   eligible state, `tryConsumeForShow` grants EXACTLY ONE show attempt for this launch.
 * - Once the window expires, is cancelled (e.g. call/notification/load failure), or is consumed,
 *   late-loaded ads NEVER pop up unexpectedly mid-session; they remain cached for the next
 *   eligible background/lock-screen return.
 */
class ColdStartAppOpenCoordinator(
    private val configProvider: () -> AppOpenFrequencyConfig = { AdConfig.appOpenPolicy }
) {
    private var launchTimestampMs: Long = 0L
    private var windowActive: Boolean = false
    private var consumedForLaunch: Boolean = false

    @Synchronized
    fun beginLaunch(launchTimeMs: Long, isSuppressed: Boolean) {
        if (consumedForLaunch) return
        if (isSuppressed) {
            windowActive = false
            consumedForLaunch = true
            launchTimestampMs = launchTimeMs
            return
        }
        if (launchTimestampMs <= 0L) {
            launchTimestampMs = launchTimeMs
            windowActive = configProvider().enabled
        }
    }

    @Synchronized
    fun isWindowActive(nowMs: Long): Boolean {
        if (!windowActive || consumedForLaunch || launchTimestampMs <= 0L) return false
        val maxWait = configProvider().coldStartWaitWindowMs.coerceAtLeast(0L)
        if ((nowMs - launchTimestampMs) > maxWait) {
            windowActive = false
            return false
        }
        return true
    }

    @Synchronized
    fun remainingWindowMs(nowMs: Long): Long {
        if (!isWindowActive(nowMs)) return 0L
        val maxWait = configProvider().coldStartWaitWindowMs.coerceAtLeast(0L)
        return (maxWait - (nowMs - launchTimestampMs)).coerceAtLeast(0L)
    }

    @Synchronized
    fun tryConsumeForShow(
        nowMs: Long,
        isAdReady: Boolean,
        isEligible: Boolean
    ): Boolean {
        if (!isWindowActive(nowMs)) return false
        if (!isAdReady || !isEligible) return false
        consumedForLaunch = true
        windowActive = false
        return true
    }

    @Synchronized
    fun markConsumed() {
        consumedForLaunch = true
        windowActive = false
    }

    @Synchronized
    fun cancelWindow() {
        windowActive = false
        consumedForLaunch = true
    }

    @Synchronized
    fun isConsumed(): Boolean = consumedForLaunch

    @Synchronized
    fun resetForNewLaunch() {
        launchTimestampMs = 0L
        windowActive = false
        consumedForLaunch = false
    }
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
