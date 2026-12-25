package com.example

import com.example.ads.AdConfig
import com.example.ads.AppOpenFrequencyConfig
import com.example.ads.AppOpenFrequencyTracker
import com.example.ads.ColdStartAppOpenCoordinator
import com.example.ads.InterstitialFrequencyConfig
import com.example.ads.InterstitialFrequencyTracker
import com.example.ads.RewardCallbackDeduplicator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdMobUnitTest {

    @Test
    fun adConfig_usesOfficialGoogleTestIdsByDefault() {
        assertEquals("ca-app-pub-3940256099942544~3347511713", AdConfig.OFFICIAL_TEST_APP_ID)
        assertEquals("ca-app-pub-3940256099942544/9257395921", AdConfig.OFFICIAL_TEST_APP_OPEN_AD_UNIT_ID)
        assertEquals("ca-app-pub-3940256099942544/1033173712", AdConfig.OFFICIAL_TEST_INTERSTITIAL_AD_UNIT_ID)
        assertEquals("ca-app-pub-3940256099942544/5224354917", AdConfig.OFFICIAL_TEST_REWARDED_AD_UNIT_ID)
        assertTrue(AdConfig.isTestMode)
    }

    @Test
    fun interstitialFrequencyTracker_enforcesTwoActionsGlobalGapCooldownCapAndProtectedStates() {
        val cfg = InterstitialFrequencyConfig(
            enabled = true,
            cooldownMs = 120_000L,
            minGapAfterAnyAdMs = 60_000L,
            minActionsBetweenAds = 2,
            maxPerSession = 2,
            minGapAfterCallMs = 30_000L
        )
        val tracker = InterstitialFrequencyTracker { cfg }

        // Blocked until 2 meaningful user actions have occurred
        assertFalse(tracker.canShow(nowMs = 100_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))
        tracker.recordMeaningfulAction()
        assertEquals(1, tracker.actionsSinceLastAd())
        assertFalse(tracker.canShow(nowMs = 100_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))
        tracker.recordMeaningfulAction()
        assertEquals(2, tracker.actionsSinceLastAd())

        // Allowed once 2 meaningful actions happened and nothing protected is active
        assertTrue(tracker.canShow(nowMs = 100_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))

        // Never show simultaneously with another ad, active call, or onboarding/login
        assertFalse(tracker.canShow(nowMs = 100_000L, isAdShowing = true, isCallActive = false, isImportantFlowActive = false))
        assertFalse(tracker.canShow(nowMs = 100_000L, isAdShowing = false, isCallActive = true, isImportantFlowActive = false))
        assertFalse(tracker.canShow(nowMs = 100_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = true))

        // After showing once, action counter resets AND cooldown blocks immediate repeat
        tracker.markShown(100_000L)
        assertEquals(1, tracker.sessionShownCount())
        assertEquals(0, tracker.actionsSinceLastAd())
        assertFalse(tracker.canShow(nowMs = 150_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))
        tracker.recordMeaningfulAction()
        tracker.recordMeaningfulAction()
        assertFalse(tracker.canShow(nowMs = 150_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))
        assertTrue(tracker.canShow(nowMs = 220_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))

        // Global gap blocks showing immediately after ANY full-screen ad dismissal (e.g. App Open / Rewarded)
        tracker.recordAnyFullScreenAdDismissed(200_000L)
        assertFalse(tracker.canShow(nowMs = 240_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))
        assertTrue(tracker.canShow(nowMs = 260_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))

        // Post-call gap blocks ads immediately after ending a call
        tracker.recordCallEnded(250_000L)
        assertFalse(tracker.canShow(nowMs = 270_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))
        assertTrue(tracker.canShow(nowMs = 285_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))

        // Second show hits maxPerSession cap
        tracker.markShown(285_000L)
        assertEquals(2, tracker.sessionShownCount())
        tracker.recordMeaningfulAction()
        tracker.recordMeaningfulAction()
        assertFalse(tracker.canShow(nowMs = 999_999L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))

        // Reset restores eligibility (after 2 actions)
        tracker.resetSession()
        assertEquals(0, tracker.sessionShownCount())
        assertEquals(0, tracker.actionsSinceLastAd())
        tracker.recordMeaningfulAction()
        tracker.recordMeaningfulAction()
        assertTrue(tracker.canShow(nowMs = 1_000_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))
    }

    @Test
    fun appOpenFrequencyTracker_enforcesFreshnessCooldownBackgroundDurationAndGuards() {
        val cfg = AppOpenFrequencyConfig(
            enabled = true,
            cooldownMs = 15 * 60_000L,
            minGapAfterAnyAdMs = 60_000L,
            maxPerSession = 2,
            cacheMaxAgeMs = 4 * 60 * 60_000L,
            minBackgroundDurationMs = 5_000L
        )
        val tracker = AppOpenFrequencyTracker { cfg }
        val loadTime = 1_000_000L

        // Cache freshness check (4-hour limit)
        assertTrue(tracker.isCacheFresh(loadTime, loadTime + 1_000L))
        assertTrue(tracker.isCacheFresh(loadTime, loadTime + (4 * 60 * 60_000L) - 1L))
        assertFalse(tracker.isCacheFresh(loadTime, loadTime + (4 * 60 * 60_000L)))
        assertFalse(tracker.isCacheFresh(0L, loadTime))

        // Eligible on cold start with fresh cache
        assertTrue(
            tracker.canShow(
                nowMs = loadTime + 2_000L,
                loadTimeMs = loadTime,
                isAdShowing = false,
                isCallActive = false,
                isImportantFlowActive = false,
                isForegroundReturn = false
            )
        )

        // Never show over active call, another full-screen ad, or protected flow
        assertFalse(tracker.canShow(loadTime + 2_000L, loadTime, true, false, false, false))
        assertFalse(tracker.canShow(loadTime + 2_000L, loadTime, false, true, false, false))
        assertFalse(tracker.canShow(loadTime + 2_000L, loadTime, false, false, true, false))

        // Expired cache blocked
        assertFalse(tracker.canShow(loadTime + 5 * 60 * 60_000L, loadTime, false, false, false, false))

        // Mark first App Open ad shown -> cooldown enforced
        tracker.markShown(loadTime + 2_000L)
        assertEquals(1, tracker.sessionShownCount())
        assertFalse(tracker.canShow(loadTime + 60_000L, loadTime, false, false, false, false))

        // Foreground return requires >= 5s in background
        val afterCooldown = loadTime + 16 * 60_000L
        tracker.recordBackgrounded(afterCooldown - 2_000L)
        assertFalse(tracker.canShow(afterCooldown, loadTime, false, false, false, isForegroundReturn = true))
        tracker.recordBackgrounded(afterCooldown - 10_000L)
        assertTrue(tracker.canShow(afterCooldown, loadTime, false, false, false, isForegroundReturn = true))

        // Global post-dismissal cooldown blocks App Open right after Interstitial/Rewarded
        tracker.recordAnyFullScreenAdDismissed(afterCooldown - 30_000L)
        assertFalse(tracker.canShow(afterCooldown, loadTime, false, false, false, isForegroundReturn = true))
        assertTrue(tracker.canShow(afterCooldown + 31_000L, loadTime, false, false, false, isForegroundReturn = true))

        // Session cap enforced
        tracker.markShown(afterCooldown + 31_000L)
        assertFalse(tracker.canShow(afterCooldown + 2 * 60 * 60_000L, loadTime, false, false, false, false))
    }

    @Test
    fun interstitialFrequencyTracker_respectsDisabledFlag() {
        val tracker = InterstitialFrequencyTracker {
            InterstitialFrequencyConfig(enabled = false)
        }
        tracker.recordMeaningfulAction()
        tracker.recordMeaningfulAction()
        assertFalse(tracker.canShow(nowMs = 100_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))
    }

    @Test
    fun rewardCallbackDeduplicator_preventsDuplicateCredits() {
        val dedup = RewardCallbackDeduplicator(maxRememberedSessions = 3)
        assertFalse(dedup.tryClaim(""))
        assertFalse(dedup.tryClaim("   "))

        assertTrue(dedup.tryClaim("session_1"))
        assertFalse(dedup.tryClaim("session_1")) // duplicate blocked!

        assertTrue(dedup.tryClaim("session_2"))
        assertTrue(dedup.tryClaim("session_3"))
        assertFalse(dedup.tryClaim("session_2")) // still remembered and blocked!

        // Evicts oldest when exceeding maxRememberedSessions
        assertTrue(dedup.tryClaim("session_4"))
        assertTrue(dedup.tryClaim("session_1"))
    }

    @Test
    fun adConfig_sanitizesQuotesAndValidatesAppIdVsAdUnitId() {
        assertEquals(
            "ca-app-pub-3940256099942544~3347511713",
            AdConfig.sanitizeId("  \"ca-app-pub-3940256099942544~3347511713\"  ")
        )
        assertEquals(
            "ca-app-pub-3940256099942544/9257395921",
            AdConfig.sanitizeId("'ca-app-pub-3940256099942544/9257395921'")
        )
        assertTrue(AdConfig.isValidAppId("ca-app-pub-3940256099942544~3347511713"))
        assertFalse(AdConfig.isValidAppId("ca-app-pub-3940256099942544/1033173712")) // Ad unit ID must NOT pass as App ID
        assertFalse(AdConfig.isValidAppId(""))

        assertTrue(AdConfig.isValidAdUnitId("ca-app-pub-3940256099942544/9257395921"))
        assertTrue(AdConfig.isValidAdUnitId("ca-app-pub-3940256099942544/1033173712"))
        assertTrue(AdConfig.isValidAdUnitId("ca-app-pub-3940256099942544/5224354917"))
        assertFalse(AdConfig.isValidAdUnitId("ca-app-pub-3940256099942544~3347511713")) // App ID must NOT pass as Ad Unit ID
        assertFalse(AdConfig.isValidAdUnitId("invalid"))
    }

    @Test
    fun umpFallback_onlyUnblocksOfficialGoogleTestIdsWhenUmpErrors() {
        // Test IDs + UMP error -> allow non-personalized test ad fallback
        assertTrue(
            AdConfig.shouldAllowNonPersonalizedTestFallback(
                umpCanRequestAds = false,
                isOfficialTestAppId = true,
                isOfficialTestAdUnits = true,
                umpHadError = true
            )
        )
        // If UMP succeeded without error and says cannot request ads -> do NOT bypass
        assertFalse(
            AdConfig.shouldAllowNonPersonalizedTestFallback(
                umpCanRequestAds = false,
                isOfficialTestAppId = true,
                isOfficialTestAdUnits = true,
                umpHadError = false
            )
        )
        // Production App ID -> NEVER bypass UMP consent
        assertFalse(
            AdConfig.shouldAllowNonPersonalizedTestFallback(
                umpCanRequestAds = false,
                isOfficialTestAppId = false,
                isOfficialTestAdUnits = true,
                umpHadError = true
            )
        )
        // Production Ad Unit ID -> NEVER bypass UMP consent
        assertFalse(
            AdConfig.shouldAllowNonPersonalizedTestFallback(
                umpCanRequestAds = false,
                isOfficialTestAppId = true,
                isOfficialTestAdUnits = false,
                umpHadError = true
            )
        )
    }

    @Test
    fun coldStartCoordinator_firstLaunchAndNormalColdStartShowOnceWithinWindow() {
        val cfg = AppOpenFrequencyConfig(enabled = true, coldStartWaitWindowMs = 4_000L)
        val coordinator = ColdStartAppOpenCoordinator { cfg }
        val launchMs = 10_000L

        // Begin cold launch -> window open for 4s
        coordinator.beginLaunch(launchMs, isSuppressed = false)
        assertTrue(coordinator.isWindowActive(launchMs))
        assertEquals(2_500L, coordinator.remainingWindowMs(launchMs + 1_500L))

        // Ad not loaded yet at 500ms -> do not consume; keep window open
        assertFalse(coordinator.tryConsumeForShow(launchMs + 500L, isAdReady = false, isEligible = true))
        assertTrue(coordinator.isWindowActive(launchMs + 500L))
        assertFalse(coordinator.isConsumed())

        // Ad ready but blocked by active flow/consent form -> do not consume yet
        assertFalse(coordinator.tryConsumeForShow(launchMs + 1_000L, isAdReady = true, isEligible = false))
        assertTrue(coordinator.isWindowActive(launchMs + 1_000L))

        // Ad loads at 1.8s and app is eligible -> consumes strictly ONCE
        assertTrue(coordinator.tryConsumeForShow(launchMs + 1_800L, isAdReady = true, isEligible = true))
        assertTrue(coordinator.isConsumed())
        assertFalse(coordinator.isWindowActive(launchMs + 1_800L))

        // Duplicate attempt for the same launch (e.g. second listener/recomposition) MUST be rejected
        assertFalse(coordinator.tryConsumeForShow(launchMs + 2_000L, isAdReady = true, isEligible = true))
    }

    @Test
    fun coldStartCoordinator_windowExpiresCleanlySoLateAdNeverPopsUpMidSession() {
        val cfg = AppOpenFrequencyConfig(enabled = true, coldStartWaitWindowMs = 4_000L)
        val coordinator = ColdStartAppOpenCoordinator { cfg }
        val launchMs = 50_000L

        coordinator.beginLaunch(launchMs, isSuppressed = false)
        assertTrue(coordinator.isWindowActive(launchMs + 4_000L))

        // Ad arrives 1ms AFTER the 4s startup window -> MUST NOT show unexpectedly mid-app
        assertFalse(coordinator.tryConsumeForShow(launchMs + 4_001L, isAdReady = true, isEligible = true))
        assertFalse(coordinator.isWindowActive(launchMs + 4_001L))
        assertEquals(0L, coordinator.remainingWindowMs(launchMs + 4_001L))
    }

    @Test
    fun coldStartCoordinator_suppressedLaunchAndLoadFailureCancelWindow() {
        val cfg = AppOpenFrequencyConfig(enabled = true, coldStartWaitWindowMs = 4_000L)

        // Incoming call / notification launch suppresses cold-start App Open immediately
        val callLaunch = ColdStartAppOpenCoordinator { cfg }
        callLaunch.beginLaunch(launchTimeMs = 1_000L, isSuppressed = true)
        assertTrue(callLaunch.isConsumed())
        assertFalse(callLaunch.isWindowActive(1_000L))
        assertFalse(callLaunch.tryConsumeForShow(1_200L, isAdReady = true, isEligible = true))

        // Load failure cancels window so a later retry never pops up mid-session
        val failedLoad = ColdStartAppOpenCoordinator { cfg }
        failedLoad.beginLaunch(launchTimeMs = 2_000L, isSuppressed = false)
        failedLoad.cancelWindow()
        assertFalse(failedLoad.isWindowActive(2_500L))
        assertFalse(failedLoad.tryConsumeForShow(2_500L, isAdReady = true, isEligible = true))
    }

    @Test
    fun appOpenTracker_distinguishesColdStartFromBackgroundAndLockScreenReturns() {
        val cfg = AppOpenFrequencyConfig(
            enabled = true,
            cooldownMs = 15 * 60_000L,
            minGapAfterAnyAdMs = 60_000L,
            maxPerSession = 4,
            cacheMaxAgeMs = 4 * 60 * 60_000L,
            minBackgroundDurationMs = 5_000L
        )
        val tracker = AppOpenFrequencyTracker { cfg }
        val loadTime = 1_000_000L

        // Cold start does NOT require prior background timestamp
        assertTrue(
            tracker.canShow(
                nowMs = loadTime + 1_000L,
                loadTimeMs = loadTime,
                isAdShowing = false,
                isCallActive = false,
                isImportantFlowActive = false,
                isForegroundReturn = false
            )
        )

        // Mistaken foregroundReturn=true before ever entering background MUST be blocked
        assertFalse(
            tracker.canShow(
                nowMs = loadTime + 1_000L,
                loadTimeMs = loadTime,
                isAdShowing = false,
                isCallActive = false,
                isImportantFlowActive = false,
                isForegroundReturn = true
            )
        )

        // Cold start ad shown and dismissed -> enforces global 60s gap & 15m cooldown
        tracker.markShown(loadTime + 1_000L)
        tracker.recordAnyFullScreenAdDismissed(loadTime + 15_000L)

        // Returning after lock screen / background >= 5s while still in cooldown -> blocked
        tracker.recordBackgrounded(loadTime + 20_000L)
        assertFalse(
            tracker.canShow(
                nowMs = loadTime + 60_000L,
                loadTimeMs = loadTime,
                isAdShowing = false,
                isCallActive = false,
                isImportantFlowActive = false,
                isForegroundReturn = true
            )
        )

        // Returning after lock screen / background once cooldown elapsed -> allowed
        val afterLockReturn = loadTime + 16 * 60_000L
        tracker.recordBackgrounded(afterLockReturn - 30_000L)
        assertTrue(
            tracker.canShow(
                nowMs = afterLockReturn,
                loadTimeMs = loadTime,
                isAdShowing = false,
                isCallActive = false,
                isImportantFlowActive = false,
                isForegroundReturn = true
            )
        )
    }

    @Test
    fun coldStartCoordinator_disabledPolicyNeverOpensWindow() {
        val disabled = ColdStartAppOpenCoordinator {
            AppOpenFrequencyConfig(enabled = false, coldStartWaitWindowMs = 4_000L)
        }
        disabled.beginLaunch(launchTimeMs = 1_000L, isSuppressed = false)
        assertFalse(disabled.isWindowActive(1_000L))
        assertFalse(disabled.tryConsumeForShow(1_500L, isAdReady = true, isEligible = true))
    }
}
