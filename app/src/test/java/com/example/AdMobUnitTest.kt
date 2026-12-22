package com.example

import com.example.ads.AdConfig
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
        assertEquals("ca-app-pub-3940256099942544/1033173712", AdConfig.OFFICIAL_TEST_INTERSTITIAL_AD_UNIT_ID)
        assertEquals("ca-app-pub-3940256099942544/5224354917", AdConfig.OFFICIAL_TEST_REWARDED_AD_UNIT_ID)
        assertTrue(AdConfig.isTestMode)
    }

    @Test
    fun interstitialFrequencyTracker_enforcesCooldownCapAndProtectedStates() {
        val cfg = InterstitialFrequencyConfig(
            enabled = true,
            cooldownMs = 120_000L,
            maxPerSession = 2,
            minGapAfterCallMs = 30_000L
        )
        val tracker = InterstitialFrequencyTracker { cfg }

        // First open allowed when nothing protected is active
        assertTrue(tracker.canShow(nowMs = 100_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))

        // Never show simultaneously with another ad, active call, or onboarding/login
        assertFalse(tracker.canShow(nowMs = 100_000L, isAdShowing = true, isCallActive = false, isImportantFlowActive = false))
        assertFalse(tracker.canShow(nowMs = 100_000L, isAdShowing = false, isCallActive = true, isImportantFlowActive = false))
        assertFalse(tracker.canShow(nowMs = 100_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = true))

        // After showing once, cooldown blocks immediate repeat
        tracker.markShown(100_000L)
        assertEquals(1, tracker.sessionShownCount())
        assertFalse(tracker.canShow(nowMs = 150_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))
        assertTrue(tracker.canShow(nowMs = 220_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))

        // Post-call gap blocks ads immediately after ending a call
        tracker.recordCallEnded(215_000L)
        assertFalse(tracker.canShow(nowMs = 230_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))
        assertTrue(tracker.canShow(nowMs = 250_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))

        // Second show hits maxPerSession cap
        tracker.markShown(250_000L)
        assertEquals(2, tracker.sessionShownCount())
        assertFalse(tracker.canShow(nowMs = 999_999L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))

        // Reset restores eligibility
        tracker.resetSession()
        assertEquals(0, tracker.sessionShownCount())
        assertTrue(tracker.canShow(nowMs = 1_000_000L, isAdShowing = false, isCallActive = false, isImportantFlowActive = false))
    }

    @Test
    fun interstitialFrequencyTracker_respectsDisabledFlag() {
        val tracker = InterstitialFrequencyTracker {
            InterstitialFrequencyConfig(enabled = false)
        }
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
            "ca-app-pub-3940256099942544/1033173712",
            AdConfig.sanitizeId("'ca-app-pub-3940256099942544/1033173712'")
        )
        assertTrue(AdConfig.isValidAppId("ca-app-pub-3940256099942544~3347511713"))
        assertFalse(AdConfig.isValidAppId("ca-app-pub-3940256099942544/1033173712")) // Ad unit ID must NOT pass as App ID
        assertFalse(AdConfig.isValidAppId(""))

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
}
